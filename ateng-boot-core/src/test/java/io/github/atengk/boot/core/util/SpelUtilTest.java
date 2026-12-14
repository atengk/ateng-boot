package io.github.atengk.boot.core.util;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.expression.Expression;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

/**
 * SpelUtil 单元测试与安全对抗性验证
 *
 * @author Ateng
 * @since 2026-10-27
 */
@DisplayName("SpelUtil 表达式求值门面与防注入安全测试")
class SpelUtilTest {

    @BeforeEach
    @AfterEach
    void cleanCache() {
        SpelUtil.configureCache(1024, null);
        SpelUtil.clearCache();
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    static class SampleUser {
        private Long id;
        private String name;
        private Integer age;
    }

    static class SampleService {
        public String executeOrder(Long orderId, String clientType, SampleUser user) {
            return "SUCCESS";
        }

        public void emptyArgs() {
        }

        public boolean evaluateMapArg(Map<String, Object> form) {
            return true;
        }
    }

    @Test
    @DisplayName("基础静态计算与只读属性求值")
    void shouldEvaluateBasicExpressions() {
        // 纯数学计算
        Integer sum = SpelUtil.evaluate("1 + 2 * 3", Integer.class);
        assertEquals(7, sum);

        // 字符串拼接与无返回值类型重载
        Object concat = SpelUtil.evaluate("'Hello, ' + 'SpEL'");
        assertEquals("Hello, SpEL", concat);

        // 对象属性访问
        SampleUser user = new SampleUser(1001L, "Ateng", 18);
        String name = SpelUtil.evaluate("name", user, String.class);
        assertEquals("Ateng", name);
        Long id = SpelUtil.evaluate("id", user, Long.class);
        assertEquals(1001L, id);
    }

    @Test
    @DisplayName("变量上下文变量绑定与读取")
    void shouldEvaluateWithVariables() {
        Map<String, Object> vars = new HashMap<>();
        vars.put("prefix", "ORD");
        vars.put("seq", 12345);

        String result = SpelUtil.evaluate("#prefix + '-' + #seq", vars, String.class);
        assertEquals("ORD-12345", result);

        // rootObject 与 variables 混合
        SampleUser user = new SampleUser(888L, "Admin", 20);
        String combined = SpelUtil.evaluate("name + ' (' + #role + ')'", user, Map.of("role", "SUPER"), String.class);
        assertEquals("Admin (SUPER)", combined);
    }

    @Test
    @DisplayName("方法参数提取与形参名 / 索引别名双向绑定")
    void shouldEvaluateMethodParameters() throws NoSuchMethodException {
        Method method = SampleService.class.getMethod("executeOrder", Long.class, String.class, SampleUser.class);
        SampleUser user = new SampleUser(999L, "Tester", 25);
        Object[] args = new Object[]{8888L, "APP", user};

        // 1. 基于方法形参名解析 (#orderId, #clientType, #user.name)
        Long orderId = SpelUtil.evaluateMethod(method, args, "#orderId", Long.class);
        assertEquals(8888L, orderId);

        String userName = SpelUtil.evaluateMethod(method, args, "#user.name", String.class);
        assertEquals("Tester", userName);

        // 2. 基于 #p0, #p1 索引别名解析
        Long p0 = SpelUtil.evaluateMethod(method, args, "#p0", Long.class);
        assertEquals(8888L, p0);
        String p1 = SpelUtil.evaluateMethod(method, args, "#p1", String.class);
        assertEquals("APP", p1);

        // 3. 基于 #a0, #a1 索引别名解析
        Long a0 = SpelUtil.evaluateMethod(method, args, "#a0", Long.class);
        assertEquals(8888L, a0);
        String a1 = SpelUtil.evaluateMethod(method, args, "#a1", String.class);
        assertEquals("APP", a1);

        // 4. 空参数或无参方法调用测试
        Method emptyMethod = SampleService.class.getMethod("emptyArgs");
        assertNull(SpelUtil.evaluateMethod(emptyMethod, new Object[0], "#p0"));
        assertNull(SpelUtil.evaluateMethod(emptyMethod, null, "#p0"));
    }

    @Test
    @DisplayName("安全沙箱严格阻断 RCE 注入攻击")
    void shouldBlockMaliciousSpelInjection() {
        // 尝试调用 Runtime 执行外部命令
        BusinessException ex1 = assertThrows(BusinessException.class, () ->
                SpelUtil.evaluate("T(java.lang.Runtime).getRuntime().exec('calc')"));
        assertEquals(CommonResultCode.BAD_REQUEST, ex1.getResultCode());
        assertNotNull(ex1.getCause());

        // 尝试构造 ProcessBuilder
        BusinessException ex2 = assertThrows(BusinessException.class, () ->
                SpelUtil.evaluate("new java.lang.ProcessBuilder('calc').start()"));
        assertEquals(CommonResultCode.BAD_REQUEST, ex2.getResultCode());
        assertNotNull(ex2.getCause());
    }

    @Test
    @DisplayName("显式可信逃逸舱 evaluateTrusted 允许受管反射求值")
    void shouldAllowTrustedEvaluationWhenExplicitlyInvoked() {
        // 在显式可信逃逸模式下，允许使用 T(...) 进行类型反射
        Class<?> clazz = SpelUtil.evaluateTrusted("T(java.lang.String)", null, Class.class);
        assertEquals(String.class, clazz);

        String upper = SpelUtil.evaluateTrusted("'hello'.toUpperCase()", null, String.class);
        assertEquals("HELLO", upper);
    }

    @Test
    @DisplayName("AST 编译结果有界 LRU 缓存命中与清空")
    void shouldCacheAndEvictParsedAstExpressions() {
        assertEquals(0, SpelUtil.getCacheSize());

        Expression expr1 = SpelUtil.parseExpression("1 + 1");
        assertNotNull(expr1);
        assertEquals(1, SpelUtil.getCacheSize());

        // 再次解析同一表达式应直接命中缓存
        Expression expr2 = SpelUtil.parseExpression("1 + 1");
        assertSame(expr1, expr2);
        assertEquals(1, SpelUtil.getCacheSize());

        // 评估求值同样复用缓存
        SpelUtil.evaluate("1 + 1");
        assertEquals(1, SpelUtil.getCacheSize());

        // 解析新表达式
        SpelUtil.evaluate("2 + 2");
        assertEquals(2, SpelUtil.getCacheSize());

        // 清空缓存
        SpelUtil.clearCache();
        assertEquals(0, SpelUtil.getCacheSize());
    }

    @Test
    @DisplayName("空值与空白串防卫校验")
    void shouldValidateBlankExpressions() {
        BusinessException ex1 = assertThrows(BusinessException.class, () -> SpelUtil.evaluate(null));
        assertEquals(CommonResultCode.BAD_REQUEST, ex1.getResultCode());

        BusinessException ex2 = assertThrows(BusinessException.class, () -> SpelUtil.evaluate("   "));
        assertEquals(CommonResultCode.BAD_REQUEST, ex2.getResultCode());
    }

    @Test
    @DisplayName("语法错误与求值异常因果链完整保留")
    void shouldPreserveCausalExceptionChain() {
        // 语法解析失败
        BusinessException parseEx = assertThrows(BusinessException.class, () -> SpelUtil.evaluate("1 + "));
        assertEquals(CommonResultCode.BAD_REQUEST, parseEx.getResultCode());
        assertThat(parseEx.getMessage()).contains("SpEL 表达式解析失败");
        assertNotNull(parseEx.getCause());

        // 运行时求值失败（如对 null 对象解引用）
        BusinessException evalEx = assertThrows(BusinessException.class, () ->
                SpelUtil.evaluate("user.name", new Object(), String.class));
        assertEquals(CommonResultCode.BAD_REQUEST, evalEx.getResultCode());
        assertThat(evalEx.getMessage()).contains("SpEL 表达式求值失败");
        assertNotNull(evalEx.getCause());
    }

    @Test
    @DisplayName("方法参数包含 null 元素与 null 方法对象防御")
    void shouldHandleNullArgumentsInMethodEvaluation() throws NoSuchMethodException {
        Method method = SampleService.class.getMethod("executeOrder", Long.class, String.class, SampleUser.class);
        Object[] argsWithNulls = new Object[]{null, "WEB", null};

        assertNull(SpelUtil.evaluateMethod(method, argsWithNulls, "#orderId"));
        assertNull(SpelUtil.evaluateMethod(method, argsWithNulls, "#p0"));
        assertEquals("WEB", SpelUtil.evaluateMethod(method, argsWithNulls, "#p1"));
        assertEquals("WEB", SpelUtil.evaluateMethod(method, argsWithNulls, "#a1"));
        assertNull(SpelUtil.evaluateMethod(method, argsWithNulls, "#user"));

        // 空 method 抛出 NullPointerException
        assertThrows(NullPointerException.class, () ->
                SpelUtil.evaluateMethod(null, argsWithNulls, "#p0"));
    }

    @Test
    @DisplayName("安全沙箱下严格禁止任意方法调用")
    void shouldBlockMethodInvocationInSafeMode() {
        SampleUser user = new SampleUser(123L, "User1", 30);
        // 尝试在安全只读模式下调用任意方法
        BusinessException ex = assertThrows(BusinessException.class, () ->
                SpelUtil.evaluate("toString()", user, String.class));
        assertEquals(CommonResultCode.BAD_REQUEST, ex.getResultCode());
        assertNotNull(ex.getCause());
    }

    @Test
    @DisplayName("evaluateTrusted 支持传入变量集合求值")
    void shouldEvaluateTrustedWithVariables() {
        Map<String, Object> vars = Map.of("word", "trusted");
        String result = SpelUtil.evaluateTrusted("#word.toUpperCase()", null, vars, String.class);
        assertEquals("TRUSTED", result);
    }

    @Test
    @DisplayName("configureCache: 动态配置 LRU 缓存规格、容量淘汰与合法性拦截")
    void shouldConfigureCacheWithCapacityAndTtl() {
        // 1. 配置小容量缓存规格
        SpelUtil.configureCache(2, java.time.Duration.ofMinutes(5));
        assertEquals(0, SpelUtil.getCacheSize());

        // 2. 依次解析 3 个不同表达式，验证第 3 个触发 LRU 淘汰且容量稳定在 2
        SpelUtil.parseExpression("1 + 1");
        SpelUtil.parseExpression("2 + 2");
        assertEquals(2, SpelUtil.getCacheSize());
        SpelUtil.parseExpression("3 + 3");
        assertEquals(2, SpelUtil.getCacheSize());

        // 3. 非法参数快速失败
        assertThrows(IllegalArgumentException.class, () -> SpelUtil.configureCache(0, null));
        assertThrows(IllegalArgumentException.class, () -> SpelUtil.configureCache(-5, null));
        assertThrows(IllegalArgumentException.class, () -> SpelUtil.configureCache(10, java.time.Duration.ofMinutes(-1)));
    }

    @Test
    @DisplayName("只读 MapAccessor 支持嵌套 Map 点路径求值，且可通过 strictReadOnly 关闭")
    void shouldSupportReadOnlyMapAccessorDotPathAccess() throws NoSuchMethodException {
        Map<String, Object> applicant = new LinkedHashMap<>();
        applicant.put("level", "VIP");
        applicant.put("score", 95);

        Map<String, Object> form = new LinkedHashMap<>();
        form.put("amount", 1500);
        form.put("tags", List.of("URGENT", "FINANCE"));
        form.put("applicant", applicant);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("form", form);

        assertTrue(SpelUtil.evaluate("amount > 1000", form, Boolean.class));
        assertTrue(SpelUtil.evaluate("form.amount > 1000 && form.applicant.level == 'VIP'", root, Boolean.class));
        assertEquals("URGENT", SpelUtil.evaluate("form.tags[0]", root, String.class));
        assertTrue(SpelUtil.evaluate("#form.amount > 1000 && #form.applicant.score >= 90",
                Map.of("form", form), Boolean.class));

        Method mapMethod = SampleService.class.getMethod("evaluateMapArg", Map.class);
        assertTrue(SpelUtil.evaluateMethod(mapMethod, new Object[]{form},
                "#form.amount > 1000 && #form.applicant.level == 'VIP'", Boolean.class));

        // 关闭 MapAccessor 后仅允许 POJO 只读属性，拒绝 Map 点路径访问
        SpelUtil.EvaluationOptions strictOpts = SpelUtil.EvaluationOptions.strictReadOnly();
        BusinessException ex = assertThrows(BusinessException.class, () ->
                SpelUtil.evaluate("form.amount > 1000", root, Boolean.class, strictOpts));
        assertEquals(CommonResultCode.BAD_REQUEST, ex.getResultCode());

        SampleUser user = new SampleUser(1L, "StrictUser", 22);
        assertEquals("StrictUser", SpelUtil.evaluate("name", user, String.class, strictOpts));
    }

    @Test
    @DisplayName("DoS 护栏: 拦截超长表达式、超深 AST 与超多 AST 节点且绝不污染缓存")
    void shouldEnforceLengthAndAstLimitsWithoutPollutingCache() {
        SpelUtil.clearCache();

        // 1. 超过默认 512 字符长度拦截
        String tooLong = "1 + " + "1".repeat(520);
        BusinessException lenEx = assertThrows(BusinessException.class, () -> SpelUtil.evaluate(tooLong, Integer.class));
        assertEquals(CommonResultCode.BAD_REQUEST, lenEx.getResultCode());
        assertThat(lenEx.getMessage()).contains("长度");
        assertEquals(0, SpelUtil.getCacheSize());

        // 自定义短长度拦截
        SpelUtil.EvaluationOptions shortOpt = SpelUtil.EvaluationOptions.builder().maxExpressionLength(10).build();
        assertThrows(BusinessException.class, () -> SpelUtil.evaluate("12345678901", (Object) null, Integer.class, shortOpt));
        assertEquals(0, SpelUtil.getCacheSize());

        // 2. 真实加深 AST 深度拦截（36 层嵌套逻辑非）
        String tooDeep = "!".repeat(35) + "true";
        BusinessException depthEx = assertThrows(BusinessException.class, () -> SpelUtil.evaluate(tooDeep, Boolean.class));
        assertEquals(CommonResultCode.BAD_REQUEST, depthEx.getResultCode());
        assertThat(depthEx.getMessage()).contains("深度");
        assertEquals(0, SpelUtil.getCacheSize());

        String safeDepth = "!".repeat(10) + "true";
        assertTrue(SpelUtil.evaluate(safeDepth, Boolean.class));

        // 3. 超过默认 128 节点数拦截（130 项内联列表：长度 261 <= 512、深度 2 <= 32、节点数 131 > 128）
        SpelUtil.clearCache();
        String tooManyNodes = "{" + String.join(",", java.util.Collections.nCopies(130, "1")) + "}";
        BusinessException nodesEx = assertThrows(BusinessException.class, () -> SpelUtil.evaluate(tooManyNodes, List.class));
        assertEquals(CommonResultCode.BAD_REQUEST, nodesEx.getResultCode());
        assertThat(nodesEx.getMessage()).contains("节点");
        assertEquals(0, SpelUtil.getCacheSize());

        // 自定义小节点数上限拦截
        SpelUtil.EvaluationOptions fewNodesOpt = SpelUtil.EvaluationOptions.builder().maxAstNodes(5).build();
        BusinessException fewNodesEx = assertThrows(BusinessException.class,
                () -> SpelUtil.evaluate("1 + 2 + 3 + 4 + 5", (Object) null, Integer.class, fewNodesOpt));
        assertEquals(CommonResultCode.BAD_REQUEST, fewNodesEx.getResultCode());
        assertThat(fewNodesEx.getMessage()).contains("节点");
        assertEquals(0, SpelUtil.getCacheSize());
    }

    @Test
    @DisplayName("ReDoS 护栏: 默认禁用 matches 操作符与 .matches() 方法调用，按需显式放行")
    void shouldBlockMatchesByDefaultAndAllowWhenExplicitlyConfigured() {
        SpelUtil.clearCache();

        BusinessException opEx = assertThrows(BusinessException.class, () ->
                SpelUtil.evaluate("'aaaa' matches '(a+)+$'", Boolean.class));
        assertEquals(CommonResultCode.BAD_REQUEST, opEx.getResultCode());
        assertThat(opEx.getMessage()).contains("matches");
        assertEquals(0, SpelUtil.getCacheSize());

        BusinessException methodEx = assertThrows(BusinessException.class, () ->
                SpelUtil.evaluate("#s.matches('a+')", Map.of("s", "aaaa"), Boolean.class));
        assertEquals(CommonResultCode.BAD_REQUEST, methodEx.getResultCode());
        assertEquals(0, SpelUtil.getCacheSize());

        SpelUtil.EvaluationOptions allowMatchesOpt = SpelUtil.EvaluationOptions.builder()
                .disallowMatches(false)
                .build();
        assertTrue(SpelUtil.evaluate("'aaaa' matches '^a+$'", (Object) null, Boolean.class, allowMatchesOpt));
        assertFalse(SpelUtil.evaluate("'bbbb' matches '^a+$'", (Object) null, Boolean.class, allowMatchesOpt));
    }

    @Test
    @DisplayName("只读不变性: 彻底阻断 Map 与 POJO 写操作及 RCE 反射注入")
    void shouldBlockWriteOperationsAndPreserveRceGuard() {
        Map<String, Object> mutableForm = new LinkedHashMap<>();
        mutableForm.put("amount", 100);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("form", mutableForm);
        SampleUser user = new SampleUser(7L, "Original", 18);

        assertThrows(BusinessException.class, () -> SpelUtil.evaluate("form.amount = 999", root));
        assertThrows(BusinessException.class, () -> SpelUtil.evaluate("form['amount'] = 999", root));
        assertThrows(BusinessException.class, () -> SpelUtil.evaluate("name = 'Hacked'", user));
        assertThrows(BusinessException.class, () -> SpelUtil.evaluate("age++", user));

        // 即使关闭 AST 写节点拦截，ReadOnlyMapAccessor 与只读 SimpleEvaluationContext 依然阻断 Map 写入
        SpelUtil.EvaluationOptions bypassAstWrite = SpelUtil.EvaluationOptions.builder()
                .disallowWrite(false)
                .build();
        assertThrows(BusinessException.class, () -> SpelUtil.evaluate("form.amount = 999", root, Object.class, bypassAstWrite));
        assertThrows(BusinessException.class, () -> SpelUtil.evaluate("form['amount'] = 999", root, Object.class, bypassAstWrite));

        assertEquals(100, mutableForm.get("amount"));
        assertEquals("Original", user.getName());
        assertEquals(18, user.getAge());

        // 仍然 100% 阻断 RCE 与普通方法调用
        assertThrows(BusinessException.class, () ->
                SpelUtil.evaluate("T(java.lang.Runtime).getRuntime().exec('calc')", root));
        assertThrows(BusinessException.class, () ->
                SpelUtil.evaluate("new java.lang.ProcessBuilder('calc')", root));
        assertThrows(BusinessException.class, () ->
                SpelUtil.evaluate("'abc'.length()", root));
    }
}
