# ateng-boot-i18n 动态国际化与多级缓存 Starter

> **企业级全链路动态国际化基础设施**：提供 `DynamicMessageSource`（L1 Caffeine -> L2 Redis Hash -> SPI Loader -> 静态 `ResourceBundle` 四级级联与虚拟线程安全按 key 分段锁）、多租户作用域优先级叠加、`I18nTemplate` 强类型门面与 `ETag` 增量协商、Redis Pub/Sub 集群实时失效广播、`I18nMessageRefreshEvent` 枚举字典自动联动、Web 语言协商以及全局异常与 JSR-303 校验占位符动态转译闭环。
> **相关架构决策与领域词表**：[ADR-0120 动态 i18n 架构决策](../docs/adr/0120-ateng-boot-i18n-dynamic-l1-l2-architecture.md) · [模块领域词汇表](./CONTEXT.md) · [端到端可运行示例工程](../ateng-boot-samples/ateng-boot-sample-i18n/README.md)

---

## 0. 能力与边界全景速查矩阵 (Capabilities & Boundaries Overview)

| 能力领域 | 核心接口 / 类 / 注解 | 对外暴露关键能力 / 行为语义 |
| :--- | :--- | :--- |
| **强类型业务门面** | `I18nTemplate` | 提供 `getMessage(...)`、多租户叠加 `getEffectiveMessages(...)`、`getVersionDigest(...)`、`getEtag(...)`、`invalidate(...)` / `invalidateScope(...)` / `invalidateLocale(...)` / `invalidateAll()`、`refreshIfChanged(...)` 及边界校验 `validateScope(...)` / `validateLocaleTag(...)` |
| **四级级联解析引擎** | `DynamicMessageSource` (`@Primary` `messageSource`) | 继承 `AbstractMessageSource`，按 `L1 Caffeine -> L2 Redis Hash -> I18nMessageLoader SPI -> 静态 ResourceBundle parentMessageSource` 四级解析；支持按 `(scope, localeTag)` 分段锁 `ReentrantLock` 防击穿（虚拟线程无 Pinning），支持静态 `MessageFormat` 缓存 |
| **作用域与词库扩展 SPI** | `I18nScopeResolver` / `I18nMessageLoader` | 业务按需实现 `resolveScopes()` 返回优先级作用域链（如 `["tenant:vip", "default"]`）及 `loadMessages(scope, locale)` / `getVersion(scope, locale)` 接入 DB、配置中心等外部词库；缺省兜底 `I18nScopeResolver.single("default")` 与 `NoOpI18nMessageLoader` |
| **L1/L2 与集群广播** | `I18nL2CacheStore` / `RedisI18nL2CacheStore` / `I18nInvalidationBroadcaster` | L2 使用 Redis Hash 存储词条 + `__ATENG_I18N_EMPTY__` 空值防穿透哨兵 + `AtomicBoolean` 与 `l2-failure-cooldown` 故障熔断自愈；集群失效经 Redis Pub/Sub `ateng:i18n:cache:invalidate` 广播并携带随机 `instanceId` 自过滤回环 |
| **事件联动与枚举刷新** | `I18nMessageRefreshEvent` / `EnumDictionaryRegistry` | 任意失效通知自动发布 `I18nMessageRefreshEvent`（区分本地与集群来源），由 `AtengI18nAutoConfiguration` 监听器桥接为 `ateng-boot-web` `EnumDictionaryRefreshEvent`，实时失效枚举本地化缓存 |
| **Web 语言协商** | `AtengLocaleResolver` (`localeResolver`) | 严格按 `Query 参数 (lang) -> Header (X-Locale) -> Accept-Language -> defaultLocale` 解析，BCP 47 归一化、支持 `supported-locales` 白名单与 `fallback-to-language` 降级 |
| **异常与校验动态转译** | `DynamicErrorMessageResolver` / `ErrorMessageResolver` | 对接 `ateng-boot-web` `GlobalExceptionHandler`：自动转译 `IResultCode#getMessageKey()` 与 `BusinessException#withMessageKey(...)` 参数占位符，严格尊重 `customMessage == true` 防覆盖不变量，并透传 `{i18n:code:defaultMsg}` 与 `i18n:code` 校验文案 |
| **跨模块零侵入协同** | `LocaleAsyncContextSnapshotProvider` / `I18nHeadWriteHandler` | Core 受管线程池自动透传 `LocaleContextHolder` 与 `TenantContextHolder`；Excel 导出 `@ExcelProperty("{i18n:...}")` 自动命中 `@Primary DynamicMessageSource`；错误码收敛 `I18nResultCode` (`68001`~`68005`) |

---

## 1. Maven 引入与 60 秒快速上手

### 1.1 引入依赖

推荐在父工程 `<dependencyManagement>` 中引入 `ateng-boot-bom` 锁版后按需引入 Starter：

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>io.github.atengk</groupId>
            <artifactId>ateng-boot-bom</artifactId>
            <version>1.2.1</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency>
        <groupId>io.github.atengk</groupId>
        <artifactId>ateng-boot-i18n</artifactId>
    </dependency>
    <!-- 可选：启用 L2 Redis 缓存与 Pub/Sub 集群实时广播时引入 -->
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-data-redis</artifactId>
    </dependency>
</dependencies>
```

独立引入（未导入 BOM 时显式指定版本）：

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-i18n</artifactId>
    <version>1.2.1</version>
</dependency>
```

### 1.2 60 秒最小接入（摘自 `ateng-boot-sample-i18n`）

1. **配置静态兜底包与多语种协商策略（`application.yml`）**：

```yaml
spring:
  messages:
    basename: messages
    encoding: UTF-8

ateng:
  boot:
    i18n:
      enabled: true
      default-scope: default
      default-locale: zh-CN
      locale-resolver:
        supported-locales:
          - zh-CN
          - en-US
```

2. **按需注册自定义词库加载器与租户作用域解析器（零侵入替换内存/DB 实现）**：

```java
@Component
public class InMemoryTenantI18nStore implements I18nMessageLoader, I18nScopeResolver {

    @Override
    public List<String> resolveScopes() {
        String tenantId = TenantContextHolder.getTenantId();
        return StringUtils.hasText(tenantId)
                ? List.of("tenant:" + tenantId.trim(), I18nScopeResolver.DEFAULT_SCOPE)
                : I18nScopeResolver.single(I18nScopeResolver.DEFAULT_SCOPE);
    }

    @Override
    public Map<String, String> loadMessages(String scope, Locale locale) {
        // 生产环境从数据库、配置中心或本地词库查询指定作用域与语种的全量词条
        return Map.of("console.brand", "阿腾云企业控制台");
    }
}
```

3. **业务代码注入 `I18nTemplate` 读取词条、导出 ETag 或在线失效**：

```java
@RestController
@RequestMapping("/sample/i18n/messages")
public class I18nMessageController {

    private final I18nTemplate i18nTemplate;

    public I18nMessageController(I18nTemplate i18nTemplate) {
        this.i18nTemplate = i18nTemplate;
    }

    @GetMapping("/lookup")
    public Result<String> lookup(@RequestParam String code) {
        return Result.success(i18nTemplate.getMessage(code));
    }
}
```

---

## 2. 架构设计、核心机制与全链路流转

`ateng-boot-i18n` 采用“Web 协商前置 -> 四级级联只读无锁热路径 -> 事件驱动集群联动失效”的三段式架构，在保证高并发读路径毫秒级响应的同时实现任意实例修改全集群亚秒级同步：

```mermaid
flowchart LR
    Req["HTTP 请求 (lang / X-Locale / Accept-Language)"] --> LR["AtengLocaleResolver\n(BCP 47 归一化 + 白名单降级)"]
    LR --> LCH["LocaleContextHolder\n(Core AsyncContext 跨线程透传)"]
    LCH --> Tpl["I18nTemplate / GlobalExceptionHandler / Excel"]
    Tpl --> DMS["DynamicMessageSource (@Primary)"]
    DMS --> L1["L1 Caffeine 本地缓存\n(按 scope + locale 分段锁)"]
    L1 -- Miss --> L2["L2 Redis Hash\n(空哨兵 + 5s 冷却熔断)"]
    L2 -- Miss --> SPI["I18nMessageLoader SPI\n(DB / 配置中心 / 内存)"]
    SPI -- Miss --> RB["静态 ResourceBundle\n(parentMessageSource 保底)"]
    Update["在线修改词条 invalidate()"] --> Pub["Redis Pub/Sub 集群广播\n(instanceId 自过滤)"]
    Pub --> Evt["I18nMessageRefreshEvent"]
    Evt --> Enum["EnumDictionaryRegistry 缓存联动清空"]
```

---

## 3. 核心业务场景与端到端实现

### 3.1 动态多作用域词库检索与静态 ResourceBundle 兜底

**YAML 配置**：

```yaml
spring:
  messages:
    basename: messages
    encoding: UTF-8

ateng:
  boot:
    i18n:
      default-scope: default
      default-locale: zh-CN
      always-use-message-format: false
```

**Java 使用代码**：

```java
// 1. 按当前请求 Locale 与 I18nScopeResolver 优先级链（如 ["tenant:tenant-vip", "default"]）自动解析
String brand = i18nTemplate.getMessage("console.brand");

// 2. 支持 MessageFormat 占位符与缺失默认兜底文本
String msg = i18nTemplate.getMessage("order.stock.conflict", new Object[]{"SKU-9527"}, "库存不足");

// 3. 当动态作用域均未命中时，无缝回落至 classpath 下 messages*.properties 静态 ResourceBundle
String copyright = i18nTemplate.getMessage("static.platform.copyright");
```

**边界与防卫约束**：
- **优先级不可逆与去重保序**：`DynamicMessageSource#resolveEffectiveScopes()` 对 `I18nScopeResolver.resolveScopes()` 返回列表自动清洗空白并去重保序（头部优先级最高），未配置有效作用域时强制兜底 `default-scope`；
- **作用域安全校验**：外部动态入参传给 `I18nTemplate#validateScope(scope)` 时，严格限制仅允许 `[A-Za-z0-9:._-]{1,128}` 且拒绝空白或首尾冒号，越界抛出 `BusinessException(I18nResultCode.INVALID_SCOPE)`（`68003`）。

---

### 3.2 Web 请求语言协商与全量字典 ETag 增量导出

**YAML 配置**：

```yaml
ateng:
  boot:
    i18n:
      locale-resolver:
        enabled: true
        query-param-enabled: true
        query-param-name: lang
        header-enabled: true
        header-name: X-Locale
        accept-language-enabled: true
        supported-locales:
          - zh-CN
          - en-US
        fallback-to-language: true
```

**Java 使用代码**：

```java
@GetMapping("/effective")
public Result<EffectiveMessagesVO> effective() {
    Locale locale = LocaleContextHolder.getLocale();
    List<String> scopes = dynamicMessageSource.resolveEffectiveScopes();
    Map<String, String> messages = i18nTemplate.getEffectiveMessages(scopes, locale);
    // 生成 RFC-9110 标准带双引号 64 位 SHA-256 摘要（如 "\"9f86d081...\""）
    String etag = i18nTemplate.getEtag(locale);
    return Result.success(new EffectiveMessagesVO(scopes, locale.toLanguageTag(), etag, messages));
}
```

**边界与防卫约束**：
- **协商短路顺序不可变**：`AtengLocaleResolver` 严格按 `Query 参数 (lang)` -> `HTTP 请求头 (X-Locale)` -> `Accept-Language` -> `default-locale` 短路命中；若前序存在显式参数但不在 `supported-locales` 白名单（且开启语言匹配失败），按 `zh-TW -> zh` 语言前缀降级，仍不匹配则继续下一优先级或最终回退 `default-locale`；
- **空安全聚合**：`getEffectiveMessages(scopes, locale)` 永不返回 `null`（无词条时返回空不可变 `Map`），且低优先级作用域中若某 Key 已被高优先级租户作用域覆写，自动跳过覆盖合并。

---

### 3.3 L1/L2 多级防穿透缓存与集群实时失效广播

**YAML 配置**：

```yaml
ateng:
  boot:
    i18n:
      cache:
        l1-ttl: 10m
        l1-max-entries: 1024
        redis-enabled: true
        redis-key-prefix: "ateng:sample:i18n:"
        l2-ttl: 1h
        l2-empty-ttl: 5m
        l2-failure-cooldown: 5s
      cluster:
        enabled: true
        topic: "ateng:sample:i18n:invalidate"
```

**Java 使用代码**：

```java
@PostMapping("/update")
public Result<String> update(@Valid @RequestBody MessageUpdateRequest request) {
    String scope = i18nTemplate.validateScope(request.getScope());
    Locale locale = i18nTemplate.validateLocaleTag(request.getLocale());
    // 1. 写入业务存储
    tenantI18nStore.putMessage(scope, locale, request.getCode(), request.getMessage());
    // 2. 精确失效目标 (scope, locale)：同步逐出 L1/L2、发布 Redis 集群广播、并触发本地 RefreshEvent
    i18nTemplate.invalidate(scope, locale);
    return Result.success(i18nTemplate.getVersionDigest(List.of(scope), locale));
}
```

> 除主动推送外，针对定时对账或无法接入回调的外部词库，可定期调用 `i18nTemplate.refreshIfChanged(scope, locale)`：引擎仅对比 `I18nMessageLoader#getVersion(scope, locale)` 与本地缓存版本号，版本未变化零 I/O 返回 `false`，变更时自动触发失效并返回 `true`。

**边界与防卫约束**：
- **空词典防缓存穿透**：当 `(scope, locale)` 在 Loader 中返回空 Map 时，L1 仍缓存空快照，`RedisI18nL2CacheStore` 写入特殊保留哨兵字段 `__ATENG_I18N_EMPTY__ = "1"` 并使用更短 `l2-empty-ttl`（默认 `5m`），且对业务上传词条自动过滤该保留键；
- **Redis 故障平滑熔断**：L2 发生连接/超时异常时，立即触发 `l2-failure-cooldown`（默认 `5s`）冷却熔断直接回落 L1 + Loader，保障核心请求零阻塞；
- **广播异常自愈与防回环**：集群广播器携带实例随机 `instanceId` 跳过本机自发消息避免重复逐出；未引入 Redis 时平滑降级为 `LocalI18nInvalidationBroadcaster`。

---

### 3.4 全局异常、校验占位符与枚举 / 异步 / Excel 跨模块协同

**YAML 配置**：

```yaml
ateng:
  boot:
    web:
      enum:
        enabled: true
        scan-packages:
          - io.github.atengk.boot.sample.i18n.enums
    i18n:
      error-resolver:
        enabled: true
```

**Java 使用代码**：

```java
// 场景 1：仅传入状态码 -> 自动解析 IResultCode.getMessageKey()（即 error.400）
throw new BusinessException(CommonResultCode.BAD_REQUEST);

// 场景 2：显式指定词条键与 {0} 参数占位符
throw new BusinessException(CommonResultCode.CONFLICT)
        .withMessageKey("order.stock.conflict", sku);

// 场景 3：显式自定义提示文案（customMessage = true） -> 严禁被 messageKey 覆盖
throw new BusinessException(CommonResultCode.CONFLICT, "显式自定义风控锁：订单 #888 已被人工冻结")
        .withMessageKey("order.locked");

// 场景 4：JSR-303 DTO 校验注解支持 {i18n:code:defaultMsg} 与 i18n:code 两种写法
public class OrderCheckoutRequest {
    @NotBlank(message = "{i18n:order.customer.required:客户名称不能为空}")
    private String customerName;

    @NotBlank(message = "i18n:order.sku.required")
    private String skuCode;
}
```

- **枚举字典实时联动**：枚举（如 `@EnumAlias("orderPaymentStatus") OrderPaymentStatusEnum`）本地化文案在 `I18nMessageRefreshEvent` 发布时由 `AtengI18nAutoConfiguration` 自动通知 `EnumDictionaryRegistry#clearLocalizedCache(Locale)`，无需人工介入；
- **受管线程池异步透传**：`ateng-boot-core` 内置 `LocaleAsyncContextSnapshotProvider` 自动随 `AsyncUtil` / `ContextCopyingTaskDecorator` 传播 `LocaleContextHolder`，工作线程与主线程语种 100% 一致；
- **Excel 动态表头导出**：`ateng-boot-excel` 的 `I18nHeadWriteHandler` 直接调用 `@Primary DynamicMessageSource`，`@ExcelProperty("{i18n:excel.order.no:订单编号}")` 即插即用。

**边界与防卫约束**：
- **`customMessage` 反覆盖铁律**：当业务代码显式构造了自定义异常文本（`new BusinessException(code, customMsg)` 或 `new BusinessException(customMsg)`）时，`DynamicErrorMessageResolver` 与 `GlobalExceptionHandler` 无条件保留该文案，仅在默认状态码构造或无显式定制消息时执行国际化覆写；
- **静态 ResourceBundle 参数占位符保底**：校验消息 `{i18n:code:defaultMsg}` 未在词库命中时，平滑回落提取 `defaultMsg`，严禁向前端暴露原始花括号模板代码。

---

## 4. SPI 扩展、公共契约与配置定制

除 `I18nScopeResolver` 与 `I18nMessageLoader` 外，`AtengI18nAutoConfiguration` 中所有基础设施组件均标注 `@ConditionalOnMissingBean`，支持按需接管：

| 扩展点类型 | 默认 Bean 实现与名称 | 接管方式与典型定制场景 |
| :--- | :--- | :--- |
| **`I18nScopeResolver`** | `I18nScopeResolver.single(defaultScope)` | 注册自定义 `@Bean`/`@Component`，串联租户（`tenant:<id>`）、应用（`app:<code>`）与语言组层级 |
| **`I18nMessageLoader`** | `NoOpI18nMessageLoader` | 接入 MyBatis-Plus 词库表、Nacos/Apollo 动态配置或远程翻译中心 |
| **`I18nL2CacheStore`** | `RedisI18nL2CacheStore` / 无 Redis 时不装配 | 替换为自定义分布式多级缓存（如 Memcached / 跨机房 KV） |
| **`I18nInvalidationBroadcaster`** | `RedisI18nInvalidationBroadcaster` / `LocalI18nInvalidationBroadcaster` | 替换为 RocketMQ / Kafka / Nacos 广播总线实现跨集群通知 |
| **`LocaleResolver`** | `AtengLocaleResolver` (`localeResolver`) | 如需从 JWT Claims 或用户画像 DB 加载偏好语种，可注册自定义 `LocaleResolver` 覆盖 |
| **`I18nMessageRefreshEvent` 监听** | `ApplicationEvent` 监听器 | 业务监听 `onApplicationEvent(I18nMessageRefreshEvent)` 刷新本地前端模板或静态菜单缓存 |

---

## 5. 生产级非功能边界、故障容错与可观测性

### 5.1 标准化错码表 (`I18nResultCode`)

| 错误码 | 枚举常量 | 默认描述 | 触发场景与处置建议 |
| :--- | :--- | :--- | :--- |
| `68001` | `INVALID_LOCALE_TAG` | 国际化语言标签格式非法 | `validateLocaleTag(...)` 传入空串、非法字符或无法映射有效语种的标签 |
| `68002` | `UNSUPPORTED_LOCALE` | 当前请求语言环境不受系统支持 | 显式校检语种不在允许集合内 |
| `68003` | `INVALID_SCOPE` | 国际化作用域名称非法 | `validateScope(...)` 传入越界长度（> 128）或含空格、特殊注入符号的 Scope |
| `68004` | `MESSAGE_LOAD_FAILED` | 动态国际化词条加载失败 | 外部数据源加载失败（需在自定义 `I18nMessageLoader` 转译并保留原始 `cause`） |
| `68005` | `CACHE_INVALIDATION_FAILED` | 国际化缓存失效广播失败 | 强制模式或自定义失效处理器发生异常中断 |

### 5.2 高并发与容错设计要点

- **虚拟线程无 Carrier Pinning**：`DynamicMessageSource` 的 Key 级加载分段锁及静态 `MessageFormat` 缓存锁 100% 使用 `ConcurrentHashMap` + `ReentrantLock`，在 JDK 21+ 虚拟线程环境下可安全执行外部 DB/HTTP I/O 加载；
- **严格空安全与防缓存雪崩**：`L1 Caffeine` 显式配置最大容量上界 `l1-max-entries` 与 TTL 过期，防止多租户无限增长打爆堆内存；`getEffectiveMessages` 聚合副本不可变且对缺失词条不返回 `null`；
- **全生命周期零残留**：`AtengLocaleResolver` 与 `LocaleAsyncContextSnapshotProvider` 协同 Spring `DispatcherServlet` 与 Core 线程池装饰器在请求/任务退出时自动清理或恢复 `LocaleContextHolder`，杜绝线程复用串语种风险。

---

## 6. 完整配置属性附录 (`ateng.boot.i18n.*`)

以下属性统一定义于 `I18nProperties`（配置前缀 `ateng.boot.i18n`）：

| 属性路径 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `ateng.boot.i18n.enabled` | `boolean` | `true` | 全局开关；设为 `false` 时完整跳过自动装配 |
| `ateng.boot.i18n.default-scope` | `String` | `default` | 缺省或兜底作用域名称 |
| `ateng.boot.i18n.default-locale` | `Locale` | `zh-CN` | 系统全局默认兜底语种 |
| `ateng.boot.i18n.always-use-message-format` | `boolean` | `false` | 无占位符参数时是否依然强制走 `MessageFormat` 解析（影响转义单引号语义） |
| `ateng.boot.i18n.cache.l1-ttl` | `Duration` | `10m` | Caffeine L1 本地词典过期时间（`0` 或负数禁用 TTL） |
| `ateng.boot.i18n.cache.l1-max-entries` | `int` | `1024` | Caffeine L1 最大 `(scope, locale)` 缓存桶容量上界 |
| `ateng.boot.i18n.cache.redis-enabled` | `boolean` | `true` | 是否启用 Redis L2 Hash 缓存（仍受 classpath 与 `StringRedisTemplate` 条件守卫） |
| `ateng.boot.i18n.cache.redis-key-prefix` | `String` | `ateng:i18n:` | Redis L2 Hash 键前缀（完整 Key 形如 `<prefix><scope>:<localeTag>`） |
| `ateng.boot.i18n.cache.l2-ttl` | `Duration` | `1h` | Redis L2 非空词典缓存过期时间 |
| `ateng.boot.i18n.cache.l2-empty-ttl` | `Duration` | `5m` | Redis L2 空哨兵桶过期时间（防缓存穿透） |
| `ateng.boot.i18n.cache.l2-failure-cooldown` | `Duration` | `5s` | Redis L2 访问异常后的熔断冷却窗口 |
| `ateng.boot.i18n.locale-resolver.enabled` | `boolean` | `true` | 是否注册 `AtengLocaleResolver`（`localeResolver` Bean） |
| `ateng.boot.i18n.locale-resolver.query-param-enabled` | `boolean` | `true` | 是否启用 URL Query 语种参数覆盖 |
| `ateng.boot.i18n.locale-resolver.query-param-name` | `String` | `lang` | Query 参数键名 |
| `ateng.boot.i18n.locale-resolver.header-enabled` | `boolean` | `true` | 是否启用 HTTP 请求头语种标识 |
| `ateng.boot.i18n.locale-resolver.header-name` | `String` | `X-Locale` | HTTP 请求头键名 |
| `ateng.boot.i18n.locale-resolver.accept-language-enabled` | `boolean` | `true` | 是否启用浏览器标准 `Accept-Language` 请求头协商 |
| `ateng.boot.i18n.locale-resolver.supported-locales` | `List<Locale>` | `[]` | 允许的语种白名单；为空表示不限制，直接归一化放行 |
| `ateng.boot.i18n.locale-resolver.fallback-to-language` | `boolean` | `true` | 地区不完全匹配时是否降级匹配纯语言码（如 `zh-TW -> zh`） |
| `ateng.boot.i18n.cluster.enabled` | `boolean` | `true` | 是否启用基于 Redis Pub/Sub 的集群实时失效广播 |
| `ateng.boot.i18n.cluster.topic` | `String` | `ateng:i18n:cache:invalidate` | Redis Pub/Sub 失效通知通道主题名 |
| `ateng.boot.i18n.error-resolver.enabled` | `boolean` | `true` | 是否向 `ateng-boot-web` 注册 `DynamicErrorMessageResolver` |
