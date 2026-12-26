package io.github.atengk.boot.excel.converter;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.FileUtil;
import io.github.atengk.boot.core.util.NetUtil;
import io.github.atengk.boot.core.util.VersionUtil;
import io.github.atengk.boot.excel.annotation.ExcelDict;
import io.github.atengk.boot.excel.annotation.ExcelEnum;
import io.github.atengk.boot.excel.annotation.ExcelImage;
import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.github.atengk.boot.excel.properties.ExcelSecurityProperties;
import io.github.atengk.boot.excel.util.ExcelSecurityUtil;
import io.github.atengk.boot.excel.util.ExcelUtil;
import org.apache.fesod.sheet.converters.Converter;
import org.apache.fesod.sheet.enums.CellDataTypeEnum;
import org.apache.fesod.sheet.metadata.GlobalConfiguration;
import org.apache.fesod.sheet.metadata.data.WriteCellData;
import org.apache.fesod.sheet.metadata.property.ExcelContentProperty;
import org.apache.fesod.sheet.util.FileTypeUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.unit.DataSize;

import javax.net.ssl.HandshakeCompletedListener;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 智能多媒体图片转换器
 * <p>
 * 专为业务实体中广泛使用的 {@code String} 类型图片字段打造，零配置自动识别并分发：
 * <ul>
 *     <li>网络 HTTP/HTTPS 图片 URL：依托 Core {@link NetUtil#isInternalOrReservedAddress} 全面阻断内网/回环/云元数据/IPv4-mapped IPv6/NAT64/6to4，
 *     并在连接期固定已校验的 {@link InetAddress}（HTTPS 保留原生 TLS SNI 与证书主机名校验）根治 DNS Rebinding TOCTOU，
 *     强制 {@link Proxy#NO_PROXY}、可选域名白名单、响应图片魔数验证与单图字节上限有界读取；</li>
 *     <li>Base64 数据流（{@code data:image/...;base64,...} 与纯 Base64，优先于本地路径判定，不受禁止本地文件策略误伤）；</li>
 *     <li>本地受控文件路径（借助 {@link FileUtil} 归一化清洗路径，阻断 {@code ..} 穿越与系统敏感目录，并按需强制基目录隔离）。</li>
 * </ul>
 * 仅对标注了 {@link ExcelImage} 的字段生效；未标注该注解的常规文本字段毫秒级快速直通，杜绝误转换与性能损耗。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
public class SmartImageConverter implements Converter<String> {

    private static final Logger log = LoggerFactory.getLogger(SmartImageConverter.class);

    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(10);
    private static final int DEFAULT_MAX_IMAGE_BYTES = 10 * 1024 * 1024;
    private static final int MAX_REDIRECT_HOPS = 3;
    private static final Pattern URI_SCHEME_PATTERN = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]{1,}:.*");
    private static final Pattern WINDOWS_SENSITIVE_SYSTEM_PATTERN = Pattern.compile("^[a-z]:/windows(/|$)");
    private static final String[] POSIX_SENSITIVE_PREFIXES = {
            "/etc", "/proc", "/sys", "/dev", "/boot", "/root", "/bin", "/sbin", "/usr/bin", "/usr/sbin", "/var/run", "/private/etc"
    };
    private static final String DEFAULT_USER_AGENT;

    static {
        String version = VersionUtil.getVersion(SmartImageConverter.class, "io.github.atengk", "ateng-boot-excel");
        if (version != null) {
            DEFAULT_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) ateng-boot-excel/" + version;
        } else {
            DEFAULT_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) ateng-boot-excel";
        }
    }

    @Override
    public Class<?> supportJavaTypeKey() {
        return String.class;
    }

    @Override
    public CellDataTypeEnum supportExcelTypeKey() {
        return null;
    }

    @Override
    public WriteCellData<?> convertToExcelData(String value, ExcelContentProperty contentProperty, GlobalConfiguration globalConfiguration) {
        if (value == null) {
            return new WriteCellData<>(CellDataTypeEnum.EMPTY);
        }

        // 仅对显式标注 @ExcelImage 的字段进行图片流解析；未标注的字段兼顾 @ExcelEnum / @ExcelDict 自动委托，其余常规文本直通
        ExcelImage imgAnn = null;
        if (contentProperty != null && contentProperty.getField() != null) {
            var field = contentProperty.getField();
            imgAnn = field.getAnnotation(ExcelImage.class);
            if (imgAnn == null && !isExplicitlyConfigured(contentProperty)) {
                if (field.isAnnotationPresent(ExcelEnum.class)) {
                    return new ExcelEnumConverter().convertToExcelData(value, contentProperty, globalConfiguration);
                }
                if (field.isAnnotationPresent(ExcelDict.class)) {
                    return new ExcelDictConverter().convertToExcelData(value, contentProperty, globalConfiguration);
                }
                return new WriteCellData<>(value);
            }
        }

        ExcelSecurityProperties security = resolveSecurityProperties();
        try {
            int connectTimeout = resolveEffectiveTimeout(
                    imgAnn != null ? imgAnn.connectTimeout() : (int) DEFAULT_CONNECT_TIMEOUT.toMillis(),
                    security.getImageConnectTimeout(),
                    DEFAULT_CONNECT_TIMEOUT
            );
            int readTimeout = resolveEffectiveTimeout(
                    imgAnn != null ? imgAnn.readTimeout() : (int) DEFAULT_READ_TIMEOUT.toMillis(),
                    security.getImageReadTimeout(),
                    DEFAULT_READ_TIMEOUT
            );
            int maxImageBytes = resolveMaxImageBytes(security.getMaxImageSize());

            byte[] imageBytes = resolveImageBytes(value, connectTimeout, readTimeout, maxImageBytes, security);
            if (imageBytes != null && imageBytes.length > 0) {
                if (security.isImageVerifyMagicBytes() && !isValidImageMagic(imageBytes)) {
                    throw new IllegalArgumentException("图片字节流未通过合法图片文件头魔数校验");
                }
                return new WriteCellData<>(imageBytes);
            }
        } catch (SecurityException se) {
            ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("ssrf");
            if (security.isFailOnImageError()) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(),
                        "图片加载被安全策略阻断: " + se.getMessage(), se);
            }
            log.warn("SmartImageConverter 图片安全拦截，降级为安全转义文本: {}", se.getMessage());
        } catch (Exception e) {
            if (security.isFailOnImageError()) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(),
                        "图片加载失败: " + e.getMessage(), e);
            }
            log.warn("SmartImageConverter 解析图片数据失败，降级为安全字面量输出: {}", e.getMessage());
        }

        String safeFallback = security.isFormulaProtection()
                ? ExcelSecurityUtil.escapeFormulaLeading(value, security.isFormulaProtectionPipeChar())
                : value;
        return new WriteCellData<>(safeFallback);
    }

    private boolean isExplicitlyConfigured(ExcelContentProperty contentProperty) {
        return contentProperty != null && contentProperty.getConverter() instanceof SmartImageConverter;
    }

    private static ExcelSecurityProperties resolveSecurityProperties() {
        ExcelSecurityProperties security = ExcelUtil.getSecurityProperties();
        return (security != null) ? security : new ExcelSecurityProperties();
    }

    private static int resolveEffectiveTimeout(int annotationTimeout, Duration configuredTimeout, Duration baselineDefault) {
        int baselineMs = (int) Math.min(Integer.MAX_VALUE, baselineDefault.toMillis());
        int configuredMs = (configuredTimeout != null && !configuredTimeout.isNegative() && !configuredTimeout.isZero())
                ? (int) Math.min(Integer.MAX_VALUE, configuredTimeout.toMillis())
                : baselineMs;
        if (annotationTimeout > 0 && annotationTimeout != baselineMs) {
            return (configuredMs != baselineMs) ? Math.min(annotationTimeout, configuredMs) : annotationTimeout;
        }
        return configuredMs;
    }

    private static int resolveMaxImageBytes(DataSize maxImageSize) {
        if (maxImageSize == null) {
            return DEFAULT_MAX_IMAGE_BYTES;
        }
        long bytes = maxImageSize.toBytes();
        if (bytes <= 0) {
            throw new IllegalArgumentException("maxImageSize 必须大于 0");
        }
        return (int) Math.min(Integer.MAX_VALUE, bytes);
    }

    private byte[] resolveImageBytes(String str,
                                     int connectTimeout,
                                     int readTimeout,
                                     int maxBytes,
                                     ExcelSecurityProperties security) throws Exception {
        String trimmed = str.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.contains("\0")) {
            throw new IllegalArgumentException("图片数据源包含非法空字符");
        }

        // 1. 带前缀的 Base64 图片数据 (data:image/png;base64,xxxx)
        if (trimmed.startsWith("data:image/") && trimmed.contains("base64,")) {
            String base64Part = trimmed.substring(trimmed.indexOf("base64,") + 7).trim();
            return decodeBoundedBase64(base64Part, maxBytes);
        }

        // 2. 带有 URI Scheme 的地址（严格放行 HTTP/HTTPS，拦截 file://、ftp://、gopher:// 等非 HTTP(S) 协议）
        if (URI_SCHEME_PATTERN.matcher(trimmed).matches()) {
            URI uri = URI.create(trimmed);
            InetAddress pinnedAddress = validateAndResolveRemoteUri(uri, security);
            return downloadHttpImageSafely(uri, pinnedAddress, connectTimeout, readTimeout, maxBytes, security);
        }

        // 3. 优先识别纯 Base64（避免 allowLocalImageFile=false 时误将纯 Base64 拦截为本地路径）
        if (looksLikePureBase64(trimmed)) {
            byte[] decoded = tryDecodePureBase64(trimmed, maxBytes);
            if (decoded != null) {
                return decoded;
            }
        }

        // 4. 受控本地文件路径加载
        Path localPath = resolveSafeLocalImagePath(trimmed, security);
        if (localPath != null && Files.exists(localPath) && Files.isRegularFile(localPath)) {
            long fileSize = Files.size(localPath);
            if (fileSize > maxBytes) {
                throw new IllegalArgumentException("本地图片文件大小超出安全限制 (" + maxBytes + " bytes): " + fileSize);
            }
            try (InputStream in = Files.newInputStream(localPath)) {
                return FileUtil.readNBytesSafe(in, maxBytes);
            }
        }

        return null;
    }

    private static boolean looksLikePureBase64(String candidate) {
        if (candidate.length() < 64) {
            return false;
        }
        // 路径含盘符冒号、反斜杠或空格时优先视为文件路径而非 Base64
        if (candidate.contains(" ") || candidate.contains("\n") || candidate.contains("\r")
                || candidate.contains("\\") || candidate.contains(":")) {
            return false;
        }
        // 不以 POSIX 绝对路径 '/' 开头（Base64 字符集含 '/'，但标准 PNG/JPEG/GIF/BMP/WebP Base64 首字符均不为 '/'）
        return candidate.charAt(0) != '/';
    }

    private static byte[] tryDecodePureBase64(String candidate, int maxBytes) {
        try {
            byte[] decoded = decodeBoundedBase64(candidate, maxBytes);
            return isValidImageMagic(decoded) ? decoded : null;
        } catch (IllegalArgumentException ex) {
            // 若是超限错误需向上抛出，否则仅视为非 Base64 文本回退本地路径探测
            if (ex.getMessage() != null && ex.getMessage().contains("超出允许上限")) {
                throw ex;
            }
            return null;
        }
    }

    private static byte[] decodeBoundedBase64(String base64, int maxBytes) {
        long estimatedMaxDecoded = ((long) base64.length() * 3L) / 4L;
        if (estimatedMaxDecoded > (long) maxBytes + 4L) {
            throw new IllegalArgumentException("Base64 图片体积超出允许上限: " + maxBytes + " bytes");
        }
        byte[] decoded = Base64.getDecoder().decode(base64);
        if (decoded.length > maxBytes) {
            throw new IllegalArgumentException("Base64 图片解码后超出允许上限 (" + maxBytes + " bytes): " + decoded.length);
        }
        return decoded;
    }

    /**
     * 校验字节数组是否匹配受支持图片格式魔数（PNG / JPEG / GIF / BMP / WebP / EMF / WMF / DIB）
     */
    static boolean isValidImageMagic(byte[] bytes) {
        if (bytes == null || bytes.length < 4) {
            return false;
        }
        if (FileTypeUtils.getImageType(bytes) != null) {
            return true;
        }
        int b0 = bytes[0] & 0xFF;
        int b1 = bytes[1] & 0xFF;
        int b2 = bytes[2] & 0xFF;
        int b3 = bytes[3] & 0xFF;
        // GIF87a / GIF89a
        if (b0 == 'G' && b1 == 'I' && b2 == 'F' && b3 == '8') {
            return true;
        }
        // BMP ("BM")
        if (b0 == 'B' && b1 == 'M') {
            return true;
        }
        // WebP ("RIFF....WEBP")
        if (bytes.length >= 12
                && b0 == 'R' && b1 == 'I' && b2 == 'F' && b3 == 'F'
                && (bytes[8] & 0xFF) == 'W' && (bytes[9] & 0xFF) == 'E'
                && (bytes[10] & 0xFF) == 'B' && (bytes[11] & 0xFF) == 'P') {
            return true;
        }
        return false;
    }

    private static Path resolveSafeLocalImagePath(String rawPath, ExcelSecurityProperties security) throws IOException {
        if (!security.isAllowLocalImageFile()) {
            throw new SecurityException("安全策略已禁止加载本地文件系统图片");
        }
        if (ExcelSecurityUtil.hasTraversalSegment(rawPath)) {
            throw new SecurityException("检测到本地图片路径穿越风险 (..): " + rawPath);
        }

        String cleaned = FileUtil.cleanPath(rawPath);
        if (cleaned.isEmpty()) {
            return null;
        }

        String allowedBaseDir = security.getAllowedImageBaseDir();
        Path resolved;
        if (allowedBaseDir != null && !allowedBaseDir.isBlank()) {
            String cleanedBase = FileUtil.cleanPath(allowedBaseDir);
            Path baseDirPath = Paths.get(cleanedBase).toAbsolutePath().normalize();
            try {
                resolved = ExcelSecurityUtil.resolveContainedPath(baseDirPath, rawPath);
            } catch (io.github.atengk.boot.excel.exception.ExcelValidationException ex) {
                throw new SecurityException(ex.getMessage(), ex);
            }
            if (Files.exists(resolved) && Files.exists(baseDirPath)) {
                Path realResolved = resolved.toRealPath();
                Path realBase = baseDirPath.toRealPath();
                if (!realResolved.startsWith(realBase)) {
                    throw new SecurityException("本地图片真实路径超出允许的基目录范围: " + rawPath);
                }
            }
        } else {
            resolved = Paths.get(cleaned).toAbsolutePath().normalize();
        }

        if (isSensitiveSystemPath(cleaned, resolved)) {
            throw new SecurityException("禁止访问系统敏感目录图片路径: " + rawPath);
        }
        return resolved;
    }

    private static boolean isSensitiveSystemPath(String cleanedPath, Path resolvedPath) {
        String cleanedLower = cleanedPath.replace('\\', '/').toLowerCase(Locale.ROOT);
        String absLower = resolvedPath.toAbsolutePath().normalize().toString().replace('\\', '/').toLowerCase(Locale.ROOT);

        for (String prefix : POSIX_SENSITIVE_PREFIXES) {
            if (cleanedLower.equals(prefix) || cleanedLower.startsWith(prefix + "/")
                    || absLower.equals(prefix) || absLower.startsWith(prefix + "/")) {
                return true;
            }
        }

        if (WINDOWS_SENSITIVE_SYSTEM_PATTERN.matcher(cleanedLower).find()
                || WINDOWS_SENSITIVE_SYSTEM_PATTERN.matcher(absLower).find()) {
            String tmpDir = System.getProperty("java.io.tmpdir");
            if (tmpDir != null && !tmpDir.isBlank()) {
                String normalizedTmp = Paths.get(tmpDir).toAbsolutePath().normalize().toString().replace('\\', '/').toLowerCase(Locale.ROOT);
                if (!WINDOWS_SENSITIVE_SYSTEM_PATTERN.matcher(normalizedTmp).find() || !absLower.startsWith(normalizedTmp)) {
                    return true;
                }
            } else {
                return true;
            }
        }
        return false;
    }

    /**
     * 校验远程图片 URI 协议、凭据信息、域名白名单与 SSRF 地址段，并返回已核验的固定目标 {@link InetAddress}
     */
    private static InetAddress validateAndResolveRemoteUri(URI uri, ExcelSecurityProperties security) throws IOException {
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw new SecurityException("仅允许 HTTP/HTTPS 协议图片 URL，已拦截非法协议: " + scheme);
        }
        if (uri.getRawUserInfo() != null && !uri.getRawUserInfo().isEmpty()) {
            throw new SecurityException("禁止在图片 URL 中携带 userInfo 凭据信息");
        }

        String rawHost = uri.getHost();
        if (rawHost == null || rawHost.isBlank()) {
            throw new SecurityException("无效的图片 URL 主机名: " + uri);
        }

        String cleanHost = unwrapIpv6Host(rawHost).toLowerCase(Locale.ROOT);
        while (cleanHost.endsWith(".")) {
            cleanHost = cleanHost.substring(0, cleanHost.length() - 1);
        }

        // 1. 显式域名白名单校验（若配置非空）
        List<String> allowedDomains = security.getAllowedImageDomains();
        if (allowedDomains != null && !allowedDomains.isEmpty() && !matchesAllowedDomain(cleanHost, allowedDomains)) {
            throw new SecurityException("图片 URL 主机名不在允许的白名单域名列表中: " + rawHost);
        }

        // 2. 阻断已知本地/云元数据域名（提前拦截避免不必要 DNS 解析）
        if (security.isBlockInternalImageUrls()) {
            if ("localhost".equals(cleanHost)
                    || "ip6-localhost".equals(cleanHost)
                    || "ip6-loopback".equals(cleanHost)
                    || "metadata.google.internal".equals(cleanHost)
                    || "metadata".equals(cleanHost)
                    || cleanHost.endsWith(".localhost")
                    || cleanHost.endsWith(".local")
                    || cleanHost.endsWith(".internal")
                    || cleanHost.endsWith(".arpa")) {
                throw new SecurityException("SSRF 防护已拦截环回/本地/云元数据域名: " + rawHost);
            }
            // 字面量 IP 预检（覆盖八进制/十六进制/十进制整型/IPv4-mapped IPv6 等所有变形）
            if (isIpLiteralCandidate(cleanHost) && NetUtil.isInternalOrReservedAddress(cleanHost)) {
                throw new SecurityException("SSRF 防护已拦截内网或保留 IP 字面量: " + rawHost);
            }
        }

        // 3. 单次 DNS 解析并校验全部解析出的地址，返回首条通过校验的 InetAddress 供后续固定连接（消除 DNS Rebinding TOCTOU）
        InetAddress[] addresses = InetAddress.getAllByName(cleanHost);
        if (addresses.length == 0) {
            throw new SecurityException("无法解析图片主机地址: " + rawHost);
        }
        if (security.isBlockInternalImageUrls()) {
            for (InetAddress addr : addresses) {
                if (NetUtil.isInternalOrReservedAddress(addr)) {
                    throw new SecurityException("SSRF 防护已拦截内网、环回或保留 IP 地址: " + addr.getHostAddress());
                }
            }
        }
        return addresses[0];
    }

    private static boolean matchesAllowedDomain(String host, List<String> allowedDomains) {
        for (String rule : allowedDomains) {
            if (rule == null || rule.isBlank()) {
                continue;
            }
            String normalized = unwrapIpv6Host(rule.trim()).toLowerCase(Locale.ROOT);
            while (normalized.endsWith(".")) {
                normalized = normalized.substring(0, normalized.length() - 1);
            }
            if (normalized.startsWith("*.")) {
                String suffix = normalized.substring(1); // ".example.com"
                if (host.endsWith(suffix) && host.length() > suffix.length()) {
                    return true;
                }
            } else if (host.equals(normalized)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isIpLiteralCandidate(String host) {
        if (host.contains(":")) {
            return true;
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            boolean valid = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || c == 'x' || c == '.';
            if (!valid) {
                return false;
            }
        }
        return true;
    }

    private static String unwrapIpv6Host(String host) {
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }

    private byte[] downloadHttpImageSafely(URI initialUri,
                                           InetAddress initialPinnedAddress,
                                           int connectTimeout,
                                           int readTimeout,
                                           int maxBytes,
                                           ExcelSecurityProperties security) throws Exception {
        URI currentUri = initialUri;
        InetAddress currentPinned = initialPinnedAddress;
        Proxy proxy = security.isImageUseNoProxy() ? Proxy.NO_PROXY : null;

        for (int hop = 0; hop <= MAX_REDIRECT_HOPS; hop++) {
            HttpURLConnection conn = openPinnedConnection(currentUri, currentPinned, connectTimeout, readTimeout, proxy);
            try {
                int code = conn.getResponseCode();
                if (code == HttpURLConnection.HTTP_MOVED_PERM
                        || code == HttpURLConnection.HTTP_MOVED_TEMP
                        || code == HttpURLConnection.HTTP_SEE_OTHER
                        || code == 307
                        || code == 308) {
                    String location = conn.getHeaderField("Location");
                    if (location == null || location.isBlank()) {
                        throw new IllegalStateException("HTTP 重定向缺少 Location 头");
                    }
                    URI nextUri = currentUri.resolve(location.trim());
                    currentPinned = validateAndResolveRemoteUri(nextUri, security);
                    currentUri = nextUri;
                    continue;
                }

                if (code < 200 || code >= 300) {
                    throw new IllegalStateException("HTTP 图片下载失败，响应码: " + code);
                }

                long contentLength = conn.getContentLengthLong();
                if (contentLength > maxBytes) {
                    throw new IllegalArgumentException("远程图片 Content-Length 超出最大允许限制 (" + maxBytes + " bytes): " + contentLength);
                }

                try (InputStream in = conn.getInputStream()) {
                    return FileUtil.readNBytesSafe(in, maxBytes);
                }
            } finally {
                conn.disconnect();
            }
        }
        throw new IllegalStateException("图片 URL 重定向次数超过上限 (" + MAX_REDIRECT_HOPS + ")");
    }

    /**
     * 打开绑定至已核验 {@link InetAddress} 的 HTTP/HTTPS 连接，彻底杜绝 DNS Rebinding 二次解析
     */
    private static HttpURLConnection openPinnedConnection(URI uri,
                                                          InetAddress pinnedAddress,
                                                          int connectTimeout,
                                                          int readTimeout,
                                                          Proxy proxy) throws Exception {
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        String originalHost = unwrapIpv6Host(uri.getHost());
        int port = uri.getPort();
        int effectivePort = port > 0 ? port : ("https".equals(scheme) ? 443 : 80);

        HttpURLConnection conn;
        if ("https".equals(scheme)) {
            URL url = uri.toURL();
            conn = (HttpURLConnection) (proxy != null ? url.openConnection(proxy) : url.openConnection());
            if (conn instanceof HttpsURLConnection httpsConn) {
                SSLSocketFactory baseFactory = httpsConn.getSSLSocketFactory();
                if (baseFactory == null) {
                    baseFactory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                }
                httpsConn.setSSLSocketFactory(new PinnedAddressSslSocketFactory(
                        baseFactory,
                        pinnedAddress,
                        originalHost,
                        effectivePort,
                        connectTimeout
                ));
            }
        } else {
            String ipHost = pinnedAddress instanceof Inet6Address
                    ? "[" + pinnedAddress.getHostAddress() + "]"
                    : pinnedAddress.getHostAddress();
            String pathAndQuery = (uri.getRawPath() != null && !uri.getRawPath().isEmpty() ? uri.getRawPath() : "/")
                    + (uri.getRawQuery() != null ? "?" + uri.getRawQuery() : "");
            URL pinnedUrl = new URL("http", ipHost, effectivePort, pathAndQuery);
            conn = (HttpURLConnection) (proxy != null ? pinnedUrl.openConnection(proxy) : pinnedUrl.openConnection());
            String hostHeader = port > 0 ? originalHost + ":" + port : originalHost;
            conn.setRequestProperty("Host", hostHeader);
        }

        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(connectTimeout);
        conn.setReadTimeout(readTimeout);
        conn.setRequestProperty("User-Agent", DEFAULT_USER_AGENT);
        return conn;
    }

    /**
     * 固定底层 TCP 目标 IP 并保留原始主机名 TLS SNI 与证书主机名校验的 SSLSocketFactory
     */
    private static final class PinnedAddressSslSocketFactory extends SSLSocketFactory {

        private final SSLSocketFactory delegate;
        private final InetAddress pinnedAddress;
        private final String originalHost;
        private final int targetPort;
        private final int connectTimeoutMs;

        private PinnedAddressSslSocketFactory(SSLSocketFactory delegate,
                                              InetAddress pinnedAddress,
                                              String originalHost,
                                              int targetPort,
                                              int connectTimeoutMs) {
            this.delegate = delegate;
            this.pinnedAddress = pinnedAddress;
            this.originalHost = originalHost;
            this.targetPort = targetPort;
            this.connectTimeoutMs = connectTimeoutMs;
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket() {
            // JDK HttpsClient/NetworkClient.doConnect 先调用无参 createSocket() 再调用 connect(addr, timeout)，
            // 返回未连接的延迟绑定 SSLSocket，在 connect 阶段强制直连 pinnedAddress 并保留原始域名 SNI 与证书校验
            return new DeferredPinnedSslSocket(delegate, pinnedAddress, originalHost, targetPort, connectTimeoutMs);
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return delegate.createSocket(s, originalHost, port > 0 ? port : targetPort, autoClose);
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return createPinnedSslSocket(null, port > 0 ? port : targetPort);
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return createPinnedSslSocket(new InetSocketAddress(localHost, localPort), port > 0 ? port : targetPort);
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return createPinnedSslSocket(null, port > 0 ? port : targetPort);
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            return createPinnedSslSocket(new InetSocketAddress(localAddress, localPort), port > 0 ? port : targetPort);
        }

        private SSLSocket createPinnedSslSocket(SocketAddress localBind, int port) throws IOException {
            Socket raw = new Socket();
            try {
                if (localBind != null) {
                    raw.bind(localBind);
                }
                raw.connect(new InetSocketAddress(pinnedAddress, port), connectTimeoutMs);
                return (SSLSocket) delegate.createSocket(raw, originalHost, port, true);
            } catch (IOException | RuntimeException ex) {
                try {
                    raw.close();
                } catch (IOException ignored) {
                }
                throw ex;
            }
        }
    }

    /**
     * 延迟连接型 IP Pinning SSLSocket 代理：兼容 {@link HttpsURLConnection} 标准 {@code createSocket() -> connect()} 生命周期，
     * 拦截 {@code connect()} 彻底屏蔽二次 DNS 解析并保持原生 TLS SNI 与主机名校验
     */
    private static final class DeferredPinnedSslSocket extends SSLSocket {

        private final SSLSocketFactory delegateFactory;
        private final InetAddress pinnedAddress;
        private final String originalHost;
        private final int defaultPort;
        private final int defaultConnectTimeoutMs;

        private volatile SSLSocket realSocket;
        private volatile boolean closed;
        private SocketAddress pendingBind;
        private Integer pendingSoTimeout;
        private Boolean pendingTcpNoDelay;
        private Boolean pendingKeepAlive;
        private String[] pendingCipherSuites;
        private String[] pendingProtocols;
        private SSLParameters pendingSslParameters;
        private Boolean pendingUseClientMode;
        private Boolean pendingNeedClientAuth;
        private Boolean pendingWantClientAuth;
        private Boolean pendingEnableSessionCreation;
        private final List<HandshakeCompletedListener> pendingListeners = new ArrayList<>(2);

        private DeferredPinnedSslSocket(SSLSocketFactory delegateFactory,
                                        InetAddress pinnedAddress,
                                        String originalHost,
                                        int defaultPort,
                                        int defaultConnectTimeoutMs) {
            this.delegateFactory = delegateFactory;
            this.pinnedAddress = pinnedAddress;
            this.originalHost = originalHost;
            this.defaultPort = defaultPort;
            this.defaultConnectTimeoutMs = defaultConnectTimeoutMs;
        }

        @Override
        public void bind(SocketAddress bindpoint) throws IOException {
            SSLSocket target = this.realSocket;
            if (target != null) {
                target.bind(bindpoint);
            } else {
                this.pendingBind = bindpoint;
            }
        }

        @Override
        public void connect(SocketAddress endpoint) throws IOException {
            connect(endpoint, defaultConnectTimeoutMs);
        }

        @Override
        public void connect(SocketAddress endpoint, int timeout) throws IOException {
            if (closed) {
                throw new SocketException("Socket is closed");
            }
            if (this.realSocket != null) {
                throw new SocketException("Already connected");
            }
            int port = defaultPort;
            if (endpoint instanceof InetSocketAddress isa && isa.getPort() > 0) {
                port = isa.getPort();
            }
            int effectiveTimeout = timeout > 0 ? timeout : defaultConnectTimeoutMs;

            Socket raw = new Socket();
            try {
                if (pendingBind != null) {
                    raw.bind(pendingBind);
                }
                if (pendingSoTimeout != null) {
                    raw.setSoTimeout(pendingSoTimeout);
                }
                if (pendingTcpNoDelay != null) {
                    raw.setTcpNoDelay(pendingTcpNoDelay);
                }
                if (pendingKeepAlive != null) {
                    raw.setKeepAlive(pendingKeepAlive);
                }
                raw.connect(new InetSocketAddress(pinnedAddress, port), effectiveTimeout);
                SSLSocket layered = (SSLSocket) delegateFactory.createSocket(raw, originalHost, port, true);
                applyPendingSslSettings(layered);
                this.realSocket = layered;
            } catch (IOException | RuntimeException ex) {
                try {
                    raw.close();
                } catch (IOException ignored) {
                }
                throw ex;
            }
        }

        private void applyPendingSslSettings(SSLSocket layered) {
            if (pendingCipherSuites != null) {
                layered.setEnabledCipherSuites(pendingCipherSuites);
            }
            if (pendingProtocols != null) {
                layered.setEnabledProtocols(pendingProtocols);
            }
            if (pendingSslParameters != null) {
                layered.setSSLParameters(pendingSslParameters);
            }
            if (pendingUseClientMode != null) {
                layered.setUseClientMode(pendingUseClientMode);
            }
            if (pendingNeedClientAuth != null) {
                layered.setNeedClientAuth(pendingNeedClientAuth);
            }
            if (pendingWantClientAuth != null) {
                layered.setWantClientAuth(pendingWantClientAuth);
            }
            if (pendingEnableSessionCreation != null) {
                layered.setEnableSessionCreation(pendingEnableSessionCreation);
            }
            for (HandshakeCompletedListener listener : pendingListeners) {
                layered.addHandshakeCompletedListener(listener);
            }
            pendingListeners.clear();
        }

        private SSLSocket requireConnected() throws SocketException {
            SSLSocket target = this.realSocket;
            if (target == null) {
                throw new SocketException("Socket is not connected");
            }
            return target;
        }

        @Override
        public String[] getSupportedCipherSuites() {
            SSLSocket target = this.realSocket;
            return target != null ? target.getSupportedCipherSuites() : delegateFactory.getSupportedCipherSuites();
        }

        @Override
        public String[] getEnabledCipherSuites() {
            SSLSocket target = this.realSocket;
            if (target != null) {
                return target.getEnabledCipherSuites();
            }
            return pendingCipherSuites != null ? pendingCipherSuites.clone() : delegateFactory.getDefaultCipherSuites();
        }

        @Override
        public void setEnabledCipherSuites(String[] suites) {
            SSLSocket target = this.realSocket;
            if (target != null) {
                target.setEnabledCipherSuites(suites);
            } else {
                this.pendingCipherSuites = suites != null ? suites.clone() : null;
            }
        }

        @Override
        public String[] getSupportedProtocols() {
            SSLSocket target = this.realSocket;
            return target != null ? target.getSupportedProtocols() : new String[]{"TLSv1.3", "TLSv1.2"};
        }

        @Override
        public String[] getEnabledProtocols() {
            SSLSocket target = this.realSocket;
            if (target != null) {
                return target.getEnabledProtocols();
            }
            return pendingProtocols != null ? pendingProtocols.clone() : new String[]{"TLSv1.3", "TLSv1.2"};
        }

        @Override
        public void setEnabledProtocols(String[] protocols) {
            SSLSocket target = this.realSocket;
            if (target != null) {
                target.setEnabledProtocols(protocols);
            } else {
                this.pendingProtocols = protocols != null ? protocols.clone() : null;
            }
        }

        @Override
        public SSLSession getSession() {
            SSLSocket target = this.realSocket;
            if (target == null) {
                throw new IllegalStateException("SSL Socket 尚未建立连接");
            }
            return target.getSession();
        }

        @Override
        public SSLSession getHandshakeSession() {
            SSLSocket target = this.realSocket;
            return target != null ? target.getHandshakeSession() : null;
        }

        @Override
        public SSLParameters getSSLParameters() {
            SSLSocket target = this.realSocket;
            if (target != null) {
                return target.getSSLParameters();
            }
            return pendingSslParameters != null ? pendingSslParameters : new SSLParameters();
        }

        @Override
        public void setSSLParameters(SSLParameters params) {
            SSLSocket target = this.realSocket;
            if (target != null) {
                target.setSSLParameters(params);
            } else {
                this.pendingSslParameters = params;
            }
        }

        @Override
        public void addHandshakeCompletedListener(HandshakeCompletedListener listener) {
            SSLSocket target = this.realSocket;
            if (target != null) {
                target.addHandshakeCompletedListener(listener);
            } else if (listener != null) {
                pendingListeners.add(listener);
            }
        }

        @Override
        public void removeHandshakeCompletedListener(HandshakeCompletedListener listener) {
            SSLSocket target = this.realSocket;
            if (target != null) {
                target.removeHandshakeCompletedListener(listener);
            } else {
                pendingListeners.remove(listener);
            }
        }

        @Override
        public void startHandshake() throws IOException {
            requireConnected().startHandshake();
        }

        @Override
        public void setUseClientMode(boolean mode) {
            SSLSocket target = this.realSocket;
            if (target != null) {
                target.setUseClientMode(mode);
            } else {
                this.pendingUseClientMode = mode;
            }
        }

        @Override
        public boolean getUseClientMode() {
            SSLSocket target = this.realSocket;
            return target != null ? target.getUseClientMode() : (pendingUseClientMode == null || pendingUseClientMode);
        }

        @Override
        public void setNeedClientAuth(boolean need) {
            SSLSocket target = this.realSocket;
            if (target != null) {
                target.setNeedClientAuth(need);
            } else {
                this.pendingNeedClientAuth = need;
            }
        }

        @Override
        public boolean getNeedClientAuth() {
            SSLSocket target = this.realSocket;
            return target != null ? target.getNeedClientAuth() : Boolean.TRUE.equals(pendingNeedClientAuth);
        }

        @Override
        public void setWantClientAuth(boolean want) {
            SSLSocket target = this.realSocket;
            if (target != null) {
                target.setWantClientAuth(want);
            } else {
                this.pendingWantClientAuth = want;
            }
        }

        @Override
        public boolean getWantClientAuth() {
            SSLSocket target = this.realSocket;
            return target != null ? target.getWantClientAuth() : Boolean.TRUE.equals(pendingWantClientAuth);
        }

        @Override
        public void setEnableSessionCreation(boolean flag) {
            SSLSocket target = this.realSocket;
            if (target != null) {
                target.setEnableSessionCreation(flag);
            } else {
                this.pendingEnableSessionCreation = flag;
            }
        }

        @Override
        public boolean getEnableSessionCreation() {
            SSLSocket target = this.realSocket;
            return target != null ? target.getEnableSessionCreation() : (pendingEnableSessionCreation == null || pendingEnableSessionCreation);
        }

        @Override
        public InputStream getInputStream() throws IOException {
            return requireConnected().getInputStream();
        }

        @Override
        public OutputStream getOutputStream() throws IOException {
            return requireConnected().getOutputStream();
        }

        @Override
        public void setSoTimeout(int timeout) throws SocketException {
            SSLSocket target = this.realSocket;
            if (target != null) {
                target.setSoTimeout(timeout);
            } else {
                this.pendingSoTimeout = timeout;
            }
        }

        @Override
        public int getSoTimeout() throws SocketException {
            SSLSocket target = this.realSocket;
            return target != null ? target.getSoTimeout() : (pendingSoTimeout != null ? pendingSoTimeout : 0);
        }

        @Override
        public void setTcpNoDelay(boolean on) throws SocketException {
            SSLSocket target = this.realSocket;
            if (target != null) {
                target.setTcpNoDelay(on);
            } else {
                this.pendingTcpNoDelay = on;
            }
        }

        @Override
        public boolean getTcpNoDelay() throws SocketException {
            SSLSocket target = this.realSocket;
            return target != null ? target.getTcpNoDelay() : Boolean.TRUE.equals(pendingTcpNoDelay);
        }

        @Override
        public void setKeepAlive(boolean on) throws SocketException {
            SSLSocket target = this.realSocket;
            if (target != null) {
                target.setKeepAlive(on);
            } else {
                this.pendingKeepAlive = on;
            }
        }

        @Override
        public boolean getKeepAlive() throws SocketException {
            SSLSocket target = this.realSocket;
            return target != null ? target.getKeepAlive() : Boolean.TRUE.equals(pendingKeepAlive);
        }

        @Override
        public InetAddress getInetAddress() {
            SSLSocket target = this.realSocket;
            return target != null ? target.getInetAddress() : pinnedAddress;
        }

        @Override
        public InetAddress getLocalAddress() {
            SSLSocket target = this.realSocket;
            return target != null ? target.getLocalAddress() : super.getLocalAddress();
        }

        @Override
        public int getPort() {
            SSLSocket target = this.realSocket;
            return target != null ? target.getPort() : defaultPort;
        }

        @Override
        public int getLocalPort() {
            SSLSocket target = this.realSocket;
            return target != null ? target.getLocalPort() : -1;
        }

        @Override
        public SocketAddress getRemoteSocketAddress() {
            SSLSocket target = this.realSocket;
            return target != null ? target.getRemoteSocketAddress() : new InetSocketAddress(pinnedAddress, defaultPort);
        }

        @Override
        public SocketAddress getLocalSocketAddress() {
            SSLSocket target = this.realSocket;
            return target != null ? target.getLocalSocketAddress() : pendingBind;
        }

        @Override
        public boolean isConnected() {
            SSLSocket target = this.realSocket;
            return target != null && target.isConnected();
        }

        @Override
        public boolean isBound() {
            SSLSocket target = this.realSocket;
            return target != null ? target.isBound() : pendingBind != null;
        }

        @Override
        public boolean isClosed() {
            SSLSocket target = this.realSocket;
            return closed || (target != null && target.isClosed());
        }

        @Override
        public boolean isInputShutdown() {
            SSLSocket target = this.realSocket;
            return target != null && target.isInputShutdown();
        }

        @Override
        public boolean isOutputShutdown() {
            SSLSocket target = this.realSocket;
            return target != null && target.isOutputShutdown();
        }

        @Override
        public void shutdownInput() throws IOException {
            requireConnected().shutdownInput();
        }

        @Override
        public void shutdownOutput() throws IOException {
            requireConnected().shutdownOutput();
        }

        @Override
        public String getApplicationProtocol() {
            SSLSocket target = this.realSocket;
            return target != null ? target.getApplicationProtocol() : null;
        }

        @Override
        public String getHandshakeApplicationProtocol() {
            SSLSocket target = this.realSocket;
            return target != null ? target.getHandshakeApplicationProtocol() : null;
        }

        @Override
        public void close() throws IOException {
            closed = true;
            SSLSocket target = this.realSocket;
            if (target != null) {
                target.close();
            }
        }
    }
}
