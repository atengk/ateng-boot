package io.github.atengk.boot.sample.satoken.controller;

import cn.dev33.satoken.annotation.SaCheckDisable;
import cn.dev33.satoken.session.SaTerminalInfo;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.satoken.vo.DisableStatusVO;
import io.github.atengk.boot.satoken.model.OnlineUser;
import io.github.atengk.boot.satoken.model.OnlineUserQuery;
import io.github.atengk.boot.satoken.util.LoginHelper;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 在线会话监控与安全治理控制器
 * 提供在线会话增量游标统计分页、按 Token/设备/用户强退踢人、同端顶替下线、账号阶梯封禁解封及 @SaCheckDisable 受限业务校验
 *
 * @author Ateng
 * @since 2026-11-08
 */
@Slf4j
@Validated
@RestController
@RequestMapping("/sample/satoken/online")
@RequiredArgsConstructor
public class OnlineSessionController {

    /**
     * 获取当前系统在线会话总数
     *
     * @param loginType 账号体系类型标识（可选，默认主体系）
     * @return 在线会话数
     */
    @GetMapping("/count")
    public Result<Long> getOnlineCount(@RequestParam(value = "loginType", required = false) String loginType) {
        if (loginType != null && !loginType.isBlank()) {
            return Result.success(LoginHelper.getOnlineUserCount(loginType));
        }
        return Result.success(LoginHelper.getOnlineUserCount());
    }

    /**
     * 分页检索在线用户列表（支持多租户精确隔离、CIDR IP/设备条件检索、默认登录时间倒序与可选置顶）
     *
     * @param loginType            账号体系类型标识（可选，默认主体系）
     * @param tenantId             归属租户标识（可选，精确过滤）
     * @param keyword              模糊匹配关键字（账号、用户名、用户 ID、Token）
     * @param userId               用户唯一标识（精确过滤）
     * @param userAccount          登录账号（模糊过滤）
     * @param userName             用户姓名（模糊过滤）
     * @param loginDevice          登录终端设备类型（如 PC / APP / WEB / DESKTOP）
     * @param deviceId             终端设备唯一指纹标识（精确匹配，区分大小写）
     * @param loginIp              登录客户端 IP 或 CIDR 网段（如 10.10.5.0/24）
     * @param maxScanLimit         单次条件检索最大扫描上限覆盖值（可选）
     * @param sortByLoginTimeDesc  是否按登录时间倒序排列（可选，为空时跟随全局默认配置）
     * @param prioritizeTokenValue 需要置顶展示在第一页首位的 Token 凭据（可选，仍严格受过滤条件约束）
     * @param page                 当前页码
     * @param size                 每页记录数
     * @return 分页结果
     */
    @GetMapping("/page")
    public Result<PageResult<OnlineUser>> searchOnlineUserPage(
            @RequestParam(value = "loginType", required = false) String loginType,
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "userId", required = false) String userId,
            @RequestParam(value = "userAccount", required = false) String userAccount,
            @RequestParam(value = "userName", required = false) String userName,
            @RequestParam(value = "loginDevice", required = false) String loginDevice,
            @RequestParam(value = "deviceId", required = false) String deviceId,
            @RequestParam(value = "loginIp", required = false) String loginIp,
            @RequestParam(value = "maxScanLimit", required = false) Integer maxScanLimit,
            @RequestParam(value = "sortByLoginTimeDesc", required = false) Boolean sortByLoginTimeDesc,
            @RequestParam(value = "prioritizeTokenValue", required = false) String prioritizeTokenValue,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "10") int size) {
        OnlineUserQuery query = OnlineUserQuery.builder()
                .loginType(loginType)
                .tenantId(tenantId)
                .keyword(keyword)
                .userId(userId)
                .userAccount(userAccount)
                .userName(userName)
                .loginDevice(loginDevice)
                .deviceId(deviceId)
                .loginIp(loginIp)
                .maxScanLimit(maxScanLimit)
                .sortByLoginTimeDesc(sortByLoginTimeDesc)
                .prioritizeTokenValue(prioritizeTokenValue)
                .build();
        return Result.success(LoginHelper.searchOnlineUserPage(loginType, query, page, size));
    }

    /**
     * 根据 Token 查询关联的在线会话详情（含归属租户信息）
     *
     * @param tokenValue 目标会话凭据
     * @param loginType  账号体系标识（可选，默认主体系）
     * @return 在线会话模型（Token 已过期或无效时 data 为 null）
     */
    @GetMapping("/token-info")
    public Result<OnlineUser> getOnlineUserByToken(
            @NotBlank(message = "Token 凭据不能为空") @RequestParam("tokenValue") String tokenValue,
            @RequestParam(value = "loginType", required = false) String loginType) {
        return Result.success(LoginHelper.getOnlineUserByToken(loginType, tokenValue));
    }

    /**
     * 带归属租户防越权校验地强制指定 Token 下线
     *
     * @param tokenValue       目标会话凭据
     * @param expectedTenantId 操作方预期归属租户标识
     * @param loginType        账号体系标识（可选，默认主体系）
     * @return true 表示校验通过并成功踢出；false 表示 Token 已不存在（幂等）
     */
    @PostMapping("/kickout-token-for-tenant")
    public Result<Boolean> kickoutByTokenForTenant(
            @NotBlank(message = "Token 凭据不能为空") @RequestParam("tokenValue") String tokenValue,
            @NotBlank(message = "期望归属租户不能为空") @RequestParam("expectedTenantId") String expectedTenantId,
            @RequestParam(value = "loginType", required = false) String loginType) {
        return Result.success(LoginHelper.kickoutByTokenForTenant(loginType, tokenValue, expectedTenantId));
    }

    /**
     * 带归属租户防越权校验地主动注销指定 Token
     *
     * @param tokenValue       目标会话凭据
     * @param expectedTenantId 操作方预期归属租户标识
     * @param loginType        账号体系标识（可选，默认主体系）
     * @return true 表示校验通过并成功注销；false 表示 Token 已不存在（幂等）
     */
    @PostMapping("/logout-token-for-tenant")
    public Result<Boolean> logoutByTokenValueForTenant(
            @NotBlank(message = "Token 凭据不能为空") @RequestParam("tokenValue") String tokenValue,
            @NotBlank(message = "期望归属租户不能为空") @RequestParam("expectedTenantId") String expectedTenantId,
            @RequestParam(value = "loginType", required = false) String loginType) {
        return Result.success(LoginHelper.logoutByTokenValueForTenant(loginType, tokenValue, expectedTenantId));
    }

    /**
     * 根据 Token 强制指定会话下线
     *
     * @param tokenValue 目标会话凭据
     * @return 成功响应
     */
    @PostMapping("/kickout-token")
    public Result<Void> kickoutByToken(@NotBlank(message = "Token 凭据不能为空") @RequestParam("tokenValue") String tokenValue) {
        LoginHelper.kickoutByToken(tokenValue);
        return Result.success();
    }

    /**
     * 根据用户标识与设备类型精准强退指定端会话
     *
     * @param userId 目标用户标识
     * @param device 设备端类型（如 PC, APP）
     * @return 成功响应
     */
    @PostMapping("/kickout-device")
    public Result<Void> kickoutDevice(
            @NotBlank(message = "用户标识不能为空") @RequestParam("userId") String userId,
            @NotBlank(message = "设备端类型不能为空") @RequestParam("device") String device) {
        LoginHelper.kickoutDevice(userId, device);
        return Result.success();
    }

    /**
     * 根据用户标识强制将用户全端踢下线
     *
     * @param userId 目标用户标识
     * @return 成功响应
     */
    @PostMapping("/kickout-user")
    public Result<Void> kickoutUser(@NotBlank(message = "用户标识不能为空") @RequestParam("userId") String userId) {
        LoginHelper.kickout(userId);
        return Result.success();
    }

    /**
     * 模拟用户在指定设备端被新会话顶替下线 (replaced)
     *
     * @param userId 目标用户标识
     * @param device 设备端类型（默认 PC）
     * @return 成功响应
     */
    @PostMapping("/replaced")
    public Result<Void> replaced(
            @NotBlank(message = "用户标识不能为空") @RequestParam("userId") String userId,
            @RequestParam(value = "device", defaultValue = "PC") String device) {
        LoginHelper.replaced(userId, device);
        return Result.success();
    }

    /**
     * 对违规账号执行指定时长阶梯封禁
     *
     * @param userId          目标用户标识
     * @param durationSeconds 封禁秒数（默认 300 秒）
     * @return 业务结果
     */
    @PostMapping("/disable")
    public Result<String> disableUser(
            @NotBlank(message = "用户标识不能为空") @RequestParam("userId") String userId,
            @RequestParam(value = "durationSeconds", defaultValue = "300") long durationSeconds) {
        LoginHelper.disable(userId, Duration.ofSeconds(durationSeconds));
        return Result.success("账号已封禁，时长: " + durationSeconds + " 秒");
    }

    /**
     * 解除目标账号的封禁状态
     *
     * @param userId 目标用户标识
     * @return 业务结果
     */
    @PostMapping("/untie-disable")
    public Result<String> untieDisableUser(@NotBlank(message = "用户标识不能为空") @RequestParam("userId") String userId) {
        LoginHelper.untieDisable(userId);
        return Result.success("账号已解封: " + userId);
    }

    /**
     * 查询账号的封禁状态与剩余锁定时间
     *
     * @param userId 目标用户标识
     * @return 封禁状态视图对象
     */
    @GetMapping("/disable-status")
    public Result<DisableStatusVO> getDisableStatus(@NotBlank(message = "用户标识不能为空") @RequestParam("userId") String userId) {
        DisableStatusVO vo = DisableStatusVO.builder()
                .userId(userId)
                .disabled(LoginHelper.isDisable(userId))
                .disableTime(LoginHelper.getDisableTime(userId))
                .build();
        return Result.success(vo);
    }

    /**
     * 声明式 @SaCheckDisable 受限业务接口
     * 处于封禁状态的账号调用将被 AOP 切面拦截返回 403 契约
     *
     * @return 业务结果
     */
    @GetMapping("/restricted-action")
    @SaCheckDisable
    public Result<String> checkRestrictedAction() {
        return Result.success("受限操作调用成功");
    }

    /**
     * 按阶梯封禁等级封禁目标账号的指定业务服务（Sa-Token 1.46.0 多级阶梯封禁）
     *
     * @param userId          目标用户标识
     * @param service         业务服务标识（默认 comment）
     * @param level           封禁等级（>= 1）
     * @param durationSeconds 封禁秒数
     * @return 操作结果
     */
    @PostMapping("/disable-level")
    public Result<Integer> disableLevel(
            @NotBlank(message = "用户标识不能为空") @RequestParam("userId") String userId,
            @RequestParam(value = "service", defaultValue = "comment") String service,
            @Min(value = 1, message = "封禁等级必须 >= 1") @RequestParam(value = "level", defaultValue = "2") int level,
            @RequestParam(value = "durationSeconds", defaultValue = "300") long durationSeconds) {
        LoginHelper.disableLevel(userId, service, level, Duration.ofSeconds(durationSeconds));
        return Result.success(LoginHelper.getDisableLevel(userId, service));
    }

    /**
     * 查询目标账号指定业务服务的当前阶梯封禁等级（未封禁返回 -2）
     *
     * @param userId  目标用户标识
     * @param service 业务服务标识
     * @return 封禁等级
     */
    @GetMapping("/disable-level")
    public Result<Integer> getDisableLevel(
            @NotBlank(message = "用户标识不能为空") @RequestParam("userId") String userId,
            @RequestParam(value = "service", defaultValue = "comment") String service) {
        return Result.success(LoginHelper.getDisableLevel(userId, service));
    }

    /**
     * 应急批量踢出指定租户下的所有活跃在线会话（SaaS 租户停服/欠费/安全处置）
     *
     * @param tenantId  目标租户标识
     * @param loginType 可选账号体系标识
     * @return 本次踢下线的活跃会话数量
     */
    @PostMapping("/kickout-tenant")
    public Result<Integer> kickoutByTenant(
            @NotBlank(message = "租户标识不能为空") @RequestParam("tenantId") String tenantId,
            @RequestParam(value = "loginType", required = false) String loginType) {
        int kicked = (loginType != null && !loginType.isBlank())
                ? LoginHelper.kickoutByTenant(loginType, tenantId)
                : LoginHelper.kickoutByTenant(tenantId);
        return Result.success(kicked);
    }

    /**
     * 查询指定账号的活跃终端明细与在线状态（Sa-Token 1.46.0 Terminal 治理）
     *
     * @param userId   目标登录标识
     * @param deviceId 可选待校验可信设备指纹
     * @return 在线状态、终端列表与可信设备判定结果
     */
    @GetMapping("/terminals")
    public Result<Map<String, Object>> getTerminals(
            @NotBlank(message = "用户标识不能为空") @RequestParam("userId") String userId,
            @RequestParam(value = "deviceId", required = false) String deviceId) {
        List<SaTerminalInfo> terminals = LoginHelper.getTerminalList(userId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("online", LoginHelper.isOnline(userId));
        result.put("terminalCount", terminals.size());
        if (deviceId != null && !deviceId.isBlank()) {
            result.put("trustedDevice", LoginHelper.isTrustDeviceId(userId, deviceId));
        }
        return Result.success(result);
    }
}
