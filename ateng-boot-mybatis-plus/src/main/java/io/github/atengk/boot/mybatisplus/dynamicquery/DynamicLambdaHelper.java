package io.github.atengk.boot.mybatisplus.dynamicquery;

import lombok.extern.slf4j.Slf4j;

import java.io.Serializable;
import java.lang.invoke.SerializedLambda;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 动态方法引用反射与元数据推导工具
 * 基于 Java 原生 SerializedLambda 从 Serializable 函数式接口中提取目标方法名与全限定 StatementId，
 * 并通过 {@link ClassValue} 绑定类生命周期缓存，杜绝动态类加载器卸载时的静态强引用泄漏。
 *
 * @author Ateng
 * @since 2026-10-19
 */
@Slf4j
public final class DynamicLambdaHelper {

    private static final LambdaMeta EMPTY_META = new LambdaMeta(null, null);

    /**
     * 基于 ClassValue 的无泄漏元数据缓存（随目标 Lambda 类卸载自动回收）
     */
    private static final ClassValue<AtomicReference<LambdaMeta>> LAMBDA_META_CACHE = new ClassValue<>() {
        @Override
        protected AtomicReference<LambdaMeta> computeValue(Class<?> type) {
            return new AtomicReference<>();
        }
    };

    private DynamicLambdaHelper() {
    }

    /**
     * 从可序列化的函数式接口方法引用中提取方法名
     *
     * @param fn 方法引用实例（如 baseMapper::selectUserDeptPage）
     * @return 方法名（如 "selectUserDeptPage"），提取失败时返回 null
     */
    public static String resolveMethodName(Serializable fn) {
        LambdaMeta meta = resolveMeta(fn);
        return meta != null ? meta.implMethodName() : null;
    }

    /**
     * 从可序列化的函数式接口方法引用中提取 MyBatis 全限定 StatementId（如 com.example.UserMapper.selectUserDeptPage）
     * 优先用于多 Mapper 同名方法场景，消除仅按短方法名匹配时的命名冲突
     *
     * @param fn 方法引用实例（如 baseMapper::selectUserDeptPage）
     * @return 全限定 StatementId；无法解析所属类时返回 null
     */
    public static String resolveStatementId(Serializable fn) {
        LambdaMeta meta = resolveMeta(fn);
        if (meta == null || meta.implClassName() == null || meta.implMethodName() == null) {
            return null;
        }
        return meta.implClassName() + "." + meta.implMethodName();
    }

    private static LambdaMeta resolveMeta(Serializable fn) {
        if (fn == null) {
            return null;
        }
        AtomicReference<LambdaMeta> ref = LAMBDA_META_CACHE.get(fn.getClass());
        LambdaMeta cached = ref.get();
        if (cached != null) {
            return cached == EMPTY_META ? null : cached;
        }
        try {
            Method writeReplace = fn.getClass().getDeclaredMethod("writeReplace");
            writeReplace.setAccessible(true);
            SerializedLambda lambda = (SerializedLambda) writeReplace.invoke(fn);
            String implMethodName = lambda.getImplMethodName();
            String implClass = lambda.getImplClass();
            String normalizedClass = (implClass != null && !implClass.isBlank())
                    ? implClass.replace('/', '.')
                    : null;
            String normalizedMethod = (implMethodName != null && !implMethodName.isBlank())
                    ? implMethodName
                    : null;
            LambdaMeta resolved = (normalizedMethod != null)
                    ? new LambdaMeta(normalizedClass, normalizedMethod)
                    : EMPTY_META;
            ref.compareAndSet(null, resolved);
            return resolved == EMPTY_META ? null : resolved;
        } catch (Throwable e) {
            log.debug("无法从方法引用中反射提取元数据: {}", e.getMessage());
            ref.compareAndSet(null, EMPTY_META);
            return null;
        }
    }

    private record LambdaMeta(String implClassName, String implMethodName) {
    }
}
