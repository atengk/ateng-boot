package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.autoconfigure.AtengRealtimeAutoConfiguration;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.satoken.model.ChallengeTokenSnapshot;
import io.github.atengk.boot.satoken.model.LoginUser;
import io.github.atengk.boot.satoken.util.ChallengeTokenHelper;
import io.github.atengk.boot.satoken.util.TempTokenHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;

import java.net.URI;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 一次性 WebSocket 握手短票据服务与鉴权提供者测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
@DisplayName("一次性 WS 握手短票据与并发单次核销测试")
class RealtimeHandshakeTicketTest {

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("自动装配无需 Sa-Token 也可就绪 RealtimeHandshakeTicketService 与 TicketAuthProvider")
    void testTicketBeansAutoConfigured() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengRealtimeAutoConfiguration.class))
                .run(context -> {
                    assertThat(context).hasSingleBean(RealtimeHandshakeTicketStore.class);
                    assertThat(context).hasSingleBean(RealtimeHandshakeTicketService.class);
                    assertThat(context).hasSingleBean(RealtimeHandshakeTicketAuthProvider.class);
                });
    }

    @Test
    @DisplayName("签发 rtkt_ 前缀短票据并发 32 线程核销，严格仅首次成功防双花")
    void testConcurrentSingleUseTicketConsumption() throws Exception {
        RealtimeProperties properties = new RealtimeProperties();
        InMemoryRealtimeHandshakeTicketStore store = new InMemoryRealtimeHandshakeTicketStore(100);
        RealtimeHandshakeTicketService ticketService = new RealtimeHandshakeTicketService(store, properties);

        RealtimeHandshakeTicket payload = RealtimeHandshakeTicket.builder()
                .userId("u-1001")
                .tenantId(200L)
                .originTenantId(1L)
                .loginType("admin")
                .deviceType("WEB")
                .authType("ws_ticket")
                .scopes(Set.of("dashboard:read"))
                .roles(Set.of("super_admin"))
                .permissions(Set.of("metrics:view"))
                .build();

        String token = ticketService.issueTicket(payload, Duration.ofSeconds(30));
        assertThat(token).startsWith("rtkt_");

        int threads = 32;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger successCount = new AtomicInteger();

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    ready.await();
                    if (ticketService.consumeTicket(token) != null) {
                        successCount.incrementAndGet();
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        ready.countDown();
        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        pool.shutdown();

        assertThat(successCount.get()).isEqualTo(1);
        assertThat(ticketService.consumeTicket(token)).isNull();
    }

    @Test
    @DisplayName("短票据绑定 endpointId 防跨端点重放，非法/过期票据显式抛出拒绝异常不穿透回落")
    void testTicketEndpointBindingAndRejection() throws Exception {
        RealtimeProperties properties = new RealtimeProperties();
        InMemoryRealtimeHandshakeTicketStore store = new InMemoryRealtimeHandshakeTicketStore(100);
        RealtimeHandshakeTicketService ticketService = new RealtimeHandshakeTicketService(store, properties);
        RealtimeHandshakeTicketAuthProvider provider = new RealtimeHandshakeTicketAuthProvider(ticketService, properties);

        // 1. supports 仅识别 rtkt_ 前缀
        assertThat(provider.supports((RealtimeHandshakeContext) null, "normal-satoken")).isFalse();
        assertThat(provider.supports((RealtimeHandshakeContext) null, "rtkt_abc")).isTrue();

        // 2. 绑定 admin 端点的票据尝试接入 screen 端点 -> 403 且禁止回落
        String ticket = ticketService.issueTicket(RealtimeHandshakeTicket.builder()
                .userId("u-bind")
                .tenantId(100L)
                .endpointId("default")
                .scopes(Set.of("ws:all"))
                .build());

        ServerHttpRequest req = mock(ServerHttpRequest.class);
        when(req.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/screen"));
        when(req.getHeaders()).thenReturn(new HttpHeaders());

        RealtimeHandshakeContext screenCtx = RealtimeHandshakeContext.ofWebSocket(
                req, "screen", "/ws/screen", Collections.emptyMap(), true, Collections.emptySet(), new java.util.HashMap<>());

        assertThatThrownBy(() -> provider.authenticate(screenCtx, ticket))
                .isInstanceOf(RealtimeAuthRejectedException.class)
                .satisfies(ex -> assertThat(((RealtimeAuthRejectedException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        // 3. 过期的票据显式拒绝 401
        String expiredTicket = ticketService.issueTicket(RealtimeHandshakeTicket.builder()
                .userId("u-exp")
                .build(), Duration.ofMillis(20));
        Thread.sleep(60);
        RealtimeHandshakeContext defaultCtx = RealtimeHandshakeContext.ofWebSocket(
                req, "default", "/ws/realtime", Collections.emptyMap(), false, Collections.emptySet(), new java.util.HashMap<>());

        assertThatThrownBy(() -> provider.authenticate(defaultCtx, expiredTicket))
                .isInstanceOf(RealtimeAuthRejectedException.class)
                .satisfies(ex -> assertThat(((RealtimeAuthRejectedException) ex).getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));
    }

    @Test
    @DisplayName("本地有界票据池超过 maxEntries 时安全淘汰最旧条目不 OOM")
    void testInMemoryStoreBoundedEviction() {
        InMemoryRealtimeHandshakeTicketStore store = new InMemoryRealtimeHandshakeTicketStore(3);
        store.save("t1", RealtimeHandshakeTicket.builder().userId("u1").build(), Duration.ofSeconds(30));
        store.save("t2", RealtimeHandshakeTicket.builder().userId("u2").build(), Duration.ofSeconds(30));
        store.save("t3", RealtimeHandshakeTicket.builder().userId("u3").build(), Duration.ofSeconds(30));
        store.save("t4", RealtimeHandshakeTicket.builder().userId("u4").build(), Duration.ofSeconds(30));

        assertThat(store.size()).isLessThanOrEqualTo(3);
        assertThat(store.consume("t4")).isNotNull();
    }

    @Test
    @DisplayName("支持基于 Sa-Token TempToken 与 ChallengeToken 兑换一次性 rtkt_ 握手短票据")
    void testIssueFromTempTokenAndChallengeToken() {
        RealtimeProperties props = new RealtimeProperties();
        RealtimeHandshakeTicketService service = new RealtimeHandshakeTicketService(
                new InMemoryRealtimeHandshakeTicketStore(), props);

        LoginUser tempUser = new LoginUser();
        tempUser.setUserId("u-temp");
        tempUser.setTenantId("88");
        tempUser.setRoles(Collections.singleton("operator"));
        tempUser.setPermissions(Collections.singleton("screen:view"));

        try (MockedStatic<TempTokenHelper> tempMock = Mockito.mockStatic(TempTokenHelper.class)) {
            tempMock.when(() -> TempTokenHelper.consumeTempToken("tmp_123"))
                    .thenReturn(JsonUtil.toJsonString(tempUser));

            String rtktFromTemp = service.issueFromTempToken(
                    "tmp_123", "screen", Set.of("screen:view"), Duration.ofSeconds(20));
            assertThat(rtktFromTemp).startsWith("rtkt_");
            RealtimeHandshakeTicket consumed = service.consumeTicket(rtktFromTemp);
            assertThat(consumed).isNotNull();
            assertThat(consumed.getUserId()).isEqualTo("u-temp");
            assertThat(consumed.getTenantId()).isEqualTo(88L);
            assertThat(consumed.getAuthType()).isEqualTo("temp_token");
            assertThat(consumed.getEndpointId()).isEqualTo("screen");
            assertThat(consumed.getScopes()).containsExactly("screen:view");
            assertThat(consumed.getRoles()).containsExactly("operator");
        }

        ChallengeTokenHelper challengeHelper = mock(ChallengeTokenHelper.class);
        when(challengeHelper.consumeSnapshotIfValid("chg_456", String.class))
                .thenReturn(new ChallengeTokenSnapshot<>(
                        "u-challenge", Collections.singletonMap("scene", "ws"), 3, 0, 3, 60L));

        String rtktFromChallenge = service.issueFromChallengeToken(
                challengeHelper, "chg_456", null, Set.of("chat:read"), null);
        assertThat(rtktFromChallenge).startsWith("rtkt_");
        RealtimeHandshakeTicket consumedChallenge = service.consumeTicket(rtktFromChallenge);
        assertThat(consumedChallenge).isNotNull();
        assertThat(consumedChallenge.getUserId()).isEqualTo("u-challenge");
        assertThat(consumedChallenge.getAuthType()).isEqualTo("challenge_ticket");
        assertThat(consumedChallenge.getScopes()).containsExactly("chat:read");
        assertThat(consumedChallenge.getExtraAttributes()).containsEntry("scene", "ws");
    }
}
