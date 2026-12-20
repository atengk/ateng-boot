package io.github.atengk.boot.sample.oauth2.server.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationRequest;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizeResult;
import io.github.atengk.boot.oauth2.server.model.OAuth2Client;
import io.github.atengk.boot.oauth2.server.template.OAuth2ServerTemplate;
import io.github.atengk.boot.sample.oauth2.server.dto.ConsentApproveRequest;
import io.github.atengk.boot.sample.oauth2.server.dto.ConsentDenyRequest;
import io.github.atengk.boot.sample.oauth2.server.dto.ConsentResumeRequest;
import io.github.atengk.boot.sample.oauth2.server.dto.PortalLoginRequest;
import io.github.atengk.boot.sample.oauth2.server.vo.AuthorizeDecisionVO;
import io.github.atengk.boot.sample.oauth2.server.vo.PendingAuthRequestVO;
import io.github.atengk.boot.sample.oauth2.server.vo.PortalSessionVO;
import io.github.atengk.boot.satoken.annotation.Anonymous;
import io.github.atengk.boot.satoken.model.LoginUser;
import io.github.atengk.boot.satoken.util.LoginHelper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 前后端分离门户登录与 SPA 同意页桥接控制器
 * <p>
 * 演示宿主认证中心如何基于 {@link OAuth2ServerTemplate} 承接授权端点 302 跳转携带的 {@code auth_req_id}：
 * 登录与会话探测接口标示 {@link Anonymous} 供未登录阶段访问；
 * 待决请求详情查询、恢复续跑、Scope 裁剪批准与拒绝授权接口均受 Sa-Token 鉴权拦截保护，强制校验主会话一致性。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@RestController
@RequestMapping("/sample/oauth2-server/consent")
@RequiredArgsConstructor
public class OAuth2ConsentBridgeController {

    private final OAuth2ServerTemplate serverTemplate;

    /**
     * 门户员工模拟登录（演示签发 Sa-Token 主会话）
     *
     * @param dto 登录请求
     * @return 当前主会话凭据视图（含请求头名称与 Token 值）
     */
    @Anonymous
    @PostMapping("/login")
    public Result<PortalSessionVO> login(@Valid @RequestBody PortalLoginRequest dto) {
        String employeeId = dto.getEmployeeId().trim();
        String displayName = (dto.getDisplayName() != null && !dto.getDisplayName().isBlank())
                ? dto.getDisplayName().trim() : employeeId;
        String tenantId = (dto.getTenantId() != null && !dto.getTenantId().isBlank())
                ? dto.getTenantId().trim() : null;

        LoginHelper.login(LoginUser.builder()
                .userId(employeeId)
                .userAccount(employeeId)
                .userName(displayName)
                .tenantId(tenantId)
                .build());

        String primaryType = LoginHelper.getPrimaryLoginType();
        String tokenName = LoginHelper.getStpLogic(primaryType).getTokenName();
        return Result.success(PortalSessionVO.builder()
                .loggedIn(true)
                .subjectId(employeeId)
                .tenantId(tenantId)
                .tokenName(tokenName)
                .tokenValue(LoginHelper.getTokenValue())
                .build());
    }

    /**
     * 查询当前请求携带的主会话登录状态（验证 RP-Initiated Logout 联动清理效果）
     *
     * @return 主会话状态视图
     */
    @Anonymous
    @GetMapping("/session")
    public Result<PortalSessionVO> currentSession() {
        String primaryType = LoginHelper.getPrimaryLoginType();
        String tokenName = LoginHelper.getStpLogic(primaryType).getTokenName();
        boolean loggedIn = LoginHelper.isLogin();
        return Result.success(PortalSessionVO.builder()
                .loggedIn(loggedIn)
                .subjectId(loggedIn ? LoginHelper.getUserId() : null)
                .tenantId(loggedIn ? LoginHelper.getTenantId() : null)
                .tokenName(tokenName)
                .tokenValue(loggedIn ? LoginHelper.getTokenValue() : null)
                .build());
    }

    /**
     * 只读查询待决授权请求元数据（供 SPA 同意页渲染应用名称与申请的 Scope 列表）
     *
     * @param authReqId 临时授权请求标识
     * @param request   当前 HTTP 请求
     * @return 待决授权请求视图
     */
    @GetMapping("/request/{authReqId}")
    public Result<PendingAuthRequestVO> getPendingRequest(@PathVariable("authReqId") String authReqId,
                                                          HttpServletRequest request) {
        OAuth2AuthorizationRequest authReq = serverTemplate.getAuthorizationRequest(authReqId, request);
        OAuth2Client client = serverTemplate.getClientLoader().loadByClientId(
                authReq.getClientId(), authReq.getTenantId());
        String clientName = client != null ? client.getClientName() : authReq.getClientId();
        return Result.success(PendingAuthRequestVO.builder()
                .clientId(authReq.getClientId())
                .clientName(clientName)
                .redirectUri(authReq.getRedirectUri())
                .requestedScopes(authReq.getRequestedScopes())
                .subjectId(authReq.getSubjectId())
                .tenantId(authReq.getTenantId())
                .prompts(authReq.getPrompts())
                .expiresAt(authReq.getExpiresAt())
                .build());
    }

    /**
     * 在主系统完成登录后，凭 {@code auth_req_id} 恢复授权决策流程
     *
     * @param dto     恢复请求
     * @param request 当前 HTTP 请求
     * @return 恢复结果（需交互确认时返回 {@code CONSENT_REQUIRED} 与新 {@code authReqId}；免同意则直接回跳授权码）
     */
    @PostMapping("/resume")
    public Result<AuthorizeDecisionVO> resume(@Valid @RequestBody ConsentResumeRequest dto,
                                              HttpServletRequest request) {
        OAuth2AuthorizeResult result = serverTemplate.resumeAuthorization(dto.getAuthReqId(), request);
        return Result.success(AuthorizeDecisionVO.from(result));
    }

    /**
     * SPA 同意页批准授权（支持对原请求 Scope 子集裁剪，严禁剔除 {@code openid}）
     *
     * @param dto     批准确认请求
     * @param request 当前 HTTP 请求
     * @return 签发授权码及回跳地址决策视图
     */
    @PostMapping("/approve")
    public Result<AuthorizeDecisionVO> approve(@Valid @RequestBody ConsentApproveRequest dto,
                                               HttpServletRequest request) {
        OAuth2AuthorizeResult result = serverTemplate.approveAuthorization(
                dto.getAuthReqId(), dto.getApprovedScopes(), request);
        return Result.success(AuthorizeDecisionVO.from(result));
    }

    /**
     * SPA 同意页拒绝授权（发布 {@code OAuth2AuthorizationDeniedEvent} 并生成 {@code access_denied} 回调地址）
     *
     * @param dto     拒绝授权请求
     * @param request 当前 HTTP 请求
     * @return 拒绝授权决策视图
     */
    @PostMapping("/deny")
    public Result<AuthorizeDecisionVO> deny(@Valid @RequestBody ConsentDenyRequest dto,
                                            HttpServletRequest request) {
        OAuth2AuthorizeResult result = serverTemplate.denyAuthorization(
                dto.getAuthReqId(), dto.getReason(), request);
        return Result.success(AuthorizeDecisionVO.from(result));
    }
}
