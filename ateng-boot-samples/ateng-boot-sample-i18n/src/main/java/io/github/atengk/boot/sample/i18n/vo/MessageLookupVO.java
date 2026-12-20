package io.github.atengk.boot.sample.i18n.vo;

import java.util.List;

/**
 * 单条文案查询响应视图。
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class MessageLookupVO {

    private String code;
    private String locale;
    private String message;
    private List<String> scopes;

    public MessageLookupVO() {
    }

    public MessageLookupVO(String code, String locale, String message, List<String> scopes) {
        this.code = code;
        this.locale = locale;
        this.message = message;
        this.scopes = scopes;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getLocale() {
        return locale;
    }

    public void setLocale(String locale) {
        this.locale = locale;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public List<String> getScopes() {
        return scopes;
    }

    public void setScopes(List<String> scopes) {
        this.scopes = scopes;
    }
}
