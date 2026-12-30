package io.github.atengk.boot.web.handler;

import java.io.Serializable;

/**
 * 结构化字段校验错误不可变记录模型
 * 仅在显式开启 {@code ateng.boot.web.exception.include-validation-details=true} 时随 {@code Result.data} 返回
 *
 * @param field   出错字段路径或参数名称
 * @param message 校验失败提示文案（已适配多语言解析）
 * @author Ateng
 * @since 2026-12-25
 */
public record FieldValidationError(String field, String message) implements Serializable {
}
