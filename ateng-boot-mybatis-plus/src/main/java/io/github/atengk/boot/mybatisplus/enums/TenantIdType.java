package io.github.atengk.boot.mybatisplus.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 行级多租户标识 SQL 字面量类型策略枚举
 * 控制 {@link io.github.atengk.boot.mybatisplus.tenant.DefaultTenantLineHandler} 将租户标识渲染为
 * {@code LongValue} 还是 {@code StringValue}，防止数据库隐式类型转换引发索引失效或跨租户串号越权。
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Getter
@AllArgsConstructor
public enum TenantIdType implements IBaseEnum<String> {

    /**
     * 智能自适应（默认）：仅无前导零的纯 ASCII 数字渲染为 {@code LongValue}，
     * 含前导零（如 {@code "00123"}）、超长数字或非数字文本一律保持 {@code StringValue}
     */
    AUTO("auto", "智能自适应（前导零保护）"),

    /**
     * 严格长整型：强制按 {@code LongValue} 渲染，遇到非合法整数租户 ID 立即 Fail-Fast 阻断，
     * 彻底杜绝 MySQL 将非法字符串隐式转为 0 导致越权读取公共租户数据
     */
    LONG("long", "严格长整型 BIGINT"),

    /**
     * 严格字符串型：强制按 {@code StringValue} 渲染，保障 {@code VARCHAR} 租户列 100% 命中索引且兼容 PostgreSQL
     */
    STRING("string", "严格字符串 VARCHAR");

    /**
     * 策略编码
     */
    private final String code;

    /**
     * 策略说明
     */
    private final String label;
}
