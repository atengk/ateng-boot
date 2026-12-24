package io.github.atengk.boot.wechat.mp.model;

import io.github.atengk.boot.wechat.mp.enums.WechatMpEnvVersion;
import io.github.atengk.boot.wechat.mp.exception.WechatMpException;
import io.github.atengk.boot.wechat.mp.exception.WechatMpResultCode;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import lombok.experimental.Accessors;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 微信小程序无限制小程序码（{@code getwxacodeunlimit}）请求参数模型
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Data
@Accessors(chain = true)
public class WechatMpQrCodeRequest {

    private static final int MAX_SCENE_LENGTH = 32;
    private static final int MIN_WIDTH = 280;
    private static final int MAX_WIDTH = 1280;
    private static final Pattern SCENE_PATTERN = Pattern.compile("^[0-9a-zA-Z!#$&'()*+,/:;=?@\\-._~]{1,32}$");

    /**
     * 最大 32 个可见字符（必填），仅支持微信官方允许字符集
     */
    private String scene;

    /**
     * 已发布小程序页面路径（可选），非空时严禁以 '/' 开头或包含 '?'
     */
    private String page;

    /**
     * 是否检查 page 是否存在（可选）
     */
    private Boolean checkPath;

    /**
     * 目标小程序版本（可选，默认正式版）
     */
    private WechatMpEnvVersion envVersion;

    /**
     * 二维码宽度，单位 px，区间 [280, 1280]
     */
    private Integer width;

    /**
     * 是否自动配置线条颜色（可选）
     */
    private Boolean autoColor;

    /**
     * 自定义 RGB 线条颜色（可选，autoColor=false 时生效）
     */
    private RgbColor lineColor;

    /**
     * 是否需要透明底色（可选）
     */
    private Boolean isHyaline;

    public static WechatMpQrCodeRequest of(String scene) {
        return new WechatMpQrCodeRequest().setScene(scene);
    }

    /**
     * 执行微信小程序码协议前置参数校验
     */
    public void validate() {
        if (scene == null || scene.isEmpty() || scene.length() > MAX_SCENE_LENGTH
                || !SCENE_PATTERN.matcher(scene).matches()) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER,
                    "小程序码 scene 必须为 1 ~ 32 位微信允许的可见合法字符");
        }
        if (width != null && (width < MIN_WIDTH || width > MAX_WIDTH)) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER,
                    "小程序码 width 必须在 280 ~ 1280 px 之间，当前值: " + width);
        }
        if (page != null && !page.isBlank()) {
            if (page.startsWith("/")) {
                throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER,
                        "小程序码 page 路径禁止以 '/' 开头");
            }
            if (page.contains("?")) {
                throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER,
                        "小程序码 page 路径禁止包含查询参数 '?'，参数请放入 scene");
            }
        }
    }

    /**
     * 转为微信 {@code getwxacodeunlimit} JSON 请求体映射
     *
     * @return 请求体 Map
     */
    public Map<String, Object> toWechatPayloadMap() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("scene", scene);
        if (page != null && !page.isBlank()) {
            payload.put("page", page);
        }
        if (checkPath != null) {
            payload.put("check_path", checkPath);
        }
        if (envVersion != null) {
            payload.put("env_version", envVersion.getCode());
        }
        if (width != null) {
            payload.put("width", width);
        }
        if (autoColor != null) {
            payload.put("auto_color", autoColor);
        }
        if (lineColor != null) {
            payload.put("line_color", lineColor.toMap());
        }
        if (isHyaline != null) {
            payload.put("is_hyaline", isHyaline);
        }
        return payload;
    }

    /**
     * 不可变 RGB 颜色值模型（各分量取值范围 0 ~ 255）
     */
    @Getter
    @EqualsAndHashCode
    @ToString
    public static final class RgbColor {

        private final int r;
        private final int g;
        private final int b;

        public RgbColor(int r, int g, int b) {
            this.r = validateChannel("r", r);
            this.g = validateChannel("g", g);
            this.b = validateChannel("b", b);
        }

        public static RgbColor of(int r, int g, int b) {
            return new RgbColor(r, g, b);
        }

        private static int validateChannel(String name, int value) {
            if (value < 0 || value > 255) {
                throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER,
                        "小程序码 lineColor 分量 [" + name + "] 必须在 0 ~ 255 之间，当前值: " + value);
            }
            return value;
        }

        Map<String, Integer> toMap() {
            Map<String, Integer> map = new LinkedHashMap<>(3);
            map.put("r", r);
            map.put("g", g);
            map.put("b", b);
            return map;
        }
    }
}
