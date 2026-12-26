package io.github.atengk.boot.storage.properties;

import lombok.Data;
import org.springframework.util.unit.DataSize;

import java.util.Collections;
import java.util.Set;

/**
 * 存储安全防卫与魔数特征嗅探配置属性
 *
 * @author Ateng
 * @since 2026-10-18
 */
@Data
public class StorageGuardProperties {

    /**
     * 是否开启文件安全防卫与魔数嗅探拦截（默认 false）
     */
    private boolean enabled = false;

    /**
     * 是否开启严格魔数强校验（默认 false）
     * 开启时：所有已知二进制格式其内容特征必须与扩展名绝对吻合；
     * 未开启时：依然强制阻断可执行文件或脚本伪装成文档/图片的恶意上传
     */
    private boolean strictMagicCheck = false;

    /**
     * 允许上传的文件扩展名白名单集合（空集合表示不限制白名单）
     */
    private Set<String> allowedExtensions = Collections.emptySet();

    /**
     * 禁止上传的文件扩展名黑名单集合（优先于白名单一票否决，与内置高危可执行后缀并集生效）
     */
    private Set<String> disallowedExtensions = Collections.emptySet();

    /**
     * 单文件允许写入的最大容量上限（默认不限制，仅在配置正值且开启 guard.enabled 时拦截并抛出 40020）
     */
    private DataSize maxFileSize;

    /**
     * 是否拦截包含主动脚本或外链载荷的恶意 SVG 矢量文件（默认 true，仅在 guard.enabled=true 时生效）
     * 拦截 {@code <script}、{@code on*=} 事件属性、{@code javascript:}、{@code vbscript:}、{@code data:text/html}、
     * {@code <foreignObject}、{@code <iframe}、{@code <embed}、{@code <object} 等 XSS 攻击载体
     */
    private boolean blockActiveSvg = true;

    /**
     * 恶意 SVG 全内容扫描的最大体积上限（默认 2MB；单个 SVG 超过此阈值时按 Fail-Closed 策略直接拒收并抛出 40011）
     */
    private DataSize maxSvgInspectSize = DataSize.ofMegabytes(2);

    /**
     * 是否在分片上传合并（{@code completeChunkedUpload}）后复核最终对象大小、魔数特征与恶意 SVG（默认 true，仅在 guard.enabled=true 时生效）
     * 复核不通过时自动清理已落盘脏对象并抛出 40010 / 40011 / 40020
     */
    private boolean inspectChunkedComplete = true;
}
