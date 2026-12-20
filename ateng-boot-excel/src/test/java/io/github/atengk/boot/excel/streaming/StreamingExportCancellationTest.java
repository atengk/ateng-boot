package io.github.atengk.boot.excel.streaming;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.excel.exception.ExcelCancelledException;
import io.github.atengk.boot.excel.model.DemoUser;
import io.github.atengk.boot.excel.util.ExcelUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 流式分页导出取消探针与确定性清理单元测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
@DisplayName("流式导出取消探针与资源清理测试 (#1237)")
class StreamingExportCancellationTest {

    @TempDir
    Path tempDir;

    private Path previousTempDir;

    @AfterEach
    void tearDown() {
        Thread.interrupted();
        if (previousTempDir != null) {
            ExcelUtil.setTempDir(previousTempDir);
            previousTempDir = null;
        }
    }

    private List<DemoUser> mockUsers(long startId, int count) {
        List<DemoUser> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            long id = startId + i;
            list.add(DemoUser.builder()
                    .id(id)
                    .username("用户_" + id)
                    .age(20 + (int) (id % 50))
                    .balance(new BigDecimal("100.00").add(BigDecimal.valueOf(id)))
                    .createTime(new Date())
                    .build());
        }
        return list;
    }

    @Test
    @DisplayName("1. exportByPage(PageResult) 拉取前取消：0 次查库、不写入空表头、不上报 100% 进度")
    void shouldCancelBeforeFirstPageWithoutCreatingHeaderOrProgress100() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AtomicInteger loaderCalls = new AtomicInteger(0);
        List<Integer> progressReports = new ArrayList<>();

        try (StreamingPageExportTemplate<DemoUser> template = new StreamingPageExportTemplate<>(out, DemoUser.class)) {
            template.cancelledChecker(() -> true)
                    .onProgress(progressReports::add);

            assertThatThrownBy(() -> template.exportByPage(pageNo -> {
                loaderCalls.incrementAndGet();
                return null;
            }))
                    .isInstanceOf(ExcelCancelledException.class)
                    .satisfies(ex -> {
                        ExcelCancelledException cancelled = (ExcelCancelledException) ex;
                        assertThat(cancelled.getCode()).isEqualTo(CommonResultCode.CONFLICT.getCode());
                        assertThat(cancelled.getOperation()).isEqualTo(ExcelCancelledException.Operation.EXPORT);
                        assertThat(cancelled.getProcessedRows()).isZero();
                    });

            assertThat(template.isCancelled()).isTrue();
        }

        assertThat(loaderCalls.get()).isZero();
        assertThat(out.toByteArray()).isEmpty();
        assertThat(progressReports).doesNotContain(100);
    }

    @Test
    @DisplayName("2. exportByPage(pageSize, loader) 批间取消：停止后续查库且加密临时缓冲确定性销毁")
    void shouldCancelBetweenPagesAndCleanEncryptionTempFiles() throws Exception {
        previousTempDir = ExcelUtil.getTempDir();
        Path isolatedTemp = tempDir.resolve("excel-temp");
        Files.createDirectories(isolatedTemp);
        ExcelUtil.setTempDir(isolatedTemp);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicInteger loaderCalls = new AtomicInteger(0);
        List<Integer> progressReports = new ArrayList<>();

        try (StreamingPageExportTemplate<DemoUser> template = new StreamingPageExportTemplate<>(out, DemoUser.class)) {
            template.encrypt("Secret#2026")
                    .expectedTotalRows(100)
                    .onProgress(progressReports::add)
                    .cancelledChecker(cancelled::get);

            assertThatThrownBy(() -> template.exportByPage(20, pageNo -> {
                int call = loaderCalls.incrementAndGet();
                if (call == 2) {
                    // 模拟第 2 页查询过程中收到外部取消信号
                    cancelled.set(true);
                }
                return mockUsers((long) (pageNo - 1) * 20 + 1, 20);
            }))
                    .isInstanceOf(ExcelCancelledException.class)
                    .satisfies(ex -> {
                        ExcelCancelledException cancelledEx = (ExcelCancelledException) ex;
                        assertThat(cancelledEx.getOperation()).isEqualTo(ExcelCancelledException.Operation.EXPORT);
                        assertThat(cancelledEx.getProcessedRows()).isEqualTo(20L);
                    });

            assertThat(template.isCancelled()).isTrue();
            assertThat(template.getTotalExportedCount()).isEqualTo(20L);
        }

        // 未执行第 3 页查询，未上报 100%，未输出加密封包，受管临时目录零残留
        assertThat(loaderCalls.get()).isEqualTo(2);
        assertThat(progressReports).doesNotContain(100);
        assertThat(out.toByteArray()).isEmpty();
        try (Stream<Path> files = Files.list(isolatedTemp)) {
            assertThat(files.count()).isZero();
        }
    }

    @Test
    @DisplayName("3. exportByCursor 批间取消：写完首批后立即终止后续游标查询")
    void shouldCancelBetweenCursorBatches() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicInteger cursorCalls = new AtomicInteger(0);

        StreamingPageExportTemplate<DemoUser> template = new StreamingPageExportTemplate<>(out, DemoUser.class);
        template.cancelledChecker(cancelled::get);

        // 刻意不使用 try-with-resources，验证 exportByCursor 取消时自身仍能确定性收尾清理
        assertThatThrownBy(() -> template.exportByCursor(
                0L,
                15,
                (cursor, limit) -> {
                    int call = cursorCalls.incrementAndGet();
                    if (call == 2) {
                        cancelled.set(true);
                    }
                    return mockUsers(cursor + 1, limit);
                },
                DemoUser::getId
        ))
                .isInstanceOf(ExcelCancelledException.class)
                .satisfies(ex -> {
                    ExcelCancelledException cancelledEx = (ExcelCancelledException) ex;
                    assertThat(cancelledEx.getOperation()).isEqualTo(ExcelCancelledException.Operation.EXPORT);
                    assertThat(cancelledEx.getProcessedRows()).isEqualTo(15L);
                });

        assertThat(cursorCalls.get()).isEqualTo(2);
        assertThat(template.isCancelled()).isTrue();
    }

    @Test
    @DisplayName("4. writeBatch 跨 Sheet 途中取消与线程中断信号响应")
    void shouldCancelInsideWriteBatchAndOnThreadInterrupt() {
        // 场景 A：跨 Sheet 切片循环中命中 cancelledChecker
        ByteArrayOutputStream out1 = new ByteArrayOutputStream();
        AtomicInteger checks = new AtomicInteger(0);
        try (StreamingPageExportTemplate<DemoUser> template = new StreamingPageExportTemplate<>(out1, DemoUser.class)) {
            template.maxRowsPerSheet(10)
                    .cancelledChecker(() -> checks.incrementAndGet() >= 3);

            assertThatThrownBy(() -> template.writeBatch(mockUsers(1, 25)))
                    .isInstanceOf(ExcelCancelledException.class)
                    .satisfies(ex -> assertThat(((ExcelCancelledException) ex).getProcessedRows()).isEqualTo(10L));
            assertThat(template.isCancelled()).isTrue();
        }

        // 场景 B：响应当前线程中断标志
        ByteArrayOutputStream out2 = new ByteArrayOutputStream();
        Thread.currentThread().interrupt();
        try (StreamingPageExportTemplate<DemoUser> template = new StreamingPageExportTemplate<>(out2, DemoUser.class)) {
            assertThatThrownBy(() -> template.exportByPage(10, pageNo -> mockUsers(1, 10)))
                    .isInstanceOf(ExcelCancelledException.class)
                    .satisfies(ex -> {
                        ExcelCancelledException ce = (ExcelCancelledException) ex;
                        assertThat(ce.getOperation()).isEqualTo(ExcelCancelledException.Operation.EXPORT);
                        assertThat(ce.getProcessedRows()).isZero();
                    });
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    @DisplayName("5. pageLoader 直接抛出 ExcelCancelledException：置位取消、跳过空表头与加密、不上报 100% 且无临时文件残留")
    void shouldSkipHeaderEncryptionAndProgress100WhenPageLoaderThrowsCancelledException() throws Exception {
        previousTempDir = ExcelUtil.getTempDir();
        Path isolatedTemp = tempDir.resolve("loader-cancel-temp");
        Files.createDirectories(isolatedTemp);
        ExcelUtil.setTempDir(isolatedTemp);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<Integer> progressReports = new ArrayList<>();

        try (StreamingPageExportTemplate<DemoUser> template = new StreamingPageExportTemplate<>(out, DemoUser.class)) {
            template.encrypt("Secret#2026")
                    .expectedTotalRows(100)
                    .onProgress(progressReports::add);

            assertThatThrownBy(() -> template.exportByPage(10, pageNo -> {
                throw new ExcelCancelledException(ExcelCancelledException.Operation.EXPORT, 0L, "数据源主动中止导出");
            }))
                    .isInstanceOf(ExcelCancelledException.class)
                    .satisfies(ex -> {
                        ExcelCancelledException ce = (ExcelCancelledException) ex;
                        assertThat(ce.getOperation()).isEqualTo(ExcelCancelledException.Operation.EXPORT);
                        assertThat(ce.getProcessedRows()).isZero();
                    });

            assertThat(template.isCancelled()).isTrue();
        }

        assertThat(out.toByteArray()).isEmpty();
        assertThat(progressReports).doesNotContain(100);
        try (Stream<Path> files = Files.list(isolatedTemp)) {
            assertThat(files.count()).isZero();
        }
    }
}
