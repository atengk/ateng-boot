package io.github.atengk.boot.core.code;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * 基础通用响应状态码枚举
 *
 * @author Ateng
 * @since 2026-10-15
 */
@Getter
@AllArgsConstructor
public enum CommonResultCode implements IResultCode {

    /**
     * 操作成功
     */
    SUCCESS(200, "操作成功"),

    /**
     * 参数校验失败
     */
    BAD_REQUEST(400, "参数校验失败"),

    /**
     * 尚未登录或令牌已过期
     */
    UNAUTHORIZED(401, "尚未登录或令牌已过期"),

    /**
     * 权限不足，拒绝访问
     */
    FORBIDDEN(403, "权限不足，拒绝访问"),

    /**
     * 请求资源不存在
     */
    NOT_FOUND(404, "请求资源不存在"),

    /**
     * 请求方法不支持
     */
    METHOD_NOT_ALLOWED(405, "请求方法不支持"),

    /**
     * 不接受的媒体类型
     */
    NOT_ACCEPTABLE(406, "不接受的媒体类型"),

    /**
     * 请求超时
     */
    REQUEST_TIMEOUT(408, "请求超时"),

    /**
     * 上传文件大小超出限制
     */
    PAYLOAD_TOO_LARGE(413, "上传文件大小超出限制"),

    /**
     * 不支持的媒体类型
     */
    UNSUPPORTED_MEDIA_TYPE(415, "不支持的媒体类型"),

    /**
     * 数据冲突或并发版本不一致
     */
    CONFLICT(409, "数据冲突或并发版本不一致"),

    /**
     * 前置条件未满足
     */
    PRECONDITION_FAILED(412, "前置条件未满足"),

    /**
     * 语义无法处理的实体
     */
    UNPROCESSABLE_ENTITY(422, "请求参数语义校验未通过"),

    /**
     * 资源已锁定
     */
    LOCKED(423, "资源已锁定，请稍后再试"),

    /**
     * 访问过于频繁，请稍后再试（限流拦截）
     */
    TOO_MANY_REQUESTS(429, "访问过于频繁，请稍后再试"),

    /**
     * 系统繁忙，请稍后再试
     */
    INTERNAL_SERVER_ERROR(500, "系统繁忙，请稍后再试"),

    /**
     * 功能尚未实现
     */
    NOT_IMPLEMENTED(501, "功能尚未实现"),

    /**
     * 上游网关响应异常
     */
    BAD_GATEWAY(502, "上游服务响应异常"),

    /**
     * 服务暂不可用或处理超时
     */
    SERVICE_UNAVAILABLE(503, "服务暂不可用或处理超时"),

    /**
     * 上游网关超时
     */
    GATEWAY_TIMEOUT(504, "上游服务处理超时"),

    /**
     * 重复提交或操作过于频繁（历史保留编码 40003，向后兼容）
     */
    REPEAT_SUBMIT(40003, "操作过于频繁，请稍后再试");

    private static final Map<Integer, CommonResultCode> CODE_INDEX;

    static {
        Map<Integer, CommonResultCode> map = new HashMap<>();
        for (CommonResultCode item : values()) {
            map.put(item.code, item);
        }
        CODE_INDEX = Collections.unmodifiableMap(map);
    }

    /**
     * 状态码数值
     */
    private final Integer code;

    /**
     * 状态提示文本
     */
    private final String msg;

    /**
     * 根据整数状态码 O(1) 反查预置通用状态码枚举
     *
     * @param code 状态码数值
     * @return 对应的 CommonResultCode；未匹配或入参为 null 时返回 null
     */
    public static CommonResultCode fromCode(Integer code) {
        return code != null ? CODE_INDEX.get(code) : null;
    }
}
