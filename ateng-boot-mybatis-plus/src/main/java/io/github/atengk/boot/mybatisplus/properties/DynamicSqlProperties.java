package io.github.atengk.boot.mybatisplus.properties;

import org.springframework.validation.Errors;

import java.util.ArrayList;
import java.util.List;

/**
 * 外部动态 SQL 增强配置属性
 * 提供外部动态 SQL 引擎全局开关、{@code <script>} 容错包裹、外部资源扫描路径与类加载安全白名单配置。
 *
 * @author Ateng
 * @since 2026-10-18
 */
public class DynamicSqlProperties {

    /**
     * 是否启用外部动态 SQL 增强引擎（默认 false，按需开启）
     */
    private boolean enabled = false;

    /**
     * 是否自动为未包裹 {@code <script>} 根标签的动态 SQL 进行容错包裹（默认 true）
     */
    private boolean autoScriptWrap = true;

    /**
     * 默认内置 Resource 加载器扫描的 XML 脚本路径清单
     */
    private List<String> locations = new ArrayList<>(List.of("classpath*:dynamic-sql/**/*.xml"));

    /**
     * 外部 XML 中 {@code resultType} 允许加载的包前缀白名单（为空表示仅允许 JDK 基础/集合类型与常规类，
     * 配置后强制仅放行白名单包前缀与 {@code java.*}，防不可信外部 XML 触发任意类静态初始化）
     */
    private List<String> allowedResultTypePackages = new ArrayList<>();

    /**
     * 外部 XML 加载或解析失败时是否快速失败抛出异常（默认 false 保持容错降级，生产严格场景可设为 true）
     */
    private boolean failFastOnLoadError = false;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isAutoScriptWrap() {
        return autoScriptWrap;
    }

    public void setAutoScriptWrap(boolean autoScriptWrap) {
        this.autoScriptWrap = autoScriptWrap;
    }

    public List<String> getLocations() {
        return locations;
    }

    public void setLocations(List<String> locations) {
        this.locations = (locations != null) ? new ArrayList<>(locations) : new ArrayList<>();
    }

    public List<String> getAllowedResultTypePackages() {
        return allowedResultTypePackages;
    }

    public void setAllowedResultTypePackages(List<String> allowedResultTypePackages) {
        this.allowedResultTypePackages = (allowedResultTypePackages != null)
                ? new ArrayList<>(allowedResultTypePackages)
                : new ArrayList<>();
    }

    public boolean isFailFastOnLoadError() {
        return failFastOnLoadError;
    }

    public void setFailFastOnLoadError(boolean failFastOnLoadError) {
        this.failFastOnLoadError = failFastOnLoadError;
    }

    /**
     * 执行启动期配置合法性校验
     *
     * @param prefix 嵌套属性路径前缀
     * @param errors Spring 校验错误收集器
     */
    public void validate(String prefix, Errors errors) {
        if (locations != null) {
            for (int i = 0; i < locations.size(); i++) {
                String loc = locations.get(i);
                if (loc == null || loc.isBlank()) {
                    errors.rejectValue(prefix + ".locations[" + i + "]", "blank.invalid",
                            "外部动态 SQL 扫描路径不能为空白字符串");
                }
            }
        }
        if (allowedResultTypePackages != null) {
            for (int i = 0; i < allowedResultTypePackages.size(); i++) {
                String pkg = allowedResultTypePackages.get(i);
                if (pkg == null || pkg.isBlank()) {
                    errors.rejectValue(prefix + ".allowedResultTypePackages[" + i + "]", "blank.invalid",
                            "允许的 resultType 包前缀白名单不能为空白字符串");
                }
            }
        }
    }
}
