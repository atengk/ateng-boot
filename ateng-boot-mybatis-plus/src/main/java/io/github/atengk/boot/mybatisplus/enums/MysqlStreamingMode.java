package io.github.atengk.boot.mybatisplus.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * MySQL 游标流式查询驱动模式枚举
 * 针对 MySQL Connector/J 在默认连接串（{@code useCursorFetch=false}）下忽略正数 {@code fetchSize} 引发全量拉内存 OOM 的问题，
 * 提供自适应与显式模式控制。
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Getter
@AllArgsConstructor
public enum MysqlStreamingMode implements IBaseEnum<String> {

    /**
     * 智能自适应（默认）：探测 MySQL JDBC URL 是否显式开启 {@code useCursorFetch=true}；
     * 已开启时采用配置的正数 {@code fetchSize}，未开启时自动切换 {@link Integer#MIN_VALUE} 激活客户端真流式
     */
    AUTO("auto", "智能自适应真流式"),

    /**
     * 强制客户端流式：MySQL 下统一使用 {@link Integer#MIN_VALUE}（零 URL 改造，流式期间单连接独占）
     */
    MIN_VALUE("min_value", "强制客户端流式（Integer.MIN_VALUE）"),

    /**
     * 服务端游标拉取：统一使用配置的正数 {@code fetchSize}（需在 MySQL JDBC URL 中显式配置 {@code useCursorFetch=true}）
     */
    CURSOR_FETCH("cursor_fetch", "服务端游标拉取（正数 fetchSize）");

    /**
     * 模式编码
     */
    private final String code;

    /**
     * 模式说明
     */
    private final String label;
}
