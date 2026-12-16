package io.github.atengk.boot.sample.i18n.controller;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.i18n.dto.OrderCheckoutRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 异常提示动态转译、自定义防覆盖与参数校验占位符透传演示控制器。
 *
 * @author Ateng
 * @since 2026-12-16
 */
@RestController
@RequestMapping("/sample/i18n/errors")
public class I18nErrorController {

    /**
     * 演示仅传入状态码时，自动基于 {@code IResultCode#getMessageKey()} 转译错误消息。
     *
     * @return 不会正常返回，始终抛出受控业务异常
     */
    @GetMapping("/bad-request")
    public Result<Void> badRequestByCode() {
        throw new BusinessException(CommonResultCode.BAD_REQUEST);
    }

    /**
     * 演示显式指定 {@code messageKey} 与动态占位符参数转译错误消息。
     *
     * @param sku 商品 SKU 编码
     * @return 不会正常返回，始终抛出受控业务异常
     */
    @GetMapping("/stock-conflict")
    public Result<Void> stockConflictWithArgs(@RequestParam(defaultValue = "SKU-9527") String sku) {
        throw new BusinessException(CommonResultCode.CONFLICT)
                .withMessageKey("order.stock.conflict", sku);
    }

    /**
     * 演示显式传入自定义异常文案时，严禁被 messageKey 转译结果静默覆写。
     *
     * @return 不会正常返回，始终抛出自定义文案的受控业务异常
     */
    @GetMapping("/custom-lock")
    public Result<Void> customMessageAntiOverride() {
        throw new BusinessException(CommonResultCode.CONFLICT, "显式自定义风控锁：订单 #888 已被人工冻结")
                .withMessageKey("order.locked");
    }

    /**
     * 演示 Bean Validation 注解中 {@code i18n:...} 与 {@code {i18n:code:defaultMsg}} 透传解析。
     *
     * @param request 订单结算请求体
     * @return 校验通过时的成功确认
     */
    @PostMapping("/checkout")
    public Result<String> checkout(@Valid @RequestBody OrderCheckoutRequest request) {
        return Result.success("checked:" + request.getCustomerName() + ":" + request.getSkuCode());
    }
}
