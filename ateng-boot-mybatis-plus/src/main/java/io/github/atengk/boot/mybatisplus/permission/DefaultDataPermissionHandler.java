package io.github.atengk.boot.mybatisplus.permission;

import io.github.atengk.boot.mybatisplus.annotation.DataScope;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.schema.Table;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 默认数据权限处理器实现（兜底透传，不追加任何过滤条件）
 * <p>
 * 仅在未注册业务自定义 {@link DataPermissionHandler} Bean 时作为占位兜底启用，
 * 并会在首次初始化/触发时输出显著 WARN 告警，防范生产开启 {@code data-permission.enabled=true} 后误以为已生效的安全盲区。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class DefaultDataPermissionHandler implements DataPermissionHandler {

    private static final Logger log = LoggerFactory.getLogger(DefaultDataPermissionHandler.class);

    private final AtomicBoolean warned = new AtomicBoolean(false);

    @Override
    public Expression getSqlSegment(Table table, Expression where, String mappedStatementId, DataScope dataScope) {
        if (warned.compareAndSet(false, true)) {
            log.warn("检测到当前正在使用兜底透传实现 DefaultDataPermissionHandler（不追加任何权限过滤条件）。"
                    + "若需实际生效行级数据权限，请在 Spring 容器中注册自定义 DataPermissionHandler Bean！");
        }
        return null;
    }
}
