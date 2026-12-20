package io.github.atengk.boot.social.http;

import java.net.Proxy;
import java.time.Duration;
import java.util.Map;
import java.util.function.Function;

/**
 * 社交登录受管出站 HTTP 通信抽象门面
 * <p>
 * 支持按显式传入的 {@code appKey} 路由应用级专有代理与超时客户端，
 * 自动透传链路追踪标头并支持离线测试环境 URL 重写。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
public interface SocialHttpClient {

    /**
     * 发起 GET 请求
     *
     * @param appKey      社交应用标识（用于路由专有代理或超时客户端，可为 null）
     * @param url         目标请求地址
     * @param queryParams 查询参数（自动 URL 编码，可为 null）
     * @param headers     自定义请求头（可为 null）
     * @return HTTP 响应值对象
     */
    SocialHttpResponse get(String appKey, String url, Map<String, String> queryParams, Map<String, String> headers);

    /**
     * 发起 {@code application/x-www-form-urlencoded} 表单 POST 请求
     *
     * @param appKey     社交应用标识（可为 null）
     * @param url        目标请求地址
     * @param formParams 表单参数（自动 URL 编码，可为 null）
     * @param headers    自定义请求头（可为 null）
     * @return HTTP 响应值对象
     */
    SocialHttpResponse postForm(String appKey, String url, Map<String, String> formParams, Map<String, String> headers);

    /**
     * 发起 {@code application/json} JSON 体 POST 请求
     *
     * @param appKey   社交应用标识（可为 null）
     * @param url      目标请求地址
     * @param jsonBody JSON 字符串载荷（可为 null）
     * @param headers  自定义请求头（可为 null）
     * @return HTTP 响应值对象
     */
    SocialHttpResponse postJson(String appKey, String url, String jsonBody, Map<String, String> headers);

    /**
     * 为指定应用标识注册或更新专属底层客户端
     *
     * @param appKey         应用唯一标识
     * @param connectTimeout 连接超时
     * @param readTimeout    读取超时
     * @param proxy          出站网络代理
     */
    void registerAppRestClient(String appKey, Duration connectTimeout, Duration readTimeout, Proxy proxy);

    /**
     * 对称注销指定应用的专属客户端并回退至默认客户端
     *
     * @param appKey 应用唯一标识
     */
    void unregisterAppRestClient(String appKey);

    /**
     * 清空全部应用级专属客户端缓存
     */
    void clearAppRestClients();

    /**
     * 设置请求 URL 重写器（供离线测试路由至 MockWebServer 或私网反代）
     *
     * @param urlRewriter URL 转换函数
     */
    void setUrlRewriter(Function<String, String> urlRewriter);
}
