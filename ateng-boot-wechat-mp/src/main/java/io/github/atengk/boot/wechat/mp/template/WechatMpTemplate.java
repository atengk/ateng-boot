package io.github.atengk.boot.wechat.mp.template;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.atengk.boot.wechat.mp.exception.WechatMpException;
import io.github.atengk.boot.wechat.mp.exception.WechatMpResultCode;
import io.github.atengk.boot.wechat.mp.http.WechatMpHttpClient;
import io.github.atengk.boot.wechat.mp.model.WechatMpAppConfig;
import io.github.atengk.boot.wechat.mp.model.WechatMpSessionResult;
import io.github.atengk.boot.wechat.mp.registry.WechatMpConfigRegistry;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 微信小程序服务端编程式对称主门面
 * 封装多应用防串号路由与微信核心协议调用，严格解耦业务持久化与控制器
 *
 * @author Ateng
 * @since 2026-12-24
 */
public class WechatMpTemplate {

    private static final String PATH_CODE2SESSION = "/sns/jscode2session";

    private final WechatMpConfigRegistry configRegistry;
    private final WechatMpHttpClient httpClient;

    public WechatMpTemplate(WechatMpConfigRegistry configRegistry, WechatMpHttpClient httpClient) {
        if (configRegistry == null || httpClient == null) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                    "WechatMpConfigRegistry 与 WechatMpHttpClient 不能为空");
        }
        this.configRegistry = configRegistry;
        this.httpClient = httpClient;
    }

    /**
     * 使用默认小程序应用（{@code defaultAppKey}）执行 {@code jscode2session} 登录换码
     *
     * @param jsCode 前端 wx.login() 获取的一次性 JsCode
     * @return 登录换码结果（内存中保留明文 sessionKey，toString 强制掩码）
     */
    public WechatMpSessionResult code2Session(String jsCode) {
        validateJsCode(jsCode);
        return executeCode2Session(configRegistry.resolveDefault(), jsCode);
    }

    /**
     * 使用指定小程序应用执行 {@code jscode2session} 登录换码
     *
     * @param appKey 逻辑应用路由键（显式非空值永远精确匹配，空值受 fallbackToDefault 控制）
     * @param jsCode 前端 wx.login() 获取的一次性 JsCode
     * @return 登录换码结果（内存中保留明文 sessionKey，toString 强制掩码）
     */
    public WechatMpSessionResult code2Session(String appKey, String jsCode) {
        validateJsCode(jsCode);
        return executeCode2Session(configRegistry.resolveRequired(appKey), jsCode);
    }

    /**
     * 按微信平台 AppId 反向解析可用应用配置
     *
     * @param appId 微信平台 AppId
     * @return 可用应用配置
     */
    public WechatMpAppConfig resolveAppConfigByAppId(String appId) {
        return configRegistry.resolveByAppId(appId);
    }

    /**
     * 判断指定逻辑应用键是否存在于注册表中
     *
     * @param appKey 逻辑应用路由键
     * @return 存在返回 true
     */
    public boolean hasApp(String appKey) {
        return configRegistry.hasApp(appKey);
    }

    private WechatMpSessionResult executeCode2Session(WechatMpAppConfig config, String jsCode) {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("appid", config.getAppId());
        query.put("secret", config.getAppSecret());
        query.put("js_code", jsCode.trim());
        query.put("grant_type", "authorization_code");

        JsonNode root = httpClient.getJson(
                config.getAppKey(),
                PATH_CODE2SESSION,
                query,
                WechatMpResultCode.CODE2SESSION_FAILED,
                config.getAppSecret()
        );

        String openId = root.path("openid").asText(null);
        String sessionKey = root.path("session_key").asText(null);
        String unionId = root.path("unionid").asText(null);
        if (openId == null || openId.isBlank() || sessionKey == null || sessionKey.isBlank()) {
            throw new WechatMpException(
                    WechatMpResultCode.CODE2SESSION_FAILED,
                    "微信 jscode2session 响应缺少 openid 或 session_key",
                    config.getAppKey(),
                    null,
                    null
            );
        }
        return new WechatMpSessionResult(openId, unionId, sessionKey);
    }

    private void validateJsCode(String jsCode) {
        if (jsCode == null || jsCode.isBlank()) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER, "微信小程序登录凭证 jsCode 不能为空");
        }
    }
}
