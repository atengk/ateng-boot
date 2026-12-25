package io.github.atengk.boot.core.model;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.io.Serial;
import java.io.Serializable;
import java.util.AbstractMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * 通用双元组不可变载体（基于 JDK 17 Record 原生实现）
 * 适用于方法多值返回、映射对关联与轻量二元容器场景，严格保障线程安全与值对象语义
 *
 * @param <L> 左值类型
 * @param <R> 右值类型
 * @param left  左值元素
 * @param right 右值元素
 * @author Ateng
 * @since 2026-10-17
 */
public record Pair<L, R>(L left, R right) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 静态工厂便捷构造方法
     *
     * @param left  左值元素
     * @param right 右值元素
     * @param <L>   左值类型
     * @param <R>   右值类型
     * @return 新建的不可变 Pair 实例
     */
    public static <L, R> Pair<L, R> of(L left, R right) {
        return new Pair<>(left, right);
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
     * 获取右值（JavaBean 风格别名，标注 @JsonIgnore 避免与 Record 组件重复序列化）
     *
     * @return 右值元素
     */
    @JsonIgnore
    public R getRight() {
        return right;
    }

    /**
     * 获取键（Map.Entry 风格别名，标注 @JsonIgnore 避免 JSON 输出冗余 key 字段）
     *
     * @return 键元素（即左值）
     */
    @JsonIgnore
    public L getKey() {
        return left;
    }

    /**
     * 获取值（Map.Entry 风格别名，标注 @JsonIgnore 避免 JSON 输出冗余 value 字段）
     *
     * @return 值元素（即右值）
     */
    @JsonIgnore
    public R getValue() {
        return right;
    }

    /**
     * 交换左右元素位置返回新 Pair
     *
     * @return 左右互换后的不可变 Pair
     */
    public Pair<R, L> swap() {
        return new Pair<>(right, left);
    }

    /**
     * 函数式转换左值元素
     *
     * @param mapper 左值转换函数
     * @param <NL>   新左值类型
     * @return 转换后的新 Pair
     */
    public <NL> Pair<NL, R> mapLeft(Function<? super L, ? extends NL> mapper) {
        Objects.requireNonNull(mapper, "mapper 不能为空");
        return new Pair<>(mapper.apply(left), right);
    }

    /**
     * 函数式转换右值元素
     *
     * @param mapper 右值转换函数
     * @param <NR>   新右值类型
     * @return 转换后的新 Pair
     */
    public <NR> Pair<L, NR> mapRight(Function<? super R, ? extends NR> mapper) {
        Objects.requireNonNull(mapper, "mapper 不能为空");
        return new Pair<>(left, mapper.apply(right));
    }

    /**
     * 转换为不可变 Map.Entry 视图
     *
     * @return 不可变 Map.Entry 实例
     */
    public Map.Entry<L, R> toMapEntry() {
        return new AbstractMap.SimpleImmutableEntry<>(left, right);
    }
}
