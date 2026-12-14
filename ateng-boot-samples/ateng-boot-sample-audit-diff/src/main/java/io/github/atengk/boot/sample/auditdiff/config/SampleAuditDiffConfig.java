package io.github.atengk.boot.sample.auditdiff.config;

import io.github.atengk.boot.auditdiff.spi.AuditDiffOperatorProvider;
import io.github.atengk.boot.auditdiff.spi.DiffFieldRedactor;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.sample.auditdiff.model.SystemConfigParam;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Locale;
import java.util.Map;

/**
 * 样例扩展 SPI 与离线内存事务管理配置类
 * 提供零数据库内存 {@link PlatformTransactionManager}、防线 3 动态条件敏感遮蔽及操作人姓名解析扩展
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Configuration(proxyBeanMethods = false)
public class SampleAuditDiffConfig {

    private static final Map<String, String> SAMPLE_USER_NAMES = Map.of(
            "u-1001", "张明",
            "u-1002", "李华",
            "u-admin", "系统管理员"
    );

    /**
     * 注册内存事务管理器，用于在零 DB 沙箱下演示真实 Spring 事务提交后留痕与回滚零幻影行为
     *
     * @return 内存事务管理器
     */
    @Bean
    public PlatformTransactionManager sampleTransactionManager() {
        return new InMemoryTransactionManager();
    }

    /**
     * 注册编程式事务模板
     *
     * @param sampleTransactionManager 内存事务管理器
     * @return 事务执行模板
     */
    @Bean
    public TransactionTemplate sampleTransactionTemplate(PlatformTransactionManager sampleTransactionManager) {
        return new TransactionTemplate(sampleTransactionManager);
    }

    /**
     * 注册防线 3 动态条件敏感遮蔽钩子（按动态参数标记、键名特征或 Map 前缀动态保护值明文）
     *
     * @return 有序动态敏感遮蔽处理器
     */
    @Bean
    @Order(10)
    public DiffFieldRedactor systemParamFieldRedactor() {
        return context -> {
            Object oldOwner = context.getOldOwner();
            Object newOwner = context.getNewOwner();
            if ((oldOwner instanceof SystemConfigParam || newOwner instanceof SystemConfigParam)
                    && "paramValue".equals(context.getFieldName())) {
                if (isSensitiveParam(oldOwner) || isSensitiveParam(newOwner)) {
                    return true;
                }
            }
            String fieldPath = context.getFieldPath();
            String fieldName = context.getFieldName();
            return hasDynamicSensitivePrefix(fieldPath) || hasDynamicSensitivePrefix(fieldName);
        };
    }

    /**
     * 注册模块自治当前操作人解析 SPI，基于 {@link UserContextHolder} 补齐中文操作人姓名
     *
     * @return 操作人解析提供者
     */
    @Bean
    public AuditDiffOperatorProvider sampleAuditDiffOperatorProvider() {
        return () -> {
            String userId = UserContextHolder.getUserId();
            if (userId == null || userId.isBlank()) {
                return null;
            }
            return SAMPLE_USER_NAMES.getOrDefault(userId.trim(), "体验操作员");
        };
    }

    private static boolean isSensitiveParam(Object owner) {
        if (!(owner instanceof SystemConfigParam param)) {
            return false;
        }
        if (param.isSensitive()) {
            return true;
        }
        return hasDynamicSensitivePrefix(param.getParamKey());
    }

    private static boolean hasDynamicSensitivePrefix(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return false;
        }
        String normalized = identifier.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("secret.")
                || normalized.startsWith("credential.")
                || normalized.contains(".secret.")
                || normalized.contains(".credential.");
    }

    private static final class InMemoryTransactionManager extends AbstractPlatformTransactionManager {

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
