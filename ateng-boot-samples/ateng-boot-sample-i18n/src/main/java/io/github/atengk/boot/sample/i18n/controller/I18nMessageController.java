package io.github.atengk.boot.sample.i18n.controller;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.i18n.core.DynamicMessageSource;
import io.github.atengk.boot.i18n.template.I18nTemplate;
import io.github.atengk.boot.sample.i18n.config.InMemoryTenantI18nStore;
import io.github.atengk.boot.sample.i18n.dto.MessageUpdateRequest;
import io.github.atengk.boot.sample.i18n.vo.EffectiveMessagesVO;
import io.github.atengk.boot.sample.i18n.vo.MessageLookupVO;
import jakarta.validation.Valid;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 动态词条查询、多租户叠加、ETag 导出与热失效管理控制器。
 *
 * @author Ateng
 * @since 2026-12-16
 */
@RestController
@RequestMapping("/sample/i18n/messages")
public class I18nMessageController {

    private final I18nTemplate i18nTemplate;
    private final DynamicMessageSource dynamicMessageSource;
    private final InMemoryTenantI18nStore tenantI18nStore;

    public I18nMessageController(I18nTemplate i18nTemplate,
                                 DynamicMessageSource dynamicMessageSource,
                                 InMemoryTenantI18nStore tenantI18nStore) {
        this.i18nTemplate = i18nTemplate;
        this.dynamicMessageSource = dynamicMessageSource;
        this.tenantI18nStore = tenantI18nStore;
    }

    /**
     * 查询单条动态词条（支持多租户优先级覆盖与静态 ResourceBundle 兜底）。
     *
     * @param code     词条编码
     * @param tenantId 可选租户标识
     * @param arg0     可选格式化参数
     * @return 单条词条查询响应
     */
    @GetMapping("/lookup")
    public Result<MessageLookupVO> lookup(@RequestParam String code,
                                          @RequestParam(required = false) String tenantId,
                                          @RequestParam(required = false) String arg0) {
        Object[] args = StringUtils.hasText(arg0) ? new Object[]{arg0} : null;
        return runInOptionalTenant(tenantId, () -> {
            Locale locale = LocaleContextHolder.getLocale();
            List<String> scopes = dynamicMessageSource.resolveEffectiveScopes();
            String message = i18nTemplate.getMessage(code, args, locale);
            return Result.success(new MessageLookupVO(code, locale.toLanguageTag(), message, scopes));
        });
    }

    /**
     * 导出当前生效词典及 ETag 摘要（供前端静态资源增量协商）。
     *
     * @param tenantId 可选租户标识
     * @return 生效词典全集与 ETag 摘要
     */
    @GetMapping("/effective")
    public Result<EffectiveMessagesVO> effective(@RequestParam(required = false) String tenantId) {
        return runInOptionalTenant(tenantId, () -> {
            Locale locale = LocaleContextHolder.getLocale();
            List<String> scopes = dynamicMessageSource.resolveEffectiveScopes();
            Map<String, String> messages = i18nTemplate.getEffectiveMessages(scopes, locale);
            String etag = i18nTemplate.getEtag(locale);
            return Result.success(new EffectiveMessagesVO(scopes, locale.toLanguageTag(), etag, messages));
        });
    }

    /**
     * 在线修改指定作用域与语种下的词条并触发 L1/L2/广播与枚举字典联动失效。
     *
     * @param request 词条更新请求体
     * @return 更新后目标作用域+语种的 ETag
     */
    @PostMapping("/update")
    public Result<String> update(@Valid @RequestBody MessageUpdateRequest request) {
        String scope = i18nTemplate.validateScope(request.getScope());
        Locale locale = i18nTemplate.validateLocaleTag(request.getLocale());
        tenantI18nStore.putMessage(scope, locale, request.getCode(), request.getMessage());
        i18nTemplate.invalidate(scope, locale);
        return Result.success(i18nTemplate.getVersionDigest(List.of(scope), locale));
    }

    /**
     * 清空全量国际化缓存并广播全集群同步失效。
     *
     * @return 操作结果
     */
    @PostMapping("/invalidate-all")
    public Result<Void> invalidateAll() {
        i18nTemplate.invalidateAll();
        return Result.success();
    }

    private <T> T runInOptionalTenant(String tenantId, java.util.function.Supplier<T> supplier) {
        if (StringUtils.hasText(tenantId)) {
            return TenantContextHolder.runWithTenant(tenantId.trim(), supplier);
        }
        return supplier.get();
    }
}
