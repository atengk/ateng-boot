package io.github.atengk.boot.core.diagnostic;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.PriorityOrdered;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 慢 Spring Bean 初始化耗时诊断后处理器
 * 统计容器启动就绪期间所有 Bean 的初始化耗时，对于超过配置门限的慢 Bean 输出警告并收录有界清单；
 * 监听 {@link ApplicationReadyEvent} 在应用启动完成后自动停止采集，避免运行期原型 Bean 引发内存泄漏
 *
 * @author Ateng
 * @since 2026-10-30
 */
public class SlowBeanDiagnosticPostProcessor
        implements BeanPostProcessor, PriorityOrdered, DisposableBean, ApplicationListener<ApplicationReadyEvent> {

    private static final Logger log = LoggerFactory.getLogger(SlowBeanDiagnosticPostProcessor.class);
    private static final int MAX_RECORDED_BEANS = 256;

    private static final List<SlowBeanInfo> SLOW_BEANS = new CopyOnWriteArrayList<>();

    private final List<SlowBeanInfo> instanceSlowBeans = new CopyOnWriteArrayList<>();
    private final ThreadLocal<Deque<BeanInitEntry>> initStack = new ThreadLocal<>();
    private final long thresholdNanos;
    private final long thresholdMillisDisplay;
    private volatile boolean startupCompleted;

    public SlowBeanDiagnosticPostProcessor() {
        this(Duration.ofMillis(500));
    }

    public SlowBeanDiagnosticPostProcessor(Duration threshold) {
        if (threshold != null && !threshold.isNegative() && !threshold.isZero()) {
            this.thresholdNanos = threshold.toNanos();
            this.thresholdMillisDisplay = threshold.toMillis();
        } else {
            this.thresholdNanos = 0L;
            this.thresholdMillisDisplay = 0L;
        }
    }

    /**
     * 获取当前 JVM 容器记录的所有慢 Bean 初始化清单快照
     *
     * @return 慢 Bean 信息不可变列表
     */
    public static List<SlowBeanInfo> getSlowBeans() {
        return Collections.unmodifiableList(SLOW_BEANS);
    }

    /**
     * 获取当前实例记录的慢 Bean 初始化清单快照
     *
     * @return 慢 Bean 信息不可变列表
     */
    public List<SlowBeanInfo> getRecordedSlowBeans() {
        return Collections.unmodifiableList(instanceSlowBeans);
    }

    /**
     * 清理静态慢 Bean 清单（主要用于测试隔离与容器关闭）
     */
    public static void clearSlowBeans() {
        SLOW_BEANS.clear();
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        this.startupCompleted = true;
        this.initStack.remove();
    }

    @Override
    public void destroy() {
        this.startupCompleted = true;
        SLOW_BEANS.removeAll(instanceSlowBeans);
        instanceSlowBeans.clear();
        initStack.remove();
    }

    @Override
    public int getOrder() {
        return PriorityOrdered.HIGHEST_PRECEDENCE + 10;
    }

    @Override
    public Object postProcessBeforeInitialization(Object bean, String beanName) throws BeansException {
        if (thresholdNanos > 0 && !startupCompleted && beanName != null) {
            Deque<BeanInitEntry> stack = initStack.get();
            if (stack == null) {
                stack = new ArrayDeque<>(8);
                initStack.set(stack);
            }
            if (stack.size() < 256) {
                stack.push(new BeanInitEntry(beanName, System.nanoTime()));
            }
        }
        return bean;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (thresholdNanos > 0 && !startupCompleted && beanName != null) {
            Deque<BeanInitEntry> stack = initStack.get();
            if (stack == null || stack.isEmpty()) {
                return bean;
            }
            BeanInitEntry matched = popMatchingEntry(stack, beanName);
            if (stack.isEmpty()) {
                initStack.remove();
            }
            if (matched != null) {
                long elapsedNanos = Math.max(0L, System.nanoTime() - matched.startNano());
                if (elapsedNanos >= thresholdNanos) {
                    long costMs = elapsedNanos / 1_000_000L;
                    String className = bean != null ? bean.getClass().getName() : "unknown";
                    SlowBeanInfo info = new SlowBeanInfo(beanName, className, costMs);
                    if (instanceSlowBeans.size() < MAX_RECORDED_BEANS) {
                        instanceSlowBeans.add(info);
                    }
                    if (SLOW_BEANS.size() < MAX_RECORDED_BEANS) {
                        SLOW_BEANS.add(info);
                    }
                    log.warn("[SLOW-BEAN] Spring Bean [{}] 初始化耗时 {} ms (阈值: {} ms)",
                            beanName, costMs, thresholdMillisDisplay);
                }
            }
        }
        return bean;
    }

    private static BeanInitEntry popMatchingEntry(Deque<BeanInitEntry> stack, String beanName) {
        BeanInitEntry top = stack.peek();
        if (top != null && beanName.equals(top.beanName())) {
            return stack.pop();
        }
        // 若此前某个嵌套 Bean 在初始化期抛异常中断导致栈顶残留，扫描并清理直到命中当前 Bean
        var iterator = stack.iterator();
        while (iterator.hasNext()) {
            BeanInitEntry entry = iterator.next();
            if (beanName.equals(entry.beanName())) {
                while (!stack.isEmpty()) {
                    BeanInitEntry popped = stack.pop();
                    if (popped == entry) {
                        return popped;
                    }
                }
                return entry;
            }
        }
        return null;
    }

    private record BeanInitEntry(String beanName, long startNano) {
    }

    /**
     * 慢 Bean 诊断快照载荷
     *
     * @param beanName      Bean 名称
     * @param beanClassName Bean 实现类完整类名
     * @param costMillis    初始化耗时（毫秒）
     */
    public record SlowBeanInfo(String beanName, String beanClassName, long costMillis) {
    }
}
