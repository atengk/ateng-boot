package io.github.atengk.boot.storage.interceptor;

/**
 * 存储核心操作可插拔拦截器 SPI
 * <p>
 * 面向租户配额管控、敏感文件审计、内容病毒扫描、统一元数据注入与外发监控等企业横切场景。
 * 全部钩子均提供空 {@code default} 实现并支持 Spring {@code @Order} / {@code Ordered} 排序：
 * </p>
 * <ul>
 *     <li><b>前置钩子（{@code beforeUpload} / {@code beforeDownload} / {@code beforeDelete}）</b>：严格 Fail-Fast，
 *     任意拦截器抛出异常即立即阻断后续物理存储写入、读取或删除；上传前置阶段允许按需补充 {@code userMetadata} / {@code tags} / {@code contentType}；</li>
 *     <li><b>后置钩子（{@code afterUpload} / {@code afterDownload} / {@code afterDelete}）</b>：严格 Fail-Safe，
 *     单点审计异常记录告警并隔离，绝不冲垮已完成落盘的主业务流程（致命 JVM {@link VirtualMachineError} 除外）。</li>
 * </ul>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public interface StorageInterceptor {

    /**
     * 对象上传前置拦截钩子（Fail-Fast）
     *
     * @param context 本次上传操作上下文
     */
    default void beforeUpload(StorageOperationContext context) {
    }

    /**
     * 对象上传后置回调钩子（Fail-Safe）
     *
     * @param context 本次上传操作上下文（包含落盘结果 {@code result}、耗时 {@code duration} 或失败异常 {@code error}）
     */
    default void afterUpload(StorageOperationContext context) {
    }

    /**
     * 对象下载前置拦截钩子（Fail-Fast）
     *
     * @param context 本次下载操作上下文
     */
    default void beforeDownload(StorageOperationContext context) {
    }

    /**
     * 对象下载后置回调钩子（Fail-Safe）
     *
     * @param context 本次下载操作上下文（包含耗时 {@code duration} 或失败异常 {@code error}）
     */
    default void afterDownload(StorageOperationContext context) {
    }

    /**
     * 对象删除前置拦截钩子（Fail-Fast）
     *
     * @param context 本次删除操作上下文
     */
    default void beforeDelete(StorageOperationContext context) {
    }

    /**
     * 对象删除后置回调钩子（Fail-Safe）
     *
     * @param context 本次删除操作上下文（包含耗时 {@code duration} 或失败异常 {@code error}）
     */
    default void afterDelete(StorageOperationContext context) {
    }
}
