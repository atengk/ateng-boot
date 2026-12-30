package io.github.atengk.boot.sample.wechat.mp.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.wechat.mp.config.InMemoryTenantWechatMpConfigProvider;
import io.github.atengk.boot.sample.wechat.mp.config.SampleWechatMpEvictEventListener;
import io.github.atengk.boot.sample.wechat.mp.dto.AppEvictRequest;
import io.github.atengk.boot.sample.wechat.mp.dto.DynamicAppUpsertRequest;
import io.github.atengk.boot.sample.wechat.mp.vo.AppMetadataVO;
import io.github.atengk.boot.sample.wechat.mp.vo.ConfigEvictEventVO;
import io.github.atengk.boot.wechat.mp.exception.WechatMpException;
import io.github.atengk.boot.wechat.mp.exception.WechatMpResultCode;
import io.github.atengk.boot.wechat.mp.model.WechatMpAppConfig;
import io.github.atengk.boot.wechat.mp.template.WechatMpTemplate;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 微信小程序多应用路由、动态配置 SPI 与集群热驱逐管理领域控制器
 * 所有出参严禁暴露 {@code appSecret} 明文
 *
 * @author Ateng
 * @since 2026-12-24
 */
@RestController
@RequestMapping("/sample/wechat-mp/apps")
@RequiredArgsConstructor
public class WechatMpTenantAppController {

    private final WechatMpTemplate wechatMpTemplate;
    private final InMemoryTenantWechatMpConfigProvider tenantConfigProvider;
    private final SampleWechatMpEvictEventListener evictEventListener;

    /**
     * 判断指定 AppKey 是否存在于静态配置或动态 SPI 中
     */
    @GetMapping("/exists")
    public Result<Boolean> exists(@RequestParam String appKey) {
        return Result.success(wechatMpTemplate.hasApp(appKey));
    }

    /**
     * 按微信平台 AppId 反向解析应用元数据（无明文密钥）
     */
    @GetMapping("/resolve-by-appid")
    public Result<AppMetadataVO> resolveByAppId(@RequestParam String appId) {
        WechatMpAppConfig config = wechatMpTemplate.resolveAppConfigByAppId(appId);
        return Result.success(toMetadata(config));
    }

    /**
     * 在内存租户配置源新增或更新动态小程序配置，并按需触发热驱逐
     */
    @PostMapping("/dynamic/upsert")
    public Result<AppMetadataVO> upsertDynamicApp(@Valid @RequestBody DynamicAppUpsertRequest request) {
        WechatMpAppConfig config = WechatMpAppConfig.of(
                request.getAppKey().trim(),
                request.getAppId().trim(),
                request.getAppSecret(),
                request.isEnabled()
        );
        tenantConfigProvider.upsert(config);
        if (request.isEvictCache()) {
            wechatMpTemplate.evictConfig(config.getAppKey(), true);
        }
        return Result.success(toMetadata(config));
    }

    /**
     * 按 AppKey 触发动态配置热驱逐并可选联动失效访问令牌
     */
    @PostMapping("/evict")
    public Result<Void> evictByKey(@RequestBody AppEvictRequest request) {
        if (request == null || !StringUtils.hasText(request.getAppKey())) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER, "驱逐请求 appKey 不能为空");
        }
        wechatMpTemplate.evictConfig(request.getAppKey().trim(), request.isEvictAccessToken());
        return Result.success();
    }

    /**
     * 按微信平台 AppId 反向触发动态配置热驱逐并联动失效访问令牌
     */
    @PostMapping("/evict-by-appid")
    public Result<Void> evictByAppId(@RequestBody AppEvictRequest request) {
        if (request == null || !StringUtils.hasText(request.getAppId())) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER, "驱逐请求 appId 不能为空");
        }
        wechatMpTemplate.evictByAppId(request.getAppId().trim());
        return Result.success();
    }

    /**
     * 全量清空动态配置正负缓存（保留静态 YAML 配置）
     */
    @PostMapping("/evict-all")
    public Result<Void> evictAllDynamic() {
        wechatMpTemplate.evictAllDynamicConfigs();
        return Result.success();
    }

    /**
     * 查询最近捕获的零凭据配置热驱逐领域事件
     */
    @GetMapping("/evict-events")
    public Result<List<ConfigEvictEventVO>> listEvictEvents() {
        return Result.success(evictEventListener.getRecentEvents());
    }

    private static AppMetadataVO toMetadata(WechatMpAppConfig config) {
        return AppMetadataVO.builder()
                .appKey(config.getAppKey())
                .appId(config.getAppId())
                .enabled(config.isEnabled())
                .secretConfigured(StringUtils.hasText(config.getAppSecret()))
                .build();
    }
}
