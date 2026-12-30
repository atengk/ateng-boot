package io.github.atengk.boot.core.code;

import java.io.Serializable;
import java.util.Objects;

/**
 * 业务响应状态码标准契约接口
 *
 * @author Ateng
 * @since 2026-10-15
 */
public interface IResultCode extends Serializable {

    /**
     * 获取业务状态码
     *
     * @return 状态码整数值
     */
    Integer getCode();

    /**
     * 获取状态描述信息
     *
     * @return 描述文案
     */
    String getMsg();

    /**
     * 获取国际化消息键（默认按 {@code "error." + getCode()} 约定推导）
     *
     * @return 国际化消息键；当状态码为 null 时返回 null
     */
    default String getMessageKey() {
        Integer code = getCode();
        return code != null ? "error." + code : null;
    }

    /**
     * 判断当前状态码是否表征业务成功（code == 200）
     *
     * @return 成功返回 true，否则返回 false
     */
    default boolean isSuccess() {
        return Integer.valueOf(200).equals(getCode());
    }

    /**
     * 反查当前状态码归属的标准领域号段
     *
     * @return 归属号段；若不在 1000~9999 标准区间内返回 null
     */
    default ResultCodeSegment getSegment() {
        return ResultCodeSegment.of(this);
    }

    /**
     * 快捷构建轻量不可变匿名状态码实例
     *
     * @param code 业务状态码（非空）
     * @param msg  提示文案
     * @return 不可变 IResultCode 实例
     */
    static IResultCode of(Integer code, String msg) {
        Objects.requireNonNull(code, "code 不能为空");
        return new SimpleResultCode(code, msg);
    }

    /**
     * 轻量不可变匿名状态码实现
     */
    record SimpleResultCode(Integer code, String msg) implements IResultCode {
        @Override
        public Integer getCode() {
            return code;
        }

        @Override
        public String getMsg() {
            return msg;
        }
    }
}
