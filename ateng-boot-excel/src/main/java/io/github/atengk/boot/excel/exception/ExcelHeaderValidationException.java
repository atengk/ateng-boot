package io.github.atengk.boot.excel.exception;

import io.github.atengk.boot.excel.enums.HeaderValidationStrategy;
import lombok.Getter;

import java.util.Collections;
import java.util.List;

/**
 * Excel 导入表头契约校验异常
 * <p>
 * 继承自 {@link ExcelValidationException}（同属 {@code BusinessException} 体系），
 * 当上传的 Excel 表头列名、排列顺序、重复表头或必要列缺失，未满足指定的表头契约策略时抛出。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-20
 */
@Getter
public class ExcelHeaderValidationException extends ExcelValidationException {

    private final HeaderValidationStrategy strategy;
    private final List<String> expectedHeaders;
    private final List<String> actualHeaders;
    private final List<String> missingHeaders;

    public ExcelHeaderValidationException(String message,
                                          HeaderValidationStrategy strategy,
                                          List<String> expectedHeaders,
                                          List<String> actualHeaders,
                                          List<String> missingHeaders) {
        super(message, Collections.emptyList());
        this.strategy = strategy;
        this.expectedHeaders = (expectedHeaders != null) ? Collections.unmodifiableList(expectedHeaders) : Collections.emptyList();
        this.actualHeaders = (actualHeaders != null) ? Collections.unmodifiableList(actualHeaders) : Collections.emptyList();
        this.missingHeaders = (missingHeaders != null) ? Collections.unmodifiableList(missingHeaders) : Collections.emptyList();
    }
}
