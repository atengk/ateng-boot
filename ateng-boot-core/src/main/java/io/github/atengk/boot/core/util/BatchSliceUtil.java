package io.github.atengk.boot.core.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 大批量切片流式处理实用工具
 * 提供基于原生 subList 视图的零内存额外分配分批切片（防 OOM 批量流转）
 *
 * @author Ateng
 * @since 2026-11-01
 */
public final class BatchSliceUtil {

    private BatchSliceUtil() {
    }

    /**
     * 将目标列表按照指定切片大小切分为多个子列表视图
     *
     * @param list      原始列表
     * @param sliceSize 切片批次大小（必须大于 0）
     * @param <T>       元素泛型
     * @return 分批子列表集合；若入参列表为空则返回空集合
     */
    public static <T> List<List<T>> slice(List<T> list, int sliceSize) {
        if (sliceSize <= 0) {
            throw new IllegalArgumentException("sliceSize must be greater than 0");
        }
        if (CollectionUtil.isEmpty(list)) {
            return Collections.emptyList();
        }
        return CollectionUtil.partition(list, sliceSize);
    }

    /**
     * 分批遍历消费指定列表
     *
     * @param list          原始列表
     * @param sliceSize     切片批次大小（必须大于 0）
     * @param sliceConsumer 每批切片消费器
     * @param <T>           元素泛型
     */
    public static <T> void forEachSlice(List<T> list, int sliceSize, Consumer<List<T>> sliceConsumer) {
        if (sliceSize <= 0) {
            throw new IllegalArgumentException("sliceSize must be greater than 0");
        }
        Objects.requireNonNull(sliceConsumer, "sliceConsumer must not be null");
        if (CollectionUtil.isEmpty(list)) {
            return;
        }
        List<List<T>> slices = CollectionUtil.partition(list, sliceSize);
        for (List<T> batch : slices) {
            sliceConsumer.accept(batch);
        }
    }

    /**
     * 分批映射并聚合转换结果（适用于大批量数据库 IN 查询、RPC 批查聚合）
     *
     * @param list        原始列表
     * @param sliceSize   切片批次大小（必须大于 0）
     * @param sliceMapper 每批切片映射函数（允许单批返回 null 或空集合）
     * @param <T>         输入元素泛型
     * @param <R>         输出元素泛型
     * @return 按批次顺序汇总后的结果列表；若输入列表为空则返回不可变空列表
     */
    public static <T, R> List<R> mapSlice(List<T> list, int sliceSize, Function<List<T>, List<R>> sliceMapper) {
        if (sliceSize <= 0) {
            throw new IllegalArgumentException("sliceSize must be greater than 0");
        }
        Objects.requireNonNull(sliceMapper, "sliceMapper must not be null");
        if (CollectionUtil.isEmpty(list)) {
            return Collections.emptyList();
        }
        List<List<T>> slices = CollectionUtil.partition(list, sliceSize);
        List<R> result = new ArrayList<>(list.size());
        for (List<T> batch : slices) {
            List<R> mapped = sliceMapper.apply(batch);
            if (CollectionUtil.isNotEmpty(mapped)) {
                result.addAll(mapped);
            }
        }
        return result;
    }
}
