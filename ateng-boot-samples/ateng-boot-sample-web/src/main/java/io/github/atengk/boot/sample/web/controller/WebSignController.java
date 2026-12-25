package io.github.atengk.boot.sample.web.controller;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.sample.web.dto.OrderSignDTO;
import io.github.atengk.boot.sample.web.dto.PrepareSignHeadersDTO;
import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.sign.annotation.ApiSign;
import io.github.atengk.boot.web.sign.aspect.ApiSignAspect;
import io.github.atengk.boot.web.sign.enums.SignAlgorithm;
import io.github.atengk.boot.web.sign.provider.DefaultSignKeyProvider;
import io.github.atengk.boot.web.sign.signer.HmacSha256Signer;
import io.github.atengk.boot.web.sign.signer.RsaSigner;
import io.github.atengk.boot.web.sign.signer.Sm2Signer;
import io.github.atengk.boot.web.sign.spi.ApiSigner;
import io.github.atengk.boot.web.sign.spi.SignKeyProvider;
import io.github.atengk.boot.web.sign.util.SignCanonicalUtil;
import jakarta.validation.Valid;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * API 双向加签验签与防重放场景控制器
 * 覆盖 HMAC-SHA256、RSA、国密 SM2/SM3 多算法注解动态路由、GET 查询参数验签、单向验签/加签及签名头辅助生成
 *
 * @author Ateng
 * @since 2026-12-25
 */
@RestController
@RequestMapping("/sample/web/security/sign")
public class WebSignController {

    private final ObjectProvider<ApiSigner> apiSignerProvider;
    private final ObjectProvider<WebProperties> webPropertiesProvider;
    private final ObjectProvider<SignKeyProvider> signKeyProviderProvider;

    public WebSignController(ObjectProvider<ApiSigner> apiSignerProvider,
                             ObjectProvider<WebProperties> webPropertiesProvider,
                             ObjectProvider<SignKeyProvider> signKeyProviderProvider) {
        this.apiSignerProvider = apiSignerProvider;
        this.webPropertiesProvider = webPropertiesProvider;
        this.signKeyProviderProvider = signKeyProviderProvider;
    }

    /**
     * 开放平台商户提单双向加验签：接收 JSON 请求体验签，并对响应结果加签回写响应头
     *
     * @param dto 订单载荷
     * @return 订单确认业务结果
     */
    @PostMapping({"/orders", "/order"})
    @ApiSign(verifyRequest = true, signResponse = true, expireSeconds = 10)
    public Result<Map<String, Object>> createOrder(@Valid @RequestBody OrderSignDTO dto) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderNo", dto.getOrderNo());
        data.put("amount", dto.getAmount());
        data.put("status", "CONFIRMED");
        data.put("message", "商户订单验签通过并建单成功");
        return Result.success(data);
    }

    /**
     * 国密 SM2/SM3 非对称双向加验签：接收 JSON 请求体验签，并对响应结果 SM2 私钥加签
     *
     * @param dto 订单载荷
     * @return 国密签名确认业务结果
     */
    @PostMapping("/sm2")
    @ApiSign(verifyRequest = true, signResponse = true, expireSeconds = 10, algorithm = SignAlgorithm.SM2)
    public Result<Map<String, Object>> createOrderSm2(@Valid @RequestBody OrderSignDTO dto) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderNo", dto.getOrderNo());
        data.put("amount", dto.getAmount());
        data.put("algorithm", "SM2");
        data.put("status", "CONFIRMED");
        data.put("message", "国密SM2/SM3双向加验签成功");
        return Result.success(data);
    }

    /**
     * RSA 非对称双向加验签：接收 JSON 请求体验签，并对响应结果 RSA 私钥加签
     *
     * @param dto 订单载荷
     * @return RSA 签名确认业务结果
     */
    @PostMapping("/rsa")
    @ApiSign(verifyRequest = true, signResponse = true, expireSeconds = 10, algorithm = SignAlgorithm.RSA)
    public Result<Map<String, Object>> createOrderRsa(@Valid @RequestBody OrderSignDTO dto) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderNo", dto.getOrderNo());
        data.put("amount", dto.getAmount());
        data.put("algorithm", "RSA");
        data.put("status", "CONFIRMED");
        data.put("message", "RSA双向加验签成功");
        return Result.success(data);
    }

    /**
     * Query 参数双向加验签：验证 GET 请求 URL 查询参数防篡改并出站加签
     *
     * @param code 商户资质编码
     * @return 商户资质核验结果
     */
    @GetMapping("/query")
    @ApiSign(verifyRequest = true, signResponse = true, expireSeconds = 10)
    public Result<Map<String, Object>> queryData(@RequestParam("code") String code) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("merchantCode", code);
        data.put("verified", true);
        data.put("qualificationStatus", "NORMAL");
        return Result.success(data);
    }

    /**
     * 单向验签：仅校验入站数据签名（如第三方支付通知 Webhook 异步回调场景）
     *
     * @param dto 支付回调载荷
     * @return 支付通知处理回执
     */
    @PostMapping("/inbound")
    @ApiSign(verifyRequest = true, signResponse = false, expireSeconds = 10)
    public Result<Map<String, Object>> inboundOnly(@Valid @RequestBody OrderSignDTO dto) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderNo", dto.getOrderNo());
        data.put("inboundStatus", "RECEIVED");
        data.put("message", "第三方支付通知验签成功");
        return Result.success(data);
    }

    /**
     * 单向加签：入站免签，服务端出站数据强制加签（如对账单或高敏感数据查询）
     *
     * @return 敏感结算对账单载荷
     */
    @GetMapping("/outbound")
    @ApiSign(verifyRequest = false, signResponse = true, expireSeconds = 10)
    public Result<Map<String, Object>> outboundOnly() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("reportTitle", "2026年第四季度结算报表");
        data.put("settlementAmount", 88888.88);
        data.put("currency", "CNY");
        data.put("securityLevel", "HIGH");
        return Result.success(data);
    }

    /**
     * 实时签名请求头预生成辅助接口：为接入方与测试客户端动态拼装并计算签名请求头
     *
     * @param dto 预计算入参载荷
     * @return 包含时间戳、随机串、签名值及一键体验 cURL 的响应载荷
     */
    @PostMapping("/prepare-headers")
    public Result<Map<String, Object>> prepareHeaders(@Valid @RequestBody(required = false) PrepareSignHeadersDTO dto) {
        if (dto == null) {
            dto = new PrepareSignHeadersDTO();
        }
        String method = dto.getMethod() != null ? dto.getMethod().toUpperCase() : "POST";
        String uri = dto.getUri() != null ? dto.getUri() : "/sample/web/security/sign/orders";
        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString().replace("-", "");
        String bodyContent = dto.getBody() != null ? dto.getBody() : "";
        String bodySha256 = DigestUtil.sha256Hex(bodyContent);
        Map<String, String[]> paramMap = new LinkedHashMap<>();
        if (dto.getQueryParams() != null) {
            dto.getQueryParams().forEach((k, v) -> paramMap.put(k, v != null ? new String[]{v} : new String[0]));
        }

        String canonical = SignCanonicalUtil.buildRequestCanonicalString(
                method, uri, timestamp, nonce, paramMap, bodySha256
        );

        WebProperties webProps = webPropertiesProvider.getIfAvailable();
        WebProperties.SignProperties signProps = (webProps != null) ? webProps.getSign() : null;
        boolean hasExplicitAlgo = dto.getAlgorithm() != null && !dto.getAlgorithm().isBlank();
        SignAlgorithm effectiveAlgo = resolvePrepareAlgorithm(dto.getAlgorithm(), signProps);
        String appId = (dto.getAppId() != null && !dto.getAppId().isBlank())
                ? dto.getAppId()
                : (signProps != null ? signProps.getAppId() : null);
        String secretKey = resolvePrepareKey(effectiveAlgo, appId, dto.getSecretOrPrivateKey(), signProps);

        ApiSigner signer = switch (effectiveAlgo) {
            case SM2 -> new Sm2Signer();
            case RSA -> new RsaSigner();
            case HMAC_SHA256, DEFAULT -> hasExplicitAlgo
                    ? new HmacSha256Signer()
                    : apiSignerProvider.getIfAvailable(HmacSha256Signer::new);
        };

        final String signature;
        try {
            signature = signer.sign(canonical, secretKey);
        } catch (RuntimeException e) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "生成签名失败: " + e.getMessage(), e);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put(ApiSignAspect.HEADER_TIMESTAMP, timestamp);
        result.put(ApiSignAspect.HEADER_NONCE, nonce);
        result.put(ApiSignAspect.HEADER_SIGNATURE, signature);
        if (appId != null && !appId.isBlank()) {
            result.put(ApiSignAspect.HEADER_APP_ID, appId);
        }
        result.put("canonicalString", canonical);
        result.put("bodySha256", bodySha256);

        StringBuilder curl = new StringBuilder("curl -X ").append(method)
                .append(" \"http://localhost:8080").append(uri).append("\"")
                .append(" -H \"Content-Type: application/json\"")
                .append(" -H \"").append(ApiSignAspect.HEADER_TIMESTAMP).append(": ").append(timestamp).append("\"")
                .append(" -H \"").append(ApiSignAspect.HEADER_NONCE).append(": ").append(nonce).append("\"")
                .append(" -H \"").append(ApiSignAspect.HEADER_SIGNATURE).append(": ").append(signature).append("\"");
        if (appId != null && !appId.isBlank()) {
            curl.append(" -H \"").append(ApiSignAspect.HEADER_APP_ID).append(": ").append(appId).append("\"");
        }
        if (!bodyContent.isBlank()) {
            curl.append(" -d '").append(bodyContent.replace("'", "'\\''")).append("'");
        }
        result.put("curlSample", curl.toString());

        return Result.success(result);
    }

    private static SignAlgorithm resolvePrepareAlgorithm(String rawAlgorithm, WebProperties.SignProperties signProps) {
        if (rawAlgorithm != null && !rawAlgorithm.isBlank()) {
            return switch (rawAlgorithm.trim().toUpperCase()) {
                case "SM2" -> SignAlgorithm.SM2;
                case "RSA" -> SignAlgorithm.RSA;
                default -> SignAlgorithm.HMAC_SHA256;
            };
        }
        SignAlgorithm globalAlgo = (signProps != null) ? signProps.getAlgorithm() : null;
        return (globalAlgo != null && globalAlgo != SignAlgorithm.DEFAULT) ? globalAlgo : SignAlgorithm.HMAC_SHA256;
    }

    private String resolvePrepareKey(SignAlgorithm algorithm,
                                     String appId,
                                     String explicitKey,
                                     WebProperties.SignProperties signProps) {
        if (explicitKey != null && !explicitKey.isBlank()) {
            return explicitKey;
        }
        SignKeyProvider keyProvider = signKeyProviderProvider.getIfAvailable();
        if (keyProvider == null && signProps != null) {
            keyProvider = new DefaultSignKeyProvider(signProps);
        }
        String resolved = (keyProvider != null) ? keyProvider.getSignKey(appId, algorithm) : null;
        if ((resolved == null || resolved.isBlank())
                && (algorithm == SignAlgorithm.HMAC_SHA256 || algorithm == SignAlgorithm.DEFAULT)
                && signProps != null) {
            resolved = signProps.getPrivateKey();
        }
        if (resolved != null && !resolved.isBlank()) {
            return resolved;
        }
        if (algorithm == SignAlgorithm.SM2 || algorithm == SignAlgorithm.RSA) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST, "请传入 secretOrPrivateKey 或配置对应算法私钥");
        }
        return "TestSecretKey123";
    }
}
