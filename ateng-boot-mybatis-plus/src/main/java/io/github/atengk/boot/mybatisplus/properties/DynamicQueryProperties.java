package io.github.atengk.boot.mybatisplus.properties;

import org.springframework.validation.Errors;

/**
 * 动态查询转译引擎配置属性
 * 提供动态查询转译引擎的全局开关、防 DoS 硬上限、LIKE 通配符转义与严格类型校验配置。
 *
 * @author Ateng
 * @since 2026-10-19
 */
public class DynamicQueryProperties {

    /**
     * 是否启用动态查询转译引擎（默认 true）
     */
    private boolean enabled = true;

    /**
     * 单次动态查询允许的最大过滤条件数量（默认 50，防恶意大条件树 DoS）
     */
    private int maxConditions = 50;

    /**
     * 单个 IN / NOT_IN 条件允许的最大元素数量（默认 1000，防 Oracle ORA-01795 与 PG 参数上限击穿）
     */
    private int maxInSize = 1000;

    /**
     * 单次动态查询允许的最大 OR 分组数量（默认 10）
     */
    private int maxOrGroups = 10;

    /**
     * 单次动态查询允许的最大排序项数量（默认 20，对齐 PageQuery.MAX_SORTS）
     */
    private int maxSorts = 20;

    /**
     * 是否对 LIKE / LIKE_LEFT / LIKE_RIGHT 入参中的通配符（%、_、\）执行转义（默认 true）
     */
    private boolean escapeLikeWildcards = true;

    /**
     * 是否允许前端使用含前导通配符的操作符（LIKE / LIKE_LEFT，默认 true；高并发核心表可设为 false 禁止全表扫）
     */
    private boolean allowLeftLike = true;

    /**
     * LIKE 模糊匹配词最大字符长度（默认 256，防超长通配符匹配引发 DB CPU 飙升）
     */
    private int maxLikeValueLength = 256;

    /**
     * 是否开启严格类型转换（默认 true）：当入参无法转换为目标字段类型（如向整型列传 "abc"）时
     * 立即抛出 BusinessException 快速失败，严防 MySQL 隐式转 0 误查或 PostgreSQL 500 崩溃
     */
    private boolean strictTypeConversion = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getMaxConditions() {
        return maxConditions;
    }

    public void setMaxConditions(int maxConditions) {
        this.maxConditions = maxConditions;
    }

    public int getMaxInSize() {
        return maxInSize;
    }

    public void setMaxInSize(int maxInSize) {
        this.maxInSize = maxInSize;
    }

    public int getMaxOrGroups() {
        return maxOrGroups;
    }

    public void setMaxOrGroups(int maxOrGroups) {
        this.maxOrGroups = maxOrGroups;
    }

    public int getMaxSorts() {
        return maxSorts;
    }

    public void setMaxSorts(int maxSorts) {
        this.maxSorts = maxSorts;
    }

    public boolean isEscapeLikeWildcards() {
        return escapeLikeWildcards;
    }

    public void setEscapeLikeWildcards(boolean escapeLikeWildcards) {
        this.escapeLikeWildcards = escapeLikeWildcards;
    }

    public boolean isAllowLeftLike() {
        return allowLeftLike;
    }

    public void setAllowLeftLike(boolean allowLeftLike) {
        this.allowLeftLike = allowLeftLike;
    }

    public int getMaxLikeValueLength() {
        return maxLikeValueLength;
    }

    public void setMaxLikeValueLength(int maxLikeValueLength) {
        this.maxLikeValueLength = maxLikeValueLength;
    }

    public boolean isStrictTypeConversion() {
        return strictTypeConversion;
    }

    public void setStrictTypeConversion(boolean strictTypeConversion) {
        this.strictTypeConversion = strictTypeConversion;
    }

    /**
     * 执行启动期配置合法性校验
     *
     * @param prefix 嵌套属性路径前缀
     * @param errors Spring 校验错误收集器
     */
    public void validate(String prefix, Errors errors) {
        if (maxConditions < 1) {
            errors.rejectValue(prefix + ".maxConditions", "min.invalid",
                    "动态查询最大条件数 maxConditions 必须大于等于 1，当前值: " + maxConditions);
        }
        if (maxInSize < 1) {
            errors.rejectValue(prefix + ".maxInSize", "min.invalid",
                    "动态查询 IN 最大元素数 maxInSize 必须大于等于 1，当前值: " + maxInSize);
        }
        if (maxOrGroups < 1) {
            errors.rejectValue(prefix + ".maxOrGroups", "min.invalid",
                    "动态查询最大 OR 分组数 maxOrGroups 必须大于等于 1，当前值: " + maxOrGroups);
        }
        if (maxSorts < 1) {
            errors.rejectValue(prefix + ".maxSorts", "min.invalid",
                    "动态查询最大排序字段数 maxSorts 必须大于等于 1，当前值: " + maxSorts);
        }
        if (maxLikeValueLength < 1) {
            errors.rejectValue(prefix + ".maxLikeValueLength", "min.invalid",
                    "动态查询 LIKE 匹配词最大长度 maxLikeValueLength 必须大于等于 1，当前值: " + maxLikeValueLength);
        }
    }
}
