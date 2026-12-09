# ateng-boot-mfa 纯 JDK 通用多因素认证 Starter

> 基于 **JDK 17 + Spring Boot `3.3.13`** 纯原生构建的零外置重依赖通用多因素认证（MFA）基础设施底座。全面复用 `ateng-boot-core` 的 `Base32Util`、`HmacUtil`、`CryptoUtil.constantTimeEquals` 与 `PasswordUtil` 原语，开箱提供 **RFC 6238 TOTP 动态口令（`SHA1` / `SHA256` / `SHA512`）**、**RFC 3986 安全防注入 `otpauth://totp/` 双向编解码**、**30 字符无歧义高熵一次性恢复码** 与 **严格单调高水位同时间窗防重放守卫（`MfaReplayGuard`，支持 Redis 单键 Lua 原子脚本与虚拟线程安全有界单机兜底）**，严守“纯基础原语下沉、业务持久化与登录控制器留上层”的架构边界。

---

## 0. 特性与公共 API 全景速查矩阵

| 特性分类 | 特性名称 | 核心门面 / SPI / 模型 | 关键配置项 (`ateng.boot.mfa.*`) | 关键 API 签名 / 核心行为 | 锚定验证源头 (`*Test` / Sample) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **TOTP 开户与密钥** | 高熵 Base32 密钥生成 | `MfaTemplate` | `totp.algorithm` | `generateSecret()` / `generateSecret(TotpAlgorithm)` / `generateSecret(int)`（推荐 `20`/`32`/`64` 字节，最低 `16` 字节，输出无 `=` 填充大写 Base32） | `TotpEngineTest` / `MfaTotpController` |
| **TOTP 开户与密钥** | 一站式开户绑定编排 | `MfaTemplate` / `TotpEnrollment` | `totp.issuer`, `totp.algorithm`, `totp.digits`, `totp.period` | `createTotpEnrollment(issuer, account)` / `createTotpEnrollment(issuer, account, options)`（`issuer` 传 `null` 时回退全局配置，`toString()` 自动掩码凭据） | `MfaTemplateAndAutoConfigurationTest` / `MfaTotpController#enroll` |
| **TOTP 开户与密钥** | `otpauth://totp/` 双向编解码 | `MfaTemplate` / `TotpUri` | `totp.issuer`, `totp.algorithm`, `totp.digits`, `totp.period` | `buildTotpUri(issuer, account, secret)` / `buildTotpUri(issuer, account, secret, options)` / `parseTotpUri(uri)`（RFC 3986 `%20` 编码、拦截控制字符与冒号/重复键注入） | `OtpAuthUriCodecTest` / `MfaTotpController#parseUri` |
| **TOTP 动态口令** | TOTP 口令生成 | `MfaTemplate` | `totp.algorithm`, `totp.digits`, `totp.period` | `generateTotpCode(secret)` / `generateTotpCode(secret, timestamp)` / `generateTotpCode(secret, timestamp, options)`（`6~8` 位补零输出，支持注入 `Clock`） | `TotpEngineTest` / `MfaTotpController#generateCode` |
| **TOTP 动态口令** | 无状态纯算校验（不含防重放） | `MfaTemplate` / `TotpVerifyResult` | `totp.algorithm`, `totp.digits`, `totp.period`, `totp.allowed-skew` | `verifyTotpStateless(secret, code)` / `verifyTotpStateless(secret, code, timestamp, options)`（全窗口恒定扫描并支持内部 ASCII 空格清洗） | `TotpEngineTest` / `MfaTotpController#verifyStateless` |
| **TOTP 动态口令** | 非异常探测校验（含防重放） | `MfaTemplate` / `TotpVerifyResult` / `MfaVerifyFailureReason` | `totp.*`, `replay.*` | `verifyTotp(subjectKey, secret, code)` / `verifyTotp(subjectKey, secret, code, timestamp, options)`（仅命中后原子推进高水位并发布 `MfaTotpVerifiedEvent`） | `MfaTemplateAndAutoConfigurationTest` / `MfaTotpController#verify` |
| **TOTP 动态口令** | 快速失败严苛校验（含防重放） | `MfaTemplate` / `MfaResultCode` | `totp.*`, `replay.*` | `verifyTotpOrThrow(subjectKey, secret, code)` / `verifyTotpOrThrow(subjectKey, secret, code, timestamp, options)`（失败按原因抛 `63001` / `63002` / `63003`） | `MfaTemplateAndAutoConfigurationTest` / `MfaTotpController#verifyStrict` |
| **TOTP 参数覆写** | 按次策略覆盖选项 | `TotpOptions` / `TotpAlgorithm` | `totp.*` | `TotpOptions.builder().algorithm(...).digits(...).period(...).allowedSkew(...).build()`（缺省字段自动回退全局配置，`TotpAlgorithm` 实现 `IBaseEnum<String>`） | `MfaGovernanceController#customOptionsDemo` |
| **一次性恢复码** | 成对生成与纯明文签发 | `MfaTemplate` / `RecoveryCodeBatch` | `recovery.count`, `recovery.code-length`, `recovery.group-size`, `recovery.separator`, `recovery.pbkdf2-iterations` | `generateRecoveryCodes()` / `generateRecoveryCodes(count)` / `generateRecoveryCodes(count, codeLength, groupSize, separator)` / `generatePlainRecoveryCodes(count)` | `RecoveryCodeEngineTest` / `MfaRecoveryCodeController#generate` |
| **一次性恢复码** | 加盐慢哈希、单条校验与升级探测 | `MfaTemplate` | `recovery.pbkdf2-iterations`, `recovery.separator` | `hashRecoveryCode(rawCode)` / `hashRecoveryCode(rawCode, iterations)` / `verifyRecoveryCode(rawCode, hashedCode)` / `needsRecoveryCodeRehash(hashedCode)` | `RecoveryCodeEngineTest` / `MfaRecoveryCodeController#verifySingle` |
| **一次性恢复码** | 无早退全量扫描核销 | `MfaTemplate` / `RecoveryCodeMatchResult` | `recovery.separator` | `matchRecoveryCode(rawCode, List<String> hashedCodes)`（全量扫描不提前返回，返回 `matchedIndex` 与 `matchedHash` 便于宿主原子移除） | `RecoveryCodeEngineTest` / `MfaRecoveryCodeController#consume` |
| **防重放守卫 SPI** | 严格单调高水位防重放与清理 | `MfaReplayGuard` / `MfaTemplate` / `MfaReplayFailurePolicy` | `replay.key-prefix`, `replay.extra-ttl`, `replay.max-local-entries`, `replay.failure-policy` | SPI：`tryAcquire(subjectKey, acceptedStep, ttl)`, `clear(subjectKey)`, `getLastAcceptedStep(subjectKey)`；门面：`clearReplayState(subjectKey)`, `getLastAcceptedStep(subjectKey)` | `MfaReplayGuardTest` / `MfaTotpController#clearReplay` |
| **自动装配与驱动** | 条件装配与 Redis 双模切换 | `AtengMfaAutoConfiguration` / `RedisMfaReplayGuard` / `InMemoryMfaReplayGuard` | `enabled` (默认 `true`), `replay.*` | 存在 `StringRedisTemplate` 时自动装配 `RedisMfaReplayGuard`（单键 Lua + 默认 `FAIL_CLOSED`）；缺省平滑回退 `ReentrantLock` 有界 `InMemoryMfaReplayGuard` | `MfaTemplateAndAutoConfigurationTest` / `MfaGovernanceController#status` |
| **领域事件与异常** | 零凭据审计事件与专属错误码 | `MfaTotpVerifiedEvent` / `MfaResultCode` | 无 | Spring 事件仅含 `subjectKey`, `valid`, `failureReason`, `matchedStep`, `stepDrift`, `occurredAt`；独占号段 `63001 ~ 63009`（预留至 `63020`） | `MfaTemplateAndAutoConfigurationTest` / `MfaGovernanceController#auditEvents` |

---

## 1. 模块定位与快速起步

`ateng-boot-mfa` 专注解决业务系统接入多因素认证时的三类常见基础设施痛点：避免引入携带冗余传递依赖的三方 OTP 类库、根除无防重放或时间步回退导致的二次重放漏洞、消除 `otpauth://` URI 注入与凭据直接打印进日志的泄漏风险。模块严格保持与具体账户表、租户持久化及登录接口解耦，可作为纯原生密码学协议底座独立按需接入。

### Maven 依赖引入

**方式一：已导入 `ateng-boot-bom`（推荐，免写版本号）**

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-mfa</artifactId>
</dependency>
```

**方式二：独立引入（显式声明当前稳定版本号）**

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-mfa</artifactId>
    <version>1.2.1</version>
</dependency>
```

> **分布式防重放可选依赖**：若希望启用基于 Redis Lua 的分布式同时间步防重放，业务工程引入 `spring-boot-starter-data-redis` 或 `io.github.atengk:ateng-boot-redis`（向容器提供 `StringRedisTemplate`）即可无感自动切换；未引入 Redis 时默认使用基于 `ReentrantLock` 的单机有界内存守卫，零依赖即可启动。

### 60 秒最小起步（1:1 提取自 Sample）

```yaml
ateng:
  boot:
    mfa:
      enabled: true
      totp:
        issuer: AtengCloudConsole
        algorithm: SHA1
        digits: 6
        period: 30s
        allowed-skew: 1
```

```java
@RestController
@RequestMapping("/sample/mfa/totp")
@RequiredArgsConstructor
public class MfaTotpController {

    private final MfaTemplate mfaTemplate;

    @PostMapping("/enroll")
    public Result<TotpEnrollVO> enroll(@Valid @RequestBody TotpEnrollRequest request) {
        TotpEnrollment enrollment = mfaTemplate.createTotpEnrollment(
                request.getIssuer(), request.getAccount(), null);
        return Result.success(TotpEnrollVO.builder()
                .secret(enrollment.secret())
                .otpAuthUri(enrollment.otpAuthUri())
                .issuer(enrollment.issuer())
                .account(enrollment.account())
                .algorithm(enrollment.algorithm())
                .digits(enrollment.digits())
                .periodSeconds(enrollment.period().getSeconds())
                .build());
    }

    @PostMapping("/verify-strict")
    public Result<TotpVerifyVO> verifyStrict(@Valid @RequestBody TotpVerifyRequest request) {
        TotpVerifyResult result = mfaTemplate.verifyTotpOrThrow(
                request.getSubjectKey(), request.getSecret(), request.getCode());
        return Result.success(TotpVerifyVO.builder()
                .valid(result.valid())
                .failureReason(result.failureReason())
                .matchedStep(result.matchedStep())
                .stepDrift(result.stepDrift())
                .lastAcceptedStep(mfaTemplate.getLastAcceptedStep(request.getSubjectKey()))
                .build());
    }
}
```

---

## 2. 核心架构与设计不变量

```mermaid
flowchart TB
    CALLER["宿主业务 Service / 认证中心 / Sample Controller"] --> FACADE["MfaTemplate (无状态主门面)"]

    subgraph ENGINES["纯 JDK 17 + Core 原语协议引擎"]
        TOTP["TotpEngine<br/>RFC 6238 全窗口恒定扫描 · Base32Util / HmacUtil / CryptoUtil"]
        URI["OtpAuthUriCodec<br/>RFC 3986 %20 严格编码 · 控制字符/冒号/重复键防注入"]
        REC["RecoveryCodeEngine<br/>30 字符无歧义表 · PasswordUtil PBKDF2 无早退全量扫描"]
    end

    subgraph REPLAY["MfaReplayGuard 严格单调高水位 SPI (step > lastAcceptedStep)"]
        REDIS["RedisMfaReplayGuard<br/>单键 Lua 原子脚本 · 默认 FAIL_CLOSED"]
        MEM["InMemoryMfaReplayGuard<br/>ReentrantLock 虚拟线程安全 · 有界容量淘汰"]
    end

    FACADE --> TOTP
    FACADE --> URI
    FACADE --> REC
    FACADE -->|"仅验算命中后占锁推进"| REDIS
    FACADE -->|"无 StringRedisTemplate 平滑降级"| MEM
    FACADE -->|"verifyTotp / verifyTotpOrThrow 完成"| EVT["MfaTotpVerifiedEvent (零凭据审计事件)"]
```

### 核心设计不变量 (Invariants)

1. **纯 JDK 零外置重依赖与 Core 底座收敛**：除 `ateng-boot-core` 与 `spring-boot-autoconfigure` 外无任何必选重型三方库；Base32 编解码、HMAC-SHA1/256/512、常量时间比对（`MessageDigest.isEqual`）与 PBKDF2 加盐慢哈希 100% 复用 Core 原语。
2. **严格脱离上层业务表与 Controller**：本模块不提供任何数据库表结构、ORM 实体、多租户查询策略或内置 HTTP 接口；存储密钥加密入库、恢复码增删、试错锁定均交由宿主系统自主编排。
3. **严格单调高水位防重放语义（RFC 6238 §5.2）**：针对同一 `subjectKey` 仅当 `acceptedStep > lastAcceptedStep` 时放行并推进水位，同时拦截同步长二次重放与有效漂移窗口内的时间步回退重放；单键 Lua 脚本兼容 Redis Cluster。
4. **恒定时间抗侧信道**：动态口令校验覆盖 `[max(0, step - skew), step + skew]` 全部候选步长，恢复码匹配全量遍历所有哈希，杜绝因提前跳出暴露步长偏移或命中下标。
5. **内存瞬态清零与日志防泄漏**：Base32 解码字节数组与 HMAC 临时输出在 `finally` 块即时覆写清零；`TotpEnrollment`、`TotpUri` 与 `RecoveryCodeBatch` 统一覆写 `toString()` 屏蔽明文凭据。

---

## 3. RFC 6238 TOTP 动态口令与绑定 URI 治理

### 3.1 密钥生成、开户与 `otpauth://totp/` 对称解析

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    mfa:
      totp:
        # 签发方名称（生成 otpauth URI 时若未显式传入 issuer 将回退此配置）
        issuer: AtengCloudConsole
        # 摘要算法（SHA1 / SHA256 / SHA512），默认 SHA1 兼容全部主流认证器
        algorithm: SHA1
        # 动态验证码位数（6 ~ 8），默认 6 位
        digits: 6
        # 时间步长周期（整秒粒度，1s ~ 300s），默认 30s
        period: 30s
```

**实战业务 Java 示例（1:1 提取自 `MfaTotpController`）**：

```java
// 1. 生成高熵密钥并组装标准 RFC 3986 otpauth://totp/ 绑定链接（供前端绘制二维码）
TotpOptions options = buildOptions(
        request.getAlgorithm(), request.getDigits(), request.getPeriodSeconds(), request.getAllowedSkew());
TotpEnrollment enrollment = mfaTemplate.createTotpEnrollment(
        request.getIssuer(), request.getAccount(), options);

// 2. 对称反解与校验外部传入的 otpauth://totp/ URI，并仅向展示层吐出脱敏掩码
TotpUri parsed = mfaTemplate.parseTotpUri(request.getUri());
TotpUriVO vo = TotpUriVO.builder()
        .issuer(parsed.issuer())
        .account(parsed.account())
        .maskedSecret(TotpUri.maskSecret(parsed.secret()))
        .algorithm(parsed.algorithm())
        .digits(parsed.digits())
        .periodSeconds(parsed.period().getSeconds())
        .build();
```

**机制与边界说明**：
- **密钥生成安全线**：`generateSecret()` 默认按算法推荐字节数生成（`SHA1`=20 字节、`SHA256`=32 字节、`SHA512`=64 字节）并经 `Base32Util.encodeWithoutPadding` 去掉 `=` 填充以适配手机认证器；自定义 `generateSecret(int byteLength)` 强制要求 `[16, 128]` 字节，低于 `16` 字节抛出 `TOTP_SECRET_INVALID`（`63004`）。
- **RFC 3986 防注入校验**：`buildTotpUri` 在调用 `.trim()` 之前先检查原始 `issuer` 与 `account` 是否包含 ASCII 控制字符（`<= 0x1F` 或 `0x7F`，防止尾部 `\r`/`\n`/`\0` 被修剪绕过），严禁 `issuer` 包含冒号 `:`，空格统一编码为 `%20` 而非 `+`；`parseTotpUri` 额外拒绝重复查询键、fragment `#` 与标签/参数 `issuer` 不一致，非法时抛出 `OTPAUTH_URI_INVALID`（`63005`）。

### 3.2 双轨验证、漂移窗口与按次策略覆写

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    mfa:
      totp:
        # 允许前后时钟漂移步数（0 ~ 5），默认 1 表示允许 [T-1, T, T+1] 共 3 个时间窗口
        allowed-skew: 1
```

**实战业务 Java 示例（1:1 提取自 `MfaTotpController` & `MfaGovernanceController`）**：

```java
// 场景 A：开启前试算验证，使用无状态校验避免占位防重放窗口
TotpVerifyResult stateless = mfaTemplate.verifyTotpStateless(
        request.getSecret(), request.getCode(), ts, options);

// 场景 B：正式探测校验，返回结构化原因（NONE / INVALID_FORMAT / MISMATCH / REPLAYED）与 stepDrift
TotpVerifyResult result = mfaTemplate.verifyTotp(
        request.getSubjectKey(), request.getSecret(), request.getCode(), ts, options);

// 场景 C：快速失败模式（失败时按原因抛出 63002 格式非法 / 63003 重放 / 63001 无效过期）
TotpVerifyResult strictResult = mfaTemplate.verifyTotpOrThrow(
        request.getSubjectKey(), request.getSecret(), request.getCode(), ts, options);

// 场景 D：针对高敏管理员或特殊租户按次覆写算法（如 SHA256 + 8 位 + 60s + ±2 漂移）
TotpOptions customOptions = TotpOptions.builder()
        .algorithm(TotpAlgorithm.SHA256)
        .digits(8)
        .period(Duration.ofSeconds(60))
        .allowedSkew(2)
        .build();
TotpEnrollment vipEnrollment = mfaTemplate.createTotpEnrollment(
        mfaProperties.getTotp().getIssuer(), request.getAccount(), customOptions);
```

**机制与边界说明**：
- **输入宽容与格式边界**：校验前自动剥离用户输入验证码中的 ASCII 空格（兼容手机端复制 `"123 456"` 格式），但严拒连字符 `-`、制表/换行符、字母、Unicode 非 ASCII 数字及长度不符输入，判定为 `MfaVerifyFailureReason.INVALID_FORMAT`（严格模式下抛出 `63002`）。
- **Epoch 0 与 Lua 精度防护**：时间步长在 `currentStep - allowedSkew < 0` 时自动下界钳位至 `0`（不出现负步长）；并限制步长不超过 IEEE 754 安全整数上限 `2^53 - 1`，确保传递至 Redis Lua 脚本时比较精度无损。

---

## 4. 一次性高熵恢复码与防时序批量核销

### 4.1 恢复码成对签发与分组格式化

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    mfa:
      recovery:
        # 每批生成的恢复码数量（1 ~ 100），默认 8 个
        count: 8
        # 单条恢复码有效字符长度（8 ~ 32），默认 10 字符
        code-length: 10
        # 可读分组步长（0 表示不分组），默认每 5 字符分组（XXXXX-XXXXX）
        group-size: 5
        # 分组分隔符（不可为空白或恢复码字符表字符）
        separator: "-"
        # PBKDF2-HMAC-SHA256 迭代次数（10000 ~ 5000000），默认 10000
        pbkdf2-iterations: 10000
```

**实战业务 Java 示例（1:1 提取自 `MfaRecoveryCodeController#generate`）**：

```java
RecoveryCodeBatch batch;
if (req.getCodeLength() != null || req.getGroupSize() != null || req.getSeparator() != null) {
    int count = req.getCount() != null ? req.getCount() : defaults.getCount();
    int length = req.getCodeLength() != null ? req.getCodeLength() : defaults.getCodeLength();
    int groupSize = req.getGroupSize() != null ? req.getGroupSize() : defaults.getGroupSize();
    String sep = req.getSeparator() != null ? req.getSeparator() : defaults.getSeparator();
    batch = mfaTemplate.generateRecoveryCodes(count, length, groupSize, sep);
} else if (req.getCount() != null) {
    batch = mfaTemplate.generateRecoveryCodes(req.getCount());
} else {
    batch = mfaTemplate.generateRecoveryCodes();
}
// 仅持久化 batch.hashedCodes()，将 batch.plainCodes() 一次性呈现给用户保存
accountMfaDemoService.saveRecoveryHashes(req.getSubjectKey(), batch.hashedCodes());
```

**机制与边界说明**：
- **无歧义字符集与批内唯一性**：采用 30 字符表 `23456789ABCDEFGHJKMNPQRSTVWXYZ`（剔除 `0/O`、`1/I/L` 与元音 `U`），默认 `10` 字符具备约 `49.1-bit` 高熵，且单批内严格去重确保 `count` 条恢复码互不相同。
- **PBKDF2 迭代权衡**：底层复用 Core `PasswordUtil`（16 字节随机盐 + `$pbkdf2-sha256$` 自描述格式）。默认 `10,000` 次迭代在 8 码批量核销场景下总耗时仅约 `25ms`，既显著抬高离线脱库破解成本，又避免直接使用登录口令默认 `310,000` 次导致单请求耗时 `1~2s` 引发 CPU 耗尽型 DoS。

### 4.2 单条验证、平滑升级探测与账号原子核销

**本节专属 YAML 配置**：与 `4.1` 节共享 `ateng.boot.mfa.recovery.*`（支持在业务调高 `pbkdf2-iterations` 后通过 `needsRecoveryCodeRehash` 无感检测存量哈希是否需要升级）。

**实战业务 Java 示例（1:1 提取自 `MfaRecoveryCodeController` & `AccountMfaDemoService`）**：

```java
// 1. 单条恢复码核验与迭代基线检测（支持大小写、空格与连字符容错）
boolean matched = mfaTemplate.verifyRecoveryCode(request.getRawCode(), request.getHashedCode());
boolean needsRehash = matched && mfaTemplate.needsRecoveryCodeRehash(request.getHashedCode());

// 2. 生产标准核销模式：加锁全量扫描匹配后原子移除对应哈希，防止并发双花
recoveryLock.lock();
try {
    RecoveryCodeMatchResult matchResult = mfaTemplate.matchRecoveryCode(rawCode, hashes);
    if (!matchResult.matched()) {
        return RecoveryConsumeVO.builder()
                .consumed(false)
                .matchedIndex(-1)
                .remainingCount(hashes.size())
                .needsRehash(false)
                .build();
    }
    boolean upgradeNeeded = mfaTemplate.needsRecoveryCodeRehash(matchResult.matchedHash());
    hashes.remove(matchResult.matchedIndex());
    return RecoveryConsumeVO.builder()
            .consumed(true)
            .matchedIndex(matchResult.matchedIndex())
            .remainingCount(hashes.size())
            .needsRehash(upgradeNeeded)
            .build();
} finally {
    if (recoveryLock.isHeldByCurrentThread()) {
        recoveryLock.unlock();
    }
}
```

**机制与边界说明**：
- **无早退全量扫描**：`matchRecoveryCode(rawCode, List<String> hashedCodes)` 即使在前几条即已命中，仍会遍历完列表中全部哈希条目，杜绝攻击者通过响应耗时反推命中记录在用户列表中的顺序位置。
- **输入归一化与格式错安全**：验证前自动剔除配置的 `separator`、连字符 `-` 与空白字符并转大写；若输入为空或持久化哈希格式损坏，`verifyRecoveryCode` 与 `matchRecoveryCode` 安全返回不匹配结果，不向外抛出内部解析细节。

---

## 5. 同时间窗防重放与双模协同 (`MfaReplayGuard`)

### 5.1 单调高水位语义、Redis Lua 原子脚本与对称清理

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    mfa:
      replay:
        # Redis 防重放水位键前缀
        key-prefix: "ateng:sample:mfa:replay:"
        # 在完整有效窗 (2 * skew + 1) * period 基础上追加的防时钟抖动缓冲时长
        extra-ttl: 5s
        # Redis 不可用时的异常策略：FAIL_CLOSED（默认，抛 63008 阻断）或 FAIL_OPEN（记录告警降级放行）
        failure-policy: FAIL_CLOSED
```

**实战业务 Java 示例（1:1 提取自 `MfaTotpController` & `MfaGovernanceController`）**：

```java
// 1. 重置或解绑 MFA 密钥后，对称清理历史防重放高水位避免旧水位误拦新绑定验证
mfaTemplate.clearReplayState(subjectKey);

// 2. 只读探查某主体尚未过期的最高已接受时间步长与当前激活的守卫类型
Long lastStep = mfaTemplate.getLastAcceptedStep(subjectKey);
String guardType = replayGuard.getClass().getSimpleName();
```

**机制与边界说明**：
- **高水位覆盖完整漂移窗**：防重放记录过期时长严格计算为 `(2 * allowedSkew + 1) * period + extraTtl`。例如默认 `30s`、`skew=1`、`extraTtl=5s` 时，水位在 Redis 中保留 `95s`，覆盖前/中/后全窗口；一旦步长 `100` 被接受，同一周期内的 `100` 与未过期的回退步长 `99` 均会被立即拒绝（`REPLAYED` / `63003`）。
- **单键 Cluster 兼容与故障策略**：`RedisMfaReplayGuard` 仅操纵单一 `KEYS[1]`，原生兼容 Redis Cluster 与主从架构。当 `failure-policy=FAIL_CLOSED`（默认）且 Redis 不可用时，向上抛出保留原始 `cause` 的 `BusinessException(MfaResultCode.REPLAY_GUARD_UNAVAILABLE)`（`63008`）；仅在对可用性优先级高于单步重放防护的场景下可切换为 `FAIL_OPEN`。

### 5.2 单机有界 `ReentrantLock` 兜底治理

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    mfa:
      replay:
        # 未装配 Redis 时的本地内存缓存最大主体数量上限（默认 50000）
        max-local-entries: 50000
```

**机制与边界说明**：
- 当容器内不存在 `StringRedisTemplate` 时，`AtengMfaAutoConfiguration` 自动注入 `InMemoryMfaReplayGuard` 并打印 `WARN` 日志提示单机边界；多节点集群部署必须引入 `StringRedisTemplate` 或提供分布式 `MfaReplayGuard` 自定义实现。
- 本地缓存全程依托 `ReentrantLock` 实现线程安全（彻底避免 JDK 21+ 虚拟线程 Carrier Pinning）；达到 `max-local-entries` 上限时优先清理全部已过期条目，若仍满容则淘汰 `expiresAtMillis` 最早的条目，彻底防止内存无界增长（OOM）。

---

## 6. 生产扩展接管与核心非功能边界

### 6.1 生产扩展与自定义接管 (Customization)

#### ① 自定义分布式 `MfaReplayGuard`（如基于数据库、Etcd 或自定义缓存）

通过 `@ConditionalOnMissingBean(MfaReplayGuard.class)` 机制，向容器注册任意实现 `MfaReplayGuard` 的 Bean 即可无侵入接管 `InMemoryMfaReplayGuard` 与 `RedisMfaReplayGuard`：

```java
@Configuration(proxyBeanMethods = false)
public class CustomMfaReplayConfiguration {

    @Bean
    public MfaReplayGuard databaseMfaReplayGuard() {
        return new MfaReplayGuard() {
            @Override
            public boolean tryAcquire(String subjectKey, long acceptedStep, Duration ttl) {
                // 使用唯一约束或条件 UPDATE (WHERE last_step < :acceptedStep) 原子推进高水位
                return true;
            }

            @Override
            public void clear(String subjectKey) {
                // 删除主体防重放水位记录
            }

            @Override
            public Long getLastAcceptedStep(String subjectKey) {
                return null;
            }
        };
    }
}
```

#### ② 注入自定义 `Clock` 与订阅零凭据领域事件

- **时间源接管**：向容器注册 `Clock` Bean 即可同时控制 `MfaTemplate` 与 `InMemoryMfaReplayGuard` 的时间基准（便于集成统一时钟校准或零休眠自动化测试）。
- **审计事件监听（1:1 提取自 `AccountMfaDemoService`）**：

```java
@EventListener
public void onTotpVerified(MfaTotpVerifiedEvent event) {
    // MfaTotpVerifiedEvent 仅包含 subjectKey/valid/failureReason/matchedStep/stepDrift/occurredAt
    // 绝不携带密钥与动态验证码明文，可直接落库或接入风控防爆破计数
    MfaAuditEventVO record = MfaAuditEventVO.builder()
            .subjectKey(event.getSubjectKey())
            .valid(event.isValid())
            .failureReason(event.getFailureReason())
            .matchedStep(event.getMatchedStep())
            .stepDrift(event.getStepDrift())
            .occurredAt(event.getOccurredAt())
            .build();
}
```

### 6.2 核心非功能边界与防御提示 (Production Boundaries)

1. **外层限流防爆破职责**：`ateng-boot-mfa` 专注单次核验原子性与防重放，不耦合账号错误锁定次数；生产环境请在认证接口外层配合 `@RateLimiter` 或账号/IP 防爆破锁，特别是恢复码每次校验约消耗 `3~25ms` CPU，建议严格限制单 IP/单账号请求频次。
2. **主体隔离键规范**：多租户 SaaS 或多业务场景下，建议将 `subjectKey` 规范化为 `{tenantId}:{bizScene}:{userId}`（如 `tenant-vip:login:1001`），防止跨租户或跨业务共用防重放高水位相互阻塞。
3. **类路径隔离安全性**：`AtengMfaAutoConfiguration` 与 `RedisMfaReplayGuardConfiguration` 严格遵循防御性自动装配规范，未引入 `spring-data-redis` 时绝不会触发 `NoClassDefFoundError`（已由 `FilteredClassLoader` 单测验证）；配置 `ateng.boot.mfa.enabled=false` 时全部组件静默退让。
4. **启动期 Fail-Fast 契约**：`digits` 超出 `[6, 8]`、`period` 非整秒或超出 `[1s, 300s]`、`allowed-skew` 超出 `[0, 5]`、`pbkdf2-iterations` 低于 `10000` 或 `recovery.separator` 与恢复码字符表冲突时，容器启动阶段即快速失败并抛出 `MfaResultCode.MFA_CONFIG_INVALID`（`63009`）。

---

## 7. 完整 YAML 配置属性清单

| 配置键 (`ateng.boot.mfa.*`) | 类型 | 默认值 | 允许范围 / 说明 |
| :--- | :--- | :---: | :--- |
| `enabled` | `boolean` | `true` | 是否启用 MFA 自动装配 |
| `totp.issuer` | `String` | `null` | 默认签发方名称（可选；若配置则不可为空白、不可含控制字符或 `:`） |
| `totp.algorithm` | `TotpAlgorithm` | `SHA1` | 默认摘要算法：`SHA1` / `SHA256` / `SHA512` |
| `totp.digits` | `int` | `6` | 默认动态口令位数：`6 ~ 8` |
| `totp.period` | `Duration` | `30s` | 默认时间步长周期（必须为整秒，`1s ~ 300s`） |
| `totp.allowed-skew` | `int` | `1` | 允许前后漂移步数：`0 ~ 5` |
| `recovery.count` | `int` | `8` | 默认单批生成恢复码数量：`1 ~ 100` |
| `recovery.code-length` | `int` | `10` | 单条恢复码有效字符长度（不含分隔符）：`8 ~ 32` |
| `recovery.group-size` | `int` | `5` | 分组展示步长：`0 ~ code-length`（`0` 表示不分组） |
| `recovery.separator` | `String` | `"-"` | 分组分隔符（启分组时非空且不可包含空白、控制字符及恢复码字符表字符） |
| `recovery.pbkdf2-iterations` | `int` | `10000` | 恢复码 PBKDF2-HMAC-SHA256 迭代次数：`10000 ~ 5000000` |
| `replay.key-prefix` | `String` | `"ateng:mfa:replay:"` | Redis 防重放键前缀（非空白、无控制字符） |
| `replay.extra-ttl` | `Duration` | `5s` | 在完整有效窗口之上追加的时钟缓冲时长（`>= 0`） |
| `replay.max-local-entries` | `int` | `50000` | 单机内存模式最大缓存主体条数上限（`>= 1`） |
| `replay.failure-policy` | `MfaReplayFailurePolicy` | `FAIL_CLOSED` | Redis 异常故障策略：`FAIL_CLOSED` / `FAIL_OPEN` |
