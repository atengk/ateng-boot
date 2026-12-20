package io.github.atengk.boot.core.spi;

import java.util.Set;

/**
 * 免受行级多租户过滤的数据表白名单贡献 SPI
 * 供各基础设施 Starter（如 Flyway 历史表清单）及业务插件以零编译耦合方式向持久层多租户处理器贡献平台级忽略表名集合
 *
 * @author Ateng
 * @since 2026-12-02
 */
@FunctionalInterface
public interface TenantIgnoreTableProvider {

    /**
     * 获取当前贡献者声明免受行级多租户过滤的数据表名集合
     *
     * @return 免租户过滤表名集合（无数据时应返回空集合，严禁返回 {@code null}）
     */
    Set<String> getIgnoreTables();
}
