package io.github.atengk.boot.sample.i18n.vo;

/**
 * 异步上下文透传验证响应视图。
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class AsyncLocaleResultVO {

    private String threadName;
    private String locale;
    private String code;
    private String message;

    public AsyncLocaleResultVO() {
    }

    public AsyncLocaleResultVO(String threadName, String locale, String code, String message) {
        this.threadName = threadName;
        this.locale = locale;
        this.code = code;
        this.message = message;
    }

    public String getThreadName() {
        return threadName;
    }

    public void setThreadName(String threadName) {
        this.threadName = threadName;
    }

    public String getLocale() {
        return locale;
    }

    public void setLocale(String locale) {
        this.locale = locale;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
