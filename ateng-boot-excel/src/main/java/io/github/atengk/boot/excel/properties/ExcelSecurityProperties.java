package io.github.atengk.boot.excel.properties;

import lombok.Data;
import org.springframework.util.unit.DataSize;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Excel 安全防护、压缩炸弹防御、图片 SSRF 防护与公式注入防御配置属性
 *
 * @author Ateng
 * @since 2026-10-20
 */
@Data
public class ExcelSecurityProperties {

    /**
     * 是否开启公式注入安全防御（默认开启，导出时对以 =, +, -, @, \t, \r, \n 及前导空白+触发符开头的字符串前置单引号，导入时自动逆向还原）
     */
    private boolean formulaProtection = true;

    /**
     * 模板填充（{@code ExcelUtil.fill}）路径是否默认开启公式注入防护与敏感字段脱敏（默认 true）
     */
    private boolean formulaProtectionInFill = true;

    /**
     * 是否将管道符 {@code |} 纳入公式/DDE 注入触发字符（默认 false，高敏环境可显式开启）
     */
    private boolean formulaProtectionPipeChar = false;

    /**
     * 是否启用 Apache POI {@code ZipSecureFile} 压缩炸弹防线（默认 true）
     */
    private boolean zipBombGuardEnabled = true;

    /**
     * Zip 压缩炸弹最小允许压缩比阈值（默认 0.01，即最多允许 100 倍膨胀；合法极高压缩比大表可适当调小如 0.001）
     */
    private double minInflateRatio = 0.01d;

    /**
     * 单个 Zip 解压条目最大允许字节数（默认 256MB）
     */
    private DataSize maxEntrySize = DataSize.ofMegabytes(256);

    /**
     * 单个 XML 文本节点最大允许字符数（默认 10,485,760）
     */
    private long maxTextSize = 10_485_760L;

    /**
     * 读取/上传 Excel 文件允许的最大字节容量上限（默认 50MB；设为 0 表示不限制）
     */
    private DataSize maxUploadSize = DataSize.ofMegabytes(50);

    /**
     * 单工作簿最大允许解析的 Sheet 数量上限（默认 100；设为 0 表示不限制）
     */
    private int maxSheetCount = 100;

    /**
     * 工作簿加解密内存/磁盘阈值（默认 2MB；低于该阈值走堆内快路径，超出时自动切换受管临时文件防堆内存翻倍）
     */
    private DataSize cryptoTempThreshold = DataSize.ofMegabytes(2);

    /**
     * 单张多媒体图片最大允许字节容量（默认 10MB，防止超大图片或恶意分块响应导致 OOM）
     */
    private DataSize maxImageSize = DataSize.ofMegabytes(10);

    /**
     * 远程图片 HTTP 连接超时时间（默认 3s）
     */
    private Duration imageConnectTimeout = Duration.ofSeconds(3);

    /**
     * 远程图片 HTTP 读取超时时间（默认 10s）
     */
    private Duration imageReadTimeout = Duration.ofSeconds(10);

    /**
     * 是否拦截内网、环回地址与云元数据链路本地地址的图片 URL（默认 true，防御 SSRF）
     */
    private boolean blockInternalImageUrls = true;

    /**
     * 允许下载远程图片的域名白名单（留空时不按域名白名单拦截、仅执行 SSRF 内网封锁；非空时支持精确域名与 {@code *.domain.com} 通配，同时精确域名将同步桥接至 Fesod {@code UrlImageConverter}）
     */
    private List<String> allowedImageDomains = new ArrayList<>();

    /**
     * 远程图片下载是否绕过 JVM 系统代理直连（默认 true，强制 {@code Proxy.NO_PROXY} 防止通过内网正向代理绕过 SSRF 防线）
     */
    private boolean imageUseNoProxy = true;

    /**
     * 是否对远程/本地/Base64 加载的图片字节强制校验合法图片文件头魔数（默认 true，阻断将 HTML/JSON/脚本伪装为图片）
     */
    private boolean imageVerifyMagicBytes = true;

    /**
     * 图片加载失败或被安全策略拦截时是否直接失败中断导出（默认 false，降级为经公式注入转译的安全文本）
     */
    private boolean failOnImageError = false;

    /**
     * 是否允许从本地文件系统加载 @ExcelImage 本地路径图片（默认 true）
     */
    private boolean allowLocalImageFile = true;

    /**
     * 本地图片允许访问的受管基目录（留空则仅阻断路径穿越与系统敏感目录；配置后强制校验路径位于该基目录下）
     */
    private String allowedImageBaseDir;
}
