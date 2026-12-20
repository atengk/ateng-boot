package io.github.atengk.boot.social.state;

import io.github.atengk.boot.social.model.StateContext;
import io.github.atengk.boot.social.support.SocialRandomUtil;

import java.time.Duration;

/**
 * 社交登录防伪 State 状态存储与原子消费 SPI
 * <p>
 * 统一基于 256-bit {@link java.security.SecureRandom} 生成高熵 State 键，
 * 并在单条载荷 {@link StateContext} 中内聚归属 {@code appKey}、多租户标识、回跳地址、PKCE {@code codeVerifier} 与 OIDC {@code nonce}；
 * 换码阶段必须先执行一次性原子 {@link #consume(String)} 销毁凭证并核验 {@code appKey} 归属，杜绝并发 TOCTOU 重放与跨应用串用。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
public interface SocialStateStore {

    /**
     * 默认防伪 State 有效时长（5 分钟）
     */
    Duration DEFAULT_STATE_TIMEOUT = Duration.ofMinutes(5);

    /**
     * 生成 256-bit 高熵防伪 State 并将上下文存入缓存（使用默认超时）
     *
     * @param context 防伪业务上下文
     * @return 生成的高熵 State 随机串
     */
    default String generateState(StateContext context) {
        return generateState(context, DEFAULT_STATE_TIMEOUT);
    }

    /**
     * 生成 256-bit 高熵防伪 State 并将上下文存入缓存
     *
     * @param context 防伪业务上下文
     * @param timeout 有效时长
     * @return 生成的高熵 State 随机串
     */
    default String generateState(StateContext context, Duration timeout) {
        String state = SocialRandomUtil.generateSecureToken();
        save(state, context, timeout);
        return state;
    }

    /**
     * 保存防伪 State 及其绑定的结构化上下文
     *
     * @param state   防伪 State 键
     * @param context 防伪业务上下文
     * @param timeout 有效时长
     */
    void save(String state, StateContext context, Duration timeout);

    /**
     * 一次性原子消费并销毁防伪 State（阅后即焚防重放）
     *
     * @param state 防伪 State 键
     * @return 防伪业务上下文；若不存在、已过期或已被消费则返回 null
     */
    StateContext consume(String state);

    /**
     * 查询有效上下文（不消费/不删除）
     *
     * @param state 防伪 State 键
     * @return 防伪业务上下文；不存在或已过期则返回 null
     */
    StateContext get(String state);

    /**
     * 检查防伪 State 是否存在且未过期（不消费）
     *
     * @param state 防伪 State 键
     * @return true 存在且有效
     */
    boolean contains(String state);
}
