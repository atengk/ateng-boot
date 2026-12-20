package io.github.atengk.boot.mail.properties;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 邮件配置属性测试用例
 *
 * @author Ateng
 * @since 2026-10-22
 */
class MailPropertiesTest {

    @Test
    @DisplayName("测试配置属性生产默认值")
    void testProductionDefaults() {
        MailProperties properties = new MailProperties();

        assertTrue(properties.isEnabled());
        assertEquals("default", properties.getDefaultAccount());
        assertEquals(Duration.ofSeconds(5), properties.getConnectionTimeout());
        assertEquals(Duration.ofSeconds(10), properties.getReadTimeout());
        assertEquals(Duration.ofSeconds(10), properties.getWriteTimeout());
        assertEquals(DataSize.ofMegabytes(20), properties.getMaxAttachmentSize());
        assertEquals(DataSize.ofMegabytes(50), properties.getMaxTotalSize());
        assertEquals(100, properties.getMaxDynamicAccounts());
        assertEquals(Integer.valueOf(100), properties.getDynamicCacheMaxSize());
        assertEquals(Duration.ofMinutes(30), properties.getDynamicCacheTtl());
        assertNotNull(properties.getRegistry());
        assertTrue(properties.getRegistry().isDynamicCacheEnabled());
        assertEquals(100, properties.getRegistry().getDynamicCacheMaxSize());
        assertEquals(Duration.ofMinutes(30), properties.getRegistry().getDynamicCacheTtl());
        assertTrue(properties.getRegistry().isEvictPubSubEnabled());
        assertEquals("ateng:mail:account:evict", properties.getRegistry().getEvictTopic());
        assertFalse(properties.isAllowEmptyAccounts());
        assertNotNull(properties.getBatch());
        assertEquals(4, properties.getBatch().getConcurrency());
        assertEquals(50, properties.getBatch().getSliceSize());
        assertTrue(properties.getBatch().isReuseTransport());
        assertEquals(Duration.ofMinutes(5), properties.getBatch().getTimeout());

        assertNotNull(properties.getAsync());
        assertTrue(properties.getAsync().isEnabled());
        assertEquals("mail-async-", properties.getAsync().getThreadNamePrefix());
        assertEquals("mail-vt-async-", properties.getAsync().getVirtualThreadNamePrefix());

        assertEquals(465, properties.getPort());
        assertEquals("smtp", properties.getProtocol());
        assertTrue(properties.isSsl());
        assertFalse(properties.isStarttls());
        assertNotNull(properties.getProperties());
        assertNotNull(properties.getAccounts());

        assertNotNull(properties.getRateLimit());
        assertFalse(properties.getRateLimit().isEnabled());
        assertNotNull(properties.getQuota());
        assertFalse(properties.getQuota().isEnabled());
        assertNotNull(properties.getIdempotent());
        assertFalse(properties.getIdempotent().isEnabled());
        assertTrue(properties.getIdempotent().isRequireBizId());

        assertNotNull(properties.getBackupAccounts());
        assertTrue(properties.getBackupAccounts().isEmpty());
        assertNotNull(properties.getFailover());
        assertTrue(properties.getFailover().isEnabled());
        assertTrue(properties.getFailover().isOverrideFromOnSwitch());
    }

    @Test
    @DisplayName("测试账号配置属性默认值与赋值")
    void testAccountProperties() {
        MailAccountProperties account = new MailAccountProperties();
        assertEquals(465, account.getPort());
        assertEquals("smtp", account.getProtocol());
        assertTrue(account.isSsl());
        assertFalse(account.isStarttls());

        account.setHost("smtp.example.com");
        account.setUsername("user@example.com");
        account.setPassword("secret");
        account.setDefaultFrom("noreply@example.com");
        account.setDefaultFromName("阿腾通知");

        assertEquals("smtp.example.com", account.getHost());
        assertEquals("user@example.com", account.getUsername());
        assertEquals("secret", account.getPassword());
        assertEquals("noreply@example.com", account.getDefaultFrom());
        assertEquals("noreply@example.com", account.getFrom());
        assertEquals("阿腾通知", account.getDefaultFromName());
        assertEquals("阿腾通知", account.getFromName());

        // 测试 from / fromName 优先覆盖与反向兼容
        account.setFrom("custom@example.com");
        account.setFromName("自定义发件人");
        assertEquals("custom@example.com", account.getFrom());
        assertEquals("custom@example.com", account.getDefaultFrom());
        assertEquals("自定义发件人", account.getFromName());
        assertEquals("自定义发件人", account.getDefaultFromName());
    }

    @Test
    @DisplayName("测试顶级配置的发信人别名双向自洽")
    void testTopLevelFromAliases() {
        MailProperties props = new MailProperties();
        props.setFrom("service@example.com");
        props.setFromName("服务通知");

        assertEquals("service@example.com", props.getFrom());
        assertEquals("service@example.com", props.getDefaultFrom());
        assertEquals("服务通知", props.getFromName());
        assertEquals("服务通知", props.getDefaultFromName());

        props.setDefaultFrom("system@example.com");
        props.setDefaultFromName("系统告警");
        assertEquals("system@example.com", props.getFrom());
        assertEquals("system@example.com", props.getDefaultFrom());
        assertEquals("系统告警", props.getFromName());
        assertEquals("系统告警", props.getDefaultFromName());
    }

    @Test
    @DisplayName("测试 dynamicCacheMaxSize/maxDynamicAccounts/dynamicCacheTtl 与 registry 双向同步及空值兜底")
    void testRegistryPropertiesBidirectionalSync() {
        MailProperties props = new MailProperties();
        props.setMaxDynamicAccounts(64);
        assertEquals(64, props.getRegistry().getDynamicCacheMaxSize());

        props.setDynamicCacheMaxSize(128);
        assertEquals(128, props.getMaxDynamicAccounts());
        assertEquals(128, props.getRegistry().getDynamicCacheMaxSize());

        props.setDynamicCacheTtl(Duration.ofMinutes(15));
        assertEquals(Duration.ofMinutes(15), props.getRegistry().getDynamicCacheTtl());

        MailRegistryProperties customRegistry = new MailRegistryProperties();
        customRegistry.setDynamicCacheEnabled(false);
        customRegistry.setDynamicCacheMaxSize(256);
        customRegistry.setDynamicCacheTtl(Duration.ofMinutes(5));
        customRegistry.setEvictPubSubEnabled(false);
        customRegistry.setEvictTopic("custom:mail:evict");
        props.setRegistry(customRegistry);

        assertEquals(256, props.getMaxDynamicAccounts());
        assertEquals(Integer.valueOf(256), props.getDynamicCacheMaxSize());
        assertEquals(Duration.ofMinutes(5), props.getDynamicCacheTtl());
        assertFalse(props.getRegistry().isDynamicCacheEnabled());
        assertFalse(props.getRegistry().isEvictPubSubEnabled());
        assertEquals("custom:mail:evict", props.getRegistry().getEvictTopic());

        props.setRegistry(null);
        assertNotNull(props.getRegistry());
        assertEquals(100, props.getMaxDynamicAccounts());
    }
}
