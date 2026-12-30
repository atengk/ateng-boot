package io.github.atengk.boot.core.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

/**
 * 网络与通信地址通用工具类
 * 提供多网卡内网 IPv4 智能识别解析、内核路由嗅探、虚拟网卡全景过滤、本地空闲端口安全探测与远程服务连通性探针
 *
 * @author Ateng
 * @since 2026-10-26
 */
public final class NetUtil {

    private static final Logger log = LoggerFactory.getLogger(NetUtil.class);

    public static final String LOCALHOST_IPV4 = "127.0.0.1";
    public static final int MIN_PORT = 1024;
    public static final int MAX_PORT = 65535;

    public static final String PROP_PREFERRED_IP = "ateng.boot.core.net.preferred-ip";
    public static final String PROP_PREFERRED_NETWORKS = "ateng.boot.core.net.preferred-networks";
    public static final String PROP_IGNORED_INTERFACES = "ateng.boot.core.net.ignored-interfaces";

    public static final String ENV_PREFERRED_IP = "ATENG_BOOT_CORE_NET_PREFERRED_IP";
    public static final String ENV_PREFERRED_NETWORKS = "ATENG_BOOT_CORE_NET_PREFERRED_NETWORKS";
    public static final String ENV_IGNORED_INTERFACES = "ATENG_BOOT_CORE_NET_IGNORED_INTERFACES";

    /**
     * 常见虚拟网卡、容器、VPN 与隧道接口黑名单名称模式
     * 覆盖 VirtualBox、VMware、Hyper-V、WSL、Docker、K8s CNI、Tailscale、ZeroTier、Sangfor 等及中文“虚拟”
     */
    private static final Pattern VIRTUAL_INTERFACE_PATTERN = Pattern.compile(
            "(?i).*(docker|veth|vmnet|virbr|vboxnet|vbox|virtualbox|vmware|hyper-v|wsl|dummy|tailscale|zerotier|wireguard|openvpn|tap|tun|vpn|sangfor|atrust|clash|npcap|虚拟).*"
    );

    private static final Pattern IPV4_DECIMAL_SEGMENT = Pattern.compile("^(0|[1-9][0-9]*)$");
    private static final Pattern IPV4_OCTAL_SEGMENT = Pattern.compile("^0[0-7]+$");
    private static final Pattern IPV4_HEX_SEGMENT = Pattern.compile("^0[xX][0-9a-fA-F]+$");
    private static final Pattern IPV6_HEXTET_PATTERN = Pattern.compile("^[0-9a-fA-F]{1,4}$");

    private static volatile String cachedLocalIpv4;

    private static volatile String preferredIpConfig;
    private static volatile List<String> preferredNetworksConfig;
    private static volatile List<String> ignoredInterfacesConfig;

    private static final ReentrantLock LOCK = new ReentrantLock();

    private NetUtil() {
    }

    /**
     * 显式配置网络探测规则（通常由框架环境后处理器自动调用，亦支持单测或非 Spring 场景调用）
     *
     * @param preferredIp       首选固定 IP（可为 null）
     * @param preferredNetworks 首选网段列表（可为 null）
     * @param ignoredInterfaces 自定义排除网卡列表（可为 null）
     */
    public static void configure(String preferredIp, List<String> preferredNetworks, List<String> ignoredInterfaces) {
        LOCK.lock();
        try {
            preferredIpConfig = (preferredIp != null && !preferredIp.isBlank()) ? preferredIp.trim() : null;
            preferredNetworksConfig = (preferredNetworks != null && !preferredNetworks.isEmpty()) ? new ArrayList<>(preferredNetworks) : null;
            ignoredInterfacesConfig = (ignoredInterfaces != null && !ignoredInterfaces.isEmpty()) ? new ArrayList<>(ignoredInterfaces) : null;
            clearLocalIpv4Cache();
        } finally {
            if (LOCK.isHeldByCurrentThread()) {
                LOCK.unlock();
            }
        }
    }

    /**
     * 重置显式配置与缓存（恢复为基于系统属性、环境变量与自动嗅探决策）
     */
    public static void resetConfiguration() {
        LOCK.lock();
        try {
            preferredIpConfig = null;
            preferredNetworksConfig = null;
            ignoredInterfacesConfig = null;
            clearLocalIpv4Cache();
        } finally {
            if (LOCK.isHeldByCurrentThread()) {
                LOCK.unlock();
            }
        }
    }

    /**
     * 清理本机 IPv4 地址缓存（主要用于测试隔离或网络拓扑动态刷新）
     */
    public static void clearLocalIpv4Cache() {
        LOCK.lock();
        try {
            cachedLocalIpv4 = null;
        } finally {
            if (LOCK.isHeldByCurrentThread()) {
                LOCK.unlock();
            }
        }
    }

    /**
     * 获取当前生效的首选固定 IP
     *
     * @return 首选固定 IP 或 null
     */
    public static String getEffectivePreferredIp() {
        if (preferredIpConfig != null && !preferredIpConfig.isBlank()) {
            return preferredIpConfig;
        }
        String sysProp = System.getProperty(PROP_PREFERRED_IP);
        if (sysProp != null && !sysProp.isBlank()) {
            return sysProp.trim();
        }
        String env = System.getenv(ENV_PREFERRED_IP);
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        return null;
    }

    /**
     * 获取当前生效的首选网段列表
     *
     * @return 首选网段列表（非 null，无配置时返回空列表）
     */
    public static List<String> getEffectivePreferredNetworks() {
        if (preferredNetworksConfig != null && !preferredNetworksConfig.isEmpty()) {
            return Collections.unmodifiableList(preferredNetworksConfig);
        }
        String sysProp = System.getProperty(PROP_PREFERRED_NETWORKS);
        if (sysProp != null && !sysProp.isBlank()) {
            return parseCommaList(sysProp);
        }
        String env = System.getenv(ENV_PREFERRED_NETWORKS);
        if (env != null && !env.isBlank()) {
            return parseCommaList(env);
        }
        return Collections.emptyList();
    }

    /**
     * 获取当前生效的排除网卡列表
     *
     * @return 排除网卡列表（非 null，无配置时返回空列表）
     */
    public static List<String> getEffectiveIgnoredInterfaces() {
        if (ignoredInterfacesConfig != null && !ignoredInterfacesConfig.isEmpty()) {
            return Collections.unmodifiableList(ignoredInterfacesConfig);
        }
        String sysProp = System.getProperty(PROP_IGNORED_INTERFACES);
        if (sysProp != null && !sysProp.isBlank()) {
            return parseCommaList(sysProp);
        }
        String env = System.getenv(ENV_IGNORED_INTERFACES);
        if (env != null && !env.isBlank()) {
            return parseCommaList(env);
        }
        return Collections.emptyList();
    }

    /**
     * 判断指定网络接口是否为虚拟网卡或无物理介质网卡
     * 自动检测虚拟网卡标识、点对点链路以及 VirtualBox、VMware、Docker、WSL、VPN 等全景虚拟网卡模式
     *
     * @param ni 网络接口对象
     * @return true 表示为虚拟网卡或点对点网卡
     */
    public static boolean isVirtualInterface(NetworkInterface ni) {
        if (ni == null) {
            return false;
        }
        try {
            if (ni.isVirtual() || ni.isPointToPoint()) {
                return true;
            }
            String name = ni.getName();
            if (name != null && VIRTUAL_INTERFACE_PATTERN.matcher(name).matches()) {
                return true;
            }
            String displayName = ni.getDisplayName();
            if (displayName != null && VIRTUAL_INTERFACE_PATTERN.matcher(displayName).matches()) {
                return true;
            }
        } catch (Throwable ex) {
            log.trace("探测网络接口状态异常: {}", ni, ex);
        }
        return false;
    }

    /**
     * 判断指定网络接口是否被自定义忽略规则排除
     *
     * @param ni 网络接口对象
     * @return true 表示被排除
     */
    public static boolean isIgnoredInterface(NetworkInterface ni) {
        return isIgnoredInterface(ni, getEffectiveIgnoredInterfaces());
    }

    /**
     * 判断指定网络接口是否匹配排除规则列表
     *
     * @param ni              网络接口对象
     * @param ignoredPatterns 排除规则列表（支持通配符与正则）
     * @return true 表示匹配排除
     */
    public static boolean isIgnoredInterface(NetworkInterface ni, List<String> ignoredPatterns) {
        if (ni == null || ignoredPatterns == null || ignoredPatterns.isEmpty()) {
            return false;
        }
        String name = ni.getName();
        String displayName = ni.getDisplayName();
        for (String pattern : ignoredPatterns) {
            if (pattern == null || pattern.isBlank()) {
                continue;
            }
            if (matchPattern(pattern, name) || matchPattern(pattern, displayName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 获取本机首选内网非回环 IPv4 地址
     * 遵循五级决策链：固定 IP -> 首选网段 -> OS 内核路由探测 -> 物理网卡全景黑名单枚举 -> 保底回退
     *
     * @return 本机内网 IPv4 地址；探测失败时安全回退返回 "127.0.0.1"
     */
    public static String getLocalIpv4() {
        if (cachedLocalIpv4 != null) {
            return cachedLocalIpv4;
        }

        LOCK.lock();
        try {
            if (cachedLocalIpv4 != null) {
                return cachedLocalIpv4;
            }

            try {
                String preferredIp = getEffectivePreferredIp();
                List<String> preferredNetworks = getEffectivePreferredNetworks();
                List<String> ignoredInterfaces = getEffectiveIgnoredInterfaces();

                // 1. 显式固定 IP（最高优先级逃生舱）
                if (preferredIp != null && isValidIpv4(preferredIp) && !isLoopbackIpv4(preferredIp)) {
                    cachedLocalIpv4 = preferredIp;
                    return cachedLocalIpv4;
                }

                Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();

                // 2. 首选网段匹配（若配置了 preferred-networks）
                if (preferredNetworks != null && !preferredNetworks.isEmpty() && interfaces != null) {
                    while (interfaces.hasMoreElements()) {
                        NetworkInterface ni = interfaces.nextElement();
                        try {
                            if (ni.isLoopback() || !ni.isUp() || isVirtualInterface(ni) || isIgnoredInterface(ni, ignoredInterfaces)) {
                                continue;
                            }

                            Enumeration<InetAddress> addresses = ni.getInetAddresses();
                            while (addresses.hasMoreElements()) {
                                InetAddress addr = addresses.nextElement();
                                if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                                    String hostAddress = addr.getHostAddress();
                                    if (matchesAnyPreferredNetwork(hostAddress, preferredNetworks)) {
                                        cachedLocalIpv4 = hostAddress;
                                        return cachedLocalIpv4;
                                    }
                                }
                            }
                        } catch (Exception ex) {
                            log.trace("遍历首选网段网卡异常，已跳过该接口: {}", ni, ex);
                        }
                    }
                }

                // 3. 操作系统内核路由探测（UDP Socket Dummy Probe）
                InetAddress routedAddress = probeKernelRoutedAddress();
                if (routedAddress != null) {
                    try {
                        NetworkInterface routedNi = NetworkInterface.getByInetAddress(routedAddress);
                        boolean isExcluded = routedNi != null && (routedNi.isLoopback() || !routedNi.isUp()
                                || isVirtualInterface(routedNi) || isIgnoredInterface(routedNi, ignoredInterfaces));
                        if (!isExcluded) {
                            cachedLocalIpv4 = routedAddress.getHostAddress();
                            return cachedLocalIpv4;
                        }
                    } catch (Exception ex) {
                        log.trace("核验内核路由出口网卡异常，回退网卡枚举", ex);
                    }
                }

                // 4. 遍历物理网卡全景黑名单过滤（优先 SiteLocal 私网地址）
                interfaces = NetworkInterface.getNetworkInterfaces();
                InetAddress candidate = null;

                if (interfaces != null) {
                    while (interfaces.hasMoreElements()) {
                        NetworkInterface ni = interfaces.nextElement();
                        try {
                            if (ni.isLoopback() || !ni.isUp() || isVirtualInterface(ni) || isIgnoredInterface(ni, ignoredInterfaces)) {
                                continue;
                            }

                            Enumeration<InetAddress> addresses = ni.getInetAddresses();
                            while (addresses.hasMoreElements()) {
                                InetAddress addr = addresses.nextElement();
                                if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                                    if (addr.isSiteLocalAddress()) {
                                        cachedLocalIpv4 = addr.getHostAddress();
                                        return cachedLocalIpv4;
                                    }
                                    if (candidate == null) {
                                        candidate = addr;
                                    }
                                }
                            }
                        } catch (Exception ex) {
                            log.trace("枚举物理网卡异常，已跳过该接口: {}", ni, ex);
                        }
                    }
                }

                if (candidate != null) {
                    cachedLocalIpv4 = candidate.getHostAddress();
                    return cachedLocalIpv4;
                }

                // 5. 保底回退：尝试 localHost 或任意非回环 IPv4
                InetAddress localHost = InetAddress.getLocalHost();
                if (localHost instanceof Inet4Address && !localHost.isLoopbackAddress()) {
                    cachedLocalIpv4 = localHost.getHostAddress();
                    return cachedLocalIpv4;
                }
            } catch (Exception ignored) {
                // 防御网络接口探测异常
            }

            // 探测降级返回回环地址时不写入永久缓存，允许网络就绪后下次重新探测
            return LOCALHOST_IPV4;
        } finally {
            if (LOCK.isHeldByCurrentThread()) {
                LOCK.unlock();
            }
        }
    }

    /**
     * 获取本机受信物理网卡的 MAC 硬件地址字节数组
     * <p>
     * 自动过滤回环网卡、未启用网卡、虚拟网卡及自定义忽略网卡。
     * 若本机已命中非回环首选内网 IPv4（含 {@code preferred-ip} / {@code preferred-networks} / OS 路由探测），
     * 优先提取该 IP 所绑定物理网卡的 MAC 地址；否则顺序提取首个合规物理网卡的 MAC 地址。
     * </p>
     *
     * @return 受信物理网卡的 MAC 字节数组；无可用物理网卡或探测异常时返回空数组（绝不返回 null）
     */
    public static byte[] getLocalMacBytes() {
        try {
            List<String> ignoredInterfaces = getEffectiveIgnoredInterfaces();
            String localIpv4 = getLocalIpv4();

            // 1. 若已命中非回环首选 IPv4，优先提取其绑定物理网卡的硬件 MAC
            if (localIpv4 != null && !LOCALHOST_IPV4.equals(localIpv4)) {
                try {
                    InetAddress addr = InetAddress.getByName(localIpv4);
                    NetworkInterface matchedNi = NetworkInterface.getByInetAddress(addr);
                    byte[] mac = extractTrustedMac(matchedNi, ignoredInterfaces);
                    if (mac.length > 0) {
                        return mac;
                    }
                } catch (Exception ex) {
                    log.debug("根据首选 IPv4 匹配物理网卡 MAC 异常，回退遍历合规网卡: {}", localIpv4, ex);
                }
            }

            // 2. 遍历全量网卡并应用虚拟与排除过滤规则，提取首个合规物理网卡硬件地址
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces != null) {
                while (interfaces.hasMoreElements()) {
                    NetworkInterface ni = interfaces.nextElement();
                    byte[] mac = extractTrustedMac(ni, ignoredInterfaces);
                    if (mac.length > 0) {
                        return mac;
                    }
                }
            }
        } catch (Exception ex) {
            log.debug("探测本机物理网卡硬件 MAC 地址异常，降级返回空字节数组", ex);
        }
        return new byte[0];
    }

    private static byte[] extractTrustedMac(NetworkInterface ni, List<String> ignoredInterfaces) {
        if (ni == null) {
            return new byte[0];
        }
        try {
            if (ni.isLoopback() || !ni.isUp() || isVirtualInterface(ni) || isIgnoredInterface(ni, ignoredInterfaces)) {
                return new byte[0];
            }
            byte[] mac = ni.getHardwareAddress();
            return (mac != null && mac.length > 0) ? mac : new byte[0];
        } catch (Exception ex) {
            log.trace("读取网络接口硬件 MAC 地址异常: {}", ni.getName(), ex);
            return new byte[0];
        }
    }

    /**
     * 探测 OS 内核路由表选定的最佳出口 IPv4 地址（UDP Dummy Connect）
     * 不发送任何网络数据包，0 网络 IO，离线或无网关时静默返回 null
     *
     * @return 路由出口 IPv4 地址，失败时返回 null
     */
    private static InetAddress probeKernelRoutedAddress() {
        InetAddress addr = doProbeKernelRoute("223.5.5.5");
        if (addr == null) {
            addr = doProbeKernelRoute("8.8.8.8");
        }
        return addr;
    }

    private static InetAddress doProbeKernelRoute(String targetHost) {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(new InetSocketAddress(targetHost, 80));
            InetAddress localAddress = socket.getLocalAddress();
            if (localAddress instanceof Inet4Address && !localAddress.isLoopbackAddress() && !localAddress.isAnyLocalAddress()) {
                return localAddress;
            }
        } catch (Throwable ignored) {
            // 离线环境或无路由时静默回退
        }
        return null;
    }

    /**
     * 判断指定 IPv4 是否匹配首选网段规则列表中的任一规则
     *
     * @param ip                IPv4 字符串
     * @param preferredNetworks 网段规则列表（支持通配符与 CIDR）
     * @return true 表示匹配
     */
    public static boolean matchesAnyPreferredNetwork(String ip, List<String> preferredNetworks) {
        if (ip == null || preferredNetworks == null || preferredNetworks.isEmpty()) {
            return false;
        }
        for (String rule : preferredNetworks) {
            if (matchesPreferredNetwork(ip, rule)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断指定 IPv4 是否匹配单个首选网段规则（支持 CIDR 掩码如 192.168.3.0/24 与通配符如 192.168.3.*）
     *
     * @param ip   IPv4 字符串
     * @param rule 网段规则
     * @return true 表示匹配
     */
    public static boolean matchesPreferredNetwork(String ip, String rule) {
        if (ip == null || rule == null) {
            return false;
        }
        ip = ip.trim();
        rule = rule.trim();
        if (rule.contains("/")) {
            return matchCidr(ip, rule);
        }
        if (rule.contains("*") || rule.contains("?")) {
            return matchWildcard(ip, rule);
        }
        return ip.equalsIgnoreCase(rule);
    }

    /**
     * 校验 IPv4 是否处于 CIDR 子网内（如 192.168.3.41 与 192.168.3.0/24），纯字节运算零 DNS 解析
     *
     * @param ipStr IPv4 字符串
     * @param cidr  CIDR 掩码格式字符串
     * @return true 表示在该 CIDR 子网内
     */
    public static boolean matchCidr(String ipStr, String cidr) {
        if (ipStr == null || cidr == null) {
            return false;
        }
        int slashIndex = cidr.indexOf('/');
        if (slashIndex < 0) {
            return false;
        }
        String netStr = cidr.substring(0, slashIndex).trim();
        int prefixLen;
        try {
            prefixLen = Integer.parseInt(cidr.substring(slashIndex + 1).trim());
        } catch (NumberFormatException ex) {
            return false;
        }
        if (prefixLen < 0 || prefixLen > 32) {
            return false;
        }
        byte[] ipBytes = parseStrictDottedIpv4(ipStr.trim());
        byte[] netBytes = parseStrictDottedIpv4(netStr);
        if (ipBytes == null || netBytes == null) {
            return false;
        }
        int ip = ipToInt(ipBytes);
        int net = ipToInt(netBytes);
        int mask = prefixLen == 0 ? 0 : 0xFFFFFFFF << (32 - prefixLen);
        return (ip & mask) == (net & mask);
    }

    private static int ipToInt(byte[] bytes) {
        int result = 0;
        for (byte b : bytes) {
            result = (result << 8) | (b & 0xFF);
        }
        return result;
    }

    /**
     * 通用文本模式匹配（支持精确匹配、正则表达式与标准通配符 * ?）
     *
     * @param pattern 模式字符串
     * @param text    待匹配文本
     * @return true 表示匹配成功
     */
    public static boolean matchPattern(String pattern, String text) {
        if (pattern == null || text == null) {
            return false;
        }
        pattern = pattern.trim();
        text = text.trim();
        if (pattern.equalsIgnoreCase(text)) {
            return true;
        }
        try {
            if (text.matches("(?i)" + pattern)) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return matchWildcard(text, pattern);
    }

    /**
     * 通配符模式匹配（将 * 转为 .*，将 ? 转为 .）
     *
     * @param text    待匹配文本
     * @param pattern 通配符模式
     * @return true 表示匹配成功
     */
    public static boolean matchWildcard(String text, String pattern) {
        if (text == null || pattern == null) {
            return false;
        }
        if (pattern.contains("*") || pattern.contains("?")) {
            String regex = "\\Q" + pattern.replace("\\E", "\\E\\\\E\\Q") + "\\E";
            regex = regex.replace("*", "\\E.*\\Q").replace("?", "\\E.\\Q");
            return text.matches("(?i)" + regex);
        }
        return text.equalsIgnoreCase(pattern);
    }

    /**
     * 校验字符串是否为合法的点分十进制 IPv4 地址（严格拒绝前导零、尾部点与非十进制格式）
     *
     * @param ip IP 字符串
     * @return true 表示合法 IPv4
     */
    public static boolean isValidIpv4(String ip) {
        return ip != null && parseStrictDottedIpv4(ip.trim()) != null;
    }

    /**
     * 纯字节解析严格点分十进制 IPv4 或标准 IPv6（含 IPv4 映射后缀）地址，零 DNS 查询
     *
     * @param ip 纯 IP 字面量（不含端口与作用域）
     * @return 4 字节 IPv4 或 16 字节 IPv6 原始字节数组；非法字面量返回 {@code null}
     */
    static byte[] parseStrictIpBytes(String ip) {
        if (ip == null || ip.isEmpty()) {
            return null;
        }
        if (ip.indexOf(':') >= 0) {
            return parseIpv6LiteralBytes(ip);
        }
        return parseStrictDottedIpv4(ip);
    }

    private static boolean isLoopbackIpv4(String ip) {
        return LOCALHOST_IPV4.equals(ip) || ip.startsWith("127.");
    }

    private static List<String> parseCommaList(String value) {
        if (value == null || value.isBlank()) {
            return Collections.emptyList();
        }
        String[] parts = value.split(",");
        List<String> list = new ArrayList<>(parts.length);
        for (String part : parts) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                list.add(trimmed);
            }
        }
        return list;
    }

    /**
     * 获取本机主机名
     *
     * @return 主机名或 "localhost"
     */
    public static String getLocalHostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Throwable ignored) {
            return "localhost";
        }
    }

    /**
     * 检查本地指定端口当前是否空闲可用
     *
     * @param port 待检测的端口号（1 ~ 65535）
     * @return 若当前端口可用返回 true，若被占用或超出有效端口范围返回 false
     */
    public static boolean isPortAvailable(int port) {
        if (port < 1 || port > MAX_PORT) {
            return false;
        }
        try (ServerSocket serverSocket = new ServerSocket()) {
            serverSocket.setReuseAddress(true);
            serverSocket.bind(new InetSocketAddress(port));
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    /**
     * 检查本地指定端口当前是否空闲可用（{@link #isPortAvailable(int)} 兼容别名）
     *
     * @param port 待检测的端口号（1 ~ 65535）
     * @return 若当前端口可用返回 true，若被占用或超出有效端口范围返回 false
     */
    public static boolean isUsableLocalPort(int port) {
        return isPortAvailable(port);
    }

    /**
     * 动态寻找系统随机分配的可用端口
     *
     * @return 本地可用端口号
     * @throws IllegalStateException 若无法找到可用端口
     */
    public static int findAvailablePort() {
        try (ServerSocket serverSocket = new ServerSocket()) {
            serverSocket.setReuseAddress(true);
            serverSocket.bind(new InetSocketAddress(0));
            return serverSocket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException("未能分配到系统可用端口", e);
        }
    }

    /**
     * 在指定的端口区间 [minPort, maxPort] 范围内寻找首个可用空闲端口
     *
     * @param minPort 起始端口（包含，需 >= 1）
     * @param maxPort 结束端口（包含，需 <= 65535 且 >= minPort）
     * @return 首个检测到的可用端口号
     * @throws IllegalArgumentException 当端口范围无效时抛出
     * @throws IllegalStateException    若在指定范围内未找到任何可用端口
     */
    public static int findAvailablePort(int minPort, int maxPort) {
        if (minPort < 1 || maxPort > MAX_PORT || minPort > maxPort) {
            throw new IllegalArgumentException("无效的端口探测范围: [" + minPort + ", " + maxPort + "]");
        }

        for (int port = minPort; port <= maxPort; port++) {
            if (isPortAvailable(port)) {
                return port;
            }
        }
        throw new IllegalStateException("在端口区间 [" + minPort + ", " + maxPort + "] 内未找到可用空闲端口");
    }

    /**
     * 检测远程主机与端口的网络套接字可达性（Socket Connectivity Test）
     *
     * @param host          目标主机地址（域名或 IP，不能为空）
     * @param port          目标端口
     * @param timeoutMillis 连接超时时间（毫秒，必须大于 0）
     * @return 若网络连通返回 true，若连接超时或失败返回 false
     */
    public static boolean isReachable(String host, int port, int timeoutMillis) {
        if (host == null || host.isBlank() || port < 1 || port > MAX_PORT || timeoutMillis <= 0) {
            return false;
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMillis);
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    /**
     * 检测远程主机与端口的网络套接字可达性（强类型 {@link Duration} 重载）
     *
     * @param host    目标主机地址（域名或 IP，不能为空）
     * @param port    目标端口
     * @param timeout 连接超时时长（必须为正数）
     * @return 若网络连通返回 true，若参数无效、超时或失败返回 false
     */
    public static boolean isReachable(String host, int port, Duration timeout) {
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            return false;
        }
        int timeoutMs = (int) Math.min(timeout.toMillis(), Integer.MAX_VALUE);
        if (timeoutMs <= 0) {
            timeoutMs = 1;
        }
        return isReachable(host, port, timeoutMs);
    }

    /**
     * 检测远程主机与端口的网络套接字可达性（{@link #isReachable(String, int, int)} 兼容别名）
     *
     * @param host          目标主机地址（域名或 IP，不能为空）
     * @param port          目标端口
     * @param timeoutMillis 连接超时时间（毫秒，必须大于 0）
     * @return 若网络连通返回 true，若连接超时或失败返回 false
     */
    public static boolean canConnect(String host, int port, int timeoutMillis) {
        return isReachable(host, port, timeoutMillis);
    }

    /**
     * 判定指定网络地址是否属于 SSRF 敏感的内网、回环、链路本地或保留地址段
     * <p>
     * 覆盖且拦截以下全部风险段（含 {@code null}Fail-Closed 防御）：
     * <ul>
     *     <li>IPv4：AnyLocal {@code 0.0.0.0/8}、RFC1918 私网（{@code 10.0.0.0/8}、{@code 172.16.0.0/12}、{@code 192.168.0.0/16}）、
     *     CGNAT（{@code 100.64.0.0/10}）、Loopback（{@code 127.0.0.0/8}）、Link-Local/云元数据（{@code 169.254.0.0/16}）、
     *     IETF 协议/测试网/6to4 中继/Benchmark（{@code 192.0.0.0/24}、{@code 192.0.2.0/24}、{@code 192.88.99.0/24}、
     *     {@code 198.18.0.0/15}、{@code 198.51.100.0/24}、{@code 203.0.113.0/24}）、组播与保留段（{@code 224.0.0.0/4}、{@code 240.0.0.0/4}）；</li>
     *     <li>IPv6：非全球单播区间（{@code ::}、{@code ::1}、ULA {@code fc00::/7}、Link-Local {@code fe80::/10}、
     *     Site-Local {@code fec0::/10}、组播 {@code ff00::/8}、Discard-Only {@code 100::/64} 等）、Teredo/Benchmark/ORCHID/Doc 保留段，
     *     以及将 IPv4-mapped IPv6（{@code ::ffff:0:0/96}）、NAT64（{@code 64:ff9b::/96}）与 6to4（{@code 2002::/16}）还原内嵌 IPv4 后同口径校验。</li>
     * </ul>
     *
     * @param address 待判定 {@link InetAddress} 实例
     * @return 属于内网/保留地址或入参为空/非法时返回 {@code true}（Fail-Closed）；公网可达单播地址返回 {@code false}
     */
    public static boolean isInternalOrReservedAddress(InetAddress address) {
        if (address == null) {
            return true;
        }
        byte[] raw = address.getAddress();
        if (raw == null) {
            return true;
        }
        if (raw.length == 4) {
            return isInternalOrReservedIpv4(raw[0] & 0xFF, raw[1] & 0xFF, raw[2] & 0xFF, raw[3] & 0xFF);
        }
        if (raw.length == 16) {
            return isInternalOrReservedIpv6(raw);
        }
        return true;
    }

    /**
     * 判定指定 IP 字面量字符串是否属于 SSRF 敏感的内网、回环、链路本地或保留地址段
     * <p>
     * 仅执行零 DNS 阻塞的纯数值字面量解析（兼容 {@code ip:port}、{@code [ipv6]:port}、Scope ID {@code fe80::1%eth0}、
     * {@code localhost}/{@code *.localhost} 及十进制整型/十六进制/八进制/简写 IPv4 绕过变体）；遇到空白或不可解析串按 Fail-Closed 返回 {@code true}。
     * </p>
     *
     * @param ipAddress 待判定 IP 字符串或 {@code localhost}
     * @return 属于内网/保留地址或为空/非法时返回 {@code true}；合法公网 IP 字面量返回 {@code false}
     */
    public static boolean isInternalOrReservedAddress(String ipAddress) {
        if (ipAddress == null || ipAddress.isBlank()) {
            return true;
        }
        String candidate = ipAddress.trim();

        // 1. 剥离可选端口与 IPv6 方括号包裹
        if (candidate.startsWith("[")) {
            int closingBracket = candidate.indexOf(']');
            if (closingBracket <= 1) {
                return true;
            }
            String inner = candidate.substring(1, closingBracket).trim();
            String tail = candidate.substring(closingBracket + 1).trim();
            if (!tail.isEmpty()) {
                if (!tail.startsWith(":") || !isValidPortLiteral(tail.substring(1))) {
                    return true;
                }
            }
            if (!inner.contains(":")) {
                return true;
            }
            candidate = inner;
        } else {
            int firstColon = candidate.indexOf(':');
            int lastColon = candidate.lastIndexOf(':');
            if (firstColon >= 0 && firstColon == lastColon) {
                String hostPart = candidate.substring(0, firstColon).trim();
                String portPart = candidate.substring(firstColon + 1).trim();
                if (hostPart.isEmpty() || !isValidPortLiteral(portPart)) {
                    return true;
                }
                candidate = hostPart;
            }
        }

        // 2. IPv6 字面量解析与范围判定（剥离合法非空 Scope ID）
        if (candidate.contains(":")) {
            int scopeIdx = candidate.indexOf('%');
            String ipv6Literal = candidate;
            if (scopeIdx >= 0) {
                if (scopeIdx == 0 || scopeIdx == candidate.length() - 1
                        || candidate.indexOf('%', scopeIdx + 1) >= 0) {
                    return true;
                }
                String scopePart = candidate.substring(scopeIdx + 1);
                for (int i = 0; i < scopePart.length(); i++) {
                    if (Character.isWhitespace(scopePart.charAt(i))) {
                        return true;
                    }
                }
                ipv6Literal = candidate.substring(0, scopeIdx);
            }
            byte[] ipv6Bytes = parseIpv6LiteralBytes(ipv6Literal);
            return ipv6Bytes == null || isInternalOrReservedIpv6(ipv6Bytes);
        }

        // 3. localhost 与 IPv4 各进制/简写变体字面量判定（零 DNS 查询，拒绝多尾点畸形主机名）
        if (candidate.endsWith("..")) {
            return true;
        }
        String cleanHost = stripSingleTrailingDot(candidate).toLowerCase(Locale.ROOT);
        if (cleanHost.isEmpty()) {
            return true;
        }
        if ("localhost".equals(cleanHost) || cleanHost.endsWith(".localhost")) {
            return true;
        }
        byte[] ipv4Bytes = parseIpv4LiteralBytes(cleanHost);
        if (ipv4Bytes == null) {
            return true;
        }
        return isInternalOrReservedIpv4(
                ipv4Bytes[0] & 0xFF,
                ipv4Bytes[1] & 0xFF,
                ipv4Bytes[2] & 0xFF,
                ipv4Bytes[3] & 0xFF
        );
    }

    /**
     * 分级 SSRF 判定：检查地址是否为本机回环或通配地址（{@code 127.0.0.0/8}、{@code 0.0.0.0/8}、{@code ::1}、{@code ::}、{@code localhost}）
     *
     * @param address 待判定网络地址
     * @return 命中回环或通配段返回 {@code true}；否则返回 {@code false}
     */
    public static boolean isLoopbackOrWildcard(InetAddress address) {
        if (address == null || address.getAddress() == null) {
            return false;
        }
        return isLoopbackOrWildcardBytes(address.getAddress());
    }

    /**
     * 分级 SSRF 判定：检查 IP 字面量是否为本机回环或通配地址（零 DNS）
     *
     * @param ipAddress 待判定 IP 字符串或 {@code localhost}
     * @return 命中回环或通配段返回 {@code true}；否则返回 {@code false}
     */
    public static boolean isLoopbackOrWildcard(String ipAddress) {
        ParsedHost parsed = parseAddressForClassification(ipAddress);
        if (parsed == null) {
            return false;
        }
        return parsed.isLocalhost() || (parsed.bytes() != null && isLoopbackOrWildcardBytes(parsed.bytes()));
    }

    /**
     * 分级 SSRF 判定：检查地址是否属于私网地址段（RFC 1918 {@code 10/8}、{@code 172.16/12}、{@code 192.168/16}、CGNAT {@code 100.64/10}、IPv6 ULA {@code fc00::/7} 与 Site-Local {@code fec0::/10}）
     *
     * @param address 待判定网络地址
     * @return 属于私网地址段返回 {@code true}；否则返回 {@code false}
     */
    public static boolean isPrivateNetwork(InetAddress address) {
        if (address == null || address.getAddress() == null) {
            return false;
        }
        return isPrivateNetworkBytes(address.getAddress());
    }

    /**
     * 分级 SSRF 判定：检查 IP 字面量是否属于私网地址段（零 DNS）
     *
     * @param ipAddress 待判定 IP 字面量
     * @return 属于私网地址段返回 {@code true}；否则返回 {@code false}
     */
    public static boolean isPrivateNetwork(String ipAddress) {
        ParsedHost parsed = parseAddressForClassification(ipAddress);
        return parsed != null && parsed.bytes() != null && isPrivateNetworkBytes(parsed.bytes());
    }

    /**
     * 分级 SSRF 判定：检查地址是否属于云元数据、链路本地或 IANA 特殊保留段
     * （如 {@code 169.254.0.0/16}、{@code 100.100.100.200}、{@code fd00:ec2::254}、{@code fe80::/10}、
     * {@code 2001::/23}、{@code 2001:db8::/32}、{@code 3fff::/20}、组播及广播保留段）
     *
     * @param address 待判定网络地址
     * @return 属于元数据或特殊保留段返回 {@code true}；否则返回 {@code false}
     */
    public static boolean isMetadataOrSpecialReserved(InetAddress address) {
        if (address == null || address.getAddress() == null) {
            return false;
        }
        return isMetadataOrSpecialReservedBytes(address.getAddress());
    }

    /**
     * 分级 SSRF 判定：检查 IP 字面量是否属于云元数据、链路本地或 IANA 特殊保留段（零 DNS）
     *
     * @param ipAddress 待判定 IP 字面量
     * @return 属于元数据或特殊保留段返回 {@code true}；否则返回 {@code false}
     */
    public static boolean isMetadataOrSpecialReserved(String ipAddress) {
        ParsedHost parsed = parseAddressForClassification(ipAddress);
        return parsed != null && parsed.bytes() != null && isMetadataOrSpecialReservedBytes(parsed.bytes());
    }

    private record ParsedHost(boolean isLocalhost, byte[] bytes) {
    }

    private static ParsedHost parseAddressForClassification(String ipAddress) {
        if (ipAddress == null || ipAddress.isBlank()) {
            return null;
        }
        String candidate = ipAddress.trim();
        if (candidate.startsWith("[")) {
            int closingBracket = candidate.indexOf(']');
            if (closingBracket <= 1) {
                return null;
            }
            String inner = candidate.substring(1, closingBracket).trim();
            String tail = candidate.substring(closingBracket + 1).trim();
            if (!tail.isEmpty() && (!tail.startsWith(":") || !isValidPortLiteral(tail.substring(1)))) {
                return null;
            }
            if (!inner.contains(":")) {
                return null;
            }
            candidate = inner;
        } else {
            int firstColon = candidate.indexOf(':');
            int lastColon = candidate.lastIndexOf(':');
            if (firstColon >= 0 && firstColon == lastColon) {
                String hostPart = candidate.substring(0, firstColon).trim();
                String portPart = candidate.substring(firstColon + 1).trim();
                if (hostPart.isEmpty() || !isValidPortLiteral(portPart)) {
                    return null;
                }
                candidate = hostPart;
            }
        }
        if (candidate.contains(":")) {
            int scopeIdx = candidate.indexOf('%');
            String ipv6Literal = candidate;
            if (scopeIdx >= 0) {
                if (scopeIdx == 0 || scopeIdx == candidate.length() - 1
                        || candidate.indexOf('%', scopeIdx + 1) >= 0) {
                    return null;
                }
                String scopePart = candidate.substring(scopeIdx + 1);
                for (int i = 0; i < scopePart.length(); i++) {
                    if (Character.isWhitespace(scopePart.charAt(i))) {
                        return null;
                    }
                }
                ipv6Literal = candidate.substring(0, scopeIdx);
            }
            byte[] ipv6Bytes = parseIpv6LiteralBytes(ipv6Literal);
            return ipv6Bytes != null ? new ParsedHost(false, ipv6Bytes) : null;
        }
        if (candidate.endsWith("..")) {
            return null;
        }
        String cleanHost = stripSingleTrailingDot(candidate).toLowerCase(Locale.ROOT);
        if (cleanHost.isEmpty()) {
            return null;
        }
        if ("localhost".equals(cleanHost) || cleanHost.endsWith(".localhost")) {
            return new ParsedHost(true, null);
        }
        byte[] ipv4Bytes = parseIpv4LiteralBytes(cleanHost);
        return ipv4Bytes != null ? new ParsedHost(false, ipv4Bytes) : null;
    }

    private static byte[] extractEmbeddedIpv4FromIpv6(byte[] addr) {
        if (addr == null || addr.length != 16) {
            return null;
        }
        // ::ffff:0:0/96 (IPv4-mapped IPv6)
        boolean prefixZeroToNine = true;
        for (int i = 0; i < 10; i++) {
            if (addr[i] != 0) {
                prefixZeroToNine = false;
                break;
            }
        }
        if (prefixZeroToNine && (addr[10] & 0xFF) == 0xFF && (addr[11] & 0xFF) == 0xFF) {
            return new byte[]{addr[12], addr[13], addr[14], addr[15]};
        }
        // 64:ff9b::/96 (NAT64 Well-Known Prefix)
        if ((addr[0] & 0xFF) == 0x00 && (addr[1] & 0xFF) == 0x64
                && (addr[2] & 0xFF) == 0xFF && (addr[3] & 0xFF) == 0x9B) {
            boolean midZero = true;
            for (int i = 4; i < 12; i++) {
                if (addr[i] != 0) {
                    midZero = false;
                    break;
                }
            }
            if (midZero) {
                return new byte[]{addr[12], addr[13], addr[14], addr[15]};
            }
        }
        // 2002::/16 (6to4)
        if ((addr[0] & 0xFF) == 0x20 && (addr[1] & 0xFF) == 0x02) {
            return new byte[]{addr[2], addr[3], addr[4], addr[5]};
        }
        return null;
    }

    private static boolean isLoopbackOrWildcardBytes(byte[] raw) {
        if (raw.length == 4) {
            int b0 = raw[0] & 0xFF;
            return b0 == 0 || b0 == 127;
        }
        if (raw.length == 16) {
            byte[] embedded = extractEmbeddedIpv4FromIpv6(raw);
            if (embedded != null) {
                return isLoopbackOrWildcardBytes(embedded);
            }
            boolean first15Zero = true;
            for (int i = 0; i < 15; i++) {
                if (raw[i] != 0) {
                    first15Zero = false;
                    break;
                }
            }
            return first15Zero && (raw[15] == 0 || raw[15] == 1);
        }
        return false;
    }

    private static boolean isPrivateNetworkBytes(byte[] raw) {
        if (raw.length == 4) {
            int b0 = raw[0] & 0xFF;
            int b1 = raw[1] & 0xFF;
            return b0 == 10
                    || (b0 == 172 && (b1 & 0xF0) == 16)
                    || (b0 == 192 && b1 == 168)
                    || (b0 == 100 && (b1 & 0xC0) == 64);
        }
        if (raw.length == 16) {
            byte[] embedded = extractEmbeddedIpv4FromIpv6(raw);
            if (embedded != null) {
                return isPrivateNetworkBytes(embedded);
            }
            int b0 = raw[0] & 0xFF;
            int b1 = raw[1] & 0xFF;
            // fc00::/7 (ULA) 或 fec0::/10 (Site-Local)
            return (b0 & 0xFE) == 0xFC || (b0 == 0xFE && (b1 & 0xC0) == 0xC0);
        }
        return false;
    }

    private static boolean isMetadataOrSpecialReservedBytes(byte[] raw) {
        if (raw.length == 4) {
            int b0 = raw[0] & 0xFF;
            int b1 = raw[1] & 0xFF;
            int b2 = raw[2] & 0xFF;
            int b3 = raw[3] & 0xFF;
            // 阿里云元数据 100.100.100.200
            if (b0 == 100 && b1 == 100 && b2 == 100 && b3 == 200) {
                return true;
            }
            // 169.254.0.0/16 (Link-Local / AWS & GCP & Azure IMDS)
            if (b0 == 169 && b1 == 254) {
                return true;
            }
            return isInternalOrReservedIpv4(b0, b1, b2, b3)
                    && !isLoopbackOrWildcardBytes(raw)
                    && !isPrivateNetworkBytes(raw);
        }
        if (raw.length == 16) {
            byte[] embedded = extractEmbeddedIpv4FromIpv6(raw);
            if (embedded != null) {
                return isMetadataOrSpecialReservedBytes(embedded);
            }
            // AWS IPv6 IMDS: fd00:ec2::254
            if ((raw[0] & 0xFF) == 0xFD && (raw[1] & 0xFF) == 0x00
                    && (raw[2] & 0xFF) == 0x0E && (raw[3] & 0xFF) == 0xC2
                    && (raw[14] & 0xFF) == 0x02 && (raw[15] & 0xFF) == 0x54) {
                boolean midZero = true;
                for (int i = 4; i < 14; i++) {
                    if (raw[i] != 0) {
                        midZero = false;
                        break;
                    }
                }
                if (midZero) {
                    return true;
                }
            }
            return isInternalOrReservedIpv6(raw)
                    && !isLoopbackOrWildcardBytes(raw)
                    && !isPrivateNetworkBytes(raw);
        }
        return false;
    }

    /**
     * 判定指定网络地址是否为公网可达单播地址（{@link #isInternalOrReservedAddress(InetAddress)} 的严格补集）
     *
     * @param address 待判定 {@link InetAddress} 实例
     * @return 为公网单播地址返回 {@code true}；为内网/保留地址或 {@code null} 返回 {@code false}
     */
    public static boolean isPublicAddress(InetAddress address) {
        return !isInternalOrReservedAddress(address);
    }

    /**
     * 判定指定 IP 字面量字符串是否为公网可达单播地址（{@link #isInternalOrReservedAddress(String)} 的严格补集）
     *
     * @param ipAddress 待判定 IP 字面量字符串
     * @return 为公网单播地址返回 {@code true}；为内网/保留地址、空白或无法解析串返回 {@code false}
     */
    public static boolean isPublicAddress(String ipAddress) {
        return !isInternalOrReservedAddress(ipAddress);
    }

    private static boolean isInternalOrReservedIpv4(int b0, int b1, int b2, int b3) {
        // 0.0.0.0/8 (AnyLocal / "This" Network)
        if (b0 == 0) {
            return true;
        }
        // 10.0.0.0/8 (RFC 1918)
        if (b0 == 10) {
            return true;
        }
        // 100.64.0.0/10 (CGNAT 共享地址段，含阿里云元数据 100.100.100.200)
        if (b0 == 100 && (b1 & 0xC0) == 64) {
            return true;
        }
        // 127.0.0.0/8 (Loopback)
        if (b0 == 127) {
            return true;
        }
        // 169.254.0.0/16 (Link-Local，含云元数据 169.254.169.254)
        if (b0 == 169 && b1 == 254) {
            return true;
        }
        // 172.16.0.0/12 (RFC 1918)
        if (b0 == 172 && (b1 & 0xF0) == 16) {
            return true;
        }
        // 192.0.0.0/24 (IETF Protocol Assignments) & 192.0.2.0/24 (TEST-NET-1)
        if (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) {
            return true;
        }
        // 192.88.99.0/24 (6to4 Relay Anycast，RFC 7526 废弃)
        if (b0 == 192 && b1 == 88 && b2 == 99) {
            return true;
        }
        // 192.168.0.0/16 (RFC 1918)
        if (b0 == 192 && b1 == 168) {
            return true;
        }
        // 198.18.0.0/15 (Benchmarking, RFC 2544)
        if (b0 == 198 && (b1 & 0xFE) == 18) {
            return true;
        }
        // 198.51.100.0/24 (TEST-NET-2)
        if (b0 == 198 && b1 == 51 && b2 == 100) {
            return true;
        }
        // 203.0.113.0/24 (TEST-NET-3)
        if (b0 == 203 && b1 == 0 && b2 == 113) {
            return true;
        }
        // 224.0.0.0/4 (Multicast) & 240.0.0.0/4 (Reserved / 255.255.255.255 Broadcast)
        return b0 >= 224;
    }

    private static boolean isInternalOrReservedIpv6(byte[] addr) {
        if (addr == null || addr.length != 16) {
            return true;
        }

        // 1. IPv4-mapped IPv6 (::ffff:0:0/96) -> 还原内嵌 IPv4 后同口径校验
        boolean prefixZeroToNine = true;
        for (int i = 0; i < 10; i++) {
            if (addr[i] != 0) {
                prefixZeroToNine = false;
                break;
            }
        }
        if (prefixZeroToNine && (addr[10] & 0xFF) == 0xFF && (addr[11] & 0xFF) == 0xFF) {
            return isInternalOrReservedIpv4(
                    addr[12] & 0xFF, addr[13] & 0xFF, addr[14] & 0xFF, addr[15] & 0xFF);
        }

        int b0 = addr[0] & 0xFF;
        int b1 = addr[1] & 0xFF;
        int b2 = addr[2] & 0xFF;
        int b3 = addr[3] & 0xFF;
        int b4 = addr[4] & 0xFF;
        int b5 = addr[5] & 0xFF;

        // 2. NAT64 Well-Known Prefix (64:ff9b::/96) -> 还原内嵌 IPv4 后同口径校验
        if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B) {
            boolean midZero = true;
            for (int i = 4; i < 12; i++) {
                if (addr[i] != 0) {
                    midZero = false;
                    break;
                }
            }
            if (midZero) {
                return isInternalOrReservedIpv4(
                        addr[12] & 0xFF, addr[13] & 0xFF, addr[14] & 0xFF, addr[15] & 0xFF);
            }
        }

        // 3. 拦截所有非全球单播区间（不在 2000::/3 内）
        // 涵盖 ::、::1、::/96、::ffff:0:0:0/96、100::/64、fc00::/7 (ULA)、fe80::/10、fec0::/10、ff00::/8 等
        if ((b0 & 0xE0) != 0x20) {
            return true;
        }

        // 4. 全球单播 2000::/3 内的专用/保留段拦截
        // 2001:0000::/23 (IANA Special-Purpose IPv6 Protocol Assignments，覆盖 Teredo、BMWG、ORCHID/v2、PCP 等)
        if (b0 == 0x20 && b1 == 0x01 && (b2 & 0xFE) == 0x00) {
            return true;
        }
        // 2001:0db8::/32 (Documentation, RFC 3849)
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) {
            return true;
        }
        // 3fff::/20 (Documentation, RFC 9637)
        if (b0 == 0x3F && b1 == 0xFF && (b2 & 0xF0) == 0x00) {
            return true;
        }
        // 2002::/16 (6to4) -> 还原嵌入 IPv4 后同口径校验
        if (b0 == 0x20 && b1 == 0x02) {
            return isInternalOrReservedIpv4(b2, b3, b4, b5);
        }

        return false;
    }

    private static boolean isValidPortLiteral(String portStr) {
        if (portStr == null || portStr.isEmpty() || portStr.length() > 5) {
            return false;
        }
        for (int i = 0; i < portStr.length(); i++) {
            char c = portStr.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        try {
            int port = Integer.parseInt(portStr);
            return port >= 1 && port <= MAX_PORT;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static String stripSingleTrailingDot(String host) {
        if (host.endsWith(".")) {
            return host.substring(0, host.length() - 1);
        }
        return host;
    }

    private static byte[] parseIpv4LiteralBytes(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length < 1 || parts.length > 4) {
            return null;
        }
        long[] values = new long[parts.length];
        for (int i = 0; i < parts.length; i++) {
            long parsed = parseIpv4Segment(parts[i]);
            if (parsed < 0) {
                return null;
            }
            values[i] = parsed;
        }
        byte[] result = new byte[4];
        if (parts.length == 1) {
            long v = values[0];
            if (v > 0xFFFFFFFFL) {
                return null;
            }
            result[0] = (byte) ((v >>> 24) & 0xFF);
            result[1] = (byte) ((v >>> 16) & 0xFF);
            result[2] = (byte) ((v >>> 8) & 0xFF);
            result[3] = (byte) (v & 0xFF);
            return result;
        }
        for (int i = 0; i < parts.length - 1; i++) {
            if (values[i] > 0xFFL) {
                return null;
            }
            result[i] = (byte) values[i];
        }
        long tail = values[parts.length - 1];
        long maxTail = (1L << (8 * (5 - parts.length))) - 1;
        if (tail > maxTail) {
            return null;
        }
        for (int i = parts.length - 1; i < 4; i++) {
            int shift = 8 * (3 - i);
            result[i] = (byte) ((tail >>> shift) & 0xFF);
        }
        return result;
    }

    private static long parseIpv4Segment(String segment) {
        if (segment == null || segment.isEmpty()) {
            return -1L;
        }
        try {
            if (IPV4_HEX_SEGMENT.matcher(segment).matches()) {
                return Long.parseLong(segment.substring(2), 16);
            }
            if (IPV4_OCTAL_SEGMENT.matcher(segment).matches()) {
                return Long.parseLong(segment.substring(1), 8);
            }
            if (IPV4_DECIMAL_SEGMENT.matcher(segment).matches()) {
                return Long.parseLong(segment, 10);
            }
            return -1L;
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static byte[] parseIpv6LiteralBytes(String ip) {
        if (ip == null || ip.isEmpty()) {
            return null;
        }
        String normalized = ip;
        if (ip.contains(".")) {
            int lastColon = ip.lastIndexOf(':');
            if (lastColon < 0) {
                return null;
            }
            byte[] ipv4Suffix = parseStrictDottedIpv4(ip.substring(lastColon + 1));
            if (ipv4Suffix == null) {
                return null;
            }
            String syntheticHex = String.format(Locale.ROOT, "%x:%x",
                    ((ipv4Suffix[0] & 0xFF) << 8) | (ipv4Suffix[1] & 0xFF),
                    ((ipv4Suffix[2] & 0xFF) << 8) | (ipv4Suffix[3] & 0xFF));
            normalized = ip.substring(0, lastColon + 1) + syntheticHex;
        }
        return parsePureIpv6Bytes(normalized);
    }

    private static byte[] parseStrictDottedIpv4(String ipv4) {
        String[] parts = ipv4.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            if (!IPV4_DECIMAL_SEGMENT.matcher(parts[i]).matches()) {
                return null;
            }
            try {
                int val = Integer.parseInt(parts[i], 10);
                if (val < 0 || val > 255) {
                    return null;
                }
                bytes[i] = (byte) val;
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return bytes;
    }

    private static byte[] parsePureIpv6Bytes(String ip) {
        int doubleColonIdx = ip.indexOf("::");
        if (doubleColonIdx >= 0 && ip.indexOf("::", doubleColonIdx + 2) >= 0) {
            return null;
        }
        String[] leftParts;
        String[] rightParts;
        if (doubleColonIdx >= 0) {
            String left = ip.substring(0, doubleColonIdx);
            String right = ip.substring(doubleColonIdx + 2);
            leftParts = left.isEmpty() ? new String[0] : left.split(":", -1);
            rightParts = right.isEmpty() ? new String[0] : right.split(":", -1);
            if (leftParts.length + rightParts.length >= 8) {
                return null;
            }
        } else {
            leftParts = ip.split(":", -1);
            rightParts = new String[0];
            if (leftParts.length != 8) {
                return null;
            }
        }

        byte[] result = new byte[16];
        int offset = 0;
        for (String group : leftParts) {
            if (!writeHextet(group, result, offset)) {
                return null;
            }
            offset += 2;
        }
        if (doubleColonIdx >= 0) {
            int missingGroups = 8 - leftParts.length - rightParts.length;
            offset += missingGroups * 2;
        }
        for (String group : rightParts) {
            if (!writeHextet(group, result, offset)) {
                return null;
            }
            offset += 2;
        }
        return result;
    }

    private static boolean writeHextet(String group, byte[] target, int offset) {
        if (!IPV6_HEXTET_PATTERN.matcher(group).matches()) {
            return false;
        }
        int value = Integer.parseInt(group, 16);
        target[offset] = (byte) ((value >>> 8) & 0xFF);
        target[offset + 1] = (byte) (value & 0xFF);
        return true;
    }
}
