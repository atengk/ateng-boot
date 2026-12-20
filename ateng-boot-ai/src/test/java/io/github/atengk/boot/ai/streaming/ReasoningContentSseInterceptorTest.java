package io.github.atengk.boot.ai.streaming;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.StreamingResponseHandler;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import dev.langchain4j.model.output.Response;
import io.github.atengk.boot.ai.factory.OpenAiModelFactory;
import io.github.atengk.boot.ai.properties.AiModelConfig;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * OpenAI 兼容流式 {@code delta.reasoning_content} SSE 适配器测试
 *
 * @author Ateng
 * @since 2026-12-16
 */
class ReasoningContentSseInterceptorTest {

    @Test
    @DisplayName("纯函数转换逻辑：混合 delta.reasoning_content 与 delta.content 无缝包裹为 think 标签")
    void testTransformSseLineStateTransitions() {
        boolean[] state = new boolean[]{false};

        String r1 = ReasoningContentSseInterceptor.transformSseLine(
                "data: {\"choices\":[{\"index\":0,\"delta\":{\"reasoning_content\":\"推理第一步\"}}]}", state);
        String r2 = ReasoningContentSseInterceptor.transformSseLine(
                "data: {\"choices\":[{\"index\":0,\"delta\":{\"reasoning_content\":\"推理第二步\",\"content\":null}}]}", state);
        String r3 = ReasoningContentSseInterceptor.transformSseLine(
                "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"正式回答\"}}]}", state);
        String done = ReasoningContentSseInterceptor.transformSseLine("data: [DONE]", state);

        ReasonerTokenExtractor extractor = new ReasonerTokenExtractor();
        assertThat(r1).contains("<think>推理第一步");
        assertThat(r2).contains("推理第二步").doesNotContain("reasoning_content");
        assertThat(r3).contains("</think>正式回答");
        assertThat(done).isEqualTo("data: [DONE]");
        assertThat(state[0]).isFalse();

        // 验证配合 ReasonerTokenExtractor 能提取出完整思考链与正文
        assertThat(extractor.feed("<think>推理第一步")).containsExactly(StreamToken.reasoning("推理第一步"));
        assertThat(extractor.feed("推理第二步")).containsExactly(StreamToken.reasoning("推理第二步"));
        assertThat(extractor.feed("</think>正式回答")).containsExactly(StreamToken.text("正式回答"));
    }

    @Test
    @DisplayName("端到端集成测试：MockWebServer 推流 delta.reasoning_content 经 OpenAiModelFactory 完整路由至思考通道")
    void testEndToEndOpenAiStreamingWithReasoningContent() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            String ssePayload = String.join("\n",
                    "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"reasoning_content\":\"拆解思路，\",\"content\":null}}]}",
                    "",
                    "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,\"delta\":{\"reasoning_content\":\"得出答案。\"}}]}",
                    "",
                    "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"42\"},\"finish_reason\":\"stop\"}]}",
                    "",
                    "data: [DONE]",
                    "",
                    ""
            );
            server.enqueue(new MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                    .setBody(ssePayload));
            server.start();

            AiModelConfig config = new AiModelConfig();
            config.setApiKey("test-api-key");
            config.setBaseUrl(server.url("/v1").toString());
            config.setModelName("deepseek-reasoner");
            config.setTimeout(Duration.ofSeconds(10));

            OpenAiStreamingChatModel streamingModel = OpenAiModelFactory.createStreamingChatModel(config, List.of());

            SseEmitter emitter = mock(SseEmitter.class);
            SseTokenStreamBridge bridge = new SseTokenStreamBridge(emitter);
            StringBuilder reasoningCollected = new StringBuilder();
            StringBuilder textCollected = new StringBuilder();
            bridge.addListener(new io.github.atengk.boot.ai.streaming.event.AgentStreamListener() {
                @Override
                public void onReasoning(String token) {
                    reasoningCollected.append(token);
                }

                @Override
                public void onText(String token) {
                    textCollected.append(token);
                }
            });

            CountDownLatch doneLatch = new CountDownLatch(1);
            AtomicReference<Throwable> errRef = new AtomicReference<>();
            streamingModel.generate(List.of(UserMessage.from("计算结果")), new StreamingResponseHandler<>() {
                @Override
                public void onNext(String token) {
                    bridge.onNext(token);
                }

                @Override
                public void onComplete(Response<AiMessage> response) {
                    bridge.onComplete(response);
                    doneLatch.countDown();
                }

                @Override
                public void onError(Throwable error) {
                    errRef.set(error);
                    bridge.onError(error);
                    doneLatch.countDown();
                }
            });

            assertThat(doneLatch.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(errRef.get()).isNull();
            assertThat(reasoningCollected.toString()).isEqualTo("拆解思路，得出答案。");
            assertThat(textCollected.toString()).isEqualTo("42");
        }
    }
}
