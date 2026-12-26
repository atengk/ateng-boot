package io.github.atengk.boot.sample.realtime.controller;

import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.realtime.sse.SseStreamHelper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.concurrent.Executor;

/**
 * Server-Sent Events (SSE) 流式推流与大模型打字机控制器
 *
 * @author Ateng
 * @since 2026-11-09
 */
@Slf4j
@RestController
@RequestMapping("/sample/realtime/sse")
public class RealtimeSseStreamController {

    private static final String SSE_UTF8_MEDIA_TYPE = MediaType.TEXT_EVENT_STREAM_VALUE + ";charset=UTF-8";

    private final ObjectProvider<Executor> taskExecutorProvider;
    private final ObjectProvider<Executor> applicationTaskExecutorProvider;

    public RealtimeSseStreamController(
            @Qualifier("taskExecutor") ObjectProvider<Executor> taskExecutorProvider,
            @Qualifier("applicationTaskExecutor") ObjectProvider<Executor> applicationTaskExecutorProvider) {
        this.taskExecutorProvider = taskExecutorProvider;
        this.applicationTaskExecutorProvider = applicationTaskExecutorProvider;
    }

    /**
     * 演示 LLM 风格打字机异步流式推流（复用 Core 受管异步执行器 + AtengSseEmitter 反代防缓冲 + 客户端断连静默中止）
     */
    @GetMapping(value = "/stream-llm", produces = SSE_UTF8_MEDIA_TYPE)
    public SseEmitter streamLlm(@RequestParam(defaultValue = "Explain realtime architecture") String prompt) {
        log.info("[Sample] 触发 LLM 打字机流式推流: prompt={}", prompt);
        SseEmitter emitter = SseStreamHelper.create(60_000L);
        Runnable task = AsyncContext.wrap(() -> {
            try {
                String[] words = {"[Prompt: ", prompt, "] ", "Hello", " ", "World", "!", " ", "This", " ", "is", " ", "ateng-boot-realtime", " ", "streaming."};
                for (String word : words) {
                    Thread.sleep(30);
                    // 若客户端主动断开连接，sendChunk 内部静默拦截并立即返回 false，及时停止下游推理算力消耗
                    boolean sent = SseStreamHelper.sendChunk(emitter, word);
                    if (!sent) {
                        log.debug("[Sample] 客户端已断开打字机推流，终止任务");
                        return;
                    }
                }
                SseStreamHelper.complete(emitter);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                SseStreamHelper.complete(emitter);
            }
        });

        Executor executor = resolveManagedExecutor();
        if (executor != null) {
            executor.execute(task);
        } else {
            // 极端无受管池测试场景下同步执行，杜绝每次请求创建无界野线程
            task.run();
        }
        return emitter;
    }

    private Executor resolveManagedExecutor() {
        Executor executor = taskExecutorProvider.getIfAvailable();
        return executor != null ? executor : applicationTaskExecutorProvider.getIfAvailable();
    }
}
