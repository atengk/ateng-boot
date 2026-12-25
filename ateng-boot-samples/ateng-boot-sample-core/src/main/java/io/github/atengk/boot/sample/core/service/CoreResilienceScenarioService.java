package io.github.atengk.boot.sample.core.service;

import io.github.atengk.boot.core.audit.OperateLogModel;
import io.github.atengk.boot.core.audit.OperateTypeEnum;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.code.ResultCodeSegment;
import io.github.atengk.boot.core.code.ResultCodeUtil;
import io.github.atengk.boot.core.concurrent.SlidingWindowCounter;
import io.github.atengk.boot.core.concurrent.TokenBucketLimiter;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.id.Snowflake;
import io.github.atengk.boot.core.id.SnowflakeIdInfo;
import io.github.atengk.boot.core.model.PageQuery;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.model.Pair;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.model.Triple;
import io.github.atengk.boot.core.util.BusinessAssert;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.RetryUtil;
import io.github.atengk.boot.core.util.SpringUtil;
import io.github.atengk.boot.core.exception.IdempotentException;
import io.github.atengk.boot.sample.core.dto.ExchangeRateRequest;
import io.github.atengk.boot.sample.core.dto.OrderCheckRequest;
import io.github.atengk.boot.sample.core.dto.RateLimitRequest;
import io.github.atengk.boot.sample.core.vo.ExchangeRateVO;
import io.github.atengk.boot.sample.core.vo.OrderCheckVO;
import io.github.atengk.boot.sample.core.vo.OrderSummaryVO;
import io.github.atengk.boot.sample.core.vo.RateLimitVO;
import io.github.atengk.boot.sample.core.vo.RemoteTraceUnpackVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Core 场景四：弹性、发号器、断言与统一模型服务
 * 演示并自验 RetryUtil 指数退避重试、IdUtil 分布式发号器、BusinessAssert、BusinessException 双模堆栈、Result<T>、PageQuery/PageResult 与 OperateLogModel
 *
 * @author Ateng
 * @since 2026-10-19
 */
@Slf4j
@Service
public class CoreResilienceScenarioService {

    private final Snowflake springManagedSnowflake;
    private final SlidingWindowCounter sharedSlidingWindow = new SlidingWindowCounter(Duration.ofSeconds(1), 5);
    private final TokenBucketLimiter sharedTokenBucket = new TokenBucketLimiter(10, 5.0);
    private final Map<String, Long> idempotentTokens = new ConcurrentHashMap<>();

    private static final Map<String, BigDecimal> LIVE_RATES = Map.of(
            "USD/CNY", new BigDecimal("7.2350"),
            "EUR/CNY", new BigDecimal("7.8520"),
            "GBP/CNY", new BigDecimal("9.3150"),
            "JPY/CNY", new BigDecimal("0.0485")
    );
    private static final BigDecimal FALLBACK_DEFAULT_RATE = new BigDecimal("7.0000");

    public CoreResilienceScenarioService(@Autowired(required = false) Snowflake springManagedSnowflake) {
        this.springManagedSnowflake = springManagedSnowflake;
    }

    /**
     * 1. 验证 RetryUtil 指数退避重试与 Fallback 降级机制
     *
     * @param failAttempts 模拟失败次数
     * @return 最终执行成功结果或兜底降级值
     */
    public String executeWithRetryAndFallback(int failAttempts) {
        AtomicInteger counter = new AtomicInteger(0);

        RetryUtil.RetryConfig config = RetryUtil.RetryConfig.builder()
                .maxAttempts(3)
                .delay(Duration.ofMillis(20))
                .multiplier(1.5)
                .maxDelay(Duration.ofMillis(100))
                .jitter(true)
                .retryPredicate(ex -> ex instanceof IllegalStateException)
                .onRetry((attempt, ex) -> log.warn("RetryUtil 触发第 {} 次重试, 原因: {}", attempt, ex.getMessage()))
                .build();

        return RetryUtil.execute(() -> {
            int current = counter.incrementAndGet();
            if (current <= failAttempts) {
                log.info("模拟临时失败，当前尝试序号: {}", current);
                throw new IllegalStateException("下游服务暂时不可用，尝试序号: " + current);
            }
            log.info("调用成功，尝试序号: {}", current);
            return "GATEWAY_QUOTED_ATTEMPT_" + current;
        }, config, ex -> {
            log.warn("重试耗尽触发 Fallback 降级兜底: {}", ex.getMessage());
            return "LOCAL_CACHE_FALLBACK";
        });
    }

    /**
     * 1.1 验证 RetryUtil 线性固定间隔重试机制 (multiplier = 1.0, jitter = false)
     *
     * @param failAttempts 模拟失败次数
     * @return 执行成功标识
     */
    public String executeWithLinearRetry(int failAttempts) {
        AtomicInteger counter = new AtomicInteger(0);
        RetryUtil.RetryConfig config = RetryUtil.RetryConfig.builder()
                .maxAttempts(3)
                .delay(Duration.ofMillis(10))
                .multiplier(1.0)
                .jitter(false)
                .retryPredicate(ex -> ex instanceof IllegalStateException)
                .build();

        return RetryUtil.execute(() -> {
            int current = counter.incrementAndGet();
            if (current <= failAttempts) {
                throw new IllegalStateException("线性重试尝试序号: " + current);
            }
            return "GATEWAY_LINEAR_ATTEMPT_" + current;
        }, config);
    }

    /**
     * 2. 验证 IdUtil 2026 纪元雪花发号器与无锁短 ID
     *
     * @return Triple<Long(雪花ID), String(32位无横线UUID), String(21位NanoId)>
     */
    public Triple<Long, String, String> generateDistributedIds() {
        long snowflakeId = IdUtil.nextId();
        // 显式校验单例 Snowflake 实例与独立指定节点 Snowflake 实例
        long defaultSnowflakeId = IdUtil.getSnowflake().nextId();
        long customSnowflakeId = IdUtil.createSnowflake(1, 1).nextId();
        String simpleUuid = IdUtil.fastSimpleUUID();
        String nanoId = IdUtil.nanoId();

        log.info("IdUtil 发号验证: snowflakeId={}, defaultId={}, customId={}, simpleUuid={}, nanoId={}",
                snowflakeId, defaultSnowflakeId, customSnowflakeId, simpleUuid, nanoId);
        return Triple.of(snowflakeId, simpleUuid, nanoId);
    }

    /**
     * 3. 验证 BusinessAssert 快速失败业务语义断言
     *
     * @param amount 金额
     */
    public void assertBusinessRules(java.math.BigDecimal amount) {
        BusinessAssert.notNull(amount, "金额参数不能为 null");
        BusinessAssert.isTrue(amount.compareTo(java.math.BigDecimal.ZERO) > 0, "金额必须大于0");
        log.info("BusinessAssert 校验通过: amount={}", amount);
    }

    /**
     * 4. 验证 BusinessException 双模堆栈治理机制 (Stack Trace Duality Invariant)
     * - 轻量业务中断 (无 cause): 默认清空堆栈，零抓栈 CPU 开销
     * - 驱动因果转译 (有 cause): 自动采集并保留完整调用栈与原始根因
     *
     * @return Pair<Integer(轻量堆栈深度), Integer(带Cause堆栈深度)>
     */
    public Pair<Integer, Integer> verifyBusinessExceptionStackDuality() {
        BusinessException lightweightEx = new BusinessException(CommonResultCode.BAD_REQUEST);
        int lightweightStackLen = lightweightEx.getStackTrace().length;

        BusinessException causalEx = new BusinessException(
                CommonResultCode.INTERNAL_SERVER_ERROR,
                "驱动调用异常",
                new IllegalStateException("底层连接断开")
        );
        int causalStackLen = causalEx.getStackTrace().length;

        log.info("BusinessException 双模堆栈验证: lightweightLen={}, causalLen={}", lightweightStackLen, causalStackLen);
        return Pair.of(lightweightStackLen, causalStackLen);
    }

    /**
     * 4.1 模拟跨进程 RPC/Feign 异常解包并透传远端 traceId 至 BusinessException
     *
     * @param orderNo       订单编号
     * @param remoteTraceId 下游响应携带的远端 traceId
     * @return 解包还原后的异常追踪信息视图
     */
    public RemoteTraceUnpackVO unpackRemoteFailureWithTraceId(String orderNo, String remoteTraceId) {
        Result<Void> remoteResult = Result.<Void>fail(4001, "下游库存扣减服务异常: " + orderNo)
                .traceId(remoteTraceId);
        try {
            remoteResult.getOrThrow();
            throw new IllegalStateException("预期应由 Result.getOrThrow() 抛出 BusinessException");
        } catch (BusinessException ex) {
            log.info("跨进程异常解包透传 traceId: code={}, msg={}, traceId={}",
                    ex.getCode(), ex.getMsg(), ex.getTraceId());
            return RemoteTraceUnpackVO.builder()
                    .orderNo(orderNo)
                    .code(ex.getCode())
                    .msg(ex.getMsg())
                    .propagatedTraceId(ex.getTraceId())
                    .build();
        }
    }

    /**
     * 5. 验证 Result<T> 强类型契约、函数式变换与安全取值
     *
     * @param payload 载荷内容
     * @return 处理后的 Result<String>
     */
    public Result<String> processResultContract(String payload) {
        Result<String> rawResult = Result.success(payload);

        // 函数式变换与链式消费
        return rawResult
                .peek(data -> log.info("Result.peek 观察载荷: {}", data))
                .map(data -> "PROCESSED: " + data)
                .ifFail(err -> log.error("Result 失败: [{}] {}", err.getCode(), err.getMsg()));
    }

    /**
     * 6. 验证 PageQuery 分页参数与 PageResult<T> 转换
     *
     * @param current  当前页码
     * @param size     每页条数
     * @return PageResult<String>
     */
    public PageResult<String> processPagination(long current, long size) {
        PageQuery query = new PageQuery(current, size);
        query.addAsc("createTime");

        long queryCurrent = query.getCurrent();
        long querySize = query.getSize();

        List<String> list = List.of("ORD-20261107-001", "ORD-20261107-002");
        PageResult<String> pageResult = PageResult.of(list, 100L, queryCurrent, querySize);

        log.info("PageQuery 与 PageResult: current={}, size={}, sorts={}, totalPages={}",
                queryCurrent, querySize, query.getSorts(), pageResult.getPages());
        return pageResult;
    }

    /**
     * 7. 验证 OperateLogModel 操作审计元数据模型构建与序列化
     *
     * @return OperateLogModel 实体
     */
    public OperateLogModel buildAuditLogModel() {
        OperateLogModel model = OperateLogModel.builder()
                .traceId("trace-001")
                .tenantId("tenant-001")
                .userId("user-10086")
                .userName("张三")
                .module("系统管理")
                .operateType(OperateTypeEnum.INSERT)
                .description("新增企业运营账号")
                .requestMethod("POST")
                .requestUrl("/api/users")
                .clientIp("127.0.0.1")
                .operateLocation("华东数据中心")
                .requestParams("{\"account\":\"ops.admin\"}")
                .responseResult("{\"code\":200}")
                .status(0)
                .costTime(15L)
                .operateTime(LocalDateTime.now())
                .build();

        model.addExtra("env", "dev").addExtra("client", "AtengOpsConsole/2.0");

        log.info("OperateLogModel 构建成功: isSuccess={}, extraSize={}", model.isSuccess(), model.getExtra().size());
        return model;
    }

    /**
     * 8. 验证 SpringUtil 容器门面
     *
     * @return 当前服务名称或属性
     */
    public String verifySpringUtil() {
        String appName = SpringUtil.getProperty("spring.application.name", "unknown");
        log.info("SpringUtil 读取配置 spring.application.name={}", appName);
        return appName;
    }

    /**
     * 9. 验证雪花 ID 逆向反解与 Base62 短码无损互转
     *
     * @param id 雪花算法生成的长整型 ID
     * @return Pair<SnowflakeIdInfo(逆向反解信息), String(Base62短码)>
     */
    public Pair<SnowflakeIdInfo, String> parseSnowflakeAndBase62(long id) {
        SnowflakeIdInfo info = IdUtil.parseSnowflake(id);
        String base62 = IdUtil.toBase62(id);
        long restored = IdUtil.fromBase62(base62);

        log.info("Snowflake 逆向反解与 Base62: id={}, datacenter={}, worker={}, seq={}, base62={}, restoredMatch={}",
                id, info.datacenterId(), info.workerId(), info.sequence(), base62, id == restored);
        return Pair.of(info, base62);
    }

    /**
     * 10. 验证 SlidingWindowCounter 进程内无外部依赖高性能滑动窗口流控
     *
     * @return Pair<Long(窗口内累计计数), Boolean(尝试获取许可结果)>
     */
    public Pair<Long, Boolean> demonstrateSlidingWindowCounter() {
        SlidingWindowCounter counter = new SlidingWindowCounter(Duration.ofSeconds(1), 5);
        long count1 = counter.incrementAndGet();
        long count2 = counter.incrementAndGet(2);
        boolean acquired = counter.tryAcquire(1, 5);
        boolean rejected = counter.tryAcquire(10, 5);

        log.info("SlidingWindowCounter 滑动窗口限流: count1={}, count2={}, acquired={}, rejected={}",
                count1, count2, acquired, !rejected);
        return Pair.of(counter.getCount(), acquired);
    }

    /**
     * 11. 验证 BusinessAssert 惰性占位符格式化与数值区间断言
     *
     * @param userId  用户ID
     * @param balance 账户余额
     */
    public void assertBusinessRulesExtended(String userId, java.math.BigDecimal balance) {
        BusinessAssert.hasText(userId, "用户ID不能为空");
        BusinessAssert.gt(balance, java.math.BigDecimal.ZERO, "用户 [{}] 账户余额 [{}] 必须大于 0", userId, balance);
        BusinessAssert.between(balance, java.math.BigDecimal.ONE, new java.math.BigDecimal("1000000"), "余额超出安全范围");
        log.info("BusinessAssert 扩展断言通过: userId={}, balance={}", userId, balance);
    }

    /**
     * 12. 验证 PageResult 导航辅助与空判断
     *
     * @return 分页结果实例
     */
    public PageResult<String> demonstratePageResultNavigation() {
        PageResult<String> pageResult = PageResult.of(List.of("ORD-20261107-001", "ORD-20261107-002"), 100L, 2L, 10L);
        log.info("PageResult 导航属性: hasPrevious={}, hasNext={}, isEmpty={}",
                pageResult.hasPrevious(), pageResult.hasNext(), pageResult.isEmpty());
        return pageResult;
    }

    /**
     * 场景演示用业务领域错误码枚举（规范落在千位划分的各领域号段内）
     */
    @lombok.Getter
    @lombok.AllArgsConstructor
    public enum SampleBusinessResultCode implements io.github.atengk.boot.core.code.IResultCode {
        USER_NOT_FOUND(1001, "核心底座: 用户记录未找到"),
        TOKEN_INVALID(2001, "认证鉴权: 令牌无效"),
        FILE_TOO_LARGE(3001, "文件存储: 超出大小限制");

        private final Integer code;
        private final String msg;
    }

    /**
     * 13. 验证 ResultCodeSegment 号段归属、区间匹配与 ResultCodeUtil 错误码唯一性断言
     *
     * @return 错误码治理分析结果 Map
     */
    public java.util.Map<String, Object> demonstrateResultCodeGovernance() {
        java.util.Map<String, Object> results = new java.util.HashMap<>();

        // 1. 规约号段探测
        ResultCodeSegment coreSegment = ResultCodeUtil.getSegment(SampleBusinessResultCode.USER_NOT_FOUND);
        results.put("coreSegment", coreSegment != null ? coreSegment.name() : null);

        // 2. 号段区间合规性防卫断言与 isInSegment 判定
        ResultCodeUtil.assertInSegment(SampleBusinessResultCode.USER_NOT_FOUND, ResultCodeSegment.SYSTEM_CORE);
        boolean isAuthSecurity = ResultCodeUtil.isInSegment(SampleBusinessResultCode.TOKEN_INVALID, ResultCodeSegment.AUTH_SECURITY);
        results.put("isAuthSecurity", isAuthSecurity);

        // 3. 规约断言：验证状态码数组无重复编号碰撞
        ResultCodeUtil.assertUnique(SampleBusinessResultCode.values());
        results.put("uniqueAssertPassed", true);

        log.info("ResultCode 治理分析结果: {}", results);
        return results;
    }

    /**
     * 14. 验证 TokenBucketLimiter 纯无锁平滑令牌桶突发流量缓冲与限速整形
     *
     * @param burstCount 突发流量请求数
     * @return 成功获取令牌的请求计数
     */
    public int demonstrateTokenBucketLimiter(int burstCount) {
        // 容量 5，每秒填充 2 个令牌
        TokenBucketLimiter limiter = new TokenBucketLimiter(5, 2.0);
        int acquired = 0;
        for (int i = 0; i < burstCount; i++) {
            if (executeWithRateLimit(limiter, "task-" + i)) {
                acquired++;
            }
        }
        log.info("TokenBucketLimiter 突发限流测试: burstCount={}, acquired={}", burstCount, acquired);
        return acquired;
    }

    /**
     * 14.1 模拟受令牌桶限流保护的业务方法执行
     *
     * @param limiter 业务限流器
     * @param taskId  业务任务标识
     * @return 若通过限流执行成功返回 true，被限流拒绝返回 false
     */
    public boolean executeWithRateLimit(TokenBucketLimiter limiter, String taskId) {
        if (!limiter.tryAcquire()) {
            log.warn("业务任务 [{}] 触发令牌桶限流保护，拒绝执行", taskId);
            return false;
        }
        log.info("业务任务 [{}] 获取令牌成功，进入受控执行", taskId);
        return true;
    }

    /**
     * 15. 验证 Spring 容器受管 Snowflake 发号器与 CoreProperties 自动装配
     *
     * @return 包含生成的 ID、工作节点与数据中心 ID 的三元组
     */
    public Triple<Long, Long, Long> demonstrateSpringManagedSnowflake() {
        Snowflake instance = springManagedSnowflake != null ? springManagedSnowflake : SpringUtil.getBean(Snowflake.class);
        long id = instance.nextId();
        long workerId = instance.getWorkerId();
        long datacenterId = instance.getDatacenterId();
        log.info("Spring 容器受管 Snowflake: id={}, workerId={}, datacenterId={}", id, workerId, datacenterId);
        return Triple.of(id, workerId, datacenterId);
    }

    /**
     * 16. 执行订单结算前置业务语义断言与双模异常堆栈分析
     *
     * @param request 订单校验请求
     * @return 订单校验结果视图模型
     */
    public OrderCheckVO checkOrderCheckout(OrderCheckRequest request) {
        BusinessAssert.notNull(request, "订单校验请求参数不能为空");
        BusinessAssert.hasText(request.getOrderNo(), "订单编号不能为空");
        BusinessAssert.notNull(request.getAmount(), "订单金额不能为空");
        BusinessAssert.gt(request.getAmount(), java.math.BigDecimal.ZERO, "订单金额必须大于0");

        // 1. 双模堆栈治理自验
        BusinessException lightweightEx = new BusinessException(CommonResultCode.BAD_REQUEST);
        int lightweightLen = lightweightEx.getStackTrace().length;

        int causalLen;
        if (Boolean.TRUE.equals(request.getSimulateDriverFailure())) {
            BusinessException causalEx = new BusinessException(
                    CommonResultCode.INTERNAL_SERVER_ERROR,
                    "外部支付网关通信超时",
                    new java.io.IOException("Socket read timeout")
            );
            causalLen = causalEx.getStackTrace().length;
        } else {
            causalLen = 0;
        }

        // 2. 状态码号段归属分析（演示 1000~1999 核心底座系统号段 SYSTEM_CORE）
        ResultCodeSegment segment = ResultCodeUtil.getSegment(SampleBusinessResultCode.USER_NOT_FOUND);
        String segmentName = segment != null ? segment.name() : "UNKNOWN";

        return OrderCheckVO.builder()
                .orderNo(request.getOrderNo())
                .checkStatus("CHECKED_PASSED")
                .amount(request.getAmount())
                .lightweightStackLength(lightweightLen)
                .causalStackLength(causalLen)
                .resultCodeSegment(segmentName)
                .build();
    }

    /**
     * 17. 查询订单分页摘要列表
     *
     * @param query 分页入参
     * @return 强类型订单分页结果
     */
    public PageResult<OrderSummaryVO> queryOrderPage(PageQuery query) {
        long current = (query != null) ? query.safeCurrent() : 1L;
        long size = (query != null) ? query.safeSize() : 10L;
        long offset = (query != null) ? query.offset() : 0L;
        log.info("执行订单分页查询: offset={}, safeCurrent={}, safeSize={}", offset, current, size);

        List<OrderSummaryVO> orders = List.of(
                OrderSummaryVO.builder()
                        .orderNo("ORD-20261107-1001")
                        .productName("Spring Boot 3 企业级架构实战指南")
                        .amount(new java.math.BigDecimal("129.00"))
                        .statusDesc("已支付")
                        .orderTime(LocalDateTime.of(2026, 11, 7, 10, 30, 0))
                        .build(),
                OrderSummaryVO.builder()
                        .orderNo("ORD-20261107-1002")
                        .productName("分布式微服务高可用中间件核心套件")
                        .amount(new java.math.BigDecimal("299.00"))
                        .statusDesc("待发货")
                        .orderTime(LocalDateTime.of(2026, 11, 7, 11, 15, 0))
                        .build()
        );

        return PageResult.of(orders, 100L, current, size);
    }

    /**
     * 18. 跨境汇率网关弹性查询（支持指数退避、Equal Jitter 抖动、onRetry 监控与 Fallback 降级）
     *
     * @param request 汇率查询请求
     * @return 汇率响应视图对象
     */
    public ExchangeRateVO queryExchangeRateWithRetry(ExchangeRateRequest request) {
        String pair = request.getFromCurrency().toUpperCase() + "/" + request.getToCurrency().toUpperCase();
        AtomicInteger attemptCounter = new AtomicInteger(0);
        List<String> retryLogs = new CopyOnWriteArrayList<>();

        RetryUtil.RetryConfig config = RetryUtil.RetryConfig.builder()
                .maxAttempts(3)
                .delay(Duration.ofMillis(30))
                .multiplier(1.5)
                .maxDelay(Duration.ofMillis(150))
                .jitter(true)
                .retryPredicate(ex -> ex instanceof java.io.IOException || ex instanceof IllegalStateException)
                .onRetry((attempt, ex) -> {
                    String logMsg = String.format("汇率网关重试 [attempt=%d, reason=%s]", attempt, ex.getMessage());
                    log.warn(logMsg);
                    retryLogs.add(logMsg);
                })
                .build();

        return RetryUtil.execute(() -> {
            int currentAttempt = attemptCounter.incrementAndGet();
            if (currentAttempt <= request.getSimulateFailures()) {
                log.info("模拟跨境汇率网关临时网络超时: attempt={}, pair={}", currentAttempt, pair);
                throw new IllegalStateException("跨境汇率网关网络通信波动超时: attempt=" + currentAttempt);
            }

            BigDecimal rate = LIVE_RATES.getOrDefault(pair, new BigDecimal("7.1500"));
            return ExchangeRateVO.builder()
                    .currencyPair(pair)
                    .rate(rate)
                    .attempts(currentAttempt)
                    .fallbackTriggered(false)
                    .source("LIVE_GATEWAY")
                    .retryLogs(new ArrayList<>(retryLogs))
                    .build();
        }, config, ex -> {
            log.warn("跨境汇率网关多次重试耗尽，平滑触发本地 Fallback 保底缓存汇率: {}", ex.getMessage());
            return ExchangeRateVO.builder()
                    .currencyPair(pair)
                    .rate(FALLBACK_DEFAULT_RATE)
                    .attempts(attemptCounter.get())
                    .fallbackTriggered(true)
                    .source("FALLBACK_CACHE")
                    .retryLogs(new ArrayList<>(retryLogs))
                    .build();
        });
    }

    /**
     * 19. 接口防刷与流量整形（滑动窗口计数 + 令牌桶限流 + 幂等防重拦截）
     *
     * @param request 防刷请求参数
     * @return 流量整形与防重响应视图对象
     */
    public RateLimitVO executeRateLimitCheck(RateLimitRequest request) {
        // 1. 幂等防重检测
        if (request.isTriggerIdempotentCheck()) {
            Long previous = idempotentTokens.putIfAbsent(request.getReqToken(), System.currentTimeMillis());
            if (previous != null) {
                log.warn("检测到重复提交请求，触发幂等防重拦截: token={}", request.getReqToken());
                throw new IdempotentException("短时间内重复提交请求，被防重幂等拦截: " + request.getReqToken());
            }
        }

        // 2. 进程内滑动窗口防刷计数与放行判定 (1 秒窗口 5 切片，阈值 10)
        long currentWindowCount = sharedSlidingWindow.incrementAndGet();
        boolean slidingWindowAllowed = sharedSlidingWindow.tryAcquire(1, 10);

        // 3. 纯无锁 CAS 令牌桶流量整形 (容量 10，每秒 5 令牌)
        boolean tokenBucketAcquired = sharedTokenBucket.tryAcquire();
        double availableTokens = sharedTokenBucket.getAvailableTokens();

        return RateLimitVO.builder()
                .clientId(request.getClientId())
                .slidingWindowCount(currentWindowCount)
                .slidingWindowAllowed(slidingWindowAllowed)
                .tokenBucketAcquired(tokenBucketAcquired)
                .availableTokens(availableTokens)
                .idempotentPassed(true)
                .build();
    }

    /**
     * 清理幂等 Token 缓存与计数状态（用于测试现场清理）
     */
    public void resetResilienceState() {
        idempotentTokens.clear();
        sharedSlidingWindow.reset();
        sharedTokenBucket.reset();
    }
}
