package io.github.atengk.boot.excel.hardening;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import io.github.atengk.boot.core.enums.SensitiveType;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.excel.annotation.ExcelImage;
import io.github.atengk.boot.excel.annotation.ExcelSensitive;
import io.github.atengk.boot.excel.exception.ExcelValidationException;
import io.github.atengk.boot.excel.metrics.ExcelMetrics;
import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.github.atengk.boot.excel.properties.ExcelProperties;
import io.github.atengk.boot.excel.properties.ExcelSecurityProperties;
import io.github.atengk.boot.excel.util.ExcelSecurityUtil;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.fesod.sheet.annotation.ExcelProperty;
import org.apache.poi.hssf.record.crypto.Biff8EncryptionKey;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.util.RecordFormatException;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.util.unit.DataSize;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Excel 安全防线、OLE2/.xls 加密精准探测、ZipBomb、SSRF、公式防护与 Web 边界对抗性测试
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("Excel 安全防线与 Web 边界对抗测试")
class ExcelSecurityHardeningTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        ExcelUtil.initProperties(new ExcelProperties());
        ExcelSecurityUtil.restoreZipBombGuardDefaults();
        ExcelMetricsRecorder.Holder.reset();
        Biff8EncryptionKey.setCurrentUserPassword(null);
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SimpleItem {
        @ExcelProperty("名称")
        private String name;
        @ExcelProperty("数量")
        private Integer count;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ImageRow {
        @ExcelProperty("标题")
        private String title;
        @ExcelProperty("图片")
        @ExcelImage(rowHeight = 40)
        private String image;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SensitiveFillRow {
        private String name;
        @ExcelSensitive(SensitiveType.MOBILE_PHONE)
        private String phone;
    }

    @Test
    @DisplayName("未加密普通 .xls 不再误判为加密工作簿且可正常读取")
    void shouldReadUnencryptedXlsWithoutFalsePositive() throws Exception {
        byte[] xlsBytes = createXlsBytes(null);
        assertThat(ExcelSecurityUtil.isEncryptedWorkbook(new ByteArrayInputStream(xlsBytes))).isFalse();

        List<SimpleItem> items = ExcelUtil.read(new ByteArrayInputStream(xlsBytes), SimpleItem.class);
        assertThat(items).hasSize(2);
        assertThat(items.get(0).getName()).isEqualTo("普通XLS商品");
        assertThat(items.get(1).getCount()).isEqualTo(99);

        // 传入冗余密码同样透明放行
        List<SimpleItem> itemsWithPwd = ExcelUtil.read(new ByteArrayInputStream(xlsBytes), SimpleItem.class, "ignored");
        assertThat(itemsWithPwd).hasSize(2);
    }

    @Test
    @DisplayName("加密 .xls (BIFF8 FilePassRecord) 应精准识别并支持正确密码解密读取")
    void shouldDetectAndDecryptEncryptedBiff8Xls() throws Exception {
        byte[] encryptedXls = createXlsBytes("xls-pass-2026");
        assertThat(ExcelSecurityUtil.isEncryptedWorkbook(new ByteArrayInputStream(encryptedXls))).isTrue();

        assertThatThrownBy(() -> ExcelUtil.read(new ByteArrayInputStream(encryptedXls), SimpleItem.class))
                .isInstanceOf(ExcelValidationException.class)
                .hasMessageContaining("已加密");

        assertThatThrownBy(() -> ExcelUtil.read(new ByteArrayInputStream(encryptedXls), SimpleItem.class, "wrong-pass"))
                .isInstanceOf(ExcelValidationException.class);

        List<SimpleItem> items = ExcelUtil.read(new ByteArrayInputStream(encryptedXls), SimpleItem.class, "xls-pass-2026");
        assertThat(items).hasSize(2);
        assertThat(items.get(0).getName()).isEqualTo("普通XLS商品");
    }

    @Test
    @DisplayName("加解密 2MB 阈值双路径：超阈值溢写磁盘临时文件并在完成后确定性物理清理")
    void shouldSpillAndCleanupTempFilesWhenExceedingCryptoThreshold() throws Exception {
        Path managedTemp = tempDir.resolve("crypto-tmp");
        Files.createDirectories(managedTemp);

        ExcelProperties props = new ExcelProperties();
        props.setTempDir(managedTemp.toString());
        props.getSecurity().setCryptoTempThreshold(DataSize.ofBytes(64)); // 强制触发溢写路径
        ExcelUtil.initProperties(props);

        ByteArrayOutputStream encryptedOut = new ByteArrayOutputStream();
        ExcelUtil.export(encryptedOut, List.of(new SimpleItem("溢写测试", 7)), SimpleItem.class, "secret-123");

        List<SimpleItem> readBack = ExcelUtil.read(
                new ByteArrayInputStream(encryptedOut.toByteArray()), SimpleItem.class, "secret-123");
        assertThat(readBack).hasSize(1);
        assertThat(readBack.get(0).getName()).isEqualTo("溢写测试");

        // 断言临时目录无残留任何加密/解密临时文件
        try (var stream = Files.list(managedTemp)) {
            assertThat(stream.toList()).isEmpty();
        }
    }

    @Test
    @DisplayName("上传体积限制、Sheet 数量上限与 ZipBomb 异常转译应精准阻断并记录指标")
    void shouldEnforceUploadSizeSheetCountAndZipBombGuard() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ExcelMetricsRecorder.Holder.set(new ExcelMetrics(registry));

        ExcelSecurityProperties sec = new ExcelSecurityProperties();
        sec.setMaxUploadSize(DataSize.ofBytes(128));
        sec.setMaxSheetCount(2);
        ExcelUtil.setSecurityProperties(sec);

        // 1. 超过 maxUploadSize 直接 Fail-Fast 阻断
        byte[] oversized = new byte[512];
        assertThatThrownBy(() -> ExcelUtil.read(new ByteArrayInputStream(oversized), SimpleItem.class))
                .isInstanceOf(ExcelValidationException.class)
                .hasMessageContaining("超出允许的最大安全限制");

        // 2. 超过 maxSheetCount 直接阻断
        sec.setMaxUploadSize(DataSize.ofMegabytes(10));
        ByteArrayOutputStream multiSheetOut = new ByteArrayOutputStream();
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            wb.createSheet("S1").createRow(0).createCell(0).setCellValue("名称");
            wb.createSheet("S2");
            wb.createSheet("S3");
            wb.write(multiSheetOut);
        }
        assertThatThrownBy(() -> ExcelUtil.read(new ByteArrayInputStream(multiSheetOut.toByteArray()), SimpleItem.class))
                .isInstanceOf(ExcelValidationException.class)
                .hasMessageContaining("工作表数量");

        // 3. ZipBomb 识别与转译（含循环引用保护）
        RuntimeException zipBomb = new RuntimeException("outer", new RecordFormatException("Zip bomb detected! inflate ratio exceeded"));
        assertThat(ExcelSecurityUtil.isZipBombException(zipBomb)).isTrue();
        RuntimeException translated = ExcelSecurityUtil.translateReadException(zipBomb, "读取失败");
        assertThat(translated).isInstanceOf(ExcelValidationException.class).hasMessageContaining("压缩炸弹");

        // 4. 校验安全指标埋点真实计数
        assertThat(registry.get("ateng.excel.security.blocked.total").tag("reason", "size_limit").counter().count()).isEqualTo(1.0d);
        assertThat(registry.get("ateng.excel.security.blocked.total").tag("reason", "sheet_limit").counter().count()).isEqualTo(1.0d);
        assertThat(registry.get("ateng.excel.security.blocked.total").tag("reason", "zip_bomb").counter().count()).isEqualTo(1.0d);
    }

    @Test
    @DisplayName("CWE-1236 公式防御增强：覆盖换行符、前导空格、可选管道符，并在 fill() 模板填充中生效")
    void shouldDefendFormulaVariantsAndTemplateFill() throws Exception {
        assertThat(ExcelSecurityUtil.isFormulaLeading("\n=CMD|' /C calc'!A0")).isTrue();
        assertThat(ExcelSecurityUtil.isFormulaLeading("  =SUM(1,2)")).isTrue();
        assertThat(ExcelSecurityUtil.isFormulaLeading("\u00A0+1+1")).isTrue();
        assertThat(ExcelSecurityUtil.escapeFormulaLeading("  =1+1")).isEqualTo("'  =1+1");
        assertThat(ExcelSecurityUtil.unescapeFormulaLeading("'  =1+1")).isEqualTo("  =1+1");
        // 幂等防二次转译
        assertThat(ExcelSecurityUtil.escapeFormulaLeading("'=1+1")).isEqualTo("'=1+1");
        // 可选管道符 DDE 开关
        assertThat(ExcelSecurityUtil.isFormulaLeading("|calc", false)).isFalse();
        assertThat(ExcelSecurityUtil.isFormulaLeading("|calc", true)).isTrue();
        assertThat(ExcelSecurityUtil.escapeFormulaLeading("|calc", true)).isEqualTo("'|calc");

        // 模板填充 fill() 同时防护公式注入与 @ExcelSensitive 脱敏
        ByteArrayOutputStream templateOut = new ByteArrayOutputStream();
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Sheet1");
            Row r0 = sheet.createRow(0);
            r0.createCell(0).setCellValue("{.name}");
            r0.createCell(1).setCellValue("{.phone}");
            wb.write(templateOut);
        }

        ByteArrayOutputStream filledOut = new ByteArrayOutputStream();
        ExcelUtil.fill(filledOut, new ByteArrayInputStream(templateOut.toByteArray()),
                List.of(new SensitiveFillRow("=HYPERLINK(\"http://evil\")", "13812345678")));

        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(filledOut.toByteArray()))) {
            Row row = wb.getSheetAt(0).getRow(0);
            assertThat(row.getCell(0).getStringCellValue()).startsWith("'=");
            assertThat(row.getCell(1).getStringCellValue()).isEqualTo("138****5678");
        }
    }

    @Test
    @DisplayName("SmartImageConverter 应拦截内网 SSRF、保留纯 Base64 渲染、校验图片魔数并支持 failOnImageError")
    void shouldHardenSmartImageConverterSsrfBase64MagicAndFailMode() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ExcelMetricsRecorder.Holder.set(new ExcelMetrics(registry));

        // 1. 启动本地回环 HTTP 服务提供伪装 HTML（坏魔数）与正常 PNG
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        server.createContext("/fake.png", exchange -> {
            byte[] html = "<html>not a png</html>".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, html.length);
            exchange.getResponseBody().write(html);
            exchange.close();
        });
        server.start();
        try {
            // 1a. 默认禁止内网访问 + 禁止本地文件：内网 URL 应被 SSRF 拦截，但纯 Base64 PNG 必须正常渲染！
            ExcelSecurityProperties sec = new ExcelSecurityProperties();
            sec.setAllowLocalImageFile(false);
            sec.setBlockInternalImageUrls(true);
            ExcelUtil.setSecurityProperties(sec);

            String pureBase64Png = Base64.getEncoder().encodeToString(createSmallPngBytes());
            ByteArrayOutputStream out1 = new ByteArrayOutputStream();
            ExcelUtil.export(out1, List.of(
                    new ImageRow("纯Base64图", pureBase64Png),
                    new ImageRow("SSRF攻击", "http://127.0.0.1:" + port + "/fake.png"),
                    new ImageRow("IPv6映射内网", "http://[::ffff:127.0.0.1]:" + port + "/fake.png")
            ), ImageRow.class);

            try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(out1.toByteArray()))) {
                assertThat(wb.getAllPictures()).hasSize(1); // 仅纯 Base64 图成功渲染
            }
            assertThat(registry.get("ateng.excel.security.blocked.total").tag("reason", "ssrf").counter().count())
                    .isGreaterThanOrEqualTo(2.0d);

            // 1b. 关闭内网限制但开启魔数校验与 failOnImageError=true：HTML 伪装成 .png 必须触发异常
            sec.setBlockInternalImageUrls(false);
            sec.setImageVerifyMagicBytes(true);
            sec.setFailOnImageError(true);
            assertThatThrownBy(() -> ExcelUtil.export(new ByteArrayOutputStream(),
                    List.of(new ImageRow("假图片", "http://127.0.0.1:" + port + "/fake.png")), ImageRow.class))
                    .isInstanceOf(BusinessException.class);
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("ExcelWebUtil 应净化危险文件名、透传 JVM Error、防御循环异常链并前置校验入参")
    void shouldHardenExcelWebUtilSecurityAndErrorBoundaries() {
        // 1. 危险文件名清洗（路径穿越 + CRLF + Windows 保留设备名）
        assertThat(ExcelWebUtil.sanitizeDownloadFileName("../../etc/passwd\r\nSet-Cookie: x=1", ".xlsx"))
                .doesNotContain("..", "/", "\\", "\r", "\n")
                .endsWith(".xlsx");
        assertThat(ExcelWebUtil.sanitizeDownloadFileName("CON", ".csv")).isEqualTo("_CON.csv");
        assertThat(ExcelWebUtil.sanitizeDownloadFileName("../..", ".xlsx")).isEqualTo("export.xlsx");

        // 2. 自循环异常链防无限循环
        RuntimeException cyclicA = new RuntimeException("cycle-a");
        RuntimeException cyclicB = new RuntimeException("cycle-b", cyclicA);
        cyclicA.initCause(cyclicB);
        assertThat(ExcelWebUtil.isClientAbortException(cyclicA)).isFalse();

        // 3. 严禁吞咽 java.lang.Error
        ResponseEntity<StreamingResponseBody> entity = ExcelWebUtil.toResponseEntity("err", out -> {
            throw new AssertionError("模拟致命 Error");
        });
        assertThatThrownBy(() -> entity.getBody().writeTo(new ByteArrayOutputStream()))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("模拟致命 Error");

        // 4. clazz 为空时必须在写入 HTTP 响应头之前 Fail-Fast
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThatThrownBy(() -> ExcelWebUtil.export(response, "report", List.of(), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION)).isNull();
    }

    @Test
    @DisplayName("SmartImageConverter 应通过延迟连接 IP Pinning 正常下载 HTTPS 图片不触发 Already connected")
    void shouldDownloadHttpsImageViaDeferredPinnedSslSocket() throws Exception {
        Path p12Path = tempDir.resolve("test-https.p12");
        String storePass = "changeit123";
        String keytoolBin = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process proc = new ProcessBuilder(
                keytoolBin, "-genkeypair", "-alias", "localhost",
                "-keyalg", "RSA", "-keysize", "2048",
                "-storetype", "PKCS12", "-keystore", p12Path.toString(),
                "-storepass", storePass, "-keypass", storePass,
                "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1",
                "-validity", "2"
        ).redirectErrorStream(true).start();
        int exit = proc.waitFor();
        assertThat(exit).as("keytool 应成功生成临时测试证书").isEqualTo(0);

        java.security.KeyStore ks = java.security.KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(p12Path)) {
            ks.load(in, storePass.toCharArray());
        }
        var kmf = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, storePass.toCharArray());
        var tmf = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ks);
        var sslContext = javax.net.ssl.SSLContext.getInstance("TLS");
        sslContext.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);

        byte[] pngBytes = createSmallPngBytes();
        HttpsServer httpsServer = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpsServer.setHttpsConfigurator(new HttpsConfigurator(sslContext));
        httpsServer.createContext("/logo.png", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "image/png");
            exchange.sendResponseHeaders(200, pngBytes.length);
            exchange.getResponseBody().write(pngBytes);
            exchange.close();
        });
        httpsServer.start();

        var previousFactory = javax.net.ssl.HttpsURLConnection.getDefaultSSLSocketFactory();
        try {
            javax.net.ssl.HttpsURLConnection.setDefaultSSLSocketFactory(sslContext.getSocketFactory());
            ExcelSecurityProperties sec = new ExcelSecurityProperties();
            sec.setBlockInternalImageUrls(false);
            sec.setImageVerifyMagicBytes(true);
            sec.setFailOnImageError(true);
            ExcelUtil.setSecurityProperties(sec);

            int httpsPort = httpsServer.getAddress().getPort();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ExcelUtil.export(out, List.of(new ImageRow("HTTPS测试图", "https://localhost:" + httpsPort + "/logo.png")), ImageRow.class);
            try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(out.toByteArray()))) {
                assertThat(wb.getAllPictures()).hasSize(1);
            }
        } finally {
            javax.net.ssl.HttpsURLConnection.setDefaultSSLSocketFactory(previousFactory);
            httpsServer.stop(0);
        }
    }

    @Test
    @DisplayName("openTempPlainBuffer 应按 crypto-temp-threshold 执行内存快路径与溢出落盘并确定性清理")
    void shouldUseMemoryFastPathAndSpillForTempPlainBuffer() throws Exception {
        Path isolatedTemp = tempDir.resolve("enc-spill-dir");
        Files.createDirectories(isolatedTemp);
        ExcelProperties props = new ExcelProperties();
        props.setTempDir(isolatedTemp.toString());
        props.getSecurity().setCryptoTempThreshold(DataSize.ofKilobytes(2));
        ExcelUtil.initProperties(props);

        // 1. 小于阈值（1KB 有效工作簿或普通明文验证）：内存快路径不创建磁盘临时文件
        ByteArrayOutputStream smallPlain = new ByteArrayOutputStream();
        ExcelUtil.export(smallPlain, List.of(new SimpleItem("小文件", 1)), SimpleItem.class);
        byte[] smallBytes = smallPlain.toByteArray();

        props.getSecurity().setCryptoTempThreshold(DataSize.ofKilobytes(64));
        ByteArrayOutputStream encSmall = new ByteArrayOutputStream();
        try (var buf = ExcelSecurityUtil.openTempPlainBuffer(encSmall, "p1", "mem-fast-")) {
            buf.targetOutputStream().write(smallBytes);
            try (var files = Files.list(isolatedTemp)) {
                assertThat(files.toList()).isEmpty();
            }
            buf.encryptToTarget();
        }
        assertThat(ExcelSecurityUtil.isEncryptedWorkbook(new ByteArrayInputStream(encSmall.toByteArray()))).isTrue();

        // 2. 超过阈值（设阈值 1KB < smallBytes 长度）：溢出至受管临时文件并在 close() 物理销毁
        props.getSecurity().setCryptoTempThreshold(DataSize.ofKilobytes(1));
        ByteArrayOutputStream encSpill = new ByteArrayOutputStream();
        try (var buf = ExcelSecurityUtil.openTempPlainBuffer(encSpill, "p2", "disk-spill-")) {
            buf.targetOutputStream().write(smallBytes);
            try (var files = Files.list(isolatedTemp)) {
                assertThat(files.toList()).hasSize(1);
            }
            buf.encryptToTarget();
        }
        try (var files = Files.list(isolatedTemp)) {
            assertThat(files.toList()).isEmpty();
        }
        assertThat(ExcelSecurityUtil.isEncryptedWorkbook(new ByteArrayInputStream(encSpill.toByteArray()))).isTrue();
    }

    private static byte[] createXlsBytes(String password) throws IOException {
        try (HSSFWorkbook wb = new HSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Sheet1");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("名称");
            header.createCell(1).setCellValue("数量");

            Row r1 = sheet.createRow(1);
            r1.createCell(0).setCellValue("普通XLS商品");
            r1.createCell(1).setCellValue(12);

            Row r2 = sheet.createRow(2);
            r2.createCell(0).setCellValue("第二件商品");
            r2.createCell(1).setCellValue(99);

            if (password != null) {
                Biff8EncryptionKey.setCurrentUserPassword(password);
                wb.writeProtectWorkbook(password, "ateng");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            return out.toByteArray();
        } finally {
            Biff8EncryptionKey.setCurrentUserPassword(null);
        }
    }

    private static byte[] createSmallPngBytes() throws IOException {
        BufferedImage img = new BufferedImage(12, 12, BufferedImage.TYPE_INT_ARGB);
        var g = img.createGraphics();
        g.setColor(Color.BLUE);
        g.fillRect(0, 0, 12, 12);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
