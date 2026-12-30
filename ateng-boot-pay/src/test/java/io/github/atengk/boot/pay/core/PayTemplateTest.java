package io.github.atengk.boot.pay.core;

import io.github.atengk.boot.pay.core.context.PayContextHolder;
import io.github.atengk.boot.pay.enums.PayChannel;
import io.github.atengk.boot.pay.enums.PayRefundState;
import io.github.atengk.boot.pay.enums.PayResultCode;
import io.github.atengk.boot.pay.enums.PayTradeState;
import io.github.atengk.boot.pay.enums.PayTradeType;
import io.github.atengk.boot.pay.enums.PayTransferState;
import io.github.atengk.boot.pay.exception.PayException;
import io.github.atengk.boot.pay.model.bill.PayBillDownloadRequest;
import io.github.atengk.boot.pay.model.bill.PayBillDownloadResponse;
import io.github.atengk.boot.pay.model.request.*;
import io.github.atengk.boot.pay.model.response.PayRefundResponse;
import io.github.atengk.boot.pay.model.response.PayResponse;
import io.github.atengk.boot.pay.model.response.PayTransferResponse;
import io.github.atengk.boot.pay.model.response.WechatAppParams;
import io.github.atengk.boot.pay.model.response.WechatJsapiParams;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 顶层轻量统一收单门面 PayTemplate 单元测试
 * <p>
 * 验证：
 * 1. 微信与支付宝双渠道智能分发与全场景路由；
 * 2. 扁平直达凭据出参完整性（qrCode, payUrl, formHtml, wechatJsapi, orderString）；
 * 3. 查单与关单状态机透传与单标识符重载；
 * 4. 金额小数位精度强校验与归一化（严禁超过 2 位分）；
 * 5. 线程/租户上下文 PayContextHolder 渠道级联回退；
 * 6. 渠道未启用或不支持场景的安全拦截与逃生舱。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-23
 */
@ExtendWith(MockitoExtension.class)
class PayTemplateTest {

    @Mock
    private WechatPayTemplate wechatPayTemplate;

    @Mock
    private AlipayTemplate alipayTemplate;

    private PayTemplate payTemplate;

    @BeforeEach
    void setUp() {
        payTemplate = new PayTemplate(wechatPayTemplate, alipayTemplate);
        PayContextHolder.clear();
    }

    @AfterEach
    void tearDown() {
        PayContextHolder.clear();
    }

    // =========================================================================
    // 1. 微信支付全场景收单路由与直达凭据消费
    // =========================================================================

    @Test
    @DisplayName("微信 Native 扫码支付: 成功路由并扁平直达 qrCode")
    void testPay_wechatNative() {
        PayResponse expected = PayResponse.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.NATIVE)
                .outTradeNo("WX_NATIVE_1001")
                .qrCode("weixin://wxpay/bizpayurl?pr=abcdef")
                .tradeState(PayTradeState.NOTPAY)
                .success(true)
                .build();
        when(wechatPayTemplate.payNative(any(WechatPayRequest.class))).thenReturn(expected);

        UnifiedPayRequest request = UnifiedPayRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.NATIVE)
                .outTradeNo("WX_NATIVE_1001")
                .subject("微信扫码商品")
                .amount(new BigDecimal("10.00"))
                .build();

        PayResponse response = payTemplate.pay(request);

        assertNotNull(response);
        assertEquals(PayChannel.WECHAT_PAY, response.getChannel());
        assertEquals("weixin://wxpay/bizpayurl?pr=abcdef", response.getQrCode());
        assertTrue(response.isSuccess());

        ArgumentCaptor<WechatPayRequest> captor = ArgumentCaptor.forClass(WechatPayRequest.class);
        verify(wechatPayTemplate).payNative(captor.capture());
        assertEquals("WX_NATIVE_1001", captor.getValue().getOutTradeNo());
        assertEquals("微信扫码商品", captor.getValue().getDescription());
        assertEquals(new BigDecimal("10.00"), captor.getValue().getAmount());
    }

    @Test
    @DisplayName("微信 JSAPI 小程序/公众号支付: 成功路由并扁平直达 wechatJsapi 5 元素调起凭据")
    void testPay_wechatJsapi() {
        WechatJsapiParams jsapiParams = WechatJsapiParams.builder()
                .appId("wx_app_123")
                .timeStamp("1710000000")
                .nonceStr("randomNonce")
                .packageVal("prepay_id=wx20261023000000")
                .signType("RSA")
                .paySign("base64PaySign")
                .build();

        PayResponse expected = PayResponse.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.JSAPI)
                .outTradeNo("WX_JSAPI_1002")
                .wechatJsapi(jsapiParams)
                .tradeState(PayTradeState.NOTPAY)
                .success(true)
                .build();
        when(wechatPayTemplate.payJsapi(any(WechatPayRequest.class))).thenReturn(expected);

        UnifiedPayRequest request = UnifiedPayRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.JSAPI)
                .outTradeNo("WX_JSAPI_1002")
                .subject("小程序会员充值")
                .amount(new BigDecimal("99.90"))
                .openid("oUpF8uMuAJO_M2pxb1Q9zNjWeS6o")
                .build();

        PayResponse response = payTemplate.pay(request);

        assertNotNull(response);
        assertNotNull(response.getWechatJsapi());
        assertEquals("wx_app_123", response.getWechatJsapi().getAppId());
        assertEquals("prepay_id=wx20261023000000", response.getWechatJsapi().getPackage());
        assertEquals("base64PaySign", response.getWechatJsapi().getPaySign());

        verify(wechatPayTemplate).payJsapi(any(WechatPayRequest.class));
    }

    @Test
    @DisplayName("微信 H5 手机网页支付: 成功路由并扁平直达 payUrl")
    void testPay_wechatH5() {
        PayResponse expected = PayResponse.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.H5)
                .outTradeNo("WX_H5_1003")
                .payUrl("https://wx.tenpay.com/cgi-bin/mmpayweb-bin/checkmweb?prepay_id=wx123")
                .tradeState(PayTradeState.NOTPAY)
                .success(true)
                .build();
        when(wechatPayTemplate.payH5(any(WechatPayRequest.class))).thenReturn(expected);

        UnifiedPayRequest request = UnifiedPayRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.H5)
                .outTradeNo("WX_H5_1003")
                .subject("H5网页购书")
                .amount(new BigDecimal("45.00"))
                .build();

        PayResponse response = payTemplate.pay(request);

        assertNotNull(response);
        assertEquals("https://wx.tenpay.com/cgi-bin/mmpayweb-bin/checkmweb?prepay_id=wx123", response.getPayUrl());
        verify(wechatPayTemplate).payH5(any(WechatPayRequest.class));
    }

    @Test
    @DisplayName("微信 App 客户端支付: 成功路由并扁平直达 wechatApp 调起凭据")
    void testPay_wechatApp() {
        WechatAppParams appParams = WechatAppParams.builder()
                .appid("wx_app_open")
                .partnerid("1900000109")
                .prepayid("wx20261023app123")
                .packageVal("Sign=WXPay")
                .noncestr("nonce123")
                .timestamp("1710000001")
                .sign("appSign")
                .build();

        PayResponse expected = PayResponse.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.APP)
                .outTradeNo("WX_APP_1004")
                .wechatApp(appParams)
                .tradeState(PayTradeState.NOTPAY)
                .success(true)
                .build();
        when(wechatPayTemplate.payApp(any(WechatPayRequest.class))).thenReturn(expected);

        UnifiedPayRequest request = UnifiedPayRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.APP)
                .outTradeNo("WX_APP_1004")
                .subject("App 游戏点券")
                .amount(new BigDecimal("648.00"))
                .build();

        PayResponse response = payTemplate.pay(request);

        assertNotNull(response);
        assertNotNull(response.getWechatApp());
        assertEquals("wx20261023app123", response.getWechatApp().getPrepayid());
        verify(wechatPayTemplate).payApp(any(WechatPayRequest.class));
    }

    @Test
    @DisplayName("微信单次 appId 覆写: JSAPI 与 APP 分支透传非空 appId，留空或空白原样透传由底层回退默认")
    void testPay_wechatAppIdOverride() {
        when(wechatPayTemplate.payJsapi(any(WechatPayRequest.class))).thenReturn(
                PayResponse.builder().channel(PayChannel.WECHAT_PAY).tradeType(PayTradeType.JSAPI).success(true).build());
        when(wechatPayTemplate.payApp(any(WechatPayRequest.class))).thenReturn(
                PayResponse.builder().channel(PayChannel.WECHAT_PAY).tradeType(PayTradeType.APP).success(true).build());

        // 1. JSAPI 显式覆写小程序 AppId
        payTemplate.pay(UnifiedPayRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.JSAPI)
                .merchantKey("shared_mch")
                .appId("wx_mini_override_001")
                .outTradeNo("WX_JSAPI_OV_1")
                .subject("小程序覆写订单")
                .amount(new BigDecimal("12.00"))
                .openid("oUpF8uMuAJO_M2pxb1Q9zNjWeS6o")
                .build());

        ArgumentCaptor<WechatPayRequest> jsapiCaptor = ArgumentCaptor.forClass(WechatPayRequest.class);
        verify(wechatPayTemplate).payJsapi(jsapiCaptor.capture());
        assertEquals("shared_mch", jsapiCaptor.getValue().getMerchantKey());
        assertEquals("wx_mini_override_001", jsapiCaptor.getValue().getAppId());

        // 2. APP 显式覆写移动应用 AppId
        payTemplate.pay(UnifiedPayRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.APP)
                .merchantKey("shared_mch")
                .appId("wx_open_app_override_002")
                .outTradeNo("WX_APP_OV_2")
                .subject("App 覆写订单")
                .amount(new BigDecimal("28.00"))
                .build());

        // 3. appId 为 null 或空白时仍可正常路由，交给 WechatPayTemplate#resolveAppId 回退默认
        payTemplate.pay(UnifiedPayRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.APP)
                .outTradeNo("WX_APP_NULL_3")
                .subject("App 默认订单")
                .amount(new BigDecimal("10.00"))
                .build());
        payTemplate.pay(UnifiedPayRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.APP)
                .appId("   ")
                .outTradeNo("WX_APP_BLANK_4")
                .subject("App 空白订单")
                .amount(new BigDecimal("10.00"))
                .build());

        ArgumentCaptor<WechatPayRequest> appCaptor = ArgumentCaptor.forClass(WechatPayRequest.class);
        verify(wechatPayTemplate, times(3)).payApp(appCaptor.capture());
        assertEquals("wx_open_app_override_002", appCaptor.getAllValues().get(0).getAppId());
        assertNull(appCaptor.getAllValues().get(1).getAppId());
        assertEquals("   ", appCaptor.getAllValues().get(2).getAppId());
    }

    @Test
    @DisplayName("微信付款码条码支付: 成功路由 payBarcode")
    void testPay_wechatBarcode() {
        PayResponse expected = PayResponse.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.BARCODE)
                .outTradeNo("WX_BARCODE_1005")
                .transactionId("42000021002026102300001")
                .tradeState(PayTradeState.SUCCESS)
                .success(true)
                .build();
        when(wechatPayTemplate.payBarcode(any(WechatPayRequest.class))).thenReturn(expected);

        UnifiedPayRequest request = UnifiedPayRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.BARCODE)
                .outTradeNo("WX_BARCODE_1005")
                .subject("便利店条码支付")
                .amount(new BigDecimal("15.50"))
                .authCode("134567890123456789")
                .build();

        PayResponse response = payTemplate.pay(request);

        assertNotNull(response);
        assertEquals(PayTradeState.SUCCESS, response.getTradeState());
        assertEquals("42000021002026102300001", response.getTransactionId());
        verify(wechatPayTemplate).payBarcode(any(WechatPayRequest.class));
    }

    @Test
    @DisplayName("微信收单不支持 PAGE 场景: 抛出 PAY_PARAM_INVALID")
    void testPay_wechatPage_unsupported() {
        UnifiedPayRequest request = UnifiedPayRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.PAGE)
                .outTradeNo("WX_PAGE_ERR")
                .subject("PC 网页商品")
                .amount(new BigDecimal("100.00"))
                .build();

        PayException ex = assertThrows(PayException.class, () -> payTemplate.pay(request));
        assertEquals(PayResultCode.PAY_PARAM_INVALID, ex.getResultCode());
        assertTrue(ex.getMessage().contains("微信支付不支持 PAGE"));
    }

    // =========================================================================
    // 2. 支付宝全场景收单路由与直达凭据消费
    // =========================================================================

    @Test
    @DisplayName("支付宝电脑网站支付 payPage: 成功路由并扁平直达 formHtml")
    void testPay_alipayPage() {
        PayResponse expected = PayResponse.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.PAGE)
                .outTradeNo("ALI_PAGE_2001")
                .formHtml("<form id=\"alipaysubmit\" action=\"https://openapi.alipay.com/gateway.do\"><script>document.forms[0].submit();</script></form>")
                .tradeState(PayTradeState.NOTPAY)
                .success(true)
                .build();
        when(alipayTemplate.payPage(any(AlipayPayRequest.class))).thenReturn(expected);

        UnifiedPayRequest request = UnifiedPayRequest.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.PAGE)
                .outTradeNo("ALI_PAGE_2001")
                .subject("戴尔显示器")
                .amount(new BigDecimal("2999.00"))
                .returnUrl("https://shop.com/return")
                .build();

        PayResponse response = payTemplate.pay(request);

        assertNotNull(response);
        assertEquals(PayChannel.ALIPAY, response.getChannel());
        assertNotNull(response.getFormHtml());
        assertTrue(response.getFormHtml().contains("<form"));

        ArgumentCaptor<AlipayPayRequest> captor = ArgumentCaptor.forClass(AlipayPayRequest.class);
        verify(alipayTemplate).payPage(captor.capture());
        assertEquals("ALI_PAGE_2001", captor.getValue().getOutTradeNo());
        assertEquals("戴尔显示器", captor.getValue().getSubject());
        assertEquals(new BigDecimal("2999.00"), captor.getValue().getAmount());
        assertEquals("https://shop.com/return", captor.getValue().getReturnUrl());
    }

    @Test
    @DisplayName("支付宝手机网站支付 payWap: 映射至 H5 场景并扁平直达 formHtml")
    void testPay_alipayWap() {
        PayResponse expected = PayResponse.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.H5)
                .outTradeNo("ALI_WAP_2002")
                .formHtml("<form id=\"wap\"></form>")
                .tradeState(PayTradeState.NOTPAY)
                .success(true)
                .build();
        when(alipayTemplate.payWap(any(AlipayPayRequest.class))).thenReturn(expected);

        UnifiedPayRequest request = UnifiedPayRequest.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.H5)
                .outTradeNo("ALI_WAP_2002")
                .subject("手机数码配件")
                .amount(new BigDecimal("199.00"))
                .build();

        PayResponse response = payTemplate.pay(request);

        assertNotNull(response);
        assertEquals(PayTradeType.H5, response.getTradeType());
        assertNotNull(response.getFormHtml());
        verify(alipayTemplate).payWap(any(AlipayPayRequest.class));
    }

    @Test
    @DisplayName("支付宝 App 客户端支付: 成功路由并扁平直达已签名的 orderString")
    void testPay_alipayApp() {
        PayResponse expected = PayResponse.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.APP)
                .outTradeNo("ALI_APP_2003")
                .orderString("alipay_sdk=alipay-sdk-java&biz_content={}&sign=sampleSign")
                .tradeState(PayTradeState.NOTPAY)
                .success(true)
                .build();
        when(alipayTemplate.payApp(any(AlipayPayRequest.class))).thenReturn(expected);

        UnifiedPayRequest request = UnifiedPayRequest.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.APP)
                .outTradeNo("ALI_APP_2003")
                .subject("App 电商订单")
                .amount(new BigDecimal("350.00"))
                .build();

        PayResponse response = payTemplate.pay(request);

        assertNotNull(response);
        assertEquals(PayTradeType.APP, response.getTradeType());
        assertEquals("alipay_sdk=alipay-sdk-java&biz_content={}&sign=sampleSign", response.getOrderString());
        verify(alipayTemplate).payApp(any(AlipayPayRequest.class));
    }

    @Test
    @DisplayName("支付宝当面付扫码与条码支付: 成功路由 payQr 与 payBarcode")
    void testPay_alipayFaceToFace() {
        // 1. payQr (NATIVE)
        PayResponse qrExpected = PayResponse.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.NATIVE)
                .outTradeNo("ALI_QR_2004")
                .qrCode("https://qr.alipay.com/bax123")
                .tradeState(PayTradeState.NOTPAY)
                .success(true)
                .build();
        when(alipayTemplate.payQr(any(AlipayPayRequest.class))).thenReturn(qrExpected);

        UnifiedPayRequest qrReq = UnifiedPayRequest.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.NATIVE)
                .outTradeNo("ALI_QR_2004")
                .subject("自动咖啡机")
                .amount(new BigDecimal("12.00"))
                .build();
        PayResponse qrResp = payTemplate.pay(qrReq);
        assertEquals("https://qr.alipay.com/bax123", qrResp.getQrCode());

        // 2. payBarcode (BARCODE)
        PayResponse barExpected = PayResponse.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.BARCODE)
                .outTradeNo("ALI_BAR_2005")
                .transactionId("202610232200140088")
                .tradeState(PayTradeState.SUCCESS)
                .success(true)
                .build();
        when(alipayTemplate.payBarcode(any(AlipayPayRequest.class))).thenReturn(barExpected);

        UnifiedPayRequest barReq = UnifiedPayRequest.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.BARCODE)
                .outTradeNo("ALI_BAR_2005")
                .subject("收银台扫码")
                .amount(new BigDecimal("66.00"))
                .authCode("281234567890123456")
                .build();
        PayResponse barResp = payTemplate.pay(barReq);
        assertEquals(PayTradeState.SUCCESS, barResp.getTradeState());
        assertEquals("202610232200140088", barResp.getTransactionId());
    }

    @Test
    @DisplayName("支付宝小程序收单 payJsapi: 智能推导与买家参数透传验证")
    void testPay_alipay_jsapi_smartDeduction() {
        PayResponse expected = PayResponse.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.JSAPI)
                .outTradeNo("ALI_JSAPI_3001")
                .transactionId("202610232200140099")
                .tradeNo("202610232200140099")
                .tradeState(PayTradeState.NOTPAY)
                .success(true)
                .build();
        when(alipayTemplate.payJsapi(any(AlipayPayRequest.class))).thenReturn(expected);

        // 1. 显式传递 buyerId
        UnifiedPayRequest reqBuyerId = UnifiedPayRequest.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.JSAPI)
                .outTradeNo("ALI_JSAPI_3001")
                .subject("支付宝小程序订单")
                .amount(new BigDecimal("99.00"))
                .buyerId("2088102123456789")
                .build();
        PayResponse resp1 = payTemplate.pay(reqBuyerId);
        assertNotNull(resp1);
        assertEquals("202610232200140099", resp1.getTradeNo());

        ArgumentCaptor<AlipayPayRequest> captor1 = ArgumentCaptor.forClass(AlipayPayRequest.class);
        verify(alipayTemplate).payJsapi(captor1.capture());
        assertEquals("2088102123456789", captor1.getValue().getBuyerId());
        assertNull(captor1.getValue().getBuyerOpenId());

        // 2. openid 智能推导为 buyerId (2088 开头且 16 位数字)
        UnifiedPayRequest reqDeduceBuyerId = UnifiedPayRequest.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.JSAPI)
                .outTradeNo("ALI_JSAPI_3002")
                .subject("支付宝小程序订单推导")
                .amount(new BigDecimal("19.90"))
                .openid("2088555566667777")
                .build();
        payTemplate.pay(reqDeduceBuyerId);

        ArgumentCaptor<AlipayPayRequest> captor2 = ArgumentCaptor.forClass(AlipayPayRequest.class);
        verify(alipayTemplate, times(2)).payJsapi(captor2.capture());
        assertEquals("2088555566667777", captor2.getValue().getBuyerId());
        assertNull(captor2.getValue().getBuyerOpenId());

        // 3. openid 智能推导为 buyerOpenId (非 2088 或非 16 位)
        UnifiedPayRequest reqDeduceOpenId = UnifiedPayRequest.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.JSAPI)
                .outTradeNo("ALI_JSAPI_3003")
                .subject("支付宝小程序订单OpenID")
                .amount(new BigDecimal("39.90"))
                .openid("074nrx277A50ak9LDg7gKaqzQ0WPt0HnoXqTnoYkn5i1111")
                .build();
        payTemplate.pay(reqDeduceOpenId);

        ArgumentCaptor<AlipayPayRequest> captor3 = ArgumentCaptor.forClass(AlipayPayRequest.class);
        verify(alipayTemplate, times(3)).payJsapi(captor3.capture());
        assertNull(captor3.getValue().getBuyerId());
        assertEquals("074nrx277A50ak9LDg7gKaqzQ0WPt0HnoXqTnoYkn5i1111", captor3.getValue().getBuyerOpenId());

        // 4. 显式 buyerId 优先于 openid
        UnifiedPayRequest reqPrecedence = UnifiedPayRequest.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.JSAPI)
                .outTradeNo("ALI_JSAPI_3004")
                .subject("显式优先级")
                .amount(new BigDecimal("59.90"))
                .buyerId("2088999988887777")
                .openid("074otherOpenId")
                .build();
        payTemplate.pay(reqPrecedence);

        ArgumentCaptor<AlipayPayRequest> captor4 = ArgumentCaptor.forClass(AlipayPayRequest.class);
        verify(alipayTemplate, times(4)).payJsapi(captor4.capture());
        assertEquals("2088999988887777", captor4.getValue().getBuyerId());
        assertNull(captor4.getValue().getBuyerOpenId());
    }

    // =========================================================================
    // 3. 统一查单 (queryOrder) 与 统一关单 (closeOrder)
    // =========================================================================

    @Test
    @DisplayName("统一查单 queryOrder: 依据渠道路由并支持单标识重载")
    void testQueryOrder_routing() {
        // 1. 微信查单
        PayResponse wxExpected = PayResponse.builder()
                .channel(PayChannel.WECHAT_PAY)
                .outTradeNo("QUERY_WX_001")
                .tradeState(PayTradeState.SUCCESS)
                .build();
        when(wechatPayTemplate.queryOrder(any(WechatPayRequest.class))).thenReturn(wxExpected);

        PayResponse wxResp = payTemplate.queryOrder(PayChannel.WECHAT_PAY, "QUERY_WX_001");
        assertEquals(PayChannel.WECHAT_PAY, wxResp.getChannel());
        assertEquals(PayTradeState.SUCCESS, wxResp.getTradeState());

        // 2. 支付宝查单 (带 merchantKey 重载)
        PayResponse aliExpected = PayResponse.builder()
                .channel(PayChannel.ALIPAY)
                .outTradeNo("QUERY_ALI_002")
                .tradeState(PayTradeState.NOTPAY)
                .build();
        when(alipayTemplate.queryOrder(any(AlipayPayRequest.class))).thenReturn(aliExpected);

        PayResponse aliResp = payTemplate.queryOrder(PayChannel.ALIPAY, "app_custom", "QUERY_ALI_002");
        assertEquals(PayChannel.ALIPAY, aliResp.getChannel());
        assertEquals(PayTradeState.NOTPAY, aliResp.getTradeState());
    }

    @Test
    @DisplayName("统一关单 closeOrder: 依据渠道路由并支持单标识重载")
    void testCloseOrder_routing() {
        // 1. 微信关单
        PayResponse wxExpected = PayResponse.builder()
                .channel(PayChannel.WECHAT_PAY)
                .outTradeNo("CLOSE_WX_001")
                .tradeState(PayTradeState.CLOSED)
                .build();
        when(wechatPayTemplate.closeOrder(any(WechatPayRequest.class))).thenReturn(wxExpected);

        PayResponse wxResp = payTemplate.closeOrder(PayChannel.WECHAT_PAY, "CLOSE_WX_001");
        assertEquals(PayTradeState.CLOSED, wxResp.getTradeState());

        // 2. 支付宝关单 (带 merchantKey 重载)
        PayResponse aliExpected = PayResponse.builder()
                .channel(PayChannel.ALIPAY)
                .outTradeNo("CLOSE_ALI_002")
                .tradeState(PayTradeState.CLOSED)
                .build();
        when(alipayTemplate.closeOrder(any(AlipayPayRequest.class))).thenReturn(aliExpected);

        PayResponse aliResp = payTemplate.closeOrder(PayChannel.ALIPAY, "app_custom", "CLOSE_ALI_002");
        assertEquals(PayTradeState.CLOSED, aliResp.getTradeState());
    }

    // =========================================================================
    // 4. 上下文级联回退与防卫校验 (Context & Fail-Fast)
    // =========================================================================

    @Test
    @DisplayName("线程上下文渠道回退: 当入参未指定渠道时自动从 PayContextHolder 获取")
    void testPay_channelFromContextHolder() {
        PayResponse expected = PayResponse.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.NATIVE)
                .outTradeNo("CTX_ORDER_001")
                .qrCode("code_url")
                .build();
        when(wechatPayTemplate.payNative(any(WechatPayRequest.class))).thenReturn(expected);

        UnifiedPayRequest request = UnifiedPayRequest.builder()
                .tradeType(PayTradeType.NATIVE)
                .outTradeNo("CTX_ORDER_001")
                .subject("上下文路由商品")
                .amount(new BigDecimal("10.00"))
                .build();

        // 未设置上下文且未传 channel 时报错
        assertThrows(PayException.class, () -> payTemplate.pay(request));

        // 通过 PayContextHolder 闭包绑定渠道后成功路由
        PayResponse response = PayContextHolder.runWithChannel(PayChannel.WECHAT_PAY, () -> payTemplate.pay(request));
        assertNotNull(response);
        assertEquals(PayChannel.WECHAT_PAY, response.getChannel());
    }

    @Test
    @DisplayName("金额精度防卫: 小数位超过 2 位时抛出 PAY_AMOUNT_INVALID")
    void testAmountPrecision_strictlyValidated() {
        // 超过 2 位有效小数（如 10.001）直接阻断
        UnifiedPayRequest request3Decimals = UnifiedPayRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.NATIVE)
                .outTradeNo("DECIMAL_ERR")
                .subject("超精度金额")
                .amount(new BigDecimal("10.001"))
                .build();

        PayException ex = assertThrows(PayException.class, () -> payTemplate.pay(request3Decimals));
        assertEquals(PayResultCode.PAY_AMOUNT_INVALID, ex.getResultCode());
        assertTrue(ex.getMessage().contains("不能超过 2 位"));

        // 末尾多余 0（如 10.500）自动合规归一化为 2 位小数
        when(wechatPayTemplate.payNative(any(WechatPayRequest.class))).thenReturn(PayResponse.builder().build());
        UnifiedPayRequest requestTrailingZero = UnifiedPayRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.NATIVE)
                .outTradeNo("NORM_OK")
                .subject("末尾带0金额")
                .amount(new BigDecimal("10.500"))
                .build();

        assertDoesNotThrow(() -> payTemplate.pay(requestTrailingZero));
    }

    @Test
    @DisplayName("参数完整性 Fail-Fast: 空单号、空标题、负金额拦截")
    void testValidationFailFast() {
        // 空入参
        assertThrows(PayException.class, () -> payTemplate.pay(null));

        // 空单号
        assertThrows(PayException.class, () -> payTemplate.pay(UnifiedPayRequest.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.PAGE)
                .subject("商品")
                .amount(new BigDecimal("1.00"))
                .build()));

        // 空标题
        assertThrows(PayException.class, () -> payTemplate.pay(UnifiedPayRequest.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.PAGE)
                .outTradeNo("ORDER_1")
                .amount(new BigDecimal("1.00"))
                .build()));

        // 负金额
        PayException ex = assertThrows(PayException.class, () -> payTemplate.pay(UnifiedPayRequest.builder()
                .channel(PayChannel.ALIPAY)
                .tradeType(PayTradeType.PAGE)
                .outTradeNo("ORDER_1")
                .subject("商品")
                .amount(new BigDecimal("-1.00"))
                .build()));
        assertEquals(PayResultCode.PAY_AMOUNT_INVALID, ex.getResultCode());
    }

    @Test
    @DisplayName("渠道未装配防卫: 对应渠道门面为 null 时清晰提示")
    void testChannelNotConfigured() {
        PayTemplate onlyAlipayTemplate = new PayTemplate(null, alipayTemplate);

        UnifiedPayRequest wxReq = UnifiedPayRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .tradeType(PayTradeType.NATIVE)
                .outTradeNo("WX_UNCONFIGURED")
                .subject("未配置微信")
                .amount(new BigDecimal("10.00"))
                .build();

        PayException ex = assertThrows(PayException.class, () -> onlyAlipayTemplate.pay(wxReq));
        assertEquals(PayResultCode.PAY_GATEWAY_ERROR, ex.getResultCode());
        assertTrue(ex.getMessage().contains("微信支付模块未装配或未启用"));
    }

    @Test
    @DisplayName("专有门面与官方客户端逃生舱验证")
    void testEscapes() {
        assertSame(wechatPayTemplate, payTemplate.getWechatPayTemplate());
        assertSame(alipayTemplate, payTemplate.getAlipayTemplate());

        when(wechatPayTemplate.getHttpClient()).thenReturn(mock(com.wechat.pay.java.core.http.HttpClient.class));
        when(alipayTemplate.getAlipayClient()).thenReturn(mock(com.alipay.api.AlipayClient.class));

        assertNotNull(payTemplate.getWechatClient());
        assertNotNull(payTemplate.getAlipayClient());
    }

    @Test
    @DisplayName("查单与关单参数校验 Fail-Fast: 缺失单号立即拦截")
    void testQueryAndCloseFailFast() {
        // 查单参数为空
        assertThrows(PayException.class, () -> payTemplate.queryOrder(null));

        // 查单既无 outTradeNo 又无 transactionId
        PayException qEx = assertThrows(PayException.class, () -> payTemplate.queryOrder(
                UnifiedQueryRequest.builder().channel(PayChannel.ALIPAY).build()));
        assertEquals(PayResultCode.PAY_PARAM_INVALID, qEx.getResultCode());

        // 关单参数为空
        assertThrows(PayException.class, () -> payTemplate.closeOrder(null));

        // 关单缺少 outTradeNo
        PayException cEx = assertThrows(PayException.class, () -> payTemplate.closeOrder(
                UnifiedCloseRequest.builder().channel(PayChannel.ALIPAY).build()));
        assertEquals(PayResultCode.PAY_PARAM_INVALID, cEx.getResultCode());
    }

    @Test
    @DisplayName("统一撤销订单 cancelOrder: 支付宝撤销与微信关单冲正")
    void testCancelOrder() {
        // 1. 支付宝撤销
        PayResponse aliResp = PayResponse.builder()
                .channel(PayChannel.ALIPAY)
                .outTradeNo("ALI_CANCEL_001")
                .tradeState(PayTradeState.REVOKED)
                .success(true)
                .build();
        when(alipayTemplate.cancelOrder(any(AlipayPayRequest.class))).thenReturn(aliResp);

        PayResponse respAli = payTemplate.cancelOrder(PayChannel.ALIPAY, "ALI_CANCEL_001");
        assertNotNull(respAli);
        assertEquals(PayTradeState.REVOKED, respAli.getTradeState());
        assertTrue(respAli.isSuccess());

        // 2. 微信撤销冲正
        PayResponse wxResp = PayResponse.builder()
                .channel(PayChannel.WECHAT_PAY)
                .outTradeNo("WX_CANCEL_001")
                .tradeState(PayTradeState.REVOKED)
                .success(true)
                .build();
        when(wechatPayTemplate.cancelOrder(any(WechatPayRequest.class))).thenReturn(wxResp);

        PayResponse respWx = payTemplate.cancelOrder(PayChannel.WECHAT_PAY, "WX_CANCEL_001");
        assertNotNull(respWx);
        assertEquals(PayTradeState.REVOKED, respWx.getTradeState());
        assertTrue(respWx.isSuccess());

        // 3. 撤销缺少单号拦截
        assertThrows(PayException.class, () -> payTemplate.cancelOrder(
                UnifiedCancelRequest.builder().channel(PayChannel.ALIPAY).build()));
    }

    // =========================================================================
    // 9. 退款业务测试 (refund & queryRefund)
    // =========================================================================

    @Test
    @DisplayName("refund: 微信退款路由与四要素透传")
    void testRefund_wechat() {
        PayRefundResponse mockResp = PayRefundResponse.builder()
                .channel(PayChannel.WECHAT_PAY)
                .outTradeNo("WX_T_001")
                .outRefundNo("WX_R_001")
                .totalAmount(new BigDecimal("100.00"))
                .refundAmount(new BigDecimal("20.00"))
                .refundState(PayRefundState.PROCESSING)
                .success(true)
                .build();
        when(wechatPayTemplate.refund(any(UnifiedRefundRequest.class))).thenReturn(mockResp);

        UnifiedRefundRequest request = UnifiedRefundRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .outTradeNo("WX_T_001")
                .outRefundNo("WX_R_001")
                .totalAmount(new BigDecimal("100.00"))
                .refundAmount(new BigDecimal("20.00"))
                .reason("部分退款")
                .notifyUrl("https://api.test.com/refund/notify")
                .build();

        PayRefundResponse response = payTemplate.refund(request);

        assertNotNull(response);
        assertTrue(response.isSuccess());
        assertEquals(PayChannel.WECHAT_PAY, response.getChannel());
        assertEquals("WX_T_001", response.getOutTradeNo());
        assertEquals("WX_R_001", response.getOutRefundNo());

        ArgumentCaptor<UnifiedRefundRequest> captor = ArgumentCaptor.forClass(UnifiedRefundRequest.class);
        verify(wechatPayTemplate).refund(captor.capture());
        UnifiedRefundRequest captured = captor.getValue();
        assertEquals("WX_T_001", captured.getOutTradeNo());
        assertEquals("WX_R_001", captured.getOutRefundNo());
        assertEquals(new BigDecimal("100.00"), captured.getTotalAmount());
        assertEquals(new BigDecimal("20.00"), captured.getRefundAmount());
        assertEquals("部分退款", captured.getReason());
        assertEquals("https://api.test.com/refund/notify", captured.getNotifyUrl());
    }

    @Test
    @DisplayName("refund: 支付宝退款路由与四要素透传")
    void testRefund_alipay() {
        PayRefundResponse mockResp = PayRefundResponse.builder()
                .channel(PayChannel.ALIPAY)
                .outTradeNo("ALI_T_001")
                .outRefundNo("ALI_R_001")
                .totalAmount(new BigDecimal("100.00"))
                .refundAmount(new BigDecimal("30.00"))
                .refundState(PayRefundState.SUCCESS)
                .success(true)
                .build();
        when(alipayTemplate.refund(any(UnifiedRefundRequest.class))).thenReturn(mockResp);

        UnifiedRefundRequest request = UnifiedRefundRequest.builder()
                .channel(PayChannel.ALIPAY)
                .outTradeNo("ALI_T_001")
                .outRefundNo("ALI_R_001")
                .totalAmount(new BigDecimal("100.00"))
                .refundAmount(new BigDecimal("30.00"))
                .reason("正常退款")
                .build();

        PayRefundResponse response = payTemplate.refund(request);

        assertNotNull(response);
        assertTrue(response.isSuccess());
        assertEquals(PayChannel.ALIPAY, response.getChannel());
        assertEquals("ALI_T_001", response.getOutTradeNo());
        assertEquals("ALI_R_001", response.getOutRefundNo());

        ArgumentCaptor<UnifiedRefundRequest> captor = ArgumentCaptor.forClass(UnifiedRefundRequest.class);
        verify(alipayTemplate).refund(captor.capture());
        UnifiedRefundRequest captured = captor.getValue();
        assertEquals("ALI_T_001", captured.getOutTradeNo());
        assertEquals("ALI_R_001", captured.getOutRefundNo());
        assertEquals(new BigDecimal("100.00"), captured.getTotalAmount());
        assertEquals(new BigDecimal("30.00"), captured.getRefundAmount());
    }

    @Test
    @DisplayName("queryRefund: 统一退款查询路由与重载")
    void testQueryRefund() {
        PayRefundResponse mockResp = PayRefundResponse.builder()
                .channel(PayChannel.ALIPAY)
                .outTradeNo("ALI_T_001")
                .outRefundNo("ALI_R_001")
                .refundState(PayRefundState.SUCCESS)
                .success(true)
                .build();
        when(alipayTemplate.queryRefund(any(AlipayRefundRequest.class))).thenReturn(mockResp);

        // 1. UnifiedRefundQueryRequest
        UnifiedRefundQueryRequest req = UnifiedRefundQueryRequest.builder()
                .channel(PayChannel.ALIPAY)
                .outTradeNo("ALI_T_001")
                .outRefundNo("ALI_R_001")
                .build();
        PayRefundResponse resp1 = payTemplate.queryRefund(req);
        assertNotNull(resp1);
        assertEquals(PayRefundState.SUCCESS, resp1.getRefundState());

        // 2. 重载 queryRefund(channel, outTradeNo, outRefundNo)
        PayRefundResponse resp2 = payTemplate.queryRefund(PayChannel.ALIPAY, "ALI_T_001", "ALI_R_001");
        assertNotNull(resp2);
        assertEquals(PayRefundState.SUCCESS, resp2.getRefundState());

        // 3. 上下文透传渠道：通过 UnifiedRefundQueryRequest 省略 channel
        PayContextHolder.setChannel(PayChannel.ALIPAY);
        PayRefundResponse resp3 = payTemplate.queryRefund(UnifiedRefundQueryRequest.builder()
                .outTradeNo("ALI_T_001")
                .outRefundNo("ALI_R_001")
                .build());
        assertNotNull(resp3);
        assertEquals(PayRefundState.SUCCESS, resp3.getRefundState());
    }

    @Test
    @DisplayName("refund & queryRefund: 参数防卫 Fail-Fast")
    void testRefundValidationFailFast() {
        // 空请求
        assertThrows(PayException.class, () -> payTemplate.refund(null));
        assertThrows(PayException.class, () -> payTemplate.queryRefund(null));

        // 缺失渠道且上下文无渠道
        PayException ex1 = assertThrows(PayException.class, () -> payTemplate.refund(
                UnifiedRefundRequest.builder()
                        .outTradeNo("T001")
                        .outRefundNo("R001")
                        .totalAmount(new BigDecimal("10.00"))
                        .refundAmount(new BigDecimal("5.00"))
                        .build()));
        assertEquals(PayResultCode.PAY_PARAM_INVALID, ex1.getResultCode());

        // 退款金额超限
        PayException ex2 = assertThrows(PayException.class, () -> payTemplate.refund(
                UnifiedRefundRequest.builder()
                        .channel(PayChannel.ALIPAY)
                        .outTradeNo("T001")
                        .outRefundNo("R001")
                        .totalAmount(new BigDecimal("10.00"))
                        .refundAmount(new BigDecimal("10.01"))
                        .build()));
        assertEquals(PayResultCode.PAY_PARAM_INVALID, ex2.getResultCode());

        // 退款查询缺失退款单号
        PayException ex3 = assertThrows(PayException.class, () -> payTemplate.queryRefund(
                UnifiedRefundQueryRequest.builder()
                        .channel(PayChannel.ALIPAY)
                        .outTradeNo("T001")
                        .build()));
        assertEquals(PayResultCode.PAY_PARAM_INVALID, ex3.getResultCode());
    }

    // =========================================================================
    // 7. 统一资金转账 (transfer & queryTransfer) 与 PII 全链路脱敏
    // =========================================================================

    @Test
    @DisplayName("transfer: 微信渠道智能路由与入参归一化转换")
    void testTransfer_wechatRouting() {
        PayTransferResponse mockResp = PayTransferResponse.builder()
                .channel(PayChannel.WECHAT_PAY)
                .outBizNo("WX_TRANS_001")
                .orderId("WX_BATCH_1001")
                .status(PayTransferState.PROCESSING)
                .amount(new BigDecimal("100.00"))
                .build();
        when(wechatPayTemplate.transfer(eq("store_wechat"), any(WechatTransferRequest.class))).thenReturn(mockResp);

        UnifiedTransferRequest req = UnifiedTransferRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .merchantKey("store_wechat")
                .outBizNo("WX_TRANS_001")
                .amount(new BigDecimal("100.00"))
                .title("年终分红")
                .remark("技术团队分红")
                .payeeAccount("oUpF8uMuAJO_M2pxb1Q9zNjWeS6o")
                .payeeRealName("张三")
                .notifyUrl("https://example.com/callback")
                .build();

        PayTransferResponse response = payTemplate.transfer(req);

        assertNotNull(response);
        assertEquals(PayChannel.WECHAT_PAY, response.getChannel());
        assertEquals("WX_TRANS_001", response.getOutBizNo());
        assertEquals("WX_BATCH_1001", response.getOrderId());
        assertEquals(PayTransferState.PROCESSING, response.getStatus());

        ArgumentCaptor<WechatTransferRequest> captor = ArgumentCaptor.forClass(WechatTransferRequest.class);
        verify(wechatPayTemplate).transfer(eq("store_wechat"), captor.capture());
        WechatTransferRequest captured = captor.getValue();
        assertEquals("WX_TRANS_001", captured.getOutBatchNo());
        assertEquals("WX_TRANS_001", captured.getOutDetailNo());
        assertEquals(new BigDecimal("100.00"), captured.getAmount());
        assertEquals("oUpF8uMuAJO_M2pxb1Q9zNjWeS6o", captured.getOpenid());
        assertEquals("张三", captured.getUserName());
        assertEquals("年终分红", captured.getBatchName());
        assertEquals("https://example.com/callback", captured.getNotifyUrl());
    }

    @Test
    @DisplayName("transfer: 支付宝渠道智能路由与入参归一化转换")
    void testTransfer_alipayRouting() {
        PayTransferResponse mockResp = PayTransferResponse.builder()
                .channel(PayChannel.ALIPAY)
                .outBizNo("ALI_TRANS_001")
                .orderId("ALI_ORDER_2001")
                .status(PayTransferState.SUCCESS)
                .amount(new BigDecimal("50.50"))
                .build();
        when(alipayTemplate.transfer(eq("app_alipay"), any(AlipayTransferRequest.class))).thenReturn(mockResp);

        UnifiedTransferRequest req = UnifiedTransferRequest.builder()
                .channel(PayChannel.ALIPAY)
                .merchantKey("app_alipay")
                .outBizNo("ALI_TRANS_001")
                .amount(new BigDecimal("50.50"))
                .title("日常报销")
                .remark("办公用品采购")
                .payeeAccount("alipay_user@example.com")
                .payeeRealName("李四")
                .payeeIdentityType("ALIPAY_LOGON_ID")
                .build();

        PayTransferResponse response = payTemplate.transfer(req);

        assertNotNull(response);
        assertEquals(PayChannel.ALIPAY, response.getChannel());
        assertEquals("ALI_TRANS_001", response.getOutBizNo());
        assertEquals("ALI_ORDER_2001", response.getOrderId());
        assertEquals(PayTransferState.SUCCESS, response.getStatus());

        ArgumentCaptor<AlipayTransferRequest> captor = ArgumentCaptor.forClass(AlipayTransferRequest.class);
        verify(alipayTemplate).transfer(eq("app_alipay"), captor.capture());
        AlipayTransferRequest captured = captor.getValue();
        assertEquals("ALI_TRANS_001", captured.getOutBizNo());
        assertEquals(new BigDecimal("50.50"), captured.getAmount());
        assertEquals("alipay_user@example.com", captured.getPayeeAccount());
        assertEquals("李四", captured.getPayeeRealName());
        assertEquals("ALIPAY_LOGON_ID", captured.getPayeeType());
    }

    @Test
    @DisplayName("transfer: PayContextHolder 上下文渠道隐式透传测试")
    void testTransfer_contextChannelFallback() {
        PayContextHolder.setChannel(PayChannel.WECHAT_PAY);

        PayTransferResponse mockResp = PayTransferResponse.builder()
                .channel(PayChannel.WECHAT_PAY)
                .outBizNo("CTX_TRANS_001")
                .status(PayTransferState.PROCESSING)
                .build();
        when(wechatPayTemplate.transfer(isNull(), any(WechatTransferRequest.class))).thenReturn(mockResp);

        UnifiedTransferRequest req = UnifiedTransferRequest.builder()
                .outBizNo("CTX_TRANS_001")
                .amount(new BigDecimal("20.00"))
                .payeeAccount("openid_123")
                .build();

        PayTransferResponse response = payTemplate.transfer(req);
        assertNotNull(response);
        verify(wechatPayTemplate).transfer(isNull(), any(WechatTransferRequest.class));
    }

    @Test
    @DisplayName("transfer: 校验防御 - 统一转账入参合法性 Fail-Fast")
    void testTransferValidationFailFast() {
        // 1. 空请求
        assertThrows(PayException.class, () -> payTemplate.transfer(null));

        // 2. 缺失渠道且上下文无渠道
        UnifiedTransferRequest noChanReq = UnifiedTransferRequest.builder()
                .outBizNo("T001")
                .amount(new BigDecimal("10.00"))
                .payeeAccount("user@test.com")
                .build();
        PayException ex1 = assertThrows(PayException.class, () -> payTemplate.transfer(noChanReq));
        assertEquals(PayResultCode.PAY_PARAM_INVALID, ex1.getResultCode());

        // 3. 缺失 outBizNo
        UnifiedTransferRequest noOutBizReq = UnifiedTransferRequest.builder()
                .channel(PayChannel.ALIPAY)
                .amount(new BigDecimal("10.00"))
                .payeeAccount("user@test.com")
                .build();
        PayException ex2 = assertThrows(PayException.class, () -> payTemplate.transfer(noOutBizReq));
        assertEquals(PayResultCode.PAY_PARAM_INVALID, ex2.getResultCode());

        // 4. 金额小于等于 0
        UnifiedTransferRequest zeroAmountReq = UnifiedTransferRequest.builder()
                .channel(PayChannel.ALIPAY)
                .outBizNo("T001")
                .amount(BigDecimal.ZERO)
                .payeeAccount("user@test.com")
                .build();
        PayException ex3 = assertThrows(PayException.class, () -> payTemplate.transfer(zeroAmountReq));
        assertEquals(PayResultCode.PAY_AMOUNT_INVALID, ex3.getResultCode());

        // 5. 金额小数位超限
        UnifiedTransferRequest invalidScaleReq = UnifiedTransferRequest.builder()
                .channel(PayChannel.ALIPAY)
                .outBizNo("T001")
                .amount(new BigDecimal("10.005"))
                .payeeAccount("user@test.com")
                .build();
        PayException ex4 = assertThrows(PayException.class, () -> payTemplate.transfer(invalidScaleReq));
        assertEquals(PayResultCode.PAY_AMOUNT_INVALID, ex4.getResultCode());

        // 6. 缺失收款账号
        UnifiedTransferRequest noAccountReq = UnifiedTransferRequest.builder()
                .channel(PayChannel.ALIPAY)
                .outBizNo("T001")
                .amount(new BigDecimal("10.00"))
                .build();
        PayException ex5 = assertThrows(PayException.class, () -> payTemplate.transfer(noAccountReq));
        assertEquals(PayResultCode.PAY_PARAM_INVALID, ex5.getResultCode());
    }

    @Test
    @DisplayName("queryTransfer: 统一转账查询路由与单标识符重载")
    void testQueryTransfer_routing() {
        PayTransferResponse mockWechat = PayTransferResponse.builder().channel(PayChannel.WECHAT_PAY).status(PayTransferState.SUCCESS).build();
        when(wechatPayTemplate.queryTransfer(eq("wechat_key"), eq("W_001"), isNull())).thenReturn(mockWechat);

        PayTransferResponse resp1 = payTemplate.queryTransfer(UnifiedTransferQueryRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .merchantKey("wechat_key")
                .outBizNo("W_001")
                .build());
        assertNotNull(resp1);
        assertEquals(PayChannel.WECHAT_PAY, resp1.getChannel());
        verify(wechatPayTemplate).queryTransfer("wechat_key", "W_001", null);

        PayTransferResponse mockAlipay = PayTransferResponse.builder().channel(PayChannel.ALIPAY).status(PayTransferState.SUCCESS).build();
        when(alipayTemplate.queryTransfer(eq("alipay_key"), eq("A_001"), eq("ORD_001"))).thenReturn(mockAlipay);

        PayTransferResponse resp2 = payTemplate.queryTransfer(PayChannel.ALIPAY, "alipay_key", "A_001", "ORD_001");
        assertNotNull(resp2);
        assertEquals(PayChannel.ALIPAY, resp2.getChannel());

        PayTransferResponse mockLegacy = PayTransferResponse.builder()
                .channel(PayChannel.WECHAT_PAY)
                .outBizNo("BATCH_LEG_01")
                .status(PayTransferState.SUCCESS)
                .build();
        when(wechatPayTemplate.queryTransferDetail(eq("wechat_key"), eq("BATCH_LEG_01"), eq("DET_LEG_01")))
                .thenReturn(mockLegacy);
        PayTransferResponse legacyResp = payTemplate.queryTransfer(UnifiedTransferQueryRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .merchantKey("wechat_key")
                .outBizNo("BATCH_LEG_01")
                .payFundOrderId("DET_LEG_01")
                .legacyBatchMode(Boolean.TRUE)
                .build());
        assertEquals("BATCH_LEG_01", legacyResp.getOutBizNo());
        verify(wechatPayTemplate).queryTransferDetail("wechat_key", "BATCH_LEG_01", "DET_LEG_01");
    }

    @Test
    @DisplayName("PII 脱敏与内存真明文不变量: 严防日志泄露，内存保持 100% 原始真实明文")
    void testTransfer_piiSanitizationAndInMemoryPlaintextInvariant() {
        String originalRealName = "诸葛孔明";
        String originalAccount = "6222021234567890123";

        UnifiedTransferRequest request = UnifiedTransferRequest.builder()
                .channel(PayChannel.ALIPAY)
                .outBizNo("T_PII_001")
                .amount(new BigDecimal("99.99"))
                .title("高管奖金")
                .payeeAccount(originalAccount)
                .payeeRealName(originalRealName)
                .build();

        // 1. 验证“内存真明文”不变量：getter 必须 100% 返回原始明文
        assertEquals(originalRealName, request.getPayeeRealName());
        assertEquals(originalAccount, request.getPayeeAccount());

        // 2. 验证日志与 toString() 必须使用 DesensitizeUtil 脱敏，绝不出现原始敏感字符串
        String reqStr = request.toString();
        assertFalse(reqStr.contains(originalRealName), "toString() 严禁包含真实明文姓名");
        assertFalse(reqStr.contains(originalAccount), "toString() 严禁包含真实明文完整账号");
        assertTrue(reqStr.contains("*"), "toString() 脱敏后必须包含掩码星号");

        // 3. 验证 PayTransferResponse 出参的脱敏与真明文
        PayTransferResponse response = PayTransferResponse.builder()
                .channel(PayChannel.ALIPAY)
                .outBizNo("T_PII_001")
                .payeeAccount(originalAccount)
                .payeeRealName(originalRealName)
                .amount(new BigDecimal("99.99"))
                .status(PayTransferState.SUCCESS)
                .build();

        assertEquals(originalRealName, response.getPayeeRealName());
        assertEquals(originalAccount, response.getPayeeAccount());

        String respStr = response.toString();
        assertFalse(respStr.contains(originalRealName), "PayTransferResponse toString() 严禁泄露真实明文姓名");
        assertFalse(respStr.contains(originalAccount), "PayTransferResponse toString() 严禁泄露真实明文账号");
        assertTrue(respStr.contains("*"), "PayTransferResponse toString() 必须包含脱敏掩码");
    }

    @Test
    @DisplayName("transfer: 新版商家转账状态机 (WAIT_USER_CONFIRM / CANCELLED) 与领域模型扩展校验")
    void testUserConfirmTransferDomainModels() {
        assertFalse(PayTransferState.WAIT_USER_CONFIRM.isFinal());
        assertTrue(PayTransferState.WAIT_USER_CONFIRM.isWaitUserConfirm());
        assertTrue(PayTransferState.CANCELLED.isFinal());

        var reportInfo = io.github.atengk.boot.pay.model.request.TransferSceneReportInfo.builder()
                .infoType("活动名称")
                .infoContent("会员拉新返现")
                .build();
        assertEquals("活动名称", reportInfo.getInfoType());
        assertEquals("会员拉新返现", reportInfo.getInfoContent());

        PayTransferResponse waitResp = PayTransferResponse.builder()
                .channel(PayChannel.WECHAT_PAY)
                .status(PayTransferState.WAIT_USER_CONFIRM)
                .packageInfo("MOCK_PACKAGE_CONFIRM_01")
                .build();
        assertEquals("MOCK_PACKAGE_CONFIRM_01", waitResp.getPackageInfo());
    }

    @Test
    @DisplayName("transfer/cancelTransfer: 微信场景字段透传与统一撤销转账路由与防御")
    void testTransferSceneForwardingAndCancelTransferRouting() {
        var reportInfo = io.github.atengk.boot.pay.model.request.TransferSceneReportInfo.builder()
                .infoType("活动名称")
                .infoContent("会员拉新返现")
                .build();
        PayTransferResponse waitResp = PayTransferResponse.builder()
                .channel(PayChannel.WECHAT_PAY)
                .outBizNo("WX_TRANS_SCENE_01")
                .orderId("133000001")
                .status(PayTransferState.WAIT_USER_CONFIRM)
                .packageInfo("MOCK_PKG_INFO")
                .build();
        when(wechatPayTemplate.transfer(eq("mch_a"), any(WechatTransferRequest.class))).thenReturn(waitResp);

        UnifiedTransferRequest unifiedReq = UnifiedTransferRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .merchantKey("mch_a")
                .outBizNo("WX_TRANS_SCENE_01")
                .amount(new BigDecimal("18.88"))
                .title("会员活动奖励")
                .remark("拉新返现")
                .payeeAccount("oUpF8uMuAJO_M2pxb1Q9zNjWeS6o")
                .payeeRealName("赵六")
                .transferSceneId("1005")
                .transferSceneReportInfos(java.util.List.of(reportInfo))
                .legacyBatchMode(Boolean.TRUE)
                .build();

        PayTransferResponse resp = payTemplate.transfer(unifiedReq);
        assertEquals(PayTransferState.WAIT_USER_CONFIRM, resp.getStatus());
        assertEquals("MOCK_PKG_INFO", resp.getPackageInfo());

        ArgumentCaptor<WechatTransferRequest> captor = ArgumentCaptor.forClass(WechatTransferRequest.class);
        verify(wechatPayTemplate).transfer(eq("mch_a"), captor.capture());
        WechatTransferRequest forwarded = captor.getValue();
        assertEquals("1005", forwarded.getTransferSceneId());
        assertEquals(Boolean.TRUE, forwarded.getLegacyBatchMode());
        assertNotNull(forwarded.getTransferSceneReportInfos());
        assertEquals(1, forwarded.getTransferSceneReportInfos().size());
        assertEquals("活动名称", forwarded.getTransferSceneReportInfos().get(0).getInfoType());

        PayTransferResponse cancelledResp = PayTransferResponse.builder()
                .channel(PayChannel.WECHAT_PAY)
                .outBizNo("WX_TRANS_SCENE_01")
                .status(PayTransferState.CANCELLED)
                .build();
        when(wechatPayTemplate.cancelTransfer("mch_a", "WX_TRANS_SCENE_01")).thenReturn(cancelledResp);
        PayTransferResponse cancelResult = payTemplate.cancelTransfer(PayChannel.WECHAT_PAY, "mch_a", "WX_TRANS_SCENE_01");
        assertEquals(PayTransferState.CANCELLED, cancelResult.getStatus());

        PayException aliEx = assertThrows(PayException.class,
                () -> payTemplate.cancelTransfer(PayChannel.ALIPAY, "ALI_NOT_SUPPORT_01"));
        assertEquals(PayResultCode.PAY_PARAM_INVALID, aliEx.getResultCode());

        PayException blankEx = assertThrows(PayException.class,
                () -> payTemplate.cancelTransfer(PayChannel.WECHAT_PAY, "   "));
        assertEquals(PayResultCode.PAY_PARAM_INVALID, blankEx.getResultCode());
    }

    @Test
    @DisplayName("downloadBill: 微信对账单下载路由与流式直达")
    void testDownloadBill_wechat() throws Exception {
        byte[] mockBytes = "mock,wechat,bill,stream".getBytes();
        com.wechat.pay.java.service.billdownload.DigestBillEntity mockDigest =
                new com.wechat.pay.java.service.billdownload.DigestBillEntity(
                        new ByteArrayInputStream(mockBytes),
                        "abc123hash",
                        com.wechat.pay.java.service.billdownload.model.HashType.SHA1);
        when(wechatPayTemplate.downloadTradeBill(nullable(String.class), any(com.wechat.pay.java.service.billdownload.model.GetTradeBillRequest.class)))
                .thenReturn(mockDigest);

        PayBillDownloadRequest request = PayBillDownloadRequest.builder()
                .channel(PayChannel.WECHAT_PAY)
                .merchantKey("partner_tenant")
                .billDate("2026-10-24")
                .billType("ALL")
                .tarType("GZIP")
                .subMchid("1900000002")
                .build();

        PayBillDownloadResponse response = payTemplate.downloadBill(request);
        assertNotNull(response);
        assertEquals(PayChannel.WECHAT_PAY, response.getChannel());
        assertEquals("2026-10-24", response.getBillDate());
        assertNotNull(response.getFileStream());

        org.mockito.ArgumentCaptor<com.wechat.pay.java.service.billdownload.model.GetTradeBillRequest> billCaptor =
                org.mockito.ArgumentCaptor.forClass(com.wechat.pay.java.service.billdownload.model.GetTradeBillRequest.class);
        verify(wechatPayTemplate).downloadTradeBill(eq("partner_tenant"), billCaptor.capture());
        assertEquals("1900000002", billCaptor.getValue().getSubMchid());

        InputStream directStream = payTemplate.downloadBillStream(request);
        assertNotNull(directStream);
    }

    @Test
    @DisplayName("downloadBill: 支付宝对账单下载路由与直链解析")
    void testDownloadBill_alipay() throws Exception {
        com.alipay.api.response.AlipayDataDataserviceBillDownloadurlQueryResponse mockAlipayResp =
                new com.alipay.api.response.AlipayDataDataserviceBillDownloadurlQueryResponse();
        mockAlipayResp.setCode("10000");
        mockAlipayResp.setBillDownloadUrl("https://mock-bill.alipay.com/download.zip");
        mockAlipayResp.setBillFileCode("ali_hash_123");

        when(alipayTemplate.queryBillDownloadUrl(anyString(), anyString(), nullable(String.class))).thenReturn(mockAlipayResp);
        when(alipayTemplate.downloadBillStream("https://mock-bill.alipay.com/download.zip"))
                .thenReturn(new ByteArrayInputStream("mock_zip".getBytes()));

        PayBillDownloadRequest request = PayBillDownloadRequest.builder()
                .channel(PayChannel.ALIPAY)
                .billDate("2026-10-24")
                .billType("trade")
                .build();

        PayBillDownloadResponse response = payTemplate.downloadBill(request);
        assertNotNull(response);
        assertEquals(PayChannel.ALIPAY, response.getChannel());
        assertEquals("https://mock-bill.alipay.com/download.zip", response.getDownloadUrl());
        assertEquals("ali_hash_123", response.getHashValue());
        assertNotNull(response.getFileStream());
    }

    @Test
    @DisplayName("downloadBill: 参数防卫前置校验")
    void testDownloadBill_validationErrors() {
        // 1. 空请求
        PayException ex1 = assertThrows(PayException.class, () -> payTemplate.downloadBill(null));
        assertEquals(PayResultCode.PAY_PARAM_INVALID, ex1.getResultCode());

        // 2. 缺失 billDate
        PayBillDownloadRequest noDate = PayBillDownloadRequest.builder().channel(PayChannel.WECHAT_PAY).build();
        PayException ex2 = assertThrows(PayException.class, () -> payTemplate.downloadBill(noDate));
        assertEquals(PayResultCode.PAY_PARAM_INVALID, ex2.getResultCode());

        // 3. 缺失 channel
        PayBillDownloadRequest noChannel = PayBillDownloadRequest.builder().billDate("2026-10-24").build();
        PayException ex3 = assertThrows(PayException.class, () -> payTemplate.downloadBill(noChannel));
        assertEquals(PayResultCode.PAY_PARAM_INVALID, ex3.getResultCode());
    }
}
