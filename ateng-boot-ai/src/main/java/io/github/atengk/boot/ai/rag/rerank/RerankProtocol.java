package io.github.atengk.boot.ai.rag.rerank;

/**
 * 文档重排模型接口通信协议方言枚举
 *
 * @author Ateng
 * @since 2026-12-16
 */
public enum RerankProtocol {

    /**
     * 自动识别协议：当请求地址包含 dashscope.aliyuncs.com 或 /services/rerank/ 时自动切换为百炼原生协议，
     * 其余端点默认按标准 OpenAI/TEI 兼容协议通信
     */
    AUTO,

    /**
     * 标准 OpenAI / SiliconFlow / HuggingFace TEI / Cohere 兼容协议
     */
    OPENAI_COMPATIBLE,

    /**
     * 阿里云百炼（DashScope）原生文本排序协议（input/parameters 与 output.results 契约）
     */
    DASHSCOPE
}
