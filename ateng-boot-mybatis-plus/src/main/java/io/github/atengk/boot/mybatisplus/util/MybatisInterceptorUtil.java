package io.github.atengk.boot.mybatisplus.util;

import org.apache.ibatis.plugin.Plugin;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.reflection.SystemMetaObject;
import org.springframework.core.annotation.AnnotatedElementUtils;

import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * MyBatis / MyBatis-Plus 拦截器与插件底层公共基础设施工具类
 * 提供带环检测的 JDK 17 合规代理拆包（Plugin 还原）、基于 JDK 17 {@link StackWalker} 的零全栈物化调用定位、
 * 衍生 {@code MappedStatement} 方法名归一化以及支持父接口继承与元注解组合的 Mapper 注解解析能力。
 *
 * @author Ateng
 * @since 2026-10-22
 */
public final class MybatisInterceptorUtil {

    private static final int MAX_UNWRAP_DEPTH = 32;
    private static final int DEFAULT_EXTERNAL_CACHE_CAP = 4096;
    private static final StackWalker STACK_WALKER = StackWalker.getInstance();

    private MybatisInterceptorUtil() {
        // 工具类私有构造
    }

    /**
     * 迭代拆解 JDK 动态代理与 MyBatis 原生 {@link Plugin} 包装，获取最终底层的物理目标对象
     * 内置引用环检测与深度上限（32 层），采用 JDK 17 合规的 {@link Proxy#getInvocationHandler(Object)} 规避受保护字段访问。
     *
     * @param target 待拆包的目标对象或代理对象
     * @return 最终物理目标对象（若传入 null 则返回 null）
     */
    public static Object realTarget(Object target) {
        if (target == null) {
            return null;
        }
        Object current = target;
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int depth = 0; current != null && depth < MAX_UNWRAP_DEPTH && visited.add(current); depth++) {
            if (!Proxy.isProxyClass(current.getClass())) {
                return current;
            }
            InvocationHandler handler = Proxy.getInvocationHandler(current);
            if (!(handler instanceof Plugin)) {
                return current;
            }
            MetaObject metaObject = SystemMetaObject.forObject(handler);
            if (!metaObject.hasGetter("target")) {
                return current;
            }
            Object next = metaObject.getValue("target");
            if (next == null || next == current) {
                return current;
            }
            current = next;
        }
        return current;
    }

    /**
     * 基于 JDK 17 {@link StackWalker} 惰性短路遍历调用栈，智能穿透底层持久层、中间件、Spring 容器与代理切面，
     * 定位第一处发起调用的真实业务代码位置（如 Service、Controller 或测试类）。
     *
     * @return 格式化调用位置描述："类名.方法名(文件名:行号)"，无法解析时保底返回 "UNKNOWN"
     */
    public static String resolveCallLocation() {
        return STACK_WALKER.walk(frames -> frames
                .filter(frame -> !isFrameworkClass(frame.getClassName()))
                .findFirst()
                .map(frame -> frame.getClassName() + "." + frame.getMethodName()
                        + "(" + frame.getFileName() + ":" + frame.getLineNumber() + ")")
                .orElse("UNKNOWN"));
    }

    /**
     * 判断指定类名是否属于需要穿透过滤的框架基础设施类
     * 先过滤所有底层基础设施、容器、代理与测试引擎包前缀，再放行业务类与用户测试类，避免 JUnit/SpringBootTest 框架类误判。
     *
     * @param className 类的全限定类名
     * @return 若属于框架类返回 true，业务类返回 false
     */
    public static boolean isFrameworkClass(String className) {
        if (className == null || className.isBlank()) {
            return true;
        }
        if (className.contains("$$")
                || className.startsWith("java.")
                || className.startsWith("jdk.")
                || className.startsWith("sun.")
                || className.startsWith("org.apache.ibatis.")
                || className.startsWith("org.mybatis.spring.")
                || className.startsWith("com.baomidou.mybatisplus.")
                || className.startsWith("org.springframework.")
                || className.startsWith("org.aopalliance.")
                || className.startsWith("org.apache.tomcat.")
                || className.startsWith("org.apache.catalina.")
                || className.startsWith("io.undertow.")
                || className.startsWith("org.eclipse.jetty.")
                || className.startsWith("reactor.")
                || className.startsWith("com.zaxxer.hikari.")
                || className.startsWith("com.alibaba.druid.")
                || className.startsWith("org.apache.maven.")
                || className.startsWith("org.junit.")
                || className.startsWith("org.mockito.")
                || className.startsWith("jakarta.")
                || className.startsWith("javax.")
                || className.startsWith("cglib.")
                || className.startsWith("javassist.")
                || className.startsWith("net.bytebuddy.")) {
            return true;
        }
        // 本模块生产类跳过，但保留本模块单元测试类（*Test / *Test$*）作为测试调用方锚点
        if (className.startsWith("io.github.atengk.boot.mybatisplus.")) {
            String simplePart = className.substring(className.lastIndexOf('.') + 1);
            return !(simplePart.endsWith("Test") || simplePart.contains("Test$"));
        }
        return false;
    }

    /**
     * 归一化 MappedStatement 衍生方法名，自动剥离 MyBatis-Plus 分页 count（{@code _mpCount}）、
     * 动态方言自适应（{@code $dynamicAdaptive}）、MyBatis {@code !selectKey} 与 PageHelper {@code _COUNT} 后缀。
     *
     * @param methodName Mapper 方法名或衍生方法名
     * @return 剥离衍生后缀后的真实 Mapper 方法名
     */
    public static String normalizeStatementMethodName(String methodName) {
        if (methodName == null || methodName.isBlank()) {
            return methodName;
        }
        String normalized = methodName;
        boolean changed;
        do {
            changed = false;
            if (normalized.endsWith("_mpCount")) {
                normalized = normalized.substring(0, normalized.length() - "_mpCount".length());
                changed = true;
            }
            if (normalized.endsWith("_COUNT")) {
                normalized = normalized.substring(0, normalized.length() - "_COUNT".length());
                changed = true;
            }
            if (normalized.endsWith("!selectKey")) {
                normalized = normalized.substring(0, normalized.length() - "!selectKey".length());
                changed = true;
            }
            if (normalized.endsWith("$dynamicAdaptive")) {
                normalized = normalized.substring(0, normalized.length() - "$dynamicAdaptive".length());
                changed = true;
            } else if (normalized.contains("$dynamicAdaptive")) {
                normalized = normalized.replace("$dynamicAdaptive", "");
                changed = true;
            }
        } while (changed);
        return normalized;
    }

    /**
     * 解析 MappedStatement 对应的 Mapper 接口类或具体方法上的指定注解（含父接口继承与元注解组合）
     * 优先匹配具体方法上的注解，其次匹配 Mapper 接口（含其继承的父接口）级别注解。
     *
     * @param mappedStatementId MyBatis 映射语句唯一标识（如 io.github.atengk.sample.mapper.UserMapper.selectList）
     * @param annotationClass   目标注解类型
     * @param <A>               注解泛型
     * @return 包含注解实例的 Optional，未找到时返回 Optional.empty()
     */
    public static <A extends Annotation> Optional<A> resolveMapperAnnotation(String mappedStatementId, Class<A> annotationClass) {
        if (mappedStatementId == null || mappedStatementId.isBlank() || annotationClass == null) {
            return Optional.empty();
        }
        int lastDotIndex = mappedStatementId.lastIndexOf('.');
        if (lastDotIndex <= 0) {
            return Optional.empty();
        }

        String className = mappedStatementId.substring(0, lastDotIndex);
        String rawMethodName = mappedStatementId.substring(lastDotIndex + 1);
        String methodName = normalizeStatementMethodName(rawMethodName);

        Class<?> mapperClass = loadMapperClassQuietly(className);
        if (mapperClass == null) {
            return Optional.empty();
        }

        // 1. 优先匹配具体方法（先扫当前接口声明方法，再扫继承接口方法；支持元注解组合）
        A methodAnno = findAnnotationOnMethod(mapperClass, methodName, annotationClass);
        if (methodAnno != null) {
            return Optional.of(methodAnno);
        }

        // 2. 其次匹配 Mapper 接口及所有父接口上的类级别注解（Java @Inherited 对接口无效，使用 Spring 合并解析）
        A classAnno = AnnotatedElementUtils.findMergedAnnotation(mapperClass, annotationClass);
        return Optional.ofNullable(classAnno);
    }

    /**
     * 解析 MappedStatement 对应的可重复注解集合（同时支持容器注解与单注解，方法级优先于接口类级）
     *
     * @param mappedStatementId MyBatis 映射语句唯一标识
     * @param annotationClass   可重复目标注解类型
     * @param <A>               注解泛型
     * @return 注解集合（无匹配时返回空集合）
     */
    public static <A extends Annotation> Set<A> resolveRepeatableMapperAnnotations(
            String mappedStatementId, Class<A> annotationClass) {
        if (mappedStatementId == null || mappedStatementId.isBlank() || annotationClass == null) {
            return Collections.emptySet();
        }
        int lastDotIndex = mappedStatementId.lastIndexOf('.');
        if (lastDotIndex <= 0) {
            return Collections.emptySet();
        }
        String className = mappedStatementId.substring(0, lastDotIndex);
        String rawMethodName = mappedStatementId.substring(lastDotIndex + 1);
        String methodName = normalizeStatementMethodName(rawMethodName);

        Class<?> mapperClass = loadMapperClassQuietly(className);
        if (mapperClass == null) {
            return Collections.emptySet();
        }

        // 1. 先检查当前接口声明方法，再检查公开继承方法
        for (Method method : mapperClass.getDeclaredMethods()) {
            if (method.getName().equals(methodName)) {
                Set<A> found = AnnotatedElementUtils.findMergedRepeatableAnnotations(method, annotationClass);
                if (!found.isEmpty()) {
                    return found;
                }
            }
        }
        for (Method method : mapperClass.getMethods()) {
            if (method.getName().equals(methodName)) {
                Set<A> found = AnnotatedElementUtils.findMergedRepeatableAnnotations(method, annotationClass);
                if (!found.isEmpty()) {
                    return found;
                }
            }
        }
        // 2. 回退接口及父接口级注解
        return AnnotatedElementUtils.findMergedRepeatableAnnotations(mapperClass, annotationClass);
    }

    /**
     * 判断 MappedStatement 对应的 Mapper 接口类或具体方法是否标注了指定注解
     * 采用无锁计算 + 有界写入防虚拟线程在 {@code ConcurrentHashMap.computeIfAbsent} 桶锁内执行类加载。
     *
     * @param mappedStatementId MyBatis 映射语句唯一标识
     * @param annotationClass   目标注解类型
     * @param cache             并发缓存 Map（可为 null，若传入则自动读写缓存）
     * @param <A>               注解泛型
     * @return true 表示存在该注解
     */
    public static <A extends Annotation> boolean hasMapperAnnotation(String mappedStatementId,
                                                                    Class<A> annotationClass,
                                                                    Map<String, Boolean> cache) {
        if (mappedStatementId == null || mappedStatementId.isBlank() || annotationClass == null) {
            return false;
        }
        if (cache != null) {
            Boolean cached = cache.get(mappedStatementId);
            if (cached != null) {
                return cached;
            }
            boolean present = resolveMapperAnnotation(mappedStatementId, annotationClass).isPresent();
            if (cache.size() < DEFAULT_EXTERNAL_CACHE_CAP) {
                cache.putIfAbsent(mappedStatementId, present);
            }
            return present;
        }
        return resolveMapperAnnotation(mappedStatementId, annotationClass).isPresent();
    }

    private static <A extends Annotation> A findAnnotationOnMethod(
            Class<?> mapperClass, String methodName, Class<A> annotationClass) {
        for (Method method : mapperClass.getDeclaredMethods()) {
            if (method.getName().equals(methodName)) {
                A found = AnnotatedElementUtils.findMergedAnnotation(method, annotationClass);
                if (found != null) {
                    return found;
                }
            }
        }
        for (Method method : mapperClass.getMethods()) {
            if (method.getName().equals(methodName)) {
                A found = AnnotatedElementUtils.findMergedAnnotation(method, annotationClass);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static Class<?> loadMapperClassQuietly(String className) {
        ClassLoader tccl = Thread.currentThread().getContextClassLoader();
        if (tccl != null) {
            try {
                return Class.forName(className, false, tccl);
            } catch (ClassNotFoundException | LinkageError ignored) {
                // 回退至当前类加载器
            }
        }
        try {
            return Class.forName(className, false, MybatisInterceptorUtil.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError ignored) {
            // 兼容外部动态 SQL 或运行时 Synthetic 语句
            return null;
        }
    }
}
