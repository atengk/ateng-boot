package io.github.atengk.boot.core.context;

import io.github.atengk.boot.core.constant.MessageHeaderConstants;
import io.github.atengk.boot.core.spi.CurrentUserProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 上下文嵌套栈深度守卫、AsyncContext 作用域 LIFO 逆序还原、RunAs 跨线程透传与消息入站 Fail-Closed 防护测试
 *
 * @author Ateng
 * @since 2026-12-25
 */
@DisplayName("上下文栈深度防护、openScope LIFO 与入站 Fail-Closed 策略测试")
class ContextStackSupportTest {

    @AfterEach
    void tearDown() {
        MDC.clear();
        UserContextHolder.setUserProvider(null);
        UserContextHolder.clear();
        TenantContextHolder.setTenantProvider(null);
        TenantContextHolder.clear();
        MessageContextPropagator.setAllowInboundIgnoreTenant(false);
    }

    @Test
    @DisplayName("ContextStackSupport 嵌套层数超出上限 64 时快速失败熔断，防无限递归打爆线程栈内存")
    void shouldFailFastWhenStackDepthExceedsLimit() {
        ThreadLocal<Deque<String>> stack = new ThreadLocal<>();
        try {
            AtomicInteger depth = new AtomicInteger(0);
            assertThatThrownBy(() -> recursePush(stack, depth))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("64");
            // 异常回滚后栈必须完全释放无泄漏
            assertThat(stack.get()).isNull();
        } finally {
            stack.remove();
        }
    }

    private void recursePush(ThreadLocal<Deque<String>> stack, AtomicInteger depth) {
        ContextStackSupport.pushAndRun(stack, "level-" + depth.incrementAndGet(), () -> {
            recursePush(stack, depth);
            return null;
        });
    }

    @Test
    @DisplayName("AsyncContext.openScope 按正序注入、严格 LIFO 逆序还原，且单点扩展异常不阻断核心维度清理")
    void shouldApplyInOrderAndRestoreInStrictLifoOrder() {
        List<String> events = new ArrayList<>();
        AsyncContextSnapshotProvider providerA = new AsyncContextSnapshotProvider() {
            @Override
            public Object capture() {
                return "A-snap";
            }

            @Override
            public void apply(Object snapshot) {
                events.add("apply:A:" + snapshot);
            }

            @Override
            public void restore(Object previousSnapshot) {
                events.add("restore:A:" + previousSnapshot);
                throw new RuntimeException("模拟扩展 A 还原异常");
            }
        };
        AsyncContextSnapshotProvider providerB = new AsyncContextSnapshotProvider() {
            @Override
            public Object capture() {
                return "B-snap";
            }

            @Override
            public void apply(Object snapshot) {
                events.add("apply:B:" + snapshot);
            }

            @Override
            public void restore(Object previousSnapshot) {
                events.add("restore:B:" + previousSnapshot + ":trace=" + MDC.get("traceId"));
            }
        };

        AsyncContext.registerSnapshotProvider(providerA);
        AsyncContext.registerSnapshotProvider(providerB);
        try {
            MDC.put("traceId", "parent-trace");
            UserContextHolder.set("parent-user");
            TenantContextHolder.setTenantId("parent-tenant");
            AsyncContext.ContextSnapshot snapshot = AsyncContext.capture();

            // 模拟工作线程原本持有的上下文现场
            MDC.put("traceId", "worker-orig-trace");
            UserContextHolder.set("worker-orig-user");
            TenantContextHolder.setTenantId("worker-orig-tenant");

            try (AsyncContext.ContextScope ignored = snapshot.openScope()) {
                assertThat(MDC.get("traceId")).isEqualTo("parent-trace");
                assertThat(UserContextHolder.get()).isEqualTo("parent-user");
                assertThat(TenantContextHolder.getTenantId()).isEqualTo("parent-tenant");
            }

            // 验证严格 LIFO 逆序：先 B 后 A，且 B 还原时仍可见 traceId；即使 A 抛错核心维度依然 100% 恢复
            assertThat(events).containsSubsequence("apply:A:A-snap", "apply:B:B-snap");
            int idxRestoreB = -1;
            int idxRestoreA = -1;
            for (int i = 0; i < events.size(); i++) {
                if (events.get(i).startsWith("restore:B:")) {
                    idxRestoreB = i;
                }
                if (events.get(i).startsWith("restore:A:")) {
                    idxRestoreA = i;
                }
            }
            assertThat(idxRestoreB).isGreaterThan(-1);
            assertThat(idxRestoreA).isGreaterThan(idxRestoreB);
            assertThat(MDC.get("traceId")).isEqualTo("worker-orig-trace");
            assertThat(UserContextHolder.get()).isEqualTo("worker-orig-user");
            assertThat(TenantContextHolder.getTenantId()).isEqualTo("worker-orig-tenant");
        } finally {
            AsyncContext.unregisterSnapshotProvider(providerA);
            AsyncContext.unregisterSnapshotProvider(providerB);
        }
    }

    @Test
    @DisplayName("UserContextHolder RunAs 身份模拟态在 AsyncContext 跨线程快照中完整透传与隔离恢复")
    void shouldPropagateRunAsIdentityViaUserSnapshot() {
        UserContextHolder.setUserProvider(new CurrentUserProvider() {
            @Override
            public String getCurrentUser() {
                return "target-user-200";
            }

            @Override
            public boolean isRunAs() {
                return true;
            }

            @Override
            public String getOriginalUser() {
                return "admin-001";
            }
        });

        assertThat(UserContextHolder.isRunAs()).isTrue();
        assertThat(UserContextHolder.getOriginalUserId()).isEqualTo("admin-001");

        AsyncContext.ContextSnapshot snapshot = AsyncContext.capture();

        // 模拟进入脱离 Web/Sa-Token 会话的后台线程
        UserContextHolder.setUserProvider(null);
        UserContextHolder.clear();
        assertThat(UserContextHolder.isRunAs()).isFalse();
        assertThat(UserContextHolder.getOriginalUserId()).isNull();

        try (AsyncContext.ContextScope ignored = AsyncContext.openScope(snapshot)) {
            assertThat(UserContextHolder.get()).isEqualTo("target-user-200");
            assertThat(UserContextHolder.isRunAs()).isTrue();
            assertThat(UserContextHolder.getOriginalUserId()).isEqualTo("admin-001");
        }

        // 退出作用域后彻底清理
        assertThat(UserContextHolder.get()).isNull();
        assertThat(UserContextHolder.isRunAs()).isFalse();
        assertThat(UserContextHolder.getOriginalUserId()).isNull();
    }

    @Test
    @DisplayName("MessageContextPropagator 全局策略开关与单次显式授权控制入站 X-Ignore-Tenant 放行")
    void shouldEnforceFailClosedAndAllowExplicitOrConfiguredOverrideForInboundIgnoreTenant() {
        Map<String, Object> headers = Map.of(
                MessageHeaderConstants.TRACE_ID, "trace-sec-01",
                MessageHeaderConstants.TENANT_ID, "tenant-a",
                MessageHeaderConstants.IGNORE_TENANT, "true"
        );

        // 1. 默认 Fail-Closed：单参 activate 忽略入站 X-Ignore-Tenant
        assertThat(MessageContextPropagator.isAllowInboundIgnoreTenant()).isFalse();
        try (MessageContextPropagator.ContextScope ignored = MessageContextPropagator.activate(headers)) {
            assertThat(TenantContextHolder.getTenantId()).isEqualTo("tenant-a");
            assertThat(TenantContextHolder.isIgnoreTenant()).isFalse();
        }

        // 2. 显式局部授权 activate(headers, true) 允许激活
        try (MessageContextPropagator.ContextScope ignored = MessageContextPropagator.activate(headers, true)) {
            assertThat(TenantContextHolder.isIgnoreTenant()).isTrue();
        }
        assertThat(TenantContextHolder.isIgnoreTenant()).isFalse();

        // 3. 全局配置开启后单参 activate 也允许激活
        MessageContextPropagator.setAllowInboundIgnoreTenant(true);
        try (MessageContextPropagator.ContextScope ignored = MessageContextPropagator.activate(headers)) {
            assertThat(TenantContextHolder.isIgnoreTenant()).isTrue();
        }
        // 显式传 false 仍可覆盖全局配置强制拒绝
        try (MessageContextPropagator.ContextScope ignored = MessageContextPropagator.activate(headers, false)) {
            assertThat(TenantContextHolder.isIgnoreTenant()).isFalse();
        }
    }
}
