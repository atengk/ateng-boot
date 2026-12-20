# 动态国际化底座 (ateng-boot-i18n)

`ateng-boot-i18n` 是面向多租户与分布式微服务场景的纯技术动态国际化底座 Starter，提供基于“作用域 + 语种”分桶的多级动态消息源、BCP-47 语种协商与白名单回退解析器、可选 Redis L2 共享缓存与防自回环集群失效广播，以及可无缝接入 Web 全局异常处理与 Excel 导出的翻译 SPI，严格解耦具体业务持久化与表结构。

## Language

**I18nTemplate**:
动态国际化对外编程式对称主操作门面，统一提供消息解析、按作用域链合并导出有效词条字典、确定性 SHA-256 ETag 版本摘要计算，以及本地缓存失效与集群广播触发能力。
_Avoid_: I18nService, I18nUtil, MessageHelper, LocaleManager

**DynamicMessageSource**:
继承 Spring `AbstractMessageSource` 并实现 `HierarchicalMessageSource` 的动态消息源内核，按 `I18nScopeResolver` 返回的作用域优先级顺序依次探测 L1 本地缓存、可选 Redis L2 Hash 共享缓存与 `I18nMessageLoader`，全链未命中时平滑委托父级静态 `MessageSource` 兜底。
_Avoid_: DbMessageSource, ReloadableI18nSource, CustomMessageSource

**I18nMessageLoader**:
动态词条外部数据源加载 SPI，定义按 `(scope, locale)` 拉取词条键值对与可选版本标识的标准契约，使底座完全独立于底层数据库、ORM 或配置中心载体。
_Avoid_: I18nDao, MessageRepository, I18nMapper, DictLoader

**I18nScopeResolver**:
多租户与多维隔离作用域回退链解析 SPI，按优先级从高到低返回待探测的作用域序列（默认 `["default"]`），支持租户局部覆写与平台基线兜底的层级查找语义而底座零耦合业务上下文。
_Avoid_: TenantScopeProvider, NamespaceResolver, I18nGroupSelector

**AtengLocaleResolver**:
实现 Spring `LocaleContextResolver` 的统一请求语种协商与标签归一化组件，按 `Query 参数 > 自定义请求头 > Accept-Language > 默认语种` 优先级提取目标语言，并执行 BCP-47 归一化、白名单校验及同语族区域回退链降级。
_Avoid_: CustomLocaleFilter, LanguageInterceptor, AcceptLanguageParser

**I18nInvalidationBroadcaster**:
跨节点词条缓存失效广播抽象，在装配 Redis 时基于 `StringRedisTemplate` 与 `RedisMessageListenerContainer` 发布携带 `instanceId` 防自回环的失效指令，无 Redis 时平滑退化为进程内本地事件广播。
_Avoid_: RedisI18nSync, CacheEvictMq, ClusterRefreshSender

**DynamicErrorMessageResolver**:
面向 `ateng-boot-web` `GlobalExceptionHandler` 的 `ErrorMessageResolver` 条件装配实现，统一解析 `error.{code}`、`i18n:{key}`、`{i18n:code:defaultMsg}` 及 Bean Validation 占位符消息，并在未命中译文时安全回退默认文案。
_Avoid_: ExceptionTranslator, WebErrorI18nAdapter, GlobalMessageFormatter

**I18nResultCode**:
国际化底座专属技术错误码枚举（实现 `IResultCode`），独占 `68001 ~ 68999` 号段，仅用于严格校验场景显式异常，常规消息查询与渲染路径严守 Fail-Safe 不阻塞业务请求。
_Avoid_: I18nErrorEnum, LocaleStatusCode, MessageErrorCode

**I18nMessageRefreshEvent**:
统一的国际化词条缓存失效与热刷新 Spring 领域事件，携带可选 `scope`、`locale` 与 `fromCluster` 标记，同时触发多级缓存同步与 `ateng-boot-web` `EnumDictionaryRegistry` 零耦合联动刷新。
_Avoid_: I18nCacheInvalidatedEvent, LocaleChangedNotice, DictI18nReloadEvent
