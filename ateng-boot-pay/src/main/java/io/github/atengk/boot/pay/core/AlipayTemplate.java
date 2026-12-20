package io.github.atengk.boot.pay.core;

import com.alipay.api.*;
import com.alipay.api.domain.*;
import com.alipay.api.request.*;
import com.alipay.api.response.*;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.atengk.boot.core.util.DesensitizeUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.pay.config.properties.AlipayAppProperties;
import io.github.atengk.boot.pay.config.properties.PayHttpProperties;
import io.github.atengk.boot.pay.config.properties.PayProfitSharingProperties;
import io.github.atengk.boot.pay.config.properties.PayProperties;
import io.github.atengk.boot.pay.config.properties.PayTransferProperties;
import io.github.atengk.boot.pay.core.context.PayContextHolder;
import io.github.atengk.boot.pay.core.merchant.MerchantEvictEvent;
import io.github.atengk.boot.pay.core.merchant.NamedMerchantRegistry;
import io.github.atengk.boot.pay.enums.PayChannel;
import io.github.atengk.boot.pay.enums.PayRefundState;
import io.github.atengk.boot.pay.enums.PayResultCode;
import io.github.atengk.boot.pay.enums.PayTradeState;
import io.github.atengk.boot.pay.enums.PayTradeType;
import io.github.atengk.boot.pay.enums.PayTransferState;
import io.github.atengk.boot.pay.exception.PayException;
import io.github.atengk.boot.pay.exception.PayNetworkException;
import io.github.atengk.boot.pay.exception.PaySignException;
import io.github.atengk.boot.pay.exception.PayTradeException;
import io.github.atengk.boot.pay.model.request.AlipayPayRequest;
import io.github.atengk.boot.pay.model.request.AlipayRefundRequest;
import io.github.atengk.boot.pay.model.request.AlipayTransferRequest;
import io.github.atengk.boot.pay.model.request.UnifiedRefundRequest;
import io.github.atengk.boot.pay.model.response.PayRefundResponse;
import io.github.atengk.boot.pay.model.response.PayResponse;
import io.github.atengk.boot.pay.model.response.PayTransferResponse;
import io.github.atengk.boot.pay.util.PayKeyLoader;
import io.github.atengk.boot.pay.util.PayTextUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeanUtils;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 支付宝专有收单与高阶能力执行门面
 * <p>
 * 基于蚂蚁官方权威 {@code alipay-sdk-java:4.40.1044.ALL} SDK 驱动，具备以下核心工业级特性：
 * <ol>
 *     <li><b>全场景收单覆盖</b>：原生支持电脑网站支付（Page）、手机网站支付（Wap）、App 客户端支付、当面付条码付（Barcode）、扫码预下单（Qr）与小程序统一收单（JSAPI）；</li>
 *     <li><b>全自动凭据封包</b>：Page/Wap 自动生成自提交 HTML 表单脚本（{@code formHtml}），App 自动生成调起签名参数串（{@code orderString}）；</li>
 *     <li><b>双模证书架构自适应</b>：原生无缝支持普通公钥模式与三公钥证书模式（应用公钥证书、支付宝公钥证书、支付宝根证书）；</li>
 *     <li><b>多应用与动态切源</b>：协同 {@link NamedMerchantRegistry} 实现多应用无缝级联与服务商（ISV）{@code app_auth_token} 原生穿透；</li>
 *     <li><b>全域强类型与因果异常转译</b>：入参统一 {@link BigDecimal}（元），底层驱动异常完整保留因果链转译为语义化业务异常；</li>
 *     <li><b>官方客户端逃生舱</b>：随时可通过 {@link #getAlipayClient()} 获取底层原生 {@link AlipayClient} 实例。</li>
 * </ol>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-23
 */
public class AlipayTemplate {

    private static final Logger log = LoggerFactory.getLogger(AlipayTemplate.class);

    private static final String PRODUCT_PAGE_PAY = "FAST_INSTANT_TRADE_PAY";
    private static final String PRODUCT_WAP_PAY = "QUICK_WAP_WAY";
    private static final String PRODUCT_APP_PAY = "QUICK_MSECURITY_PAY";
    private static final String PRODUCT_FACE_TO_FACE = "FACE_TO_FACE_PAYMENT";
    private static final String SCENE_BAR_CODE = "bar_code";

    private final NamedMerchantRegistry namedMerchantRegistry;
    private final PayProperties payProperties;

    /**
     * 支付宝应用客户端持有者缓存：应用别名/AppId -> AlipayClientHolder
     */
    private final ConcurrentHashMap<String, AlipayClientHolder> holderCache = new ConcurrentHashMap<>();

    /**
     * 自定义账单流式下载器（单测脱机钩子）
     */
    private Function<String, InputStream> billStreamDownloader;

    /**
     * 实例级动态开关覆写（避免修改共享 PayProperties 单例配置）
     */
    private volatile Boolean transferEnabledOverride;
    private volatile Boolean profitSharingEnabledOverride;

    public AlipayTemplate(NamedMerchantRegistry namedMerchantRegistry, PayProperties payProperties) {
        this.namedMerchantRegistry = Objects.requireNonNull(namedMerchantRegistry, "NamedMerchantRegistry 不能为空");
        this.payProperties = payProperties != null ? payProperties : new PayProperties();
        this.namedMerchantRegistry.addEvictListener(this::handleMerchantEvictEvent);
    }

    public AlipayTemplate(NamedMerchantRegistry namedMerchantRegistry) {
        this(namedMerchantRegistry, new PayProperties());
    }

    /**
     * 动态设置单笔资金转账开关（仅作用于当前模板实例，主要供单测使用）
     */
    public void setTransferEnabled(boolean enabled) {
        this.transferEnabledOverride = enabled;
    }

    /**
     * 判断单笔资金转账功能是否已开启
     *
     * @return true 开启，false 关闭
     */
    public boolean isTransferEnabled() {
        if (this.transferEnabledOverride != null) {
            return this.transferEnabledOverride;
        }
        return this.payProperties != null && this.payProperties.getTransfer() != null && this.payProperties.getTransfer().isEnabled();
    }

    /**
     * 单笔资金转账物理总开关防卫前置断言
     */
    private void assertTransferEnabled() {
        if (!isTransferEnabled()) {
            throw new PayException(PayResultCode.PAY_FEATURE_DISABLED, "支付宝资金转账高敏特性未启用，请配置 ateng.boot.pay.transfer.enabled=true 显式开启");
        }
    }

    /**
     * 动态设置资金分账开关（仅作用于当前模板实例，主要供单测使用）
     */
    public void setProfitSharingEnabled(boolean enabled) {
        this.profitSharingEnabledOverride = enabled;
    }

    /**
     * 判断资金分账功能是否已开启
     *
     * @return true 开启，false 关闭
     */
    public boolean isProfitSharingEnabled() {
        if (this.profitSharingEnabledOverride != null) {
            return this.profitSharingEnabledOverride;
        }
        return this.payProperties != null && this.payProperties.getProfitSharing() != null && this.payProperties.getProfitSharing().isEnabled();
    }

    /**
     * 资金分账物理总开关防卫前置断言
     */
    private void assertProfitSharingEnabled() {
        if (!isProfitSharingEnabled()) {
            throw new PayException(PayResultCode.PAY_FEATURE_DISABLED, "支付宝资金分账高敏特性未启用，请配置 ateng.boot.pay.profit-sharing.enabled=true 显式开启");
        }
    }

    // =========================================================================
    // 1. 电脑网站支付 (payPage，自动生成自提交 JavaScript 表单脚本)
    // =========================================================================

    /**
     * 发起支付宝电脑网站支付（PC 端 Web 浏览器跳转收银台）
     *
     * @param request 支付宝收单请求参数
     * @return 统一收单响应对象（formHtml 挂载自提交 HTML 表单脚本）
     */
    public PayResponse payPage(AlipayPayRequest request) {
        validateCheckoutRequest(request);
        NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved = resolveAppDetail(request);
        AlipayAppProperties appProps = resolved.properties();
        AlipayClientHolder holder = getClientHolder(resolved);
        String notifyUrl = resolveNotifyUrl(appProps, request);
        String returnUrl = resolveReturnUrl(appProps, request);
        String appAuthToken = resolveAppAuthToken(appProps, request);

        return executeWithExceptionTranslation("payPage", () -> {
            AlipayTradePagePayRequest alipayRequest = new AlipayTradePagePayRequest();
            alipayRequest.setNotifyUrl(notifyUrl);
            alipayRequest.setReturnUrl(returnUrl);

            AlipayTradePagePayModel model = new AlipayTradePagePayModel();
            model.setOutTradeNo(request.getOutTradeNo());
            model.setProductCode(PRODUCT_PAGE_PAY);
            model.setTotalAmount(formatAmount(request.getAmount()));
            model.setSubject(request.getSubject());
            model.setBody(request.getBody());
            model.setTimeExpire(request.getTimeExpire());
            model.setTimeoutExpress(request.getTimeoutExpress());
            model.setQrPayMode(request.getQrPayMode());
            model.setQrcodeWidth(request.getQrcodeWidth());
            model.setPassbackParams(request.getPassbackParams());
            applyRoyaltyAndSettleParams(request, model::setExtendParams, model::setSettleInfo);
            alipayRequest.setBizModel(model);

            if (appAuthToken != null && !appAuthToken.isBlank()) {
                alipayRequest.putOtherTextParam("app_auth_token", appAuthToken);
            }

            AlipayTradePagePayResponse rawResp = holder.alipayClient().pageExecute(alipayRequest, "POST");

            return PayResponse.builder()
                    .channel(PayChannel.ALIPAY)
                    .tradeType(PayTradeType.PAGE)
                    .outTradeNo(request.getOutTradeNo())
                    .amount(request.getAmount())
                    .formHtml(rawResp.getBody())
                    .tradeState(PayTradeState.NOTPAY)
                    .rawTradeState(PayTradeState.NOTPAY.getCode())
                    .tradeStateDesc("等待用户在浏览器中完成支付")
                    .success(true)
                    .rawResponse(rawResp)
                    .build();
        });
    }

    // =========================================================================
    // 2. 手机网站支付 (payWap，自动生成自提交 JavaScript 表单脚本)
    // =========================================================================

    /**
     * 发起支付宝手机网站支付（Wap 手机外部浏览器跳转支付）
     *
     * @param request 支付宝收单请求参数
     * @return 统一收单响应对象（formHtml 挂载自提交 HTML 表单脚本）
     */
    public PayResponse payWap(AlipayPayRequest request) {
        validateCheckoutRequest(request);
        NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved = resolveAppDetail(request);
        AlipayAppProperties appProps = resolved.properties();
        AlipayClientHolder holder = getClientHolder(resolved);
        String notifyUrl = resolveNotifyUrl(appProps, request);
        String returnUrl = resolveReturnUrl(appProps, request);
        String appAuthToken = resolveAppAuthToken(appProps, request);

        return executeWithExceptionTranslation("payWap", () -> {
            AlipayTradeWapPayRequest alipayRequest = new AlipayTradeWapPayRequest();
            alipayRequest.setNotifyUrl(notifyUrl);
            alipayRequest.setReturnUrl(returnUrl);

            AlipayTradeWapPayModel model = new AlipayTradeWapPayModel();
            model.setOutTradeNo(request.getOutTradeNo());
            model.setProductCode(PRODUCT_WAP_PAY);
            model.setTotalAmount(formatAmount(request.getAmount()));
            model.setSubject(request.getSubject());
            model.setBody(request.getBody());
            model.setTimeExpire(request.getTimeExpire());
            model.setTimeoutExpress(request.getTimeoutExpress());
            model.setPassbackParams(request.getPassbackParams());
            applyRoyaltyAndSettleParams(request, model::setExtendParams, model::setSettleInfo);
            alipayRequest.setBizModel(model);

            if (appAuthToken != null && !appAuthToken.isBlank()) {
                alipayRequest.putOtherTextParam("app_auth_token", appAuthToken);
            }

            AlipayTradeWapPayResponse rawResp = holder.alipayClient().pageExecute(alipayRequest, "POST");

            return PayResponse.builder()
                    .channel(PayChannel.ALIPAY)
                    .tradeType(PayTradeType.H5)
                    .outTradeNo(request.getOutTradeNo())
                    .amount(request.getAmount())
                    .formHtml(rawResp.getBody())
                    .tradeState(PayTradeState.NOTPAY)
                    .rawTradeState(PayTradeState.NOTPAY.getCode())
                    .tradeStateDesc("等待用户在手机浏览器中完成支付")
                    .success(true)
                    .rawResponse(rawResp)
                    .build();
        });
    }

    // =========================================================================
    // 3. App 支付 (payApp，自动生成已签名的 SDK 调起串 orderString)
    // =========================================================================

    /**
     * 发起支付宝 App 客户端支付，并在服务端完成参数签名与客户端调起串封装
     *
     * @param request 支付宝收单请求参数
     * @return 统一收单响应对象（orderString 挂载可直接传给支付宝 App SDK 的完整加签字符串）
     */
    public PayResponse payApp(AlipayPayRequest request) {
        validateCheckoutRequest(request);
        NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved = resolveAppDetail(request);
        AlipayAppProperties appProps = resolved.properties();
        AlipayClientHolder holder = getClientHolder(resolved);
        String notifyUrl = resolveNotifyUrl(appProps, request);
        String appAuthToken = resolveAppAuthToken(appProps, request);

        return executeWithExceptionTranslation("payApp", () -> {
            AlipayTradeAppPayRequest alipayRequest = new AlipayTradeAppPayRequest();
            alipayRequest.setNotifyUrl(notifyUrl);

            AlipayTradeAppPayModel model = new AlipayTradeAppPayModel();
            model.setOutTradeNo(request.getOutTradeNo());
            model.setProductCode(PRODUCT_APP_PAY);
            model.setTotalAmount(formatAmount(request.getAmount()));
            model.setSubject(request.getSubject());
            model.setBody(request.getBody());
            model.setTimeExpire(request.getTimeExpire());
            model.setTimeoutExpress(request.getTimeoutExpress());
            model.setPassbackParams(request.getPassbackParams());
            applyRoyaltyAndSettleParams(request, model::setExtendParams, model::setSettleInfo);
            alipayRequest.setBizModel(model);

            if (appAuthToken != null && !appAuthToken.isBlank()) {
                alipayRequest.putOtherTextParam("app_auth_token", appAuthToken);
            }

            AlipayTradeAppPayResponse rawResp = holder.alipayClient().sdkExecute(alipayRequest);

            return PayResponse.builder()
                    .channel(PayChannel.ALIPAY)
                    .tradeType(PayTradeType.APP)
                    .outTradeNo(request.getOutTradeNo())
                    .amount(request.getAmount())
                    .orderString(rawResp.getBody())
                    .tradeState(PayTradeState.NOTPAY)
                    .rawTradeState(PayTradeState.NOTPAY.getCode())
                    .tradeStateDesc("等待用户在 App 中拉起支付宝完成支付")
                    .success(true)
                    .rawResponse(rawResp)
                    .build();
        });
    }

    // =========================================================================
    // 4. 当面付条码收单 (payBarcode，商户扫描用户付款码被扫)
    // =========================================================================

    /**
     * 发起支付宝当面付条码收单（商户扫描用户支付宝付款码）
     *
     * @param request 支付宝收单请求参数（必须携带 authCode 付款码）
     * @return 统一收单响应对象（若返回 10003 则映射为 USERPAYING 等待用户输入密码）
     */
    public PayResponse payBarcode(AlipayPayRequest request) {
        validateCheckoutRequest(request);
        if (request.getAuthCode() == null || request.getAuthCode().isBlank()) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "条码收单场景必须指定付款码条码 [authCode]");
        }
        NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved = resolveAppDetail(request);
        AlipayAppProperties appProps = resolved.properties();
        AlipayClientHolder holder = getClientHolder(resolved);
        String notifyUrl = resolveNotifyUrl(appProps, request);
        String appAuthToken = resolveAppAuthToken(appProps, request);

        return executeWithExceptionTranslation("payBarcode", () -> {
            AlipayTradePayRequest alipayRequest = new AlipayTradePayRequest();
            alipayRequest.setNotifyUrl(notifyUrl);

            AlipayTradePayModel model = new AlipayTradePayModel();
            model.setOutTradeNo(request.getOutTradeNo());
            model.setScene(SCENE_BAR_CODE);
            model.setAuthCode(request.getAuthCode());
            model.setSubject(request.getSubject());
            model.setTotalAmount(formatAmount(request.getAmount()));
            model.setBody(request.getBody());
            model.setTimeoutExpress(request.getTimeoutExpress());
            model.setPassbackParams(request.getPassbackParams());
            applyRoyaltyAndSettleParams(request, model::setExtendParams, model::setSettleInfo);
            alipayRequest.setBizModel(model);

            AlipayTradePayResponse rawResp = executeApi(holder, alipayRequest, appAuthToken);

            if ("10003".equals(rawResp.getCode())) {
                // 10003: 等待用户输入支付密码
                return PayResponse.builder()
                        .channel(PayChannel.ALIPAY)
                        .tradeType(PayTradeType.BARCODE)
                        .outTradeNo(request.getOutTradeNo())
                        .transactionId(rawResp.getTradeNo())
                        .tradeNo(rawResp.getTradeNo())
                        .amount(request.getAmount())
                        .tradeState(PayTradeState.USERPAYING)
                        .rawTradeState(rawResp.getCode())
                        .tradeStateDesc("等待用户输入支付密码")
                        .success(true)
                        .rawResponse(rawResp)
                        .build();
            } else if (rawResp.isSuccess() && "10000".equals(rawResp.getCode())) {
                return PayResponse.builder()
                        .channel(PayChannel.ALIPAY)
                        .tradeType(PayTradeType.BARCODE)
                        .outTradeNo(request.getOutTradeNo())
                        .transactionId(rawResp.getTradeNo())
                        .tradeNo(rawResp.getTradeNo())
                        .amount(request.getAmount())
                        .tradeState(PayTradeState.SUCCESS)
                        .rawTradeState(rawResp.getCode())
                        .tradeStateDesc("支付成功")
                        .success(true)
                        .rawResponse(rawResp)
                        .build();
            } else {
                throw new PayTradeException(PayResultCode.PAY_TRADE_STATE_INVALID,
                        rawResp.getSubCode() != null ? rawResp.getSubCode() : rawResp.getCode(),
                        rawResp.getSubMsg() != null ? rawResp.getSubMsg() : rawResp.getMsg());
            }
        });
    }

    // =========================================================================
    // 5. 当面付扫码预下单 (payQr，商户生成二维码用户主扫)
    // =========================================================================

    /**
     * 发起支付宝当面付扫码预下单（主扫，生成支付二维码）
     *
     * @param request 支付宝收单请求参数
     * @return 统一收单响应对象（qrCode 挂载二维码内容串）
     */
    public PayResponse payQr(AlipayPayRequest request) {
        validateCheckoutRequest(request);
        NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved = resolveAppDetail(request);
        AlipayAppProperties appProps = resolved.properties();
        AlipayClientHolder holder = getClientHolder(resolved);
        String notifyUrl = resolveNotifyUrl(appProps, request);
        String appAuthToken = resolveAppAuthToken(appProps, request);

        return executeWithExceptionTranslation("payQr", () -> {
            AlipayTradePrecreateRequest alipayRequest = new AlipayTradePrecreateRequest();
            alipayRequest.setNotifyUrl(notifyUrl);

            AlipayTradePrecreateModel model = new AlipayTradePrecreateModel();
            model.setOutTradeNo(request.getOutTradeNo());
            model.setSubject(request.getSubject());
            model.setTotalAmount(formatAmount(request.getAmount()));
            model.setBody(request.getBody());
            model.setTimeoutExpress(request.getTimeoutExpress());
            model.setPassbackParams(request.getPassbackParams());
            applyRoyaltyAndSettleParams(request, model::setExtendParams, model::setSettleInfo);
            alipayRequest.setBizModel(model);

            AlipayTradePrecreateResponse rawResp = executeApi(holder, alipayRequest, appAuthToken);

            if (rawResp.isSuccess()) {
                return PayResponse.builder()
                        .channel(PayChannel.ALIPAY)
                        .tradeType(PayTradeType.NATIVE)
                        .outTradeNo(request.getOutTradeNo())
                        .amount(request.getAmount())
                        .qrCode(rawResp.getQrCode())
                        .tradeState(PayTradeState.NOTPAY)
                        .rawTradeState(PayTradeState.NOTPAY.getCode())
                        .tradeStateDesc("等待用户扫码支付")
                        .success(true)
                        .rawResponse(rawResp)
                        .build();
            } else {
                throw new PayTradeException(PayResultCode.PAY_TRADE_STATE_INVALID,
                        rawResp.getSubCode() != null ? rawResp.getSubCode() : rawResp.getCode(),
                        rawResp.getSubMsg() != null ? rawResp.getSubMsg() : rawResp.getMsg());
            }
        });
    }

    // =========================================================================
    // 5.1 小程序统一收单创建 (payJsapi，生成 tradeNo 供 my.tradePay 调起)
    // =========================================================================

    /**
     * 发起支付宝小程序统一收单创建（生成支付宝交易流水号 tradeNo）
     * <p>
     * 官方对应接口：{@code alipay.trade.create}。
     * 买家身份标识 {@code buyerId}（2088 开头 16 位数字）与 {@code buyerOpenId} 必须二选一填入其一。
     * 前端小程序获取响应后，直接传入客户端收银台 API：
     * <pre>{@code
     * my.tradePay({
     *     tradeNO: res.data.tradeNo,
     *     success: (res) => { ... },
     *     fail: (res) => { ... }
     * });
     * }</pre>
     * </p>
     *
     * @param request 支付宝收单请求参数（必须携带 buyerId 或 buyerOpenId）
     * @return 统一收单响应对象（tradeNo 与 transactionId 挂载支付宝交易号）
     */
    public PayResponse payJsapi(AlipayPayRequest request) {
        validateCheckoutRequest(request);
        boolean hasBuyerId = request.getBuyerId() != null && !request.getBuyerId().isBlank();
        boolean hasBuyerOpenId = request.getBuyerOpenId() != null && !request.getBuyerOpenId().isBlank();
        if (!hasBuyerId && !hasBuyerOpenId) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "支付宝小程序下单 buyerId 与 buyerOpenId 必须二选一填入其一");
        }
        NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved = resolveAppDetail(request);
        AlipayAppProperties appProps = resolved.properties();
        AlipayClientHolder holder = getClientHolder(resolved);
        String notifyUrl = resolveNotifyUrl(appProps, request);
        String appAuthToken = resolveAppAuthToken(appProps, request);

        return executeWithExceptionTranslation("payJsapi", () -> {
            AlipayTradeCreateRequest alipayRequest = new AlipayTradeCreateRequest();
            alipayRequest.setNotifyUrl(notifyUrl);

            AlipayTradeCreateModel model = new AlipayTradeCreateModel();
            model.setOutTradeNo(request.getOutTradeNo());
            model.setTotalAmount(formatAmount(request.getAmount()));
            model.setSubject(request.getSubject());
            model.setBody(request.getBody());
            model.setTimeExpire(request.getTimeExpire());
            model.setTimeoutExpress(request.getTimeoutExpress());
            model.setPassbackParams(request.getPassbackParams());
            applyRoyaltyAndSettleParams(request, model::setExtendParams, model::setSettleInfo);
            if (hasBuyerId) {
                model.setBuyerId(request.getBuyerId());
            }
            if (hasBuyerOpenId) {
                model.setBuyerOpenId(request.getBuyerOpenId());
            }
            alipayRequest.setBizModel(model);

            AlipayTradeCreateResponse rawResp = executeApi(holder, alipayRequest, appAuthToken);

            if (rawResp.isSuccess()) {
                return PayResponse.builder()
                        .channel(PayChannel.ALIPAY)
                        .tradeType(PayTradeType.JSAPI)
                        .outTradeNo(request.getOutTradeNo())
                        .transactionId(rawResp.getTradeNo())
                        .tradeNo(rawResp.getTradeNo())
                        .amount(request.getAmount())
                        .tradeState(PayTradeState.NOTPAY)
                        .rawTradeState(PayTradeState.NOTPAY.getCode())
                        .tradeStateDesc("等待用户在支付宝小程序收银台完成支付")
                        .success(true)
                        .rawResponse(rawResp)
                        .build();
            } else {
                throw new PayTradeException(PayResultCode.PAY_TRADE_STATE_INVALID,
                        rawResp.getSubCode() != null ? rawResp.getSubCode() : rawResp.getCode(),
                        rawResp.getSubMsg() != null ? rawResp.getSubMsg() : rawResp.getMsg());
            }
        });
    }

    // =========================================================================
    // 6. 订单状态查询 (queryOrder)
    // =========================================================================

    /**
     * 主动查询支付宝订单状态并抹平转换为统一交易状态
     *
     * @param request 查询请求参数（outTradeNo 或 tradeNo 必须提供其一）
     * @return 统一交易查询结果响应
     */
    public PayResponse queryOrder(AlipayPayRequest request) {
        validateQueryRequest(request);
        NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved = resolveAppDetail(request);
        AlipayAppProperties appProps = resolved.properties();
        AlipayClientHolder holder = getClientHolder(resolved);
        String appAuthToken = resolveAppAuthToken(appProps, request);

        return executeWithExceptionTranslation("queryOrder", () -> {
            AlipayTradeQueryRequest alipayRequest = new AlipayTradeQueryRequest();
            AlipayTradeQueryModel model = new AlipayTradeQueryModel();
            if (request.getOutTradeNo() != null && !request.getOutTradeNo().isBlank()) {
                model.setOutTradeNo(request.getOutTradeNo());
            }
            if (request.getTradeNo() != null && !request.getTradeNo().isBlank()) {
                model.setTradeNo(request.getTradeNo());
            }
            alipayRequest.setBizModel(model);

            AlipayTradeQueryResponse rawResp = executeApi(holder, alipayRequest, appAuthToken);

            if (rawResp.isSuccess()) {
                PayTradeState state = mapTradeState(rawResp.getTradeStatus());
                BigDecimal amount = null;
                if (rawResp.getTotalAmount() != null && !rawResp.getTotalAmount().isBlank()) {
                    try {
                        amount = new BigDecimal(rawResp.getTotalAmount());
                    } catch (NumberFormatException ignored) {
                    }
                }

                return PayResponse.builder()
                        .channel(PayChannel.ALIPAY)
                        .outTradeNo(rawResp.getOutTradeNo() != null ? rawResp.getOutTradeNo() : request.getOutTradeNo())
                        .transactionId(rawResp.getTradeNo())
                        .tradeNo(rawResp.getTradeNo())
                        .amount(amount != null ? amount : request.getAmount())
                        .tradeState(state)
                        .rawTradeState(rawResp.getTradeStatus())
                        .tradeStateDesc("TRADE_SUCCESS".equals(rawResp.getTradeStatus()) ? "支付成功" : rawResp.getTradeStatus())
                        .success(state == PayTradeState.SUCCESS)
                        .rawResponse(rawResp)
                        .build();
            } else if ("40004".equals(rawResp.getCode()) && "ACQ.TRADE_NOT_EXIST".equals(rawResp.getSubCode())) {
                throw new PayTradeException(PayResultCode.PAY_ORDER_NOT_FOUND, rawResp.getSubCode(), rawResp.getSubMsg());
            } else {
                throw new PayTradeException(PayResultCode.PAY_TRADE_STATE_INVALID,
                        rawResp.getSubCode() != null ? rawResp.getSubCode() : rawResp.getCode(),
                        rawResp.getSubMsg() != null ? rawResp.getSubMsg() : rawResp.getMsg());
            }
        });
    }

    /**
     * 单标识符重载：根据商户订单号查询默认应用订单
     *
     * @param outTradeNo 商户订单号
     * @return 统一交易查询结果响应
     */
    public PayResponse queryOrder(String outTradeNo) {
        return queryOrder(AlipayPayRequest.builder().outTradeNo(outTradeNo).build());
    }

    /**
     * 单标识符重载：指定应用别名/AppId 查询订单
     *
     * @param appKey     应用别名或 AppId
     * @param outTradeNo 商户订单号
     * @return 统一交易查询结果响应
     */
    public PayResponse queryOrder(String appKey, String outTradeNo) {
        return queryOrder(AlipayPayRequest.builder().appKey(appKey).outTradeNo(outTradeNo).build());
    }

    // =========================================================================
    // 7. 关闭订单 (closeOrder)
    // =========================================================================

    /**
     * 关闭未付款的支付宝订单
     *
     * @param request 关闭请求参数（outTradeNo 或 tradeNo 必须提供其一）
     * @return 关闭操作响应
     */
    public PayResponse closeOrder(AlipayPayRequest request) {
        validateQueryRequest(request);
        NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved = resolveAppDetail(request);
        AlipayAppProperties appProps = resolved.properties();
        AlipayClientHolder holder = getClientHolder(resolved);
        String appAuthToken = resolveAppAuthToken(appProps, request);

        return executeWithExceptionTranslation("closeOrder", () -> {
            AlipayTradeCloseRequest alipayRequest = new AlipayTradeCloseRequest();
            AlipayTradeCloseModel model = new AlipayTradeCloseModel();
            if (request.getOutTradeNo() != null && !request.getOutTradeNo().isBlank()) {
                model.setOutTradeNo(request.getOutTradeNo());
            }
            if (request.getTradeNo() != null && !request.getTradeNo().isBlank()) {
                model.setTradeNo(request.getTradeNo());
            }
            alipayRequest.setBizModel(model);

            AlipayTradeCloseResponse rawResp = executeApi(holder, alipayRequest, appAuthToken);

            if (rawResp.isSuccess()) {
                return PayResponse.builder()
                        .channel(PayChannel.ALIPAY)
                        .outTradeNo(rawResp.getOutTradeNo() != null ? rawResp.getOutTradeNo() : request.getOutTradeNo())
                        .transactionId(rawResp.getTradeNo())
                        .tradeState(PayTradeState.CLOSED)
                        .rawTradeState(PayTradeState.CLOSED.getCode())
                        .tradeStateDesc("订单已成功关闭")
                        .success(true)
                        .rawResponse(rawResp)
                        .build();
            } else {
                throw new PayTradeException(PayResultCode.PAY_TRADE_STATE_INVALID,
                        rawResp.getSubCode() != null ? rawResp.getSubCode() : rawResp.getCode(),
                        rawResp.getSubMsg() != null ? rawResp.getSubMsg() : rawResp.getMsg());
            }
        });
    }

    /**
     * 单标识符重载：关闭当前默认应用的未付款订单
     *
     * @param outTradeNo 商户订单号
     * @return 关闭操作响应
     */
    public PayResponse closeOrder(String outTradeNo) {
        return closeOrder(AlipayPayRequest.builder().outTradeNo(outTradeNo).build());
    }

    /**
     * 单标识符重载：指定应用别名/AppId 关闭未付款订单
     *
     * @param appKey     应用别名或 AppId
     * @param outTradeNo 商户订单号
     * @return 关闭操作响应
     */
    public PayResponse closeOrder(String appKey, String outTradeNo) {
        return closeOrder(AlipayPayRequest.builder().appKey(appKey).outTradeNo(outTradeNo).build());
    }

    // =========================================================================
    // 8. 撤销订单 (cancelOrder，当面付超时冲正)
    // =========================================================================

    /**
     * 撤销支付宝当面付订单（支持超时冲正与自动关单/退款）
     *
     * @param request 撤销请求参数（outTradeNo 或 tradeNo 必须提供其一）
     * @return 撤销操作响应
     */
    public PayResponse cancelOrder(AlipayPayRequest request) {
        validateQueryRequest(request);
        NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved = resolveAppDetail(request);
        AlipayAppProperties appProps = resolved.properties();
        AlipayClientHolder holder = getClientHolder(resolved);
        String appAuthToken = resolveAppAuthToken(appProps, request);

        return executeWithExceptionTranslation("cancelOrder", () -> {
            AlipayTradeCancelRequest alipayRequest = new AlipayTradeCancelRequest();
            AlipayTradeCancelModel model = new AlipayTradeCancelModel();
            if (request.getOutTradeNo() != null && !request.getOutTradeNo().isBlank()) {
                model.setOutTradeNo(request.getOutTradeNo());
            }
            if (request.getTradeNo() != null && !request.getTradeNo().isBlank()) {
                model.setTradeNo(request.getTradeNo());
            }
            alipayRequest.setBizModel(model);

            AlipayTradeCancelResponse rawResp = executeApi(holder, alipayRequest, appAuthToken);

            if (rawResp.isSuccess()) {
                String action = rawResp.getAction() != null ? rawResp.getAction() : "close";
                return PayResponse.builder()
                        .channel(PayChannel.ALIPAY)
                        .outTradeNo(rawResp.getOutTradeNo() != null ? rawResp.getOutTradeNo() : request.getOutTradeNo())
                        .transactionId(rawResp.getTradeNo())
                        .tradeState(PayTradeState.REVOKED)
                        .rawTradeState(rawResp.getCode())
                        .tradeStateDesc("订单已撤销冲正(action=" + action + ")")
                        .success(true)
                        .rawResponse(rawResp)
                        .build();
            } else {
                throw new PayTradeException(PayResultCode.PAY_TRADE_STATE_INVALID,
                        rawResp.getSubCode() != null ? rawResp.getSubCode() : rawResp.getCode(),
                        rawResp.getSubMsg() != null ? rawResp.getSubMsg() : rawResp.getMsg());
            }
        });
    }

    /**
     * 单标识符重载：撤销当前默认应用的当面付订单
     *
     * @param outTradeNo 商户订单号
     * @return 撤销操作响应
     */
    public PayResponse cancelOrder(String outTradeNo) {
        return cancelOrder(AlipayPayRequest.builder().outTradeNo(outTradeNo).build());
    }

    /**
     * 单标识符重载：指定应用别名/AppId 撤销订单
     *
     * @param appKey     应用别名或 AppId
     * @param outTradeNo 商户订单号
     * @return 撤销操作响应
     */
    public PayResponse cancelOrder(String appKey, String outTradeNo) {
        return cancelOrder(AlipayPayRequest.builder().appKey(appKey).outTradeNo(outTradeNo).build());
    }

    // =========================================================================
    // 9. 统一退款申请 (refund)
    // =========================================================================

    /**
     * 发起支付宝交易退款（支持多次部分退款与全额退款）
     * <p>
     * 自动将商户退款单号 {@code outRefundNo} 映射为支付宝专有的 {@code out_request_no}，
     * 杜绝同一订单多次部分退款被误判为重复提交而被拦截。
     * </p>
     *
     * @param request 支付宝退款请求参数
     * @return 统一退款响应出参
     */
    public PayRefundResponse refund(AlipayRefundRequest request) {
        validateRefundRequest(request);
        NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved = resolveAppDetail(request.getAppKey());
        AlipayAppProperties appProps = resolved.properties();
        AlipayClientHolder holder = getClientHolder(resolved);
        String appAuthToken = resolveAppAuthToken(appProps, request.getAppAuthToken());

        return executeWithExceptionTranslation("refund", () -> {
            AlipayTradeRefundRequest alipayRequest = new AlipayTradeRefundRequest();
            if (request.getNotifyUrl() != null && !request.getNotifyUrl().isBlank()) {
                alipayRequest.setNotifyUrl(request.getNotifyUrl());
            }

            AlipayTradeRefundModel model = new AlipayTradeRefundModel();
            if (request.getOutTradeNo() != null && !request.getOutTradeNo().isBlank()) {
                model.setOutTradeNo(request.getOutTradeNo());
            }
            if (request.getTradeNo() != null && !request.getTradeNo().isBlank()) {
                model.setTradeNo(request.getTradeNo());
            }
            model.setRefundAmount(formatAmount(request.getRefundAmount()));
            model.setRefundReason(request.getReason());
            model.setOutRequestNo(request.getOutRefundNo()); // 关键四要素映射
            alipayRequest.setBizModel(model);

            AlipayTradeRefundResponse rawResp = executeApi(holder, alipayRequest, appAuthToken);

            if (rawResp.isSuccess()) {
                BigDecimal refundFee = null;
                if (rawResp.getRefundFee() != null && !rawResp.getRefundFee().isBlank()) {
                    refundFee = new BigDecimal(rawResp.getRefundFee());
                }
                if (refundFee == null) {
                    refundFee = request.getRefundAmount();
                }

                // 支付宝即时退款响应需严格校验 fund_change == "Y" 方确认资金退回，否则保守认定为 PROCESSING 待核验
                boolean fundChanged = rawResp.getFundChange() != null
                        && "Y".equalsIgnoreCase(rawResp.getFundChange().trim());
                PayRefundState refundState = fundChanged ? PayRefundState.SUCCESS : PayRefundState.PROCESSING;
                String rawRefundState = rawResp.getFundChange() != null && !rawResp.getFundChange().isBlank()
                        ? rawResp.getFundChange()
                        : rawResp.getCode();
                String defaultDesc = fundChanged ? "退款成功" : "退款处理中";

                return PayRefundResponse.builder()
                        .channel(PayChannel.ALIPAY)
                        .outTradeNo(rawResp.getOutTradeNo() != null ? rawResp.getOutTradeNo() : request.getOutTradeNo())
                        .transactionId(rawResp.getTradeNo())
                        .outRefundNo(request.getOutRefundNo())
                        .totalAmount(request.getTotalAmount())
                        .refundAmount(refundFee)
                        .refundState(refundState)
                        .rawRefundState(rawRefundState)
                        .refundStateDesc(rawResp.getMsg() != null ? rawResp.getMsg() : defaultDesc)
                        .success(true)
                        .rawResponse(rawResp)
                        .build();
            } else {
                throw new PayTradeException(PayResultCode.PAY_TRADE_STATE_INVALID,
                        rawResp.getSubCode() != null ? rawResp.getSubCode() : rawResp.getCode(),
                        rawResp.getSubMsg() != null ? rawResp.getSubMsg() : rawResp.getMsg());
            }
        });
    }

    /**
     * 基于顶层统一退款请求模型发起支付宝退款
     *
     * @param request 顶层统一退款请求入参
     * @return 统一退款响应出参
     */
    public PayRefundResponse refund(UnifiedRefundRequest request) {
        if (request == null) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "统一退款请求入参不能为空");
        }
        request.validate();
        return refund(AlipayRefundRequest.builder()
                .appKey(request.getMerchantKey())
                .outTradeNo(request.getOutTradeNo())
                .tradeNo(request.getTransactionId())
                .outRefundNo(request.getOutRefundNo())
                .totalAmount(request.getTotalAmount())
                .refundAmount(request.getRefundAmount())
                .reason(request.getReason())
                .notifyUrl(request.getNotifyUrl())
                .appAuthToken(request.getAppAuthToken())
                .build());
    }

    // =========================================================================
    // 10. 统一退款查询 (queryRefund)
    // =========================================================================

    /**
     * 查询支付宝单笔退款状态
     *
     * @param request 支付宝退款查询参数
     * @return 统一退款响应出参
     */
    public PayRefundResponse queryRefund(AlipayRefundRequest request) {
        if (request == null) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "支付宝退款查询请求入参不能为空");
        }
        if (request.getOutRefundNo() == null || request.getOutRefundNo().isBlank()) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "查询支付宝退款必须提供商户退款单号 [outRefundNo]");
        }
        if ((request.getOutTradeNo() == null || request.getOutTradeNo().isBlank())
                && (request.getTradeNo() == null || request.getTradeNo().isBlank())) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "查询支付宝退款必须提供商户原订单号 [outTradeNo] 或支付宝交易号 [tradeNo]");
        }
        NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved = resolveAppDetail(request.getAppKey());
        AlipayAppProperties appProps = resolved.properties();
        AlipayClientHolder holder = getClientHolder(resolved);
        String appAuthToken = resolveAppAuthToken(appProps, request.getAppAuthToken());

        return executeWithExceptionTranslation("queryRefund", () -> {
            AlipayTradeFastpayRefundQueryRequest alipayRequest = new AlipayTradeFastpayRefundQueryRequest();
            AlipayTradeFastpayRefundQueryModel model = new AlipayTradeFastpayRefundQueryModel();
            if (request.getOutTradeNo() != null && !request.getOutTradeNo().isBlank()) {
                model.setOutTradeNo(request.getOutTradeNo());
            }
            if (request.getTradeNo() != null && !request.getTradeNo().isBlank()) {
                model.setTradeNo(request.getTradeNo());
            }
            model.setOutRequestNo(request.getOutRefundNo());
            alipayRequest.setBizModel(model);

            AlipayTradeFastpayRefundQueryResponse rawResp = executeApi(holder, alipayRequest, appAuthToken);

            if (rawResp.isSuccess()) {
                BigDecimal totalAmount = null;
                BigDecimal refundAmount = null;
                if (rawResp.getTotalAmount() != null && !rawResp.getTotalAmount().isBlank()) {
                    totalAmount = new BigDecimal(rawResp.getTotalAmount());
                }
                if (rawResp.getRefundAmount() != null && !rawResp.getRefundAmount().isBlank()) {
                    refundAmount = new BigDecimal(rawResp.getRefundAmount());
                }
                if (totalAmount == null) {
                    totalAmount = request.getTotalAmount();
                }
                if (refundAmount == null) {
                    refundAmount = request.getRefundAmount();
                }

                PayRefundState state = mapRefundState(rawResp.getRefundStatus());
                return PayRefundResponse.builder()
                        .channel(PayChannel.ALIPAY)
                        .outTradeNo(rawResp.getOutTradeNo() != null ? rawResp.getOutTradeNo() : request.getOutTradeNo())
                        .transactionId(rawResp.getTradeNo() != null ? rawResp.getTradeNo() : request.getTradeNo())
                        .outRefundNo(rawResp.getOutRequestNo() != null ? rawResp.getOutRequestNo() : request.getOutRefundNo())
                        .totalAmount(totalAmount)
                        .refundAmount(refundAmount)
                        .refundState(state)
                        .rawRefundState(rawResp.getRefundStatus() != null ? rawResp.getRefundStatus() : rawResp.getCode())
                        .refundStateDesc(rawResp.getRefundReason() != null
                                ? rawResp.getRefundReason()
                                : (state == PayRefundState.SUCCESS ? "退款成功" : "退款处理中"))
                        .success(true)
                        .rawResponse(rawResp)
                        .build();
            } else {
                throw new PayTradeException(PayResultCode.PAY_TRADE_STATE_INVALID,
                        rawResp.getSubCode() != null ? rawResp.getSubCode() : rawResp.getCode(),
                        rawResp.getSubMsg() != null ? rawResp.getSubMsg() : rawResp.getMsg());
            }
        });
    }

    /**
     * 单标识符重载：查询当前默认应用的退款状态
     *
     * @param outTradeNo  商户原订单号
     * @param outRefundNo 商户退款单号
     * @return 统一退款响应出参
     */
    public PayRefundResponse queryRefund(String outTradeNo, String outRefundNo) {
        return queryRefund(AlipayRefundRequest.builder().outTradeNo(outTradeNo).outRefundNo(outRefundNo).build());
    }

    /**
     * 单标识符重载：指定应用别名查询退款状态
     *
     * @param appKey      应用别名或 AppId
     * @param outTradeNo  商户原订单号
     * @param outRefundNo 商户退款单号
     * @return 统一退款响应出参
     */
    public PayRefundResponse queryRefund(String appKey, String outTradeNo, String outRefundNo) {
        return queryRefund(AlipayRefundRequest.builder().appKey(appKey).outTradeNo(outTradeNo).outRefundNo(outRefundNo).build());
    }

    /**
     * 将支付宝原生退款状态映射为统一退款状态枚举
     *
     * @param alipayRefundStatus 支付宝 refund_status 字符串
     * @return 标准化统一退款状态（仅 REFUND_SUCCESS 映射 SUCCESS，其余一律为 PROCESSING）
     */
    public static PayRefundState mapRefundState(String alipayRefundStatus) {
        if (alipayRefundStatus != null && "REFUND_SUCCESS".equalsIgnoreCase(alipayRefundStatus.trim())) {
            return PayRefundState.SUCCESS;
        }
        return PayRefundState.PROCESSING;
    }

    private void validateRefundRequest(AlipayRefundRequest request) {
        if (request == null) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "支付宝退款请求入参不能为空");
        }
        request.validate();
    }

    // =========================================================================
    // 10. 单笔资金转账 (transfer)
    // =========================================================================

    /**
     * 发起支付宝单笔资金转账（到支付宝账户或银行卡）
     *
     * @param appKey  应用别名或 AppId（可选）
     * @param request 支付宝转账专有请求参数
     * @return 统一转账响应出参
     */
    public PayTransferResponse transfer(String appKey, AlipayTransferRequest request) {
        assertTransferEnabled();
        validateTransferRequest(request);

        String key = (appKey != null && !appKey.isBlank()) ? appKey : request.getAppKey();
        NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved = resolveAppDetail(key);
        AlipayAppProperties appProps = resolved.properties();
        AlipayClientHolder holder = getClientHolder(resolved);

        AlipayFundTransUniTransferRequest alipayRequest = new AlipayFundTransUniTransferRequest();
        AlipayFundTransUniTransferModel model = new AlipayFundTransUniTransferModel();

        model.setOutBizNo(request.getOutBizNo());
        model.setTransAmount(formatAmount(request.getAmount()));
        model.setProductCode(request.getProductCode() != null && !request.getProductCode().isBlank()
                ? request.getProductCode()
                : "TRANS_ACCOUNT_NO_PWD");
        model.setBizScene(request.getBizScene() != null && !request.getBizScene().isBlank()
                ? request.getBizScene()
                : "DIRECT_TRANSFER");
        model.setOrderTitle(request.getOrderTitle() != null && !request.getOrderTitle().isBlank()
                ? request.getOrderTitle()
                : "单笔转账");
        if (request.getRemark() != null && !request.getRemark().isBlank()) {
            model.setRemark(request.getRemark());
        }

        Participant payeeInfo = new Participant();
        payeeInfo.setIdentity(request.getPayeeAccount());
        payeeInfo.setIdentityType(request.getPayeeType() != null && !request.getPayeeType().isBlank()
                ? request.getPayeeType()
                : "ALIPAY_LOGON_ID");
        if (request.getPayeeRealName() != null && !request.getPayeeRealName().isBlank()) {
            payeeInfo.setName(request.getPayeeRealName());
        }
        model.setPayeeInfo(payeeInfo);

        alipayRequest.setBizModel(model);

        log.debug("Initiating Alipay single transfer: outBizNo={}, amount={}, payeeAccount={}, payeeRealName={}",
                request.getOutBizNo(), request.getAmount(),
                DesensitizeUtil.maskKeepHeadTail(request.getPayeeAccount(), 2, 2),
                DesensitizeUtil.chineseName(request.getPayeeRealName()));

        AlipayFundTransUniTransferResponse response = executeWithExceptionTranslation("transfer",
                () -> executeApi(holder, alipayRequest, resolveAppAuthToken(appProps, (String) null)));

        if (!response.isSuccess()) {
            throw new PayTradeException(PayResultCode.PAY_GATEWAY_ERROR,
                    response.getSubCode() != null ? response.getSubCode() : response.getCode(),
                    response.getSubMsg() != null ? response.getSubMsg() : response.getMsg());
        }

        PayTransferState state = mapAlipayTransferStatus(response.getStatus());

        return PayTransferResponse.builder()
                .channel(PayChannel.ALIPAY)
                .outBizNo(response.getOutBizNo() != null ? response.getOutBizNo() : request.getOutBizNo())
                .orderId(response.getOrderId())
                .payFundOrderId(response.getPayFundOrderId())
                .status(state)
                .amount(request.getAmount())
                .payeeAccount(request.getPayeeAccount())
                .payeeRealName(request.getPayeeRealName())
                .payTime(response.getTransDate())
                .rawResponse(response)
                .build();
    }

    /**
     * 发起支付宝单笔资金转账（默认应用）
     *
     * @param request 支付宝转账专有请求参数
     * @return 统一转账响应出参
     */
    public PayTransferResponse transfer(AlipayTransferRequest request) {
        return transfer(null, request);
    }

    /**
     * 查询支付宝单笔转账状态（支持自定义 productCode 与 bizScene）
     *
     * @param appKey      应用别名或 AppId（可选）
     * @param outBizNo    商家唯一转账订单号
     * @param orderId     支付宝转账单据号（可选）
     * @param productCode 业务产品码（可选，默认 TRANS_ACCOUNT_NO_PWD）
     * @param bizScene    业务场景（可选，默认 DIRECT_TRANSFER）
     * @return 统一转账响应出参
     */
    public PayTransferResponse queryTransfer(String appKey, String outBizNo, String orderId, String productCode, String bizScene) {
        assertTransferEnabled();
        if ((outBizNo == null || outBizNo.isBlank()) && (orderId == null || orderId.isBlank())) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "商户转账单号 [outBizNo] 与支付宝转账单号 [orderId] 不能同时为空");
        }

        NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved = resolveAppDetail(appKey);
        AlipayAppProperties appProps = resolved.properties();
        AlipayClientHolder holder = getClientHolder(resolved);

        AlipayFundTransCommonQueryRequest queryRequest = new AlipayFundTransCommonQueryRequest();
        AlipayFundTransCommonQueryModel model = new AlipayFundTransCommonQueryModel();
        model.setBizScene(bizScene != null && !bizScene.isBlank() ? bizScene : "DIRECT_TRANSFER");
        model.setProductCode(productCode != null && !productCode.isBlank() ? productCode : "TRANS_ACCOUNT_NO_PWD");
        if (outBizNo != null && !outBizNo.isBlank()) {
            model.setOutBizNo(outBizNo);
        }
        if (orderId != null && !orderId.isBlank()) {
            model.setOrderId(orderId);
        }
        queryRequest.setBizModel(model);

        AlipayFundTransCommonQueryResponse response = executeWithExceptionTranslation("queryTransfer",
                () -> executeApi(holder, queryRequest, resolveAppAuthToken(appProps, (String) null)));

        if (!response.isSuccess()) {
            throw new PayTradeException(PayResultCode.PAY_GATEWAY_ERROR,
                    response.getSubCode() != null ? response.getSubCode() : response.getCode(),
                    response.getSubMsg() != null ? response.getSubMsg() : response.getMsg());
        }

        PayTransferState state = mapAlipayTransferStatus(response.getStatus());

        BigDecimal transAmount = parseTransferDecimal(response.getTransAmount(), "转账金额", response.getCode());
        BigDecimal fee = parseTransferDecimal(response.getOrderFee(), "转账手续费", response.getCode());
        String failReason = PayTextUtil.firstNonBlankText(
                response.getFailReason(),
                response.getSubOrderFailReason(),
                response.getFailInstReason(),
                extractJsonTextField(response.getBody(), "alipay_fund_trans_common_query_response", "fail_reason"),
                response.getSubMsg());
        String errorCode = PayTextUtil.firstNonBlankText(
                response.getErrorCode(),
                response.getSubOrderErrorCode(),
                response.getFailInstErrorCode(),
                extractJsonTextField(response.getBody(), "alipay_fund_trans_common_query_response", "error_code"),
                response.getSubCode());

        return PayTransferResponse.builder()
                .channel(PayChannel.ALIPAY)
                .outBizNo(response.getOutBizNo())
                .orderId(response.getOrderId())
                .payFundOrderId(response.getPayFundOrderId())
                .status(state)
                .amount(transAmount)
                .fee(fee)
                .payeeAccount(response.getReceiverOpenId() != null ? response.getReceiverOpenId() : response.getReceiverUserId())
                .payTime(response.getPayDate() != null ? response.getPayDate() : response.getArrivalTimeEnd())
                .failReason(failReason)
                .errorCode(errorCode)
                .rawResponse(response)
                .build();
    }

    private BigDecimal parseTransferDecimal(String rawValue, String fieldDesc, String code) {
        if (rawValue == null || rawValue.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(rawValue.trim());
        } catch (Exception e) {
            throw new PayTradeException(PayResultCode.PAY_GATEWAY_ERROR,
                    code, "支付宝转账" + fieldDesc + "解析失败: [" + rawValue + "]", e);
        }
    }

    private static String extractJsonTextField(String body, String wrapperNode, String fieldName) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode root = JsonUtil.readTree(body);
            if (root == null) {
                return null;
            }
            JsonNode direct = root.get(fieldName);
            if (direct != null && direct.isValueNode() && !direct.isNull()) {
                return direct.asText();
            }
            if (wrapperNode != null && root.has(wrapperNode)) {
                JsonNode nested = root.get(wrapperNode).get(fieldName);
                if (nested != null && nested.isValueNode() && !nested.isNull()) {
                    return nested.asText();
                }
            }
        } catch (RuntimeException e) {
            log.debug("Failed to parse JSON body when extracting [{}]: {}", fieldName, e.getMessage());
        }
        return null;
    }

    /**
     * 查询支付宝单笔转账状态
     *
     * @param appKey   应用别名或 AppId（可选）
     * @param outBizNo 商家唯一转账订单号
     * @param orderId  支付宝转账单据号（可选）
     * @return 统一转账响应出参
     */
    public PayTransferResponse queryTransfer(String appKey, String outBizNo, String orderId) {
        return queryTransfer(appKey, outBizNo, orderId, null, null);
    }

    /**
     * 查询支付宝单笔转账状态（默认应用）
     *
     * @param outBizNo 商家唯一转账订单号
     * @param orderId  支付宝转账单据号（可选）
     * @return 统一转账响应出参
     */
    public PayTransferResponse queryTransfer(String outBizNo, String orderId) {
        return queryTransfer(null, outBizNo, orderId);
    }

    /**
     * 查询支付宝单笔转账状态（仅凭商户订单号，默认应用）
     *
     * @param outBizNo 商家唯一转账订单号
     * @return 统一转账响应出参
     */
    public PayTransferResponse queryTransfer(String outBizNo) {
        return queryTransfer(null, outBizNo, null);
    }

    /**
     * 将支付宝原生转账单据状态映射为统一转账状态机
     *
     * @param status 支付宝 status 字符串
     * @return 标准化转账状态
     */
    public static PayTransferState mapAlipayTransferStatus(String status) {
        if (status == null || status.isBlank()) {
            return PayTransferState.SUCCESS;
        }
        return switch (status.trim().toUpperCase()) {
            case "SUCCESS" -> PayTransferState.SUCCESS;
            case "FAIL" -> PayTransferState.FAIL;
            case "DEALING", "WAIT_PAY" -> PayTransferState.PROCESSING;
            case "REFUND" -> PayTransferState.REFUND;
            case "CLOSED" -> PayTransferState.CLOSED;
            default -> PayTransferState.PROCESSING;
        };
    }

    private void validateTransferRequest(AlipayTransferRequest request) {
        if (request == null) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "支付宝转账请求入参不能为空");
        }
        if (request.getOutBizNo() == null || request.getOutBizNo().isBlank()) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "商户转账唯一单号 [outBizNo] 不能为空");
        }
        if (request.getAmount() == null || request.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new PayException(PayResultCode.PAY_AMOUNT_INVALID, "转账金额 [amount] 必须大于 0 元");
        }
        BigDecimal stripped = request.getAmount().stripTrailingZeros();
        if (stripped.scale() > 2) {
            throw new PayException(PayResultCode.PAY_AMOUNT_INVALID,
                    "转账金额小数位不能超过 2 位（分）：" + request.getAmount());
        }
        if (request.getPayeeAccount() == null || request.getPayeeAccount().isBlank()) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "收款人账号 [payeeAccount] 不能为空");
        }
    }

    // =========================================================================
    // 11. 财务对账单下载 (Financial Bill Download)
    // =========================================================================

    /**
     * 查询账单下载地址（返回 30s 内有效的直链 URL）
     *
     * @param billType 账单类型：trade（交易账单）、signcustomer（账务账单）
     * @param billDate 账单日期（日账单格式 yyyy-MM-dd，月账单格式 yyyy-MM）
     * @return 官方查询响应（含 billDownloadUrl 与 billFileCode）
     */
    public AlipayDataDataserviceBillDownloadurlQueryResponse queryBillDownloadUrl(String billType, String billDate) {
        return queryBillDownloadUrl(billType, billDate, null);
    }

    /**
     * 查询账单下载地址（指定应用/商户标识）
     *
     * @param billType    账单类型
     * @param billDate    账单日期
     * @param merchantKey 多商户标识
     * @return 官方查询响应
     */
    public AlipayDataDataserviceBillDownloadurlQueryResponse queryBillDownloadUrl(String billType, String billDate, String merchantKey) {
        if (billDate == null || billDate.isBlank()) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "支付宝对账单日期 [billDate] 不能为空");
        }
        String realBillType = (billType != null && !billType.isBlank()) ? billType : "trade";
        NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved = resolveAppDetail(merchantKey);
        AlipayAppProperties appProps = resolved.properties();
        AlipayClientHolder holder = getClientHolder(resolved);
        String appAuthToken = resolveAppAuthToken(appProps, (String) null);

        return executeWithExceptionTranslation("queryBillDownloadUrl", () -> {
            AlipayDataDataserviceBillDownloadurlQueryRequest alipayRequest = new AlipayDataDataserviceBillDownloadurlQueryRequest();
            AlipayDataDataserviceBillDownloadurlQueryModel model = new AlipayDataDataserviceBillDownloadurlQueryModel();
            model.setBillType(realBillType);
            model.setBillDate(billDate);
            alipayRequest.setBizModel(model);

            AlipayDataDataserviceBillDownloadurlQueryResponse response = executeApi(holder, alipayRequest, appAuthToken);
            if (!response.isSuccess()) {
                throw new PayTradeException(PayResultCode.PAY_GATEWAY_ERROR,
                        response.getSubCode() != null ? response.getSubCode() : response.getCode(),
                        response.getSubMsg() != null ? response.getSubMsg() : response.getMsg());
            }
            return response;
        });
    }

    /**
     * 获取账单下载链接 URL
     *
     * @param billType 账单类型 (trade / signcustomer)
     * @param billDate 账单日期
     * @return 30s 有效的下载地址
     */
    public String getBillDownloadUrl(String billType, String billDate) {
        return getBillDownloadUrl(billType, billDate, null);
    }

    /**
     * 获取账单下载链接 URL（指定商户）
     */
    public String getBillDownloadUrl(String billType, String billDate, String merchantKey) {
        return queryBillDownloadUrl(billType, billDate, merchantKey).getBillDownloadUrl();
    }

    /**
     * 直接下载账单 ZIP 字节输入流（一步到位）
     *
     * @param billType 账单类型 (trade / signcustomer)
     * @param billDate 账单日期 (yyyy-MM-dd)
     * @return 账单 ZIP 输入流
     */
    public InputStream downloadBillStream(String billType, String billDate) {
        return downloadBillStream(billType, billDate, null);
    }

    /**
     * 直接下载账单 ZIP 字节输入流（指定商户）
     */
    public InputStream downloadBillStream(String billType, String billDate, String merchantKey) {
        String downloadUrl = getBillDownloadUrl(billType, billDate, merchantKey);
        return downloadBillStream(downloadUrl);
    }

    /**
     * 根据任意直链下载地址拉取输入流（仅允许 http/https 协议，校验 HTTP 2xx 并复用前置超时配置）
     *
     * @param downloadUrl 账单下载地址
     * @return 字节流（关闭时自动释放底层 HTTP 连接）
     */
    public InputStream downloadBillStream(String downloadUrl) {
        if (downloadUrl == null || downloadUrl.isBlank()) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "支付宝对账单下载地址不能为空");
        }
        URI uri;
        try {
            uri = URI.create(downloadUrl.trim());
        } catch (IllegalArgumentException e) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "支付宝对账单下载地址格式非法: " + downloadUrl, e);
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID,
                    "支付宝对账单下载地址仅支持 http/https 协议: " + scheme);
        }
        if (billStreamDownloader != null) {
            return billStreamDownloader.apply(downloadUrl);
        }

        PayHttpProperties httpProps = PayHttpProperties.orDefault(
                payProperties.getAlipay() != null ? payProperties.getAlipay().getHttp() : null);
        int connectTimeoutMs = httpProps.resolveConnectTimeoutMs();
        int readTimeoutMs = httpProps.resolveReadTimeoutMs();

        return executeWithExceptionTranslation("downloadBillStream", () -> {
            HttpURLConnection conn = (HttpURLConnection) uri.toURL().openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            try {
                int status = conn.getResponseCode();
                if (status < 200 || status >= 300) {
                    try (InputStream err = conn.getErrorStream()) {
                        if (err != null) {
                            err.readAllBytes();
                        }
                    } catch (IOException ignored) {
                        // 忽略错误响应体读取异常，确保后续释放连接
                    }
                    conn.disconnect();
                    throw new PayNetworkException("下载支付宝对账单失败，HTTP 状态码: " + status);
                }
                InputStream bodyStream = conn.getInputStream();
                return new FilterInputStream(bodyStream) {
                    @Override
                    public void close() throws IOException {
                        try {
                            super.close();
                        } finally {
                            conn.disconnect();
                        }
                    }
                };
            } catch (IOException | RuntimeException e) {
                conn.disconnect();
                throw e;
            }
        });
    }

    /**
     * 注入自定义对账单流式下载器（包可见，主要供单元测试脱机离线使用）
     */
    void setBillStreamDownloader(Function<String, InputStream> billStreamDownloader) {
        this.billStreamDownloader = billStreamDownloader;
    }

    // =========================================================================
    // 11.5 支付宝交易分账与结算 (Alipay Royalty Profit Sharing)
    // =========================================================================

    /**
     * 绑定支付宝分账接收方关系（默认应用，alipay.trade.royalty.relation.bind）
     *
     * @param model 分账关系绑定请求模型
     * @return 绑定结果响应
     */
    public AlipayTradeRoyaltyRelationBindResponse bindRoyaltyRelation(AlipayTradeRoyaltyRelationBindModel model) {
        return bindRoyaltyRelation(null, null, model);
    }

    /**
     * 绑定支付宝分账接收方关系（指定应用）
     *
     * @param appKey 应用别名或 AppId（可选）
     * @param model  分账关系绑定请求模型
     * @return 绑定结果响应
     */
    public AlipayTradeRoyaltyRelationBindResponse bindRoyaltyRelation(String appKey,
                                                                      AlipayTradeRoyaltyRelationBindModel model) {
        return bindRoyaltyRelation(appKey, null, model);
    }

    /**
     * 绑定支付宝分账接收方关系（指定应用及服务商授权令牌）
     *
     * @param appKey       应用别名或 AppId（可选）
     * @param appAuthToken 服务商第三方应用授权令牌（可选）
     * @param model        分账关系绑定请求模型
     * @return 绑定结果响应
     */
    public AlipayTradeRoyaltyRelationBindResponse bindRoyaltyRelation(String appKey,
                                                                      String appAuthToken,
                                                                      AlipayTradeRoyaltyRelationBindModel model) {
        assertProfitSharingEnabled();
        if (model == null) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "支付宝分账关系绑定请求入参不能为空");
        }
        validateRoyaltyRelationModel(model.getOutRequestNo(), model.getReceiverList(), "绑定");
        AlipayTradeRoyaltyRelationBindRequest request = new AlipayTradeRoyaltyRelationBindRequest();
        request.setBizModel(model);
        return executeRoyaltyApi("bindRoyaltyRelation", appKey, appAuthToken, request);
    }

    /**
     * 解绑支付宝分账接收方关系（默认应用，alipay.trade.royalty.relation.unbind）
     *
     * @param model 分账关系解绑请求模型
     * @return 解绑结果响应
     */
    public AlipayTradeRoyaltyRelationUnbindResponse unbindRoyaltyRelation(AlipayTradeRoyaltyRelationUnbindModel model) {
        return unbindRoyaltyRelation(null, null, model);
    }

    /**
     * 解绑支付宝分账接收方关系（指定应用）
     *
     * @param appKey 应用别名或 AppId（可选）
     * @param model  分账关系解绑请求模型
     * @return 解绑结果响应
     */
    public AlipayTradeRoyaltyRelationUnbindResponse unbindRoyaltyRelation(String appKey,
                                                                          AlipayTradeRoyaltyRelationUnbindModel model) {
        return unbindRoyaltyRelation(appKey, null, model);
    }

    /**
     * 解绑支付宝分账接收方关系（指定应用及服务商授权令牌）
     *
     * @param appKey       应用别名或 AppId（可选）
     * @param appAuthToken 服务商第三方应用授权令牌（可选）
     * @param model        分账关系解绑请求模型
     * @return 解绑结果响应
     */
    public AlipayTradeRoyaltyRelationUnbindResponse unbindRoyaltyRelation(String appKey,
                                                                          String appAuthToken,
                                                                          AlipayTradeRoyaltyRelationUnbindModel model) {
        assertProfitSharingEnabled();
        if (model == null) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "支付宝分账关系解绑请求入参不能为空");
        }
        validateRoyaltyRelationModel(model.getOutRequestNo(), model.getReceiverList(), "解绑");
        AlipayTradeRoyaltyRelationUnbindRequest request = new AlipayTradeRoyaltyRelationUnbindRequest();
        request.setBizModel(model);
        return executeRoyaltyApi("unbindRoyaltyRelation", appKey, appAuthToken, request);
    }

    /**
     * 分页批量查询支付宝分账接收方关系（默认应用，alipay.trade.royalty.relation.batchquery）
     *
     * @param model 分页查询请求模型
     * @return 查询结果响应
     */
    public AlipayTradeRoyaltyRelationBatchqueryResponse batchQueryRoyaltyRelation(
            AlipayTradeRoyaltyRelationBatchqueryModel model) {
        return batchQueryRoyaltyRelation(null, null, model);
    }

    /**
     * 分页批量查询支付宝分账接收方关系（指定应用）
     *
     * @param appKey 应用别名或 AppId（可选）
     * @param model  分页查询请求模型
     * @return 查询结果响应
     */
    public AlipayTradeRoyaltyRelationBatchqueryResponse batchQueryRoyaltyRelation(
            String appKey,
            AlipayTradeRoyaltyRelationBatchqueryModel model) {
        return batchQueryRoyaltyRelation(appKey, null, model);
    }

    /**
     * 分页批量查询支付宝分账接收方关系（指定应用及服务商授权令牌）
     *
     * @param appKey       应用别名或 AppId（可选）
     * @param appAuthToken 服务商第三方应用授权令牌（可选）
     * @param model        分页查询请求模型
     * @return 查询结果响应
     */
    public AlipayTradeRoyaltyRelationBatchqueryResponse batchQueryRoyaltyRelation(
            String appKey,
            String appAuthToken,
            AlipayTradeRoyaltyRelationBatchqueryModel model) {
        assertProfitSharingEnabled();
        if (model == null) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "支付宝分账关系批量查询请求入参不能为空");
        }
        requireNonBlank(model.getOutRequestNo(), "支付宝分账关系查询外部请求号 [outRequestNo] 不能为空");
        if (model.getPageNum() != null && model.getPageNum() <= 0) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "分账关系查询页码 [pageNum] 必须大于 0");
        }
        if (model.getPageSize() != null && model.getPageSize() <= 0) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "分账关系查询页大小 [pageSize] 必须大于 0");
        }
        AlipayTradeRoyaltyRelationBatchqueryRequest request = new AlipayTradeRoyaltyRelationBatchqueryRequest();
        request.setBizModel(model);
        return executeRoyaltyApi("batchQueryRoyaltyRelation", appKey, appAuthToken, request);
    }

    /**
     * 统一收单交易结算确认（默认应用，alipay.trade.settle.confirm）
     *
     * @param model 结算确认请求模型
     * @return 结算确认结果响应
     */
    public AlipayTradeSettleConfirmResponse confirmSettle(AlipayTradeSettleConfirmModel model) {
        return confirmSettle(null, null, model);
    }

    /**
     * 统一收单交易结算确认（指定应用）
     *
     * @param appKey 应用别名或 AppId（可选）
     * @param model  结算确认请求模型
     * @return 结算确认结果响应
     */
    public AlipayTradeSettleConfirmResponse confirmSettle(String appKey, AlipayTradeSettleConfirmModel model) {
        return confirmSettle(appKey, null, model);
    }

    /**
     * 统一收单交易结算确认（指定应用及服务商授权令牌）
     *
     * @param appKey       应用别名或 AppId（可选）
     * @param appAuthToken 服务商第三方应用授权令牌（可选）
     * @param model        结算确认请求模型
     * @return 结算确认结果响应
     */
    public AlipayTradeSettleConfirmResponse confirmSettle(String appKey,
                                                          String appAuthToken,
                                                          AlipayTradeSettleConfirmModel model) {
        assertProfitSharingEnabled();
        if (model == null) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "支付宝交易结算确认请求入参不能为空");
        }
        requireNonBlank(model.getOutRequestNo(), "结算确认外部请求号 [outRequestNo] 不能为空");
        requireNonBlank(model.getTradeNo(), "结算确认支付宝交易号 [tradeNo] 不能为空");
        if (model.getSettleInfo() == null) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "结算确认结算信息 [settleInfo] 不能为空");
        }
        AlipayTradeSettleConfirmRequest request = new AlipayTradeSettleConfirmRequest();
        request.setBizModel(model);
        return executeRoyaltyApi("confirmSettle", appKey, appAuthToken, request);
    }

    /**
     * 统一收单交易分账结算（默认应用，alipay.trade.order.settle）
     *
     * @param model 订单分账结算请求模型
     * @return 分账结算响应
     */
    public AlipayTradeOrderSettleResponse settleOrder(AlipayTradeOrderSettleModel model) {
        return settleOrder(null, null, model);
    }

    /**
     * 统一收单交易分账结算（指定应用）
     *
     * @param appKey 应用别名或 AppId（可选）
     * @param model  订单分账结算请求模型
     * @return 分账结算响应
     */
    public AlipayTradeOrderSettleResponse settleOrder(String appKey, AlipayTradeOrderSettleModel model) {
        return settleOrder(appKey, null, model);
    }

    /**
     * 统一收单交易分账结算（指定应用及服务商授权令牌）
     *
     * @param appKey       应用别名或 AppId（可选）
     * @param appAuthToken 服务商第三方应用授权令牌（可选）
     * @param model        订单分账结算请求模型
     * @return 分账结算响应
     */
    public AlipayTradeOrderSettleResponse settleOrder(String appKey,
                                                      String appAuthToken,
                                                      AlipayTradeOrderSettleModel model) {
        assertProfitSharingEnabled();
        if (model == null) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "支付宝交易分账结算请求入参不能为空");
        }
        requireNonBlank(model.getOutRequestNo(), "交易分账结算请求流水号 [outRequestNo] 不能为空");
        requireNonBlank(model.getTradeNo(), "交易分账结算支付宝交易号 [tradeNo] 不能为空");
        AlipayTradeOrderSettleRequest request = new AlipayTradeOrderSettleRequest();
        request.setBizModel(model);
        return executeRoyaltyApi("settleOrder", appKey, appAuthToken, request);
    }

    /**
     * 交易分账进度查询（默认应用，alipay.trade.order.settle.query）
     *
     * @param model 分账进度查询请求模型
     * @return 分账进度详情响应
     */
    public AlipayTradeOrderSettleQueryResponse querySettleOrder(AlipayTradeOrderSettleQueryModel model) {
        return querySettleOrder(null, null, model);
    }

    /**
     * 交易分账进度查询（指定应用）
     *
     * @param appKey 应用别名或 AppId（可选）
     * @param model  分账进度查询请求模型
     * @return 分账进度详情响应
     */
    public AlipayTradeOrderSettleQueryResponse querySettleOrder(String appKey, AlipayTradeOrderSettleQueryModel model) {
        return querySettleOrder(appKey, null, model);
    }

    /**
     * 交易分账进度查询（指定应用及服务商授权令牌）
     *
     * @param appKey       应用别名或 AppId（可选）
     * @param appAuthToken 服务商第三方应用授权令牌（可选）
     * @param model        分账进度查询请求模型
     * @return 分账进度详情响应
     */
    public AlipayTradeOrderSettleQueryResponse querySettleOrder(String appKey,
                                                                String appAuthToken,
                                                                AlipayTradeOrderSettleQueryModel model) {
        assertProfitSharingEnabled();
        if (model == null) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "支付宝分账进度查询请求入参不能为空");
        }
        boolean hasSettleNo = model.getSettleNo() != null && !model.getSettleNo().isBlank();
        boolean hasPair = model.getOutRequestNo() != null && !model.getOutRequestNo().isBlank()
                && model.getTradeNo() != null && !model.getTradeNo().isBlank();
        if (!hasSettleNo && !hasPair) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID,
                    "分账进度查询必须提供结算单号 [settleNo] 或同时提供 [outRequestNo] 与 [tradeNo]");
        }
        AlipayTradeOrderSettleQueryRequest request = new AlipayTradeOrderSettleQueryRequest();
        request.setBizModel(model);
        return executeRoyaltyApi("querySettleOrder", appKey, appAuthToken, request);
    }

    private <R extends AlipayResponse> R executeRoyaltyApi(String operationName,
                                                           String appKey,
                                                           String explicitAppAuthToken,
                                                           AlipayRequest<R> alipayRequest) {
        NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved = resolveAppDetail(appKey);
        AlipayAppProperties appProps = resolved.properties();
        AlipayClientHolder holder = getClientHolder(resolved);
        String token = resolveAppAuthToken(appProps, explicitAppAuthToken);
        return executeWithExceptionTranslation(operationName, () -> {
            R response = executeApi(holder, alipayRequest, token);
            if (!response.isSuccess()) {
                throw new PayTradeException(PayResultCode.PAY_TRADE_STATE_INVALID,
                        response.getSubCode() != null ? response.getSubCode() : response.getCode(),
                        response.getSubMsg() != null ? response.getSubMsg() : response.getMsg());
            }
            return response;
        });
    }

    private static void validateRoyaltyRelationModel(String outRequestNo, List<?> receivers, String action) {
        requireNonBlank(outRequestNo, "支付宝分账关系" + action + "请求号 [outRequestNo] 不能为空");
        if (receivers == null || receivers.isEmpty()) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID,
                    "支付宝分账关系" + action + "接收方列表 [receiverList] 不能为空");
        }
    }

    private static void requireNonBlank(String val, String message) {
        if (val == null || val.isBlank()) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, message);
        }
    }

    private static void applyRoyaltyAndSettleParams(AlipayPayRequest request,
                                                    Consumer<ExtendParams> extendSetter,
                                                    Consumer<SettleInfo> settleSetter) {
        if (request == null) {
            return;
        }
        if (request.getExtendParams() != null || request.getRoyaltyFreeze() != null) {
            ExtendParams effectiveExtend = new ExtendParams();
            if (request.getExtendParams() != null) {
                BeanUtils.copyProperties(request.getExtendParams(), effectiveExtend);
            }
            if (request.getRoyaltyFreeze() != null) {
                effectiveExtend.setRoyaltyFreeze(String.valueOf(request.getRoyaltyFreeze()));
            }
            extendSetter.accept(effectiveExtend);
        }
        if (request.getSettleInfo() != null) {
            settleSetter.accept(request.getSettleInfo());
        }
    }

    // =========================================================================
    // 12. 状态机与模型映射辅助工具 (Normalization)
    // =========================================================================

    /**
     * 将支付宝原生交易状态转换为统一交易状态枚举
     *
     * @param alipayTradeStatus 支付宝 trade_status 字符串
     * @return 标准化交易生命周期状态
     */
    public static PayTradeState mapTradeState(String alipayTradeStatus) {
        if (alipayTradeStatus == null || alipayTradeStatus.isBlank()) {
            return PayTradeState.NOTPAY;
        }
        return switch (alipayTradeStatus.trim()) {
            case "TRADE_SUCCESS", "TRADE_FINISHED" -> PayTradeState.SUCCESS;
            case "WAIT_BUYER_PAY" -> PayTradeState.NOTPAY;
            case "TRADE_CLOSED" -> PayTradeState.CLOSED;
            default -> PayTradeState.NOTPAY;
        };
    }

    // =========================================================================
    // 10. 官方 SDK 客户端逃生舱与定制替换
    // =========================================================================

    /**
     * 获取当前默认应用的官方原生 AlipayClient 实例
     */
    public AlipayClient getAlipayClient() {
        return getClientHolder(namedMerchantRegistry.resolveAlipayAppDetail(null)).alipayClient();
    }

    /**
     * 统一客户端逃生舱别名：获取当前默认应用的官方原生 AlipayClient 实例
     */
    public AlipayClient getClient() {
        return getAlipayClient();
    }

    /**
     * 获取指定应用配置键/AppId 对应的官方原生 AlipayClient 实例
     *
     * @param appKey 应用配置键或 AppId
     */
    public AlipayClient getAlipayClient(String appKey) {
        return getClientHolder(namedMerchantRegistry.resolveAlipayAppDetail(appKey)).alipayClient();
    }

    /**
     * 统一客户端逃生舱别名：获取指定应用配置键/AppId 对应的官方原生 AlipayClient 实例
     *
     * @param appKey 应用配置键或 AppId
     */
    public AlipayClient getClient(String appKey) {
        return getAlipayClient(appKey);
    }

    /**
     * 获取指定应用配置键/AppId 对应的配置属性
     *
     * @param appKey 应用配置键或 AppId
     */
    public AlipayAppProperties getAppProperties(String appKey) {
        return namedMerchantRegistry.resolveAlipayApp(appKey);
    }

    /**
     * 设置自定义 AlipayClient 实例（供单元测试 Mock 或外部客户端代理扩展）
     *
     * @param appKey       应用别名或 AppId
     * @param customClient 自定义客户端实例
     */
    public void setCustomAlipayClient(String appKey, AlipayClient customClient) {
        NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved = namedMerchantRegistry.resolveAlipayAppDetail(appKey);
        AlipayAppProperties appProps = resolved.properties();
        AlipayClientHolder holder = new AlipayClientHolder(appProps, customClient, appProps.isCertMode());
        if (resolved.resolvedKey() != null && !resolved.resolvedKey().isBlank()) {
            holderCache.put(resolved.resolvedKey(), holder);
        }
        if (appKey != null && !appKey.isBlank()) {
            holderCache.put(appKey.trim(), holder);
        }
        if (appProps.getAppId() != null && !appProps.getAppId().isBlank()) {
            holderCache.put(appProps.getAppId().trim(), holder);
        }
    }

    /**
     * 按规范应用逻辑键或 AppId 精准热驱逐本地支付宝客户端缓存及关联公钥缓存
     *
     * @param keyOrAppId 应用逻辑键或支付宝 AppId
     */
    public void evictApp(String keyOrAppId) {
        if (keyOrAppId == null || keyOrAppId.isBlank()) {
            return;
        }
        String target = keyOrAppId.trim();
        holderCache.entrySet().removeIf(entry -> {
            AlipayClientHolder holder = entry.getValue();
            boolean match = target.equals(entry.getKey())
                    || (holder != null && holder.properties() != null && target.equals(holder.properties().getAppId()));
            if (match && holder != null) {
                evictHolderPublicKey(holder.properties());
            }
            return match;
        });
    }

    /**
     * 清理应用客户端持有者缓存（主要用于运行态动态配置刷新或单测桩切换）
     */
    public void clearClientCache() {
        holderCache.values().forEach(holder -> {
            if (holder != null) {
                evictHolderPublicKey(holder.properties());
            }
        });
        this.holderCache.clear();
    }

    private void evictHolderPublicKey(AlipayAppProperties properties) {
        if (properties != null && !properties.isCertMode()
                && properties.getAlipayPublicKey() != null && !properties.getAlipayPublicKey().isBlank()) {
            PayKeyLoader.evictPublicKey(properties.getAlipayPublicKey());
        }
    }

    private void handleMerchantEvictEvent(MerchantEvictEvent event) {
        if (event == null) {
            return;
        }
        if (event.clearAll()) {
            clearClientCache();
            return;
        }
        if (event.channel() != PayChannel.ALIPAY) {
            return;
        }
        if (event.merchantKey() != null) {
            evictApp(event.merchantKey());
        }
        AlipayAppProperties snapshot = event.alipayApp();
        if (snapshot != null) {
            if (snapshot.getAppId() != null && !snapshot.getAppId().isBlank()) {
                evictApp(snapshot.getAppId());
            }
            evictHolderPublicKey(snapshot);
        }
    }

    // =========================================================================
    // 内部私有辅助逻辑
    // =========================================================================

    private NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolveAppDetail(AlipayPayRequest request) {
        String key = (request != null && request.getAppKey() != null && !request.getAppKey().isBlank())
                ? request.getAppKey()
                : (request != null ? request.getAppId() : null);
        return resolveAppDetail(key);
    }

    private NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolveAppDetail(String appKey) {
        String key = (appKey != null && !appKey.isBlank()) ? appKey : PayContextHolder.getAppId();
        return namedMerchantRegistry.resolveAlipayAppDetail(key);
    }

    private AlipayClientHolder getClientHolder(NamedMerchantRegistry.ResolvedMerchant<AlipayAppProperties> resolved) {
        AlipayAppProperties properties = resolved.properties();
        String cacheKey = (resolved.resolvedKey() != null && !resolved.resolvedKey().isBlank())
                ? resolved.resolvedKey()
                : (properties.getAppId() != null ? properties.getAppId() : NamedMerchantRegistry.DEFAULT_KEY);
        return holderCache.computeIfAbsent(cacheKey, k -> createClientHolder(properties));
    }

    private AlipayClientHolder createClientHolder(AlipayAppProperties properties) {
        AlipayConfig config = new AlipayConfig();
        config.setServerUrl(properties.getServerUrl());
        PayHttpProperties httpProps = PayHttpProperties.orDefault(
                payProperties.getAlipay() != null ? payProperties.getAlipay().getHttp() : null);
        config.setConnectTimeout(httpProps.resolveConnectTimeoutMs());
        config.setReadTimeout(httpProps.resolveReadTimeoutMs());
        config.setAppId(properties.getAppId());
        config.setFormat(properties.getFormat() != null ? properties.getFormat() : "json");
        config.setCharset(properties.getCharset() != null ? properties.getCharset() : "UTF-8");
        config.setSignType(properties.getSignType() != null ? properties.getSignType() : "RSA2");

        // 1. 加载商户私钥（自适应四模：PEM 行内、file:、classpath:、SPI）
        String privateKeyPem;
        if (properties.getPrivateKey() != null && !properties.getPrivateKey().isBlank()) {
            privateKeyPem = PayKeyLoader.loadPrivateKeyPem(properties.getPrivateKey());
        } else if (properties.getPrivateKeyPath() != null && !properties.getPrivateKeyPath().isBlank()) {
            privateKeyPem = PayKeyLoader.loadPrivateKeyPem(properties.getPrivateKeyPath());
        } else {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID,
                    "支付宝应用未配置私钥 privateKey 或 privateKeyPath: " + properties.getAppId());
        }
        config.setPrivateKey(privateKeyPem);

        // 2. 区分公钥模式与三证书模式
        boolean isCertMode = properties.isCertMode();
        if (isCertMode) {
            if (properties.getAppCertPath() != null && !properties.getAppCertPath().isBlank()) {
                config.setAppCertContent(PayKeyLoader.loadString(properties.getAppCertPath()));
            }
            if (properties.getAlipayCertPath() != null && !properties.getAlipayCertPath().isBlank()) {
                config.setAlipayPublicCertContent(PayKeyLoader.loadString(properties.getAlipayCertPath()));
            }
            if (properties.getAlipayRootCertPath() != null && !properties.getAlipayRootCertPath().isBlank()) {
                config.setRootCertContent(PayKeyLoader.loadString(properties.getAlipayRootCertPath()));
            }
        } else {
            if (properties.getAlipayPublicKey() != null && !properties.getAlipayPublicKey().isBlank()) {
                config.setAlipayPublicKey(PayKeyLoader.loadPublicKeyPem(properties.getAlipayPublicKey()));
            }
        }

        try {
            DefaultAlipayClient client = new DefaultAlipayClient(config);
            return new AlipayClientHolder(properties, client, isCertMode);
        } catch (AlipayApiException e) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID,
                    "初始化支付宝客户端失败: " + e.getMessage(), e);
        }
    }

    private <T extends AlipayResponse> T executeApi(AlipayClientHolder holder, AlipayRequest<T> request, String appAuthToken) throws AlipayApiException {
        if (holder.certMode()) {
            return holder.alipayClient().certificateExecute(request, null, appAuthToken);
        } else {
            return holder.alipayClient().execute(request, null, appAuthToken);
        }
    }

    private String resolveNotifyUrl(AlipayAppProperties props, AlipayPayRequest request) {
        if (request != null && request.getNotifyUrl() != null && !request.getNotifyUrl().isBlank()) {
            return request.getNotifyUrl();
        }
        return props.getNotifyUrl();
    }

    private String resolveReturnUrl(AlipayAppProperties props, AlipayPayRequest request) {
        if (request != null && request.getReturnUrl() != null && !request.getReturnUrl().isBlank()) {
            return request.getReturnUrl();
        }
        return props.getReturnUrl();
    }

    private String resolveAppAuthToken(AlipayAppProperties props, AlipayPayRequest request) {
        if (request != null && request.getAppAuthToken() != null && !request.getAppAuthToken().isBlank()) {
            return request.getAppAuthToken();
        }
        return props.getAppAuthToken();
    }

    private String resolveAppAuthToken(AlipayAppProperties props, String appAuthToken) {
        if (appAuthToken != null && !appAuthToken.isBlank()) {
            return appAuthToken;
        }
        return props.getAppAuthToken();
    }

    private String formatAmount(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private void validateCheckoutRequest(AlipayPayRequest request) {
        if (request == null) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "支付宝支付请求参数不能为空");
        }
        if (request.getOutTradeNo() == null || request.getOutTradeNo().isBlank()) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "商户订单号 [outTradeNo] 不能为空");
        }
        if (request.getSubject() == null || request.getSubject().isBlank()) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "订单标题 [subject] 不能为空");
        }
        if (request.getAmount() == null || request.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new PayException(PayResultCode.PAY_AMOUNT_INVALID, "订单金额 [amount] 必须大于 0 元");
        }
    }

    private void validateQueryRequest(AlipayPayRequest request) {
        if (request == null) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "支付宝订单操作请求不能为空");
        }
        boolean hasOutTradeNo = request.getOutTradeNo() != null && !request.getOutTradeNo().isBlank();
        boolean hasTradeNo = request.getTradeNo() != null && !request.getTradeNo().isBlank();
        if (!hasOutTradeNo && !hasTradeNo) {
            throw new PayException(PayResultCode.PAY_PARAM_INVALID, "必须提供商户订单号 [outTradeNo] 或支付宝交易号 [tradeNo]");
        }
    }

    private <R> R executeWithExceptionTranslation(String operationName, ThrowingSupplier<R> action) {
        try {
            return action.get();
        } catch (PayException e) {
            throw e;
        } catch (Exception e) {
            AlipayApiException apiEx = findCause(e, AlipayApiException.class);
            String errorMsg = e.getMessage() != null ? e.getMessage() : (apiEx != null ? apiEx.getMessage() : "");

            // 签名与验签异常拦截
            if (errorMsg.contains("sign") || errorMsg.contains("CHECK_CERT") || errorMsg.contains("验签")
                    || hasCause(e, java.security.SignatureException.class)) {
                throw new PaySignException(PayResultCode.PAY_SIGN_VERIFY_ERROR,
                        "支付宝签名验证失败 [" + operationName + "]: " + errorMsg, e);
            }

            // 网络异常拦截
            if (hasCause(e, IOException.class) || errorMsg.contains("timeout") || errorMsg.contains("Connect")) {
                throw new PayNetworkException("支付宝网关网络通信异常 [" + operationName + "]: " + errorMsg, e);
            }

            // 渠道业务异常拦截
            if (apiEx != null) {
                throw new PayTradeException(PayResultCode.PAY_TRADE_STATE_INVALID,
                        apiEx.getErrCode(),
                        apiEx.getErrMsg() != null ? apiEx.getErrMsg() : errorMsg,
                        apiEx);
            }

            throw new PayException(PayResultCode.PAY_GATEWAY_ERROR,
                    "执行支付宝操作异常 [" + operationName + "]: " + errorMsg, e);
        }
    }

    private <T extends Throwable> T findCause(Throwable throwable, Class<T> targetClass) {
        Throwable current = throwable;
        while (current != null) {
            if (targetClass.isInstance(current)) {
                return targetClass.cast(current);
            }
            current = current.getCause();
        }
        return null;
    }

    private boolean hasCause(Throwable throwable, Class<? extends Throwable> targetClass) {
        return findCause(throwable, targetClass) != null;
    }

    @FunctionalInterface
    private interface ThrowingSupplier<T> {
        T get() throws Exception;
    }

    /**
     * 支付宝客户端实例持有者内部容器
     */
    private record AlipayClientHolder(AlipayAppProperties properties,
                                      AlipayClient alipayClient,
                                      boolean certMode) {
    }
}
