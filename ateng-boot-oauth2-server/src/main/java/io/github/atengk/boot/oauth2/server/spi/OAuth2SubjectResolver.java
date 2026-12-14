package io.github.atengk.boot.oauth2.server.spi;

import io.github.atengk.boot.oauth2.server.model.OAuth2AuthenticatedSubject;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 当前已登录资源拥有者主体解析 SPI
 * 解耦授权服务器与宿主认证体系（如 Sa-Token、Spring Session、自定义网关鉴权上下文），
 * 授权端点与同意页桥接流程通过此 SPI 识别当前登录态并实施 {@code auth_req_id} 主体一致性校验
 *
 * @author Ateng
 * @since 2026-12-14
 */
@FunctionalInterface
public interface OAuth2SubjectResolver {

    /**
     * 从当前请求或线程上下文解析已登录的资源拥有者主体
     *
     * @param request 当前 HTTP 请求（纯编程式调用时可能为 {@code null}）
     * @return 已登录主体模型；未登录或会话失效时返回 {@code null}
     */
    OAuth2AuthenticatedSubject resolveCurrentSubject(HttpServletRequest request);

    /**
     * 在 RP-Initiated Logout 流程触发且开启主会话联动注销时执行当前宿主登录态退出清理
     * 默认空实现，确保与无会话或自定义无状态实现完全向后兼容
     *
     * @param request 当前 HTTP 请求（纯编程式调用时可能为 {@code null}）
     */
    default void logoutCurrentSession(HttpServletRequest request) {
    }
}
