package io.github.atengk.boot.core.model;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.github.atengk.boot.core.jackson.NumericLongSerializer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 分页查询参数基类
 * 封装分页核心入参要素（当前页码、每页容量与多字段排序），避免各业务模块散落定义
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Getter
@Setter
@ToString
@EqualsAndHashCode
public class PageQuery implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 默认起始页码
     */
    public static final long DEFAULT_CURRENT = 1L;

    /**
     * 默认每页记录条数
     */
    public static final long DEFAULT_SIZE = 10L;

    /**
     * 单页最大记录条数上限（防深分页与 OOM）
     */
    public static final long MAX_SIZE = 1000L;

    /**
     * 排序字段最大数量上限（防恶意大数组 ORDER BY DoS）
     */
    public static final int MAX_SORTS = 20;

    /**
     * 当前页码（从 1 开始，默认 1）
     */
    @Min(value = 1, message = "当前页码必须大于或等于 1")
    @JsonSerialize(using = NumericLongSerializer.class)
    private long current = DEFAULT_CURRENT;

    /**
     * 单页记录条数（默认 10）
     */
    @Min(value = 1, message = "单页条数必须大于或等于 1")
    @Max(value = MAX_SIZE, message = "单页条数最大不能超过 1000")
    @JsonSerialize(using = NumericLongSerializer.class)
    private long size = DEFAULT_SIZE;

    /**
     * 排序规则列表（支持多属性组合排序，最多 20 项）
     */
    @Valid
    @Size(max = MAX_SORTS, message = "排序字段数量不能超过 20 个")
    private List<SortItem> sorts = new ArrayList<>();

    /**
     * 默认构造方法
     */
    public PageQuery() {
    }

    /**
     * 指定当前页与每页大小的构造方法
     *
     * @param current 当前页码
     * @param size    单页大小
     */
    public PageQuery(long current, long size) {
        this.current = current;
        this.size = size;
    }

    /**
     * 获取排序规则列表（保底返回非空列表）
     *
     * @return 排序项列表
     */
    public List<SortItem> getSorts() {
        if (this.sorts == null) {
            this.sorts = new ArrayList<>();
        }
        return this.sorts;
    }

    /**
     * 设置排序规则列表（执行空安全防御）
     *
     * @param sorts 排序项列表
     */
    public void setSorts(List<SortItem> sorts) {
        if (sorts == null || sorts.isEmpty()) {
            this.sorts = new ArrayList<>();
            return;
        }
        List<SortItem> cleaned = new ArrayList<>(sorts.size());
        for (SortItem item : sorts) {
            if (item != null) {
                cleaned.add(item);
            }
        }
        this.sorts = cleaned;
    }

    /**
     * 添加排序项
     *
     * @param sortItem 排序项实例
     * @return 当前 PageQuery 实例（支持链式调用）
     */
    public PageQuery addSort(SortItem sortItem) {
        if (sortItem != null) {
            getSorts().add(sortItem);
        }
        return this;
    }

    /**
     * 快捷添加排序项
     *
     * @param property 排序属性名称
     * @param asc      true 为升序，false 为降序
     * @return 当前 PageQuery 实例（支持链式调用）
     */
    public PageQuery addSort(String property, boolean asc) {
        return addSort(SortItem.of(property, asc));
    }

    /**
     * 快捷添加排序项
     *
     * @param property  排序属性名称
     * @param direction 排序方向
     * @return 当前 PageQuery 实例（支持链式调用）
     */
    public PageQuery addSort(String property, SortItem.Direction direction) {
        return addSort(SortItem.of(property, direction));
    }

    /**
     * 快捷添加升序排序项
     *
     * @param property 排序属性名称
     * @return 当前 PageQuery 实例（支持链式调用）
     */
    public PageQuery addAsc(String property) {
        return addSort(SortItem.asc(property));
    }

    /**
     * 快捷添加降序排序项
     *
     * @param property 排序属性名称
     * @return 当前 PageQuery 实例（支持链式调用）
     */
    public PageQuery addDesc(String property) {
        return addSort(SortItem.desc(property));
    }

    /**
     * 获取安全纠偏后的当前页码
     * 若当前 current 小于 1，纠偏并返回 1L；否则返回原值
     *
     * @return 安全页码（>= 1）
     */
    public long safeCurrent() {
        return Math.max(1L, this.current);
    }

    /**
     * 获取安全纠偏后的单页容量
     * 若当前 size 小于 1，纠偏并返回默认值 10L；若超过上限 1000，截断并返回 1000L；否则返回原值
     *
     * @return 安全容量（1 <= size <= 1000）
     */
    public long safeSize() {
        if (this.size < 1L) {
            return DEFAULT_SIZE;
        }
        if (this.size > MAX_SIZE) {
            return MAX_SIZE;
        }
        return this.size;
    }

    /**
     * 原地将 current、size 与 sorts 修正为合法的安全区间值（支持链式调用）
     * current 纠偏为 safeCurrent()，size 纠偏为 safeSize()，过滤 sorts 中可能存在的 null 元素并截断超长排序项
     *
     * @return 当前 PageQuery 实例
     */
    public PageQuery normalize() {
        this.current = safeCurrent();
        this.size = safeSize();
        if (this.sorts != null && !this.sorts.isEmpty()) {
            this.sorts.removeIf(Objects::isNull);
            if (this.sorts.size() > MAX_SORTS) {
                this.sorts = new ArrayList<>(this.sorts.subList(0, MAX_SORTS));
            }
        }
        return this;
    }

    /**
     * 基于安全纠偏后的页码与单页容量计算分页偏移量（offset = (safeCurrent - 1) * safeSize）
     * 具备长整型乘法溢出防御，若相乘溢出则保底返回 Long.MAX_VALUE
     *
     * @return 分页起始偏移量记录行数（>= 0）
     */
    public long offset() {
        long c = safeCurrent();
        long s = safeSize();
        try {
            return Math.multiplyExact(c - 1L, s);
        } catch (ArithmeticException e) {
            return Long.MAX_VALUE;
        }
    }

    /**
     * 清空排序规则列表
     *
     * @return 当前 PageQuery 实例
     */
    public PageQuery clearSorts() {
        if (this.sorts != null) {
            this.sorts.clear();
        }
        return this;
    }
}
