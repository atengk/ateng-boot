package io.github.atengk.boot.sample.oauth2.server.vo;

import io.github.atengk.boot.oauth2.server.enums.OAuth2KeyStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * OIDC JWS 签名公钥环治理视图对象（严格不含私钥信息）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class JwksStatusVO {

    /**
     * 当前激活用于新签 id_token 的密钥标识
     */
    private String activeKeyId;

    /**
     * 公钥环中当前对外发布验签的公钥总数（ACTIVE + RETIRED_VERIFY_ONLY）
     */
    private int keyCount;

    /**
     * 各公钥公开元信息列表
     */
    private List<KeySummaryVO> keys;

    /**
     * 单把公钥公开元信息摘要
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class KeySummaryVO {
        private String kid;
        private String alg;
        private OAuth2KeyStatus status;
        private String algorithmType;
    }
}
