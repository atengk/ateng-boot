package io.github.atengk.boot.pay.core.context;

import io.github.atengk.boot.core.context.AsyncContextSnapshotProvider;
import io.github.atengk.boot.pay.enums.PayChannel;

/**
 * 支付上下文异步全链路快照提供者
 * <p>
 * 负责在 {@code AsyncContext} 异步任务封装与受管线程池切换期间捕获、还原并在 {@code finally} 块中
 * 确定性清理 {@link PayContextHolder} 内的商户路由键、应用标识与渠道状态，杜绝线程池污染与跨商户串户。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class PayContextSnapshotProvider implements AsyncContextSnapshotProvider {

    @Override
    public Object capture() {
        return captureCurrentState();
    }

    @Override
    public Object capturePrevious() {
        return captureCurrentState();
    }

    @Override
    public void apply(Object snapshot) {
        PayContextHolder.clear();
        applySnapshot(snapshot);
    }

    @Override
    public void restore(Object previous) {
        PayContextHolder.clear();
        applySnapshot(previous);
    }

    private static PayContextSnapshot captureCurrentState() {
        String merchantId = PayContextHolder.getDirectMerchantId();
        String appId = PayContextHolder.getDirectAppId();
        PayChannel channel = PayContextHolder.getChannel();
        if (merchantId == null && appId == null && channel == null) {
            return null;
        }
        return new PayContextSnapshot(merchantId, appId, channel);
    }

    private static void applySnapshot(Object snapshot) {
        if (snapshot instanceof PayContextSnapshot state) {
            if (state.merchantId() != null) {
                PayContextHolder.setMerchantId(state.merchantId());
            }
            if (state.appId() != null) {
                PayContextHolder.setAppId(state.appId());
            }
            if (state.channel() != null) {
                PayContextHolder.setChannel(state.channel());
            }
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        return o != null && getClass() == o.getClass();
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }

    private record PayContextSnapshot(String merchantId, String appId, PayChannel channel) {
    }
}
