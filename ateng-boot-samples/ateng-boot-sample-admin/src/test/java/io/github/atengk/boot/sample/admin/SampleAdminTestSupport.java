package io.github.atengk.boot.sample.admin;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import com.sun.net.httpserver.HttpServer;
import de.codecentric.boot.admin.server.domain.entities.Instance;
import de.codecentric.boot.admin.server.domain.entities.InstanceRepository;
import de.codecentric.boot.admin.server.domain.values.InstanceId;
import io.github.atengk.boot.admin.eventstore.AtengInMemoryEventStore;
import io.github.atengk.boot.admin.notifier.AtengAdminNotificationNotifier;
import io.github.atengk.boot.admin.properties.AtengAdminServerProperties;
import io.github.atengk.boot.sample.admin.config.RecordingNotificationTemplate;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Sample 沙箱测试共享环境清理与宿主中立桩辅助工具
 * 在用例结束后注销/清理演练实例、重置通知器内存状态并恢复默认配置基线，同时提供无 8080 端口耦合的本地探针桩
 *
 * @author Ateng
 * @since 2026-11-12
 */
final class SampleAdminTestSupport {

    private SampleAdminTestSupport() {
    }

    static int allocateUnusedLoopbackPort() {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        } catch (IOException ex) {
            throw new IllegalStateException("无法分配可用的本地临时环回端口", ex);
        }
    }

    static String localBaseUrl(int port) {
        return "http://127.0.0.1:" + port + "/";
    }

    static String localHealthUrl(int port) {
        return "http://127.0.0.1:" + port + "/actuator/health";
    }

    static String localManagementUrl(int port) {
        return "http://127.0.0.1:" + port + "/actuator";
    }

    static LocalHealthStub startHealthyHealthStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            LocalHealthStub stub = new LocalHealthStub(server);
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                if (path != null && path.endsWith("/actuator/health")) {
                    stub.recordHealthProbe(path);
                    byte[] body = "{\"status\":\"UP\"}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                } else {
                    exchange.sendResponseHeaders(404, -1);
                }
                exchange.close();
            });
            server.start();
            return stub;
        } catch (IOException ex) {
            throw new IllegalStateException("无法启动本地健康探针 HTTP 桩服务", ex);
        }
    }

    /**
     * 保存实例并等待 SnapshottingInstanceRepository 快照视图追平至最新版本号。
     * <p>
     * SBA 的 InstanceEventPublisher 基于 Reactor FluxPublish 多播事件流，当后台 StatusUpdater/EndpointDetector
     * 线程正持有 drain 循环时，主线程 save() 发布的事件可能仅入队而尚未同步刷新到 snapshots 映射表；
     * 立即执行 repository.find() 或 notifier.notify() 会读到空快照并静默跳过通知。
     */
    static Instance saveAndAwaitSnapshot(InstanceRepository instanceRepository, Instance instance) {
        Instance saved = instanceRepository.save(instance).block();
        long expectedVersion = saved != null ? saved.getVersion() : instance.getVersion();
        return awaitRegisteredSnapshot(instanceRepository, instance.getId(), expectedVersion);
    }

    static Instance awaitRegisteredSnapshot(InstanceRepository instanceRepository,
                                            InstanceId instanceId,
                                            long minVersion) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        Instance latest = null;
        while (System.nanoTime() < deadline) {
            latest = instanceRepository.find(instanceId).block();
            if (latest != null && latest.isRegistered() && latest.getVersion() >= minVersion) {
                return latest;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return latest != null ? latest : instanceRepository.find(instanceId).block();
    }

    /**
     * 等待 SnapshottingInstanceRepository 快照视图收敛至已注销状态（!isRegistered）。
     * <p>
     * 必须在驱逐 EventStore 历史前确保快照已完成注销状态收敛，否则相同 InstanceId 再次注册时
     * SBA 会基于残留 registered=true 快照仅追加 InstanceRegistrationUpdatedEvent，一旦触发乐观锁重放
     * 就会从 Instance.create() 还原出 registered=false 的损坏快照。
     */
    static Instance awaitDeregisteredSnapshot(InstanceRepository instanceRepository,
                                              InstanceId instanceId) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        Instance latest = null;
        while (System.nanoTime() < deadline) {
            latest = instanceRepository.find(instanceId).block();
            if (latest == null || !latest.isRegistered()) {
                return latest;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return latest != null ? latest : instanceRepository.find(instanceId).block();
    }

    static void resetSandboxState(InstanceRepository instanceRepository,
                                  AtengAdminNotificationNotifier notificationNotifier,
                                  AtengAdminServerProperties properties,
                                  RecordingNotificationTemplate recordingNotificationTemplate) {
        resetSandboxState(instanceRepository, null, notificationNotifier, properties, recordingNotificationTemplate);
    }

    static void resetSandboxState(InstanceRepository instanceRepository,
                                  AtengInMemoryEventStore eventStore,
                                  AtengAdminNotificationNotifier notificationNotifier,
                                  AtengAdminServerProperties properties,
                                  RecordingNotificationTemplate recordingNotificationTemplate) {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        ch.qos.logback.classic.Logger logger = context.getLogger("io.github.atengk.boot.sample.admin");
        if (logger != null) {
            logger.setLevel(Level.INFO);
        }
        // 先暂停通知器再执行注销清理，避免清理期 InstanceDeregisteredEvent 污染 60s 发版静默窗
        if (notificationNotifier != null) {
            notificationNotifier.stop();
        }
        List<Instance> instances = instanceRepository.findAll().collectList().block();
        if (instances != null) {
            for (Instance instance : instances) {
                if (instance.isRegistered()) {
                    instanceRepository.computeIfPresent(
                            instance.getId(),
                            (id, curr) -> curr.isRegistered() ? Mono.just(curr.deregister()) : Mono.empty()
                    ).block();
                    awaitDeregisteredSnapshot(instanceRepository, instance.getId());
                }
                if (eventStore != null) {
                    eventStore.evict(instance.getId());
                }
                if (notificationNotifier != null) {
                    notificationNotifier.purgeInstanceState(instance.getId());
                }
            }
        }
        // 再次 stop + start 清空潜在并发事件残留并恢复调度器可用状态
        if (notificationNotifier != null) {
            notificationNotifier.stop();
            notificationNotifier.start();
        }
        if (recordingNotificationTemplate != null) {
            recordingNotificationTemplate.clear();
        }
        if (properties != null) {
            properties.setEnableWriteOperations(true);
            properties.setAllowLocalInstances(true);
            properties.setDebounceDuration(Duration.ofSeconds(30));
            if (properties.getCleanup() != null) {
                properties.getCleanup().setZombieThreshold(Duration.ofHours(24));
            }
            if (properties.getAlert() != null) {
                properties.getAlert().getIncludedServices().clear();
                properties.getAlert().setExcludedServices(new ArrayList<>(List.of("silent-*")));
                properties.getAlert().setNotifyStatuses(new ArrayList<>(List.of("DOWN", "OFFLINE")));
                properties.getAlert().setDeregistrationSilenceDuration(Duration.ofSeconds(60));
                properties.getAlert().setConsoleBaseUrl(null);
                properties.getAlert().getReminder().setEnabled(false);
                properties.getAlert().getReminder().setInterval(Duration.ofMinutes(15));
                properties.getAlert().getReminder().setMaxCount(3);
                properties.getAlert().getStormAggregation().setEnabled(false);
                properties.getAlert().getStormAggregation().setWindow(Duration.ofSeconds(10));
                properties.getAlert().getStormAggregation().setThreshold(5);
                properties.getAlert().getRoutes().clear();
            }
        }
    }

    static final class LocalHealthStub implements AutoCloseable {

        private final HttpServer server;
        private final int port;
        private final Map<String, CountDownLatch> probeLatches = new ConcurrentHashMap<>();

        private LocalHealthStub(HttpServer server) {
            this.server = server;
            this.port = server.getAddress().getPort();
        }

        int port() {
            return port;
        }

        String baseUrl() {
            return localBaseUrl(port);
        }

        String baseUrl(String tag) {
            return "http://127.0.0.1:" + port + "/" + tag + "/";
        }

        String managementUrl() {
            return localManagementUrl(port);
        }

        String managementUrl(String tag) {
            return "http://127.0.0.1:" + port + "/" + tag + "/actuator";
        }

        String healthUrl() {
            return localHealthUrl(port);
        }

        String healthUrl(String tag) {
            return "http://127.0.0.1:" + port + "/" + tag + "/actuator/health";
        }

        void prepareProbeLatch(String tag) {
            probeLatches.put("/" + tag + "/actuator/health", new CountDownLatch(1));
        }

        boolean awaitProbe(String tag, Duration timeout) {
            CountDownLatch latch = probeLatches.get("/" + tag + "/actuator/health");
            if (latch == null) {
                return false;
            }
            try {
                return latch.await(Math.max(1L, timeout.toMillis()), TimeUnit.MILLISECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        private void recordHealthProbe(String path) {
            CountDownLatch latch = probeLatches.get(path);
            if (latch != null) {
                latch.countDown();
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
