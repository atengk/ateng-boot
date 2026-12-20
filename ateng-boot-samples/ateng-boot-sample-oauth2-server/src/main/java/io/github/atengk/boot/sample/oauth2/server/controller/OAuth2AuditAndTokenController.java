package io.github.atengk.boot.sample.oauth2.server.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.oauth2.server.model.OAuth2AccessToken;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ConsentStore;
import io.github.atengk.boot.oauth2.server.template.OAuth2ServerTemplate;
import io.github.atengk.boot.sample.oauth2.server.dto.ConsentRevokeRequest;
import io.github.atengk.boot.sample.oauth2.server.dto.TokenValidateRequest;
import io.github.atengk.boot.sample.oauth2.server.service.OAuth2AuditEventRecorder;
import io.github.atengk.boot.sample.oauth2.server.vo.AccessTokenIntrospectVO;
import io.github.atengk.boot.sample.oauth2.server.vo.OAuth2AuditEventVO;
import io.github.atengk.boot.satoken.annotation.Anonymous;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 访问令牌进程内验真、用户历史同意撤销与零凭据领域事件审计控制器
 * <p>
 * 为便于本地交互演示与自动化集成自验标示 {@link Anonymous}；生产环境部署时应限制为内部服务或管理员访问。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Anonymous
@RestController
@RequestMapping("/sample/oauth2-server/audit")
@RequiredArgsConstructor
public class OAuth2AuditAndTokenController {

    private final OAuth2ServerTemplate serverTemplate;
    private final OAuth2ConsentStore consentStore;
    private final OAuth2AuditEventRecorder auditEventRecorder;

    /**
     * 进程内无异常探测校验原始不透明访问令牌（已吊销或已过期返回 {@code valid=false}）
     *
     * @param dto 令牌校验请求
     * @return 令牌元数据探测视图
     */
    @PostMapping("/validate-token")
    public Result<AccessTokenIntrospectVO> validateAccessToken(@Valid @RequestBody TokenValidateRequest dto) {
        OAuth2AccessToken token = serverTemplate.validateAccessToken(dto.getAccessToken());
        return Result.success(AccessTokenIntrospectVO.from(token));
    }

    /**
     * 撤销用户在指定租户下对指定客户端的历史同意记忆（下次授权将重新弹出同意页）
     *
     * @param dto 同意记录撤销请求
     * @return 撤销完成标志
     */
    @DeleteMapping("/consents")
    public Result<Boolean> revokeConsent(@Valid @RequestBody ConsentRevokeRequest dto) {
        consentStore.revokeConsent(dto.getSubjectId(), dto.getTenantId(), dto.getClientId());
        return Result.success(true);
    }

    /**
     * 查询已捕获的全部零凭据 OAuth2 / OIDC 领域审计事件
     *
     * @return 审计事件视图列表
     */
    @GetMapping("/events")
    public Result<List<OAuth2AuditEventVO>> listAuditEvents() {
        return Result.success(auditEventRecorder.listEvents());
    }

    /**
     * 清空已捕获的历史领域事件快照
     *
     * @return 清空完成标志
     */
    @DeleteMapping("/events")
    public Result<Boolean> clearAuditEvents() {
        auditEventRecorder.clear();
        return Result.success(true);
    }
}
