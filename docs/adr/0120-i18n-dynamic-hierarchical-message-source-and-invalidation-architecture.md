# ADR-0120: 纯技术动态国际化底座 ateng-boot-i18n（分桶分级消息源、Fail-Open L2 与集群失效广播）架构决策

- **状态 (Status)**: `Accepted`（设计与孵化跟踪 GitHub Issue [`#1257`](https://github.com/atengk/ateng-boot/issues/1257)）
- **日期 (Date)**: `2026-12-16`
- **作者 (Author)**: `Ateng`
- **关联模块 (Modules)**: `ateng-boot-i18n`、`ateng-boot-core`、`ateng-boot-web`、`ateng-boot-excel`、`ateng-boot-bom`、`ateng-boot-samples/ateng-boot-sample-i18n`
- **演进溯源 (Relates to)**: 继承并践行 [ADR-0003](./0003-dependency-management-via-bom-import.md)（BOM 统管）、[ADR-0006](./0006-dependency-baseline-and-upgrade-strategy.md)（JDK 17 编译基线）、[ADR-0011](./0011-zero-bloat-and-co-located-utilities.md)（纯原生零膨胀）、[ADR-0029](./0029-virtual-threads-and-adaptive-async-runtime.md)（`ReentrantLock` 防虚拟线程 Pinning）及 `#1258` / `#1259` 奠定的 `LocaleAsyncContextSnapshotProvider`、`ErrorMessageResolver` 与 `EnumDictionaryRegistry` 刷新基线。

---

## 1. 背景与痛点 (Context & Problem Statement)

在多租户企业级 SaaS 与微服务后端中，UI 词条、枚举动态标签、业务异常错误码、Bean Validation 参数校验与 Excel 导出表头均需具备运行期动态配置、多语言切换、租户局部覆写 + 平台基线兜底以及多节点集群热更新能力。

既有生态存在以下结构性痛点：
1. Spring 原生 `ResourceBundleMessageSource` 仅支持静态 `messages_*.properties`，无法在运行期按多租户作用域热更新；
2. 前置工单 `#1258` 已在 `ateng-boot-core` 落地 `LocaleAsyncContextSnapshotProvider` 与 `MessageHeaderConstants.ACCEPT_LANGUAGE`，`#1259` 已在 `ateng-boot-web` 落地 `ErrorMessageResolver` SPI 与 `EnumDictionaryRegistry` 刷新订阅，但仍缺少统一的多级动态 `MessageSource` 内核、BCP-47 语种协商器、可选 Redis L2 共享缓存与集群广播载体；
3. 若新模块强耦合 `ateng-boot-redis`、`ateng-boot-web` 或数据库表结构，将破坏 `ateng-boot` 一贯的极简正交可插拔原则。

为此，决定孵化纯技术动态国际化 Starter **`ateng-boot-i18n`**（包名 `io.github.atengk.boot.i18n`，配置前缀 `ateng.boot.i18n`，独占 `I18nResultCode` **`68001 ~ 68999`**）。

---

## 2. 决策内容与落地设计 (Decision & Architecture)

```mermaid
flowchart LR
    REQ["HTTP 请求 (Query lang / X-Locale / Accept-Language)"] --> LR["AtengLocaleResolver (LocaleContextResolver)"]
    LR --> LCH["LocaleContextHolder (AsyncContext 自动透传)"]
    WEB["GlobalExceptionHandler / Bean Validation"] --> EMR["DynamicErrorMessageResolver (ErrorMessageResolver SPI)"]
    EXL["Excel I18nHeadWriteHandler / Spring MessageSource"] --> DMS
    FACADE["I18nTemplate (门面 / ETag / 失效广播)"] --> DMS["DynamicMessageSource (@Primary HierarchicalMessageSource)"]
    EMR --> DMS
    DMS -->|"按 I18nScopeResolver 顺序短路"| L1["L1 有界内存缓存 (ReentrantLock 单飞 + 空哨兵)"]
    L1 -->|"未命中 (可选)"| L2["Redis L2 Hash (ateng:i18n:{scope}:{locale}, Fail-Open 冷却降级)"]
    L2 -->|"未命中"| LDR["I18nMessageLoader SPI (DB / 配置中心 / 默认 NoOp)"]
    DMS -->|"全作用域未命中"| PARENT["父级静态 ResourceBundleMessageSource"]
    FACADE -->|"invalidate / broadcast"| BRD["I18nInvalidationBroadcaster (Redis Pub/Sub instanceId 防自回环 / 本地事件)"]
    BRD -->|"发布 I18nMessageRefreshEvent"| DICT["EnumDictionaryRegistry 自动失效对应语种缓存"]
```

### 核心架构支柱与真实权衡 (Design & Trade-offs)

1. **按需独立 Starter 定位与跨模块去重收敛**：
   - **明确取舍**：纠偏 `#1257` 原文“同时纳入 `ateng-boot-all`”的提议——恪守 `ateng-boot-all` 仅聚合 `core / web / mybatis-plus / redis / excel / satoken` 六大核心骨干的既定边界，`ateng-boot-i18n` 仅纳入根 `pom.xml` 与 `ateng-boot-bom/pom.xml` 作为按需独立 Starter 引入；强依赖仅保留 `ateng-boot-core` 与 `spring-boot-autoconfigure`，其余模块均声明 `<optional>true</optional>`。
   - **零重复定义**：直接复用 `#1258` 在 `ateng-boot-core` 落地的 `LocaleAsyncContextSnapshotProvider`（不重复实现 SPI）；在 `@ConditionalOnClass(ErrorMessageResolver.class)` 下自动装配 `DynamicErrorMessageResolver` 对接 `#1259` `GlobalExceptionHandler`。

2. **独立 `(scope, locale)` 分桶缓存 + 运行期链式短路查找**：
   - **明确取舍**：拒绝按完整作用域链组合键预合并快照缓存（平台 `default` 修改时会引发所有租户缓存组合键爆炸与级联重建风暴）。采用按单个 `(scope, locale)` 独立存储 L1 与 Redis L2 Hash；`DynamicMessageSource` 查找时按 `I18nScopeResolver.resolveScopes()`（过滤空白/非法字符、保序去重、空集兜底 `["default"]`）返回的优先级序列逐层短路命中，全链未命中后再委托父级静态 `ResourceBundleMessageSource`。

3. **协议内核与业务门面分离 + 热路径零版本回源**：
   - `DynamicMessageSource` 继承 `AbstractMessageSource`（保持 `alwaysUseMessageFormat = false`，避免含字面 `{}` 字符的无参文案抛出格式化异常）并作为 `@Primary` `messageSource` Bean 注入 Spring 生态；`I18nTemplate` 作为对外编程式对称门面，提供消息读取、按作用域链合并导出有效词条（`getEffectiveMessages`）、基于排序有效词条规范化计算 SHA-256 确定性 ETag 摘要（复用 Core `DigestUtil`）以及失效与广播触发能力。
   - **性能权衡**：`I18nMessageLoader.getVersion(scope, locale)` 绝不置于每次 `getMessage` 高频热路径上，仅用于冷加载记录及显式 `refreshIfChanged(scope, locale)` 增量探测，常规更新依托主动 `invalidate`、集群广播与有界 TTL 闭环。

4. **L1/L2 空集哨兵、`ReentrantLock` 单飞防击穿与 Redis Fail-Open 冷却降级**：
   - L1（有界容量默认 `1024`，TTL 默认 `10m`）与 Redis L2 Hash（`{keyPrefix}{scope}:{localeTag}`，非空默认 `1h`）均内置空集合哨兵（L1 不可变空 Map 标记 / Redis 固定字段 `__ATENG_I18N_EMPTY__ = "1"` 配合独立较短空值 TTL 默认 `5m`），彻底阻断未知语种或未定制租户穿透回源 DB；
   - 回源加载按 `(scope, locale)` 分片加 `ReentrantLock` 保证虚拟线程安全与并发单飞；
   - Redis L2 读写异常时 Fail-Open 降级为 `L1 + I18nMessageLoader` 绝不阻塞全站请求，并启用可配冷却窗口（默认 `5s`）避免故障期每次查词均同步等待 Redis 超时；`invalidateAll()` 在 Redis 侧严禁 `KEYS *`，严格通过游标 `SCAN` 分批删除。

5. **统一事件模型与零耦合 Redis 集群广播**：
   - 统一唯一领域事件 **`I18nMessageRefreshEvent(source, scope, locale, fromCluster)`**（取代碎片化的 `I18nCacheInvalidatedEvent`），既表达词条缓存失效语义，又因以 `MessageRefreshEvent` 结尾而原生自动触发 `ateng-boot-web` `EnumDictionaryRegistry` 联动刷新；
   - `I18nInvalidationBroadcaster` 直接基于 Spring Data Redis 原生 `StringRedisTemplate` + `RedisMessageListenerContainer` 条件装配（零耦合 `ateng-boot-redis`），携带 `instanceId`（`IdUtil.fastSimpleUUID()`）过滤自回环，并在收到远端消息时仅清理本地 L1 且以 `fromCluster=true` 发布本地事件，杜绝二次广播风暴；无 Redis 时平滑退化为进程内本地事件。

6. **语种协商、`DynamicErrorMessageResolver` 与错码边界**：
   - `AtengLocaleResolver` 实现 `LocaleContextResolver`（默认装配，可开关关闭），按 `Query(lang) > 自定义头(X-Locale) > Accept-Language > defaultLocale` 优先级解析，执行 BCP-47 标签归一化、`supported-locales` 白名单校验与可配 `fallback-to-language=true` 同语族区域回退链；
   - `DynamicErrorMessageResolver` 统一支持约定键 `error.{code}`、`i18n:{key}`（含 `GlobalExceptionHandler` 解包传入）、复合占位符 `{i18n:code:defaultMsg}` 与 Bean Validation `MessageSourceResolvable` 候选键解析；
   - 新增 `I18nResultCode` 独占 **`68001 ~ 68999`**（`INVALID_LOCALE_TAG`、`UNSUPPORTED_LOCALE`、`INVALID_SCOPE`、`MESSAGE_LOAD_FAILED`、`CACHE_INVALIDATION_FAILED`），仅用于显式严格校验场景，常规查词与渲染路径严守 Fail-Safe 降级。

---

## 3. 后果与权衡 (Consequences & Trade-offs)

- **正向收益**：彻底打通“请求语种解析 -> 异步四维透传 -> 多租户动态词条分层查表 -> Redis L2 容灾共享 -> 集群广播 -> Web 异常/校验/枚举字典与 Excel 表头实时翻译”全链路闭环，且可完全脱离 Redis、数据库与 Web 容器独立运行。
- **妥协成本**：按 `(scope, locale)` 分桶存储在作用域链较深（如 4 层以上）且未命中 L1 时会产生多次 L1 Map 查询，但 L1 纯内存查找开销为纳秒级，相比预先合并快照带来的租户组合爆炸与级联失效代价，分桶链式探测在多租户企业级场景下综合稳定性与内存效率显著更优。
