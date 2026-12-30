package io.github.atengk.boot.core.util;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Spring 容器与上下文全局静态门面
 * 支持在非受管 Bean、静态工具类或跨线程闭包中安全获取 Spring Bean、环境变量与发布事件；
 * 实现 {@link DisposableBean} 仅在容器销毁时精准清理自身绑定的上下文引用，避免多上下文场景误清
 *
 * @author Ateng
 * @since 2026-10-17
 */
public class SpringUtil implements ApplicationContextAware, BeanFactoryPostProcessor, DisposableBean {

    private static volatile ApplicationContext applicationContext;
    private static volatile ConfigurableListableBeanFactory beanFactory;

    private volatile ApplicationContext ownContext;
    private volatile ConfigurableListableBeanFactory ownBeanFactory;

    @Override
    public void setApplicationContext(ApplicationContext context) throws BeansException {
        this.ownContext = context;
        SpringUtil.applicationContext = context;
        if (context instanceof ConfigurableApplicationContext configurable) {
            ConfigurableListableBeanFactory factory = configurable.getBeanFactory();
            this.ownBeanFactory = factory;
            SpringUtil.beanFactory = factory;
        }
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory factory) throws BeansException {
        this.ownBeanFactory = factory;
        SpringUtil.beanFactory = factory;
    }

    @Override
    public void destroy() {
        if (this.ownContext != null && SpringUtil.applicationContext == this.ownContext) {
            SpringUtil.applicationContext = null;
        }
        if (this.ownBeanFactory != null && SpringUtil.beanFactory == this.ownBeanFactory) {
            SpringUtil.beanFactory = null;
        }
        this.ownContext = null;
        this.ownBeanFactory = null;
    }

    /**
     * 手动静态注入 ApplicationContext（便于非 SpringBoot 环境、轻量单测或独立上下文场景绑定，并同步关联 BeanFactory）
     *
     * @param context Spring 上下文对象
     */
    public static void setContext(ApplicationContext context) {
        SpringUtil.applicationContext = context;
        if (context instanceof ConfigurableApplicationContext configurable) {
            SpringUtil.beanFactory = configurable.getBeanFactory();
        } else if (context == null) {
            SpringUtil.beanFactory = null;
        }
    }

    /**
     * 清理持有的静态引用，防止测试或容器销毁后内存泄漏
     */
    public static void clear() {
        SpringUtil.applicationContext = null;
        SpringUtil.beanFactory = null;
    }

    /**
     * 检查 Spring 容器是否已初始化且处于活跃状态
     *
     * @return 若容器已注入且活跃则返回 true，否则返回 false
     */
    public static boolean isInitialized() {
        ApplicationContext ctx = applicationContext;
        if (ctx == null) {
            return false;
        }
        if (ctx instanceof ConfigurableApplicationContext configurable) {
            return configurable.isActive();
        }
        return true;
    }

    /**
     * 获取 ApplicationContext 上下文实例
     *
     * @return ApplicationContext
     * @throws IllegalStateException 若容器尚未初始化或未注入
     */
    public static ApplicationContext getApplicationContext() {
        assertApplicationContext();
        return applicationContext;
    }

    /**
     * 获取 ConfigurableListableBeanFactory 实例
     *
     * @return ConfigurableListableBeanFactory
     */
    public static ConfigurableListableBeanFactory getBeanFactory() {
        return beanFactory;
    }

    /**
     * 根据类型获取 Bean 实例
     *
     * @param clazz Bean 类型
     * @param <T>   Bean 泛型
     * @return Bean 实例
     */
    public static <T> T getBean(Class<T> clazz) {
        Objects.requireNonNull(clazz, "clazz 不能为空");
        return getApplicationContext().getBean(clazz);
    }

    /**
     * 根据 Bean 名称获取实例
     *
     * @param name Bean 名称
     * @return Bean 实例
     */
    public static Object getBean(String name) {
        Objects.requireNonNull(name, "name 不能为空");
        return getApplicationContext().getBean(name);
    }

    /**
     * 判断容器中是否包含指定名称的 Bean
     *
     * @param name Bean 名称
     * @return 若包含则返回 true，否则返回 false
     */
    public static boolean containsBean(String name) {
        Objects.requireNonNull(name, "name 不能为空");
        return getApplicationContext().containsBean(name);
    }

    /**
     * 根据 Bean 名称与类型获取实例
     *
     * @param name  Bean 名称
     * @param clazz Bean 类型
     * @param <T>   Bean 泛型
     * @return Bean 实例
     */
    public static <T> T getBean(String name, Class<T> clazz) {
        Objects.requireNonNull(name, "name 不能为空");
        Objects.requireNonNull(clazz, "clazz 不能为空");
        return getApplicationContext().getBean(name, clazz);
    }

    /**
     * 根据类型获取该类型所有已注册的 Bean 映射表
     *
     * @param type 类型
     * @param <T>  泛型
     * @return Map<BeanName, BeanInstance>
     */
    public static <T> Map<String, T> getBeansOfType(Class<T> type) {
        Objects.requireNonNull(type, "type 不能为空");
        return getApplicationContext().getBeansOfType(type);
    }

    /**
     * 获取环境配置 Environment
     *
     * @return Environment
     */
    public static Environment getEnvironment() {
        return getApplicationContext().getEnvironment();
    }

    /**
     * 获取配置属性值（字符串）
     *
     * @param key 配置键
     * @return 属性值，不存在时返回 null
     */
    public static String getProperty(String key) {
        return getEnvironment().getProperty(key);
    }

    /**
     * 获取配置属性值并提供默认兜底值
     *
     * @param key          配置键
     * @param defaultValue 兜底值
     * @return 属性值或默认值
     */
    public static String getProperty(String key, String defaultValue) {
        return getEnvironment().getProperty(key, defaultValue);
    }

    /**
     * 获取指定类型的配置属性值
     *
     * @param key        配置键
     * @param targetType 目标类型
     * @param <T>        泛型
     * @return 目标类型属性值
     */
    public static <T> T getProperty(String key, Class<T> targetType) {
        return getEnvironment().getProperty(key, targetType);
    }

    /**
     * 获取指定类型的配置属性值并提供默认兜底值
     *
     * @param key          配置键
     * @param targetType   目标类型
     * @param defaultValue 兜底值
     * @param <T>          泛型
     * @return 目标类型属性值或默认值
     */
    public static <T> T getProperty(String key, Class<T> targetType, T defaultValue) {
        return getEnvironment().getProperty(key, targetType, defaultValue);
    }

    /**
     * 发布 Spring 事件（支持任意 POJO 事件）
     *
     * @param event 事件对象
     */
    public static void publishEvent(Object event) {
        Objects.requireNonNull(event, "event 不能为空");
        getApplicationContext().publishEvent(event);
    }

    /**
     * 发布标准 ApplicationEvent 事件
     *
     * @param event 标准应用事件
     */
    public static void publishEvent(ApplicationEvent event) {
        Objects.requireNonNull(event, "event 不能为空");
        getApplicationContext().publishEvent(event);
    }

    /**
     * 获取当前激活的主 Profile，无激活时返回默认 profile
     *
     * @return 激活的 Profile 名称
     */
    public static String getActiveProfile() {
        String[] profiles = getActiveProfiles();
        return (profiles != null && profiles.length > 0) ? profiles[0] : null;
    }

    /**
     * 获取当前所有激活的 Profile 列表
     *
     * @return 激活的 Profile 数组
     */
    public static String[] getActiveProfiles() {
        return getEnvironment().getActiveProfiles();
    }

    /**
     * 判断当前运行环境是否处于开发环境（包含 dev 或以 dev 开头）
     *
     * @return 若处于开发环境返回 true，否则返回 false
     */
    public static boolean isDev() {
        return matchesActiveProfile("dev");
    }

    /**
     * 判断当前运行环境是否处于生产环境（包含 prod 或以 prod 开头）
     *
     * @return 若处于生产环境返回 true，否则返回 false
     */
    public static boolean isProd() {
        return matchesActiveProfile("prod");
    }

    /**
     * 判断当前运行环境是否处于测试环境（包含 test 或以 test 开头）
     *
     * @return 若处于测试环境返回 true，否则返回 false
     */
    public static boolean isTest() {
        return matchesActiveProfile("test");
    }

    private static boolean matchesActiveProfile(String profilePrefix) {
        String[] profiles = getActiveProfiles();
        if (profiles != null) {
            for (String profile : profiles) {
                if (profile != null) {
                    String lower = profile.toLowerCase(Locale.ROOT);
                    if (lower.equals(profilePrefix)
                            || lower.startsWith(profilePrefix + "-")
                            || lower.startsWith(profilePrefix + "_")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 获取当前应用程序名称（spring.application.name）
     *
     * @return 应用名称；若未配置则返回空字符串
     */
    public static String getApplicationName() {
        String name = getProperty("spring.application.name");
        return name != null ? name : "";
    }

    /**
     * 获取当前应用服务端口（优先读取运行期实际监听端口 {@code local.server.port}，其次读取 {@code server.port}，未配置或非正数时保底返回 8080）
     *
     * @return 生效端口号
     */
    public static int getServerPort() {
        int localPort = parsePositivePort(getProperty("local.server.port"));
        if (localPort > 0) {
            return localPort;
        }
        int serverPort = parsePositivePort(getProperty("server.port"));
        return serverPort > 0 ? serverPort : 8080;
    }

    private static int parsePositivePort(String portStr) {
        if (portStr == null || portStr.isBlank()) {
            return -1;
        }
        try {
            int port = Integer.parseInt(portStr.trim());
            return (port >= 1 && port <= 65535) ? port : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    /**
     * 编程式向 Spring BeanFactory 动态注册单例 Bean 实例
     *
     * @param beanName Bean 名称
     * @param bean     Bean 实例
     * @param <T>      Bean 泛型
     * @throws IllegalStateException 若 beanFactory 尚未注入
     */
    public static <T> void registerBean(String beanName, T bean) {
        Objects.requireNonNull(beanName, "beanName 不能为空");
        Objects.requireNonNull(bean, "bean 不能为空");
        if (beanFactory == null) {
            throw new IllegalStateException("ConfigurableListableBeanFactory 尚未注入，无法动态注册 Bean");
        }
        beanFactory.registerSingleton(beanName, bean);
    }

    private static void assertApplicationContext() {
        if (applicationContext == null) {
            throw new IllegalStateException("ApplicationContext 尚未初始化或未注入 SpringUtil，请确保 Spring 容器已正常启动并注入 SpringUtil");
        }
    }
}
