# ateng-boot-wechat-mp 微信小程序轻量协议底座

> 基于 JDK 17 原生 `HttpClient`（强制 `Redirect.NEVER`）与 Spring 6 `RestClient` 构建的微信小程序服务端轻量协议底座，提供多应用防串号路由、`stable_token` 双层缓存与 CAS 刷新重试、强类型核心接口、受管通用逃生舱、动静隔离多租户热驱逐与低基数 Micrometer 观测，零重型第三方 SDK 绑架且开箱适配 JDK 21+ 虚拟线程。

- **定位**：纯粹的微信开放平台协议网关层，不耦合用户表、持久化实体或 Sa-Token 会话逻辑，独立按需引入（未纳入 `ateng-boot-all`）。
- **版本基线**：JDK 17 LTS（兼容 JDK 21+ 虚拟线程）、Spring Boot `3.3.13`、模块专属状态码号段 `70001 ~ 70999`。
- **关键契约**：`WechatMpTemplate` · `WechatMpConfigRegistry` · `WechatMpConfigProvider` · `WechatMpAccessTokenStore` · `WechatMpConfigEvictedEvent`

---

## 0. 全景能力速查矩阵

### 0.1 `WechatMpTemplate` 编程式主门面（22 个公开方法）

| 能力域 | 方法签名 | 路由与关键语义 |
| :--- | :--- | :--- |
| **访问令牌** | `getAccessToken()` | 默认应用（`default-app-key`）获取有效令牌 |
| **访问令牌** | `getAccessToken(String appKey)` | 指定应用精确路由获取有效令牌（受 `fallback-to-default` 守卫） |
| **访问令牌** | `forceRefreshAccessToken()` | 默认应用强刷令牌（受 `force-refresh-cooldown` 冷却窗保护） |
| **访问令牌** | `forceRefreshAccessToken(String appKey)` | 指定应用强刷令牌（防打爆微信每日 `force_refresh` 配额） |
| **登录换码** | `code2Session(String jsCode)` | 默认应用调用 `GET /sns/jscode2session` |
| **登录换码** | `code2Session(String appKey, String jsCode)` | 指定应用调用 `GET /sns/jscode2session`，内存保留原始 `sessionKey`、`toString()` 自动掩码 |
| **手机号换取** | `getPhoneNumber(String phoneCode)` | 默认应用调用新版 `POST /wxa/business/getuserphonenumber` |
| **手机号换取** | `getPhoneNumber(String appKey, String phoneCode)` | 指定应用换取手机号，默认开启 `watermark.appid` Fail-Closed 强校验 |
| **无限制小程序码** | `getUnlimitedQrCode(WechatMpQrCodeRequest request)` | 默认应用调用 `POST /wxa/getwxacodeunlimit` |
| **无限制小程序码** | `getUnlimitedQrCode(String appKey, WechatMpQrCodeRequest request)` | 指定应用生成二进制图片，流式限额防 OOM 并执行 JSON 错误体双嗅探 |
| **订阅消息** | `sendSubscribeMessage(WechatMpSubscribeMessageRequest request)` | 默认应用调用 `POST /cgi-bin/message/subscribe/send` |
| **订阅消息** | `sendSubscribeMessage(String appKey, WechatMpSubscribeMessageRequest request)` | 指定应用发送订阅消息，扁平 `Map<String, String>` 自动封装 `{"value": "..."}` |
| **受管逃生舱** | `postJsonWithAccessToken(String path, Object body)` | 默认应用受管 POST JSON（自动注入 `access_token` 与单次 CAS 重试） |
| **受管逃生舱** | `postJsonWithAccessToken(String appKey, String path, Object body)` | 指定应用受管 POST JSON（拦截绝对协议、路径穿越与手传 `access_token`） |
| **受管逃生舱** | `getWithAccessToken(String path, Map<String, String> queryParams)` | 默认应用受管 GET 调用（自动注入 `access_token` 与单次 CAS 重试） |
| **受管逃生舱** | `getWithAccessToken(String appKey, String path, Map<String, String> queryParams)` | 指定应用受管 GET 调用（拦截非法路径与手传 `access_token`） |
| **配置与热驱逐** | `resolveAppConfigByAppId(String appId)` | 按微信平台 `appId` 反向解析可用应用配置（动态优先，回退静态） |
| **配置与热驱逐** | `hasApp(String appKey)` | 判断逻辑 `appKey` 是否存在于静态配置或动态 SPI 中 |
| **配置与热驱逐** | `evictConfig(String appKey)` | 驱逐指定 `appKey` 动态缓存并默认联动失效对应 `appId` 访问令牌 |
| **配置与热驱逐** | `evictConfig(String appKey, boolean evictAccessToken)` | 驱逐指定 `appKey` 动态缓存，按需决定是否联动失效访问令牌 |
| **配置与热驱逐** | `evictByAppId(String appId)` | 按微信平台 `appId` 反向驱逐动态缓存并联动失效访问令牌 |
| **配置与热驱逐** | `evictAllDynamicConfigs()` | 全量清空动态正负缓存与反向索引，完整保留静态 YAML 配置 |

### 0.2 模型、枚举、注册表、SPI、事件与指标

| 分类 | 核心类型 | 职责与核心契约 |
| :--- | :--- | :--- |
| **不可变/请求模型** | `WechatMpAppConfig` | 应用配置模型（校验非空及禁止空白/控制字符/`:`，`toString()` 掩码 `appSecret`） |
| **不可变/请求模型** | `WechatMpSessionResult` | `openId`、`unionId`、`sessionKey`（内存明文、`toString()` 掩码为 `***`） |
| **不可变/请求模型** | `WechatMpPhoneInfo` | `phoneNumber`、`purePhoneNumber`、`countryCode`、`watermarkAppId`、`watermarkTimestamp`（`toString()` 自动脱敏） |
| **不可变/请求模型** | `WechatMpQrCodeRequest` | 链式参数模型（`scene` 1~32 合法字符、`width` `[280,1280]`、`page` 禁 `/` 开头与 `?`），含不可变 `RgbColor`（分量 `[0,255]`） |
| **不可变/请求模型** | `WechatMpQrCodeResult` | 二进制防御性拷贝，`toBase64()` / `toDataUri()` 视图，`toString()` 仅输出类型与长度 |
| **不可变/请求模型** | `WechatMpSubscribeMessageRequest` | 链式 `addData(key, value)`，序列化期自动封装为微信 `{"key": {"value": "..."}}` |
| **强类型枚举** | `WechatMpEnvVersion` | 实现 `IBaseEnum<String>`：`RELEASE("release")`、`TRIAL("trial")`、`DEVELOP("develop")` |
| **强类型枚举** | `WechatMpMiniprogramState` | 实现 `IBaseEnum<String>`：`DEVELOPER("developer")`、`TRIAL("trial")`、`FORMAL("formal")` |
| **多应用注册表** | `WechatMpConfigRegistry` | 动静隔离命名注册表（动态 SPI 优先、有界 LRU+TTL 正负缓存、64 分片 Single-Flight `ReentrantLock`） |
| **扩展点 SPI** | `WechatMpConfigProvider` | 动态应用配置供给：`findByKey`、`findByAppId`（可选）、`evict` / `evictAll` 通知钩子 |
| **扩展点 SPI** | `WechatMpAccessTokenProvider` | 令牌获取与 CAS 刷新契约（默认 `DefaultWechatMpAccessTokenProvider`） |
| **扩展点 SPI** | `WechatMpAccessTokenStore` | 令牌与冷却存储契约（默认 `InMemoryWechatMpAccessTokenStore`；有 Redis 时自动装配 `RedisWechatMpAccessTokenStore`） |
| **扩展点 SPI** | `WechatMpConfigEvictBroadcaster` | 配置驱逐广播契约（默认 `LocalWechatMpConfigEvictBroadcaster`；有 Redis 且开启 `evict-pub-sub-enabled` 时装配 `RedisWechatMpConfigEvictBroadcaster`） |
| **扩展点 SPI** | `WechatMpMetricsRecorder` | 指标记录契约（无 Micrometer 时为 `noop`；有 `MeterRegistry` 时自动装配 `WechatMpMetrics`） |
| **领域事件** | `WechatMpConfigEvictedEvent` | 零凭据 Spring 事件，仅含 `appKey`、`appId`、`clearAll`、`accessTokenEvicted`、`fromCluster` |
| **低基数指标** | `WechatMpMetrics` | `ateng.wechat.mp.requests`、`ateng.wechat.mp.request.duration`、`ateng.wechat.mp.config.cache`；Tag 仅限 `operation`、`outcome`、`app_source`（`static`/`dynamic`） |

### 0.3 专属状态码（`WechatMpResultCode`，号段 `70001 ~ 70999`）

| 错误码 | 枚举名 | 默认消息 / 微信原生错误码映射 |
| :---: | :--- | :--- |
| `70001` | `INVALID_PARAMETER` | 请求参数缺失或超出微信小程序协议约束 |
| `70002` | `APP_NOT_FOUND` | 未找到指定微信小程序应用配置 |
| `70003` | `APP_DISABLED` | 微信小程序应用配置已停用 |
| `70004` | `CONFIG_INVALID` | 微信小程序应用或基础地址配置非法（含 `prod` 非 HTTPS 启动阻断） |
| `70005` | `ACCESS_TOKEN_FETCH_FAILED` | 获取或刷新微信小程序访问令牌失败 |
| `70006` | `CODE2SESSION_FAILED` | 微信小程序登录凭证换码失败 |
| `70007` | `PHONE_NUMBER_FETCH_FAILED` | 获取微信小程序手机号失败或 `watermark.appid` 水印归属校验不通过 |
| `70008` | `QRCODE_GENERATE_FAILED` | 生成微信小程序码失败、响应返回 JSON 错误体或超出 `max-response-size` 上限 |
| `70009` | `SUBSCRIBE_MESSAGE_SEND_FAILED` | 发送微信小程序订阅消息失败 |
| `70010` | `WECHAT_API_ERROR` | 微信开放接口返回业务错误（含受管逃生舱接口报错） |
| `70011` | `HTTP_INVOCATION_FAILED` | 调用微信接口网络异常、超时或遭遇 `3xx` 非法重定向 |
| `70012` | `RATE_LIMITED` | 触发微信接口频率限制（自动映射微信原生 `45009`、`45011`、`40243`） |

> 业务接口命中微信原生 `40001`、`40014`、`42001` 令牌失效错误码且 `retry-on-invalid-token: true` 时，主门面会自动携带旧令牌执行一次 CAS 代际刷新并重试请求，严禁无界重试。

---

## 1. Maven 依赖接入与 3 分钟快速开始

### 1.1 引入依赖

**推荐方式（导入 `ateng-boot-bom` 统一锁版）**：

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>io.github.atengk</groupId>
            <artifactId>ateng-boot-bom</artifactId>
            <version>1.2.2</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency>
        <groupId>io.github.atengk</groupId>
        <artifactId>ateng-boot-wechat-mp</artifactId>
    </dependency>
    <!-- 可选增强：引入后自动切换 Redis 分布式令牌存储与 Pub/Sub 热驱逐集群广播 -->
    <!--
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-data-redis</artifactId>
    </dependency>
    -->
    <!-- 可选增强：存在 MeterRegistry 时自动上报低基数 Micrometer 指标 -->
    <!--
    <dependency>
        <groupId>io.micrometer</groupId>
        <artifactId>micrometer-core</artifactId>
    </dependency>
    -->
</dependencies>
```

**独立引入方式（未导入 BOM 时显式指定版本）**：

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-wechat-mp</artifactId>
    <version>1.2.2</version>
</dependency>
```

### 1.2 最小可运行配置（提炼自 `ateng-boot-sample-wechat-mp`）

```yaml
ateng:
  boot:
    wechat:
      mp:
        enabled: true
        default-app-key: mall
        fallback-to-default: false
        api-base-url: https://api.weixin.qq.com
        connect-timeout: 5s
        read-timeout: 10s
        apps:
          mall:
            app-id: YOUR_WECHAT_MP_APP_ID
            app-secret: YOUR_WECHAT_MP_APP_SECRET
            enabled: true
```

### 1.3 最小调用示例（提炼自 `WechatMpAuthController`）

```java
WechatMpSessionResult session = wechatMpTemplate.code2Session(request.getJsCode());
MiniProgramLoginVO vo = MiniProgramLoginVO.builder()
        .appKey(properties.getDefaultAppKey())
        .openId(session.getOpenId())
        .unionId(session.getUnionId())
        .sessionKeyPresent(StringUtils.hasText(session.getSessionKey()))
        .build();
return Result.success(vo);
```

---

## 2. 架构拓扑与核心请求链路

```mermaid
flowchart LR
    CALLER["业务 Controller 或 Service"] --> TMPL["WechatMpTemplate (主门面)"]
    TMPL --> REG["WechatMpConfigRegistry (动静隔离注册表)"]
    REG --> SPI["WechatMpConfigProvider SPI (动态租户)"]
    REG --> YAML["静态 YAML Apps"]
    TMPL --> TP["DefaultWechatMpAccessTokenProvider (64 分片 ReentrantLock)"]
    TP --> TS["WechatMpAccessTokenStore (Memory 或 Redis Lua)"]
    TMPL --> HTTP["WechatMpHttpClient (JDK HttpClient Redirect.NEVER)"]
    HTTP --> WX["微信开放平台 API"]
    REG --> BR["WechatMpConfigEvictBroadcaster (Local 或 Redis Pub/Sub)"]
    BR --> EVT["WechatMpConfigEvictedEvent (零凭据事件)"]
    TMPL --> MET["WechatMpMetrics (低基数 Tag)"]
```

- **可选依赖零类加载污染**：`RedisWechatMpAccessTokenStore`、`RedisWechatMpConfigEvictBroadcaster`、`RedisMessageListenerContainer` 与 `WechatMpMetrics` 均通过字符串类名条件注解隔离，缺少 Redis 或 Micrometer 依赖时平滑退化为单机内存与 `noop`。
- **虚拟线程友好**：动态配置 Single-Flight 加载、静态变更与访问令牌本地互斥全面采用 `ReentrantLock`（无 `synchronized` 阻塞点），杜绝 JDK 21+ Carrier Pinning。

---

## 3. 核心能力场景实战

以下各场景配置与代码均 1:1 提取自 [ateng-boot-sample-wechat-mp](../ateng-boot-samples/ateng-boot-sample-wechat-mp/README.md)，按“专属配置 + 真实代码 + 机制边界”三要素就近闭环。

### 3.1 登录换码与新版手机号换取（水印强校验 + 展示脱敏）

**专属配置**：

```yaml
ateng:
  boot:
    wechat:
      mp:
        phone:
          verify-watermark-app-id: true
```

**真实调用代码（源自 `WechatMpAuthController` 与 `BoundPhoneVO`）**：

```java
@PostMapping("/code2session")
public Result<MiniProgramLoginVO> code2Session(@Valid @RequestBody Code2SessionRequest request) {
    String effectiveAppKey = resolveEffectiveAppKey(request.getAppKey());
    WechatMpSessionResult session = StringUtils.hasText(request.getAppKey())
            ? wechatMpTemplate.code2Session(request.getAppKey(), request.getJsCode())
            : wechatMpTemplate.code2Session(request.getJsCode());
    return Result.success(MiniProgramLoginVO.builder()
            .appKey(effectiveAppKey)
            .openId(session.getOpenId())
            .unionId(session.getUnionId())
            .sessionKeyPresent(StringUtils.hasText(session.getSessionKey()))
            .build());
}

@PostMapping("/phone-number")
public Result<BoundPhoneVO> getPhoneNumber(@Valid @RequestBody PhoneNumberRequest request) {
    String effectiveAppKey = resolveEffectiveAppKey(request.getAppKey());
    WechatMpPhoneInfo phoneInfo = StringUtils.hasText(request.getAppKey())
            ? wechatMpTemplate.getPhoneNumber(request.getAppKey(), request.getPhoneCode())
            : wechatMpTemplate.getPhoneNumber(request.getPhoneCode());
    return Result.success(BoundPhoneVO.builder()
            .appKey(effectiveAppKey)
            .phoneNumber(phoneInfo.getPhoneNumber())
            .purePhoneNumber(phoneInfo.getPurePhoneNumber())
            .countryCode(phoneInfo.getCountryCode())
            .watermarkAppId(phoneInfo.getWatermarkAppId())
            .watermarkTimestamp(phoneInfo.getWatermarkTimestamp())
            .build());
}
```

> `BoundPhoneVO` 的 `phoneNumber` 与 `purePhoneNumber` 标注 `@FieldSensitive(SensitiveType.MOBILE_PHONE)`，遵循“内存真明文、Jackson 序列化期动态掩码”契约。

**机制与生产边界**：
- `verify-watermark-app-id: true` 时，响应中 `watermark.appid` 缺失或与当前请求的 `appId` 不一致将立即 Fail-Closed 抛出 `WechatMpException(70007)`，杜绝跨租户手机号凭证复用。
- 严禁把 `sessionKey` 下发至小程序前端或明文写入日志；本底座 `WechatMpSessionResult.toString()` 强制掩码 `sessionKey` 为 `***`。

### 3.2 无限制小程序码与订阅消息下发

**专属配置**：

```yaml
ateng:
  boot:
    wechat:
      mp:
        qrcode:
          max-response-size: 2MB
```

**真实调用代码（源自 `WechatMpMarketingController`）**：

```java
WechatMpQrCodeRequest qrRequest = WechatMpQrCodeRequest.of(request.getScene())
        .setPage(request.getPage())
        .setCheckPath(request.getCheckPath())
        .setEnvVersion(request.getEnvVersion())
        .setWidth(request.getWidth())
        .setIsHyaline(request.getIsHyaline());
if (request.getLineColorR() != null
        && request.getLineColorG() != null
        && request.getLineColorB() != null) {
    qrRequest.setAutoColor(false)
            .setLineColor(WechatMpQrCodeRequest.RgbColor.of(
                    request.getLineColorR(),
                    request.getLineColorG(),
                    request.getLineColorB()
            ));
}
WechatMpQrCodeResult result = StringUtils.hasText(request.getAppKey())
        ? wechatMpTemplate.getUnlimitedQrCode(request.getAppKey(), qrRequest)
        : wechatMpTemplate.getUnlimitedQrCode(qrRequest);

WechatMpSubscribeMessageRequest notice = WechatMpSubscribeMessageRequest
        .of(request.getToUser(), request.getTemplateId())
        .setPage(request.getPage())
        .setMiniprogramState(request.getMiniprogramState())
        .setLang("zh_CN")
        .addData("character_string1", request.getOrderNo())
        .addData("thing2", request.getExpressCompany())
        .addData("character_string3", request.getTrackingNo());
wechatMpTemplate.sendSubscribeMessage(notice);
```

**机制与生产边界**：
- `WechatMpQrCodeRequest.validate()` 前置拦截非法 `scene` 字符、超出 `32` 位长度、越界 `width`（仅允许 `280 ~ 1280`）以及以 `/` 开头或含 `?` 的 `page`。
- `postForBinary` 流式读取响应字节并按 `qrcode.max-response-size` 即时熔断防 OOM；同时对 `Content-Type` 与首字节 `'{'` 执行双重嗅探，把微信在 HTTP 200 下返回 JSON 错误体的情形准确转译为 `70008` 业务异常。
- 订阅消息调用方只需通过扁平 `addData(key, value)` 填充参数，底座序列化期自动封装为微信协议要求的 `{"key": {"value": "..."}}`。

### 3.3 访问令牌双层治理与受管通用逃生舱

**专属配置**：

```yaml
ateng:
  boot:
    wechat:
      mp:
        token:
          use-stable-token: true
          refresh-ahead: 5m
          force-refresh-cooldown: 30s
          redis-failure-cooldown: 5s
          key-prefix: "ateng:wechat:mp:token:"
          lock-timeout: 15s
          lock-wait: 3s
          max-in-memory-size: 1000
          retry-on-invalid-token: true
```

**真实调用代码（源自 `WechatMpGatewayController`）**：

```java
String rawScheme = wechatMpTemplate.postJsonWithAccessToken("/wxa/generatescheme", payload);
String rawTemplates = wechatMpTemplate.getWithAccessToken("/wxaapi/newtmpl/gettemplate", Map.of());
String token = wechatMpTemplate.getAccessToken();
String refreshed = wechatMpTemplate.forceRefreshAccessToken();
```

**机制与生产边界**：
- 默认优先调用微信官方 `POST /cgi-bin/stable_token`；切换 `use-stable-token: false` 可平滑回退旧版 `GET /cgi-bin/token`。
- 本地采用 64 分片 `ReentrantLock`，集群存在 `StringRedisTemplate` 时自动启用 `SET NX PX` + Lua 原子解锁，Token 键为纯字符串，独立 `30s` 冷却键防止并发 `force_refresh` 打爆每日配额。
- Redis 运行期异常触发 `redis-failure-cooldown`（默认 `5s`）Fail-Open 冷却降级，避免每次请求重复卡死在网络超时上。
- 受管逃生舱（`postJsonWithAccessToken` / `getWithAccessToken`）强制要求 `path` 以单个 `'/'` 开头，拦截 `://`、`..`、`\`、`#`、控制字符与手传 `access_token` 参数，并自动享受单次 CAS 失效重试。

### 3.4 多应用防串号路由、动态 SPI 与集群热驱逐

**专属配置**：

```yaml
ateng:
  boot:
    wechat:
      mp:
        fallback-to-default: false
        registry:
          dynamic-cache-max-size: 256
          dynamic-cache-ttl: 5m
          negative-cache-ttl: 30s
          evict-pub-sub-enabled: true
          evict-topic: ateng:wechat:mp:config:evict
```

**真实调用代码（源自 `WechatMpTenantAppController` 与 `InMemoryTenantWechatMpConfigProvider`）**：

```java
@Component
public class InMemoryTenantWechatMpConfigProvider implements WechatMpConfigProvider {
    @Override
    public Optional<WechatMpAppConfig> findByKey(String appKey) {
        return Optional.ofNullable(store.get(appKey));
    }

    @Override
    public Optional<WechatMpAppConfig> findByAppId(String appId) {
        return store.values().stream()
                .filter(config -> appId.equals(config.getAppId()))
                .findFirst();
    }
}

// 变更租户配置后精确热驱逐并联动失效访问令牌
wechatMpTemplate.evictConfig(config.getAppKey(), true);
// 或按微信平台 AppId 反向驱逐
wechatMpTemplate.evictByAppId(appId);
// 或全量清空动态缓存（完整保留静态 YAML 应用）
wechatMpTemplate.evictAllDynamicConfigs();
```

**机制与生产边界**：
- 注册表解析严格遵循“动态 SPI 优先、未命中回退静态 YAML”；`fallback-to-default` 默认 `false`，双参方法传入空 `appKey` 时直接报错而非静默串号至默认应用，显式非空 `appKey` 永远精确匹配。
- 驱逐动作默认联动失效对应 `appId` 的访问令牌、回调 `WechatMpConfigProvider#evict` 钩子并发布零凭据 `WechatMpConfigEvictedEvent`；引入 Redis 且开启 `evict-pub-sub-enabled: true` 时通过 Redis Pub/Sub 跨实例广播，`nodeId` 自环卫语句保证本机不重复消费，`fromCluster=true` 杜绝广播风暴。
- `evictAllDynamicConfigs()` 物理隔离动静集合，只清空动态正负缓存与动态反向索引，不会误删静态 YAML 配置。

---

## 4. 企业级扩展 SPI、安全护栏与生产边界

- **传输安全与代理**：`WechatMpHttpClient` 强制使用 `HttpClient.Redirect.NEVER` 物理禁止 `3xx` 跟随且不泄露 `Location`；在 `prod` Profile 下默认阻断非 HTTPS 自定义 `api-base-url` 启动（除非显式设置 `allow-insecure-base-url-in-prod: true`）；企业内网出站支持 HTTP 正向代理 Basic 鉴权（`ateng.boot.wechat.mp.proxy.*`，纯 JDK `HttpClient` 不支持 SOCKS 代理）。
- **四层零凭据泄露防线**：异常消息与网络错误日志自动脱敏 `appSecret`、`access_token`、`session_key` 及代理密码；模型 `toString()` 自动掩码；领域事件 `WechatMpConfigEvictedEvent` 零凭据字段；示例 Controller VO 禁止回吐明文 `sessionKey`、`appSecret` 与完整令牌。
- **低基数观测防爆炸**：Micrometer 指标 Tag 键严格限定于 `operation`、`outcome`、`app_source`（仅 `static` / `dynamic`），严禁将 `appId`、`appKey` 或 `openId` 打入 Tag。
- **常见扩展入口**：实现 `WechatMpConfigProvider` 接入数据库或 Nacos 多租户表；声明自定义 `WechatMpAccessTokenStore` 或 `WechatMpConfigEvictBroadcaster` Bean 自动覆盖默认装配；通过 `@EventListener` 订阅 `WechatMpConfigEvictedEvent` 做本地审计或监控。
- **关联文档与决策真源**：
  - 1:1 可运行双模沙箱：[ateng-boot-sample-wechat-mp](../ateng-boot-samples/ateng-boot-sample-wechat-mp/README.md)
  - 领域统一词汇表：[CONTEXT.md](./CONTEXT.md)
  - 架构决策记录：[ADR-0121](../docs/adr/0121-wechat-mp-lightweight-protocol-and-stable-token-architecture.md)

---

## 5. 全量配置参考附录（`ateng.boot.wechat.mp.*`）

| 属性键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `ateng.boot.wechat.mp.enabled` | `boolean` | `true` | 是否启用微信小程序协议底座自动装配 |
| `ateng.boot.wechat.mp.default-app-key` | `String` | `null` | 单参便捷重载使用的默认逻辑应用键 |
| `ateng.boot.wechat.mp.fallback-to-default` | `boolean` | `false` | 双参方法传入空 `appKey` 时是否回退至 `default-app-key` |
| `ateng.boot.wechat.mp.api-base-url` | `String` | `https://api.weixin.qq.com` | 微信开放平台 API 基础地址（禁 `userinfo` 与查询串） |
| `ateng.boot.wechat.mp.allow-insecure-base-url-in-prod` | `boolean` | `false` | 是否允许在 `prod` Profile 下使用非 HTTPS 自定义 `api-base-url` |
| `ateng.boot.wechat.mp.connect-timeout` | `Duration` | `5s` | 出站 HTTP 连接建立超时时间 |
| `ateng.boot.wechat.mp.read-timeout` | `Duration` | `10s` | 出站 HTTP 响应读取超时时间 |
| `ateng.boot.wechat.mp.proxy.enabled` | `boolean` | `false` | 是否启用企业 HTTP 正向代理 |
| `ateng.boot.wechat.mp.proxy.host` | `String` | `null` | 代理服务器主机名或 IP |
| `ateng.boot.wechat.mp.proxy.port` | `int` | `8080` | 代理服务器端口 |
| `ateng.boot.wechat.mp.proxy.username` | `String` | `null` | 代理 Basic 鉴权用户名（可选） |
| `ateng.boot.wechat.mp.proxy.password` | `String` | `null` | 代理 Basic 鉴权密码（可选，`toString()` 掩码） |
| `ateng.boot.wechat.mp.registry.dynamic-cache-max-size` | `int` | `1024` | 动态配置正/负缓存最大条目上限 |
| `ateng.boot.wechat.mp.registry.dynamic-cache-ttl` | `Duration` | `5m` | 动态配置正缓存存活时长 |
| `ateng.boot.wechat.mp.registry.negative-cache-ttl` | `Duration` | `30s` | 动态配置未命中负缓存存活时长 |
| `ateng.boot.wechat.mp.registry.evict-pub-sub-enabled` | `boolean` | `true` | 存在可选 Redis 时是否启用配置热驱逐集群广播 |
| `ateng.boot.wechat.mp.registry.evict-topic` | `String` | `ateng:wechat:mp:config:evict` | Redis Pub/Sub 配置热驱逐广播主题 |
| `ateng.boot.wechat.mp.token.use-stable-token` | `boolean` | `true` | 是否优先使用 `POST /cgi-bin/stable_token` |
| `ateng.boot.wechat.mp.token.refresh-ahead` | `Duration` | `5m` | 令牌提前刷新缓冲时长 |
| `ateng.boot.wechat.mp.token.force-refresh-cooldown` | `Duration` | `30s` | 同一 `appId` 触发强刷的最小冷却窗口 |
| `ateng.boot.wechat.mp.token.redis-failure-cooldown` | `Duration` | `5s` | Redis 故障后 Fail-Open 降级到本地缓存的冷却窗口 |
| `ateng.boot.wechat.mp.token.key-prefix` | `String` | `ateng:wechat:mp:token:` | Redis 令牌缓存与冷却键统一前缀 |
| `ateng.boot.wechat.mp.token.lock-timeout` | `Duration` | `15s` | 分布式刷新互斥锁持有超时时间 |
| `ateng.boot.wechat.mp.token.lock-wait` | `Duration` | `3s` | 分布式刷新互斥锁最大等待时间 |
| `ateng.boot.wechat.mp.token.max-in-memory-size` | `int` | `1000` | 本地内存令牌缓存最大容量上限 |
| `ateng.boot.wechat.mp.token.retry-on-invalid-token` | `boolean` | `true` | 业务接口命中 `40001`/`40014`/`42001` 时是否自动执行单次 CAS 刷新重试 |
| `ateng.boot.wechat.mp.qrcode.max-response-size` | `DataSize` | `2MB` | 小程序码响应体最大字节上限（超限立即中止读取防 OOM） |
| `ateng.boot.wechat.mp.phone.verify-watermark-app-id` | `boolean` | `true` | 是否强校验手机号响应 `watermark.appid` 与当前请求 `appId` 一致 |
| `ateng.boot.wechat.mp.apps.<appKey>.app-id` | `String` | `null` | 静态单应用微信小程序唯一 AppId |
| `ateng.boot.wechat.mp.apps.<appKey>.app-secret` | `String` | `null` | 静态单应用微信小程序 AppSecret（`toString()` 掩码） |
| `ateng.boot.wechat.mp.apps.<appKey>.enabled` | `boolean` | `true` | 是否启用该静态小程序应用配置 |
