package io.github.atengk.boot.sample.realtime.controller;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.Result;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 实时通信握手鉴权与 Sa-Token 会话联动切断控制器
 *
 * @author Ateng
 * @since 2026-11-09
 */
@Slf4j
@RestController
@RequestMapping("/sample/realtime/auth")
@RequiredArgsConstructor
public class RealtimeAuthController {

    /**
     * 模拟用户登录并签发 Sa-Token 凭据（支持可选多租户复合 loginId、多账号 loginType 与设备类型 deviceType）
     */
    @PostMapping("/login")
    public Result<String> login(@RequestParam String userId,
                                @RequestParam(required = false) Long tenantId,
                                @RequestParam(required = false) String loginType,
                                @RequestParam(required = false) String deviceType) {
        String loginId = buildLoginId(userId, tenantId);
        log.info("[Sample] 模拟用户登录签发 Token: loginId={}, loginType={}, deviceType={}", loginId, loginType, deviceType);
        StpLogic logic = resolveStpLogic(loginType);
        if (deviceType != null && !deviceType.isBlank()) {
            logic.login(loginId, deviceType.trim());
        } else {
            logic.login(loginId);
        }
        return Result.success(logic.getTokenValue());
    }

    /**
     * 触发 Sa-Token 账号主动注销
     */
    @PostMapping("/logout")
    public Result<Void> logout(@RequestParam String userId,
                               @RequestParam(required = false) Long tenantId,
                               @RequestParam(required = false) String loginType) {
        String loginId = buildLoginId(userId, tenantId);
        log.info("[Sample] 触发用户注销: loginId={}, loginType={}", loginId, loginType);
        resolveStpLogic(loginType).logout(loginId);
        return Result.success();
    }

    /**
     * 触发 Sa-Token 强制踢人（自动联动切断全集群长连接并下发 4002 状态码）
     */
    @PostMapping("/kickout")
    public Result<Void> kickout(@RequestParam String userId,
                                @RequestParam(required = false) Long tenantId,
                                @RequestParam(required = false) String loginType) {
        String loginId = buildLoginId(userId, tenantId);
        log.info("[Sample] 触发 Sa-Token 强制踢退用户: loginId={}, loginType={}", loginId, loginType);
        resolveStpLogic(loginType).kickout(loginId);
        return Result.success();
    }

    /**
     * 触发 Sa-Token 账号封禁（自动联动切断全集群长连接并下发 4002 状态码）
     */
    @PostMapping("/disable")
    public Result<Void> disable(@RequestParam String userId,
                                @RequestParam(defaultValue = "86400") long disableTime,
                                @RequestParam(required = false) Long tenantId,
                                @RequestParam(required = false) String loginType) {
        String loginId = buildLoginId(userId, tenantId);
        log.info("[Sample] 触发 Sa-Token 封禁账号: loginId={}, disableTime={}s, loginType={}",
                loginId, disableTime, loginType);
        resolveStpLogic(loginType).disable(loginId, disableTime);
        return Result.success();
    }

    private String buildLoginId(String userId, Long tenantId) {
        String normalizedUserId = userId.trim();
        return tenantId != null ? tenantId + "_" + normalizedUserId : normalizedUserId;
    }

    private StpLogic resolveStpLogic(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType.trim())) {
            return StpUtil.getStpLogic();
        }
        String normalized = loginType.trim();
        StpLogic logic = SaManager.getStpLogic(normalized, false);
        if (logic == null) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "未注册的 Sa-Token 账号体系: " + normalized);
        }
        return logic;
    }
}
