package io.github.atengk.boot.satoken.util;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.json.SaJsonTemplate;
import cn.dev33.satoken.json.SaJsonTemplateForJackson;
import cn.dev33.satoken.serializer.SaSerializerTemplate;
import cn.dev33.satoken.temp.SaTempUtil;
import io.github.atengk.boot.core.concurrent.NamedThreadFactory;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.satoken.dao.SaTokenRedisDao;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TempTokenHelper 临时业务令牌门面单元测试
 * 验证字符串与强类型 POJO 临时令牌的签发、解析、TTL 查询、阅后即焚吊销及参数快速失败防卫
 *
 * @author Ateng
 * @since 2026-11-13
 */
@DisplayName("TempTokenHelper 临时业务令牌门面单元测试")
class TempTokenHelperTest {

    private final List<String> createdTokens = new ArrayList<>();
    private SaTokenDao originalDao;
    private SaJsonTemplate originalJsonTemplate;
    private SaSerializerTemplate originalSerializerTemplate;

    @BeforeEach
    void setUp() {
        originalDao = SaManager.getSaTokenDao();
        originalJsonTemplate = SaManager.getSaJsonTemplate();
        originalSerializerTemplate = SaManager.getSaSerializerTemplate();
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    static class FileDownloadTicket {
        private String fileId;
        private String requesterId;
        private String fileName;
    }

    @AfterEach
    void tearDown() {
        for (String token : createdTokens) {
            try {
                SaTempUtil.deleteToken(token);
            } catch (Exception ignored) {
            }
        }
        createdTokens.clear();
        TempTokenHelper.resetRedisConsumeAdapter();
        if (originalDao != null) {
            SaManager.setSaTokenDao(originalDao);
        }
        if (originalJsonTemplate != null) {
            SaManager.setSaJsonTemplate(originalJsonTemplate);
        }
        if (originalSerializerTemplate != null) {
            SaManager.setSaSerializerTemplate(originalSerializerTemplate);
        }
    }

    @Test
    @DisplayName("1. 字符串载荷签发、解析、TTL 探测与阅后即焚吊销闭环")
    void testStringPayloadLifecycleAndLoginHelperDelegation() {
        String downloadResource = "archive-invoice-" + UUID.randomUUID();
        String token = TempTokenHelper.createTempToken(downloadResource, Duration.ofMinutes(5));
        createdTokens.add(token);

        assertThat(token).isNotBlank();
        assertThat(TempTokenHelper.parseTempToken(token)).isEqualTo(downloadResource);
        assertThat(LoginHelper.parseTempToken(token, String.class)).isEqualTo(downloadResource);

        long ttl = TempTokenHelper.getTempTokenTimeout(token);
        assertThat(ttl).isGreaterThan(0L).isLessThanOrEqualTo(300L);
        assertThat(LoginHelper.getTempTokenTimeout(token)).isGreaterThan(0L);

        // 主动销毁后即刻失效，实现一次性消费闭环
        TempTokenHelper.deleteTempToken(token);
        assertThat(TempTokenHelper.parseTempToken(token)).isNull();
        assertThat(TempTokenHelper.parseTempToken(token, String.class)).isNull();
        assertThat(TempTokenHelper.getTempTokenTimeout(token)).isLessThanOrEqualTo(0L);
    }

    @Test
    @DisplayName("2. 强类型 POJO 载荷序列化存储零 @class 污染并无损还原对象")
    void testPojoPayloadZeroAtClassSerializationAndTypedParse() {
        FileDownloadTicket ticket = new FileDownloadTicket("FILE-9001", "user-10086", "年度审计报告.pdf");
        String token = LoginHelper.createTempToken(ticket, Duration.ofSeconds(180));
        createdTokens.add(token);
        assertThat(token).isNotBlank();

        // 验证底层存储的纯净 JSON 不包含 @class 类型标记
        Object rawStored = SaTempUtil.parseToken(token);
        assertThat(rawStored).isInstanceOf(String.class);
        assertThat((String) rawStored)
                .contains("\"fileId\":\"FILE-9001\"")
                .doesNotContain("@class");

        FileDownloadTicket parsed = TempTokenHelper.parseTempToken(token, FileDownloadTicket.class);
        assertThat(parsed).isNotNull();
        assertThat(parsed.getFileId()).isEqualTo("FILE-9001");
        assertThat(parsed.getRequesterId()).isEqualTo("user-10086");
        assertThat(parsed.getFileName()).isEqualTo("年度审计报告.pdf");

        LoginHelper.deleteTempToken(token);
        assertThat(LoginHelper.parseTempToken(token, FileDownloadTicket.class)).isNull();
    }

    @Test
    @DisplayName("3. 不存在或失效的临时令牌解析安全返回 null 且格式损坏载荷保留 cause")
    void testUnknownAndMalformedPayloadBehavior() {
        String missingToken = "nonexistent-temp-token-" + UUID.randomUUID();
        assertThat(TempTokenHelper.parseTempToken(missingToken)).isNull();
        assertThat(TempTokenHelper.parseTempToken(missingToken, FileDownloadTicket.class)).isNull();
        assertThat(TempTokenHelper.getTempTokenTimeout(missingToken)).isLessThanOrEqualTo(0L);

        // 字符串非 JSON 内容尝试反序列化为 POJO 时转译为 BusinessException 并保留原始 cause
        String plainToken = TempTokenHelper.createTempToken("not-a-json-payload", Duration.ofSeconds(60));
        createdTokens.add(plainToken);
        try {
            assertThatThrownBy(() -> TempTokenHelper.parseTempToken(plainToken, FileDownloadTicket.class))
                    .isInstanceOf(BusinessException.class)
                    .hasCauseInstanceOf(IllegalArgumentException.class);
        } finally {
            TempTokenHelper.deleteTempToken(plainToken);
        }
    }

    @Test
    @DisplayName("4. 前置卫语句快速失败：空载荷、空白令牌、空类型与非正数 Duration")
    void testFailFastValidationGuards() {
        assertThatThrownBy(() -> TempTokenHelper.createTempToken(null, Duration.ofSeconds(60)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TempTokenHelper.createTempToken("   ", Duration.ofSeconds(60)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TempTokenHelper.createTempToken("payload", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TempTokenHelper.createTempToken("payload", Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TempTokenHelper.createTempToken("payload", Duration.ofSeconds(-5)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TempTokenHelper.createTempToken("payload", Duration.ofMillis(500)))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> TempTokenHelper.parseTempToken(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TempTokenHelper.parseTempToken("  "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TempTokenHelper.parseTempToken(null, FileDownloadTicket.class))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TempTokenHelper.parseTempToken("valid-token", (Class<?>) null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TempTokenHelper.parseTempToken("valid-token", (com.fasterxml.jackson.core.type.TypeReference<?>) null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TempTokenHelper.getTempTokenTimeout(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TempTokenHelper.getTempTokenTimeout(" "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TempTokenHelper.deleteTempToken(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TempTokenHelper.deleteTempToken("  "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TempTokenHelper.consumeTempToken(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TempTokenHelper.consumeTempToken("  "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("5. 单次原子消费：首次消费返回载荷并销毁，二次消费返回 null 且空类型校验不误删令牌")
    void testAtomicConsumeSingleThreadAndValidationGuard() {
        String strToken = TempTokenHelper.createTempToken("once-secret-payload", Duration.ofMinutes(5));
        createdTokens.add(strToken);

        // 入参 clazz 为 null 时先 Fail-Fast，不得误销毁有效令牌
        assertThatThrownBy(() -> TempTokenHelper.consumeTempToken(strToken, (Class<?>) null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TempTokenHelper.consumeTempToken(strToken, (com.fasterxml.jackson.core.type.TypeReference<?>) null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(TempTokenHelper.parseTempToken(strToken)).isEqualTo("once-secret-payload");

        assertThat(TempTokenHelper.consumeTempToken(strToken)).isEqualTo("once-secret-payload");
        assertThat(TempTokenHelper.consumeTempToken(strToken)).isNull();
        assertThat(TempTokenHelper.parseTempToken(strToken)).isNull();

        FileDownloadTicket ticket = new FileDownloadTicket("FILE-77", "user-77", "合同.pdf");
        String pojoToken = LoginHelper.createTempToken(ticket, Duration.ofMinutes(5));
        createdTokens.add(pojoToken);

        FileDownloadTicket consumed = LoginHelper.consumeTempToken(pojoToken, FileDownloadTicket.class);
        assertThat(consumed).isNotNull();
        assertThat(consumed.getFileId()).isEqualTo("FILE-77");
        assertThat(LoginHelper.consumeTempToken(pojoToken, FileDownloadTicket.class)).isNull();
    }

    @Test
    @DisplayName("6. 100 线程并发争抢消费同一个临时令牌：严格仅 1 次成功、其余 99 次返回 null")
    void testConcurrentConsumeOnlySucceedsOnce() throws Exception {
        FileDownloadTicket ticket = new FileDownloadTicket("FILE-RACE", "user-race", "竞态测试.pdf");
        String token = TempTokenHelper.createTempToken(ticket, Duration.ofMinutes(5));
        createdTokens.add(token);

        int threads = 100;
        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger nullCount = new AtomicInteger();
        runConcurrentRace(threads, () -> {
            FileDownloadTicket result = TempTokenHelper.consumeTempToken(token, FileDownloadTicket.class);
            if (result != null) {
                assertThat(result.getFileId()).isEqualTo("FILE-RACE");
                successCount.incrementAndGet();
            } else {
                nullCount.incrementAndGet();
            }
        });

        assertThat(successCount.get()).isEqualTo(1);
        assertThat(nullCount.get()).isEqualTo(99);
        assertThat(TempTokenHelper.parseTempToken(token)).isNull();
    }

    @Test
    @DisplayName("7. Redis Lua 模式：SaTokenRedisDao 下 100 线程并发消费经 Lua GET+DEL 仅 1 次成功")
    void testRedisLuaConcurrentConsume() throws Exception {
        Map<String, String> redisKv = new ConcurrentHashMap<>();
        StringRedisTemplate stubRedis = new InMemoryLuaTempTokenRedisTemplate(redisKv);
        SaManager.setSaJsonTemplate(new SaJsonTemplateForJackson());
        SaManager.setSaTokenDao(new SaTokenRedisDao(stubRedis));

        FileDownloadTicket ticket = new FileDownloadTicket("FILE-LUA-01", "user-lua", "分布式票据.pdf");
        String token = TempTokenHelper.createTempToken(ticket, Duration.ofMinutes(5));
        createdTokens.add(token);

        int threads = 100;
        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger nullCount = new AtomicInteger();
        runConcurrentRace(threads, () -> {
            FileDownloadTicket result = TempTokenHelper.consumeTempToken(token, FileDownloadTicket.class);
            if (result != null) {
                assertThat(result.getFileId()).isEqualTo("FILE-LUA-01");
                assertThat(result.getRequesterId()).isEqualTo("user-lua");
                successCount.incrementAndGet();
            } else {
                nullCount.incrementAndGet();
            }
        });

        assertThat(successCount.get()).isEqualTo(1);
        assertThat(nullCount.get()).isEqualTo(99);
        assertThat(redisKv).isEmpty();
    }

    @Test
    @DisplayName("8. 复杂泛型 TypeReference 解析消费与 1.46.0 反向索引反查")
    void testTypeReferenceAndReverseIndex() {
        List<FileDownloadTicket> batch = List.of(
                new FileDownloadTicket("F-1", "u-1", "a.pdf"),
                new FileDownloadTicket("F-2", "u-1", "b.pdf")
        );
        String token = LoginHelper.createTempToken(batch, Duration.ofMinutes(5));
        createdTokens.add(token);

        var typeRef = new com.fasterxml.jackson.core.type.TypeReference<List<FileDownloadTicket>>() {
        };
        List<FileDownloadTicket> parsed = LoginHelper.parseTempToken(token, typeRef);
        assertThat(parsed).hasSize(2);
        assertThat(parsed.get(0).getFileId()).isEqualTo("F-1");

        List<FileDownloadTicket> consumed = LoginHelper.consumeTempToken(token, typeRef);
        assertThat(consumed).hasSize(2);
        assertThat(LoginHelper.consumeTempToken(token, typeRef)).isNull();

        // 1.46.0 反向索引
        String indexedPayload = "reverse-index-owner-" + UUID.randomUUID();
        String t1 = LoginHelper.createTempToken(indexedPayload, Duration.ofMinutes(5), true);
        String t2 = LoginHelper.createTempToken(indexedPayload, Duration.ofMinutes(5), true);
        createdTokens.add(t1);
        createdTokens.add(t2);
        assertThat(LoginHelper.getTempTokenList(indexedPayload)).contains(t1, t2);
        LoginHelper.deleteTempToken(t1);
        assertThat(LoginHelper.getTempTokenList(indexedPayload)).doesNotContain(t1).contains(t2);
    }

    private static void runConcurrentRace(int threads, Runnable task) throws Exception {
        ExecutorService executor = new ThreadPoolExecutor(
                threads, threads, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), new NamedThreadFactory("temp-token-race-"));
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>(threads);
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(ex);
                    }
                    task.run();
                }));
            }
            ready.await(10, TimeUnit.SECONDS);
            start.countDown();
            for (Future<?> future : futures) {
                future.get(15, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private static final class InMemoryLuaTempTokenRedisTemplate extends StringRedisTemplate {
        private final Map<String, String> kv;
        private final ValueOperations<String, String> ops;

        private InMemoryLuaTempTokenRedisTemplate(Map<String, String> kv) {
            this.kv = kv;
            this.ops = (ValueOperations<String, String>) java.lang.reflect.Proxy.newProxyInstance(
                    ValueOperations.class.getClassLoader(),
                    new Class<?>[]{ValueOperations.class},
                    (proxy, method, args) -> {
                        if ("get".equals(method.getName())) {
                            return kv.get(String.valueOf(args[0]));
                        }
                        if ("set".equals(method.getName())) {
                            kv.put(String.valueOf(args[0]), String.valueOf(args[1]));
                            return null;
                        }
                        return null;
                    });
        }

        @Override
        public ValueOperations<String, String> opsForValue() {
            return ops;
        }

        @Override
        public Boolean delete(String key) {
            return kv.remove(key) != null;
        }

        @Override
        public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            assertThat(script.getScriptAsString()).contains("GET").contains("DEL");
            String removed = kv.remove(keys.get(0));
            return removed == null ? null : script.getResultType().cast(removed);
        }
    }
}
