package io.github.atengk.boot.web.properties;

import io.github.atengk.boot.web.audit.OperateLogUrlStrategy;
import io.github.atengk.boot.web.cors.DefaultCorsOriginProvider;
import io.github.atengk.boot.web.crypto.enums.CryptoAadMode;
import io.github.atengk.boot.web.crypto.enums.CryptoAlgorithm;
import io.github.atengk.boot.web.crypto.enums.CryptoResponseKeyMode;
import io.github.atengk.boot.web.ip.properties.IpAccessControlProperties;
import io.github.atengk.boot.web.sign.enums.SignAlgorithm;
import io.github.atengk.boot.web.sign.enums.SignCanonicalVersion;
import io.github.atengk.boot.web.xss.XssMode;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Web 运行时增强模块配置属性
 * <p>
 * 实现 Spring 原生 {@link Validator} 契约在属性绑定期执行启动期 Fail-Fast 校验，
 * 不依赖 {@code hibernate-validator} 实现即可阻断负超时、超限载荷、危险 CORS 凭据通配与 CRLF 标头注入配置。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-15
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ateng.boot.web")
public class WebProperties implements Validator {

    /**
     * 请求体缓存硬上限（128MB），防止配置 >= 2GB 发生 int 强转溢出或 OOM
     */
    public static final long MAX_SAFE_BODY_CACHE_BYTES = 128L * 1024 * 1024;

    /**
     * 审计日志与请求参数默认敏感字段脱敏基线
     */
    private static final List<String> DEFAULT_SENSITIVE_EXCLUDE_PARAMS = List.of(
            "password", "passwd", "pwd", "oldPassword", "newPassword", "confirmPassword",
            "secret", "appSecret", "apiKey", "privateKey",
            "token", "accessToken", "refreshToken", "authorization"
    );

    /**
     * 是否启用 Web 运行时增强模块（默认 true）
     */
    private boolean enabled = true;

    /**
     * 链路追踪过滤器配置
     */
    @NestedConfigurationProperty
    private TraceProperties trace = new TraceProperties();

    /**
     * 是否将 Long、BigInteger 序列化为 String（防前端雪花 ID 精度失真）
     */
    private boolean longToString = true;

    /**
     * Jackson 序列化增强配置
     */
    @NestedConfigurationProperty
    private JacksonProperties jackson = new JacksonProperties();

    /**
     * 全局授信反向代理 IP / CIDR 网段列表（默认包含本地环回 127.0.0.1 与 ::1）
     * 启动期自动与 ateng.boot.web.ip-access-control.trusted-proxies 合并并同步至 IpUtil 默认防伪造基线；
     * 配置为空列表时按 Fail-Closed 原则拒信所有转发头并直接返回规范化 remoteAddr
     */
    private List<String> trustedProxies = new ArrayList<>(List.of("127.0.0.1", "::1"));

    /**
     * 授信代理模式下允许读取的客户端 IP 转发请求头白名单（按优先级顺序，默认仅信任 X-Forwarded-For 与 X-Real-IP）
     * 如接入 Cloudflare / 阿里云 CDN 等可按需补充 CF-Connecting-IP、True-Client-IP、Forwarded 等
     */
    private List<String> trustedForwardHeaders = new ArrayList<>(List.of("X-Forwarded-For", "X-Real-IP"));

    /**
     * 是否在授信代理模式下解析 RFC 7239 标准 {@code Forwarded} 请求头（默认 false，按需开启）
     */
    private boolean trustRfcForwardedHeader = false;

    /**
     * 全局异常响应契约增强配置
     */
    @NestedConfigurationProperty
    private ExceptionProperties exception = new ExceptionProperties();

    /**
     * CORS 跨域自动化配置
     */
    @NestedConfigurationProperty
    private CorsProperties cors = new CorsProperties();

    /**
     * 全局异常响应契约增强属性配置
     */
    @Getter
    @Setter
    public static class ExceptionProperties {

        /**
         * 是否同步输出物理 HTTP 状态码（默认 false 遵守 ADR-0004 返回 HTTP 200 + 业务错误码；
         * 设为 true 时将常见 4xx/5xx 业务码同步映射至 HTTP 响应状态码）
         */
        private boolean useHttpStatus = false;

        /**
         * 参数校验失败时是否在 {@code Result.data} 中附带结构化字段错误明细列表（默认 false 保持 100% 向后兼容）
         */
        private boolean includeValidationDetails = false;
    }

    /**
     * Jackson 序列化属性配置
     */
    @Getter
    @Setter
    public static class JacksonProperties {

        /**
         * 是否将 BigDecimal 按平原十进制输出，禁用科学计数法（默认 true）
         */
        private boolean writeBigDecimalAsPlain = true;
    }

    /**
     * 链路追踪属性配置
     */
    @Getter
    @Setter
    public static class TraceProperties {

        /**
         * 是否启用链路追踪过滤器
         */
        private boolean enabled = true;

        /**
         * 链路追踪请求头键名
         */
        private String header = "X-Trace-Id";

        /**
         * 入站链路追踪标识最大允许长度（默认 64；超出或含非法字符时丢弃并重生成安全 UUID）
         */
        private int maxLength = 64;

        /**
         * 当入站未携带主追踪头时，是否兼容解析 W3C {@code traceparent} 请求头提取 32 位十六进制 traceId（默认 true）
         */
        private boolean acceptW3cTraceparent = true;

        /**
         * 当入站未携带追踪头且当前线程 MDC 已存在有效 {@code traceId}（如 Micrometer Tracing / OTel 注入）时，是否无缝复用（默认 true）
         */
        private boolean reuseExistingMdc = true;

        public String getHeaderName() {
            return header;
        }

        public void setHeaderName(String headerName) {
            this.header = headerName;
        }
    }

    /**
     * 跨域策略属性配置
     */
    @Getter
    @Setter
    public static class CorsProperties {

        /**
         * 是否启用全局 CORS 自动化装配
         */
        private boolean enabled = false;

        /**
         * 允许跨域请求的源域名模式列表
         */
        private List<String> allowedOrigins = new ArrayList<>(List.of("*"));

        /**
         * 允许放行的非 HTTP/HTTPS 自定义协议白名单（Opt-in，默认空集合保持 Fail-Closed）
         * <p>
         * 适用于跨平台桌面壳与混合壳（如 Tauri v2 {@code tauri://localhost}、Capacitor {@code capacitor://localhost}、
         * Electron {@code app://localhost} 或浏览器扩展协议）。仅填写协议名（如 {@code tauri}、{@code capacitor}、{@code app}，
         * 忽略大小写且须符合 RFC 3986 scheme 语法）；永久危险协议黑名单（如 {@code javascript}、{@code file}、{@code data} 等）
         * 在启动期与运行期均会被强制拒绝。
         * </p>
         */
        private List<String> allowedCustomSchemes = new ArrayList<>();

        /**
         * 允许跨域请求的 HTTP 方法列表
         */
        private List<String> allowedMethods = new ArrayList<>(Arrays.asList("GET", "POST", "PUT", "DELETE", "OPTIONS", "PATCH"));

        /**
         * 允许跨域请求携带的请求头列表
         */
        private List<String> allowedHeaders = new ArrayList<>(List.of("*"));

        /**
         * 是否允许跨域请求携带认证 Cookie 凭证
         */
        private Boolean allowCredentials = false;

        /**
         * 是否自动放行本地 localhost 与 127.0.0.1 跨域调试
         */
        private boolean allowLocalhost = true;

        /**
         * 允许向浏览器端暴露的自定义响应头列表
         */
        private List<String> exposedHeaders = new ArrayList<>(Arrays.asList(
                "X-Trace-Id",
                "Retry-After",
                "X-Signature",
                "X-Timestamp",
                "X-Nonce",
                "X-Encrypt-Key",
                "X-Encrypt-Iv",
                "X-Key-Id",
                "X-Encrypt-Alg"
        ));

        /**
         * 跨域预检请求缓存有效时间（强类型 Duration，默认 3600 秒）
         */
        private Duration maxAge = Duration.ofSeconds(3600);
    }

    /**
     * Web 接口审计日志切面配置
     */
    @NestedConfigurationProperty
    private LogProperties log = new LogProperties();

    /**
     * Web 日志切面属性配置
     */
    @Getter
    @Setter
    public static class LogProperties {

        /**
         * 是否启用 Web 接口审计日志切面
         */
        private boolean enabled = false;

        /**
         * 全局默认敏感排除参数列表（与 @WebLog#excludeParams 合并并忽略大小写匹配）
         */
        private List<String> defaultExcludeParams = new ArrayList<>(DEFAULT_SENSITIVE_EXCLUDE_PARAMS);

        /**
         * 日志中记录入参字符串的最大字符长度上限（默认 4096，防大载荷撑爆日志；0 表示不限制）
         */
        private int maxParamLength = 4096;

        /**
         * 日志中记录出参字符串的最大字符长度上限（默认 4096，防大出参撑爆日志；0 表示不限制）
         */
        private int maxResultLength = 4096;
    }

    /**
     * API 数据加签验签与防重放配置
     */
    @NestedConfigurationProperty
    private SignProperties sign = new SignProperties();

    /**
     * API 加签验签属性配置
     */
    @Getter
    @Setter
    public static class SignProperties {

        /**
         * 是否启用 API 双向加签验签切面与自动装配
         */
        private boolean enabled = false;

        /**
         * 默认签名算法（默认 HMAC_SHA256 对称哈希，可选 RSA 非对称算法、SM2 国密非对称算法）
         */
        private SignAlgorithm algorithm = SignAlgorithm.HMAC_SHA256;

        /**
         * 默认应用 ID（单应用缺省配置）
         */
        private String appId = "default";

        /**
         * 对称算法密钥（HMAC-SHA256 SecretKey）
         */
        private String secretKey;

        /**
         * 非对称算法公钥（RSA X.509 Base64 或 SM2 Hex/Base64 格式，用于入站验签）
         */
        private String publicKey;

        /**
         * 非对称算法私钥（RSA PKCS#8 Base64 或 SM2 Hex/Base64 格式，用于出站加签）
         */
        private String privateKey;

        /**
         * RSA 算法专属公钥（多算法并存场景优先使用，未配置时回退读取 publicKey）
         */
        private String rsaPublicKey;

        /**
         * RSA 算法专属私钥（多算法并存场景优先使用，未配置时回退读取 privateKey）
         */
        private String rsaPrivateKey;

        /**
         * 国密 SM2 算法专属公钥（多算法并存场景优先使用，未配置时回退读取 publicKey）
         */
        private String sm2PublicKey;

        /**
         * 国密 SM2 算法专属私钥（多算法并存场景优先使用，未配置时回退读取 privateKey）
         */
        private String sm2PrivateKey;

        /**
         * 请求时效防重放时间窗口（强类型 Duration，默认 60 秒）
         */
        private Duration expire = Duration.ofSeconds(60);

        /**
         * 允许客户端时间戳超前服务端时钟的最大偏移容忍度（为 null 时默认取 min(expire, 30s)）
         * 配合 Nonce 存储 TTL >= expire + futureSkew + 5s 彻底消除对称时间窗重放空窗
         */
        private Duration futureSkew;

        /**
         * API 签名规范化待签串协议版本（默认 V1 保持既有客户端兼容；V2 绑定 appId 并对 Query 执行 RFC 3986 编码）
         */
        private SignCanonicalVersion canonicalVersion = SignCanonicalVersion.V1;

        /**
         * 静态多应用签名凭据配置表（key 为 appId，供开箱即用的 DefaultSignKeyProvider 支持多应用隔离与主副密钥轮换）
         */
        private Map<String, SignAppProperties> apps = new LinkedHashMap<>();

        /**
         * 请求体缓存最大字节数载荷上限（强类型 DataSize 防 OOM，默认 2MB）
         */
        private DataSize maxBodySize = DataSize.ofMegabytes(2);

        /**
         * 应用标识请求头名称（默认 X-App-Id）
         */
        private String headerAppId = "X-App-Id";

        /**
         * 时间戳请求头/响应头名称（默认 X-Timestamp）
         */
        private String headerTimestamp = "X-Timestamp";

        /**
         * 随机防重放串请求头/响应头名称（默认 X-Nonce）
         */
        private String headerNonce = "X-Nonce";

        /**
         * Nonce 防重放缓存 Key 默认前缀
         */
        public static final String DEFAULT_NONCE_PREFIX = "ateng:sign:nonce:";

        /**
         * 签名串请求头/响应头名称（默认 X-Signature）
         */
        private String headerSignature = "X-Signature";

        /**
         * Nonce 防重放缓存 Key 前缀（默认 ateng:sign:nonce:）
         */
        private String noncePrefix = DEFAULT_NONCE_PREFIX;

        /**
         * 分布式 Nonce 防重放存储异常时的降级策略（默认 false 强安全阻断；设为 true 时降级至本地内存锁）
         */
        private boolean failOpen = false;

        /**
         * 请求头未携带 appId 时是否允许回退至全局默认 appId（默认 true 向后兼容；设为 false 时 verifyRequest=true 接口缺失 appId 拒绝返回 401）
         */
        private boolean allowDefaultFallback = true;

        /**
         * 是否强制要求注入 IdempotentKeyStore 分布式 Nonce 防重放存储（默认 false 仅打印告警跳过；设为 true 时缺失实例直接抛 500 阻断）
         */
        private boolean requireNonceStore = false;

        /**
         * 获取应用标识请求头名称（{@link #headerAppId} 的短名称委托别名）
         *
         * @return 请求头名称
         */
        public String getAppIdHeader() {
            return headerAppId;
        }

        /**
         * 设置应用标识请求头名称（{@link #headerAppId} 的短名称委托别名）
         *
         * @param appIdHeader 请求头名称
         */
        public void setAppIdHeader(String appIdHeader) {
            this.headerAppId = appIdHeader;
        }

        /**
         * 获取时间戳请求头名称（{@link #headerTimestamp} 的短名称委托别名）
         *
         * @return 请求头名称
         */
        public String getTimestampHeader() {
            return headerTimestamp;
        }

        /**
         * 设置时间戳请求头名称（{@link #headerTimestamp} 的短名称委托别名）
         *
         * @param timestampHeader 请求头名称
         */
        public void setTimestampHeader(String timestampHeader) {
            this.headerTimestamp = timestampHeader;
        }

        /**
         * 获取随机防重放串请求头名称（{@link #headerNonce} 的短名称委托别名）
         *
         * @return 请求头名称
         */
        public String getNonceHeader() {
            return headerNonce;
        }

        /**
         * 设置随机防重放串请求头名称（{@link #headerNonce} 的短名称委托别名）
         *
         * @param nonceHeader 请求头名称
         */
        public void setNonceHeader(String nonceHeader) {
            this.headerNonce = nonceHeader;
        }

        /**
         * 获取签名串请求头名称（{@link #headerSignature} 的短名称委托别名）
         *
         * @return 请求头名称
         */
        public String getSignatureHeader() {
            return headerSignature;
        }

        /**
         * 设置签名串请求头名称（{@link #headerSignature} 的短名称委托别名）
         *
         * @param signatureHeader 请求头名称
         */
        public void setSignatureHeader(String signatureHeader) {
            this.headerSignature = signatureHeader;
        }
    }

    /**
     * 请求体通用可重读缓存配置
     */
    @NestedConfigurationProperty
    private BodyCacheProperties bodyCache = new BodyCacheProperties();

    /**
     * HTTP Payload 采样安全日志配置
     */
    @NestedConfigurationProperty
    private PayloadLogProperties payloadLog = new PayloadLogProperties();

    /**
     * 静态多应用 API 签名配置条目
     */
    @Getter
    @Setter
    public static class SignAppProperties {

        /**
         * 应用是否启用（默认 true；false 时拒绝入站验签）
         */
        private boolean enabled = true;

        /**
         * 应用凭据过期时间（可选 ISO-8601 UTC 时间戳，如 2027-01-01T00:00:00Z）
         */
        private Instant expiresAt;

        /**
         * HMAC 主密钥
         */
        private String secretKey;

        /**
         * HMAC 轮换副密钥
         */
        private String secondarySecretKey;

        /**
         * 通用非对称验签主公钥
         */
        private String publicKey;

        /**
         * 通用非对称验签副公钥
         */
        private String secondaryPublicKey;

        /**
         * 通用非对称出站主私钥
         */
        private String privateKey;

        /**
         * RSA 专属验签主公钥
         */
        private String rsaPublicKey;

        /**
         * RSA 专属验签副公钥
         */
        private String secondaryRsaPublicKey;

        /**
         * RSA 专属出站主私钥
         */
        private String rsaPrivateKey;

        /**
         * SM2 专属验签主公钥
         */
        private String sm2PublicKey;

        /**
         * SM2 专属验签副公钥
         */
        private String secondarySm2PublicKey;

        /**
         * SM2 专属出站主私钥
         */
        private String sm2PrivateKey;

        /**
         * 允许调用的 IP / CIDR 白名单（为空不限制）
         */
        private List<String> allowedIps = new ArrayList<>();

        /**
         * 授权 Scope 集合
         */
        private List<String> scopes = new ArrayList<>();

        /**
         * 归属租户 ID（验签通过自动注入 TenantContextHolder）
         */
        private String tenantId;

        /**
         * 归属机器账号用户 ID（验签通过自动注入 UserContextHolder）
         */
        private String userId;

        /**
         * 归属机器账号名称
         */
        private String userName;
    }

    /**
     * 请求体通用缓存属性配置
     */
    @Getter
    @Setter
    public static class BodyCacheProperties {

        /**
         * 是否独立启用通用请求体可重读缓存过滤器（默认 false；开启 sign/crypto/payload-log 时仍按需自动激活）
         */
        private boolean enabled = false;

        /**
         * 请求体缓存最大字节数载荷上限（强类型 DataSize 防 OOM，默认 2MB）
         */
        private DataSize maxBodySize = DataSize.ofMegabytes(2);

        /**
         * 跳过请求体缓存的排除路径白名单（Ant 风格匹配）
         */
        private List<String> excludeUrls = new ArrayList<>();

        /**
         * 请求体超限时是否返回物理 HTTP 413 状态码（默认 false 遵守 ADR-0004 返回 HTTP 200 + 业务码 413）
         */
        private boolean useHttpStatus = false;
    }

    /**
     * Payload 采样日志属性配置
     */
    @Getter
    @Setter
    public static class PayloadLogProperties {

        /**
         * 是否启用 HTTP Payload 双向采样安全日志过滤器
         */
        private boolean enabled = false;

        /**
         * 单次最大采样截断字节数上限（强类型 DataSize，默认 4KB）
         */
        private DataSize maxPayloadSize = DataSize.ofKilobytes(4);

        /**
         * 采样日志排除路径白名单（Ant 风格匹配，如 /actuator/**）
         */
        private List<String> excludeUrls = new ArrayList<>();

        /**
         * 额外扩展的敏感字段名称列表（与内置敏感词基线合并后对 JSON/Form/XML 执行忽略大小写脱敏）
         */
        private List<String> sensitiveFields = new ArrayList<>();
    }

    /**
     * 结构化操作审计日志切面配置
     */
    @NestedConfigurationProperty
    private OperateLogProperties operateLog = new OperateLogProperties();

    /**
     * 结构化操作审计属性配置
     */
    @Getter
    @Setter
    public static class OperateLogProperties {

        /**
         * 默认保存的 User-Agent 最大字符长度
         */
        public static final int DEFAULT_USER_AGENT_MAX_LENGTH = 512;

        /**
         * 是否启用结构化操作审计切面（默认 true）
         */
        private boolean enabled = true;

        /**
         * 全局默认敏感排除参数列表（与 @OperateLog#excludeParams 合并并忽略大小写匹配）
         */
        private List<String> defaultExcludeParams = new ArrayList<>(DEFAULT_SENSITIVE_EXCLUDE_PARAMS);

        /**
         * 是否在进入目标方法前同步采集 HTTP User-Agent 请求头（默认 true）
         */
        private boolean collectUserAgent = true;

        /**
         * 是否使用轻量原生 UserAgentUtil 自动解析浏览器与操作系统名称（默认 true；仅在 collectUserAgent 开启时生效）
         */
        private boolean parseUserAgent = true;

        /**
         * 采集保存的 User-Agent 最大长度限制（默认 512，防超长恶意头污染存储；<= 0 时回退默认上限 512）
         */
        private int userAgentMaxLength = DEFAULT_USER_AGENT_MAX_LENGTH;

        /**
         * 全局默认请求 URL 采集策略（默认 RAW_URI 保持 100% 向后兼容；设为 BEST_MATCHING_PATTERN 时全局采集 Spring MVC 路由模板）
         */
        private OperateLogUrlStrategy urlStrategy = OperateLogUrlStrategy.RAW_URI;

        /**
         * 自动启用路由模板采集（BEST_MATCHING_PATTERN）的 Ant 风格路径模式列表（默认空列表；
         * 当方法或类级 @OperateLog 未显式覆写策略时，命中列表的请求自动切换为路由模板模式，兼顾零侵入脱敏与常规接口兼容）
         */
        private List<String> templateUrls = new ArrayList<>();

        /**
         * 审计记录中请求入参 JSON 最大字符长度（默认 4096；0 表示不截断）
         */
        private int maxParamLength = 4096;

        /**
         * 审计记录中响应出参 JSON 最大字符长度（默认 4096；0 表示不截断）
         */
        private int maxResultLength = 4096;

        /**
         * 审计记录中异常摘要最大字符长度（默认 2000；0 表示不截断）
         */
        private int maxErrorMsgLength = 2000;

        /**
         * 是否对审计出参同步执行默认/注解敏感字段过滤（默认 true，叠加 Jackson @FieldSensitive 双重防护）
         */
        private boolean filterResultSensitiveParams = true;

        /**
         * 异步线程池队列满被拒绝时是否退化为请求线程同步写入（默认 false 记录 WARN 丢弃防反向拖垮 Web 线程池；
         * 对强审计合规场景可设为 true 开启同步兜底）
         */
        private boolean syncFallbackOnReject = false;
    }

    /**
     * K8s 云原生就绪探针排空与容器生命周期治理配置
     */
    @NestedConfigurationProperty
    private GracefulShutdownProperties shutdown = new GracefulShutdownProperties();

    /**
     * 容器优雅下线与流量排空配置属性
     */
    @Getter
    @Setter
    public static class GracefulShutdownProperties {

        /**
         * 是否启用云原生流量排空与生命周期治理（默认 true）
         */
        private boolean enabled = true;

        /**
         * 就绪探针置为拒绝后静默排空等待总上限（强类型 Duration，默认 10 秒）
         */
        private Duration drainTimeout = Duration.ofSeconds(10);

        /**
         * K8s 路由摘除传播静默等待期（第一阶段；未配置时默认与 drainTimeout 一致以保持向后兼容）
         */
        private Duration quietPeriod;

        /**
         * 在途请求自适应排空轮询步长（第二阶段，默认 100ms；最小毫秒级粒度，小于 1ms 时自动回退为 100ms 防止忙等）
         */
        private Duration pollInterval = Duration.ofMillis(100);

        /**
         * 是否启用 SmartLifecycle 兜底保护（未配 preStop 收到 SIGTERM 时自动排空，默认 true）
         */
        private boolean smartLifecycleEnabled = true;

        /**
         * 是否启用 Actuator preStop 端点（默认 true，当类路径存在 Actuator 时生效）
         */
        private boolean actuatorEndpointEnabled = true;

        /**
         * 是否启用 Spring MVC preStop 控制器（为 null 时自动判定：无 Actuator 时自动降级启用）
         */
        private Boolean mvcEndpointEnabled;

        /**
         * Spring MVC 降级端点路径（默认 /pre-stop）
         */
        private String mvcEndpointPath = "/pre-stop";

        /**
         * 允许调用停机排空端点的直连源 IP / CIDR 白名单（强制读取直连 remoteAddr 绝不信任 XFF，默认仅允许本机环回 127.0.0.1 与 ::1）
         */
        private List<String> allowedIps = new ArrayList<>(List.of("127.0.0.1", "::1"));

        /**
         * 可选停机排空校验令牌（配置后请求必须携带一致的 {@code X-Pre-Stop-Token} 请求头方可触发排空）
         */
        private String token;

        /**
         * 是否允许 HTTP GET 直接触发流量排空（默认 false，GET 仅只读返回排空状态与在途请求数，仅 POST 触发排空；
         * 若 K8s 使用 {@code preStop.httpGet} 钩子可显式开启）
         */
        private boolean allowGetTrigger = false;
    }

    /**
     * 长耗时慢请求性能告警配置
     */
    @NestedConfigurationProperty
    private SlowRequestProperties slowRequest = new SlowRequestProperties();

    /**
     * 慢请求监控属性配置
     */
    @Getter
    @Setter
    public static class SlowRequestProperties {

        /**
         * 是否启用慢请求性能告警过滤器（默认 true）
         */
        private boolean enabled = true;

        /**
         * 慢请求判定阈值（强类型 Duration，默认 3 秒）
         */
        private Duration threshold = Duration.ofSeconds(3);

        /**
         * 慢请求监控排除路径白名单（Ant 风格匹配，如 /actuator/**）
         */
        private List<String> excludeUrls = new ArrayList<>();

        /**
         * 是否跳过文件下载与导出流响应的慢请求告警（含 Content-Disposition: attachment 与二进制/Excel/CSV/PDF 等导出 MIME，默认 true）
         */
        private boolean skipDownloadResponses = true;

        /**
         * 额外自定义需要跳过慢请求告警的响应 Content-Type 列表（支持精确 MIME、前缀或通配符 * 匹配，忽略大小写与字符集参数）
         */
        private List<String> skipContentTypes = new ArrayList<>();
    }

    /**
     * HTTP 安全响应头防御配置（OWASP / 等保三级基线）
     */
    @NestedConfigurationProperty
    private SecurityHeadersProperties securityHeaders = new SecurityHeadersProperties();

    /**
     * ETag 条件协商缓存配置
     */
    @NestedConfigurationProperty
    private EtagProperties etag = new EtagProperties();

    /**
     * XSS 跨站脚本安全清洗配置
     */
    @NestedConfigurationProperty
    private XssProperties xss = new XssProperties();

    /**
     * 启动一体化就绪总览卡片配置
     */
    @NestedConfigurationProperty
    private ReadyCardProperties readyCard = new ReadyCardProperties();

    /**
     * 生产环境安全防呆自检配置
     */
    @NestedConfigurationProperty
    private SanityCheckProperties sanityCheck = new SanityCheckProperties();

    /**
     * HTTP 安全响应头属性配置
     */
    @Getter
    @Setter
    public static class SecurityHeadersProperties {

        /**
         * 是否启用 HTTP 安全响应头过滤器（默认 true，开箱即用注入 OWASP 推荐标头）
         */
        private boolean enabled = true;

        /**
         * 是否注入 X-Content-Type-Options: nosniff（默认 true，防御 MIME 类型混淆嗅探攻击）
         */
        private boolean contentTypeOptions = true;

        /**
         * X-Frame-Options 响应头（默认 SAMEORIGIN，防御点击劫持；为 null 或空时不注入）
         */
        private String frameOptions = "SAMEORIGIN";

        /**
         * X-XSS-Protection 响应头（默认 "0" 对齐 OWASP 现代推荐基线防 XS-Leaks；为 null 或空时不注入）
         */
        private String xssProtection = "0";

        /**
         * Referrer-Policy 响应头（默认 strict-origin-when-cross-origin，防御敏感 URL 泄露；为 null 或空时不注入）
         */
        private String referrerPolicy = "strict-origin-when-cross-origin";

        /**
         * Content-Security-Policy (CSP) 策略头（默认 null 不注入；显式配置时生效）
         */
        private String contentSecurityPolicy;

        /**
         * Permissions-Policy 权限策略头（默认 null 不注入；显式配置时生效）
         */
        private String permissionsPolicy;

        /**
         * Strict-Transport-Security (HSTS) 响应头（默认 null 不注入；显式配置时仅在 HTTPS 请求下生效）
         */
        private String strictTransportSecurity;

        /**
         * Cross-Origin-Opener-Policy (COOP) 跨源隔离头（默认 null 不注入；如 same-origin）
         */
        private String crossOriginOpenerPolicy;

        /**
         * Cross-Origin-Resource-Policy (CORP) 跨源资源隔离头（默认 null 不注入；如 same-origin）
         */
        private String crossOriginResourcePolicy;

        /**
         * Cross-Origin-Embedder-Policy (COEP) 跨源嵌入隔离头（默认 null 不注入；如 require-corp）
         */
        private String crossOriginEmbedderPolicy;

        /**
         * 是否擦除或隐藏 Server 响应头版本指纹（默认 true）
         */
        private boolean removeServerHeader = true;

        /**
         * 是否擦除或隐藏 X-Powered-By 响应头技术栈指纹（默认 true）
         */
        private boolean removePoweredByHeader = true;

        /**
         * 跳过安全响应头注入的路径排除白名单（Ant 风格匹配）
         */
        private List<String> excludeUrls = new ArrayList<>();
    }

    /**
     * ETag 条件协商缓存属性配置
     */
    @Getter
    @Setter
    public static class EtagProperties {

        /**
         * 是否启用 ShallowEtagHeaderFilter 协商缓存（默认 false，按需开启）
         */
        private boolean enabled = false;

        /**
         * 是否生成弱 ETag (W/"...")，默认 false 生成强 ETag
         */
        private boolean writeWeakETag = false;

        /**
         * 获取是否生成弱 ETag
         *
         * @return true 生成弱 ETag
         */
        public boolean isWriteWeakETag() {
            return writeWeakETag;
        }

        /**
         * 设置是否生成弱 ETag
         *
         * @param writeWeakETag true 生成弱 ETag
         */
        public void setWriteWeakETag(boolean writeWeakETag) {
            this.writeWeakETag = writeWeakETag;
        }

        /**
         * 获取是否生成弱 ETag（兼容标准驼峰 write-weak-etag 属性绑定）
         *
         * @return true 生成弱 ETag
         */
        public boolean isWriteWeakEtag() {
            return writeWeakETag;
        }

        /**
         * 设置是否生成弱 ETag（兼容标准驼峰 write-weak-etag 属性绑定）
         *
         * @param writeWeakEtag true 生成弱 ETag
         */
        public void setWriteWeakEtag(boolean writeWeakEtag) {
            this.writeWeakETag = writeWeakEtag;
        }
    }

    /**
     * XSS 跨站脚本安全清洗属性配置
     */
    @Getter
    @Setter
    public static class XssProperties {

        /**
         * 是否启用 XSS 跨站脚本安全清洗（默认 false，按需开启）
         */
        private boolean enabled = false;

        /**
         * XSS 安全清洗模式（默认 ESCAPE 转义 HTML 实体；可选 STRIP 剔除标签）
         */
        private XssMode mode = XssMode.ESCAPE;

        /**
         * XSS 清洗排除路径白名单列表（Ant 风格匹配，如 /api/admin/announcement/**）
         */
        private List<String> excludeUrls = new ArrayList<>();

        /**
         * 是否对 HTTP 请求头执行 XSS 清洗（默认 false，按需开启）
         */
        private boolean cleanHeaders = false;

        /**
         * 请求头 XSS 清洗排除白名单列表（大小写不敏感匹配，默认排除常见鉴权、媒体类型、签名及传输层加密标头）
         */
        private List<String> excludeHeaders = new ArrayList<>(List.of(
                "Authorization", "Cookie", "X-App-Id", "X-Signature", "Content-Type", "Accept",
                "X-Encrypt-Key", "X-Encrypt-Iv", "X-Key-Id", "X-Encrypt-Alg"
        ));
    }

    /**
     * 启动一体化就绪总览卡片属性配置
     */
    @Getter
    @Setter
    public static class ReadyCardProperties {

        /**
         * 是否启用服务完全启动就绪 ASCII 卡片输出（默认 true）
         */
        private boolean enabled = true;
    }

    /**
     * API 传输层混合加解密配置
     */
    @NestedConfigurationProperty
    private CryptoProperties crypto = new CryptoProperties();

    /**
     * API 传输层混合加解密属性配置
     */
    @Getter
    @Setter
    public static class CryptoProperties {

        /**
         * 是否启用 API 传输层请求/响应体混合加解密引擎（默认 false，按需 Opt-in 开启）
         */
        private boolean enabled = false;

        /**
         * 全局默认混合加密套件（默认 RSA_AES_GCM；可选国密 SM2_SM4_GCM）
         */
        private CryptoAlgorithm algorithm = CryptoAlgorithm.RSA_AES_GCM;

        /**
         * 全局默认出站响应加密密钥来源模式（默认 CLIENT_PUBLIC_KEY 保持客户端公钥封包；可选 REQUEST_SESSION_KEY 适配纯 Web SPA 无静态私钥回包）
         */
        private CryptoResponseKeyMode responseKeyMode = CryptoResponseKeyMode.CLIENT_PUBLIC_KEY;

        /**
         * 默认应用标识（单应用缺省配置，默认 default）
         */
        private String appId = "default";

        /**
         * 当前出站加密默认使用的活跃密钥版本标识（默认 v1，支持多版本平滑轮换）
         */
        private String activeKeyId = "v1";

        /**
         * 加密请求/响应体最大允许载荷字节上限（强类型 DataSize 防爆，默认 2MB；入站超限返回 413）
         */
        private DataSize maxBodySize = DataSize.ofMegabytes(2);

        /**
         * 是否开启 AEAD 附加认证数据 AAD 绑定（默认 false；开启后绑定 appId|keyId|algorithm 元数据防头部替换；
         * 当 {@link #aadMode} 显式设置时优先以 {@link #aadMode} 为准）
         */
        private boolean bindAad = false;

        /**
         * AEAD 附加认证数据（AAD）绑定模式（为 null 时按 {@link #bindAad} 自动推导为 NONE 或 STANDARD；
         * 可显式设为 STRICT 以定长绑定 direction|method|uri|appId|keyId|algorithm）
         */
        private CryptoAadMode aadMode;

        /**
         * 是否允许客户端通过 {@code X-Encrypt-Alg} 请求头在注解采用默认算法时覆盖全局默认加密算法（默认 false 防止算法降级）
         */
        private boolean allowClientAlgorithmOverride = false;

        /**
         * 在 {@code REQUEST_SESSION_KEY} 模式下是否基于 Core HKDF 为请求与响应派生独立方向子密钥（默认 false 兼容既有 SPA 线缆协议；
         * 开启后彻底消除跨方向密文反射面）
         */
        private boolean deriveDirectionKeys = false;

        /**
         * 多应用静态加解密密钥配置表（key 为 appId，未配置时仅对默认 appId 生效）
         */
        private Map<String, CryptoAppProperties> apps = new LinkedHashMap<>();

        /**
         * 获取实际生效的 AAD 绑定模式
         *
         * @return 生效的 {@link CryptoAadMode}
         */
        public CryptoAadMode resolveEffectiveAadMode() {
            if (this.aadMode != null) {
                return this.aadMode;
            }
            return this.bindAad ? CryptoAadMode.STANDARD : CryptoAadMode.NONE;
        }

        /**
         * 超限或解密校验失败时是否同步输出物理 HTTP 状态码（默认 false 遵守 ADR-0004 返回 HTTP 200 + 业务状态码；设为 true 时返回 HTTP 413/400/500）
         */
        private boolean useHttpStatus = false;

        /**
         * 通用服务端解密私钥（RSA PKCS#8 或 SM2 Hex/Base64/PEM）
         */
        private String serverPrivateKey;

        /**
         * 通用服务端加密公钥（供服务端自检或示例加密辅助使用，非运行时强制）
         */
        private String serverPublicKey;

        /**
         * 通用客户端加密公钥（RSA X.509 或 SM2 Hex/Base64/PEM，用于服务端出站响应加密封装会话密钥）
         */
        private String clientPublicKey;

        /**
         * RSA 算法专属服务端私钥（多算法共存优先使用，未配时回退 serverPrivateKey）
         */
        private String rsaServerPrivateKey;

        /**
         * RSA 算法专属服务端公钥（供示例/客户端辅助封装使用，未配时回退 serverPublicKey）
         */
        private String rsaServerPublicKey;

        /**
         * RSA 算法专属客户端公钥（出站响应加密优先使用，未配时回退 clientPublicKey）
         */
        private String rsaClientPublicKey;

        /**
         * 国密 SM2 算法专属服务端私钥（多算法共存优先使用，未配时回退 serverPrivateKey）
         */
        private String sm2ServerPrivateKey;

        /**
         * 国密 SM2 算法专属服务端公钥（供示例/客户端辅助封装使用，未配时回退 serverPublicKey）
         */
        private String sm2ServerPublicKey;

        /**
         * 国密 SM2 算法专属客户端公钥（出站响应加密优先使用，未配时回退 clientPublicKey）
         */
        private String sm2ClientPublicKey;

        /**
         * 多版本密钥轮换配置表（keyId -> 对应版本密钥配置，支持历史版本并行解密与下线停用）
         */
        private Map<String, CryptoKeyVersionProperties> keys = new LinkedHashMap<>();

        /**
         * 应用标识请求头名称（默认 X-App-Id）
         */
        private String headerAppId = "X-App-Id";

        /**
         * 封装会话密钥请求/响应头名称（默认 X-Encrypt-Key）
         */
        private String headerEncryptKey = "X-Encrypt-Key";

        /**
         * 随机 GCM IV 请求/响应头名称（默认 X-Encrypt-Iv）
         */
        private String headerEncryptIv = "X-Encrypt-Iv";

        /**
         * 密钥轮换版本标识请求/响应头名称（默认 X-Key-Id）
         */
        private String headerKeyId = "X-Key-Id";

        /**
         * 加密算法套件标识请求/响应头名称（默认 X-Encrypt-Alg）
         */
        private String headerEncryptAlg = "X-Encrypt-Alg";
    }

    /**
     * 多版本加解密密钥条目配置
     */
    @Getter
    @Setter
    public static class CryptoKeyVersionProperties {

        /**
         * 当前密钥版本是否启用（设为 false 表示已过期/吊销，入站携带该 keyId 将被拒绝）
         */
        private boolean enabled = true;

        /**
         * 通用服务端解密私钥
         */
        private String serverPrivateKey;

        /**
         * 通用服务端加密公钥
         */
        private String serverPublicKey;

        /**
         * 通用客户端加密公钥
         */
        private String clientPublicKey;

        /**
         * RSA 专属服务端解密私钥
         */
        private String rsaServerPrivateKey;

        /**
         * RSA 专属服务端加密公钥
         */
        private String rsaServerPublicKey;

        /**
         * RSA 专属客户端加密公钥
         */
        private String rsaClientPublicKey;

        /**
         * SM2 专属服务端解密私钥
         */
        private String sm2ServerPrivateKey;

        /**
         * SM2 专属服务端加密公钥
         */
        private String sm2ServerPublicKey;

        /**
         * SM2 专属客户端加密公钥
         */
        private String sm2ClientPublicKey;
    }

    /**
     * 静态多应用传输加密密钥配置条目
     */
    @Getter
    @Setter
    public static class CryptoAppProperties extends CryptoKeyVersionProperties {

        /**
         * 该应用出站加密默认使用的活跃密钥版本标识（为空时回退全局 activeKeyId）
         */
        private String activeKeyId;

        /**
         * 该应用专属多版本密钥轮换表
         */
        private Map<String, CryptoKeyVersionProperties> keys = new LinkedHashMap<>();
    }

    /**
     * 生产环境安全防呆自检属性配置
     */
    @Getter
    @Setter
    public static class SanityCheckProperties {

        /**
         * 是否启用生产环境高危配置安全防呆自检（默认 true）
         */
        private boolean enabled = true;

        /**
         * 检测到严重生产高危项时是否直接抛出异常阻断启动（默认 false 仅输出高危 WARN/ERROR 告警）
         */
        private boolean failOnCritical = false;

        /**
         * 额外自定义视作生产环境的 Spring Profile 名称列表（与内置 prod/production/prod-* 合并）
         */
        private List<String> productionProfiles = new ArrayList<>();
    }

    @Override
    public boolean supports(Class<?> clazz) {
        return WebProperties.class.isAssignableFrom(clazz);
    }

    @Override
    public void validate(Object target, Errors errors) {
        WebProperties props = (WebProperties) target;
        validateCidrRules(props.trustedProxies, "trustedProxies", errors);
        validateTrace(props.trace, errors);
        validateCors(props.cors, errors);
        validateSign(props.sign, errors);
        validateBodyCache(props.bodyCache, errors);
        validatePayloadLog(props.payloadLog, errors);
        validateOperateLog(props.operateLog, errors);
        validateLog(props.log, errors);
        validateShutdown(props.shutdown, errors);
        validateSlowRequest(props.slowRequest, errors);
        validateSecurityHeaders(props.securityHeaders, errors);
        validateCrypto(props.crypto, errors);
    }

    private void validateTrace(TraceProperties trace, Errors errors) {
        if (trace == null) {
            return;
        }
        if (trace.getMaxLength() < 1) {
            errors.rejectValue("trace.maxLength", "min.invalid", "trace.maxLength 必须大于等于 1");
        }
        rejectIfContainsCrlf(trace.getHeader(), "trace.header", errors);
    }

    private void validateCors(CorsProperties cors, Errors errors) {
        if (cors == null) {
            return;
        }
        if (cors.getMaxAge() != null && cors.getMaxAge().isNegative()) {
            errors.rejectValue("cors.maxAge", "negative.invalid", "cors.maxAge 不能为负数");
        }
        if (cors.isEnabled() && Boolean.TRUE.equals(cors.getAllowCredentials()) && cors.getAllowedOrigins() != null) {
            for (String origin : cors.getAllowedOrigins()) {
                if (origin == null) {
                    continue;
                }
                String trimmed = origin.trim();
                if ("*".equals(trimmed) || "null".equalsIgnoreCase(trimmed)) {
                    errors.rejectValue("cors.allowedOrigins", "cors.credentials.wildcard",
                            "开启 cors.allow-credentials=true 时严禁在 cors.allowed-origins 中配置 '*' 或 'null'");
                    break;
                }
            }
        }
        if (cors.isEnabled() && cors.getAllowedCustomSchemes() != null) {
            List<String> schemes = cors.getAllowedCustomSchemes();
            for (int i = 0; i < schemes.size(); i++) {
                String rawScheme = schemes.get(i);
                if (rawScheme == null || rawScheme.isBlank()) {
                    errors.rejectValue("cors.allowedCustomSchemes", "cors.customScheme.blank",
                            "cors.allowed-custom-schemes[" + i + "] 不能为空白");
                    continue;
                }
                String trimmed = rawScheme.trim();
                if (!DefaultCorsOriginProvider.isValidSchemeSyntax(trimmed)) {
                    errors.rejectValue("cors.allowedCustomSchemes", "cors.customScheme.invalid",
                            "cors.allowed-custom-schemes[" + i + "] 协议名格式非法（仅支持符合 RFC 3986 的纯协议名，如 tauri）: " + rawScheme);
                    continue;
                }
                if (DefaultCorsOriginProvider.isBlockedCustomScheme(trimmed)) {
                    errors.rejectValue("cors.allowedCustomSchemes", "cors.customScheme.blocked",
                            "cors.allowed-custom-schemes[" + i + "] 命中永久禁止的危险协议黑名单: " + rawScheme);
                }
            }
        }
    }

    private void validateSign(SignProperties sign, Errors errors) {
        if (sign == null) {
            return;
        }
        if (sign.getExpire() != null && (sign.getExpire().isNegative() || sign.getExpire().isZero())) {
            errors.rejectValue("sign.expire", "positive.invalid", "sign.expire 必须大于 0");
        }
        if (sign.getFutureSkew() != null && sign.getFutureSkew().isNegative()) {
            errors.rejectValue("sign.futureSkew", "negative.invalid", "sign.futureSkew 不能为负数");
        }
        validateBodySize(sign.getMaxBodySize(), "sign.maxBodySize", errors);
        rejectIfContainsCrlf(sign.getHeaderAppId(), "sign.headerAppId", errors);
        rejectIfContainsCrlf(sign.getHeaderTimestamp(), "sign.headerTimestamp", errors);
        rejectIfContainsCrlf(sign.getHeaderNonce(), "sign.headerNonce", errors);
        rejectIfContainsCrlf(sign.getHeaderSignature(), "sign.headerSignature", errors);
        if (sign.getApps() != null && !sign.getApps().isEmpty()) {
            for (Map.Entry<String, SignAppProperties> entry : sign.getApps().entrySet()) {
                SignAppProperties app = entry.getValue();
                if (app != null) {
                    validateCidrRules(app.getAllowedIps(), "sign.apps",
                            "sign.apps[" + entry.getKey() + "].allowedIps", errors);
                }
            }
        }
    }

    private void validateBodyCache(BodyCacheProperties bodyCache, Errors errors) {
        if (bodyCache == null) {
            return;
        }
        validateBodySize(bodyCache.getMaxBodySize(), "bodyCache.maxBodySize", errors);
    }

    private void validatePayloadLog(PayloadLogProperties payloadLog, Errors errors) {
        if (payloadLog == null) {
            return;
        }
        DataSize maxPayload = payloadLog.getMaxPayloadSize();
        if (maxPayload != null && (maxPayload.isNegative() || maxPayload.toBytes() > MAX_SAFE_BODY_CACHE_BYTES)) {
            errors.rejectValue("payloadLog.maxPayloadSize", "range.invalid",
                    "payloadLog.maxPayloadSize 必须在 [0, 128MB] 范围内");
        }
    }

    private void validateOperateLog(OperateLogProperties operateLog, Errors errors) {
        if (operateLog == null) {
            return;
        }
        if (operateLog.getMaxParamLength() < 0) {
            errors.rejectValue("operateLog.maxParamLength", "negative.invalid", "operateLog.maxParamLength 不能为负数");
        }
        if (operateLog.getMaxResultLength() < 0) {
            errors.rejectValue("operateLog.maxResultLength", "negative.invalid", "operateLog.maxResultLength 不能为负数");
        }
        if (operateLog.getMaxErrorMsgLength() < 0) {
            errors.rejectValue("operateLog.maxErrorMsgLength", "negative.invalid", "operateLog.maxErrorMsgLength 不能为负数");
        }
    }

    private void validateLog(LogProperties logProps, Errors errors) {
        if (logProps == null) {
            return;
        }
        if (logProps.getMaxParamLength() < 0) {
            errors.rejectValue("log.maxParamLength", "negative.invalid", "log.maxParamLength 不能为负数");
        }
        if (logProps.getMaxResultLength() < 0) {
            errors.rejectValue("log.maxResultLength", "negative.invalid", "log.maxResultLength 不能为负数");
        }
    }

    private void validateShutdown(GracefulShutdownProperties shutdown, Errors errors) {
        if (shutdown == null) {
            return;
        }
        if (shutdown.getDrainTimeout() != null && shutdown.getDrainTimeout().isNegative()) {
            errors.rejectValue("shutdown.drainTimeout", "negative.invalid", "shutdown.drainTimeout 不能为负数");
        }
        if (shutdown.getQuietPeriod() != null && shutdown.getQuietPeriod().isNegative()) {
            errors.rejectValue("shutdown.quietPeriod", "negative.invalid", "shutdown.quietPeriod 不能为负数");
        }
        if (shutdown.getPollInterval() != null && shutdown.getPollInterval().isNegative()) {
            errors.rejectValue("shutdown.pollInterval", "negative.invalid", "shutdown.pollInterval 不能为负数");
        }
        validateCidrRules(shutdown.getAllowedIps(), "shutdown.allowedIps", errors);
    }

    private void validateSlowRequest(SlowRequestProperties slowRequest, Errors errors) {
        if (slowRequest == null) {
            return;
        }
        if (slowRequest.getThreshold() != null && slowRequest.getThreshold().isNegative()) {
            errors.rejectValue("slowRequest.threshold", "negative.invalid", "slowRequest.threshold 不能为负数");
        }
    }

    private void validateSecurityHeaders(SecurityHeadersProperties headers, Errors errors) {
        if (headers == null) {
            return;
        }
        rejectIfContainsCrlf(headers.getFrameOptions(), "securityHeaders.frameOptions", errors);
        rejectIfContainsCrlf(headers.getXssProtection(), "securityHeaders.xssProtection", errors);
        rejectIfContainsCrlf(headers.getReferrerPolicy(), "securityHeaders.referrerPolicy", errors);
        rejectIfContainsCrlf(headers.getContentSecurityPolicy(), "securityHeaders.contentSecurityPolicy", errors);
        rejectIfContainsCrlf(headers.getPermissionsPolicy(), "securityHeaders.permissionsPolicy", errors);
        rejectIfContainsCrlf(headers.getStrictTransportSecurity(), "securityHeaders.strictTransportSecurity", errors);
        rejectIfContainsCrlf(headers.getCrossOriginOpenerPolicy(), "securityHeaders.crossOriginOpenerPolicy", errors);
        rejectIfContainsCrlf(headers.getCrossOriginResourcePolicy(), "securityHeaders.crossOriginResourcePolicy", errors);
        rejectIfContainsCrlf(headers.getCrossOriginEmbedderPolicy(), "securityHeaders.crossOriginEmbedderPolicy", errors);
    }

    private void validateCrypto(CryptoProperties crypto, Errors errors) {
        if (crypto == null) {
            return;
        }
        validateBodySize(crypto.getMaxBodySize(), "crypto.maxBodySize", errors);
        rejectIfContainsCrlf(crypto.getHeaderAppId(), "crypto.headerAppId", errors);
        rejectIfContainsCrlf(crypto.getHeaderEncryptKey(), "crypto.headerEncryptKey", errors);
        rejectIfContainsCrlf(crypto.getHeaderEncryptIv(), "crypto.headerEncryptIv", errors);
        rejectIfContainsCrlf(crypto.getHeaderKeyId(), "crypto.headerKeyId", errors);
        rejectIfContainsCrlf(crypto.getHeaderEncryptAlg(), "crypto.headerEncryptAlg", errors);
    }

    private void validateBodySize(DataSize size, String field, Errors errors) {
        if (size == null) {
            return;
        }
        long bytes = size.toBytes();
        if (bytes <= 0L || bytes > MAX_SAFE_BODY_CACHE_BYTES) {
            errors.rejectValue(field, "range.invalid", field + " 必须在 (0, 128MB] 范围内");
        }
    }

    private void rejectIfContainsCrlf(String value, String field, Errors errors) {
        if (value == null) {
            return;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0') {
                errors.rejectValue(field, "crlf.invalid", field + " 不允许包含控制字符或换行符 (CRLF)");
                return;
            }
        }
    }

    private void validateCidrRules(List<String> rules, String fieldPath, Errors errors) {
        validateCidrRules(rules, fieldPath, fieldPath, errors);
    }

    private void validateCidrRules(List<String> rules, String fieldPath, String displayLabel, Errors errors) {
        if (rules == null || rules.isEmpty()) {
            return;
        }
        for (int i = 0; i < rules.size(); i++) {
            String raw = rules.get(i);
            if (raw == null || raw.isBlank()) {
                errors.rejectValue(fieldPath, "invalid.cidr.blank",
                        "IP/CIDR 规则列表 " + displayLabel + "[" + i + "] 不能为空白");
                continue;
            }
            if (!IpAccessControlProperties.isValidIpOrCidr(raw.trim())) {
                errors.rejectValue(fieldPath, "invalid.cidr.format",
                        "IP/CIDR 规则格式非法: " + displayLabel + "[" + i + "]=" + raw);
            }
        }
    }
}


