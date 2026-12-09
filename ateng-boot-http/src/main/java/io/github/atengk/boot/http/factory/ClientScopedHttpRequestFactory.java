package io.github.atengk.boot.http.factory;

import io.github.atengk.boot.http.context.HttpRequestContextHolder;
import io.github.atengk.boot.http.options.RequestOptionsApplier;
import lombok.Getter;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.util.Assert;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;

/**
 * 命名客户端专属请求工厂包装器
 * 共享底层物理连接池工厂，为指定命名客户端动态附加专属的出站超时（readTimeout、connectTimeout）控制
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Getter
public class ClientScopedHttpRequestFactory implements ClientHttpRequestFactory {

    private final ClientHttpRequestFactory delegate;
    private final Duration readTimeout;
    private final Duration connectTimeout;
    private final Boolean followRedirects;

    public ClientScopedHttpRequestFactory(ClientHttpRequestFactory delegate, Duration readTimeout, Duration connectTimeout) {
        this(delegate, readTimeout, connectTimeout, null);
    }

    public ClientScopedHttpRequestFactory(ClientHttpRequestFactory delegate,
                                          Duration readTimeout,
                                          Duration connectTimeout,
                                          Boolean followRedirects) {
        Assert.notNull(delegate, "delegate ClientHttpRequestFactory must not be null");
        this.delegate = delegate;
        this.readTimeout = readTimeout;
        this.connectTimeout = connectTimeout;
        this.followRedirects = followRedirects;
    }

    @Override
    public ClientHttpRequest createRequest(URI uri, HttpMethod httpMethod) throws IOException {
        Duration previousReadTimeout = HttpRequestContextHolder.getReadTimeout();
        Duration previousConnectTimeout = HttpRequestContextHolder.getConnectTimeout();
        Boolean previousFollowRedirects = HttpRequestContextHolder.getFollowRedirects();

        // 仅在当前未绑定单次特定参数时，应用客户端专属配置作为当前线程上下文默认值
        if (this.readTimeout != null && previousReadTimeout == null) {
            HttpRequestContextHolder.setReadTimeout(this.readTimeout);
        }
        if (this.connectTimeout != null && previousConnectTimeout == null) {
            HttpRequestContextHolder.setConnectTimeout(this.connectTimeout);
        }
        if (this.followRedirects != null && previousFollowRedirects == null) {
            HttpRequestContextHolder.setFollowRedirects(this.followRedirects);
        }
        try {
            ClientHttpRequest request = this.delegate.createRequest(uri, httpMethod);
            // 将生效的超时与重定向策略精准赋能至物理请求对象（单次上下文显式值 > 客户端专属配置）
            Duration effectiveReadTimeout = (previousReadTimeout != null) ? previousReadTimeout : this.readTimeout;
            Duration effectiveConnectTimeout = (previousConnectTimeout != null) ? previousConnectTimeout : this.connectTimeout;
            Boolean effectiveFollowRedirects = (previousFollowRedirects != null) ? previousFollowRedirects : this.followRedirects;
            RequestOptionsApplier.applyRequestConfig(
                    request,
                    effectiveReadTimeout,
                    effectiveConnectTimeout,
                    effectiveFollowRedirects
            );
            return request;
        } finally {
            // 恪守上下文对称清理与现场还原铁律，恢复原有上下文状态，严防线程复用污染
            HttpRequestContextHolder.setReadTimeout(previousReadTimeout);
            HttpRequestContextHolder.setConnectTimeout(previousConnectTimeout);
            HttpRequestContextHolder.setFollowRedirects(previousFollowRedirects);
        }
    }
}
