# ADR-0122: Core 核心底座安全基线、无锁并发、生命周期对称与可靠性全面加固架构

- **状态 (Status)**: `Accepted`
- **日期 (Date)**: `2026-12-25`
- **关联模块 (Modules)**: `ateng-boot-core`、`ateng-boot-samples/ateng-boot-sample-core`（联动适配 `rabbitmq` / `kafka` / `tcp` 下游测试断言）
- **演进溯源 (Extends / Relates to)**: 继承并深化 [ADR-0025](./0025-core-module-expansion-and-future-proof-middleware-foundations.md)（Core 底座扩建与原语收敛）、[ADR-0029](./0029-virtual-threads-and-adaptive-async-runtime.md)（自适应虚拟线程运行时）与 [ADR-0113](./0113-core-native-cryptography-primitives-and-cross-module-convergence-architecture.md)（纯 JDK 原生密码学原语），遵循 [ADR-0011](./0011-zero-bloat-and-co-located-utilities.md) 零臃肿原则与 [ADR-0005](./0005-jackson-customizer-over-objectmapper-override.md) 防御性自动装配与 Jackson 定制铁律。

---

## 1. 背景与痛点 (Context)

作为整个 `ateng-boot` 生态 35+ 下游 Starter 共同依赖的唯一公共地基，`ateng-boot-core` 已汇聚 124 个主干类与 6 个日志/装配资源文件。经过全量逐文件成熟度体检，识别出以下深层安全隐患、并发缺陷与契约缺口：

1. **跨消息边界租户隔离提权风险（Fail-Open 隐患）**：
   - 此前 `MessageContextPropagator.activate(headers)` 无条件信任外部入站消息头中的 `X-Ignore-Tenant: true`。若上游网关、第三方 MQ 或外网 TCP 设备报文被恶意注入该头，消费端即会绕过行级多租户隔离，构成越权读取风险。
2. **密码学与安全校验基线滞后及边界薄弱**：
   - `PasswordUtil.DEFAULT_ITERATIONS` 仍停留在 `310_000`，低于 OWASP 2023+ 推荐的 PBKDF2-HMAC-SHA256 `600_000` 次基线；
   - `RsaUtil` 缺少强模数上限与奇数公钥指数校验、缺少 JWK Base64urlUInt 冗余前导零与填充符防卫；`Sm2Util` 需要补全点在曲线与子群阶防卫；
   - `ValidatorUtil.isSocialCreditCode` 此前仅做正则形态匹配，未执行 GB 32100-2015 Mod-31 校验码运算；`isIdCard` 未严谨校验润年日期合法性；
   - `SpelUtil` 缺少反 DoS/ReDoS 护栏（超长表达式、深层 AST、嵌套集合投影与高危 `matches` 正则运算符）；
   - `NetUtil` SSRF 判定仅提供聚合布尔接口，缺乏回环/通配、RFC1918 私网、云元数据/特殊保留地址的分级判别能力；`CidrMatcher` 未处理 IPv4-mapped IPv6（`::ffff:x.x.x.x`）与 IPv4 CIDR 规则的双向匹配。
3. **并发原语锁粒度、虚拟线程合规与可观测性缺口**：
   - `ConcurrentLruCache` 此前在持全局独占锁内执行 `computeIfAbsent` 回调，长耗时 I/O 回调会阻塞其他所有 Key 访问且同线程递归调用将直接死锁；同时缺乏单调时钟（`System.nanoTime()`）抗 NTP 时钟跳变、单条目独立 TTL 与锁外 `EvictionListener` 回调；
   - 虚拟线程执行器 `SimpleAsyncTaskExecutor` 无法实时上报活跃任务数，`ThreadPoolStatus.activeCount` 恒为 0；缺少上下文感知的受管定时调度器工厂方法；
   - `UserContextHolder` 与 `TenantContextHolder` 各自复制嵌套栈逻辑且缺少最大栈深度护栏（无限嵌套导致 `StackOverflowError`）；`AtengCoreAutoConfiguration` 与 `AtengAsyncAutoConfiguration` 在多上下文并行或轻量化无 JSR-303 提供者环境下存在解绑竞态与 `@Validated` 启动失败隐患（下游 `redis`/`rocketmq` 仅有 `jakarta.validation-api` 而无 `hibernate-validator`）。
4. **工程细节与生命周期防线补齐**：
   - 存在 JDK 17/21 `java.lang.ThreadDeath` 弃用告警、同机多实例共享受管临时目录误删风险、`Snowflake` 自适应节点生成日志可观测性不足、`DateTimeUtil` 缺少 MySQL `DATETIME(0)/(3)` 防进位日尾方法与周/月/季/年边界方法、缺少 RFC 9562 时间有序 `UUIDv7` 与 `RandomUtil` CSPRNG 令牌家族、`BatchSliceUtil` 缺少 `mapSlice` 聚合方法。

---

## 2. 决策内容与落地设计 (Decision)

```mermaid
flowchart TD
    subgraph Security["1. 安全与零信任防卫基线"]
        S1["MessageContextPropagator<br/>默认 Fail-Closed (X-Ignore-Tenant)"]
        S2["PasswordUtil 600k + RsaUtil/Sm2Util/CryptoUtil 加固"]
        S3["SpelUtil EvaluationOptions 反 DoS/ReDoS"]
        S4["NetUtil 分级 SSRF + CidrMatcher IPv4-mapped 双向匹配"]
        S5["ValidatorUtil GB 32100 Mod-31 & 闰年日期校验"]
    end

    subgraph Concurrency["2. 并发与上下文运行时加固"]
        C1["ConcurrentLruCache<br/>Single-Flight + nanoTime + 单条目 TTL + 锁外 EvictionListener"]
        C2["ObservableVirtualTaskExecutor<br/>虚拟线程实时活跃计数 + createScheduledExecutor"]
        C3["ContextStackSupport<br/>双维嵌套栈收敛与深度 64 护栏"]
        C4["LocaleAsyncContextSnapshotProvider<br/>SPI 国际语种透传 + AsyncContext.openScope()"]
    end

    subgraph Lifecycle["3. 装配解耦与原语完备性"]
        L1["CoreProperties / AsyncProperties<br/>Spring 原生 Validator (零 JSR-303 提供者依赖)"]
        L2["IdUtil CAS 精确解绑 + UUIDv7 / secureNanoId + RandomUtil CSPRNG"]
        L3["AppTempDirCleanupListener<br/>PID 隔离与清理可控开关"]
        L4["DateTimeUtil MySQL 安全日尾/季界 + BatchSliceUtil.mapSlice"]
    end

    Security --> Concurrency --> Lifecycle
```

### 2.1 入站消息上下文默认 Fail-Closed 安全策略（`ContextProperties`）
- 新增配置属性类 `ContextProperties`（绑定路径 `ateng.boot.core.context.allow-inbound-ignore-tenant`，默认 `false`）及生命周期同步组件 `CoreContextPolicyInitializer`（`InitializingBean` + `DisposableBean`，容器销毁时确定性复位为 `false`）；
- `MessageContextPropagator.activate(headers)` 默认忽略入站消息头中的 `X-Ignore-Tenant: true`，仅当全局显式开启上述配置或调用局部授权重载 `activate(headers, true)` 时才激活跳过租户隔离，彻底根除外部伪造消息头绕过多租户的风险；
- 同步最小适配下游 `ateng-boot-rabbitmq`、`ateng-boot-kafka`、`ateng-boot-tcp`、`ateng-boot-sample-rabbitmq` 与 `ateng-boot-sample-tcp` 中依赖旧 Fail-Open 默认值的测试断言，确保反应堆回归 100% 全绿。

### 2.2 配置属性采用 Spring 原生 `Validator` 替代 `@Validated`
- `CoreProperties` 与 `AsyncProperties` 直接实现 `org.springframework.validation.Validator` 契约，在 Spring Boot `ConfigurationPropertiesBinder` 绑定阶段原生执行 `workerId/datacenterId ∈ [0, 31]`、`maxCapacity >= 1`、`corePoolSize >= 1`、`concurrencyLimit != 0` 与非负 `Duration` 启动期 Fail-Fast 校验；
- 移除属性类上的 `@Validated` 与 `jakarta.validation.constraints.*` 注解，彻底根除无 `hibernate-validator` 的轻量化非 Web 应用（如纯 Redis/MQ/CLI 服务）启动抛出 `jakarta.validation.NoProviderFoundException` 的隐患。

### 2.3 密码学、表达式与网络校验基线全面强化
- **口令与非对称原语**：`PasswordUtil.DEFAULT_ITERATIONS` 提升至 `600_000`（OWASP 2023+ 基线，旧 `310_000` 密文平滑兼容且 `needsUpgrade` 自动返回 `true` 引导登录重哈希）；`RsaUtil` 严格校验模数位长 `[2048, 8192]`、奇数公钥指数 `e >= 3` 及 JWK Base64urlUInt 无填充无前导零契约，补齐 `toJwkMap` / `parsePublicKeyFromJwk` / `computeJwkThumbprint`（RFC 7638）；`Sm2Util` 完整校验密钥/点合法性与恒定时间 `C3` 比对；`CryptoUtil` 确保敏感密钥数组清零与错误消息脱敏；
- **反 DoS SpEL 沙箱**：`SpelUtil` 新增不可变 `EvaluationOptions`（长度上限 512、AST 深度上限 32、AST 节点上限 128、集合投影/选择深度上限 2、默认禁用 `matches` 正则与写操作），并保持解析失败不写缓存防缓存污染；
- **分级 SSRF 与高精度格式校验**：`NetUtil` 新增 `isLoopbackOrWildcard`、`isPrivateNetwork`、`isMetadataOrSpecialReserved` 分级判别方法；`CidrMatcher` 支持 IPv4-mapped IPv6 与 IPv4 CIDR 双向等价匹配；`ValidatorUtil` 落地 GB 32100-2015 Mod-31 统信代码校验与严谨闰年日期身份证校验。

### 2.4 无锁单飞缓存、可观测虚拟线程与四维+SPI 上下文治理
- **`ConcurrentLruCache` 工业级演进**：基于 `HashMap + 双向 LRU 链表 + ReentrantLock` 重构，全面切换 `System.nanoTime()` 单调时钟防 NTP 跳变；支持单条目独立 TTL 重载与锁外执行的 `EvictionListener`（`CAPACITY`/`EXPIRED`/`EXPLICIT`/`REPLACED`）；`computeIfAbsent` 采用按 Key 单飞（Single-Flight）锁外计算与同线程递归重入死锁检测；
- **可观测虚拟线程与受管调度器**：`AsyncExecutorFactory` 引入 `ObservableVirtualTaskExecutor` 实时维护活跃虚拟线程并发数供 `AsyncUtil.getStatus` 观测，并新增 `createScheduledExecutor(...)` 上下文感知定时调度器（自动捕获提交线程快照并在每次触发时经由 `AsyncContext.ContextScope` 对称恢复清理）；
- **统一上下文栈与多语言 SPI**：抽取包内共享的 `ContextStackSupport`（统一上限 `MAX_STACK_DEPTH = 64` 防止栈溢出），统一术语为**核心四维上下文（MDC、User、TenantId、IgnoreTenant）+ 可扩展上下文快照 SPI**；提供 `AsyncContext.ContextSnapshot#openScope()` 声明式作用域、`AsyncContext.registerSnapshotProviderIfAbsent` 与自动加载的 `LocaleAsyncContextSnapshotProvider`；
- **零弃用告警与确定性生命周期**：全量清除 JDK 21 `ThreadDeath` 弃用告警；`IdUtil` 提供 `resetSnowflakeIfSame` 原子 CAS 解绑防止多容器交叉误删；`SystemProperties` 新增 `temp-dir-cleanup-enabled` 与 `temp-dir-isolate-by-pid` 支持同机多实例临时目录隔离；`IdUtil` 新增 RFC 9562 `uuidV7()`/`simpleUuidV7()`/`secureNanoId()`，`RandomUtil` 补全 `secure*` CSPRNG 令牌家族，`DateTimeUtil` 补全 `endOfDayMillis`/`endOfDaySeconds` 与周/月/季/年边界，`BatchSliceUtil` 补全 `mapSlice`，`FatalExceptionClassifier` 补全对称非致命白名单 `registerTransient`/`unregisterTransient`，`TreeUtil.build` 过滤 `id == null` 脏节点，`OperateLogEvent` 前置拒绝 `null` 载荷，`ChecksumUtil` 新增不关流 `update(Checksum, InputStream)` 并保持既有流式重载向后兼容。

---

## 3. 后果与权衡 (Consequences & Trade-offs)

### 正向收益
1. **默认安全边界显著前移**：外部消息头伪造 `X-Ignore-Tenant: true`、SpEL ReDoS/AST 爆炸、伪造统信代码、IPv4-mapped SSRF 绕过与弱 PBKDF2 迭代基线均在核心底座层得到统一根治；
2. **高并发与云原生运行时零卡点**：`ConcurrentLruCache` 彻底消除回调持锁阻塞与死锁风险，虚拟线程具备真实活跃度观测，`CoreProperties`/`AsyncProperties` 在无 Hibernate Validator 环境下依然具备启动期 Fail-Fast 校验能力；
3. **跨模块零破坏演进与全真回归**：全量既有公开 API 签名 100% 向后兼容；经由核心模块 91 组单测类、`ateng-boot-sample-core` 全场景 HTTP 测试、`ateng-boot-sample-smoke-test` 以及 `web`/`redis`/`encrypt`/`mybatis-plus`/`rabbitmq`/`kafka`/`mqtt`/`rocketmq`/`tcp` 反应堆回归验证 100% 全绿。

### 妥协与迁移注意事项
1. **入站 `X-Ignore-Tenant` 行为收紧**：依赖外部消息头自动跳过多租户隔离的受信任内网服务，升级后需显式配置 `ateng.boot.core.context.allow-inbound-ignore-tenant=true` 或在局部受控消费点改用 `MessageContextPropagator.activate(headers, true)`；
2. **PBKDF2 计算耗时权衡**：`PasswordUtil.DEFAULT_ITERATIONS` 提升至 `600_000` 后单次哈希耗时约增至原 `310_000` 的 ~1.9 倍（典型现代服务端 CPU 下约数十至百毫秒级），属 OWASP 推荐的安全-延迟平衡点；存量低迭代密文仍可无缝通过 `matches` 校验并在登录成功后通过 `needsUpgrade` 渐进升级；
3. **统信代码校验趋严**：测试数据或历史样例若使用非 GB 32100 校验码的伪造 18 位字符串，经 `ValidatorUtil.isSocialCreditCode` 将被准确拦截，需替换为合规编码。
