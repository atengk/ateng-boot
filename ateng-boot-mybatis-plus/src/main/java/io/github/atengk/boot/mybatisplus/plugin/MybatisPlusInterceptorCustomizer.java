package io.github.atengk.boot.mybatisplus.plugin;

import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;

/**
 * {@link MybatisPlusInterceptor} 增量定制扩展点
 * <p>
 * 允许外部 Starter 或宿主应用在不覆盖默认 {@link MybatisPlusInterceptor} Bean 的前提下，
 * 按序追加、重排或定制内部 {@code InnerInterceptor} 插件链。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@FunctionalInterface
public interface MybatisPlusInterceptorCustomizer {

    /**
     * 对已构建的 {@link MybatisPlusInterceptor} 执行增量定制
     *
     * @param interceptor MyBatis-Plus 组合插件拦截器实例（非空）
     */
    void customize(MybatisPlusInterceptor interceptor);
}
