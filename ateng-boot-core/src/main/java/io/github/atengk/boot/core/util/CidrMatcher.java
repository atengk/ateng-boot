package io.github.atengk.boot.core.util;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * 纯 JDK 17 原生 CIDR 子网与 IP 地址匹配器
 * <p>
 * 依托纯字节级位运算实现零外部依赖、零 DNS 解析阻塞的高性能 IP 白名单判定与端口清洗：
 * 1. 兼容标准 IPv4 精确匹配（如 {@code 127.0.0.1}）与 CIDR 掩码段（如 {@code 10.0.0.0/8}、{@code 192.168.1.0/24}、{@code 0.0.0.0/0}）；
 * 2. 兼容 IPv6 精确匹配（如 {@code ::1}）与 CIDR 掩码段（如 {@code fe80::/10}、{@code 2001:db8::/32}、{@code ::ffff:192.168.1.0/120}、{@code ::/0}）；
 * 3. 全程纯字节解析，绝不调用 {@code InetAddress.getByName}，彻底杜绝 DNS 阻塞与 IPv4 映射 IPv6 折叠退化问题；
 * 4. 自动剥离 IPv6 作用域标识（Scope ID，如 {@code fe80::1%eth0}），并兼容本地环回主机（{@code 127.0.0.1} 与 {@code ::1}）跨协议等价映射；
 * 5. 提供通用客户端反代代理头 IP 端口剥离清洗辅助方法 {@link #stripPort(String)}。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-30
 */
public class CidrMatcher {

    private final List<String> patterns;

    /**
     * 基于规则列表构造匹配器实例
     *
     * @param patterns IP 或 CIDR 网段规则集合
     */
    public CidrMatcher(Collection<String> patterns) {
        this.patterns = (patterns != null) ? List.copyOf(patterns) : Collections.emptyList();
    }

    /**
     * 判定指定客户端 IP 是否命中当前匹配器的任意规则
     *
     * @param clientIp 待判定的客户端 IP
     * @return true 表示命中
     */
    public boolean matches(String clientIp) {
        return matchesAny(clientIp, this.patterns);
    }

    /**
     * 清洗客户端 IP 字符串，剥离可能附带的反向代理端口号及 IPv6 中括号
     * <p>
     * 典型场景：
     * 1. IPv4 附带端口：{@code "192.168.1.100:8080"} -&gt; {@code "192.168.1.100"}；
     * 2. IPv6 标准带中括号和端口：{@code "[fe80::1]:8080"} -&gt; {@code "fe80::1"}；
     * 3. IPv6 仅带中括号：{@code "[::1]"} -&gt; {@code "::1"}；
     * 4. 纯 IPv4 / IPv6：原样 trim 后返回。
     * </p>
     *
     * @param rawIp 原始客户端 IP 字符串
     * @return 剥离端口并清洗后的纯 IP 字符串；若为 null 或空串则原样返回
     */
    public static String stripPort(String rawIp) {
        if (rawIp == null || rawIp.isBlank()) {
            return rawIp;
        }
        String ip = rawIp.trim();
        // 1. 处理 IPv6 中括号包裹格式：[fe80::1]:8080 或 [::1]
        if (ip.startsWith("[")) {
            int closingBracket = ip.indexOf(']');
            if (closingBracket > 0) {
                return ip.substring(1, closingBracket).trim();
            }
        }
        // 2. 处理标准 IPv4:port 格式（恰好包含一个冒号且包含点号）
        int colonIndex = ip.indexOf(':');
        if (colonIndex > 0 && ip.lastIndexOf(':') == colonIndex && ip.contains(".")) {
            return ip.substring(0, colonIndex).trim();
        }
        return ip;
    }

    /**
     * 判定指定客户端 IP 是否匹配单个 IP 或 CIDR 规则
     *
     * @param clientIp 待判定的客户端 IP 地址（如 {@code 192.168.1.100}、{@code 10.0.0.5}）
     * @param cidrOrIp 单个 IP 或 CIDR 规则（如 {@code 192.168.1.0/24}、{@code 127.0.0.1}、{@code ::1}）
     * @return true 表示属于该网段或等于该 IP；若任一参数为空或格式非法则返回 false
     */
    public static boolean matches(String clientIp, String cidrOrIp) {
        if (clientIp == null || clientIp.isBlank() || cidrOrIp == null || cidrOrIp.isBlank()) {
            return false;
        }

        String targetIp = stripPort(clientIp.trim());
        String rule = cidrOrIp.trim();

        String baseIp;
        int prefixLength;

        int slashIndex = rule.indexOf('/');
        if (slashIndex >= 0) {
            baseIp = rule.substring(0, slashIndex).trim();
            String prefixStr = rule.substring(slashIndex + 1).trim();
            try {
                prefixLength = Integer.parseInt(prefixStr);
            } catch (NumberFormatException e) {
                return false;
            }
        } else {
            baseIp = rule;
            prefixLength = -1;
        }

        // 剥离 IPv6 作用域标识（例如 fe80::1%eth0 或 0:0:0:0:0:0:0:1%0）
        int targetScope = targetIp.indexOf('%');
        if (targetScope >= 0) {
            targetIp = targetIp.substring(0, targetScope);
        }
        int baseScope = baseIp.indexOf('%');
        if (baseScope >= 0) {
            baseIp = baseIp.substring(0, baseScope);
        }

        // 纯字节解析（零 DNS 阻塞，且保留 ::ffff:x.x.x.x 完整 16 字节以支持 /96~/128 掩码）
        byte[] targetBytes = NetUtil.parseStrictIpBytes(targetIp);
        byte[] baseBytes = NetUtil.parseStrictIpBytes(baseIp);
        if (targetBytes == null || baseBytes == null) {
            return false;
        }

        if (targetBytes.length != baseBytes.length) {
            // 1. 兼容本地环回地址跨协议映射（127.0.0.1 与 ::1）
            if (isLoopbackBytes(targetBytes) && isLoopbackBytes(baseBytes)
                    && (prefixLength == -1 || prefixLength == baseBytes.length * 8)) {
                return true;
            }
            // 2. 兼容双栈容器下 IPv4-mapped IPv6（::ffff:x.x.x.x）与纯 IPv4 CIDR 规则互匹配
            if (targetBytes.length == 16 && baseBytes.length == 4 && isIpv4MappedIpv6(targetBytes)) {
                targetBytes = extractIpv4FromMapped(targetBytes);
            } else if (targetBytes.length == 4 && baseBytes.length == 16 && isIpv4MappedIpv6(baseBytes)) {
                if (prefixLength == -1) {
                    baseBytes = extractIpv4FromMapped(baseBytes);
                } else if (prefixLength >= 96 && prefixLength <= 128) {
                    baseBytes = extractIpv4FromMapped(baseBytes);
                    prefixLength = prefixLength - 96;
                } else {
                    return false;
                }
            } else {
                return false;
            }
        }

        int maxPrefix = targetBytes.length * 8;
        if (prefixLength == -1) {
            prefixLength = maxPrefix;
        } else if (prefixLength < 0 || prefixLength > maxPrefix) {
            return false;
        }

        int fullBytes = prefixLength / 8;
        int remainingBits = prefixLength % 8;

        for (int i = 0; i < fullBytes; i++) {
            if (targetBytes[i] != baseBytes[i]) {
                return false;
            }
        }

        if (remainingBits > 0) {
            int mask = (0xFF << (8 - remainingBits)) & 0xFF;
            if ((targetBytes[fullBytes] & mask) != (baseBytes[fullBytes] & mask)) {
                return false;
            }
        }

        return true;
    }

    private static boolean isIpv4MappedIpv6(byte[] bytes) {
        if (bytes.length != 16) {
            return false;
        }
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return (bytes[10] & 0xFF) == 0xFF && (bytes[11] & 0xFF) == 0xFF;
    }

    private static byte[] extractIpv4FromMapped(byte[] mapped) {
        return new byte[]{mapped[12], mapped[13], mapped[14], mapped[15]};
    }

    private static boolean isLoopbackBytes(byte[] bytes) {
        if (bytes.length == 4) {
            return (bytes[0] & 0xFF) == 127;
        }
        if (bytes.length == 16) {
            for (int i = 0; i < 15; i++) {
                if (bytes[i] != 0) {
                    return false;
                }
            }
            return bytes[15] == 1;
        }
        return false;
    }

    /**
     * 判定指定客户端 IP 是否命中规则集合中的任意一项
     *
     * @param clientIp   待判定的客户端 IP 地址
     * @param cidrsOrIps IP 或 CIDR 网段规则集合
     * @return true 表示命中至少一条规则；集合为空或无匹配返回 false
     */
    public static boolean matchesAny(String clientIp, Collection<String> cidrsOrIps) {
        if (clientIp == null || clientIp.isBlank() || cidrsOrIps == null || cidrsOrIps.isEmpty()) {
            return false;
        }
        for (String rule : cidrsOrIps) {
            if (matches(clientIp, rule)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判定指定客户端 IP 是否命中规则数组中的任意一项
     *
     * @param clientIp   待判定的客户端 IP 地址
     * @param cidrsOrIps IP 或 CIDR 网段规则数组
     * @return true 表示命中至少一条规则；数组为空或无匹配返回 false
     */
    public static boolean matchesAny(String clientIp, String... cidrsOrIps) {
        if (clientIp == null || clientIp.isBlank() || cidrsOrIps == null || cidrsOrIps.length == 0) {
            return false;
        }
        return matchesAny(clientIp, Arrays.asList(cidrsOrIps));
    }
}
