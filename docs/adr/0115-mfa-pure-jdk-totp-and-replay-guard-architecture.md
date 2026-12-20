# ADR-0115: 纯 JDK 通用多因素认证底座 ateng-boot-mfa 架构决策

- **状态 (Status)**: `Accepted`（设计与孵化跟踪 GitHub Issue [`#1218`](https://github.com/atengk/ateng-boot/issues/1218)）
- **日期 (Date)**: `2026-12-09`
- **作者 (Author)**: `Ateng`
- **关联模块 (Modules)**: `ateng-boot-mfa`、`ateng-boot-core`、`ateng-boot-bom`、`ateng-boot-samples/ateng-boot-sample-mfa`
- **演进溯源 (Relates to)**: 继承并践行 [ADR-0003](./0003-dependency-management-via-bom-import.md)（BOM 统管）、[ADR-0011](./0011-zero-bloat-and-co-located-utilities.md)（纯原生零膨胀）、[ADR-0025](./0025-core-module-expansion-and-future-proof-middleware-foundations.md) / [ADR-0113](./0113-core-native-cryptography-primitives-and-cross-module-convergence-architecture.md)（Core 密码学原语复用）及 [ADR-0029](./0029-virtual-threads-and-adaptive-async-runtime.md)（`ReentrantLock` 防 Pinning）。

---

## 1. 背景与痛点 (Context & Problem Statement)

在企业级身份认证、高危敏感操作二次确认（如资金转账、管理员删库、API 凭据轮换）等场景中，各业务系统长期面临以下痛点：
1. **底层原语碎片化**：`ateng-boot-core` 虽在 `#1220` 落地了 `Base32Util` 并已具备 `HmacUtil`、`CryptoUtil` 与 `PasswordUtil`，`ateng-boot-satoken` 面向已登录会话提供了 `SafeMode`，但框架仍缺少一套开箱即用的 RFC 6238 TOTP 协议引擎、安全 `otpauth://` URI 编解码、一次性恢复码与分布式防重放组件；
2. **第三方 OTP 类库膨胀与时序漏洞风险**：常见三方 OTP 库往往引入额外编码传递依赖，部分实现缺失同时间窗防重放保护、存在 `synchronized` 阻塞虚拟线程隐患，或在 `otpauth://` URI 构造时未严格防御换行/冒号/参数注入，或直接把内存中的明文凭据打印到日志；
3. **业务耦合禁忌**：不同宿主系统的 MFA 密钥持久化表结构、多租户策略、账户体系与 Controller 路由差异极大，基础设施 Starter 若强绑定数据库表或登录接口将严重破坏正交复用性。

为此，决定按独立按需 Starter 形态孵化纯 JDK 17 底座 **`ateng-boot-mfa`**（不进入 `ateng-boot-all`，由 `ateng-boot-bom` 统一版本管理），独占 `MfaResultCode`（`63001 ~ 63020`）号段，与关联工单 `#1219`（`ateng-boot-webhook` `64001~`）保持绝对正交隔离。

---

## 2. 决策内容与落地设计 (Decision & Architecture)

```mermaid
flowchart LR
    CALLER["宿主业务 / 安全中心"] --> FACADE["MfaTemplate (无状态主门面)"]
    FACADE --> TOTP["TotpEngine<br/>RFC 6238 全窗口恒定扫描"]
    FACADE --> URI["OtpAuthUriCodec<br/>RFC 3986 严格编解码与注入拦截"]
    FACADE --> REC["RecoveryCodeEngine<br/>30 字符无歧义高熵码 + PBKDF2"]
    FACADE --> GUARD["MfaReplayGuard SPI<br/>严格单调高水位: step > lastStep"]
    GUARD -->|有 StringRedisTemplate| REDIS["RedisMfaReplayGuard<br/>单键 Lua 原子脚本 + Fail-Closed"]
    GUARD -->|无 Redis 平滑兜底| MEM["InMemoryMfaReplayGuard<br/>ReentrantLock 有界淘汰"]
    FACADE -->|verifyTotp / OrThrow 完成| EVT["MfaTotpVerifiedEvent (零凭据事件)"]
```

### 核心架构决定与真实权衡 (Design & Trade-offs)

1. **纯 JDK 零外置库与 Core 原语收敛边界**：
   - 一期主门面定名为 **`MfaTemplate`**，100% 基于 JDK 17 标准库与 `ateng-boot-core` 既有原语（`Base32Util`、`HmacUtil`、`CryptoUtil.constantTimeEquals`、`PasswordUtil`）实现；
   - **明确非目标边界**：不对外暴露裸 HOTP（RFC 4226）门面、不引入 ZXing 等二维码图片渲染库（由前端直接消费 `otpauth://` URI）、不包含数据库表、多租户查询策略或内置登录 Controller；同时提供对称的 `buildTotpUri` / `parseTotpUri` 与 `tryAcquire` / `clear` 接口保障语义完备。
2. **`MfaReplayGuard` 严格单调高水位语义与默认 `FAIL_CLOSED` 故障策略**：
   - **取舍**：放弃仅按精确 `(subjectKey, step)` 集合判重（允许先用步长 `100` 后回退使用未过期 `99` 的弱模型），采纳 RFC 6238 §5.2 严格单调高水位语义（`acceptedStep > lastAcceptedStep`），既拦截同周期重放也彻底阻断同窗口时间回退重放，且每个主体在 Redis 中仅占用单个键值（`O(1)` 空间，Lua 脚本单键原子完成比对与 `PX` 过期写入，TTL 覆盖 `(2 * allowedSkew + 1) * period + extraTtl`）；
   - **可选 Redis 轻量耦合与故障防线**：仅 `<optional>true</optional>` 声明 `spring-data-redis`（无 Redis 时自动装配基于 `ReentrantLock` 的有界 `InMemoryMfaReplayGuard`，避免 JDK 21+ 虚拟线程 Carrier Pinning）；当 Redis 运行期不可用时默认执行 **`FAIL_CLOSED`**（抛出保留原始 `cause` 的 `BusinessException(MfaResultCode.REPLAY_GUARD_UNAVAILABLE)`），允许对可用性优先于单步防重放的极端场景显式配置 `ateng.boot.mfa.replay.failure-policy=FAIL_OPEN`。
3. **一次性恢复码的无歧义 30 字符表与 `10,000` 次 PBKDF2 抗 DoS 权衡**：
   - 采用 30 字符无歧义字符表 `23456789ABCDEFGHJKMNPQRSTVWXYZ`（剔除 `0/O`、`1/I/L` 与元音 `U`），默认生成 `8` 组、每组 `10` 字符按 `XXXXX-XXXXX` 格式化（单码约 `49.1-bit` 高熵）；
   - **关键性能权衡**：若复用 `PasswordUtil.DEFAULT_ITERATIONS`（`310,000` 次）针对高熵恢复码批量生成/全量比对 8 条记录，单次操作将耗费 1~2 秒单核 CPU 极易触发计算型 DoS；若退化为单轮加盐 `SHA-256` 则在脱库后防御弱。故在 `ateng.boot.mfa.recovery.pbkdf2-iterations` 中将恢复码默认迭代次数锚定为 **`10,000`** 次（复用 `PasswordUtil` 16B 随机盐自描述 PBKDF2-HMAC-SHA256，单次 ~3ms、8 条全量扫描 ~25ms 且支持业务调高），同时匹配过程执行无早退全量扫描杜绝下标索引时序侧信道。
4. **侧信道防御、时间步安全边界与零日志凭据泄漏**：
   - `TotpEngine` 校验时扫描全漂移窗口 `[-allowedSkew, +allowedSkew]` 内全部候选步长并使用常量时间比对，避免通过提前返回时间差推断漂移量；强制时间步下界钳位 `>= 0` 与上限 `<= 2^53 - 1`（防止 epoch 0 负步长与 Redis Lua 双精度整型精度丢失）；
   - 内部 Base32 解码与 HMAC 临时 `byte[]` 在 `finally` 块即时清零；`TotpEnrollment`、`TotpUri` 与 `RecoveryCodeBatch` 统一覆写 `toString()` 对密钥、URI 与明文恢复码掩码处理；正式校验仅发布零凭据的 `MfaTotpVerifiedEvent`。

---

## 3. 后果与演进考量 (Consequences)

- **正向收益**：任何微服务通过 `ateng-boot-bom` 按需引入单个轻量 JAR 即可获得生产就绪、防重放、虚拟线程安全且脱离业务表的通用 MFA 基础设施；本地单测无需启动 Redis 即可完成 18 组 RFC 6238 标准向量及 32 线程并发防重放验证。
- **妥协与约束**：恢复码哈希仍受单请求 ~25ms CPU 开销制约（若调高至 `310,000` 次将等比放大），建议业务在校验恢复码接口外层叠加接口限流防爆破；若未来需支持 HOTP（RFC 4226）或 WebAuthn / FIDO2，可在 `MfaTemplate` 之上正交增量演进，保持既有 TOTP 与 `MfaReplayGuard` 契约 100% 向后兼容。
