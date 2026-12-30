package io.github.atengk.boot.excel.util;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Excel 防拍照暗水印生成工具类
 * <p>
 * 基于纯 Java 2D 绘图引擎动态生成 -30° 倾斜旋转（支持自定义角度）、高清晰度且半透明平铺的防伪切片水印图片。
 * 自动按宿主操作系统探测可用中文字体（兼容 Windows 微软雅黑、macOS 苹方、Linux Docker/K8s Noto CJK / 文泉驿 / 思源黑体与逻辑回退），
 * 彻底杜绝容器环境中文字体渲染为方块（□□□）的问题。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
public final class ExcelWatermarkUtil {

    private static final int DEFAULT_WIDTH = 420;
    private static final int DEFAULT_HEIGHT = 280;
    private static final int MIN_DIMENSION = 64;
    private static final int MAX_DIMENSION = 4096;
    private static final float DEFAULT_ALPHA = 0.18f;
    public static final double DEFAULT_ANGLE = -30.0;
    private static final int DEFAULT_FONT_SIZE = 20;

    private static final List<String> CJK_FONT_CANDIDATES = List.of(
            "Microsoft YaHei",
            "微软雅黑",
            "PingFang SC",
            "Noto Sans CJK SC",
            "Noto Sans SC",
            "Source Han Sans SC",
            "WenQuanYi Micro Hei",
            "WenQuanYi Zen Hei",
            "SimHei",
            "SimSun",
            "Arial Unicode MS",
            Font.SANS_SERIF,
            Font.DIALOG
    );

    private static volatile String resolvedFontFamily;

    private ExcelWatermarkUtil() {
    }

    /**
     * 生成默认尺寸与样式的半透明水印图片字节数组 (PNG 格式)
     *
     * @param text 水印文本（例如 {@code "机密 · 张三 (1001) · 2026-10-17"}）
     * @return PNG 图片无损字节数组
     */
    public static byte[] createWatermarkImage(String text) {
        return createWatermarkImage(text, DEFAULT_WIDTH, DEFAULT_HEIGHT, DEFAULT_ALPHA, DEFAULT_ANGLE);
    }

    /**
     * 生成指定倾斜角度的半透明水印图片字节数组 (PNG 格式)
     *
     * @param text  水印文本
     * @param angle 旋转角度（度数，如 -30 / -45）
     * @return PNG 图片无损字节数组
     */
    public static byte[] createWatermarkImage(String text, double angle) {
        return createWatermarkImage(text, DEFAULT_WIDTH, DEFAULT_HEIGHT, DEFAULT_ALPHA, angle);
    }

    /**
     * 生成自定义参数的半透明水印图片字节数组 (PNG 格式)
     *
     * @param text   水印文本（不可为空）
     * @param width  单切片画布宽度（像素，必须位于 [64, 4096]）
     * @param height 单切片画布高度（像素，必须位于 [64, 4096]）
     * @param alpha  透明度（0.0f ~ 1.0f，推荐 0.15f ~ 0.25f）
     * @param angle  旋转角度（有限实数度数，例如 -30 或 -45）
     * @return PNG 图片无损字节数组
     */
    public static byte[] createWatermarkImage(String text, int width, int height, float alpha, double angle) {
        if (text == null || text.isBlank()) {
            return new byte[0];
        }
        if (width < MIN_DIMENSION || width > MAX_DIMENSION) {
            throw new IllegalArgumentException("水印画布宽度 width 必须位于 [" + MIN_DIMENSION + ", " + MAX_DIMENSION + "] 区间，实际为: " + width);
        }
        if (height < MIN_DIMENSION || height > MAX_DIMENSION) {
            throw new IllegalArgumentException("水印画布高度 height 必须位于 [" + MIN_DIMENSION + ", " + MAX_DIMENSION + "] 区间，实际为: " + height);
        }
        if (Double.isNaN(angle) || Double.isInfinite(angle)) {
            throw new IllegalArgumentException("水印旋转角度 angle 必须为有限数值，实际为: " + angle);
        }
        float effectiveAlpha = Float.isNaN(alpha) ? DEFAULT_ALPHA : Math.min(1.0f, Math.max(0.01f, alpha));

        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2d = image.createGraphics();

        try {
            // 1. 设置高质量渲染与文字抗锯齿
            g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2d.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            // 2. 旋转画布
            g2d.rotate(Math.toRadians(angle), width / 2.0, height / 2.0);

            // 3. 设置半透明颜色与跨宿主可用中文字体
            Font font = resolveCapableFont(text);
            g2d.setFont(font);
            g2d.setColor(new Color(128, 128, 128, (int) (effectiveAlpha * 255)));

            // 4. 居中绘制文字
            FontMetrics fontMetrics = g2d.getFontMetrics(font);
            int textWidth = fontMetrics.stringWidth(text);
            int textHeight = fontMetrics.getAscent();

            int x = (width - textWidth) / 2;
            int y = (height + textHeight) / 2;

            g2d.drawString(text, x, y);
        } finally {
            g2d.dispose();
        }

        // 5. 编码为 PNG 格式
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", baos);
            return baos.toByteArray();
        } catch (IOException e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "生成水印图片失败: " + e.getMessage(), e);
        }
    }

    /**
     * 获取当前宿主环境探测到的首选可用中文字体族名称
     *
     * @return 字体族名称
     */
    public static String getResolvedFontFamily() {
        String cached = resolvedFontFamily;
        if (cached != null) {
            return cached;
        }
        String detected = detectAvailableFontFamily();
        resolvedFontFamily = detected;
        return detected;
    }

    private static Font resolveCapableFont(String sampleText) {
        Font preferred = new Font(getResolvedFontFamily(), Font.BOLD, DEFAULT_FONT_SIZE);
        if (preferred.canDisplayUpTo(sampleText) == -1) {
            return preferred;
        }
        for (String candidate : CJK_FONT_CANDIDATES) {
            Font font = new Font(candidate, Font.BOLD, DEFAULT_FONT_SIZE);
            if (font.canDisplayUpTo(sampleText) == -1) {
                return font;
            }
        }
        return preferred;
    }

    private static String detectAvailableFontFamily() {
        try {
            String[] available = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
            Set<String> availableSet = new HashSet<>(available.length * 2);
            for (String family : available) {
                if (family != null) {
                    availableSet.add(family);
                }
            }
            for (String candidate : CJK_FONT_CANDIDATES) {
                if (availableSet.contains(candidate)) {
                    Font font = new Font(candidate, Font.BOLD, DEFAULT_FONT_SIZE);
                    if (font.canDisplay('中')) {
                        return candidate;
                    }
                }
            }
            for (String family : available) {
                if (family != null) {
                    Font font = new Font(family, Font.BOLD, DEFAULT_FONT_SIZE);
                    if (font.canDisplay('中')) {
                        return family;
                    }
                }
            }
        } catch (Throwable ignored) {
            // 无图形环境或字体探测受限时平滑回退至 JDK 逻辑字体
        }
        return Font.DIALOG;
    }
}
