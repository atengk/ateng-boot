package io.github.atengk.boot.storage.driver;

import io.github.atengk.boot.core.util.BatchSliceUtil;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import io.github.atengk.boot.storage.model.PrefixCleanupResult;
import io.github.atengk.boot.storage.model.PresignedDownloadRequest;
import io.github.atengk.boot.storage.model.PresignedUploadRequest;
import io.github.atengk.boot.storage.model.PresignedUrl;
import io.github.atengk.boot.storage.model.StorageChunkPart;
import io.github.atengk.boot.storage.model.StorageCursorPage;
import io.github.atengk.boot.storage.model.StorageObject;
import io.github.atengk.boot.storage.model.StorageUploadRequest;
import io.github.atengk.boot.storage.util.StorageSecurityUtil;

import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 统一存储协议驱动 SPI 契约
 * 抽象本地磁盘与 S3 兼容协议等底层物理存储介质的原子交互规范
 *
 * @author Ateng
 * @since 2026-10-17
 */
public interface StorageDriver extends AutoCloseable {

    /**
     * 释放底层存储驱动持有的连接池、网络通道或系统句柄（默认空实现）
     */
    @Override
    default void close() {
        // 默认空实现，由持有网络连接池的驱动（如 S3Driver）按需覆写
    }

    /**
     * 上传存储对象
     *
     * @param path        存储对象相对路径
     * @param in          对象输入流
     * @param contentType MIME 内容类型（若为 null 或空白由实现负责推导）
     * @param size        对象字节长度（流未知长度时传 -1）
     * @return 存储对象元数据
     */
    StorageObject upload(String path, InputStream in, String contentType, long size);

    /**
     * 上传存储对象（携带用户自定义元数据）
     *
     * @param path         存储对象相对路径
     * @param in           对象输入流
     * @param contentType  MIME 内容类型（若为 null 或空白由实现负责推导）
     * @param size         对象字节长度（流未知长度时传 -1）
     * @param userMetadata 用户自定义元数据键值对（S3 映射为 x-amz-meta-*，Local 驱动映射为对象元数据）
     * @return 存储对象元数据
     */
    default StorageObject upload(String path, InputStream in, String contentType, long size, Map<String, String> userMetadata) {
        return upload(path, in, contentType, size);
    }

    /**
     * 上传存储对象（携带用户自定义元数据与公共读访问权限控制）
     *
     * @param path         存储对象相对路径
     * @param in           对象输入流
     * @param contentType  MIME 内容类型（若为 null 或空白由实现负责推导）
     * @param size         对象字节长度（流未知长度时传 -1）
     * @param userMetadata 用户自定义元数据键值对
     * @param publicRead   是否赋予公共读取权限（S3 协议下注入 ObjectCannedACL.PUBLIC_READ）
     * @return 存储对象元数据
     */
    default StorageObject upload(String path, InputStream in, String contentType, long size, Map<String, String> userMetadata, boolean publicRead) {
        return upload(path, in, contentType, size, userMetadata);
    }

    /**
     * 当目标路径对象不存在时执行非覆盖上传（存在则抛出冲突异常）
     *
     * @param path         对象路径
     * @param in           输入流
     * @param contentType  MIME 类型
     * @param size         字节大小（未知可传 {@code -1}）
     * @param userMetadata 用户自定义元数据
     * @param publicRead   是否公共读
     * @return 上传后的对象元数据
     */
    default StorageObject uploadIfAbsent(String path, InputStream in, String contentType, long size, Map<String, String> userMetadata, boolean publicRead) {
        if (exists(path)) {
            throw new StorageException(StorageResultCode.STORAGE_OBJECT_ALREADY_EXISTS, "目标存储对象已存在，禁止覆盖写入: " + path);
        }
        return upload(path, in, contentType, size, userMetadata, publicRead);
    }

    /**
     * 按结构化上传请求执行对象级控制上传（支持存储分层、SSE/KMS 加密、Cache-Control、Content-Disposition 与对象标签）
     * <p>
     * 默认实现向后兼容既有自定义驱动；内置 {@code LocalDriver} 与 {@code S3Driver} 均提供原生完整实现。
     * </p>
     *
     * @param request 结构化上传请求对象（非空）
     * @return 存储对象元数据
     */
    default StorageObject upload(StorageUploadRequest request) {
        if (request == null) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "上传请求对象不能为空");
        }
        StorageObject uploaded = request.isOverwrite()
                ? upload(request.getPath(), request.getInputStream(), request.getContentType(),
                        request.getSize(), request.getUserMetadata(), request.isPublicRead())
                : uploadIfAbsent(request.getPath(), request.getInputStream(), request.getContentType(),
                        request.getSize(), request.getUserMetadata(), request.isPublicRead());
        if (request.getTags() != null && !request.getTags().isEmpty()) {
            try {
                setObjectTags(uploaded.getPath(), request.getTags());
            } catch (UnsupportedOperationException ignored) {
                // 兼容未实现标签能力的自定义驱动
            }
        }
        return uploaded;
    }

    /**
     * 上传公开可读存储对象（赋予公共读 Canned ACL 或对外直接访问权限）
     *
     * @param path 存储对象相对路径
     * @param in   对象输入流
     * @return 存储对象元数据
     */
    default StorageObject uploadPublic(String path, InputStream in) {
        return uploadPublic(path, in, null, -1);
    }

    /**
     * 携带明确 MIME 内容类型上传公开可读存储对象
     *
     * @param path        存储对象相对路径
     * @param in          对象输入流
     * @param contentType MIME 内容类型
     * @return 存储对象元数据
     */
    default StorageObject uploadPublic(String path, InputStream in, String contentType) {
        return uploadPublic(path, in, contentType, -1);
    }

    /**
     * 携带明确 MIME 内容类型与长度上传公开可读存储对象
     *
     * @param path        存储对象相对路径
     * @param in          对象输入流
     * @param contentType MIME 内容类型
     * @param size        数据流字节大小（未知时传 -1）
     * @return 存储对象元数据
     */
    default StorageObject uploadPublic(String path, InputStream in, String contentType, long size) {
        return upload(path, in, contentType, size, null, true);
    }

    /**
     * 获取公开存储桶或具有公开读取权限对象的永久直接访问链接 (Public URL)
     * 优先使用 domain 自定义域名/CDN 域名；若未配置 domain，S3 根据寻址模式动态拼接 endpoint 与 bucket；本地驱动返回相对或带 domain 路径
     *
     * @param path 存储对象相对路径
     * @return 永久直接访问 URL 字符串
     */
    String getUrl(String path);

    /**
     * 探查底层物理存储介质的健康状态与连通性
     *
     * @throws Exception 当底层存储不可用（如本地目录不存在/不可写、S3 存储桶无法访问等）时抛出异常
     */
    default void ping() throws Exception {
        // 默认空实现
    }

    /**
     * 下载存储对象输入流
     *
     * @param path 存储对象相对路径
     * @return 对象内容输入流（调用方负责关闭）
     */
    InputStream download(String path);

    /**
     * 分段下载存储对象指定字节范围内容输入流 (Byte-Range Read)
     *
     * @param path        存储对象相对路径
     * @param startOffset 起始字节偏移量（0-based，必须 >= 0）
     * @param length      需读取的字节长度（必须 > 0）
     * @return 字节切片输入流（调用方负责关闭）
     */
    default InputStream download(String path, long startOffset, long length) {
        throw new UnsupportedOperationException("Current storage driver does not support byte-range download");
    }

    /**
     * 获取存储对象元数据信息
     *
     * @param path 存储对象相对路径
     * @return 强类型元数据对象
     */
    StorageObject getMetadata(String path);

    /**
     * 获取指定存储对象的标签键值对映射 (Object Tagging)
     *
     * @param path 存储对象相对路径
     * @return 标签只读映射字典（无标签时返回空 Map，不返回 null）
     */
    default Map<String, String> getObjectTags(String path) {
        throw new UnsupportedOperationException("Current storage driver does not support object tagging");
    }

    /**
     * 设置指定存储对象的标签集合（覆盖式全量设置）
     *
     * @param path 存储对象相对路径
     * @param tags 标签键值对映射
     */
    default void setObjectTags(String path, Map<String, String> tags) {
        throw new UnsupportedOperationException("Current storage driver does not support object tagging");
    }

    /**
     * 删除指定存储对象的所有标签（天然幂等）
     *
     * @param path 存储对象相对路径
     */
    default void deleteObjectTags(String path) {
        throw new UnsupportedOperationException("Current storage driver does not support object tagging");
    }

    /**
     * 判断存储对象是否存在
     *
     * @param path 存储对象相对路径
     * @return true 存在，false 不存在
     */
    boolean exists(String path);

    /**
     * 删除指定存储对象（天然幂等）
     * 若目标对象原本即不存在，静默返回 true，杜绝异常中断
     *
     * @param path 存储对象相对路径
     * @return true 删除成功或原本不存在
     */
    boolean delete(String path);

    /**
     * 批量删除存储对象（天然幂等）
     *
     * @param paths 存储对象相对路径列表
     * @return true 批量删除成功
     */
    boolean deleteBatch(List<String> paths);

    /**
     * 删除指定路径前缀下的所有存储对象（天然幂等，流式分批删除）
     * 具备严格防误删熔断防卫：对空前缀、根路径 /、通配符 * 强行阻断抛出 StorageException(INVALID_PATH)
     *
     * @param prefix 目标路径前缀（如 "temp/logs"）
     * @return true 批量删除成功或原本无匹配对象
     */
    boolean deletePrefix(String prefix);

    /**
     * 删除指定目录及其内部包含的所有存储对象（天然幂等）
     * 具备严格防误删熔断防卫：对空路径、根路径 /、通配符 * 强行阻断抛出 StorageException(INVALID_PATH)
     *
     * @param dirPath 目标目录路径（如 "temp/logs" 或 "temp/logs/"）
     * @return true 目录及其子对象删除成功或原本不存在
     */
    default boolean deleteDirectory(String dirPath) {
        return deletePrefix(dirPath);
    }

    /**
     * 跨路径复制存储对象
     *
     * @param sourcePath 源对象相对路径
     * @param targetPath 目标对象相对路径
     * @return true 复制成功
     */
    boolean copy(String sourcePath, String targetPath);

    /**
     * 跨路径移动存储对象
     *
     * @param sourcePath 源对象相对路径
     * @param targetPath 目标对象相对路径
     * @return true 移动成功
     */
    boolean move(String sourcePath, String targetPath);

    /**
     * 列举指定前缀下的存储对象列表
     *
     * @param prefix    路径前缀（若为 null 或空白表示根目录）
     * @param recursive 是否递归遍历子目录（true 深度递归返回所有匹配文件；false 仅返回当前层级文件及直接子目录）
     * @return 存储对象列表（默认过滤以 . 开头的系统隐藏项）
     */
    List<StorageObject> list(String prefix, boolean recursive);

    /**
     * 基于游标令牌按页流式检索存储对象（海量对象防 OOM 真分页）
     * <p>
     * 默认实现基于 {@link #list(String, boolean)} 提供向后兼容游标切分；内置 {@code LocalDriver} 与 {@code S3Driver}
     * 均覆写为原生低内存增量游标实现。
     * </p>
     *
     * @param prefix            路径前缀（为 null 或空白表示根目录）
     * @param continuationToken 上一页返回的游标令牌（首页传 null 或空白）
     * @param maxKeys           单页最大返回对象数（必须 > 0，超过 1000 时内部自动收敛）
     * @param recursive         是否递归遍历子目录
     * @return 当前游标分页结果
     */
    default StorageCursorPage listCursor(String prefix, String continuationToken, int maxKeys, boolean recursive) {
        int effectiveMaxKeys = maxKeys > 0 ? Math.min(maxKeys, 1000) : 1000;
        List<StorageObject> all = list(prefix, recursive);
        if (all == null || all.isEmpty()) {
            return StorageCursorPage.builder()
                    .objects(Collections.emptyList())
                    .nextContinuationToken(null)
                    .truncated(false)
                    .maxKeys(effectiveMaxKeys)
                    .build();
        }
        int startIndex = 0;
        if (continuationToken != null && !continuationToken.isBlank()) {
            String trimmed = continuationToken.trim();
            try {
                startIndex = Integer.parseInt(trimmed);
                if (startIndex < 0) {
                    throw new StorageException(StorageResultCode.OPERATION_FAILED, "非法游标令牌: " + continuationToken);
                }
            } catch (NumberFormatException e) {
                throw new StorageException(StorageResultCode.OPERATION_FAILED, "非法游标令牌: " + continuationToken, e);
            }
        }
        if (startIndex >= all.size()) {
            return StorageCursorPage.builder()
                    .objects(Collections.emptyList())
                    .nextContinuationToken(null)
                    .truncated(false)
                    .maxKeys(effectiveMaxKeys)
                    .build();
        }
        int endIndex = Math.min(startIndex + effectiveMaxKeys, all.size());
        boolean hasMore = endIndex < all.size();
        List<StorageObject> pageItems = Collections.unmodifiableList(new ArrayList<>(all.subList(startIndex, endIndex)));
        return StorageCursorPage.builder()
                .objects(pageItems)
                .nextContinuationToken(hasMore ? String.valueOf(endIndex) : null)
                .truncated(hasMore)
                .maxKeys(effectiveMaxKeys)
                .build();
    }

    /**
     * 基于游标分页流式遍历指定前缀下的全部存储对象（零全量堆堆积，内置停滞游标防死循环护栏）
     *
     * @param prefix    路径前缀（为 null 或空白表示根目录）
     * @param recursive 是否递归遍历子目录
     * @param consumer  单对象消费回调（非空）
     */
    default void forEachObject(String prefix, boolean recursive, Consumer<StorageObject> consumer) {
        Objects.requireNonNull(consumer, "consumer 不能为空");
        String token = null;
        while (true) {
            StorageCursorPage page = listCursor(prefix, token, 1000, recursive);
            if (page == null) {
                break;
            }
            List<StorageObject> items = page.getObjects();
            if (items != null) {
                for (StorageObject item : items) {
                    if (item != null) {
                        consumer.accept(item);
                    }
                }
            }
            if (!page.isTruncated()) {
                break;
            }
            String nextToken = page.getNextContinuationToken();
            if (nextToken == null || nextToken.isBlank() || nextToken.equals(token)) {
                throw new StorageException(StorageResultCode.OPERATION_FAILED,
                        "检测到存储列举游标停滞或重复，已熔断防止无限循环: prefix=" + prefix);
            }
            token = nextToken;
        }
    }

    /**
     * 获取预签名只读下载外链凭证
     *
     * @param path     存储对象相对路径
     * @param duration 链接有效持续时长
     * @return 预签名外链模型
     */
    default PresignedUrl getPresignedUrl(String path, Duration duration) {
        return getPresignedUrl(PresignedDownloadRequest.builder()
                .path(path)
                .duration(duration)
                .build());
    }

    /**
     * 获取预签名只读下载外链凭证（指定自定义友好下载文件名）
     * 自动按照 RFC 5987 / RFC 6266 编码 Content-Disposition 响应头
     *
     * @param path             存储对象相对路径
     * @param duration         链接有效持续时长
     * @param downloadFilename 自定义下载文件名（如 "年度财务报表.xlsx"）
     * @return 预签名外链模型
     */
    default PresignedUrl getPresignedUrl(String path, Duration duration, String downloadFilename) {
        return getPresignedUrl(PresignedDownloadRequest.builder()
                .path(path)
                .duration(duration)
                .downloadFilename(downloadFilename)
                .build());
    }

    /**
     * 基于强类型配置构建预签名只读下载外链凭证
     * 支持定制有效时长、友好下载文件名、响应 Content-Type 与 Content-Disposition
     *
     * @param request 下载配置请求
     * @return 预签名外链模型
     */
    default PresignedUrl getPresignedUrl(PresignedDownloadRequest request) {
        throw new UnsupportedOperationException("Current storage driver does not support presigned download URL");
    }

    /**
     * 获取预签名直传写入外链凭证（极简重载，默认向后兼容）
     *
     * @param path     存储对象相对路径
     * @param duration 链接有效持续时长
     * @return 预签名外链模型
     */
    default PresignedUrl getPresignedUploadUrl(String path, Duration duration) {
        return getPresignedUploadUrl(PresignedUploadRequest.builder()
                .path(path)
                .duration(duration)
                .build());
    }

    /**
     * 基于强类型配置构建预签名直传写入外链凭证
     *
     * @param request 直传配置请求
     * @return 预签名外链模型
     */
    default PresignedUrl getPresignedUploadUrl(PresignedUploadRequest request) {
        throw new UnsupportedOperationException("Current storage driver does not support presigned upload URL");
    }

    /**
     * 获取大文件分片预签名直传外链凭证
     *
     * @param path       存储对象相对路径
     * @param uploadId   分片上传会话标识
     * @param chunkIndex 分片正序编号（从 1 开始，1-based）
     * @param duration   链接有效持续时长
     * @return 预签名外链模型
     */
    default PresignedUrl getPresignedUploadPartUrl(String path, String uploadId, int chunkIndex, Duration duration) {
        throw new UnsupportedOperationException("Current storage driver does not support presigned upload part URL");
    }

    /**
     * 初始化大文件分片上传会话
     *
     * @param path 目标存储对象路径
     * @return 全局唯一分片上传会话标识 uploadId
     */
    String initiateChunkedUpload(String path);

    /**
     * 初始化大文件分片上传会话（携带 MIME 内容类型、用户自定义元数据与公共读权限控制）
     *
     * @param path         目标存储对象路径
     * @param contentType  MIME 内容类型（为空时自动推导）
     * @param userMetadata 用户自定义元数据键值对
     * @param publicRead   是否赋予公共读取权限
     * @return 全局唯一分片上传会话标识 uploadId
     */
    default String initiateChunkedUpload(String path, String contentType, Map<String, String> userMetadata, boolean publicRead) {
        return initiateChunkedUpload(path);
    }

    /**
     * 查询指定分片上传会话已成功上传的分片清单（按 {@code chunkIndex} 升序排列）
     * <p>
     * 用于大文件客户端断网重连后的真断点续传，仅重传缺失分片。
     * </p>
     *
     * @param uploadId 分片上传会话标识
     * @return 已上传分片列表（无已上传分片时返回不可变空列表）
     */
    default List<StorageChunkPart> listUploadedChunks(String uploadId) {
        throw new UnsupportedOperationException("Current storage driver does not support listing uploaded chunks");
    }

    /**
     * 上传单个分片数据（1-based 序号）
     *
     * @param uploadId   分片上传会话标识
     * @param chunkIndex 分片正序编号（从 1 开始，1-based）
     * @param in         分片数据输入流
     * @param size       分片字节大小（未知时可传 -1）
     */
    void uploadChunk(String uploadId, int chunkIndex, InputStream in, long size);

    /**
     * 完成分片上传并正序合并碎片
     * 校验 1 ~ totalChunks 连续性，合并成功后自动清理临时碎片
     *
     * @param uploadId    分片上传会话标识
     * @param targetPath  最终合并落盘的目标对象路径
     * @param totalChunks 分片总片数（从 1 到 totalChunks 必须全部就绪）
     * @return 合并完成后的存储对象元数据
     */
    StorageObject completeChunkedUpload(String uploadId, String targetPath, int totalChunks);

    /**
     * 取消或中止分片上传会话并清理所有已上传碎片
     *
     * @param uploadId 分片上传会话标识
     */
    void abortChunkedUpload(String uploadId);

    /**
     * 扫描并清理超时未完成的孤儿分片碎片会话（运维与生命周期治理）
     *
     * @param maxAge 分片碎片最大存活保留寿命（超过此时长的未决分片被判定为孤儿碎片进行物理清理）
     * @return 成功清理释放的孤儿分片会话数量
     */
    default int cleanExpiredChunkSessions(Duration maxAge) {
        return 0;
    }

    /**
     * 按安全目录前缀与对象修改时间（TTL）扫描并分批幂等清理过期对象
     *
     * @param prefix                安全目录前缀（禁止根路径 / 或包含路径穿越段）
     * @param maxAge                对象最大存活保留时长（必须大于 0；lastModified 早于 now - maxAge 判定为超期）
     * @param batchSize             单批删除数量（<= 0 时使用默认值 500）
     * @param maxDeletePerRun       单次执行允许删除的最大对象数（<= 0 表示不限制）
     * @param pruneEmptyDirectories 清理完成后是否回收前缀内部空目录
     * @return 前缀清理统计结果
     */
    default PrefixCleanupResult cleanExpiredObjects(
            String prefix,
            Duration maxAge,
            int batchSize,
            int maxDeletePerRun,
            boolean pruneEmptyDirectories) {
        return cleanExpiredObjects(prefix, maxAge, batchSize, maxDeletePerRun, pruneEmptyDirectories, Instant.now());
    }

    /**
     * 按安全目录前缀、指定基准时间与对象修改时间（TTL）扫描并分批幂等清理过期对象
     *
     * @param prefix                安全目录前缀（禁止根路径 / 或包含路径穿越段）
     * @param maxAge                对象最大存活保留时长（必须大于 0；lastModified 早于 now - maxAge 判定为超期）
     * @param batchSize             单批删除数量（<= 0 时使用默认值 500）
     * @param maxDeletePerRun       单次执行允许删除的最大对象数（<= 0 表示不限制）
     * @param pruneEmptyDirectories 清理完成后是否回收前缀内部空目录
     * @param now                   基准当前时间（为空时回退至 {@link Instant#now()}）
     * @return 前缀清理统计结果
     */
    default PrefixCleanupResult cleanExpiredObjects(
            String prefix,
            Duration maxAge,
            int batchSize,
            int maxDeletePerRun,
            boolean pruneEmptyDirectories,
            Instant now) {
        String safePrefix = StorageSecurityUtil.validateLifecyclePrefix(prefix);
        if (maxAge == null || maxAge.isNegative() || maxAge.isZero()) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "生命周期清理 TTL maxAge 必须大于 0");
        }
        Instant effectiveNow = now != null ? now : Instant.now();
        Instant cutoff = effectiveNow.minus(maxAge);
        int effectiveBatchSize = batchSize > 0 ? Math.min(batchSize, 1000) : 500;
        long startNanos = System.nanoTime();

        List<StorageObject> objects = list(safePrefix, true);
        long scannedCount = 0;
        List<String> expiredPaths = new ArrayList<>();
        boolean truncated = false;
        if (objects != null) {
            for (StorageObject obj : objects) {
                if (obj == null || obj.isDirectory() || obj.getPath() == null || obj.getPath().isBlank()) {
                    continue;
                }
                scannedCount++;
                Instant lastModified = obj.getLastModified();
                if (lastModified != null && lastModified.isBefore(cutoff)) {
                    if (maxDeletePerRun > 0 && expiredPaths.size() >= maxDeletePerRun) {
                        truncated = true;
                        break;
                    }
                    expiredPaths.add(obj.getPath());
                }
            }
        }

        long deletedCount = 0;
        long failedCount = 0;
        for (List<String> slice : BatchSliceUtil.slice(expiredPaths, effectiveBatchSize)) {
            try {
                if (deleteBatch(slice)) {
                    deletedCount += slice.size();
                } else {
                    failedCount += slice.size();
                }
            } catch (Exception batchEx) {
                for (String path : slice) {
                    try {
                        if (delete(path)) {
                            deletedCount++;
                        } else {
                            failedCount++;
                        }
                    } catch (Exception singleEx) {
                        failedCount++;
                    }
                }
            }
        }

        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
        return PrefixCleanupResult.builder()
                .prefix(safePrefix)
                .scannedCount(scannedCount)
                .expiredCount(expiredPaths.size())
                .deletedCount(deletedCount)
                .failedCount(failedCount)
                .prunedDirectoryCount(0L)
                .truncated(truncated)
                .elapsedMillis(elapsedMillis)
                .build();
    }

    /**
     * 获取驱动健康探测与诊断上下文信息字典
     *
     * @return 包含驱动类型与核心定位信息的诊断字典
     */
    default Map<String, Object> getDiagnostics() {
        return Collections.emptyMap();
    }
}
