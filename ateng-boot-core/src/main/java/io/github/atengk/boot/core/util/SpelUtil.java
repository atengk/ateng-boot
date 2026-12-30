package io.github.atengk.boot.core.util;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.core.exception.BusinessException;
import org.springframework.context.expression.MapAccessor;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.AccessException;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.EvaluationException;
import org.springframework.expression.Expression;
import org.springframework.expression.ParseException;
import org.springframework.expression.spel.SpelNode;
import org.springframework.expression.spel.ast.Assign;
import org.springframework.expression.spel.ast.MethodReference;
import org.springframework.expression.spel.ast.OpDec;
import org.springframework.expression.spel.ast.OpInc;
import org.springframework.expression.spel.ast.OpMultiply;
import org.springframework.expression.spel.ast.OperatorMatches;
import org.springframework.expression.spel.ast.OperatorPower;
import org.springframework.expression.spel.ast.Projection;
import org.springframework.expression.spel.ast.PropertyOrFieldReference;
import org.springframework.expression.spel.ast.Selection;
import org.springframework.expression.spel.ast.StringLiteral;
import org.springframework.expression.spel.standard.SpelExpression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.DataBindingPropertyAccessor;
import org.springframework.expression.spel.support.SimpleEvaluationContext;
import org.springframework.expression.spel.support.StandardEvaluationContext;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 安全受限 Spring 表达式语言（SpEL）静态求值门面
 * 默认采用 SimpleEvaluationContext 只读数据绑定模式，严格阻断构造器实例化、任意类加载（T(...)）与运行时高危反射，根治 SpEL 注入与 RCE 风险
 * 内置容量 1024 的 ConcurrentLruCache 缓存 AST 解析树，防止高频重复编译引发 CPU 尖刺与内存溢出
 * 支持方法参数语义自动提取并注册形参名与 #p0/#a0 别名，且提供显式可信逃逸舱
 *
 * @author Ateng
 * @since 2026-10-27
 */
public final class SpelUtil {

    public static final int DEFAULT_MAX_EXPRESSION_LENGTH = 512;
    public static final int DEFAULT_MAX_AST_DEPTH = 32;
    public static final int DEFAULT_MAX_AST_NODES = 128;
    public static final int DEFAULT_MAX_COLLECTION_TRANSFORM_DEPTH = 2;

    private static final int DEFAULT_CACHE_CAPACITY = 1024;
    private static final Set<String> BLOCKED_REFLECTION_MEMBERS = Set.of(
            "class", "getclass", "classloader", "getclassloader",
            "protectiondomain", "getprotectiondomain",
            "declaredmethods", "getdeclaredmethods",
            "declaredfields", "getdeclaredfields",
            "declaredconstructors", "getdeclaredconstructors",
            "forname"
    );
    private static final SpelExpressionParser PARSER = new SpelExpressionParser();
    private static final ParameterNameDiscoverer PARAMETER_NAME_DISCOVERER = new DefaultParameterNameDiscoverer();
    private static final MapAccessor READ_ONLY_MAP_ACCESSOR = new ReadOnlyMapAccessor();
    private static final ReentrantLock CACHE_CONFIG_LOCK = new ReentrantLock();
    private static volatile ConcurrentLruCache<String, Expression> expressionCache = new ConcurrentLruCache<>(DEFAULT_CACHE_CAPACITY);
    private static volatile ConcurrentLruCache<String, Expression> trustedExpressionCache = new ConcurrentLruCache<>(DEFAULT_CACHE_CAPACITY);

    private SpelUtil() {
    }

    /**
     * 重新配置 SpEL 编译表达式的 LRU 缓存规格（支持容量上限与 TTL 存活时间）
     * 前置校验容量与 TTL 合法性，并线程安全重建底层缓存
     *
     * @param maxCapacity 最大缓存条目容量（必须大于 0）
     * @param ttl         缓存条目存活时间（可为 null 或 Duration.ZERO 表示永不过期，不能为负数）
     * @throws IllegalArgumentException 当 maxCapacity <= 0 或 ttl 为负数时抛出
     */
    public static void configureCache(int maxCapacity, Duration ttl) {
        if (maxCapacity <= 0) {
            throw new IllegalArgumentException("maxCapacity 必须大于 0: " + maxCapacity);
        }
        if (ttl != null && ttl.isNegative()) {
            throw new IllegalArgumentException("ttl 不能为负数: " + ttl);
        }
        CACHE_CONFIG_LOCK.lock();
        try {
            expressionCache = new ConcurrentLruCache<>(maxCapacity, ttl);
            trustedExpressionCache = new ConcurrentLruCache<>(maxCapacity, ttl);
        } finally {
            if (CACHE_CONFIG_LOCK.isHeldByCurrentThread()) {
                CACHE_CONFIG_LOCK.unlock();
            }
        }
    }

    /**
     * 解析 SpEL 表达式字符串并缓存 AST 解析结果（解析动作置于缓存锁外执行，防慢编译阻塞并发读取）
     *
     * @param expression 待解析的 SpEL 表达式字符串（非空且非空白串）
     * @return 编译解析后的 Expression 实例
     * @throws BusinessException 当表达式为空或解析语法错误时抛出
     */
    public static Expression parseExpression(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "SpEL 表达式不能为空或空白串");
        }
        Expression cached = expressionCache.get(expression);
        if (cached != null) {
            return cached;
        }
        Expression parsed = compileExpression(expression);
        return expressionCache.computeIfAbsent(expression, key -> parsed);
    }

    private static Expression parseTrustedExpression(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "SpEL 表达式不能为空或空白串");
        }
        Expression cached = trustedExpressionCache.get(expression);
        if (cached != null) {
            return cached;
        }
        Expression parsed = compileExpression(expression);
        return trustedExpressionCache.computeIfAbsent(expression, key -> parsed);
    }

    private static Expression compileExpression(String expression) {
        try {
            return PARSER.parseExpression(expression);
        } catch (ParseException e) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "SpEL 表达式解析失败: " + expression, e);
        }
    }

    /**
     * 按指定安全求值选项解析并校验 SpEL 表达式（长度上限、AST 深度/节点上限、ReDoS matches 与写操作禁令）
     * 校验失败时不写入缓存，杜绝恶意表达式污染受管 LRU 缓存
     *
     * @param expression 待解析的 SpEL 表达式字符串（非空且非空白串）
     * @param options    安全求值选项（为 null 时使用 {@link EvaluationOptions#defaults()}）
     * @return 编译并校验通过的 Expression 实例
     * @throws BusinessException 当表达式为空、语法错误或触发安全护栏时抛出
     */
    public static Expression parseExpression(String expression, EvaluationOptions options) {
        if (expression == null || expression.isBlank()) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "SpEL 表达式不能为空或空白串");
        }
        EvaluationOptions effectiveOptions = options != null ? options : EvaluationOptions.defaults();
        if (effectiveOptions.getMaxExpressionLength() > 0
                && expression.length() > effectiveOptions.getMaxExpressionLength()) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "SpEL 表达式长度超过允许上限 (" + effectiveOptions.getMaxExpressionLength() + "): "
                            + expression.length());
        }

        Expression cached = expressionCache.get(expression);
        if (cached != null) {
            validateExpressionAst(cached, effectiveOptions);
            return cached;
        }

        Expression parsed;
        try {
            parsed = PARSER.parseExpression(expression);
        } catch (ParseException e) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "SpEL 表达式解析失败: " + expression, e);
        }
        validateExpressionAst(parsed, effectiveOptions);
        return expressionCache.computeIfAbsent(expression, key -> parsed);
    }

    /**
     * 在默认安全只读上下文中求值表达式（无根对象与变量，如字面量或算术表达式）
     *
     * @param expression SpEL 表达式
     * @return 求值结果对象
     */
    public static Object evaluate(String expression) {
        return evaluate(expression, null, null, Object.class);
    }

    /**
     * 在默认安全只读上下文中求值表达式并强转为目标类型
     *
     * @param expression SpEL 表达式
     * @param returnType 期望的返回值类型
     * @param <T>        目标类型
     * @return 求值结果
     */
    public static <T> T evaluate(String expression, Class<T> returnType) {
        return evaluate(expression, null, null, returnType);
    }

    /**
     * 针对指定根对象在安全只读模式下求值表达式
     *
     * @param expression SpEL 表达式
     * @param rootObject 根对象
     * @return 求值结果对象
     */
    public static Object evaluate(String expression, Object rootObject) {
        return evaluate(expression, rootObject, null, Object.class);
    }

    /**
     * 针对指定根对象在安全只读模式下求值表达式并强转为目标类型
     *
     * @param expression SpEL 表达式
     * @param rootObject 根对象
     * @param returnType 期望的返回值类型
     * @param <T>        目标类型
     * @return 求值结果
     */
    public static <T> T evaluate(String expression, Object rootObject, Class<T> returnType) {
        return evaluate(expression, rootObject, null, returnType);
    }

    /**
     * 针对指定变量 Map 在安全只读模式下求值表达式（同时绑定为 rootObject 与变量作用域，支持 {@code key} 与 {@code #key}）
     *
     * @param expression SpEL 表达式
     * @param variables  变量映射集合（可为 null）
     * @return 求值结果对象
     */
    public static Object evaluate(String expression, Map<String, Object> variables) {
        return evaluate(expression, variables, variables, Object.class);
    }

    /**
     * 针对指定变量 Map 在安全只读模式下求值表达式并强转为目标类型（同时绑定为 rootObject 与变量作用域）
     *
     * @param expression SpEL 表达式
     * @param variables  变量映射集合（可为 null）
     * @param returnType 期望的返回值类型
     * @param <T>        目标类型
     * @return 求值结果
     */
    public static <T> T evaluate(String expression, Map<String, Object> variables, Class<T> returnType) {
        return evaluate(expression, variables, variables, returnType);
    }

    /**
     * 针对指定根对象与变量 Map 在安全只读模式下求值表达式
     *
     * @param expression SpEL 表达式
     * @param rootObject 根对象（可为 null）
     * @param variables  变量映射集合（可为 null）
     * @param returnType 期望的返回值类型
     * @param <T>        目标类型
     * @return 求值结果
     */
    public static <T> T evaluate(String expression, Object rootObject, Map<String, Object> variables, Class<T> returnType) {
        return evaluate(expression, rootObject, variables, returnType, EvaluationOptions.defaults());
    }

    /**
     * 针对指定根对象与自定义安全求值选项在只读模式下求值表达式并强转为目标类型
     *
     * @param expression SpEL 表达式
     * @param rootObject 根对象（可为 null）
     * @param returnType 期望的返回值类型
     * @param options    安全求值选项（可为 null）
     * @param <T>        目标类型
     * @return 求值结果
     */
    public static <T> T evaluate(String expression, Object rootObject, Class<T> returnType, EvaluationOptions options) {
        return evaluate(expression, rootObject, null, returnType, options);
    }

    /**
     * 针对指定变量 Map 与自定义安全求值选项在只读模式下求值表达式并强转为目标类型（同时绑定为 rootObject 与变量作用域）
     *
     * @param expression SpEL 表达式
     * @param variables  变量映射集合（可为 null）
     * @param returnType 期望的返回值类型
     * @param options    安全求值选项（可为 null）
     * @param <T>        目标类型
     * @return 求值结果
     */
    public static <T> T evaluate(String expression, Map<String, Object> variables, Class<T> returnType, EvaluationOptions options) {
        return evaluate(expression, variables, variables, returnType, options);
    }

    /**
     * 针对指定根对象、变量 Map 与自定义安全求值选项在只读模式下求值表达式
     *
     * @param expression SpEL 表达式
     * @param rootObject 根对象（可为 null）
     * @param variables  变量映射集合（可为 null）
     * @param returnType 期望的返回值类型
     * @param options    安全求值选项（为 null 时使用 {@link EvaluationOptions#defaults()}）
     * @param <T>        目标类型
     * @return 求值结果
     */
    public static <T> T evaluate(String expression, Object rootObject, Map<String, Object> variables,
                                 Class<T> returnType, EvaluationOptions options) {
        EvaluationOptions effectiveOptions = options != null ? options : EvaluationOptions.defaults();
        Expression parsedExpr = parseExpression(expression, effectiveOptions);
        EvaluationContext context = createSafeEvaluationContext(variables, effectiveOptions);
        try {
            return parsedExpr.getValue(context, rootObject, returnType);
        } catch (EvaluationException e) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "SpEL 表达式求值失败: " + expression, e);
        }
    }

    /**
     * 针对方法调用参数在安全只读模式下求值表达式
     *
     * @param method     当前调用的目标方法（非空）
     * @param args       方法入参数组（可为 null 或空）
     * @param expression SpEL 表达式
     * @return 求值结果对象
     */
    public static Object evaluateMethod(Method method, Object[] args, String expression) {
        return evaluateMethod(null, method, args, expression, Object.class);
    }

    /**
     * 针对方法调用参数在安全只读模式下求值表达式并强转为目标类型
     *
     * @param method     当前调用的目标方法（非空）
     * @param args       方法入参数组（可为 null 或空）
     * @param expression SpEL 表达式
     * @param returnType 期望的返回值类型
     * @param <T>        目标类型
     * @return 求值结果
     */
    public static <T> T evaluateMethod(Method method, Object[] args, String expression, Class<T> returnType) {
        return evaluateMethod(null, method, args, expression, returnType);
    }

    /**
     * 针对目标根对象与方法调用参数在安全只读模式下求值表达式
     *
     * @param rootObject 根对象（可为 null）
     * @param method     当前调用的目标方法（非空）
     * @param args       方法入参数组（可为 null 或空）
     * @param expression SpEL 表达式
     * @return 求值结果对象
     */
    public static Object evaluateMethod(Object rootObject, Method method, Object[] args, String expression) {
        return evaluateMethod(rootObject, method, args, expression, Object.class);
    }

    /**
     * 针对目标根对象与方法调用参数在安全只读模式下求值表达式并强转为目标类型
     *
     * @param rootObject 根对象（可为 null）
     * @param method     当前调用的目标方法（非空）
     * @param args       方法入参数组（可为 null 或空）
     * @param expression SpEL 表达式
     * @param returnType 期望的返回值类型
     * @param <T>        目标类型
     * @return 求值结果
     */
    public static <T> T evaluateMethod(Object rootObject, Method method, Object[] args, String expression, Class<T> returnType) {
        return evaluateMethod(rootObject, method, args, expression, returnType, EvaluationOptions.defaults());
    }

    /**
     * 针对目标根对象、方法调用参数与自定义安全求值选项在只读模式下求值表达式并强转为目标类型
     *
     * @param rootObject 根对象（可为 null）
     * @param method     当前调用的目标方法（非空）
     * @param args       方法入参数组（可为 null 或空）
     * @param expression SpEL 表达式
     * @param returnType 期望的返回值类型
     * @param options    安全求值选项（为 null 时使用 {@link EvaluationOptions#defaults()}）
     * @param <T>        目标类型
     * @return 求值结果
     */
    public static <T> T evaluateMethod(Object rootObject, Method method, Object[] args, String expression,
                                       Class<T> returnType, EvaluationOptions options) {
        return evaluateMethod(rootObject, method, args, null, expression, returnType, options);
    }

    /**
     * 针对目标根对象、方法调用参数与附加变量（如 {@code #result}、{@code #tenantId}）在安全只读模式下求值表达式
     *
     * @param rootObject     根对象（可为 null）
     * @param method         当前调用的目标方法（非空）
     * @param args           方法入参数组（可为 null 或空）
     * @param extraVariables 附加变量映射（可为 null，同名键可覆盖方法形参变量）
     * @param expression     SpEL 表达式
     * @param returnType     期望的返回值类型
     * @param <T>            目标类型
     * @return 求值结果
     */
    public static <T> T evaluateMethod(Object rootObject, Method method, Object[] args,
                                       Map<String, Object> extraVariables, String expression, Class<T> returnType) {
        return evaluateMethod(rootObject, method, args, extraVariables, expression, returnType, EvaluationOptions.defaults());
    }

    /**
     * 针对目标根对象、方法调用参数、附加变量与自定义安全求值选项在只读模式下求值表达式
     *
     * @param rootObject     根对象（可为 null）
     * @param method         当前调用的目标方法（非空）
     * @param args           方法入参数组（可为 null 或空）
     * @param extraVariables 附加变量映射（可为 null，同名键可覆盖方法形参变量）
     * @param expression     SpEL 表达式
     * @param returnType     期望的返回值类型
     * @param options        安全求值选项（为 null 时使用 {@link EvaluationOptions#defaults()}）
     * @param <T>            目标类型
     * @return 求值结果
     */
    public static <T> T evaluateMethod(Object rootObject, Method method, Object[] args,
                                       Map<String, Object> extraVariables, String expression,
                                       Class<T> returnType, EvaluationOptions options) {
        Objects.requireNonNull(method, "method 不能为空");
        EvaluationOptions effectiveOptions = options != null ? options : EvaluationOptions.defaults();
        Expression parsedExpr = parseExpression(expression, effectiveOptions);

        SimpleEvaluationContext context = buildSimpleEvaluationContext(effectiveOptions);
        bindMethodParameters(context, method, args);
        populateVariables(context, extraVariables);

        try {
            return parsedExpr.getValue(context, rootObject, returnType);
        } catch (EvaluationException e) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "SpEL 表达式求值失败: " + expression, e);
        }
    }

    /**
     * 显式可信逃逸舱：在 StandardEvaluationContext 全量反射模式下求值表达式
     * 允许调用类型引用（T(...)）、构造器与任意方法。
     * 存在任意代码执行（RCE）安全风险，仅允许在内部受信任配置或受控管理端脚本中调用，严禁直接传入未经验证的用户输入。
     *
     * @param expression SpEL 表达式
     * @param rootObject 根对象（可为 null）
     * @param returnType 期望的返回值类型
     * @param <T>        目标类型
     * @return 求值结果
     */
    public static <T> T evaluateTrusted(String expression, Object rootObject, Class<T> returnType) {
        return evaluateTrusted(expression, rootObject, null, returnType);
    }

    /**
     * 显式可信逃逸舱：在 StandardEvaluationContext 全量反射模式下求值表达式（携带变量集合）
     * 允许调用类型引用（T(...)）、构造器与任意方法。
     * 存在任意代码执行（RCE）安全风险，仅允许在内部受信任配置或受控管理端脚本中调用，严禁直接传入未经验证的用户输入。
     *
     * @param expression SpEL 表达式
     * @param rootObject 根对象（可为 null）
     * @param variables  变量映射集合（可为 null）
     * @param returnType 期望的返回值类型
     * @param <T>        目标类型
     * @return 求值结果
     */
    public static <T> T evaluateTrusted(String expression, Object rootObject, Map<String, Object> variables, Class<T> returnType) {
        Expression parsedExpr = parseTrustedExpression(expression);
        StandardEvaluationContext context = new StandardEvaluationContext(rootObject);
        populateVariables(context, variables);
        try {
            return parsedExpr.getValue(context, rootObject, returnType);
        } catch (EvaluationException e) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "SpEL 表达式求值失败: " + expression, e);
        }
    }

    /**
     * 获取当前安全模式 AST 编译表达式缓存条目数
     *
     * @return 缓存大小
     */
    public static int getCacheSize() {
        return expressionCache.size();
    }

    /**
     * 清空当前所有（含安全模式与可信模式）AST 编译表达式缓存
     */
    public static void clearCache() {
        expressionCache.clear();
        trustedExpressionCache.clear();
    }

    /**
     * 构建安全受限的只读数据绑定求值上下文
     *
     * @param variables 变量映射集合
     * @param options   安全求值选项
     * @return 初始化的 SimpleEvaluationContext 实例
     */
    private static EvaluationContext createSafeEvaluationContext(Map<String, Object> variables, EvaluationOptions options) {
        SimpleEvaluationContext context = buildSimpleEvaluationContext(options);
        populateVariables(context, variables);
        return context;
    }

    private static SimpleEvaluationContext buildSimpleEvaluationContext(EvaluationOptions options) {
        if (options != null && options.isAllowMapPropertyAccess()) {
            return SimpleEvaluationContext
                    .forPropertyAccessors(DataBindingPropertyAccessor.forReadOnlyAccess(), READ_ONLY_MAP_ACCESSOR)
                    .withAssignmentDisabled()
                    .build();
        }
        return SimpleEvaluationContext.forReadOnlyDataBinding()
                .withAssignmentDisabled()
                .build();
    }

    private static void validateExpressionAst(Expression parsedExpr, EvaluationOptions options) {
        if (!(parsedExpr instanceof SpelExpression spelExpr)) {
            return;
        }
        SpelNode root = spelExpr.getAST();
        if (root == null) {
            return;
        }
        record AstFrame(SpelNode node, int depth, int collectionTransformDepth) {
        }
        Deque<AstFrame> stack = new ArrayDeque<>();
        stack.push(new AstFrame(root, 1, 0));
        int nodeCount = 0;

        while (!stack.isEmpty()) {
            AstFrame frame = stack.pop();
            SpelNode node = frame.node();
            int depth = frame.depth();
            int transformDepth = frame.collectionTransformDepth();
            nodeCount++;

            if (options.getMaxAstDepth() > 0 && depth > options.getMaxAstDepth()) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST,
                        "SpEL 表达式 AST 嵌套深度超过允许上限 (" + options.getMaxAstDepth() + "): " + depth);
            }
            if (options.getMaxAstNodes() > 0 && nodeCount > options.getMaxAstNodes()) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST,
                        "SpEL 表达式 AST 节点数量超过允许上限 (" + options.getMaxAstNodes() + ")");
            }
            if (options.isDisallowMatches()) {
                if (node instanceof OperatorMatches) {
                    throw new BusinessException(CommonResultCode.BAD_REQUEST,
                            "安全只读模式下禁止使用正则匹配操作 (matches)");
                }
                if (node instanceof MethodReference methodRef && "matches".equals(methodRef.getName())) {
                    throw new BusinessException(CommonResultCode.BAD_REQUEST,
                            "安全只读模式下禁止调用正则 matches 方法");
                }
            }
            if (options.isDisallowWrite()
                    && (node instanceof Assign || node instanceof OpInc || node instanceof OpDec)) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST,
                        "安全只读模式下禁止属性或变量写入操作");
            }
            if (options.isDisallowPower() && node instanceof OperatorPower) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST,
                        "安全只读模式下禁止幂运算 (^) 以防 CPU/内存放大 DoS");
            }
            if (options.isDisallowStringRepeat() && node instanceof OpMultiply && containsStringOperand(node)) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST,
                        "安全只读模式下禁止字符串重复乘法操作以防内存放大 DoS");
            }
            if (options.isDisallowReflectionAccess()) {
                if (node instanceof PropertyOrFieldReference propRef && isBlockedReflectionMember(propRef.getName())) {
                    throw new BusinessException(CommonResultCode.BAD_REQUEST,
                            "安全只读模式下禁止访问反射元数据属性: " + propRef.getName());
                }
                if (node instanceof MethodReference methodRef && isBlockedReflectionMember(methodRef.getName())) {
                    throw new BusinessException(CommonResultCode.BAD_REQUEST,
                            "安全只读模式下禁止调用反射元数据方法: " + methodRef.getName());
                }
            }

            int nextTransformDepth = (node instanceof Projection || node instanceof Selection)
                    ? transformDepth + 1
                    : transformDepth;
            if (options.getMaxCollectionTransformDepth() > 0
                    && nextTransformDepth > options.getMaxCollectionTransformDepth()) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST,
                        "SpEL 集合投影/筛选嵌套深度超过允许上限 (" + options.getMaxCollectionTransformDepth() + ")");
            }

            int childCount = node.getChildCount();
            for (int i = childCount - 1; i >= 0; i--) {
                SpelNode child = node.getChild(i);
                if (child != null) {
                    stack.push(new AstFrame(child, depth + 1, nextTransformDepth));
                }
            }
        }
    }

    private static boolean containsStringOperand(SpelNode multiplyNode) {
        int childCount = multiplyNode.getChildCount();
        for (int i = 0; i < childCount; i++) {
            SpelNode child = multiplyNode.getChild(i);
            if (child instanceof StringLiteral) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBlockedReflectionMember(String name) {
        return name != null && BLOCKED_REFLECTION_MEMBERS.contains(name.toLowerCase(Locale.ROOT));
    }

    /**
     * 严格只读的 Map 属性访问器（禁止任何通过 SpEL 回写或修改目标 Map 条目的行为）
     */
    private static final class ReadOnlyMapAccessor extends MapAccessor {
        @Override
        public boolean canWrite(EvaluationContext context, Object target, String name) {
            return false;
        }

        @Override
        public void write(EvaluationContext context, Object target, String name, Object newValue) throws AccessException {
            throw new AccessException("禁止在只读 SpEL 上下文中写入 Map 属性: " + name);
        }
    }

    /**
     * SpEL 安全求值选项配置
     * 统一收敛只读 Map 点路径访问、表达式长度上限、AST 复杂度限额及 ReDoS / 写操作防御开关
     */
    public static final class EvaluationOptions {

        private static final EvaluationOptions DEFAULTS = builder().build();
        private static final EvaluationOptions STRICT_READ_ONLY = builder().allowMapPropertyAccess(false).build();

        private final boolean allowMapPropertyAccess;
        private final int maxExpressionLength;
        private final int maxAstDepth;
        private final int maxAstNodes;
        private final boolean disallowMatches;
        private final boolean disallowWrite;
        private final boolean disallowPower;
        private final boolean disallowStringRepeat;
        private final boolean disallowReflectionAccess;
        private final int maxCollectionTransformDepth;

        private EvaluationOptions(Builder builder) {
            this.allowMapPropertyAccess = builder.allowMapPropertyAccess;
            this.maxExpressionLength = builder.maxExpressionLength;
            this.maxAstDepth = builder.maxAstDepth;
            this.maxAstNodes = builder.maxAstNodes;
            this.disallowMatches = builder.disallowMatches;
            this.disallowWrite = builder.disallowWrite;
            this.disallowPower = builder.disallowPower;
            this.disallowStringRepeat = builder.disallowStringRepeat;
            this.disallowReflectionAccess = builder.disallowReflectionAccess;
            this.maxCollectionTransformDepth = builder.maxCollectionTransformDepth;
        }

        /**
         * 获取默认安全求值选项（开启只读 MapAccessor、长度 <= 512、AST 深度 <= 32、节点 <= 128、禁用 matches 与写操作）
         *
         * @return 默认安全求值选项
         */
        public static EvaluationOptions defaults() {
            return DEFAULTS;
        }

        /**
         * 获取严格 POJO 只读求值选项（关闭 Map 点路径访问，保留全部 DoS/ReDoS/写操作防御）
         *
         * @return 严格只读选项
         */
        public static EvaluationOptions strictReadOnly() {
            return STRICT_READ_ONLY;
        }

        /**
         * 创建安全求值选项构建器
         *
         * @return Builder 实例
         */
        public static Builder builder() {
            return new Builder();
        }

        public boolean isAllowMapPropertyAccess() {
            return allowMapPropertyAccess;
        }

        public int getMaxExpressionLength() {
            return maxExpressionLength;
        }

        public int getMaxAstDepth() {
            return maxAstDepth;
        }

        public int getMaxAstNodes() {
            return maxAstNodes;
        }

        public boolean isDisallowMatches() {
            return disallowMatches;
        }

        public boolean isDisallowWrite() {
            return disallowWrite;
        }

        public boolean isDisallowPower() {
            return disallowPower;
        }

        public boolean isDisallowStringRepeat() {
            return disallowStringRepeat;
        }

        public boolean isDisallowReflectionAccess() {
            return disallowReflectionAccess;
        }

        public int getMaxCollectionTransformDepth() {
            return maxCollectionTransformDepth;
        }

        /**
         * {@link EvaluationOptions} 链式构建器
         */
        public static final class Builder {
            private boolean allowMapPropertyAccess = true;
            private int maxExpressionLength = DEFAULT_MAX_EXPRESSION_LENGTH;
            private int maxAstDepth = DEFAULT_MAX_AST_DEPTH;
            private int maxAstNodes = DEFAULT_MAX_AST_NODES;
            private boolean disallowMatches = true;
            private boolean disallowWrite = true;
            private boolean disallowPower = true;
            private boolean disallowStringRepeat = true;
            private boolean disallowReflectionAccess = true;
            private int maxCollectionTransformDepth = DEFAULT_MAX_COLLECTION_TRANSFORM_DEPTH;

            private Builder() {
            }

            /**
             * 设置是否允许通过只读 {@link MapAccessor} 访问 Map 点路径属性（默认 true）
             *
             * @param allowMapPropertyAccess true 允许只读点路径访问，false 仅允许 POJO 只读属性
             * @return this
             */
            public Builder allowMapPropertyAccess(boolean allowMapPropertyAccess) {
                this.allowMapPropertyAccess = allowMapPropertyAccess;
                return this;
            }

            /**
             * 设置允许的表达式字符串最大字符长度（<= 0 表示不限制，默认 512）
             *
             * @param maxExpressionLength 最大长度
             * @return this
             */
            public Builder maxExpressionLength(int maxExpressionLength) {
                this.maxExpressionLength = maxExpressionLength;
                return this;
            }

            /**
             * 设置允许的 AST 语法树最大嵌套深度（<= 0 表示不限制，默认 32）
             *
             * @param maxAstDepth 最大深度
             * @return this
             */
            public Builder maxAstDepth(int maxAstDepth) {
                this.maxAstDepth = maxAstDepth;
                return this;
            }

            /**
             * 设置允许的 AST 语法树最大节点总数（<= 0 表示不限制，默认 128）
             *
             * @param maxAstNodes 最大节点数
             * @return this
             */
            public Builder maxAstNodes(int maxAstNodes) {
                this.maxAstNodes = maxAstNodes;
                return this;
            }

            /**
             * 设置是否禁用正则匹配（matches 操作符与 .matches() 方法调用，防 ReDoS，默认 true）
             *
             * @param disallowMatches true 禁用，false 放行 matches 操作符
             * @return this
             */
            public Builder disallowMatches(boolean disallowMatches) {
                this.disallowMatches = disallowMatches;
                return this;
            }

            /**
             * 设置是否禁用表达式写操作（Assign、OpInc、OpDec，默认 true）
             *
             * @param disallowWrite true 禁用，false 不做 AST 写节点拦截
             * @return this
             */
            public Builder disallowWrite(boolean disallowWrite) {
                this.disallowWrite = disallowWrite;
                return this;
            }

            /**
             * 设置是否禁用幂运算（^），防止大指数 CPU/内存放大 DoS（默认 true）
             *
             * @param disallowPower true 禁用，false 放行
             * @return this
             */
            public Builder disallowPower(boolean disallowPower) {
                this.disallowPower = disallowPower;
                return this;
            }

            /**
             * 设置是否禁用字符串重复乘法（如 {@code 'a' * 1000000}），同时保持常规数值乘法可用（默认 true）
             *
             * @param disallowStringRepeat true 禁用，false 放行
             * @return this
             */
            public Builder disallowStringRepeat(boolean disallowStringRepeat) {
                this.disallowStringRepeat = disallowStringRepeat;
                return this;
            }

            /**
             * 设置是否禁用 {@code .class} / {@code .classLoader} / {@code .protectionDomain} 等反射元数据访问（默认 true）
             *
             * @param disallowReflectionAccess true 禁用，false 放行
             * @return this
             */
            public Builder disallowReflectionAccess(boolean disallowReflectionAccess) {
                this.disallowReflectionAccess = disallowReflectionAccess;
                return this;
            }

            /**
             * 设置集合投影（{@code .![...]}）与筛选（{@code .?[...]}）允许的最大嵌套深度（<= 0 表示不限制，默认 2）
             *
             * @param maxCollectionTransformDepth 最大嵌套深度
             * @return this
             */
            public Builder maxCollectionTransformDepth(int maxCollectionTransformDepth) {
                this.maxCollectionTransformDepth = maxCollectionTransformDepth;
                return this;
            }

            /**
             * 构建不可变 {@link EvaluationOptions} 实例
             *
             * @return EvaluationOptions 实例
             */
            public EvaluationOptions build() {
                return new EvaluationOptions(this);
            }
        }
    }

    /**
     * 向求值上下文中安全批量填充外部变量
     *
     * @param context   求值上下文
     * @param variables 变量映射集合（可为 null）
     */
    private static void populateVariables(EvaluationContext context, Map<String, Object> variables) {
        if (variables != null && !variables.isEmpty()) {
            for (Map.Entry<String, Object> entry : variables.entrySet()) {
                context.setVariable(entry.getKey(), entry.getValue());
            }
        }
    }

    /**
     * 解析方法形参并注册到上下文中
     * 同时支持形参名（#paramName）与位置索引别名（#p0/#a0, #p1/#a1）
     *
     * @param context 求值上下文
     * @param method  调用的目标方法
     * @param args    实际入参数组
     */
    private static void bindMethodParameters(EvaluationContext context, Method method, Object[] args) {
        if (args == null || args.length == 0) {
            return;
        }
        String[] parameterNames = PARAMETER_NAME_DISCOVERER.getParameterNames(method);
        for (int i = 0; i < args.length; i++) {
            Object arg = args[i];
            context.setVariable("p" + i, arg);
            context.setVariable("a" + i, arg);
            if (parameterNames != null && i < parameterNames.length && parameterNames[i] != null) {
                context.setVariable(parameterNames[i], arg);
            }
        }
    }
}
