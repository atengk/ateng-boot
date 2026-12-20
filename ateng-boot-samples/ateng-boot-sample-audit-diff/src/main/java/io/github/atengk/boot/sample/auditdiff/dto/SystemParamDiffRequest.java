package io.github.atengk.boot.sample.auditdiff.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 系统动态参数与 Map 动态敏感键遮蔽演示请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class SystemParamDiffRequest {

    /**
     * 参数键名
     */
    @NotBlank(message = "参数键不能为空")
    private String paramKey = "sms.gateway.endpoint";

    /**
     * 变更前参数值
     */
    @NotBlank(message = "旧参数值不能为空")
    private String oldValue = "demo-old-param-value";

    /**
     * 变更后参数值
     */
    @NotBlank(message = "新参数值不能为空")
    private String newValue = "demo-new-param-value";

    /**
     * 是否标记为敏感参数（true 时触发防线 3 动态遮蔽输出 ***[PROTECTED]）
     */
    private boolean sensitive = true;

    /**
     * 追加对比的动态扩展 Map（演示 Map 中动态敏感前缀键如 secret.endpoint 触发防线 3 遮蔽，普通键明文保留）
     */
    private Map<String, String> newDynamicMap = createDefaultDynamicMap();

    private static Map<String, String> createDefaultDynamicMap() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("secret.webhookEndpoint", "https://example.invalid/hook-v2");
        map.put("app.region", "cn-hangzhou-b");
        return map;
    }
}
