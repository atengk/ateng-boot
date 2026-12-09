package io.github.atengk.boot.notification.template;

import io.github.atengk.boot.notification.channel.NotificationChannel;
import io.github.atengk.boot.notification.model.NotificationMessage;
import io.github.atengk.boot.notification.model.NotificationSendResult;

import java.util.Collection;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * 协同通知操作核心门面接口契约
 * 规范同步发送、直传渠道试发、异步四维快照透传发送、事务感知发信、模板化动态渲染与动态渠道热驱逐
 *
 * @author Ateng
 * @since 2026-10-23
 */
public interface NotificationOperations {

    /**
     * 同步发送通知（投递至默认或上下文渠道）
     *
     * @param message 待推送的通知领域消息
     * @return 发送结果
     */
    NotificationSendResult send(NotificationMessage message);

    /**
     * 同步发送通知（指定目标渠道）
     *
     * @param channelName 目标渠道名称
     * @param message     待推送的通知领域消息
     * @return 发送结果
     */
    NotificationSendResult send(String channelName, NotificationMessage message);

    /**
     * 使用直传渠道对象同步发送通知（不写入全局注册表，亦不触发备用渠道容灾顺延，适用于表单保存前试发与多租户直传发送）
     *
     * @param channel 目标或临时通知渠道对象
     * @param message 待推送的通知领域消息
     * @return 发送结果
     */
    NotificationSendResult send(NotificationChannel channel, NotificationMessage message);

    /**
     * 异步非阻塞发送通知（投递至默认或上下文渠道）
     * 调度 Core 受管线程池并由 AsyncContext 穿透四维全链路上下文快照
     *
     * @param message 待推送的通知领域消息
     * @return 包含发送结果的 CompletableFuture
     */
    CompletableFuture<NotificationSendResult> sendAsync(NotificationMessage message);

    /**
     * 异步非阻塞发送通知（指定目标渠道）
     * 调度 Core 受管线程池并由 AsyncContext 穿透四维全链路上下文快照
     *
     * @param channelName 目标渠道名称
     * @param message     待推送的通知领域消息
     * @return 包含发送结果的 CompletableFuture
     */
    CompletableFuture<NotificationSendResult> sendAsync(String channelName, NotificationMessage message);

    /**
     * 使用直传渠道对象异步非阻塞发送通知（不写入全局注册表，透传四维上下文快照）
     *
     * @param channel 目标或临时通知渠道对象
     * @param message 待推送的通知领域消息
     * @return 包含发送结果的 CompletableFuture
     */
    CompletableFuture<NotificationSendResult> sendAsync(NotificationChannel channel, NotificationMessage message);

    /**
     * 本地事务感知发送通知（投递至默认或上下文渠道）
     * 在数据库物理事务提交后触发，发送失败自动转入失败补偿处理器
     *
     * @param message 待推送的通知领域消息
     */
    void sendAfterCommit(NotificationMessage message);

    /**
     * 本地事务感知发送通知（指定目标渠道）
     * 在数据库物理事务提交后触发，发送失败自动转入失败补偿处理器
     *
     * @param channelName 目标渠道名称
     * @param message     待推送的通知领域消息
     */
    void sendAfterCommit(String channelName, NotificationMessage message);

    /**
     * 使用直传渠道对象执行本地事务感知发送（不写入全局注册表，事务提交后触发）
     *
     * @param channel 目标或临时通知渠道对象
     * @param message 待推送的通知领域消息
     */
    void sendAfterCommit(NotificationChannel channel, NotificationMessage message);

    /**
     * 模板化动态渲染并发送（投递至默认或上下文渠道）
     *
     * @param templateContent 模板正文（支持 ${var} 占位符）
     * @param variables       模板变量上下文
     * @return 发送结果
     */
    NotificationSendResult sendTemplate(String templateContent, Map<String, Object> variables);

    /**
     * 模板化动态渲染并发送（指定目标渠道）
     *
     * @param channelName     目标渠道名称
     * @param templateContent 模板正文（支持 ${var} 占位符）
     * @param variables       模板变量上下文
     * @return 发送结果
     */
    NotificationSendResult sendTemplate(String channelName, String templateContent, Map<String, Object> variables);

    /**
     * 使用直传渠道对象执行字符串模板渲染并发送（不写入全局注册表）
     *
     * @param channel         目标或临时通知渠道对象
     * @param templateContent 模板正文（支持 ${var} 占位符）
     * @param variables       模板变量上下文
     * @return 发送结果
     */
    NotificationSendResult sendTemplate(NotificationChannel channel, String templateContent, Map<String, Object> variables);

    /**
     * 模板化动态渲染领域消息并发送（指定目标渠道）
     *
     * @param channelName     目标渠道名称
     * @param messageTemplate 包含占位符的消息模板领域实体
     * @param variables       模板变量上下文
     * @return 发送结果
     */
    NotificationSendResult sendTemplate(String channelName, NotificationMessage messageTemplate, Map<String, Object> variables);

    /**
     * 使用直传渠道对象执行领域消息模板渲染并发送（不写入全局注册表）
     *
     * @param channel         目标或临时通知渠道对象
     * @param messageTemplate 包含占位符的消息模板领域实体
     * @param variables       模板变量上下文
     * @return 发送结果
     */
    NotificationSendResult sendTemplate(NotificationChannel channel, NotificationMessage messageTemplate, Map<String, Object> variables);

    /**
     * 主动驱逐指定动态渠道缓存（并同步清理定制客户端缓存与集群远端节点缓存）
     *
     * @param channelName 待驱逐渠道标识名称
     * @return 本节点被驱逐的动态渠道实例，若未命中返回 null
     */
    NotificationChannel evictChannelCache(String channelName);

    /**
     * 全量驱逐清空所有动态渠道缓存（并同步清理定制客户端缓存与集群远端节点缓存）
     */
    void evictAllChannelCache();

    /**
     * 多渠道同步并发广播通知（支持空白清理、去重保序与单渠道故障隔离）
     * 通过受管线程池并发派发并自动透传四维全链路上下文快照，单渠道异常不会阻断其余渠道送达
     *
     * @param channelNames 目标渠道名称集合（自动忽略空白项并按首次出现顺序去重）
     * @param message      待广播推送的通知领域消息
     * @return 按入参去重顺序排列的渠道发送结果映射（实际为 LinkedHashMap）
     */
    Map<String, NotificationSendResult> sendBroadcast(Collection<String> channelNames, NotificationMessage message);

    /**
     * 多渠道异步并发广播通知（支持空白清理、去重保序与单渠道故障隔离）
     * 通过受管线程池并发派发并自动透传四维全链路上下文快照，单渠道异常不会阻断其余渠道送达
     *
     * @param channelNames 目标渠道名称集合（自动忽略空白项并按首次出现顺序去重）
     * @param message      待广播推送的通知领域消息
     * @return 包含有序渠道发送结果映射（实际为 LinkedHashMap）的 CompletableFuture
     */
    CompletableFuture<Map<String, NotificationSendResult>> sendBroadcastAsync(Collection<String> channelNames, NotificationMessage message);
}
