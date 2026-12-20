package io.github.atengk.boot.oauth2.server.spi;

import java.util.Map;

/**
 * OIDC Compact JWS ({@code id_token}) 签名 SPI
 * 解耦签名动作与底层密钥托管介质，既支持本地纯 JDK RSA 签名，也允许上层委托至远端 KMS/RPC 服务以保持授权节点零私钥驻留
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface OAuth2JwsSigner {

    /**
     * 对给定的 JWS Header 与 Claims 载荷生成紧凑三段式 JWS 字符串
     *
     * @param header 附加 JWS 头部参数（可为空，实现方将自动补全 alg、typ 与 kid）
     * @param claims JWT Claims 字典
     * @return 三段式 Compact JWS 字符串
     */
    String sign(Map<String, Object> header, Map<String, Object> claims);

    /**
     * 获取当前处于激活状态的签名密钥标识 {@code kid}
     *
     * @return 当前激活密钥标识；未配置任何激活密钥时返回 {@code null}
     */
    String getActiveKeyId();

    /**
     * 获取当前使用的 JWS 算法名称（首期默认 {@code RS256}）
     *
     * @return JWS 算法标识
     */
    default String getAlgorithm() {
        return "RS256";
    }
}
