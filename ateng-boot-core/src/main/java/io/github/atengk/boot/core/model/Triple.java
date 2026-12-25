package io.github.atengk.boot.core.model;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;
import java.util.function.Function;

/**
 * 通用三元组不可变载体（基于 JDK 17 Record 原生实现）
 * 适用于跨层多维度属性返回、范围区间三要素（如起始-中介-截止）与轻量多元容器场景
 *
 * @param <L> 左值类型
 * @param <M> 中间值类型
 * @param <R> 右值类型
 * @param left   左值元素
 * @param middle 中间值元素
 * @param right  右值元素
 * @author Ateng
 * @since 2026-10-17
 */
public record Triple<L, M, R>(L left, M middle, R right) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 静态工厂便捷构造方法
     *
     * @param left   左值元素
     * @param middle 中间值元素
     * @param right  右值元素
     * @param <L>    左值类型
     * @param <M>    中间值类型
     * @param <R>    右值类型
     * @return 新建的不可变 Triple 实例
     */
    public static <L, M, R> Triple<L, M, R> of(L left, M middle, R right) {
        return new Triple<>(left, middle, right);
    }

    /**
     * 获取左值（JavaBean 风格别名，标注 @JsonIgnore 避免与 Record 组件重复序列化）
     *
     * @return 左值元素
     */
    @JsonIgnore
    public L getLeft() {
        return left;
    }

    /**
     * 获取中间值（JavaBean 风格别名，标注 @JsonIgnore 避免与 Record 组件重复序列化）
     *
     * @return 中间值元素
     */
    @JsonIgnore
    public M getMiddle() {
        return middle;
    }

    /**
     * 获取右值（JavaBean 风格别名，标注 @JsonIgnore 避免与 Record 组件重复序列化）
     *
     * @return 右值元素
     */
    @JsonIgnore
    public R getRight() {
        return right;
    }

    /**
     * 函数式转换左值元素
     *
     * @param mapper 左值转换函数
     * @param <NL>   新左值类型
     * @return 转换后的新 Triple
     */
    public <NL> Triple<NL, M, R> mapLeft(Function<? super L, ? extends NL> mapper) {
        Objects.requireNonNull(mapper, "mapper 不能为空");
        return new Triple<>(mapper.apply(left), middle, right);
    }

    /**
     * 函数式转换中间值元素
     *
     * @param mapper 中间值转换函数
     * @param <NM>   新中间值类型
     * @return 转换后的新 Triple
     */
    public <NM> Triple<L, NM, R> mapMiddle(Function<? super M, ? extends NM> mapper) {
        Objects.requireNonNull(mapper, "mapper 不能为空");
        return new Triple<>(left, mapper.apply(middle), right);
    }

    /**
     * 函数式转换右值元素
     *
     * @param mapper 右值转换函数
     * @param <NR>   新右值类型
     * @return 转换后的新 Triple
     */
    public <NR> Triple<L, M, NR> mapRight(Function<? super R, ? extends NR> mapper) {
        Objects.requireNonNull(mapper, "mapper 不能为空");
        return new Triple<>(left, middle, mapper.apply(right));
    }
}
