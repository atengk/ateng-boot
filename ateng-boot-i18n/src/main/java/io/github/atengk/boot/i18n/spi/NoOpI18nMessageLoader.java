package io.github.atengk.boot.i18n.spi;

import java.util.Collections;
import java.util.Locale;
import java.util.Map;

/**
 * 空载默认动态词条加载器
 * 当宿主尚未注册自定义 {@link I18nMessageLoader} Bean 时自动兜底装配，使系统仅依托静态资源与语种协商平稳运行
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class NoOpI18nMessageLoader implements I18nMessageLoader {

    @Override
    public Map<String, String> loadMessages(String scope, Locale locale) {
        return Collections.emptyMap();
    }
}
