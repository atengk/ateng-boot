package io.github.atengk.boot.http.dns;

import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

/**
 * 带目标地址安全防卫的装饰器式 DNS 解析器
 * 在底层域名解析返回后立即对全量 {@link InetAddress} 执行 {@link HttpHostAddressValidator} 校验，
 * 默认采用 Fail-Closed 整批阻断策略（任意解析记录命中内网/保留地址即中止整次解析），协同消除 SSRF 与 DNS Rebinding 攻击窗口
 *
 * @author Ateng
 * @since 2026-12-09
 */
public final class SafeDnsResolver implements HttpDnsResolver {

    private final HttpDnsResolver delegate;
    private final HttpHostAddressValidator validator;
    private final boolean rejectIfAnyBlocked;

    private SafeDnsResolver(HttpDnsResolver delegate,
                            HttpHostAddressValidator validator,
                            boolean rejectIfAnyBlocked) {
        Assert.notNull(delegate, "delegate HttpDnsResolver must not be null");
        Assert.notNull(validator, "validator HttpHostAddressValidator must not be null");
        this.delegate = delegate;
        this.validator = validator;
        this.rejectIfAnyBlocked = rejectIfAnyBlocked;
    }

    /**
     * 构建基于系统默认 DNS 解析并拦截全部内网/回环/链路本地/保留地址的安全解析器
     *
     * @return 内建公网白名单防卫解析器
     */
    public static SafeDnsResolver blockInternalAddresses() {
        return new SafeDnsResolver(InetAddress::getAllByName, HttpHostAddressValidator.publicOnly(), true);
    }

    /**
     * 基于自定义地址安全校验器包装系统默认 DNS 解析过程
     *
     * @param validator 地址安全校验器
     * @return 安全 DNS 解析器
     */
    public static SafeDnsResolver of(HttpHostAddressValidator validator) {
        return new SafeDnsResolver(InetAddress::getAllByName, validator, true);
    }

    /**
     * 基于自定义底层 DNS 解析器与地址安全校验器构建安全解析器（默认任一记录不合规即整批拦截）
     *
     * @param delegate  底层 DNS 解析器
     * @param validator 地址安全校验器
     * @return 安全 DNS 解析器
     */
    public static SafeDnsResolver of(HttpDnsResolver delegate, HttpHostAddressValidator validator) {
        return new SafeDnsResolver(delegate, validator, true);
    }

    /**
     * 基于自定义底层 DNS 解析器、地址安全校验器及混合记录阻断策略构建安全解析器
     *
     * @param delegate           底层 DNS 解析器
     * @param validator          地址安全校验器
     * @param rejectIfAnyBlocked true 表示只要存在任意受限地址即抛出 {@link BlockedHostException}；
     *                           false 表示仅剔除受限地址并在全部不可用时抛出异常
     * @return 安全 DNS 解析器
     */
    public static SafeDnsResolver of(HttpDnsResolver delegate,
                                     HttpHostAddressValidator validator,
                                     boolean rejectIfAnyBlocked) {
        return new SafeDnsResolver(delegate, validator, rejectIfAnyBlocked);
    }

    /**
     * 依据自定义解析器与内网地址拦截开关计算最终生效的 DNS 解析器
     *
     * @param customResolver       自定义 DNS 解析器（可为 null）
     * @param blockInternalAddress 是否强制拦截内网/保留地址（可为 null）
     * @return 生效的解析器；若均未启用则返回 null（沿用底层引擎默认解析逻辑）
     */
    public static HttpDnsResolver resolveEffective(HttpDnsResolver customResolver, Boolean blockInternalAddress) {
        if (Boolean.TRUE.equals(blockInternalAddress)) {
            return customResolver != null
                    ? of(customResolver, HttpHostAddressValidator.publicOnly())
                    : blockInternalAddresses();
        }
        return customResolver;
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        if (!StringUtils.hasText(host)) {
            throw new BlockedHostException(host, null, "目标主机名不能为空");
        }
        String trimmedHost = host.trim();
        InetAddress[] resolved = this.delegate.resolve(trimmedHost);
        if (resolved == null || resolved.length == 0) {
            throw new UnknownHostException("无法解析目标主机地址: " + trimmedHost);
        }

        List<InetAddress> allowed = new ArrayList<>(resolved.length);
        for (InetAddress address : resolved) {
            if (address == null) {
                continue;
            }
            if (this.validator.isAllowed(trimmedHost, address)) {
                allowed.add(address);
            } else if (this.rejectIfAnyBlocked) {
                throw new BlockedHostException(
                        trimmedHost,
                        address,
                        "目标主机解析到受限/内网保留地址，已拦截建连: host=" + trimmedHost + ", ip=" + address.getHostAddress()
                );
            }
        }

        if (allowed.isEmpty()) {
            throw new BlockedHostException(
                    trimmedHost,
                    null,
                    "目标主机所有解析地址均未通过安全校验: host=" + trimmedHost
            );
        }

        return allowed.toArray(new InetAddress[0]);
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
        InetAddress[] allowed = resolve(host);
        return allowed[0].getCanonicalHostName();
    }
}
