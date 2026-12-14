package io.github.atengk.boot.oauth2.server.spi;

import io.github.atengk.boot.oauth2.server.model.OAuth2SigningKey;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * OIDC JWKS 公钥集发布与本地验签公钥查询 SPI
 * 支持同时发布当前激活密钥（{@code ACTIVE}）与宽限退役密钥（{@code RETIRED_VERIFY_ONLY}）以保障密钥平滑轮换
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface OAuth2JwkSetProvider {

    /**
     * 获取对外发布至 {@code /.well-known/jwks.json} 的标准 JWK 公钥字典列表
     * 无可用公钥时保底返回空集合（绝不返回 {@code null}）
     *
     * @return 只读 JWK 公钥字典列表
     */
    List<Map<String, Object>> getPublicJwks();

    /**
     * 根据 {@code kid} 检索用于验证 {@code id_token_hint} 的公钥记录
     *
     * @param kid JWS 头部密钥标识（为空时可按需匹配）
     * @return 匹配的公钥记录（不含私钥亦可）；未命中返回 {@code null}
     */
    OAuth2SigningKey findVerificationKey(String kid);

    /**
     * 获取全部可用于验签的公钥记录列表（包含激活与退役宽限公钥）
     *
     * @return 公钥记录列表（保底返回空集合）
     */
    default List<OAuth2SigningKey> getVerificationKeys() {
        return Collections.emptyList();
    }
}
