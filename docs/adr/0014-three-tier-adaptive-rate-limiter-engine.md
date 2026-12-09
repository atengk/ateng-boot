# 14. 基于三级自适应 SPI 架构的接口限流防刷引擎架构决策

## 背景与痛点

在高并发 Web 系统与微服务对外接口中，突发高流量、恶意高频脚本爬取或滥用请求是造成系统资源耗尽、数据库连接池打满及服务雪崩的头号风险。但在传统落地限流防刷时，架构常面临以下困境：

1. **依赖膨胀与零外部依赖基线冲突 (Dependency Bloat vs Zero-Bloat Invariant)**：
   - 业界单机限流多深度绑定 Google Guava 的 `RateLimiter` 或 Caffeine，或强制引入 Sentinel 等重量级流量防护套件；
   - 对轻量级单体系统或微服务底座而言，强行引入第三方大包严重违背了 [ADR-0011](./0011-zero-bloat-and-co-located-utilities.md) 恪守的“零全量外部依赖与 100% 依托 JDK 17 原生能力”的设计心智；
2. **分布式环境与单机环境架构割裂 (Fragmented Implementation Models)**：
   - 部分方案单机使用一套计数逻辑，分布式又换用另一套全然不同的中间件接口，开发者使用成本高，环境切换时易出现不一致行为；
3. **限流维度单一难以应对复合黑产防护 (Rigid Dimension Limitation)**：
   - 传统限流注解通常仅支持粗粒度的全局方法限流或单一 IP 限流，缺乏用户（User ID）、多租户（Tenant ID）与自定义业务参数（SpEL 表达式）的灵活动态组合能力。

---

## 核心架构与决策内容

经架构质询与严格推演，`ateng-boot` 正式确立 **基于三级自适应 SPI 架构的接口限流防刷引擎**，内聚于 `ateng-boot-web` 运行时中（包路径 `io.github.atengk.boot.web.ratelimit.*`）。

```mermaid
flowchart TD
    subgraph ClientReq["客户端请求"]
        Req["HTTP POST /api/v1/resource\n(携带请求头与业务参数)"]
    end

    subgraph AspectLayer["RateLimiterAspect 切面拦截"]
        CheckAnn{"方法是否标记\n@RateLimiter"}
        ResolveKey["解析限流键\n(LimitType: DEFAULT/IP/USER\n+ SpEL 业务键复合拼接)"]
        TryAcquire{"调用 RateLimiterStore\ntryAcquire(key, count, time, unit)"}
        Reject["设置 HTTP 响应头 Retry-After\n抛出 BusinessException(TOO_MANY_REQUESTS)"]
    end

    subgraph StoreLayer["存储 SPI 契约与三级自适应 (RateLimiterStore)"]
        direction TB
        RedissonStore["RedissonRateLimiterStore\n(Tier 1: RedissonClient RRateLimiter 原生集群令牌桶)"]
        RedisStore["RedisRateLimiterStore\n(Tier 2: StringRedisTemplate + 原子令牌桶 Lua 脚本)"]
        MemStore["InMemoryRateLimiterStore\n(Tier 3: 纯 JDK 17 AtomicLong 无锁原子令牌桶)"]
    end

    subgraph Execution["业务与异常处理"]
        BizRun["执行目标 Controller 业务方法"]
        GlobalEx["GlobalExceptionHandler 统一安全转译\n(HTTP 200 + code: 429 Result 契约)"]
    end

    Req --> CheckAnn
    CheckAnn -->|是| ResolveKey
    ResolveKey --> TryAcquire
    TryAcquire -->|容器存在 RedissonClient| RedissonStore
    TryAcquire -->|未命中 Redisson 但存在 Redis| RedisStore
    TryAcquire -->|未命中分布式中间件 / 单机开发| MemStore
    TryAcquire -->|获取令牌成功 / 未超限| BizRun
    TryAcquire -->|获取令牌失败 / 达到阈值| Reject
    Reject --> GlobalEx
```

### 1. 存储 SPI 与三级自适应条件装配 (Three-Tier Adaptive Store)
定义纯净的限流操作 SPI：
```java
public interface RateLimiterStore {
    boolean tryAcquire(String key, long count, long time, TimeUnit unit);
}
```
- **Tier 1 生产分布式最优选（RedissonRateLimiterStore）**：
  - 基于 Redisson 官方客户端 `RRateLimiter`，原生享有分布式集群环境下的精确令牌桶算法与自动过期机制；
- **Tier 2 轻量级分布式扩展（RedisRateLimiterStore）**：
  - 在未命中 Redisson 但存在 `StringRedisTemplate` 时自动激活；
  - 基于内聚的原子令牌桶 Lua 脚本，单 Key 记录当前可用令牌数与上次刷新时间戳，单次网络往返（RTT）完成时间换算与扣减，内存占用极小；
- **Tier 3 默认单机保底兜底（InMemoryRateLimiterStore）**：
  - 基于纯 JDK 17 原生 `AtomicLong` 与 `ConcurrentHashMap`，绝不引入 Guava 或 Caffeine；
  - 采用无锁原子时间换算算法模拟令牌桶补充，加锁路径零全局锁争用，辅以软容量防护与惰性过期清理，杜绝内存泄漏；
  - 在无任何外部依赖时开箱即用；
- **用户自定义全量退让**：宿主工程显式注入任何自定义 `RateLimiterStore` Bean 时，三级自动装配全量自动退让。

### 2. 令牌桶全链路模型统一 (Unified Token Bucket Semantics)
- 全层级统一坚持 **令牌桶算法 (Token Bucket)**：从单机 Tier 3 到分布式 Tier 2、Tier 1 保持完全一致的流量整型心智；
- 相比滑动窗口计数器，令牌桶在具备同等精度的同时，原生支持应对受控的突发脉冲流量，并平滑将其整型输出。

### 3. 限流维度枚举与 SpEL 复合组合策略 (Composite Limiting Dimensions)
- 注解提供 `limitType` 属性，支持 `LimitType` 枚举：
  - `DEFAULT`：以目标方法（Class + Method）或 Request URI 为限流维度；
  - `IP`：依托 `IpUtil.getClientIp()` 按客户端 IP 维度限流；
  - `USER`：依托 `UserContextHolder.getUserId()` 按当前登录操作人维度限流；
- 注解提供 `key` 属性，支持 Spring 原生 SpEL 表达式（如 `@RateLimiter(key = "#dto.tenantId")`）；
- 当同时配置 `limitType` 与 `key` 时，系统自动合成复合限流键（如 `rate_limit:ip:tenant_1001:...`），无缝满足多租户与高阶业务防刷需求。

### 4. 显式契约与标准 HTTP 协商兼顾 (Result Contract & Protocol Standard)
- 在 `CommonResultCode` 统一扩充 `TOO_MANY_REQUESTS(429, "访问过于频繁，请稍后再试")`；
- 超限拦截时切面抛出受控 `BusinessException(CommonResultCode.TOO_MANY_REQUESTS)`，由 `GlobalExceptionHandler` 转译为规范的 `Result<Void>`；
- 切面在抛出异常前通过 `ServletUtil.getResponse()` 写入标准响应头 `Retry-After: <seconds>`，既满足前后端统一业务错误码契约（[ADR-0004](./0004-http-200-with-business-code-and-exception-masking.md)），又兼容标准 HTTP 客户端重试协议。

### 5. Redisson 限流键族空闲过期 TTL 治理演进 (#1194)
- **背景与权衡**：Tier 2（`RedisRateLimiterStore`）与 Tier 3（`InMemoryRateLimiterStore`）均按 `window * 2` 自动淘汰空闲桶，但 Tier 1（`RedissonRateLimiterStore`）仅调用 `trySetRate` 与 `tryAcquire`，在 `LimitType.IP`/`USER` 高基数场景下会导致 Redisson 键族（`{key}`、`:value`、`:permits`）长期滞留 `ttl = -1`。
- **决策**：
  - 在 `tryAcquire` 之后（确保相关底层键已创建）调用 `RRateLimiter.expireAsync(Duration)` 刷新滑动空闲 TTL；
  - 默认策略采用 `max(window * 2, minIdleTtl)`（`minIdleTtl` 默认 `60s`，设为 `0s` 可退化为纯 `window * 2`），既保障长窗口随动回收又防止 1s 短窗口高频重建元数据；通过 `ateng.boot.web.ratelimit.idle-ttl` 支持显式覆写（正值至少保护 `window`，设为 `0s` 或负值关闭）；
  - 对 `expireAsync` 返回的 `RFuture` 判空并将续期失败降噪为非致命日志，绝不逆转已完成的限流判定或干扰 `failOpen` 语义。

### 6. HTTP 请求头限流维度 (`LimitType.HEADER`) 与只读请求头 SpEL 演进 (#1222)
- **背景与痛点**：开放平台网关、第三方 App 集成场景通常需要按调用方应用标识头（如 `X-App-Key` / `X-App-Id`）实施接入层限流。由于 `RateLimiterAspect`（`ORDER = +200`）早于 `ApiSignAspect`（`ORDER = +400`）执行，此时 `TenantContextHolder` 尚未由验签主体注入，`TENANT` / `USER` 维度无法直接按外部应用键限流，且旧版 SpEL 上下文仅暴露方法参数名而无法读取 HTTP 请求头。
- **决策**：
  - **新增 `LimitType.HEADER` 与 `@RateLimiter(headerName)`**：当 `limitType = LimitType.HEADER` 时要求显式声明非空 `headerName`，缺失 `headerName` 属于服务端注解误配，立即 Fail-Fast 抛出 `BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR)`；
  - **键空间防碰撞与大 Key 安全防御**：正常限流键按 `{prefix}header:{lowercaseHeaderName}:{sanitizedHeaderValue}` 组装，避免不同请求头在相同值域下互相冲突；对请求头值执行 `trim()`、剥离控制字符与替换冒号 `:`，且长度超过 `64` 字符时自动折叠为 `sha256:<hex>` 防 Redis 大 Key 注入与内存膨胀；
  - **缺失头按客户端 IP 隔离兜底**：当请求缺少目标头或值为空白时，回退为 `anonymous_ip:{clientIp}`（无请求上下文或无法提取 IP 时退化为 `anonymous_header`），防止所有无头/匿名请求共享单一固定桶导致相互连坐或被单个匿名源打满；
  - **安全只读请求头 SpEL 扩展**：在 `StandardEvaluationContext` 中注册 `#header('Header-Name')` 函数（缺失返回 `null`，可搭配 `?: 'fallback'`）并仅在方法参数名不含 `headers` 时注入只读大小写不敏感 `Map` 变量 `#headers`，100% 兼容既有方法参数绑定且不污染旧参数名；同步联动 `ateng-boot-openapi` `OperationGovernanceCustomizer` 展示 `headerName`。

---

## 后果与权衡 (Consequences & Trade-offs)

### 正向收益
1. **零外部重包**：彻底消除了引入 Guava / Sentinel 等巨型依赖的包体负担与版本冲突，单机性能极高；
2. **开箱即用与集群平滑演进**：单机开发直接可用，接入 Redis/Redisson 后自动升阶为集群级限流，无需修改任何业务代码或注解；
3. **复合防刷能力**：支持 IP、User 与 SpEL 多重组合，应对黑产刷单与租户隔离得心应手。

### 妥协考量
- Tier 3 单机内存模式在极端海量不同 IP 冲击下，内存 Map 会产生较多桶节点；为此我们设计了惰性清理与软容量上限淘汰机制，确保极端单机场景下的堆内存安全。
