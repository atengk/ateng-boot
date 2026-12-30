package io.github.atengk.boot.core.context;

import io.github.atengk.boot.core.constant.MessageHeaderConstants;
import io.github.atengk.boot.core.util.IdUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * 跨中间件消息核心四维上下文透传与生命周期防卫门面
 * 负责在出站消息时捕获 MDC TraceId、User 身份、Tenant 租户、IgnoreTenant 标志位与可选 Locale 并注入消息头（UTF-8 String 归一化）；
 * 在消费入站时清洗消息头防 CRLF/超长注入并还原当前线程上下文现场，通过返回的 {@link ContextScope} 在 finally 块中确定性恢复原始现场。
 * <p>
 * <b>安全边界（Fail-Closed）</b>：入站消息头 {@code X-Ignore-Tenant: true} 默认<b>禁止</b>自动激活租户忽略标志，
 * 严防非受信上游或公网边界穿透行级多租户隔离；仅在受信内部通道通过配置 {@code ateng.boot.core.context.allow-inbound-ignore-tenant=true}
 * 或显式调用 {@link #activate(Map, boolean)} 传 {@code true} 时生效。
 *
 * @author Ateng
 * @since 2026-10-21
 */
public final class MessageContextPropagator {

    private static final Logger log = LoggerFactory.getLogger(MessageContextPropagator.class);

    /**
     * MDC 中 TraceId 的标准属性名
     */
    public static final String MDC_TRACE_ID_KEY = "traceId";

    /**
     * 单条上下文消息头允许的最大字符长度（防超长伪造头放大日志与内存）
     */
    public static final int MAX_HEADER_VALUE_LENGTH = 256;

    /**
     * 是否允许入站单参 {@link #activate(Map)} 信任并激活 {@code X-Ignore-Tenant: true}（默认 false，严守 Fail-Closed）
     */
    private static volatile boolean allowInboundIgnoreTenant = false;

    private static final boolean SPRING_LOCALE_PRESENT = isClassPresent("org.springframework.context.i18n.LocaleContextHolder");

    private MessageContextPropagator() {
    }

    /**
     * 设置全局默认是否允许入站消息头激活 {@code X-Ignore-Tenant: true}
     *
     * @param allow true 允许（仅限完全受控内部消息总线）；false 拒绝（推荐默认 Fail-Closed）
     */
    public static void setAllowInboundIgnoreTenant(boolean allow) {
        allowInboundIgnoreTenant = allow;
    }

    /**
     * 查询当前全局是否允许入站消息头激活 {@code X-Ignore-Tenant: true}
     *
     * @return true 表示允许，false 表示 Fail-Closed 拦截
     */
    public static boolean isAllowInboundIgnoreTenant() {
        return allowInboundIgnoreTenant;
    }

    /**
     * 抓取当前调用线程四维上下文，注入至目标消息头 Map
     * 自动补齐时间戳，所有键值 100% 显式归一化为 UTF-8 String
     *
     * @param headers 目标消息头 Map
     */
    public static void inject(Map<String, Object> headers) {
        inject(headers, null);
    }

    /**
     * 抓取当前调用线程四维上下文及业务标识，注入至目标消息头 Map
     * 若未提供 bizKey，则尝试保留已有 bizKey，若仍无则自动采用 traceId 兜底，保障 bizKey 绝对非空
     *
     * @param headers 目标消息头 Map
     * @param bizKey  业务唯一标识 (可选)
     */
    public static void inject(Map<String, Object> headers, String bizKey) {
        if (headers == null) {
            return;
        }

        // 1. TraceId (若当前无 traceId，则生成纯原生 fastSimpleUUID 注入)
        String traceId = sanitizeHeaderValue(MDC.get(MDC_TRACE_ID_KEY));
        if (traceId == null) {
            traceId = IdUtil.fastSimpleUUID();
        }
        headers.put(MessageHeaderConstants.TRACE_ID, traceId);

        // 2. TenantId (若非空则注入字符串形式)
        String tenantId = sanitizeHeaderValue(TenantContextHolder.getTenantId());
        if (tenantId != null) {
            headers.put(MessageHeaderConstants.TENANT_ID, tenantId);
        }

        // 3. UserId (若非空则注入字符串形式)
        String userId = sanitizeHeaderValue(UserContextHolder.get());
        if (userId != null) {
            headers.put(MessageHeaderConstants.USER_ID, userId);
        }

        // 4. IgnoreTenant
        if (TenantContextHolder.isIgnoreTenant()) {
            headers.put(MessageHeaderConstants.IGNORE_TENANT, "true");
        }

        // 5. Accept-Language (可选，若当前线程绑定了 Spring LocaleContext 则同步传播)
        String languageTag = readCurrentLocaleTag();
        if (languageTag != null && !headers.containsKey(MessageHeaderConstants.ACCEPT_LANGUAGE)) {
            headers.put(MessageHeaderConstants.ACCEPT_LANGUAGE, languageTag);
        }

        // 6. SendTimestamp
        headers.put(MessageHeaderConstants.SEND_TIMESTAMP, String.valueOf(System.currentTimeMillis()));

        // 7. BizKey 三级自适应保底提取（通过 extractString 兼容 byte[] 等异构格式）
        String effectiveBizKey = sanitizeHeaderValue(bizKey);
        if (effectiveBizKey == null) {
            effectiveBizKey = extractString(headers, MessageHeaderConstants.BIZ_KEY);
        }
        if (effectiveBizKey == null) {
            effectiveBizKey = traceId;
        }
        headers.put(MessageHeaderConstants.BIZ_KEY, effectiveBizKey);
    }

    /**
     * 从入站消息头提取上下文并在当前线程安全激活，返回现场自恢复清理句柄（入站 {@code X-Ignore-Tenant} 遵循全局 {@link #isAllowInboundIgnoreTenant()} 安全开关，默认 Fail-Closed）
     *
     * @param headers 入站消息头 Map (支持兼容 Object、byte[] 等异构 MQ 头格式，且兼容大小写键名)
     * @return 现场恢复句柄 ContextScope，必须在 try-with-resources 或 finally 块中 close()
     */
    public static ContextScope activate(Map<String, ?> headers) {
        return activate(headers, allowInboundIgnoreTenant);
    }

    /**
     * 从入站消息头提取上下文并在当前线程安全激活，显式指定是否信任入站 {@code X-Ignore-Tenant: true} 标头
     *
     * @param headers           入站消息头 Map (支持兼容 Object、byte[] 等异构 MQ 头格式，且兼容大小写键名)
     * @param trustIgnoreTenant true 表示信任受信内部通道的 {@code X-Ignore-Tenant: true}；false 表示严格拦截并记录告警
     * @return 现场恢复句柄 ContextScope，必须在 try-with-resources 或 finally 块中 close()
     */
    public static ContextScope activate(Map<String, ?> headers, boolean trustIgnoreTenant) {
        // 1. 抓取工作线程执行前的全维度原始现场快照（含核心四维与 SPI 扩展维度）
        AsyncContext.ContextSnapshot previousSnapshot = AsyncContext.capturePrevious();

        try {
            // 2. 从消息头中安全提取多维上下文（大小写不敏感 + 清洗 CRLF 与超长截断）
            String traceId = extractString(headers, MessageHeaderConstants.TRACE_ID);
            String tenantId = extractString(headers, MessageHeaderConstants.TENANT_ID);
            String userId = extractString(headers, MessageHeaderConstants.USER_ID);
            String ignoreTenant = extractString(headers, MessageHeaderConstants.IGNORE_TENANT);
            String acceptLanguage = extractString(headers, MessageHeaderConstants.ACCEPT_LANGUAGE);

            // 3. 激活 MDC TraceId (隔离当前现场，若消息未携带 traceId，则生成新 ID 保证链路可追踪)
            MDC.clear();
            MDC.put(MDC_TRACE_ID_KEY, traceId != null ? traceId : IdUtil.fastSimpleUUID());

            // 4. 激活 Tenant 上下文 (先清空当前线程旧现场，防止入站消息未携带租户头时发生脏读逃逸)
            TenantContextHolder.clear();
            if (tenantId != null) {
                TenantContextHolder.setTenantId(tenantId);
            }
            if ("true".equalsIgnoreCase(ignoreTenant)) {
                if (trustIgnoreTenant) {
                    TenantContextHolder.setIgnoreTenant(true);
                } else {
                    log.warn("ateng-boot: 安全拦截未授权的入站 X-Ignore-Tenant=true 消息头（当前策略为 Fail-Closed），traceId={}",
                            MDC.get(MDC_TRACE_ID_KEY));
                }
            }

            // 5. 激活 User 上下文 (先清空旧现场与 RunAs 状态，防止跨消息污染)
            UserContextHolder.clear();
            if (userId != null) {
                UserContextHolder.set(userId);
            }

            // 6. 可选激活 Accept-Language 国际化区域设置
            if (acceptLanguage != null) {
                applyLocaleTag(acceptLanguage);
            }

            // 7. 返回具备全维度确定性自恢复能力的句柄
            return previousSnapshot::restore;
        } catch (Throwable ex) {
            previousSnapshot.restore();
            throw ex;
        }
    }

    /**
     * 在入站消息上下文中安全闭包式执行 Runnable 任务，完成后自动绝对可靠清理现场
     *
     * @param headers 入站消息头 Map
     * @param task    业务任务
     */
    public static void runInContext(Map<String, ?> headers, Runnable task) {
        runInContext(headers, allowInboundIgnoreTenant, task);
    }

    /**
     * 在入站消息上下文中安全闭包式执行 Runnable 任务，显式指定是否信任入站 {@code X-Ignore-Tenant}
     *
     * @param headers           入站消息头 Map
     * @param trustIgnoreTenant 是否信任入站 {@code X-Ignore-Tenant: true}
     * @param task              业务任务
     */
    public static void runInContext(Map<String, ?> headers, boolean trustIgnoreTenant, Runnable task) {
        if (task == null) {
            return;
        }
        try (ContextScope ignored = activate(headers, trustIgnoreTenant)) {
            task.run();
        }
    }

    /**
     * 在入站消息上下文中安全闭包式执行 Callable 任务并获取返回值，完成后自动绝对可靠清理现场
     *
     * @param headers  入站消息头 Map
     * @param callable 业务任务
     * @param <V>      返回值泛型
     * @return 业务返回值
     * @throws Exception 任务执行异常
     */
    public static <V> V callInContext(Map<String, ?> headers, Callable<V> callable) throws Exception {
        return callInContext(headers, allowInboundIgnoreTenant, callable);
    }

    /**
     * 在入站消息上下文中安全闭包式执行 Callable 任务并获取返回值，显式指定是否信任入站 {@code X-Ignore-Tenant}
     *
     * @param headers           入站消息头 Map
     * @param trustIgnoreTenant 是否信任入站 {@code X-Ignore-Tenant: true}
     * @param callable          业务任务
     * @param <V>               返回值泛型
     * @return 业务返回值
     * @throws Exception 任务执行异常
     */
    public static <V> V callInContext(Map<String, ?> headers, boolean trustIgnoreTenant, Callable<V> callable) throws Exception {
        if (callable == null) {
            return null;
        }
        try (ContextScope ignored = activate(headers, trustIgnoreTenant)) {
            return callable.call();
        }
    }

    /**
     * 宽容提取消息头并安全转换为清洗后的 UTF-8 字符串
     * 兼容 RabbitMQ(String/Object)、Kafka(byte[]) 等不同驱动格式，支持精确匹配优先与大小写不敏感回退，
     * 自动过滤 {@code \r}/{@code \n}/{@code \0} 防 CRLF 注入并截断超长载荷
     *
     * @param headers 消息头
     * @param key     键名
     * @return 清洗后的字符串值，不存在或为空白时返回 null
     */
    public static String extractString(Map<String, ?> headers, String key) {
        if (headers == null || key == null || headers.isEmpty()) {
            return null;
        }
        Object val = headers.get(key);
        if (val == null) {
            for (Map.Entry<String, ?> entry : headers.entrySet()) {
                String candidateKey = entry.getKey();
                if (candidateKey != null && candidateKey.equalsIgnoreCase(key)) {
                    val = entry.getValue();
                    break;
                }
            }
        }
        if (val == null) {
            return null;
        }
        String raw;
        if (val instanceof byte[] bytes) {
            raw = new String(bytes, StandardCharsets.UTF_8);
        } else if (val instanceof String str) {
            raw = str;
        } else {
            raw = String.valueOf(val);
        }
        return sanitizeHeaderValue(raw);
    }

    private static String sanitizeHeaderValue(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), MAX_HEADER_VALUE_LENGTH));
        for (int i = 0; i < raw.length() && sb.length() < MAX_HEADER_VALUE_LENGTH; i++) {
            char c = raw.charAt(i);
            // 剥离 CR / LF / NUL 与不可见控制字符，防范日志注入与协议走私
            if (c == '\r' || c == '\n' || c == '\0' || (c < 0x20 && c != '\t') || c == 0x7F) {
                continue;
            }
            sb.append(c);
        }
        String cleaned = sb.toString().trim();
        return cleaned.isEmpty() ? null : cleaned;
    }

    private static String readCurrentLocaleTag() {
        if (!SPRING_LOCALE_PRESENT) {
            return null;
        }
        try {
            return SpringLocaleSupport.currentLocaleTag();
        } catch (Exception | LinkageError ignored) {
            return null;
        }
    }

    private static void applyLocaleTag(String languageTag) {
        if (!SPRING_LOCALE_PRESENT) {
            return;
        }
        try {
            SpringLocaleSupport.applyLocaleTag(languageTag);
        } catch (Exception | LinkageError ignored) {
            // 忽略非法语言标签
        }
    }

    private static boolean isClassPresent(String className) {
        try {
            Class.forName(className, false, MessageContextPropagator.class.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 物理隔离对 spring-context LocaleContextHolder 的可选依赖
     */
    private static final class SpringLocaleSupport {
        static String currentLocaleTag() {
            org.springframework.context.i18n.LocaleContext ctx =
                    org.springframework.context.i18n.LocaleContextHolder.getLocaleContext();
            if (ctx == null || ctx.getLocale() == null) {
                return null;
            }
            String tag = ctx.getLocale().toLanguageTag();
            return (tag != null && !tag.isBlank() && !"und".equalsIgnoreCase(tag)) ? tag : null;
        }

        static void applyLocaleTag(String languageTag) {
            int comma = languageTag.indexOf(',');
            String primary = comma > 0 ? languageTag.substring(0, comma).trim() : languageTag;
            int semi = primary.indexOf(';');
            if (semi > 0) {
                primary = primary.substring(0, semi).trim();
            }
            if (primary.isEmpty()) {
                return;
            }
            Locale locale = Locale.forLanguageTag(primary.replace('_', '-'));
            if (locale != null && !locale.getLanguage().isEmpty()) {
                org.springframework.context.i18n.LocaleContextHolder.setLocale(locale);
            }
        }
    }

    /**
     * 上下文作用域清理句柄，继承 AutoCloseable 以支持 try-with-resources
     */
    @FunctionalInterface
    public interface ContextScope extends AutoCloseable {
        /**
         * 恢复现场并释放资源，重写免除 throws Exception
         */
        @Override
        void close();
    }
}
