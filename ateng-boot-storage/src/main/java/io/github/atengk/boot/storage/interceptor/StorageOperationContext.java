package io.github.atengk.boot.storage.interceptor;

import io.github.atengk.boot.storage.model.StorageObject;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 存储拦截器操作上下文模型
 * <p>
 * 贯穿 {@link StorageInterceptor} 前置校验与后置审计阶段，承载存储源标识、动作类型、入口渠道、
 * 对象路径、元数据与执行结果快照，便于业务方实现租户配额管控、病毒查杀、合规审计或元数据注入。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StorageOperationContext {

    /**
     * 入口渠道常量：经由 {@code StorageTemplate} Java 门面调用
     */
    public static final String CHANNEL_TEMPLATE = "TEMPLATE";

    /**
     * 入口渠道常量：经由本地预签名 HTTP 直传/下载端点调用
     */
    public static final String CHANNEL_PRESIGNED_DIRECT = "PRESIGNED_DIRECT";

    /**
     * 操作类型常量：上传对象
     */
    public static final String OP_UPLOAD = "upload";

    /**
     * 操作类型常量：下载对象
     */
    public static final String OP_DOWNLOAD = "download";

    /**
     * 操作类型常量：删除对象
     */
    public static final String OP_DELETE = "delete";

    /**
     * 目标存储源标识（如 {@code primary}、{@code backup}）
     */
    private String sourceKey;

    /**
     * 标准化操作类型（{@code upload} / {@code download} / {@code delete}）
     */
    private String operation;

    /**
     * 调用入口渠道（{@link #CHANNEL_TEMPLATE} 或 {@link #CHANNEL_PRESIGNED_DIRECT}）
     */
    @Builder.Default
    private String channel = CHANNEL_TEMPLATE;

    /**
     * 归一化后的目标对象相对路径
     */
    private String path;

    /**
     * 对象 MIME 内容类型（上传前允许拦截器按需补齐或改写）
     */
    private String contentType;

    /**
     * 已知对象字节大小（未知流长度时为 {@code -1}）
     */
    @Builder.Default
    private long size = -1L;

    /**
     * 用户自定义元数据（上传前可增补键值，最终合并落盘）
     */
    private Map<String, String> userMetadata;

    /**
     * 对象业务标签（上传前可增补键值）
     */
    private Map<String, String> tags;

    /**
     * 操作执行耗时（仅后置回调阶段有效）
     */
    private Duration duration;

    /**
     * 操作成功返回的对象元数据快照（仅上传等返回元数据的后置阶段有效）
     */
    private StorageObject result;

    /**
     * 操作失败时的异常对象（仅异常后置阶段有效）
     */
    private Throwable error;

    /**
     * 拦截器间传递的扩展属性字典（按需懒初始化）
     */
    private Map<String, Object> attributes;

    /**
     * 写入拦截器扩展属性（供前置与后置钩子协同传递上下文）
     *
     * @param key   属性键
     * @param value 属性值
     */
    public void putAttribute(String key, Object value) {
        if (key == null) {
            return;
        }
        if (this.attributes == null) {
            this.attributes = new LinkedHashMap<>();
        }
        this.attributes.put(key, value);
    }

    /**
     * 读取拦截器扩展属性
     *
     * @param key 属性键
     * @return 属性值，不存在时返回 {@code null}
     */
    public Object getAttribute(String key) {
        if (key == null || this.attributes == null) {
            return null;
        }
        return this.attributes.get(key);
    }

    /**
     * 获取只读扩展属性视图
     *
     * @return 不可变属性映射
     */
    public Map<String, Object> getAttributesView() {
        return this.attributes == null ? Collections.emptyMap() : Collections.unmodifiableMap(this.attributes);
    }
}
