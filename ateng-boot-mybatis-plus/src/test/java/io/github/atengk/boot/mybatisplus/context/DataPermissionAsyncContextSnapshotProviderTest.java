package io.github.atengk.boot.mybatisplus.context;

import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.ContextCopyingTaskDecorator;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.mybatisplus.annotation.DataScope;
import io.github.atengk.boot.mybatisplus.permission.AtengDataPermissionInnerInterceptor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DataPermissionAsyncContextSnapshotProvider 异步全链路数据权限上下文透传单元测试
 * 验证 SPI 自动发现下默认普通态、超管免检态、显式忽略态、嵌套深度、前序基准精确还原、
 * 切租户与 @DataScope 拦截器协同透传，以及池化线程异常与复用零泄漏
 *
 * @author Ateng
 * @since 2026-12-14
 */
@DisplayName("DataPermissionAsyncContextSnapshotProvider 异步数据权限上下文透传测试")
class DataPermissionAsyncContextSnapshotProviderTest {

    interface DataScopeMapper {
        @DataScope(alias = "u", deptColumn = "dept_id", userColumn = "user_id")
        void selectScoped();
    }

    static class ProbeDataPermissionInterceptor extends AtengDataPermissionInnerInterceptor {
        boolean canIgnore(MappedStatement ms) {
            return super.shouldIgnore(ms);
        }
    }

    private ExecutorService singleThreadPool;
    private ProbeDataPermissionInterceptor permissionInterceptor;
    private MappedStatement scopedStatement;

    @BeforeEach
    void setUp() throws Exception {
        clearAllContexts();
        singleThreadPool = Executors.newSingleThreadExecutor();
        // 预热单线程工作池，模拟常驻复用线程
        singleThreadPool.submit(() -> {
        }).get(5, TimeUnit.SECONDS);

        permissionInterceptor = new ProbeDataPermissionInterceptor();
        Configuration configuration = new Configuration();
        scopedStatement = new MappedStatement.Builder(
                configuration,
                DataScopeMapper.class.getName() + ".selectScoped",
                parameterObject -> null,
                SqlCommandType.SELECT
        ).build();
    }

    @AfterEach
    void tearDown() {
        clearAllContexts();
        if (singleThreadPool != null) {
            singleThreadPool.shutdownNow();
        }
    }

    private static void clearAllContexts() {
        MDC.clear();
        UserContextHolder.clear();
        TenantContextHolder.clear();
        DataPermissionContextHolder.clear();
    }

    @Test
    @DisplayName("1. 默认普通态：无状态快照在异步线程保持非忽略非超管，且工作线程异常自污染后复用零残留")
    void shouldPropagateNormalStateAndIsolateWorkerMutationOnException() throws Exception {
        AtomicReference<DataPermissionContextHolder.DataPermissionSnapshot> captured = new AtomicReference<>();

        Runnable wrappedNormal = AsyncContext.wrap(() -> {
            captured.set(DataPermissionContextHolder.capture());
            assertThat(DataPermissionContextHolder.isIgnore()).isFalse();
            assertThat(DataPermissionContextHolder.isSuperAdmin()).isFalse();
        });
        singleThreadPool.submit(wrappedNormal).get(5, TimeUnit.SECONDS);

        assertThat(captured.get()).isEqualTo(DataPermissionContextHolder.capture());
        assertThat(captured.get().getIgnoreDepth()).isZero();
        assertThat(captured.get().getSuperAdminDepth()).isZero();

        // 在异步任务中主动修改状态并抛出异常，验证 finally 自动清理现场
        Runnable mutatingFailingTask = AsyncContext.wrap((Runnable) () -> {
            DataPermissionContextHolder.setSuperAdmin(true);
            DataPermissionContextHolder.setIgnore(true);
            throw new IllegalStateException("模拟异步查询失败");
        });
        Future<?> failingFuture = singleThreadPool.submit(mutatingFailingTask);
        assertThatThrownBy(() -> failingFuture.get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(IllegalStateException.class);

        // 复用同一单线程，验证无任何残留
        DataPermissionContextHolder.DataPermissionSnapshot workerRemaining =
                singleThreadPool.submit(DataPermissionContextHolder::capture).get(5, TimeUnit.SECONDS);
        assertThat(workerRemaining.getIgnoreDepth()).isZero();
        assertThat(workerRemaining.getSuperAdminDepth()).isZero();
        assertThat(workerRemaining.isIgnore()).isFalse();
        assertThat(workerRemaining.isSuperAdmin()).isFalse();
    }

    @Test
    @DisplayName("2. 超管免检态：runAsSuperAdmin 与 setSuperAdmin(true) 经 Runnable/Callable/Supplier 透传并零泄漏清理")
    void shouldPropagateSuperAdminStateAcrossWrapVariants() throws Exception {
        AtomicReference<Boolean> runnableSuperAdmin = new AtomicReference<>();
        AtomicReference<Boolean> runnableIgnore = new AtomicReference<>();

        DataPermissionContextHolder.runAsSuperAdmin(() -> {
            Runnable wrappedRunnable = AsyncContext.wrap(() -> {
                runnableSuperAdmin.set(DataPermissionContextHolder.isSuperAdmin());
                runnableIgnore.set(DataPermissionContextHolder.isIgnore());
            });
            Callable<DataPermissionContextHolder.DataPermissionSnapshot> wrappedCallable =
                    AsyncContext.wrap(DataPermissionContextHolder::capture);
            Supplier<DataPermissionContextHolder.DataPermissionSnapshot> wrappedSupplier =
                    AsyncContext.wrapSupplier(DataPermissionContextHolder::capture);

            try {
                singleThreadPool.submit(wrappedRunnable).get(5, TimeUnit.SECONDS);
                DataPermissionContextHolder.DataPermissionSnapshot callableSnap =
                        singleThreadPool.submit(wrappedCallable).get(5, TimeUnit.SECONDS);
                DataPermissionContextHolder.DataPermissionSnapshot supplierSnap =
                        singleThreadPool.submit(wrappedSupplier::get).get(5, TimeUnit.SECONDS);

                assertThat(callableSnap.isSuperAdmin()).isTrue();
                assertThat(callableSnap.isIgnore()).isFalse();
                assertThat(supplierSnap.isSuperAdmin()).isTrue();
                assertThat(supplierSnap.isIgnore()).isFalse();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        assertThat(runnableSuperAdmin.get()).isTrue();
        assertThat(runnableIgnore.get()).isFalse();
        assertThat(DataPermissionContextHolder.isSuperAdmin()).isFalse();

        // 测试显式 setSuperAdmin(true) 透传与清理后复用零泄漏
        DataPermissionContextHolder.setSuperAdmin(true);
        try {
            Boolean workerResult = singleThreadPool.submit(
                    AsyncContext.wrap((Callable<Boolean>) DataPermissionContextHolder::isSuperAdmin)
            ).get(5, TimeUnit.SECONDS);
            assertThat(workerResult).isTrue();
        } finally {
            DataPermissionContextHolder.clear();
        }

        DataPermissionContextHolder.DataPermissionSnapshot afterCleanup = singleThreadPool.submit(
                AsyncContext.wrap((Callable<DataPermissionContextHolder.DataPermissionSnapshot>) DataPermissionContextHolder::capture)
        ).get(5, TimeUnit.SECONDS);
        assertThat(afterCleanup.isSuperAdmin()).isFalse();
        assertThat(afterCleanup.isIgnore()).isFalse();
    }

    @Test
    @DisplayName("3. 显式 ignore 态：runWithoutPermission 与 setIgnore(true) 透传至子线程且异常后无泄漏")
    void shouldPropagateIgnoreStateAndCleanUpOnFailure() throws Exception {
        DataPermissionContextHolder.runWithoutPermission(() -> {
            Callable<DataPermissionContextHolder.DataPermissionSnapshot> wrapped =
                    AsyncContext.wrap(() -> {
                        assertThat(DataPermissionContextHolder.isIgnore()).isTrue();
                        assertThat(DataPermissionContextHolder.isSuperAdmin()).isFalse();
                        return DataPermissionContextHolder.capture();
                    });
            try {
                DataPermissionContextHolder.DataPermissionSnapshot snapshot =
                        singleThreadPool.submit(wrapped).get(5, TimeUnit.SECONDS);
                assertThat(snapshot.isIgnore()).isTrue();
                assertThat(snapshot.getIgnoreDepth()).isEqualTo(1);
                assertThat(snapshot.isSuperAdmin()).isFalse();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        DataPermissionContextHolder.setIgnore(true);
        try {
            Runnable failingTask = AsyncContext.wrap((Runnable) () -> {
                assertThat(DataPermissionContextHolder.isIgnore()).isTrue();
                throw new RuntimeException("ignore 态异常");
            });
            Future<?> future = singleThreadPool.submit(failingTask);
            assertThatThrownBy(() -> future.get(5, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(RuntimeException.class);
        } finally {
            DataPermissionContextHolder.clear();
        }

        DataPermissionContextHolder.DataPermissionSnapshot workerAfterFailure =
                singleThreadPool.submit(DataPermissionContextHolder::capture).get(5, TimeUnit.SECONDS);
        assertThat(workerAfterFailure.isIgnore()).isFalse();
        assertThat(workerAfterFailure.getIgnoreDepth()).isZero();
    }

    @Test
    @DisplayName("4. 嵌套状态深度：多层嵌套跨线程精确保持深度，并在子线程再嵌套退出后维持外层深度")
    void shouldPreserveNestedDepthAcrossThreads() throws Exception {
        AtomicReference<DataPermissionContextHolder.DataPermissionSnapshot> innerSnap = new AtomicReference<>();
        AtomicReference<DataPermissionContextHolder.DataPermissionSnapshot> afterChildNested = new AtomicReference<>();

        DataPermissionContextHolder.runAsSuperAdmin(() ->
                DataPermissionContextHolder.runAsSuperAdmin(() ->
                        DataPermissionContextHolder.runWithoutPermission(() ->
                                DataPermissionContextHolder.runWithoutPermission(() -> {
                                    Runnable wrapped = AsyncContext.wrap(() -> {
                                        innerSnap.set(DataPermissionContextHolder.capture());
                                        DataPermissionContextHolder.runAsSuperAdmin(() ->
                                                DataPermissionContextHolder.runWithoutPermission(() -> {
                                                    DataPermissionContextHolder.DataPermissionSnapshot nested =
                                                            DataPermissionContextHolder.capture();
                                                    assertThat(nested.getIgnoreDepth()).isEqualTo(3);
                                                    assertThat(nested.getSuperAdminDepth()).isEqualTo(3);
                                                })
                                        );
                                        afterChildNested.set(DataPermissionContextHolder.capture());
                                    });
                                    try {
                                        singleThreadPool.submit(wrapped).get(5, TimeUnit.SECONDS);
                                    } catch (Exception e) {
                                        throw new RuntimeException(e);
                                    }
                                })
                        )
                )
        );

        assertThat(innerSnap.get().getIgnoreDepth()).isEqualTo(2);
        assertThat(innerSnap.get().getSuperAdminDepth()).isEqualTo(2);
        assertThat(afterChildNested.get().getIgnoreDepth()).isEqualTo(2);
        assertThat(afterChildNested.get().getSuperAdminDepth()).isEqualTo(2);

        DataPermissionContextHolder.DataPermissionSnapshot workerClean =
                singleThreadPool.submit(DataPermissionContextHolder::capture).get(5, TimeUnit.SECONDS);
        assertThat(workerClean.getIgnoreDepth()).isZero();
        assertThat(workerClean.getSuperAdminDepth()).isZero();
    }

    @Test
    @DisplayName("5. 前序基准精确还原：工作线程已有深度状态时运行普通态或异常重入任务，结束后精确恢复前序深度")
    void shouldRestorePreviousWorkerDepthInsteadOfClearing() throws Exception {
        // 预先捕获普通态 (0, 0) 任务与深度 (3, 0) 异常任务
        Runnable normalParentTask = AsyncContext.wrap(() -> {
            DataPermissionContextHolder.DataPermissionSnapshot snap = DataPermissionContextHolder.capture();
            assertThat(snap.getIgnoreDepth()).isZero();
            assertThat(snap.getSuperAdminDepth()).isZero();
        });

        AtomicReference<Runnable> deepIgnoreFailingRef = new AtomicReference<>();
        DataPermissionContextHolder.runWithoutPermission(() ->
                DataPermissionContextHolder.runWithoutPermission(() ->
                        DataPermissionContextHolder.runWithoutPermission(() ->
                                deepIgnoreFailingRef.set(AsyncContext.wrap((Runnable) () -> {
                                    DataPermissionContextHolder.DataPermissionSnapshot snap =
                                            DataPermissionContextHolder.capture();
                                    assertThat(snap.getIgnoreDepth()).isEqualTo(3);
                                    assertThat(snap.getSuperAdminDepth()).isZero();
                                    throw new IllegalStateException("子任务失败");
                                }))
                        )
                )
        );

        // 在工作线程内制造已有前序基准深度 (ignoreDepth=1, superAdminDepth=2)
        DataPermissionContextHolder.DataPermissionSnapshot restoredAfterAll =
                singleThreadPool.submit(() -> DataPermissionContextHolder.runWithoutPermission(() ->
                        DataPermissionContextHolder.runAsSuperAdmin(() ->
                                DataPermissionContextHolder.runAsSuperAdmin(() -> {
                                    // 执行捕获自普通态 (0, 0) 的任务
                                    normalParentTask.run();
                                    DataPermissionContextHolder.DataPermissionSnapshot afterNormal =
                                            DataPermissionContextHolder.capture();
                                    assertThat(afterNormal.getIgnoreDepth()).isEqualTo(1);
                                    assertThat(afterNormal.getSuperAdminDepth()).isEqualTo(2);

                                    // 执行捕获自 (3, 0) 且内部抛异常的任务
                                    assertThatThrownBy(() -> deepIgnoreFailingRef.get().run())
                                            .isInstanceOf(IllegalStateException.class)
                                            .hasMessage("子任务失败");

                                    return DataPermissionContextHolder.capture();
                                })
                        )
                )).get(5, TimeUnit.SECONDS);

        assertThat(restoredAfterAll.getIgnoreDepth()).isEqualTo(1);
        assertThat(restoredAfterAll.getSuperAdminDepth()).isEqualTo(2);

        // 退出池化工作线程闭包后自身同样完全清零
        DataPermissionContextHolder.DataPermissionSnapshot workerFinal =
                singleThreadPool.submit(DataPermissionContextHolder::capture).get(5, TimeUnit.SECONDS);
        assertThat(workerFinal.getIgnoreDepth()).isZero();
        assertThat(workerFinal.getSuperAdminDepth()).isZero();
    }

    @Test
    @DisplayName("6. 切租户与数据权限联合透传：协同 ContextCopyingTaskDecorator 透传至 @DataScope 拦截器并复用清理")
    void shouldPropagateCombinedTenantAndDataPermissionWithDataScopeInterceptor() throws Exception {
        ContextCopyingTaskDecorator decorator = new ContextCopyingTaskDecorator();

        record CombinedSnapshot(
                String traceId,
                String userId,
                String tenantId,
                boolean ignoreTenant,
                boolean ignorePermission,
                boolean superAdmin,
                boolean interceptorShouldIgnore
        ) {}

        // 场景 A：切租户 + 超管免检联合透传
        MDC.put("traceId", "trace-mp-super-001");
        UserContextHolder.setUserId("admin-001");
        AtomicReference<CombinedSnapshot> superAdminResult = new AtomicReference<>();

        TenantContextHolder.runWithTenant("tenant-target", () ->
                DataPermissionContextHolder.runAsSuperAdmin(() -> {
                    Runnable decorated = decorator.decorate(() -> superAdminResult.set(new CombinedSnapshot(
                            MDC.get("traceId"),
                            UserContextHolder.getUserId(),
                            TenantContextHolder.getTenantId(),
                            TenantContextHolder.isIgnoreTenant(),
                            DataPermissionContextHolder.isIgnore(),
                            DataPermissionContextHolder.isSuperAdmin(),
                            permissionInterceptor.canIgnore(scopedStatement)
                    )));
                    try {
                        singleThreadPool.submit(decorated).get(5, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                })
        );

        assertThat(superAdminResult.get()).isEqualTo(new CombinedSnapshot(
                "trace-mp-super-001",
                "admin-001",
                "tenant-target",
                false,
                false,
                true,
                true
        ));

        // 场景 B：忽略租户 + 忽略数据权限联合透传
        MDC.put("traceId", "trace-mp-ignore-002");
        UserContextHolder.setUserId("batch-job-002");
        AtomicReference<CombinedSnapshot> ignoreResult = new AtomicReference<>();

        TenantContextHolder.runWithoutTenant(() ->
                DataPermissionContextHolder.runWithoutPermission(() -> {
                    Runnable decorated = decorator.decorate(() -> ignoreResult.set(new CombinedSnapshot(
                            MDC.get("traceId"),
                            UserContextHolder.getUserId(),
                            TenantContextHolder.getTenantId(),
                            TenantContextHolder.isIgnoreTenant(),
                            DataPermissionContextHolder.isIgnore(),
                            DataPermissionContextHolder.isSuperAdmin(),
                            permissionInterceptor.canIgnore(scopedStatement)
                    )));
                    try {
                        singleThreadPool.submit(decorated).get(5, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                })
        );

        assertThat(ignoreResult.get()).isEqualTo(new CombinedSnapshot(
                "trace-mp-ignore-002",
                "batch-job-002",
                null,
                true,
                true,
                false,
                true
        ));

        // 场景 C：父线程清理后复用同一工作线程，验证四维上下文与数据权限全部归零且 @DataScope 恢复拦截
        clearAllContexts();
        CombinedSnapshot afterReuse = singleThreadPool.submit(() -> new CombinedSnapshot(
                MDC.get("traceId"),
                UserContextHolder.getExplicit(),
                TenantContextHolder.getExplicit(),
                TenantContextHolder.isIgnoreTenant(),
                DataPermissionContextHolder.isIgnore(),
                DataPermissionContextHolder.isSuperAdmin(),
                permissionInterceptor.canIgnore(scopedStatement)
        )).get(5, TimeUnit.SECONDS);

        assertThat(afterReuse).isEqualTo(new CombinedSnapshot(
                null,
                null,
                null,
                false,
                false,
                false,
                false
        ));
    }

    @Test
    @DisplayName("7. 容错防御：传入 null 或非法类型快照对象时安全清理当前线程状态不抛出异常")
    void shouldSafelyCleanUpWhenSnapshotIsNullOrInvalidType() {
        DataPermissionAsyncContextSnapshotProvider provider = new DataPermissionAsyncContextSnapshotProvider();

        DataPermissionContextHolder.setIgnore(true);
        DataPermissionContextHolder.setSuperAdmin(true);
        provider.apply(null);
        assertThat(DataPermissionContextHolder.isIgnore()).isFalse();
        assertThat(DataPermissionContextHolder.isSuperAdmin()).isFalse();

        DataPermissionContextHolder.setIgnore(true);
        DataPermissionContextHolder.setSuperAdmin(true);
        provider.apply("invalid-snapshot");
        assertThat(DataPermissionContextHolder.isIgnore()).isFalse();
        assertThat(DataPermissionContextHolder.isSuperAdmin()).isFalse();

        DataPermissionContextHolder.setIgnore(true);
        provider.restore(null);
        assertThat(DataPermissionContextHolder.isIgnore()).isFalse();

        DataPermissionContextHolder.setSuperAdmin(true);
        provider.restore(12345);
        assertThat(DataPermissionContextHolder.isSuperAdmin()).isFalse();
    }
}
