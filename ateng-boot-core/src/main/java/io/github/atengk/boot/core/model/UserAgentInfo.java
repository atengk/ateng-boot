package io.github.atengk.boot.core.model;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.io.Serial;
import java.io.Serializable;

/**
 * 不可变客户端 User-Agent 解析结果契约 Record
 *
 * @param browser        浏览器或客户端名称（如 Chrome、Edge、Firefox、Safari、curl，未知为 Unknown）
 * @param browserVersion 浏览器或客户端版本号（未知为 Unknown）
 * @param os             操作系统名称（如 Windows、macOS、Android、iOS、Linux、HarmonyOS，未知为 Unknown）
 * @param osVersion      操作系统版本号（未知为 Unknown）
 * @param deviceType     设备类型（Desktop、Mobile、Tablet、CLI、Bot 或 Unknown）
 * @param mobile         是否为移动端或平板设备
 * @param rawUserAgent   经过控制字符净化与最大长度截断后的原始 User-Agent 字符串
 * @author Ateng
 * @since 2026-11-22
 */
public record UserAgentInfo(
        String browser,
        String browserVersion,
        String os,
        String osVersion,
        String deviceType,
        boolean mobile,
        String rawUserAgent
) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 未知或无法识别的默认占位值
     */
    public static final String UNKNOWN = "Unknown";

    /**
     * 桌面端设备类型
     */
    public static final String DEVICE_DESKTOP = "Desktop";

    /**
     * 移动手机设备类型
     */
    public static final String DEVICE_MOBILE = "Mobile";

    /**
     * 平板设备类型
     */
    public static final String DEVICE_TABLET = "Tablet";

    /**
     * 命令行或脚本客户端设备类型
     */
    public static final String DEVICE_CLI = "CLI";

    /**
     * 爬虫或自动化机器人设备类型
     */
    public static final String DEVICE_BOT = "Bot";

    public UserAgentInfo {
        browser = normalizeOrUnknown(browser);
        browserVersion = normalizeOrUnknown(browserVersion);
        os = normalizeOrUnknown(os);
        osVersion = normalizeOrUnknown(osVersion);
        deviceType = normalizeOrUnknown(deviceType);
        rawUserAgent = sanitizeRaw(rawUserAgent);
    }

    /**
     * 判断是否为爬虫或自动化机器人客户端
     *
     * @return 若 deviceType 为 Bot 返回 true
     */
    @JsonIgnore
    public boolean isBot() {
        return DEVICE_BOT.equals(deviceType);
    }

    /**
     * 判断是否为桌面端设备
     *
     * @return 若 deviceType 为 Desktop 返回 true
     */
    @JsonIgnore
    public boolean isDesktop() {
        return DEVICE_DESKTOP.equals(deviceType);
    }

    /**
     * 判断是否为平板设备
     *
     * @return 若 deviceType 为 Tablet 返回 true
     */
    @JsonIgnore
    public boolean isTablet() {
        return DEVICE_TABLET.equals(deviceType);
    }

    /**
     * 判断是否为命令行或脚本客户端
     *
     * @return 若 deviceType 为 CLI 返回 true
     */
    @JsonIgnore
    public boolean isCli() {
        return DEVICE_CLI.equals(deviceType);
    }

    /**
     * 判断浏览器、操作系统与设备类型是否全部未知
     *
     * @return 全部为 Unknown 返回 true
     */
    @JsonIgnore
    public boolean isUnknown() {
        return UNKNOWN.equals(browser) && UNKNOWN.equals(os) && UNKNOWN.equals(deviceType);
    }

    /**
     * 构建未知客户端保底解析结果
     *
     * @param rawUserAgent 净化后的原始 User-Agent 字符串
     * @return 保底 UserAgentInfo 实例
     */
    public static UserAgentInfo unknown(String rawUserAgent) {
        return new UserAgentInfo(UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN, false, rawUserAgent);
    }

    /**
     * 构建无输入时的默认未知客户端解析结果
     *
     * @return 保底 UserAgentInfo 实例
     */
    public static UserAgentInfo unknown() {
        return unknown(null);
    }

    private static String normalizeOrUnknown(String value) {
        return (value == null || value.isBlank()) ? UNKNOWN : value.trim();
    }

    private static String sanitizeRaw(String raw) {
        if (raw == null) {
            return null;
        }
        StringBuilder sb = null;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            boolean ctrl = c < 0x20 || c == 0x7F || c == '\u0085' || c == '\u2028' || c == '\u2029';
            if (ctrl) {
                if (sb == null) {
                    sb = new StringBuilder(raw.length());
                    sb.append(raw, 0, i);
                }
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb != null ? sb.toString() : raw;
    }
}
