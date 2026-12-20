package io.github.atengk.boot.sample.i18n.vo;

import java.util.List;
import java.util.Map;

/**
 * 生效字典包响应视图。
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class EffectiveMessagesVO {

    private List<String> scopes;
    private String locale;
    private String etag;
    private Map<String, String> messages;

    public EffectiveMessagesVO() {
    }

    public EffectiveMessagesVO(List<String> scopes, String locale, String etag, Map<String, String> messages) {
        this.scopes = scopes;
        this.locale = locale;
        this.etag = etag;
        this.messages = messages;
    }

    public List<String> getScopes() {
        return scopes;
    }

    public void setScopes(List<String> scopes) {
        this.scopes = scopes;
    }

    public String getLocale() {
        return locale;
    }

    public void setLocale(String locale) {
        this.locale = locale;
    }

    public String getEtag() {
        return etag;
    }

    public void setEtag(String etag) {
        this.etag = etag;
    }

    public Map<String, String> getMessages() {
        return messages;
    }

    public void setMessages(Map<String, String> messages) {
        this.messages = messages;
    }
}
