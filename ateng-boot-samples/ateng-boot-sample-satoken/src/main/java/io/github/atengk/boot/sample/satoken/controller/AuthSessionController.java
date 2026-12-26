package io.github.atengk.boot.sample.satoken.controller;

import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.sample.satoken.dto.ChallengeTokenIssueDTO;
import io.github.atengk.boot.sample.satoken.dto.ChallengeTokenVerifyDTO;
import io.github.atengk.boot.sample.satoken.dto.LoginRequestDTO;
import io.github.atengk.boot.sample.satoken.dto.OrderCreateDTO;
import io.github.atengk.boot.sample.satoken.dto.TempTokenIssueDTO;
import io.github.atengk.boot.sample.satoken.service.SaTokenSampleService;
import io.github.atengk.boot.sample.satoken.vo.ChallengeTicketPayloadVO;
import io.github.atengk.boot.sample.satoken.vo.ChallengeTokenInspectVO;
import io.github.atengk.boot.sample.satoken.vo.ChallengeTokenIssueVO;
import io.github.atengk.boot.sample.satoken.vo.ChallengeTokenVerifyVO;
import io.github.atengk.boot.sample.satoken.vo.TempTokenTicketVO;
import io.github.atengk.boot.sample.satoken.vo.TempTokenVO;
import io.github.atengk.boot.sample.satoken.vo.TenantOrderVO;
import io.github.atengk.boot.sample.satoken.vo.TokenPolicySnapshotVO;
import io.github.atengk.boot.satoken.annotation.Anonymous;
import io.github.atengk.boot.satoken.model.ChallengeFailureResult;
import io.github.atengk.boot.satoken.model.ChallengeTokenSnapshot;
import io.github.atengk.boot.satoken.model.LoginUser;
import io.github.atengk.boot.satoken.util.ChallengeTokenHelper;
import io.github.atengk.boot.satoken.util.LoginHelper;
import io.github.atengk.boot.satoken.util.TempTokenHelper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

/**
 * 用户会话与租户上下文控制器
 * 提供多端登录、会话读取、租户上下文提取、设备注销与租户订单读写端点
 *
 * @author Ateng
 * @since 2026-11-08
 */
@Slf4j
@Validated
@RestController
@RequestMapping("/sample/satoken/auth")
@RequiredArgsConstructor
public class AuthSessionController {

    private final SaTokenSampleService sampleService;
    private final ChallengeTokenHelper challengeTokenHelper;

    /**
     * 免鉴权健康探针接口（演示方法级 @Anonymous）
     *
     * @return 探针响应
     */
    @GetMapping("/public/ping")
    @Anonymous
    public Result<String> ping() {
        return Result.success("pong");
    }

    /**
     * 免鉴权公开文章接口（演示方法级 @Anonymous 支持路径变量通配）
     *
     * @param articleId 文章标识
     * @return 文章详情
     */
    @GetMapping("/public/article/{articleId}")
    @Anonymous
    public Result<String> getPublicArticle(@PathVariable("articleId") String articleId) {
        return Result.success("公开文章详情: " + articleId);
    }

    /**
     * 同路径写/删保护端点（未标注 @Anonymous，验证 HTTP Method 感知白名单下 GET 放行绝不放行 DELETE）
     *
     * @param articleId 文章标识
     * @return 删除结果
     */
    @DeleteMapping("/public/article/{articleId}")
    @SaCheckLogin
    public Result<String> deletePublicArticle(@PathVariable("articleId") String articleId) {
        return Result.success("已鉴权删除文章: " + articleId);
    }

    /**
     * 用户登录接口
     * 支持多端设备与多租户复合身份签发
     *
     * @param request 登录请求传输对象
     * @return 签发的访问凭据 Token
     */
    @PostMapping("/login")
    @Anonymous
    public Result<String> login(@RequestBody LoginRequestDTO request) {
        String userId = (request != null && request.getUserId() != null && !request.getUserId().isBlank())
                ? request.getUserId()
                : (request != null && request.getUsername() != null ? "user-" + request.getUsername() : "user-1001");
        String username = (request != null && request.getUsername() != null && !request.getUsername().isBlank())
                ? request.getUsername()
                : userId;

        LoginUser loginUser = LoginUser.builder()
                .userId(userId)
                .userAccount(username)
                .userName(username)
                .tenantId(request != null ? request.getTenantId() : null)
                .roles(request != null ? request.getRoles() : null)
                .permissions(request != null ? request.getPermissions() : null)
                .build();

        if (request != null && request.getDevice() != null && !request.getDevice().isBlank()) {
            LoginHelper.login(loginUser, request.getDevice());
        } else {
            LoginHelper.login(loginUser);
        }
        return Result.success(LoginHelper.getTokenValue());
    }

    /**
     * 校验登录状态并获取当前登录用户信息
     *
     * @return 当前登录主体
     */
    @GetMapping("/me")
    public Result<LoginUser> getLoginUser() {
        LoginHelper.checkLogin();
        return Result.success(LoginHelper.getLoginUser());
    }

    /**
     * 获取当前操作人用户 ID（透明剥离多租户前缀）
     *
     * @return 原始用户唯一标识
     */
    @GetMapping("/user-id")
    public Result<String> getUserId() {
        LoginHelper.checkLogin();
        return Result.success(LoginHelper.getUserId());
    }

    /**
     * 获取当前租户上下文标识
     *
     * @return 当前租户标识
     */
    @GetMapping("/current-tenant")
    public Result<String> getCurrentTenant() {
        LoginHelper.checkLogin();
        return Result.success(TenantContextHolder.getTenantId());
    }

    /**
     * 编程式校验登录状态
     *
     * @return 状态信息
     */
    @GetMapping("/check-login")
    public Result<String> checkLogin() {
        LoginHelper.checkLogin();
        return Result.success("已登录");
    }

    /**
     * 当前会话注销下线
     *
     * @return 成功响应
     */
    @PostMapping("/logout")
    public Result<Void> logout() {
        LoginHelper.logout();
        return Result.success();
    }

    /**
     * 指定设备端注销下线
     *
     * @param device 设备端类型标识（如 PC, APP, MINI_PROGRAM, H5）
     * @return 成功响应
     */
    @PostMapping("/logout-device")
    public Result<Void> logoutDevice(@RequestParam("device") String device) {
        LoginHelper.logoutByDevice(device);
        return Result.success();
    }

    /**
     * 创建租户采购订单（验证当前操作人与租户上下文自动审计填充）
     *
     * @param orderDto 订单创建传输对象
     * @return 订单持久化 ID
     */
    @PostMapping("/orders")
    public Result<Long> createOrder(@Valid @RequestBody OrderCreateDTO orderDto) {
        Long orderId = sampleService.createOrder(orderDto.getOrderNo(), orderDto.getAmount());
        return Result.success(orderId);
    }

    /**
     * 查询租户订单详情（验证行级多租户隔离与零实体泄露原则）
     *
     * @param orderId 订单标识
     * @return 订单展示视图对象
     */
    @GetMapping("/orders/{orderId}")
    public Result<TenantOrderVO> getOrder(@PathVariable("orderId") Long orderId) {
        TenantOrderVO order = sampleService.getOrderById(orderId);
        if (order == null) {
            return Result.fail(CommonResultCode.NOT_FOUND.getCode(), "订单不存在");
        }
        return Result.success(order);
    }

    /**
     * 主动续期当前登录会话 Token 剩余有效时间
     *
     * @param timeoutSeconds 新的有效时间（秒），默认 1800 秒
     * @param loginType      可选账号体系标识，默认主体系
     * @return 续期后的 Token 剩余有效时间（秒）
     */
    @PostMapping("/renew-timeout")
    public Result<Long> renewTimeout(
            @RequestParam(value = "timeoutSeconds", defaultValue = "1800")
            @Positive(message = "续期时间必须大于 0 秒") long timeoutSeconds,
            @RequestParam(value = "loginType", required = false) String loginType) {
        Duration timeout = Duration.ofSeconds(timeoutSeconds);
        if (loginType != null && !loginType.isBlank()) {
            LoginHelper.checkLogin(loginType);
            LoginHelper.renewTimeout(loginType, timeout);
            return Result.success(LoginHelper.getTokenTimeout(loginType));
        }
        LoginHelper.checkLogin();
        LoginHelper.renewTimeout(timeout);
        return Result.success(LoginHelper.getTokenTimeout());
    }

    /**
     * 主动刷新当前会话最后活跃时间（Sa-Token 1.46.0 活跃超时心跳续签）
     *
     * @return 刷新后的剩余活跃超时秒数
     */
    @PostMapping("/heartbeat")
    public Result<Long> heartbeat() {
        LoginHelper.checkLogin();
        LoginHelper.updateLastActiveToNow();
        return Result.success(LoginHelper.getTokenActiveTimeout());
    }

    /**
     * 查询当前登录会话与底层 Sa-Token 生效超时策略快照（验证 TokenProperties 桥接生效）
     *
     * @param loginType 可选账号体系标识，默认主体系
     * @return 当前令牌剩余寿命与全局策略快照
     */
    @GetMapping("/token-policy")
    public Result<TokenPolicySnapshotVO> getTokenPolicy(
            @RequestParam(value = "loginType", required = false) String loginType) {
        String resolvedLoginType = (loginType != null && !loginType.isBlank()) ? loginType.trim() : StpUtil.TYPE;
        LoginHelper.checkLogin(resolvedLoginType);
        StpLogic logic = LoginHelper.getStpLogic(resolvedLoginType);
        SaTokenConfig config = logic.getConfigOrGlobal();
        return Result.success(TokenPolicySnapshotVO.builder()
                .loginType(resolvedLoginType)
                .tokenTimeout(logic.getTokenTimeout())
                .tokenActiveTimeout(logic.getTokenActiveTimeout())
                .globalTimeout(config.getTimeout())
                .globalActiveTimeout(config.getActiveTimeout())
                .isConcurrent(config.getIsConcurrent())
                .isShare(config.getIsShare())
                .maxLoginCount(config.getMaxLoginCount())
                .tokenStyle(config.getTokenStyle())
                .build());
    }

    /**
     * 签发强类型短效临时业务令牌（如限时文件下载签名、扫码确认、邮件激活票据）
     *
     * @param request 临时令牌签发请求传输对象
     * @return 签发后的临时令牌与载荷信息
     */
    @PostMapping("/temp-token/issue")
    public Result<TempTokenVO> issueTempToken(@Valid @RequestBody TempTokenIssueDTO request) {
        LoginHelper.checkLogin();
        long ttlSeconds = (request.getTimeoutSeconds() != null && request.getTimeoutSeconds() > 0)
                ? request.getTimeoutSeconds() : 300L;
        TempTokenTicketVO payload = TempTokenTicketVO.builder()
                .bizScene(request.getBizScene().trim())
                .resourceId(request.getResourceId().trim())
                .resourceName(request.getResourceName())
                .requesterId(LoginHelper.getUserId())
                .build();
        String tempToken = TempTokenHelper.createTempToken(payload, Duration.ofSeconds(ttlSeconds));
        long remainTtl = TempTokenHelper.getTempTokenTimeout(tempToken);
        return Result.success(TempTokenVO.builder()
                .token(tempToken)
                .ttlSeconds(remainTtl)
                .payload(payload)
                .build());
    }

    /**
     * 核验临时业务令牌并还原强类型业务载荷（支持匿名校验，如外链下载鉴权与激活链接校验）
     *
     * @param token 临时业务令牌凭据
     * @return 解析还原后的业务载荷与剩余有效期
     */
    @GetMapping("/temp-token/verify")
    @Anonymous
    public Result<TempTokenVO> verifyTempToken(
            @NotBlank(message = "临时令牌不能为空") @RequestParam("token") String token) {
        TempTokenTicketVO payload = TempTokenHelper.parseTempToken(token, TempTokenTicketVO.class);
        if (payload == null) {
            return Result.fail(CommonResultCode.UNAUTHORIZED.getCode(), "临时业务令牌无效或已过期");
        }
        long remainTtl = TempTokenHelper.getTempTokenTimeout(token);
        return Result.success(TempTokenVO.builder()
                .token(token.trim())
                .ttlSeconds(remainTtl)
                .payload(payload)
                .build());
    }

    /**
     * 主动销毁临时业务令牌（实现阅后即焚一次性消费闭环）
     *
     * @param token 待销毁的临时业务令牌凭据
     * @return 成功响应
     */
    @DeleteMapping("/temp-token/revoke")
    public Result<Void> revokeTempToken(
            @NotBlank(message = "临时令牌不能为空") @RequestParam("token") String token) {
        LoginHelper.checkLogin();
        TempTokenHelper.deleteTempToken(token);
        return Result.success();
    }

    /**
     * 单次原子消费临时业务令牌（读取与销毁合并为原子步骤，防并发双花）
     *
     * @param token 待消费的临时业务令牌凭据
     * @return 消费成功返回强类型载荷；不存在、已过期或已被并发消费时返回 401
     */
    @PostMapping("/temp-token/consume")
    @Anonymous
    public Result<TempTokenVO> consumeTempToken(
            @NotBlank(message = "临时令牌不能为空") @RequestParam("token") String token) {
        TempTokenTicketVO payload = TempTokenHelper.consumeTempToken(token, TempTokenTicketVO.class);
        if (payload == null) {
            return Result.fail(CommonResultCode.UNAUTHORIZED.getCode(), "临时业务令牌无效、已过期或已被消费");
        }
        return Result.success(TempTokenVO.builder()
                .token(token.trim())
                .ttlSeconds(0L)
                .payload(payload)
                .build());
    }

    /**
     * 签发带最大试错上限的通用挑战令牌（支撑二次校验、一次性握手或换票场景）
     *
     * @param request 挑战令牌签发请求传输对象
     * @return 生成的挑战令牌、上限次数及元数据
     */
    @PostMapping("/challenge-token/issue")
    public Result<ChallengeTokenIssueVO> issueChallengeToken(@Valid @RequestBody ChallengeTokenIssueDTO request) {
        LoginHelper.checkLogin();
        int maxAttempts = (request.getMaxAttempts() != null && request.getMaxAttempts() > 0)
                ? request.getMaxAttempts() : 3;
        long ttlSeconds = (request.getTimeoutSeconds() != null && request.getTimeoutSeconds() > 0)
                ? request.getTimeoutSeconds() : 300L;
        ChallengeTicketPayloadVO payload = ChallengeTicketPayloadVO.builder()
                .bizScene(request.getBizScene().trim())
                .targetId(request.getTargetId().trim())
                .expectedCode(request.getExpectedCode().trim())
                .requesterId(LoginHelper.getUserId())
                .build();
        String token = challengeTokenHelper.create(
                payload, maxAttempts, Duration.ofSeconds(ttlSeconds), request.getMetadata());
        long remainingTtl = challengeTokenHelper.getRemainingTimeout(token);
        return Result.success(ChallengeTokenIssueVO.builder()
                .token(token)
                .maxAttempts(maxAttempts)
                .ttlSeconds(remainingTtl)
                .metadata(challengeTokenHelper.getMetadata(token))
                .build());
    }

    /**
     * 只读探查通用挑战令牌状态与元数据（脱敏隐藏服务端期望核验码，不消耗试错次数）
     *
     * @param token 挑战令牌
     * @return 脱敏后的挑战令牌状态快照
     */
    @GetMapping("/challenge-token/inspect")
    @Anonymous
    public Result<ChallengeTokenInspectVO> inspectChallengeToken(
            @NotBlank(message = "挑战令牌不能为空") @RequestParam("token") String token) {
        ChallengeTokenSnapshot<ChallengeTicketPayloadVO> snapshot =
                challengeTokenHelper.inspect(token, ChallengeTicketPayloadVO.class);
        if (snapshot == null || snapshot.payload() == null) {
            return Result.fail(CommonResultCode.UNAUTHORIZED.getCode(), "挑战令牌无效、已过期或已销毁");
        }
        return Result.success(ChallengeTokenInspectVO.builder()
                .token(token.trim())
                .bizScene(snapshot.payload().getBizScene())
                .targetId(snapshot.payload().getTargetId())
                .maxAttempts(snapshot.maxAttempts())
                .failedAttempts(snapshot.failedAttempts())
                .remainingAttempts(snapshot.remainingAttempts())
                .remainingTtlSeconds(snapshot.remainingTtlSeconds())
                .metadata(snapshot.metadata())
                .build());
    }

    /**
     * 核验并消费通用挑战令牌（核验通过原子核销；核验失败原子累加试错计数，满上限立即自毁）
     *
     * @param request 挑战核验请求传输对象
     * @return 核验消费或失败累加自毁状态视图
     */
    @PostMapping("/challenge-token/verify")
    @Anonymous
    public Result<ChallengeTokenVerifyVO> verifyChallengeToken(@Valid @RequestBody ChallengeTokenVerifyDTO request) {
        String token = request.getToken().trim();
        ChallengeTokenSnapshot<ChallengeTicketPayloadVO> current =
                challengeTokenHelper.inspect(token, ChallengeTicketPayloadVO.class);
        if (current == null || current.payload() == null) {
            return Result.fail(CommonResultCode.UNAUTHORIZED.getCode(), "挑战令牌无效、已过期或已销毁");
        }
        String expectedCode = current.payload().getExpectedCode();
        if (!CryptoUtil.constantTimeEquals(expectedCode, request.getSubmittedCode().trim())) {
            ChallengeFailureResult failure = challengeTokenHelper.recordFailureAndConsumeIfExhausted(token);
            return Result.success(ChallengeTokenVerifyVO.builder()
                    .verified(false)
                    .consumed(false)
                    .failureStatus(failure.status().name())
                    .failedAttempts(failure.failedAttempts())
                    .maxAttempts(failure.maxAttempts())
                    .remainingAttempts(failure.remainingAttempts())
                    .destroyed(failure.destroyed())
                    .bizScene(current.payload().getBizScene())
                    .targetId(current.payload().getTargetId())
                    .metadata(current.metadata())
                    .build());
        }
        ChallengeTokenSnapshot<ChallengeTicketPayloadVO> consumed =
                challengeTokenHelper.consumeSnapshotIfValid(token, ChallengeTicketPayloadVO.class);
        if (consumed == null) {
            return Result.fail(CommonResultCode.UNAUTHORIZED.getCode(), "挑战令牌已被并发消费或已失效");
        }
        return Result.success(ChallengeTokenVerifyVO.builder()
                .verified(true)
                .consumed(true)
                .failureStatus(null)
                .failedAttempts(consumed.failedAttempts())
                .maxAttempts(consumed.maxAttempts())
                .remainingAttempts(consumed.remainingAttempts())
                .destroyed(true)
                .bizScene(consumed.payload().getBizScene())
                .targetId(consumed.payload().getTargetId())
                .metadata(consumed.metadata())
                .build());
    }

    /**
     * 原子延长有效挑战令牌剩余 TTL（适用于多步扫码确认/MFA 二次挑战延长等待窗口）
     *
     * @param token          挑战令牌
     * @param timeoutSeconds 延长后的新 TTL（秒）
     * @return true 表示续期成功，false 表示令牌不存在或已失效
     */
    @PostMapping("/challenge-token/extend")
    @Anonymous
    public Result<Boolean> extendChallengeToken(
            @NotBlank(message = "挑战令牌不能为空") @RequestParam("token") String token,
            @Positive(message = "续期秒数必须大于 0") @RequestParam(value = "timeoutSeconds", defaultValue = "600") long timeoutSeconds) {
        return Result.success(challengeTokenHelper.extendTtl(token, Duration.ofSeconds(timeoutSeconds)));
    }
}
