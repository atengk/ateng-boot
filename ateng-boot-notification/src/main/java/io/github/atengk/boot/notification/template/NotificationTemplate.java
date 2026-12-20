package io.github.atengk.boot.notification.template;

import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.util.AsyncUtil;
import io.github.atengk.boot.core.util.BusinessAssert;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.TemplateRenderUtil.ChannelEscapeMode;
import io.github.atengk.boot.core.util.TransactionUtil;
import io.github.atengk.boot.notification.channel.NotificationChannel;
import io.github.atengk.boot.notification.channel.NotificationChannelRegistry;
import io.github.atengk.boot.notification.context.NotificationContextHolder;
import io.github.atengk.boot.notification.event.NotificationSendFailedEvent;
import io.github.atengk.boot.notification.event.NotificationSendingEvent;
import io.github.atengk.boot.notification.event.NotificationSentEvent;
import io.github.atengk.boot.notification.exception.NotificationException;
import io.github.atengk.boot.notification.exception.NotificationRateLimitException;
import io.github.atengk.boot.notification.exception.NotificationResultCode;
import io.github.atengk.boot.notification.exception.NotificationSendException;
import io.github.atengk.boot.notification.handler.LoggingNotificationSendFailureHandler;
import io.github.atengk.boot.notification.handler.NotificationSendFailureHandler;
import io.github.atengk.boot.notification.limiter.NotificationRateLimiter;
import io.github.atengk.boot.notification.model.CardMessage;
import io.github.atengk.boot.notification.model.ImageMessage;
import io.github.atengk.boot.notification.model.LinkMessage;
import io.github.atengk.boot.notification.model.MarkdownMessage;
import io.github.atengk.boot.notification.model.NotificationMessage;
import io.github.atengk.boot.notification.model.NotificationSendResult;
import io.github.atengk.boot.notification.model.Platform;
import io.github.atengk.boot.notification.model.TextMessage;
import io.github.atengk.boot.notification.properties.NotificationProperties;
import io.github.atengk.boot.notification.provider.NotificationProvider;
import io.github.atengk.boot.notification.renderer.NotificationTemplateRenderer;
import io.github.atengk.boot.notification.renderer.SimpleNotificationTemplateRenderer;
import io.github.atengk.boot.notification.util.NotificationDesensitizeUtil;
import io.github.atengk.boot.notification.util.NotificationValidationUtil;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import org.springframework.util.unit.DataSize;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * 协同通知操作核心门面具体类
 * 提供同步发信、非阻塞受管异步发信（四维全链路上下文快照透传）、本地事务感知发信（sendAfterCommit）与动态模板化渲染推送
 *
 * @author Ateng
 * @since 2026-10-23
 */
@Slf4j
public class NotificationTemplate implements NotificationOperations, ApplicationEventPublisherAware {

    @Getter
    private final NotificationProperties properties;

    @Getter
    private final NotificationChannelRegistry channelRegistry;

    private final Map<Platform, NotificationProvider> providerMap = new EnumMap<>(Platform.class);

    @Getter
    private final NotificationRateLimiter rateLimiter;

    @Getter
    private final RestClient restClient;

    @Getter
    private final NotificationTemplateRenderer templateRenderer;

    @Getter
    private final NotificationSendFailureHandler failureHandler;

    private ApplicationEventPublisher applicationEventPublisher;

    @Setter
    private Executor asyncExecutor;

    public NotificationTemplate(NotificationProperties properties,
                                NotificationChannelRegistry channelRegistry,
                                List<NotificationProvider> providers,
                                NotificationRateLimiter rateLimiter,
                                RestClient restClient) {
        this(properties, channelRegistry, providers, rateLimiter, restClient, null, null, null, null);
    }

    public NotificationTemplate(NotificationProperties properties,
                                NotificationChannelRegistry channelRegistry,
                                List<NotificationProvider> providers,
                                NotificationRateLimiter rateLimiter,
                                RestClient restClient,
                                NotificationTemplateRenderer templateRenderer,
                                NotificationSendFailureHandler failureHandler,
                                ApplicationEventPublisher applicationEventPublisher,
                                Executor asyncExecutor) {
        this.properties = properties != null ? properties : new NotificationProperties();
        this.channelRegistry = channelRegistry;
        if (providers != null) {
            for (NotificationProvider provider : providers) {
                for (Platform platform : Platform.values()) {
                    if (provider.supports(platform)) {
                        this.providerMap.put(platform, provider);
                    }
                }
            }
        }
        this.rateLimiter = rateLimiter;
        this.restClient = restClient;
        this.templateRenderer = (templateRenderer != null) ? templateRenderer : new SimpleNotificationTemplateRenderer();
        this.failureHandler = (failureHandler != null) ? failureHandler : new LoggingNotificationSendFailureHandler();
        this.applicationEventPublisher = applicationEventPublisher;
        this.asyncExecutor = asyncExecutor;
    }

    @Override
    public NotificationSendResult send(NotificationMessage message) {
        return send((String) null, message);
    }

    @Override
    public NotificationSendResult send(String channelName, NotificationMessage message) {
        validateMessage(message);

        String resolvedChannelName = resolveChannelName(channelName);
        NotificationChannel primaryChannel = channelRegistry.get(resolvedChannelName);
        BusinessAssert.notNull(primaryChannel, "未找到目标通知渠道: " + resolvedChannelName);

        // 收集候选执行渠道链：主渠道 -> backupChannels
        List<NotificationChannel> candidates = new ArrayList<>();
        candidates.add(primaryChannel);
        List<String> backupNames = primaryChannel.getBackupChannels();
        if (backupNames != null && !backupNames.isEmpty()) {
            for (String backupName : backupNames) {
                if (backupName != null && !backupName.isBlank()) {
                    NotificationChannel backup = channelRegistry.get(backupName.trim());
                    if (backup != null && !candidates.contains(backup)) {
                        candidates.add(backup);
                    } else if (backup == null) {
                        log.warn("渠道 [{}] 配置的备用渠道 [{}] 不存在，自动跳过", primaryChannel.getName(), backupName);
                    }
                }
            }
        }

        Throwable lastException = null;
        NotificationChannel lastAttemptedChannel = primaryChannel;
        List<String> attemptedChannelNames = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            NotificationChannel channel = candidates.get(i);
            lastAttemptedChannel = channel;
            attemptedChannelNames.add(channel.getName());
            if (i > 0) {
                log.warn("通知发信触发主备故障转移 (Failover): 主渠道 [{}] 发生瞬态异常，正在切换至备用渠道 [{}] (平台={}) 进行重试...",
                        primaryChannel.getName(), channel.getName(), channel.getPlatform());
            }

            try {
                return executeSingleAttempt(channel, message);
            } catch (Throwable ex) {
                lastException = ex;
                // 仅当遭遇瞬态外部异常（网络超时、HTTP 429 频控、HTTP 5xx 故障等）且仍有备用渠道时继续故障转移
                if (!isTransientException(ex) || i == candidates.size() - 1) {
                    break;
                }
            }
        }

        if (attemptedChannelNames.size() > 1) {
            String channelChain = String.join(" -> ", attemptedChannelNames);
            String maskedUrl = NotificationDesensitizeUtil.maskWebhook(lastAttemptedChannel.getWebhook());
            String errorMessage = String.format("通知多渠道故障转移耗尽 [已尝试渠道: %s, 最终渠道: %s (target=%s)]: %s",
                    channelChain, lastAttemptedChannel.getName(), maskedUrl,
                    (lastException != null ? lastException.getMessage() : "unknown"));
            throw new NotificationSendException(lastAttemptedChannel.getName(), lastAttemptedChannel.getPlatform().name(), null,
                    NotificationResultCode.NOTIFICATION_SEND_ERROR,
                    errorMessage,
                    lastException);
        }

        throw translateSingleSendException(lastAttemptedChannel, lastException);
    }

    @Override
    public NotificationSendResult send(NotificationChannel channel, NotificationMessage message) {
        BusinessAssert.notNull(channel, "目标通知渠道不能为空");
        validateMessage(message);

        // 直传临时渠道不写入全局注册表，并跳过 backupChannels 故障转移以真实暴露试发结果
        try {
            return executeSingleAttempt(channel, message);
        } catch (Throwable ex) {
            throw translateSingleSendException(channel, ex);
        }
    }

    @Override
    public CompletableFuture<NotificationSendResult> sendAsync(NotificationMessage message) {
        return sendAsync((String) null, message);
    }

    @Override
    public CompletableFuture<NotificationSendResult> sendAsync(String channelName, NotificationMessage message) {
        BusinessAssert.notNull(message, "通知消息不能为空");
        String resolvedChannelName = resolveChannelName(channelName);
        NotificationChannel channel = channelRegistry.get(resolvedChannelName);
        BusinessAssert.notNull(channel, "未找到目标通知渠道: " + resolvedChannelName);

        return submitAsyncSend(channel, message, () -> send(resolvedChannelName, message));
    }

    @Override
    public CompletableFuture<NotificationSendResult> sendAsync(NotificationChannel channel, NotificationMessage message) {
        BusinessAssert.notNull(channel, "目标通知渠道不能为空");
        BusinessAssert.notNull(message, "通知消息不能为空");

        return submitAsyncSend(channel, message, () -> send(channel, message));
    }

    @Override
    public void sendAfterCommit(NotificationMessage message) {
        sendAfterCommit((String) null, message);
    }

    @Override
    public void sendAfterCommit(String channelName, NotificationMessage message) {
        BusinessAssert.notNull(message, "通知消息不能为空");
        String resolvedChannelName = resolveChannelName(channelName);
        NotificationChannel channel = channelRegistry.get(resolvedChannelName);
        BusinessAssert.notNull(channel, "未找到目标通知渠道: " + resolvedChannelName);

        scheduleAfterCommit(channel, resolvedChannelName, message, () -> send(resolvedChannelName, message));
    }

    @Override
    public void sendAfterCommit(NotificationChannel channel, NotificationMessage message) {
        BusinessAssert.notNull(channel, "目标通知渠道不能为空");
        BusinessAssert.notNull(message, "通知消息不能为空");

        scheduleAfterCommit(channel, channel.getName(), message, () -> send(channel, message));
    }

    @Override
    public NotificationSendResult sendTemplate(String templateContent, Map<String, Object> variables) {
        return sendTemplate((String) null, templateContent, variables);
    }

    @Override
    public NotificationSendResult sendTemplate(String channelName, String templateContent, Map<String, Object> variables) {
        BusinessAssert.notNull(templateContent, "模板正文不能为空");
        String rendered = templateRenderer.render(templateContent, variables, ChannelEscapeMode.PLAIN_TEXT);
        return send(channelName, TextMessage.of(rendered));
    }

    @Override
    public NotificationSendResult sendTemplate(NotificationChannel channel, String templateContent, Map<String, Object> variables) {
        BusinessAssert.notNull(channel, "目标通知渠道不能为空");
        BusinessAssert.notNull(templateContent, "模板正文不能为空");
        String rendered = templateRenderer.render(templateContent, variables, ChannelEscapeMode.PLAIN_TEXT);
        return send(channel, TextMessage.of(rendered));
    }

    @Override
    public NotificationSendResult sendTemplate(String channelName, NotificationMessage messageTemplate, Map<String, Object> variables) {
        BusinessAssert.notNull(messageTemplate, "消息模板对象不能为空");
        NotificationMessage renderedMessage = renderMessage(messageTemplate, variables);
        return send(channelName, renderedMessage);
    }

    @Override
    public NotificationSendResult sendTemplate(NotificationChannel channel, NotificationMessage messageTemplate, Map<String, Object> variables) {
        BusinessAssert.notNull(channel, "目标通知渠道不能为空");
        BusinessAssert.notNull(messageTemplate, "消息模板对象不能为空");
        NotificationMessage renderedMessage = renderMessage(messageTemplate, variables);
        return send(channel, renderedMessage);
    }

    @Override
    public NotificationChannel evictChannelCache(String channelName) {
        if (channelRegistry == null) {
            return null;
        }
        return channelRegistry.evictDynamic(channelName);
    }

    @Override
    public void evictAllChannelCache() {
        if (channelRegistry != null) {
            channelRegistry.evictAllDynamic();
        }
    }

    @Override
    public Map<String, NotificationSendResult> sendBroadcast(Collection<String> channelNames, NotificationMessage message) {
        validateMessage(message);
        List<String> targets = normalizeBroadcastChannels(channelNames);
        if (targets.size() == 1) {
            Map<String, NotificationSendResult> singleResult = new LinkedHashMap<>(1);
            String target = targets.get(0);
            singleResult.put(target, sendForBroadcast(target, message));
            return singleResult;
        }
        List<CompletableFuture<NotificationSendResult>> futures = submitBroadcastFutures(targets, message);
        return awaitBroadcastResults(targets, futures);
    }

    @Override
    public CompletableFuture<Map<String, NotificationSendResult>> sendBroadcastAsync(Collection<String> channelNames, NotificationMessage message) {
        validateMessage(message);
        List<String> targets = normalizeBroadcastChannels(channelNames);
        List<CompletableFuture<NotificationSendResult>> futures = submitBroadcastFutures(targets, message);
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                .thenApply(ignored -> assembleOrderedBroadcastResults(targets, futures));
    }

    /**
     * 解析当前生效的目标渠道名称
     * 按照优先级：显式入参 -> 线程级动态切源上下文 -> 渠道动态解析器 SPI -> 全局默认渠道
     *
     * @param channelName 显式指定的渠道标识（可为 null）
     * @return 解析后的渠道标识名称
     */
    public String resolveChannelName(String channelName) {
        if (channelName != null && !channelName.isBlank()) {
            return channelName.trim();
        }
        String contextChannel = NotificationContextHolder.getChannel();
        if (contextChannel != null && !contextChannel.isBlank()) {
            return contextChannel.trim();
        }
        String resolved = channelRegistry.resolveDynamicChannel();
        if (resolved != null && !resolved.isBlank()) {
            return resolved.trim();
        }
        return channelRegistry.getDefaultChannelName();
    }

    /**
     * 根据协同平台枚举获取对应驱动实现
     *
     * @param platform 平台枚举
     * @return 对应的驱动引擎实例
     */
    public NotificationProvider getProvider(Platform platform) {
        NotificationProvider provider = providerMap.get(platform);
        if (provider != null) {
            return provider;
        }
        throw new NotificationException(NotificationResultCode.NOTIFICATION_UNSUPPORTED_PLATFORM,
                "未找到支持平台 [" + platform + "] 的协同通知驱动 NotificationProvider");
    }

    @Override
    public void setApplicationEventPublisher(ApplicationEventPublisher applicationEventPublisher) {
        this.applicationEventPublisher = applicationEventPublisher;
    }

    private void publishEvent(ApplicationEvent event) {
        if (applicationEventPublisher != null) {
            try {
                applicationEventPublisher.publishEvent(event);
            } catch (Throwable ex) {
                log.warn("发布协同通知生命周期事件异常 [event={}]: {}", event.getClass().getSimpleName(), ex.getMessage());
            }
        }
    }

    private void triggerFailureHandler(NotificationChannel channel, NotificationMessage message, Throwable ex) {
        if (failureHandler != null) {
            try {
                failureHandler.onFailure(channel, message, ex);
            } catch (Throwable handlerEx) {
                log.error("执行 NotificationSendFailureHandler 补偿逻辑异常: {}", handlerEx.getMessage(), handlerEx);
            }
        }
    }

    private Executor obtainAsyncExecutor() {
        if (asyncExecutor != null) {
            return asyncExecutor;
        }
        return AsyncUtil.getExecutor();
    }

    private NotificationSendResult executeSingleAttempt(NotificationChannel channel, NotificationMessage message) {
        long startTime = System.nanoTime();
        publishEvent(new NotificationSendingEvent(this, channel, message));
        try {
            // 客户端主动滑动窗口频控与微退避排队（超时将直接抛出 NotificationRateLimitException）
            if (rateLimiter != null) {
                rateLimiter.acquire(channel);
            }

            NotificationProvider provider = getProvider(channel.getPlatform());
            BusinessAssert.notNull(provider, "未找到支持平台 [" + channel.getPlatform() + "] 的通知驱动");

            NotificationSendResult result = provider.send(channel, message, restClient);
            publishEvent(new NotificationSentEvent(this, channel, message, result));
            return result;
        } catch (Throwable ex) {
            Duration cost = Duration.ofNanos(System.nanoTime() - startTime);
            publishEvent(new NotificationSendFailedEvent(this, channel, message, ex, cost));
            throw ex;
        }
    }

    private RuntimeException translateSingleSendException(NotificationChannel channel, Throwable ex) {
        if (ex instanceof NotificationException notificationException) {
            return notificationException;
        }
        String maskedUrl = NotificationDesensitizeUtil.maskWebhook(channel.getWebhook());
        return new NotificationSendException(channel.getName(), channel.getPlatform().name(), null,
                NotificationResultCode.NOTIFICATION_SEND_ERROR,
                "协同平台推送异常 [target=" + maskedUrl + "]: " + (ex != null ? ex.getMessage() : "unknown"),
                ex);
    }

    private CompletableFuture<NotificationSendResult> submitAsyncSend(NotificationChannel channel,
                                                                      NotificationMessage message,
                                                                      Supplier<NotificationSendResult> action) {
        Executor executor = obtainAsyncExecutor();
        Supplier<NotificationSendResult> asyncTask = AsyncContext.wrapSupplier(() -> {
            try {
                return action.get();
            } catch (Throwable ex) {
                triggerFailureHandler(channel, message, ex);
                if (ex instanceof RuntimeException runtimeException) {
                    throw runtimeException;
                }
                throw new NotificationException(NotificationResultCode.NOTIFICATION_SEND_ERROR, ex.getMessage(), ex);
            }
        });
        return CompletableFuture.supplyAsync(asyncTask, executor);
    }

    private void scheduleAfterCommit(NotificationChannel channel,
                                     String channelLabel,
                                     NotificationMessage message,
                                     Runnable action) {
        Runnable commitTask = AsyncContext.wrap(() -> {
            try {
                action.run();
            } catch (Throwable ex) {
                triggerFailureHandler(channel, message, ex);
            }
        });
        if (TransactionUtil.isSynchronizationActive()) {
            TransactionUtil.executeAfterCommit(commitTask);
        } else {
            log.debug("当前处于非事务上下文或未激活事务同步器，sendAfterCommit 就地同步执行 [channel={}]", channelLabel);
            commitTask.run();
        }
    }

    private NotificationMessage renderMessage(NotificationMessage template, Map<String, Object> variables) {
        if (template instanceof TextMessage text) {
            String rendered = templateRenderer.render(text.getContent(), variables, ChannelEscapeMode.PLAIN_TEXT);
            TextMessage result = new TextMessage(rendered);
            result.setMention(text.getMention());
            return result;
        }
        if (template instanceof MarkdownMessage md) {
            String renderedTitle = templateRenderer.render(md.getTitle(), variables, ChannelEscapeMode.PLAIN_TEXT);
            String renderedContent = templateRenderer.render(md.getContent(), variables, ChannelEscapeMode.MARKDOWN);
            MarkdownMessage result = new MarkdownMessage(renderedTitle, renderedContent);
            result.setMention(md.getMention());
            return result;
        }
        if (template instanceof CardMessage card) {
            String renderedTitle = templateRenderer.render(card.getTitle(), variables, ChannelEscapeMode.PLAIN_TEXT);
            String renderedContent = templateRenderer.render(card.getContent(), variables, ChannelEscapeMode.MARKDOWN);
            CardMessage result = new CardMessage(renderedTitle, renderedContent);
            result.setHeaderColor(card.getHeaderColor());
            result.setBtnOrientation(card.getBtnOrientation());
            result.setMainImageUrl(card.getMainImageUrl());
            result.setButtons(card.getButtons());
            result.setSingleActionText(card.getSingleActionText());
            result.setSingleActionUrl(card.getSingleActionUrl());
            result.setMention(card.getMention());
            return result;
        }
        if (template instanceof LinkMessage link) {
            String renderedTitle = templateRenderer.render(link.getTitle(), variables, ChannelEscapeMode.PLAIN_TEXT);
            String renderedText = templateRenderer.render(link.getText(), variables, ChannelEscapeMode.PLAIN_TEXT);
            String renderedPicUrl = templateRenderer.render(link.getPicUrl(), variables, ChannelEscapeMode.PLAIN_TEXT);
            String renderedMessageUrl = templateRenderer.render(link.getMessageUrl(), variables, ChannelEscapeMode.PLAIN_TEXT);
            LinkMessage result = new LinkMessage(renderedTitle, renderedText, renderedMessageUrl, renderedPicUrl);
            result.setMention(link.getMention());
            return result;
        }
        return template;
    }

    /**
     * 判定是否属于可进行主备故障转移的瞬态外部异常
     * 涵盖底层网络超时 (ResourceAccessException/SocketTimeoutException)、连接重置与拒绝 (SocketException/ConnectException)、HTTP 429 频控封控及 HTTP 5xx 服务端故障
     *
     * @param ex 异常实例
     * @return true 若属于瞬态外部异常；false 若属于入参格式、权限配置等确定性业务异常
     */
    private boolean isTransientException(Throwable ex) {
        if (ex == null) {
            return false;
        }
        if (ex instanceof ResourceAccessException
                || ex instanceof java.net.SocketException
                || ex instanceof java.net.SocketTimeoutException
                || ex instanceof java.net.ConnectException
                || ex instanceof java.net.UnknownHostException
                || ex instanceof java.io.EOFException
                || ex instanceof java.util.concurrent.TimeoutException) {
            return true;
        }
        if (ex instanceof RestClientResponseException restEx) {
            int status = restEx.getStatusCode().value();
            return status == 429 || (status >= 500 && status < 600);
        }
        if (ex instanceof NotificationRateLimitException) {
            return true;
        }
        if (ex instanceof NotificationSendException sendEx) {
            if (sendEx.getResultCode() == NotificationResultCode.NOTIFICATION_RATE_LIMIT_EXCEEDED
                    || sendEx.getResultCode() == NotificationResultCode.NOTIFICATION_CONNECT_TIMEOUT) {
                return true;
            }
            if (sendEx.getCause() != null && isTransientException(sendEx.getCause())) {
                return true;
            }
        }
        if (ex.getCause() != null && ex.getCause() != ex) {
            return isTransientException(ex.getCause());
        }
        return false;
    }

    private void validateMessage(NotificationMessage message) {
        BusinessAssert.notNull(message, "通知消息不能为空");
        message.validate();
        if (message instanceof ImageMessage imageMessage) {
            validateImagePayloadSize(imageMessage);
        }
    }

    private List<String> normalizeBroadcastChannels(Collection<String> channelNames) {
        BusinessAssert.notEmpty(channelNames, "广播目标渠道集合不能为空");
        Set<String> deduplicated = new LinkedHashSet<>(channelNames.size());
        for (String channelName : channelNames) {
            if (channelName != null && !channelName.isBlank()) {
                deduplicated.add(channelName.trim());
            }
        }
        BusinessAssert.notEmpty(deduplicated, "广播目标渠道集合不能全为空白名称");
        return List.copyOf(deduplicated);
    }

    private List<CompletableFuture<NotificationSendResult>> submitBroadcastFutures(
            List<String> targets, NotificationMessage message) {
        Executor executor = obtainAsyncExecutor();
        List<CompletableFuture<NotificationSendResult>> futures = new ArrayList<>(targets.size());
        for (String targetChannel : targets) {
            Supplier<NotificationSendResult> task = AsyncContext.wrapSupplier(
                    () -> sendForBroadcast(targetChannel, message));
            futures.add(CompletableFuture.supplyAsync(task, executor));
        }
        return futures;
    }

    private Map<String, NotificationSendResult> awaitBroadcastResults(
            List<String> targets, List<CompletableFuture<NotificationSendResult>> futures) {
        Duration waitTimeout = resolveBroadcastAwaitTimeout();
        try {
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                    .get(waitTimeout.toMillis(), TimeUnit.MILLISECONDS);
            return assembleOrderedBroadcastResults(targets, futures);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            cancelPendingFutures(futures);
            throw new NotificationException(NotificationResultCode.NOTIFICATION_SEND_ERROR,
                    "多渠道并发广播等待结果被中断", ex);
        } catch (TimeoutException ex) {
            Map<String, NotificationSendResult> partialResults = new LinkedHashMap<>(targets.size());
            String timeoutMsg = "多渠道并发广播等待超时 [" + waitTimeout.toMillis() + " ms]";
            for (int i = 0; i < targets.size(); i++) {
                String target = targets.get(i);
                CompletableFuture<NotificationSendResult> future = futures.get(i);
                if (future.isDone() && !future.isCompletedExceptionally() && !future.isCancelled()) {
                    partialResults.put(target, future.join());
                } else {
                    future.cancel(true);
                    partialResults.put(target, NotificationSendResult.failure(
                            IdUtil.simpleUUID(),
                            target,
                            resolvePlatformQuietly(target, null),
                            waitTimeout,
                            null,
                            timeoutMsg
                    ));
                }
            }
            log.warn("多渠道并发广播部分任务超时兜底返回: targets={}, timeoutMs={}", targets, waitTimeout.toMillis());
            return partialResults;
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
            throw new NotificationException(NotificationResultCode.NOTIFICATION_SEND_ERROR,
                    "多渠道并发广播执行异常: " + cause.getMessage(), cause);
        }
    }

    private Duration resolveBroadcastAwaitTimeout() {
        long connectMs = properties.getConnectTimeout() != null ? properties.getConnectTimeout().toMillis() : 3_000L;
        long readMs = properties.getReadTimeout() != null ? properties.getReadTimeout().toMillis() : 5_000L;
        long rateLimitWaitMs = (properties.getRateLimit() != null && properties.getRateLimit().getMaxWaitDuration() != null)
                ? properties.getRateLimit().getMaxWaitDuration().toMillis()
                : 2_000L;
        long perAttemptMs = Math.max(0L, connectMs) + Math.max(0L, readMs) + Math.max(0L, rateLimitWaitMs);
        long boundedMs = Math.max(30_000L, perAttemptMs * 4L);
        return Duration.ofMillis(boundedMs);
    }

    private void cancelPendingFutures(List<CompletableFuture<NotificationSendResult>> futures) {
        for (CompletableFuture<NotificationSendResult> future : futures) {
            if (!future.isDone()) {
                future.cancel(true);
            }
        }
    }

    private NotificationSendResult sendForBroadcast(String targetChannel, NotificationMessage message) {
        long startTime = System.nanoTime();
        try {
            return send(targetChannel, message);
        } catch (Exception ex) {
            Duration cost = Duration.ofNanos(System.nanoTime() - startTime);
            Platform platform = resolvePlatformQuietly(targetChannel, ex);
            String rawResponse = (ex instanceof NotificationSendException sendEx) ? sendEx.getRawResponse() : null;
            String errorMessage = (ex.getMessage() != null && !ex.getMessage().isBlank())
                    ? ex.getMessage()
                    : ex.getClass().getSimpleName();
            log.warn("多渠道并发广播单点故障隔离: 渠道 [{}] (platform={}) 发送失败, 耗时={}ms, 原因={}",
                    targetChannel, platform, cost.toMillis(), errorMessage);
            return NotificationSendResult.failure(
                    IdUtil.simpleUUID(),
                    targetChannel,
                    platform,
                    cost,
                    rawResponse,
                    errorMessage
            );
        }
    }

    private Map<String, NotificationSendResult> assembleOrderedBroadcastResults(
            List<String> targets, List<CompletableFuture<NotificationSendResult>> futures) {
        Map<String, NotificationSendResult> results = new LinkedHashMap<>(targets.size());
        for (int i = 0; i < targets.size(); i++) {
            results.put(targets.get(i), futures.get(i).join());
        }
        return results;
    }

    private Platform resolvePlatformQuietly(String targetChannel, Exception ex) {
        if (ex instanceof NotificationSendException sendEx && sendEx.getPlatform() != null) {
            try {
                return Platform.valueOf(sendEx.getPlatform());
            } catch (IllegalArgumentException ignored) {
                // 回退从注册表提取平台类型
            }
        }
        if (channelRegistry != null && targetChannel != null
                && !(ex instanceof NotificationException ne
                && ne.getResultCode() == NotificationResultCode.NOTIFICATION_CHANNEL_NOT_FOUND)) {
            try {
                NotificationChannel registered = channelRegistry.get(targetChannel);
                if (registered != null) {
                    return registered.getPlatform();
                }
            } catch (Exception ignored) {
                // 渠道不存在或解析失败时返回 null
            }
        }
        return null;
    }

    private void validateImagePayloadSize(ImageMessage imageMessage) {
        if (imageMessage.getBase64() == null || imageMessage.getBase64().isBlank()) {
            return;
        }
        DataSize configuredMax = properties.getMaxImageSize();
        long maxBytes = NotificationValidationUtil.resolvePositiveMaxBytes(
                configuredMax, ImageMessage.DEFAULT_MAX_IMAGE_SIZE, "配置项 ateng.boot.notification.max-image-size");
        NotificationValidationUtil.decodeBase64WithinLimit(imageMessage.getBase64(), maxBytes);
    }
}
