package io.github.atengk.boot.ai.streaming;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.atengk.boot.core.util.JsonUtil;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;
import okio.Okio;
import okio.Source;
import okio.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * OpenAI 兼容 SSE 流式响应 {@code delta.reasoning_content} 结构化思考链适配器
 * <p>
 * 在流式响应为 {@code text/event-stream} 且底层 JSON 分片携带独立的 {@code choices[i].delta.reasoning_content}
 * 字段（如 DeepSeek Reasoner、阿里百炼 Qwen-QwQ、OpenAI 推理兼容网关）时，将其平滑包裹为标准
 * {@code <think>...</think>} 标签并填入 {@code delta.content}，避免上层 LangChain4j 协议栈静默丢弃推理文本；
 * 对于不含 {@code reasoning_content} 的常规流式响应执行零解析直通，开销可忽略。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class ReasoningContentSseInterceptor implements Interceptor {

    private static final Logger log = LoggerFactory.getLogger(ReasoningContentSseInterceptor.class);

    private static final String SSE_DATA_PREFIX = "data:";
    private static final String SSE_DONE_MARKER = "[DONE]";
    private static final String REASONING_FIELD_MARKER = "\"reasoning_content\"";

    @Override
    public Response intercept(Chain chain) throws IOException {
        Response response = chain.proceed(chain.request());
        ResponseBody body = response.body();
        if (body == null || !isEventStream(body.contentType())) {
            return response;
        }
        BufferedSource transformedSource = Okio.buffer(new SseReasoningAdaptingSource(body.source()));
        ResponseBody wrappedBody = ResponseBody.create(transformedSource, body.contentType(), -1L);
        return response.newBuilder().body(wrappedBody).build();
    }

    private static boolean isEventStream(MediaType mediaType) {
        if (mediaType == null) {
            return false;
        }
        return "text".equalsIgnoreCase(mediaType.type())
                && "event-stream".equalsIgnoreCase(mediaType.subtype());
    }

    /**
     * 将单行 SSE 事件行中的 {@code choices[*].delta.reasoning_content} 转换为可被 {@link ReasonerTokenExtractor}
     * 与上层标准流式客户端直接消费的增量文本。
     *
     * @param line                  单行 SSE 文本（不含行尾换行符）
     * @param inReasoningBlockState 长度为 1 的状态槽，跨分片记录当前是否处于推理标签块内
     * @return 适配后的单行 SSE 文本
     */
    public static String transformSseLine(String line, boolean[] inReasoningBlockState) {
        if (line == null || !line.startsWith(SSE_DATA_PREFIX)) {
            return line;
        }
        String payload = line.substring(SSE_DATA_PREFIX.length()).trim();
        if (!StringUtils.hasText(payload) || SSE_DONE_MARKER.equals(payload)) {
            if (inReasoningBlockState != null && inReasoningBlockState.length > 0) {
                inReasoningBlockState[0] = false;
            }
            return line;
        }
        boolean inReasoning = inReasoningBlockState != null && inReasoningBlockState.length > 0 && inReasoningBlockState[0];
        if (!inReasoning && !payload.contains(REASONING_FIELD_MARKER)) {
            return line;
        }
        try {
            ObjectMapper mapper = JsonUtil.getObjectMapper();
            JsonNode root = mapper.readTree(payload);
            if (!(root instanceof ObjectNode rootObj)) {
                return line;
            }
            JsonNode choicesNode = rootObj.get("choices");
            if (!(choicesNode instanceof ArrayNode choices) || choices.isEmpty()) {
                return line;
            }
            boolean modified = false;
            for (JsonNode choice : choices) {
                if (!(choice instanceof ObjectNode choiceObj)) {
                    continue;
                }
                JsonNode deltaNode = choiceObj.get("delta");
                if (!(deltaNode instanceof ObjectNode deltaObj)) {
                    continue;
                }
                String reasoning = readNonNullText(deltaObj.get("reasoning_content"));
                String content = readNonNullText(deltaObj.get("content"));
                JsonNode finishReasonNode = choiceObj.get("finish_reason");
                boolean hasFinishReason = finishReasonNode != null && !finishReasonNode.isNull()
                        && StringUtils.hasText(finishReasonNode.asText());

                if (StringUtils.hasLength(reasoning)) {
                    StringBuilder combined = new StringBuilder();
                    if (!inReasoning) {
                        combined.append("<think>");
                        inReasoning = true;
                    }
                    combined.append(reasoning);
                    if (StringUtils.hasLength(content)) {
                        combined.append("</think>").append(content);
                        inReasoning = false;
                    }
                    deltaObj.remove("reasoning_content");
                    deltaObj.put("content", combined.toString());
                    modified = true;
                } else if (inReasoning) {
                    if (StringUtils.hasLength(content)) {
                        deltaObj.put("content", "</think>" + content);
                        inReasoning = false;
                        modified = true;
                    } else if (hasFinishReason) {
                        deltaObj.put("content", "</think>");
                        inReasoning = false;
                        modified = true;
                    }
                }
            }
            if (inReasoningBlockState != null && inReasoningBlockState.length > 0) {
                inReasoningBlockState[0] = inReasoning;
            }
            if (!modified) {
                return line;
            }
            return SSE_DATA_PREFIX + " " + mapper.writeValueAsString(rootObj);
        } catch (Exception ex) {
            log.debug("SSE reasoning_content 行适配跳过，保留原文: {}", ex.getMessage());
            return line;
        }
    }

    private static String readNonNullText(JsonNode node) {
        if (node == null || node.isNull() || !node.isTextual()) {
            return null;
        }
        return node.asText();
    }

    /**
     * 按行流式改写 OkHttp SSE ResponseBody 的增量适配器（保持逐包实时到达语义）
     */
    private static final class SseReasoningAdaptingSource implements Source {

        private final BufferedSource delegate;
        private final Buffer outputBuffer = new Buffer();
        private final boolean[] inReasoningState = new boolean[]{false};
        private boolean eof = false;

        private SseReasoningAdaptingSource(BufferedSource delegate) {
            this.delegate = delegate;
        }

        @Override
        public long read(Buffer sink, long byteCount) throws IOException {
            if (byteCount <= 0L) {
                return 0L;
            }
            while (outputBuffer.size() == 0L && !eof) {
                String line = delegate.readUtf8Line();
                if (line == null) {
                    eof = true;
                    break;
                }
                String adapted = transformSseLine(line, inReasoningState);
                outputBuffer.write(adapted.getBytes(StandardCharsets.UTF_8));
                outputBuffer.writeByte('\n');
            }
            if (outputBuffer.size() == 0L) {
                return -1L;
            }
            return outputBuffer.read(sink, Math.min(byteCount, outputBuffer.size()));
        }

        @Override
        public Timeout timeout() {
            return delegate.timeout();
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
