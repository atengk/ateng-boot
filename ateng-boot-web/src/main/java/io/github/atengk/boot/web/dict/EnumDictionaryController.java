package io.github.atengk.boot.web.dict;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.OptionItem;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.web.properties.EnumDictionaryProperties;
import io.github.atengk.boot.web.util.ServletUtil;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 枚举字典只读 HTTP 控制器
 * 统一显式遵循 Result 强类型契约，对外暴露单个枚举查询、批量合并（受 {@code max-batch-size} 上限保护）及全量目录检索端点，
 * 并自动下发 {@code Vary: Accept-Language} 与可选 {@code Cache-Control} 缓存协商头
 *
 * @author Ateng
 * @since 2026-10-28
 */
@RestController
@RequestMapping("${ateng.boot.web.enum.path-prefix:/api/system/enums}")
public class EnumDictionaryController {

    private static final int MAX_ALIAS_LENGTH = 128;

    private final EnumDictionaryRegistry registry;
    private final EnumDictionaryProperties properties;

    public EnumDictionaryController(EnumDictionaryRegistry registry) {
        this(registry, new EnumDictionaryProperties());
    }

    public EnumDictionaryController(EnumDictionaryRegistry registry, EnumDictionaryProperties properties) {
        this.registry = registry;
        this.properties = properties != null ? properties : new EnumDictionaryProperties();
    }

    /**
     * 查询全量已开放的枚举字典元数据目录与选项映射
     *
     * @return 全量枚举字典映射
     */
    @GetMapping
    public Result<Map<String, List<OptionItem<Object>>>> getAll() {
        applyCacheNegotiationHeaders();
        return Result.success(registry.getAllOptions());
    }

    /**
     * 批量查询多个枚举字典的选项映射（GET Query 传参）
     *
     * @param names 枚举别名列表
     * @return 匹配的枚举字典映射
     */
    @GetMapping("/batch")
    public Result<Map<String, List<OptionItem<Object>>>> getBatchGet(
            @RequestParam(value = "names", required = false) List<String> names) {
        validateBatchSize(names);
        applyCacheNegotiationHeaders();
        return Result.success(registry.getBatchOptions(names));
    }

    /**
     * 根据字典别名查询单个枚举的选项列表
     *
     * @param name 枚举别名
     * @return 选项列表
     */
    @GetMapping("/{name}")
    public Result<List<OptionItem<Object>>> getByName(@PathVariable("name") String name) {
        if (!StringUtils.hasText(name) || name.length() > MAX_ALIAS_LENGTH) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "枚举字典别名不能为空且长度不能超过 " + MAX_ALIAS_LENGTH);
        }
        List<OptionItem<Object>> options = registry.getOptions(name);
        if (options == null) {
            throw new BusinessException(CommonResultCode.NOT_FOUND, String.format("未找到名称为 [%s] 的枚举字典", name));
        }
        applyCacheNegotiationHeaders();
        return Result.success(options);
    }

    /**
     * 批量查询多个枚举字典的选项映射（POST Body 传参）
     *
     * @param names 枚举别名列表
     * @return 匹配的枚举字典映射
     */
    @PostMapping("/batch")
    public Result<Map<String, List<OptionItem<Object>>>> getBatchPost(
            @RequestBody(required = false) List<String> names) {
        validateBatchSize(names);
        applyCacheNegotiationHeaders();
        return Result.success(registry.getBatchOptions(names));
    }

    private void validateBatchSize(List<String> names) {
        int maxBatchSize = Math.max(1, properties.getMaxBatchSize());
        if (names != null && names.size() > maxBatchSize) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "单次批量查询枚举字典数量不能超过上限 [" + maxBatchSize + "]");
        }
    }

    private void applyCacheNegotiationHeaders() {
        HttpServletResponse response = ServletUtil.getResponse();
        if (response == null || response.isCommitted()) {
            return;
        }
        String existingVary = response.getHeader(HttpHeaders.VARY);
        if (!StringUtils.hasText(existingVary)) {
            response.setHeader(HttpHeaders.VARY, HttpHeaders.ACCEPT_LANGUAGE);
        } else if (!existingVary.contains(HttpHeaders.ACCEPT_LANGUAGE)) {
            response.addHeader(HttpHeaders.VARY, HttpHeaders.ACCEPT_LANGUAGE);
        }
        if (StringUtils.hasText(properties.getCacheControl()) && !response.containsHeader(HttpHeaders.CACHE_CONTROL)) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, properties.getCacheControl().trim());
        }
    }
}
