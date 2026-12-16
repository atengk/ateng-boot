package io.github.atengk.boot.milvus.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

import java.time.Duration;

/**
 * Milvus 向量数据库客户端强类型配置属性
 *
 * @author Ateng
 * @since 2026-11-04
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.milvus")
public class AtengMilvusProperties {

    /**
     * 是否启用 Milvus 自动装配
     */
    private boolean enabled = true;

    /**
     * 按需装配开关（默认 false；设为 true 时仅在显式配置了 uri、非默认本地 host 或认证凭据时才装配客户端与健康探针）
     */
    private boolean onlyWhenConfigured = false;

    /**
     * Milvus 节点连接地址 (若配置 uri 则优先使用 uri，如 "http://127.0.0.1:19530")
     */
    private String uri;

    /**
     * Milvus 服务端主机地址 (当未配置 uri 时生效)
     */
    private String host = "127.0.0.1";

    /**
     * Milvus 服务端端口号 (当未配置 uri 时生效)
     */
    private int port = 19530;

    /**
     * 认证 Token (支持 API Key 或 "username:password" 格式)
     */
    private String token;

    /**
     * 用户名 (当未提供 token 时，可与 password 组合鉴权)
     */
    private String username;

    /**
     * 密码 (当未提供 token 时，可与 username 组合鉴权)
     */
    private String password;

    /**
     * 默认连接的逻辑数据库名称
     */
    private String database = "default";

    /**
     * 是否启用 TLS 链路加密传输
     */
    private boolean secure = false;

    /**
     * gRPC 连接建立超时阈值
     */
    private Duration connectTimeout = Duration.ofSeconds(10);

    /**
     * gRPC KeepAlive 保活心跳间隔时间
     */
    private Duration keepAliveTime = Duration.ofSeconds(55);

    /**
     * gRPC KeepAlive 保活响应超时阈值
     */
    private Duration keepAliveTimeout = Duration.ofSeconds(20);

    /**
     * gRPC 通道空闲超时阈值
     */
    private Duration idleTimeout = Duration.ofHours(24);

    /**
     * 单次 RPC 执行超时阈值 (防 gRPC 无界挂起，默认 30s)
     */
    private Duration rpcDeadline = Duration.ofSeconds(30);

    /**
     * 默认读写一致性级别
     */
    private MilvusConsistencyLevel consistencyLevel = MilvusConsistencyLevel.BOUNDED;

    /**
     * 写入时若物理分区不存在是否自动容错创建
     */
    private boolean autoCreatePartition = false;

    /**
     * 是否启用多租户切库自动路由 (开启后根据 TenantContextHolder.getTenantId() 自动切入租户专属数据库)
     */
    private boolean tenantDatabaseRouting = false;

    /**
     * 全局默认 SaaS 多租户隔离列名称 (无实体元数据推导时生效)
     */
    private String tenantFieldName = "tenant_id";

    /**
     * 批量写入与游标流式遍历默认分片大小 (默认 1000)
     */
    private int batchSize = 1000;

    /**
     * 批量写入单批失败时的最大重试次数 (不含首次执行，0 表示不重试，默认 3)
     */
    private int maxRetries = 3;

    /**
     * 批量写入指数退避重试初始等待时长 (默认 200ms)
     */
    private Duration retryDelay = Duration.ofMillis(200);

    /**
     * 计算并获取有效的连接端点 URI
     *
     * @return 格式化后的 Milvus 连接 URI
     */
    public String resolveEffectiveUri() {
        if (uri != null && !uri.isBlank()) {
            return uri.trim();
        }
        String protocol = secure ? "https" : "http";
        return String.format("%s://%s:%d", protocol, host, port);
    }

    /**
     * 判断是否显式配置了远端 Milvus 连接端点或认证凭据
     *
     * @return 若配置了 uri、非本机默认 host 或 token/username 则返回 true
     */
    public boolean hasExplicitEndpoint() {
        if (StringUtils.hasText(uri)) {
            return true;
        }
        if (StringUtils.hasText(host)) {
            String h = host.trim();
            if (!"127.0.0.1".equals(h) && !"localhost".equalsIgnoreCase(h)) {
                return true;
            }
        }
        return StringUtils.hasText(token) || StringUtils.hasText(username);
    }
}
