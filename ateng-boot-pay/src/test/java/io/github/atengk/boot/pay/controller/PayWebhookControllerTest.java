package io.github.atengk.boot.pay.controller;

import io.github.atengk.boot.pay.config.properties.PayCallbackProperties;
import io.github.atengk.boot.pay.core.callback.PayCallbackHandler;
import io.github.atengk.boot.pay.enums.PayChannel;
import io.github.atengk.boot.pay.model.callback.PayCallbackResponse;
import io.github.atengk.boot.pay.model.callback.PayCallbackResult;
import io.github.atengk.boot.pay.model.callback.PaymentSuccessCallback;
import io.github.atengk.boot.pay.model.callback.RefundSuccessCallback;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 支付 Webhook 回调统配端点控制器单元测试
 *
 * @author Ateng
 * @since 2026-10-23
 */
@ExtendWith(MockitoExtension.class)
class PayWebhookControllerTest {

    @Mock
    private PayCallbackHandler callbackHandler;

    @Mock
    private HttpServletRequest request;

    private PayWebhookController controller;

    @BeforeEach
    void setUp() {
        controller = new PayWebhookController(callbackHandler);
    }

    @Test
    @DisplayName("控制器端点: 微信渠道成功分发与 ResponseEntity 转译")
    void testWechatChannelDispatch() {
        PaymentSuccessCallback callback = PaymentSuccessCallback.builder()
                .channel(PayChannel.WECHAT_PAY)
                .outTradeNo("WX_CTRL_101")
                .amount(new BigDecimal("100.00"))
                .build();

        PayCallbackResponse response = PayCallbackResponse.builder()
                .httpStatus(200)
                .contentType("application/json;charset=utf-8")
                .responseBody("{\"code\":\"SUCCESS\",\"message\":\"成功\"}")
                .result(PayCallbackResult.success())
                .callback(callback)
                .build();

        when(callbackHandler.handleWechat(eq("mch_001"), eq(request))).thenReturn(response);

        ResponseEntity<String> result = controller.handleCallback("wechat", "mch_001", request);

        assertEquals(HttpStatus.OK, result.getStatusCode());
        assertEquals("{\"code\":\"SUCCESS\",\"message\":\"成功\"}", result.getBody());
        verify(callbackHandler, times(1)).handleWechat("mch_001", request);
    }

    @Test
    @DisplayName("控制器端点: 微信别名 wxpay 与缺省商户 default 降级路由")
    void testWechatAliasAndDefaultMerchant() {
        PayCallbackResponse response = PayCallbackResponse.builder()
                .httpStatus(200)
                .contentType("application/json;charset=utf-8")
                .responseBody("{\"code\":\"SUCCESS\",\"message\":\"成功\"}")
                .result(PayCallbackResult.success())
                .build();

        when(callbackHandler.handleWechat(eq("default"), eq(request))).thenReturn(response);

        ResponseEntity<String> result = controller.handleCallback("wxpay", null, request);

        assertEquals(HttpStatus.OK, result.getStatusCode());
        verify(callbackHandler, times(1)).handleWechat("default", request);
    }

    @Test
    @DisplayName("控制器端点: 支付宝渠道分发与 ResponseEntity 转译")
    void testAlipayChannelDispatch() {
        PaymentSuccessCallback callback = PaymentSuccessCallback.builder()
                .channel(PayChannel.ALIPAY)
                .outTradeNo("ALI_CTRL_202")
                .amount(new BigDecimal("50.00"))
                .build();

        PayCallbackResponse response = PayCallbackResponse.builder()
                .httpStatus(200)
                .contentType("text/plain;charset=utf-8")
                .responseBody("success")
                .result(PayCallbackResult.success())
                .callback(callback)
                .build();

        when(callbackHandler.handleAlipay(eq("app_002"), eq(request))).thenReturn(response);

        ResponseEntity<String> result = controller.handleCallback("alipay", "app_002", request);

        assertEquals(HttpStatus.OK, result.getStatusCode());
        assertEquals("success", result.getBody());
        verify(callbackHandler, times(1)).handleAlipay("app_002", request);
    }

    @Test
    @DisplayName("控制器端点: 不受支持的渠道安全返回 HTTP 400 Bad Request")
    void testUnsupportedChannel() {
        ResponseEntity<String> result = controller.handleCallback("unionpay", "mch_999", request);

        assertEquals(HttpStatus.BAD_REQUEST, result.getStatusCode());
        assertTrue(result.getBody().contains("Unsupported payment callback channel"));
        verifyNoInteractions(callbackHandler);
    }

    @Test
    @DisplayName("控制器端点: 微信退款回调端点与响应转译")
    void testWechatRefundCallbackDispatch() {
        RefundSuccessCallback refundCallback = RefundSuccessCallback.builder()
                .channel(PayChannel.WECHAT_PAY)
                .outTradeNo("WX_CTRL_101")
                .outRefundNo("WX_CTRL_REF_202")
                .refundAmount(new BigDecimal("20.00"))
                .build();

        PayCallbackResponse response = PayCallbackResponse.builder()
                .httpStatus(200)
                .contentType("application/json;charset=utf-8")
                .responseBody("{\"code\":\"SUCCESS\",\"message\":\"成功\"}")
                .result(PayCallbackResult.success())
                .refundCallback(refundCallback)
                .build();

        when(callbackHandler.handleWechat(eq("mch_001"), eq(request))).thenReturn(response);

        ResponseEntity<String> result = controller.handleCallback("wechat", "mch_001", request);

        assertEquals(HttpStatus.OK, result.getStatusCode());
        assertEquals("{\"code\":\"SUCCESS\",\"message\":\"成功\"}", result.getBody());
        assertTrue(response.isRefund());
        verify(callbackHandler, times(1)).handleWechat("mch_001", request);
    }

    @Test
    @DisplayName("控制器端点: 微信专用退款路径 /{channel}/refund 降级至 default 商户")
    void testWechatRefundPathFallbackToDefault() {
        PayCallbackResponse response = PayCallbackResponse.builder()
                .httpStatus(200)
                .contentType("application/json;charset=utf-8")
                .responseBody("{\"code\":\"SUCCESS\",\"message\":\"成功\"}")
                .result(PayCallbackResult.success())
                .build();

        when(callbackHandler.handleWechat(eq("default"), eq(request))).thenReturn(response);

        // 当匹配到 /{channel}/refund 时，Spring MVC 将 "refund" 传给 merchantId
        ResponseEntity<String> result = controller.handleCallback("wechat", "refund", request);

        assertEquals(HttpStatus.OK, result.getStatusCode());
        verify(callbackHandler, times(1)).handleWechat("default", request);
    }

    @Test
    @DisplayName("MockMvc 端点: allowDefaultRoute=false 时拒绝无 merchantId 兜底路由并放行显式商户路由")
    void testRejectDefaultRouteWhenDisabledViaMockMvc() throws Exception {
        PayCallbackProperties strictProps = new PayCallbackProperties();
        strictProps.setAllowDefaultRoute(false);

        PayWebhookController strictController = new PayWebhookController(callbackHandler, strictProps);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(strictController).build();

        // 1. 拒绝 /{channel} 与 /{channel}/refund 无参兜底路由
        mockMvc.perform(post("/ateng-pay/callback/wechat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/ateng-pay/callback/alipay/refund")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(status().isForbidden());

        verifyNoInteractions(callbackHandler);

        // 2. 显式传入 {merchantId} 的路由正常放行
        PayCallbackResponse okResponse = PayCallbackResponse.builder()
                .httpStatus(200)
                .contentType("application/json;charset=utf-8")
                .responseBody("{\"code\":\"SUCCESS\",\"message\":\"成功\"}")
                .result(PayCallbackResult.success())
                .build();
        when(callbackHandler.handleWechat(eq("tenant_001"), any(HttpServletRequest.class))).thenReturn(okResponse);

        mockMvc.perform(post("/ateng-pay/callback/wechat/tenant_001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());

        verify(callbackHandler, times(1)).handleWechat(eq("tenant_001"), any(HttpServletRequest.class));
    }
}
