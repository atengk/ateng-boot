package io.github.atengk.boot.core.util;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.helper.FatalExceptionClassifier;
import io.github.atengk.boot.core.model.UserAgentInfo;
import io.github.atengk.boot.core.util.TemplateRenderUtil.ChannelEscapeMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 通用工具链全量对抗性加固测试
 * 覆盖 {@link SpelUtil}、{@link IdUtil}、{@link NetUtil}、{@link CidrMatcher}、{@link FileUtil}、
 * {@link DateTimeUtil}、{@link TreeUtil}、{@link TemplateRenderUtil}、{@link ConvertUtil}、
 * {@link BusinessAssert}、{@link LambdaUtil}、{@link MoreCollectors}、{@link BeanUtil}、
 * {@link UserAgentUtil}、{@link StringUtil}、{@link BatchSliceUtil}、{@link ExceptionUtil}、
 * {@link StopWatch}、{@link VersionUtil} 与 {@link FatalExceptionClassifier}
 *
 * @author Ateng
 * @since 2026-12-25
 */
@DisplayName("Core 通用工具链全量加固与对抗性边界测试")
class CoreUtilityHardeningTest {

    record SampleOrderRecord(String issue, String settings, String getaway, Long amount) {
    }

    static class PackagePrivateTarget {
        private String issue;
        private Long amount;

        PackagePrivateTarget() {
        }

        public String getIssue() {
            return issue;
        }

        public void setIssue(String issue) {
            this.issue = issue;
        }

        public Long getAmount() {
            return amount;
        }

        public void setAmount(Long amount) {
            this.amount = amount;
        }
    }

    static class TreeNode {
        Long id;
        Long parentId;
        int sort;
        List<TreeNode> children;

        TreeNode(Long id, Long parentId, int sort) {
            this.id = id;
            this.parentId = parentId;
            this.sort = sort;
        }
    }

    static class DemoMethodHost {
        public void process(String orderNo, Integer qty) {
        }
    }

    static class CustomTransientIllegalState extends IllegalStateException {
        CustomTransientIllegalState(String message) {
            super(message);
        }
    }

    @AfterEach
    void tearDown() {
        FatalExceptionClassifier.clearCustomFatals();
        FatalExceptionClassifier.clearCustomTransients();
        VersionUtil.clearCache();
    }

    @Test
    @DisplayName("SpelUtil 拦截字符串乘法重复/大指数幂/getClass 反射/嵌套投影 DoS，放行合法算术与 extraVariables")
    void shouldHardenSpelAgainstDosAndSupportExtraVariables() throws Exception {
        // 拦截字符串重复乘法 DoS
        assertThatThrownBy(() -> SpelUtil.evaluate("'a' * 1000000"))
                .isInstanceOf(BusinessException.class);
        // 拦截指数幂运算放大 DoS
        assertThatThrownBy(() -> SpelUtil.evaluate("2 ^ 1000000"))
                .isInstanceOf(BusinessException.class);
        // 拦截 Object.getClass() 反射越权链
        assertThatThrownBy(() -> SpelUtil.evaluate("class.name", "hello"))
                .isInstanceOf(BusinessException.class);
        // 合法算术乘法放行
        assertThat(SpelUtil.evaluate("12 * 30", Integer.class)).isEqualTo(360);

        // evaluateMethod 支持 extraVariables
        Method method = DemoMethodHost.class.getMethod("process", String.class, Integer.class);
        String evaluated = SpelUtil.evaluateMethod(
                null,
                method,
                new Object[]{"ORD-99", 5},
                Map.of("tenant", "T100"),
                "#tenant + ':' + #orderNo + ':' + #qty",
                String.class
        );
        assertThat(evaluated).isEqualTo("T100:ORD-99:5");
    }

    @Test
    @DisplayName("IdUtil uuidV7 与 simpleUuidV7 符合 RFC 9562 版本/变体位且同毫秒严格单调递增")
    void shouldGenerateMonotonicRfc9562UuidV7() {
        List<String> generated = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            String u = IdUtil.uuidV7();
            assertThat(u).hasSize(36);
            assertThat(u.charAt(14)).isEqualTo('7');
            assertThat(u.charAt(19)).isIn('8', '9', 'a', 'b');
            generated.add(u);
        }
        for (int i = 1; i < generated.size(); i++) {
            assertThat(generated.get(i)).isGreaterThan(generated.get(i - 1));
        }

        String simple = IdUtil.simpleUuidV7();
        assertThat(simple).hasSize(32).doesNotContain("-");
        assertThat(simple.charAt(12)).isEqualTo('7');
    }

    @Test
    @DisplayName("NetUtil 分级 SSRF 判定覆盖 2001::/23 与 3fff::/20，CidrMatcher 支持 IPv4-mapped IPv6 掩码匹配")
    void shouldHardenNetUtilSsrfAndCidrMatcher() {
        assertThat(NetUtil.isLoopbackOrWildcard("127.0.0.1")).isTrue();
        assertThat(NetUtil.isLoopbackOrWildcard("0.0.0.0")).isTrue();
        assertThat(NetUtil.isPrivateNetwork("10.1.2.3")).isTrue();
        assertThat(NetUtil.isPrivateNetwork("fc00::1")).isTrue();
        assertThat(NetUtil.isMetadataOrSpecialReserved("169.254.169.254")).isTrue();
        assertThat(NetUtil.isInternalOrReservedAddress("2001:0::1")).isTrue();
        assertThat(NetUtil.isInternalOrReservedAddress("3fff::1")).isTrue();
        assertThat(NetUtil.isPublicAddress("8.8.8.8")).isTrue();
        assertThat(NetUtil.isPublicAddress("100.64.0.1")).isFalse();

        // 零 DNS 阻塞：主机名直接按非法/非公网安全处理
        assertThat(NetUtil.isPublicAddress("non-existent-host.invalid")).isFalse();

        // IPv4-mapped IPv6 匹配 CIDR
        assertThat(CidrMatcher.matches("::ffff:192.168.1.50", "::ffff:192.168.1.0/120")).isTrue();
        assertThat(CidrMatcher.matches("::ffff:192.168.1.50", "192.168.1.0/24")).isTrue();
        assertThat(CidrMatcher.matches("0127.0.0.1", "127.0.0.0/8")).isFalse();
    }

    @Test
    @DisplayName("FileUtil 原子写、有界读、UNC/盘符拦截及 Windows 保留设备名净化")
    void shouldHardenFileUtilOperations(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("config.json");
        FileUtil.writeStringAtomically(file, "{\"ok\":true}");
        assertThat(FileUtil.readStringSafe(file, 1024)).isEqualTo("{\"ok\":true}");
        assertThatThrownBy(() -> FileUtil.readStringSafe(file, 4))
                .isInstanceOf(IllegalArgumentException.class);

        // UNC、盘符相对路径与盘符越界穿越拦截；合法标准盘符绝对路径正常归一化；resolveSafePath 严格禁止任何盘符子路径
        assertThatThrownBy(() -> FileUtil.cleanPath("\\\\192.168.1.1\\share\\a.txt"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FileUtil.cleanPath("//evil-server/share/a.txt"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FileUtil.cleanPath("C:relative.txt"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FileUtil.cleanPath("C:\\..\\Windows\\System32\\cmd.exe"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(FileUtil.cleanPath("C:\\Users\\admin\\docs\\..\\report.xlsx"))
                .isEqualTo("C:/Users/admin/report.xlsx");
        assertThatThrownBy(() -> FileUtil.resolveSafePath(tempDir, "C:\\Windows\\System32\\cmd.exe"))
                .isInstanceOf(IllegalArgumentException.class);

        // Windows 保留设备名净化
        assertThat(FileUtil.cleanFilename("CON.txt")).isEqualTo("_CON.txt");
        assertThat(FileUtil.cleanFilename("nul")).isEqualTo("_nul");
    }

    @Test
    @DisplayName("DateTimeUtil 动态默认时区、MySQL 安全天尾、周/月/季/年边界及 O(1) 工作日极值无溢出")
    void shouldHardenDateTimeUtilBoundsAndWorkdays() {
        TimeZone original = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
            assertThat(DateTimeUtil.getDefaultZoneId()).isEqualTo(ZoneId.of("UTC"));
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
            assertThat(DateTimeUtil.getDefaultZoneId()).isEqualTo(ZoneId.of("Asia/Shanghai"));
        } finally {
            TimeZone.setDefault(original);
        }

        LocalDate date = LocalDate.of(2026, 5, 14); // 周四，Q2
        assertThat(DateTimeUtil.endOfDayMillis(date).toLocalTime()).isEqualTo(LocalTime.of(23, 59, 59, 999_000_000));
        assertThat(DateTimeUtil.endOfDaySeconds(date).toLocalTime()).isEqualTo(LocalTime.of(23, 59, 59, 0));
        assertThat(DateTimeUtil.beginOfWeek(date)).isEqualTo(LocalDate.of(2026, 5, 11));
        assertThat(DateTimeUtil.endOfWeek(date)).isEqualTo(LocalDate.of(2026, 5, 17));
        assertThat(DateTimeUtil.beginOfMonth(date)).isEqualTo(LocalDate.of(2026, 5, 1));
        assertThat(DateTimeUtil.endOfMonth(date)).isEqualTo(LocalDate.of(2026, 5, 31));
        assertThat(DateTimeUtil.beginOfQuarter(date)).isEqualTo(LocalDate.of(2026, 4, 1));
        assertThat(DateTimeUtil.endOfQuarter(date)).isEqualTo(LocalDate.of(2026, 6, 30));
        assertThat(DateTimeUtil.beginOfYear(date)).isEqualTo(LocalDate.of(2026, 1, 1));
        assertThat(DateTimeUtil.endOfYear(date)).isEqualTo(LocalDate.of(2026, 12, 31));

        // O(1) 大跨度工作日往返一致性（跨 10,000 个工作日瞬间完成）
        LocalDate future = DateTimeUtil.plusWorkdays(date, 10_000);
        assertThat(DateTimeUtil.betweenWorkdays(date, future)).isEqualTo(10_000L);
        assertThat(DateTimeUtil.plusWorkdays(future, -10_000)).isEqualTo(date);

        // 周六/周日边界
        LocalDate saturday = LocalDate.of(2026, 5, 16);
        assertThat(DateTimeUtil.plusWorkdays(saturday, 1)).isEqualTo(LocalDate.of(2026, 5, 18));
        assertThat(DateTimeUtil.plusWorkdays(saturday, -1)).isEqualTo(LocalDate.of(2026, 5, 15));

        // Integer.MIN_VALUE 不再因 Math.abs(Integer.MIN_VALUE) 符号溢出或死循环，O(1) 瞬间精确算出并满足互逆恒等式
        LocalDate minBack = DateTimeUtil.plusWorkdays(date, Integer.MIN_VALUE);
        assertThat(minBack).isBefore(date);
        assertThat(DateTimeUtil.isWorkday(minBack)).isTrue();
        assertThat(DateTimeUtil.betweenWorkdays(minBack, date)).isEqualTo(-(long) Integer.MIN_VALUE);
    }

    @Test
    @DisplayName("TreeUtil 抵御 null ID 与环引用，并支持递归排序")
    void shouldGuardTreeCyclesAndSupportSort() {
        TreeNode n1 = new TreeNode(1L, 0L, 2);
        TreeNode n2 = new TreeNode(2L, 0L, 1);
        TreeNode badNullId = new TreeNode(null, 0L, 0);
        TreeNode selfLoop = new TreeNode(3L, 3L, 0);

        List<TreeNode> roots = TreeUtil.build(
                List.of(n1, n2, badNullId, selfLoop),
                0L,
                n -> n.id,
                n -> n.parentId,
                (n, c) -> n.children = c
        );
        List<TreeNode> sortedRoots = TreeUtil.sort(roots, Comparator.comparingInt(n -> n.sort), n -> n.children, (n, c) -> n.children = c);
        assertThat(sortedRoots).extracting(n -> n.id).containsExactly(2L, 1L);

        // 人为构造环后 flatten 不死循环
        n1.children = List.of(n2);
        n2.children = List.of(n1);
        List<TreeNode> flat = TreeUtil.flatten(List.of(n1), n -> n.children);
        assertThat(flat).hasSize(2);
    }

    @Test
    @DisplayName("TemplateRenderUtil 拦截带换行符的 javascript: 协议、正确处理连续反斜杠奇偶性及 O(N) 未闭合模板")
    void shouldHardenTemplateRenderUtil() {
        // 拦截 java\nscript: 协议绕过
        String md = TemplateRenderUtil.render(
                "[点击](${url})",
                Map.of("url", "java\nscript:alert(1)"),
                ChannelEscapeMode.MARKDOWN
        );
        assertThat(md.toLowerCase()).doesNotContain("javascript:");

        // 连续 3 个反斜杠：前两个转义为一个 '\'，第三个转义 '${a}' 为字面量
        assertThat(TemplateRenderUtil.render("\\\\\\${a}", Map.of("a", "X"))).isEqualTo("\\${a}");
        // 连续 4 个反斜杠：前四个转义为两个 '\\'，正常替换 '${a}'
        assertThat(TemplateRenderUtil.render("\\\\\\\\${a}", Map.of("a", "X"))).isEqualTo("\\\\X");

        // 大量未闭合 ${ 线性时间完成不卡顿
        String unclosed = "${".repeat(5000);
        assertThat(TemplateRenderUtil.render(unclosed, Map.of())).isEqualTo(unclosed);
    }

    @Test
    @DisplayName("ConvertUtil 守护大整数精度、拒绝 NaN/Infinity 与超大指数 BigDecimal DoS")
    void shouldHardenConvertUtilPrecisionAndDos() {
        long bigLong = 9007199254740993L; // 2^53 + 1
        assertThat(ConvertUtil.toLong(bigLong, 0L)).isEqualTo(bigLong);
        assertThat(ConvertUtil.toLong(Double.NaN, -1L)).isEqualTo(-1L);
        assertThat(ConvertUtil.toLong(Double.POSITIVE_INFINITY, -1L)).isEqualTo(-1L);
        assertThat(ConvertUtil.toBigDecimal("1e100000000", BigDecimal.ZERO)).isEqualTo(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("BusinessAssert 拒绝 Double.NaN/Float.NaN 比较绕过并提供对称 notEquals")
    void shouldGuardNanAndSupportNotEqualsInBusinessAssert() {
        assertThatThrownBy(() -> BusinessAssert.gt(Double.NaN, 0.0, "非法浮点"))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> BusinessAssert.gte(Float.NaN, 0.0f, "非法浮点"))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> BusinessAssert.lt(Double.NaN, 100.0, "非法浮点"))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> BusinessAssert.between(Double.NaN, 0.0, 100.0, "非法浮点"))
                .isInstanceOf(BusinessException.class);

        BusinessAssert.notEquals("A", "B", "不应相等");
        assertThatThrownBy(() -> BusinessAssert.notEquals("A", "A", "值 [{}] 重复", "A"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("A");
    }

    @Test
    @DisplayName("LambdaUtil 保护 Java 17 Record 访问器名并拦截合成匿名 Lambda，BeanUtil 支持 Record 与包级构造")
    void shouldSupportJava17RecordsInLambdaUtilAndBeanUtil() {
        assertThat(LambdaUtil.getFieldName(SampleOrderRecord::issue)).isEqualTo("issue");
        assertThat(LambdaUtil.getFieldName(SampleOrderRecord::settings)).isEqualTo("settings");
        assertThat(LambdaUtil.getFieldName(SampleOrderRecord::getaway)).isEqualTo("getaway");
        assertThatThrownBy(() -> LambdaUtil.getFieldName((SampleOrderRecord r) -> r.issue()))
                .isInstanceOf(IllegalArgumentException.class);

        SampleOrderRecord src = new SampleOrderRecord("ISS-1", "CFG", "GATE", 500L);
        PackagePrivateTarget target = BeanUtil.copy(src, PackagePrivateTarget.class);
        assertThat(target.getIssue()).isEqualTo("ISS-1");
        assertThat(target.getAmount()).isEqualTo(500L);

        PackagePrivateTarget beanSrc = new PackagePrivateTarget();
        beanSrc.setIssue("ISS-2");
        beanSrc.setAmount(888L);
        SampleOrderRecord recordTarget = BeanUtil.copy(beanSrc, SampleOrderRecord.class);
        assertThat(recordTarget.issue()).isEqualTo("ISS-2");
        assertThat(recordTarget.amount()).isEqualTo(888L);
        assertThat(recordTarget.settings()).isNull();
    }

    @Test
    @DisplayName("MoreCollectors、UserAgentUtil、StringUtil、BatchSliceUtil、ExceptionUtil、StopWatch、VersionUtil 与 FatalExceptionClassifier 加固验证")
    void shouldVerifyRemainingHardenedUtilities() {
        // 1. MoreCollectors.distinctByKey 容忍 null 键不抛 NPE
        List<String> withNulls = Arrays.asList("a", null, "b", null, "a");
        List<String> distinct = withNulls.stream().filter(MoreCollectors.distinctByKey(s -> s)).collect(Collectors.toList());
        assertThat(distinct).containsExactly("a", null, "b");

        // 2. UserAgentUtil 支持企微/飞书/现代爬虫/HarmonyOS 斜杠版本与 PC 识别
        UserAgentInfo wecom = UserAgentUtil.parse("Mozilla/5.0 wxwork/4.1.20");
        assertThat(wecom.browser()).isEqualTo("WeCom");
        UserAgentInfo lark = UserAgentUtil.parse("Mozilla/5.0 Lark/7.12.0");
        assertThat(lark.browser()).isEqualTo("Lark");
        UserAgentInfo gptBot = UserAgentUtil.parse("Mozilla/5.0 (compatible; GPTBot/1.0)");
        assertThat(gptBot.deviceType()).isEqualTo(UserAgentInfo.DEVICE_BOT);
        UserAgentInfo harmonyPc = UserAgentUtil.parse("Mozilla/5.0 (PC; OpenHarmony/5.0) Chrome/114.0");
        assertThat(harmonyPc.os()).isEqualTo("HarmonyOS");
        assertThat(harmonyPc.osVersion()).isEqualTo("5.0");
        assertThat(harmonyPc.deviceType()).isEqualTo(UserAgentInfo.DEVICE_DESKTOP);

        // 3. StringUtil 反斜杠奇偶性与 containsAny 忽略空串
        assertThat(StringUtil.format("\\\\\\{}", "A")).isEqualTo("\\{}");
        assertThat(StringUtil.format("\\\\\\\\{}", "A")).isEqualTo("\\\\A");
        assertThat(StringUtil.containsAny("hello", "")).isFalse();

        // 4. BatchSliceUtil.mapSlice 与空列表非法 sliceSize Fail-Fast
        List<Integer> mapped = BatchSliceUtil.mapSlice(List.of(1, 2, 3, 4, 5), 2, batch -> List.of(batch.size()));
        assertThat(mapped).containsExactly(2, 2, 1);
        assertThatThrownBy(() -> BatchSliceUtil.slice(List.of(), 0))
                .isInstanceOf(IllegalArgumentException.class);

        // 5. ExceptionUtil.isCausedBy（含 suppressed）与超短 maxLen 严格有界
        RuntimeException suppressedEx = new RuntimeException("top");
        suppressedEx.addSuppressed(new IllegalArgumentException("suppressed-arg"));
        assertThat(ExceptionUtil.isCausedBy(suppressedEx, IllegalArgumentException.class)).isTrue();
        assertThat(ExceptionUtil.stackTraceToString(suppressedEx, 5)).hasSize(5);

        // 6. StopWatch Duration 访问器与 reset
        StopWatch sw = new StopWatch("hardening");
        sw.start("phase-1");
        sw.stop();
        assertThat(sw.getTotalTimeDuration()).isGreaterThanOrEqualTo(Duration.ZERO);
        assertThat(sw.getLastTaskDuration()).isGreaterThanOrEqualTo(Duration.ZERO);
        sw.reset();
        assertThat(sw.getTaskCount()).isZero();
        assertThat(sw.getTotalTimeNanos()).isZero();

        // 7. VersionUtil 严格 Maven 坐标白名单
        assertThatThrownBy(() -> VersionUtil.getVersion(VersionUtil.class, ".", "core"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VersionUtil.getVersion(VersionUtil.class, "io.github?x=1", "core"))
                .isInstanceOf(IllegalArgumentException.class);

        // 8. FatalExceptionClassifier 对称瞬态白名单注册优先于内置致命规则
        CustomTransientIllegalState ex = new CustomTransientIllegalState("driver-retryable");
        assertThat(FatalExceptionClassifier.isFatal(ex)).isTrue();
        FatalExceptionClassifier.registerTransient(CustomTransientIllegalState.class);
        assertThat(FatalExceptionClassifier.isFatal(ex)).isFalse();
        assertThat(FatalExceptionClassifier.unregisterTransient(CustomTransientIllegalState.class)).isTrue();
        assertThat(FatalExceptionClassifier.isFatal(ex)).isTrue();
    }
}
