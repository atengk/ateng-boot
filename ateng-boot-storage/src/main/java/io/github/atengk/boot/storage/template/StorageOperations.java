package io.github.atengk.boot.storage.template;

import io.github.atengk.boot.core.model.PageQuery;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.storage.model.HashAlgorithm;
import io.github.atengk.boot.storage.model.PrefixCleanupResult;
import io.github.atengk.boot.storage.model.PresignedDownloadRequest;
import io.github.atengk.boot.storage.model.PresignedUploadRequest;
import io.github.atengk.boot.storage.model.PresignedUrl;
import io.github.atengk.boot.storage.model.StorageChunkPart;
import io.github.atengk.boot.storage.model.StorageCursorPage;
import io.github.atengk.boot.storage.model.StorageObject;
import io.github.atengk.boot.storage.model.StorageUploadRequest;
import io.github.atengk.boot.storage.resource.StorageResource;
import io.github.atengk.boot.storage.util.StorageHashUtil;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 存储操作高阶门面契约接口
 *
 * @author Ateng
 * @since 2026-10-17
 */
public interface StorageOperations {

    /**
     * 上传输入流到指定存储路径（自动推导 MIME 与计算大小）
     *
     * @param path 目标相对路径
     * @param in   输入流
     * @return 存储元数据对象
     */
    StorageObject upload(String path, InputStream in);

    /**
     * 携带明确 MIME 内容类型上传输入流
     *
     * @param path        目标相对路径
     * @param in          输入流
     * @param contentType MIME 内容类型
     * @return 存储元数据对象
     */
    StorageObject upload(String path, InputStream in, String contentType);

    /**
     * 完整参数上传输入流
     *
     * @param path        目标相对路径
     * @param in          输入流
     * @param contentType MIME 内容类型
     * @param size        数据流字节大小（未知时传 -1）
     * @return 存储元数据对象
     */
    StorageObject upload(String path, InputStream in, String contentType, long size);

    /**
     * 完整参数上传输入流（携带用户自定义元数据）
     *
     * @param path         目标相对路径
     * @param in           输入流
     * @param contentType  MIME 内容类型
     * @param size         数据流字节大小（未知时传 -1）
     * @param userMetadata 用户自定义元数据键值对（S3 映射为 x-amz-meta-*，Local 驱动映射为对象元数据）
     * @return 存储元数据对象
     */
    StorageObject upload(String path, InputStream in, String contentType, long size, Map<String, String> userMetadata);

    /**
     * 携带明确 MIME 内容类型与元数据上传输入流
     *
     * @param path         目标相对路径
     * @param in           输入流
     * @param contentType  MIME 内容类型
     * @param userMetadata 用户自定义元数据键值对
     * @return 存储元数据对象
     */
    default StorageObject upload(String path, InputStream in, String contentType, Map<String, String> userMetadata) {
        return upload(path, in, contentType, -1, userMetadata);
    }

    /**
     * 携带用户自定义元数据上传输入流（自动推导 MIME 与计算大小）
     *
     * @param path         目标相对路径
     * @param in           输入流
     * @param userMetadata 用户自定义元数据键值对
     * @return 存储元数据对象
     */
    default StorageObject upload(String path, InputStream in, Map<String, String> userMetadata) {
        return upload(path, in, null, -1, userMetadata);
    }

    /**
     * 单参快捷上传 Spring Web MultipartFile 表单文件
     * 自动提取原始文件扩展名并按日期目录（yyyy/MM/dd/uuid[.ext]）归档生成唯一安全路径
     *
     * @param file 表单上传文件
     * @return 存储元数据对象（包含自动归档路径）
     */
    StorageObject upload(MultipartFile file);

    /**
     * 上传 Spring Web MultipartFile 表单文件
     *
     * @param path 目标相对路径
     * @param file 表单上传文件
     * @return 存储元数据对象
     */
    StorageObject upload(String path, MultipartFile file);

    /**
     * 上传 Spring Web MultipartFile 表单文件（携带用户自定义元数据）
     *
     * @param path         目标相对路径
     * @param file         表单上传文件
     * @param userMetadata 用户自定义元数据键值对
     * @return 存储元数据对象
     */
    StorageObject upload(String path, MultipartFile file, Map<String, String> userMetadata);

    /**
     * 完整参数上传输入流（携带用户自定义元数据与公共读访问权限控制）
     *
     * @param path         目标相对路径
     * @param in           输入流
     * @param contentType  MIME 内容类型
     * @param size         数据流字节大小（未知时传 -1）
     * @param userMetadata 用户自定义元数据键值对
     * @param publicRead   是否赋予公共读取权限（S3 协议下注入 ObjectCannedACL.PUBLIC_READ）
     * @return 存储元数据对象
     */
    StorageObject upload(String path, InputStream in, String contentType, long size, Map<String, String> userMetadata, boolean publicRead);

    /**
     * 基于结构化请求对象执行统一上传（支持自定义元数据、公共读与覆盖控制）
     *
     * @param request 统一上传请求对象
     * @return 存储元数据对象
     */
    StorageObject upload(StorageUploadRequest request);

    /**
     * 当目标路径不存在时上传 MultipartFile 表单文件（已存在则抛出 40024 冲突异常）
     *
     * @param file 表单上传文件
     * @param path 目标相对路径
     * @return 存储元数据对象
     */
    StorageObject uploadIfAbsent(MultipartFile file, String path);

    /**
     * 当目标路径不存在时上传输入流（已存在则抛出 40024 冲突异常）
     *
     * @param in          输入流
     * @param path        目标相对路径
     * @param contentType MIME 内容类型
     * @param size        数据流字节大小（未知时传 -1）
     * @return 存储元数据对象
     */
    StorageObject uploadIfAbsent(InputStream in, String path, String contentType, long size);

    /**
     * 当目标路径不存在时按结构化请求对象执行非覆盖上传（已存在则抛出 40024 冲突异常）
     *
     * @param request 统一上传请求对象
     * @return 存储元数据对象
     */
    StorageObject uploadIfAbsent(StorageUploadRequest request);

    /**
     * 上传 MultipartFile 表单文件，并绑定 Spring 事务回滚补偿删除（无活动事务时正常上传）
     *
     * @param file 表单上传文件
     * @param path 目标相对路径
     * @return 存储元数据对象
     */
    StorageObject uploadWithRollbackDelete(MultipartFile file, String path);

    /**
     * 上传输入流，并绑定 Spring 事务回滚补偿删除（无活动事务时正常上传）
     *
     * @param in          输入流
     * @param path        目标相对路径
     * @param contentType MIME 内容类型
     * @param size        数据流字节大小（未知时传 -1）
     * @return 存储元数据对象
     */
    StorageObject uploadWithRollbackDelete(InputStream in, String path, String contentType, long size);

    /**
     * 按结构化请求对象上传文件，并绑定 Spring 事务回滚补偿删除（无活动事务时正常上传）
     *
     * @param request 统一上传请求对象
     * @return 存储元数据对象
     */
    StorageObject uploadWithRollbackDelete(StorageUploadRequest request);

    /**
     * 注册 Spring 事务回滚补偿删除动作（事务回滚时自动删除指定路径对象，无活动事务时静默跳过）
     *
     * @param path 目标相对路径
     */
    void registerRollbackDelete(String path);

    /**
     * 上传公开可读对象（自动推导 MIME 与计算大小，赋予公共读权限）
     *
     * @param path 目标相对路径
     * @param in   输入流
     * @return 存储元数据对象
     */
    default StorageObject uploadPublic(String path, InputStream in) {
        return uploadPublic(path, in, null, -1);
    }

    /**
     * 携带明确 MIME 内容类型上传公开可读对象
     *
     * @param path        目标相对路径
     * @param in          输入流
     * @param contentType MIME 内容类型
     * @return 存储元数据对象
     */
    default StorageObject uploadPublic(String path, InputStream in, String contentType) {
        return uploadPublic(path, in, contentType, -1);
    }

    /**
     * 完整参数上传公开可读对象
     *
     * @param path        目标相对路径
     * @param in          输入流
     * @param contentType MIME 内容类型
     * @param size        数据流字节大小（未知时传 -1）
     * @return 存储元数据对象
     */
    default StorageObject uploadPublic(String path, InputStream in, String contentType, long size) {
        return upload(path, in, contentType, size, null, true);
    }

    /**
     * 上传 Spring Web MultipartFile 表单文件为公开可读对象
     *
     * @param path 目标相对路径
     * @param file 表单上传文件
     * @return 存储元数据对象
     */
    StorageObject uploadPublic(String path, MultipartFile file);

    /**
     * 下载目标对象内容输入流
     *
     * @param path 目标相对路径
     * @return 输入流（调用方负责关闭）
     */
    InputStream download(String path);

    /**
     * 分段下载存储对象指定字节范围内容输入流 (Byte-Range Read)
     *
     * @param path        目标相对路径
     * @param startOffset 起始字节偏移量（0-based，必须 >= 0）
     * @param length      需读取的字节长度（必须 > 0）
     * @return 字节切片输入流（调用方负责关闭）
     */
    InputStream download(String path, long startOffset, long length);

    /**
     * 流式下载存储对象并直接写出至目标输出流（自动关闭源输入流，不关闭调用方传入的 {@code out}）
     *
     * @param path 目标相对路径
     * @param out  目标输出流（非空）
     * @return 实际写入的总字节数
     */
    default long downloadTo(String path, OutputStream out) {
        throw new UnsupportedOperationException("Current storage operations does not support streaming downloadTo(OutputStream)");
    }

    /**
     * 流式下载存储对象并原子落盘至本地目标文件（先写同目录临时文件，完整落盘后原子替换，异常自动清理临时文件）
     *
     * @param path       目标相对路径
     * @param targetFile 本地目标落盘文件路径（非空）
     * @return 实际落盘的总字节数
     */
    default long downloadTo(String path, Path targetFile) {
        throw new UnsupportedOperationException("Current storage operations does not support atomic downloadTo(Path)");
    }

    /**
     * 流式下载存储对象并通过 HTTP 响应写出（前置验存不污染错误响应，自动下发 {@code nosniff} 与 RFC 6266 下载头）
     *
     * @param path             目标相对路径
     * @param response         HTTP 响应对象（非空）
     * @param downloadFilename 客户端友好下载文件名（为空时回退对象文件名）
     */
    default void downloadToResponse(String path, HttpServletResponse response, String downloadFilename) {
        throw new UnsupportedOperationException("Current storage operations does not support downloadToResponse");
    }

    /**
     * 流式下载存储对象并通过 HTTP 响应写出（默认使用对象原始文件名）
     *
     * @param path     目标相对路径
     * @param response HTTP 响应对象（非空）
     */
    default void downloadToResponse(String path, HttpServletResponse response) {
        downloadToResponse(path, response, null);
    }

    /**
     * 获取 Spring 原生资源载荷
     *
     * @param path 目标相对路径
     * @return StorageResource 实例
     */
    StorageResource getResource(String path);

    /**
     * 获取存储对象元数据
     *
     * @param path 目标相对路径
     * @return 存储元数据对象
     */
    StorageObject getMetadata(String path);

    /**
     * 获取指定存储对象的标签键值对映射 (Object Tagging)
     *
     * @param path 目标相对路径
     * @return 标签只读映射字典（无标签时返回空 Map，不返回 null）
     */
    Map<String, String> getObjectTags(String path);

    /**
     * 设置指定存储对象的标签集合（覆盖式全量设置）
     *
     * @param path 目标相对路径
     * @param tags 标签键值对映射
     */
    void setObjectTags(String path, Map<String, String> tags);

    /**
     * 删除指定存储对象的所有标签（天然幂等）
     *
     * @param path 目标相对路径
     */
    void deleteObjectTags(String path);

    /**
     * 判断对象是否存在
     *
     * @param path 目标相对路径
     * @return true 存在，false 不存在
     */
    boolean exists(String path);

    /**
     * 删除目标存储对象（天然幂等）
     * 若目标对象原本不存在，静默返回 true
     *
     * @param path 目标相对路径
     * @return true 操作成功
     */
    boolean delete(String path);

    /**
     * 批量删除存储对象（天然幂等）
     *
     * @param paths 目标相对路径列表
     * @return true 操作成功
     */
    boolean deleteBatch(List<String> paths);

    /**
     * 在当前 Spring 事务成功提交后延迟物理删除目标对象（无活动事务时平滑降级为立即物理删除）
     *
     * @param path 目标相对路径
     */
    void deleteAfterCommit(String path);

    /**
     * 在当前 Spring 事务成功提交后延迟批量物理删除目标对象（无活动事务时平滑降级为立即批量删除）
     *
     * @param paths 目标相对路径列表
     */
    void deleteBatchAfterCommit(List<String> paths);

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
     * 跨存储源复制对象（同驱动直连短路，跨驱动则流式同步元数据与内容）
     *
     * @param sourcePath      当前存储源的源对象路径
     * @param targetSourceKey 目标存储源标识
     * @param targetPath      目标存储源下的目标对象路径
     * @return 目标存储源落盘后的对象元数据
     */
    StorageObject copyTo(String sourcePath, String targetSourceKey, String targetPath);

    /**
     * 跨存储源移动对象（目标写完并校验通过后才删除源对象，确保异常时源文件不受损）
     *
     * @param sourcePath      当前存储源的源对象路径
     * @param targetSourceKey 目标存储源标识
     * @param targetPath      目标存储源下的目标对象路径
     * @return 目标存储源落盘后的对象元数据
     */
    StorageObject moveTo(String sourcePath, String targetSourceKey, String targetPath);

    /**
     * 上传纯文本字符串（默认 UTF-8 编码）
     *
     * @param path    目标相对路径
     * @param content 文本内容
     * @return 存储元数据对象
     */
    default StorageObject uploadString(String path, String content) {
        return uploadString(path, content, StandardCharsets.UTF_8);
    }

    /**
     * 上传纯文本字符串（指定字符集）
     *
     * @param path    目标相对路径
     * @param content 文本内容
     * @param charset 字符编码
     * @return 存储元数据对象
     */
    StorageObject uploadString(String path, String content, Charset charset);

    /**
     * 下载对象为纯文本字符串（默认 UTF-8 编码）
     *
     * @param path 目标相对路径
     * @return 文本内容
     */
    default String downloadString(String path) {
        return downloadString(path, StandardCharsets.UTF_8);
    }

    /**
     * 下载对象为纯文本字符串（指定字符集）
     *
     * @param path    目标相对路径
     * @param charset 字符编码
     * @return 文本内容
     */
    String downloadString(String path, Charset charset);

    /**
     * 上传字节数组（自动推导 MIME）
     *
     * @param path  目标相对路径
     * @param bytes 字节数据
     * @return 存储元数据对象
     */
    default StorageObject uploadBytes(String path, byte[] bytes) {
        return uploadBytes(path, bytes, null);
    }

    /**
     * 上传字节数组（指定 MIME 类型）
     *
     * @param path        目标相对路径
     * @param bytes       字节数据
     * @param contentType MIME 内容类型
     * @return 存储元数据对象
     */
    StorageObject uploadBytes(String path, byte[] bytes, String contentType);

    /**
     * 下载对象为完整字节数组
     *
     * @param path 目标相对路径
     * @return 字节数组
     */
    byte[] downloadBytes(String path);

    /**
     * 上传 POJO 为 JSON 存储对象
     *
     * @param path 目标相对路径
     * @param pojo 业务对象
     * @return 存储元数据对象
     */
    StorageObject uploadJson(String path, Object pojo);

    /**
     * 下载 JSON 存储对象并反序列化为指定类型 POJO
     *
     * @param path  目标相对路径
     * @param clazz 目标类型 Class
     * @param <T>   目标泛型
     * @return 业务对象
     */
    <T> T downloadJson(String path, Class<T> clazz);

    /**
     * 平铺列举指定前缀下的存储对象（默认非递归，仅返回当前层级文件及直接子目录）
     *
     * @param prefix 路径前缀（若为 null 或空白表示根目录）
     * @return 存储对象列表（默认过滤系统隐藏项）
     */
    default List<StorageObject> list(String prefix) {
        return list(prefix, false);
    }

    /**
     * 列举指定前缀下的存储对象
     *
     * @param prefix    路径前缀（若为 null 或空白表示根目录）
     * @param recursive 是否递归遍历子目录
     * @return 存储对象列表（默认过滤系统隐藏项）
     */
    List<StorageObject> list(String prefix, boolean recursive);

    /**
     * 分页检索指定前缀下的存储对象（默认非递归，平铺返回当前层级）
     *
     * @param prefix    路径前缀（若为 null 或空白表示根目录）
     * @param pageQuery 分页参数（页码与页大小）
     * @return 标准分页结果对象
     */
    default PageResult<StorageObject> listPage(String prefix, PageQuery pageQuery) {
        return listPage(prefix, pageQuery, false);
    }

    /**
     * 分页检索指定前缀下的存储对象
     *
     * @param prefix    路径前缀（若为 null 或空白表示根目录）
     * @param pageQuery 分页参数（页码与页大小）
     * @param recursive 是否递归遍历子目录
     * @return 标准分页结果对象
     */
    PageResult<StorageObject> listPage(String prefix, PageQuery pageQuery, boolean recursive);

    /**
     * 基于游标令牌按页流式检索存储对象（默认非递归，平铺返回当前层级）
     *
     * @param prefix            路径前缀（为 null 或空白表示根目录）
     * @param continuationToken 上一页游标令牌（首页传 null）
     * @param maxKeys           单页最大对象数量（1 ~ 1000）
     * @return 游标分页结果
     */
    default StorageCursorPage listCursor(String prefix, String continuationToken, int maxKeys) {
        return listCursor(prefix, continuationToken, maxKeys, false);
    }

    /**
     * 基于游标令牌按页流式检索存储对象（海量对象防 OOM 真分页）
     *
     * @param prefix            路径前缀（为 null 或空白表示根目录）
     * @param continuationToken 上一页游标令牌（首页传 null）
     * @param maxKeys           单页最大对象数量（1 ~ 1000）
     * @param recursive         是否递归遍历子目录
     * @return 游标分页结果
     */
    default StorageCursorPage listCursor(String prefix, String continuationToken, int maxKeys, boolean recursive) {
        throw new UnsupportedOperationException("Current storage operations does not support cursor listing");
    }

    /**
     * 基于游标分页流式遍历指定前缀下的全部存储对象（零全量堆堆积）
     *
     * @param prefix    路径前缀（为 null 或空白表示根目录）
     * @param recursive 是否递归遍历子目录
     * @param consumer  单对象消费回调（非空）
     */
    default void forEachObject(String prefix, boolean recursive, Consumer<StorageObject> consumer) {
        throw new UnsupportedOperationException("Current storage operations does not support forEachObject");
    }

    /**
     * 获取公开存储桶或具有公开读取权限对象的永久直接访问链接 (Public URL)
     *
     * @param path 目标相对路径
     * @return 永久直接访问 URL
     */
    String getUrl(String path);

    /**
     * 获取预签名只读下载外链凭证
     *
     * @param path     目标相对路径
     * @param duration 有效时长
     * @return 预签名外链模型
     */
    PresignedUrl getPresignedUrl(String path, Duration duration);

    /**
     * 获取预签名只读下载外链凭证（指定自定义友好下载文件名）
     * 自动按照 RFC 5987 / RFC 6266 编码 Content-Disposition 响应头
     *
     * @param path             目标相对路径
     * @param duration         有效时长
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
     * 基于强类型配置请求构建预签名只读下载外链凭证
     * 支持定制有效时长、友好下载文件名、响应 Content-Type 与 Content-Disposition
     *
     * @param request 下载配置请求
     * @return 预签名外链模型
     */
    PresignedUrl getPresignedUrl(PresignedDownloadRequest request);

    /**
     * 获取预签名直传写入外链凭证（极简重载，默认向后兼容）
     *
     * @param path     目标相对路径
     * @param duration 有效时长
     * @return 预签名外链模型
     */
    default PresignedUrl getPresignedUploadUrl(String path, Duration duration) {
        return getPresignedUploadUrl(PresignedUploadRequest.builder()
                .path(path)
                .duration(duration)
                .build());
    }

    /**
     * 基于强类型配置请求构建预签名直传写入外链凭证
     *
     * @param request 直传配置请求
     * @return 预签名外链模型
     */
    PresignedUrl getPresignedUploadUrl(PresignedUploadRequest request);

    /**
     * 获取大文件分片预签名直传外链凭证
     *
     * @param path       目标相对路径
     * @param uploadId   分片上传会话标识
     * @param chunkIndex 分片正序编号（从 1 开始，1-based）
     * @param duration   有效时长
     * @return 预签名外链模型
     */
    PresignedUrl getPresignedUploadPartUrl(String path, String uploadId, int chunkIndex, Duration duration);

    /**
     * 编程式链式切源：获取绑定了指定命名存储源的不可变操作门面句柄
     * 局部作用域线程安全，不污染全局上下文
     *
     * @param sourceKey 目标存储源名称（如 "local", "oss-public", "minio-secure"）
     * @return 绑定目标存储驱动的操作句柄
     */
    default StorageOperations use(String sourceKey) {
        throw new UnsupportedOperationException("Current StorageOperations implementation does not support multi-source routing");
    }

    /**
     * 多文件纯流式打包为 ZIP 压缩包写出（零磁盘占用）
     * 若包含不存在的文件，将抛出 StorageException(OBJECT_NOT_FOUND) 严格阻断
     *
     * @param paths 存储对象相对路径列表
     * @param out   输出流
     */
    void downloadAsZip(List<String> paths, OutputStream out);

    /**
     * 多文件纯流式打包为 ZIP 压缩包写出（支持显式指定 ZIP 内部条目名称，零磁盘占用）
     * 若包含不存在的文件，将抛出 StorageException(OBJECT_NOT_FOUND) 严格阻断
     *
     * @param pathMap 路径映射表（Key: 存储路径, Value: 压缩包内相对路径/名称）
     * @param out     输出流
     */
    void downloadAsZip(Map<String, String> pathMap, OutputStream out);

    /**
     * 多文件纯流式打包为 ZIP 并通过 HTTP 响应写出下载（自动设置 Content-Type 与 Content-Disposition）
     *
     * @param paths       存储对象相对路径列表
     * @param response    HTTP 响应对象
     * @param zipFilename 客户端下载的 ZIP 文件名（若未提供 .zip 后缀将自动补齐）
     */
    void downloadAsZip(List<String> paths, HttpServletResponse response, String zipFilename);

    /**
     * 多文件纯流式打包为 ZIP 并通过 HTTP 响应写出下载（支持显式指定 ZIP 内部条目名称）
     *
     * @param pathMap     路径映射表（Key: 存储路径, Value: 压缩包内相对路径/名称）
     * @param response    HTTP 响应对象
     * @param zipFilename 客户端下载的 ZIP 文件名（若未提供 .zip 后缀将自动补齐）
     */
    void downloadAsZip(Map<String, String> pathMap, HttpServletResponse response, String zipFilename);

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
     * 查询指定分片上传会话已成功上传的分片清单（按 {@code chunkIndex} 升序排列，用于断点续传）
     *
     * @param uploadId 分片上传会话标识
     * @return 已上传分片列表
     */
    default List<StorageChunkPart> listUploadedChunks(String uploadId) {
        throw new UnsupportedOperationException("Current storage operations does not support listing uploaded chunks");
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
     * 上传单个分片数据（流式极简重载）
     *
     * @param uploadId   分片上传会话标识
     * @param chunkIndex 分片正序编号（从 1 开始，1-based）
     * @param in         分片数据输入流
     */
    default void uploadChunk(String uploadId, int chunkIndex, InputStream in) {
        uploadChunk(uploadId, chunkIndex, in, -1);
    }

    /**
     * 上传单个分片数据（字节数组便捷重载）
     *
     * @param uploadId   分片上传会话标识
     * @param chunkIndex 分片正序编号（从 1 开始，1-based）
     * @param bytes      分片字节数组
     */
    default void uploadChunk(String uploadId, int chunkIndex, byte[] bytes) {
        uploadChunk(uploadId, chunkIndex, new java.io.ByteArrayInputStream(bytes != null ? bytes : new byte[0]), bytes != null ? bytes.length : 0);
    }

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
    int cleanExpiredChunkSessions(Duration maxAge);

    /**
     * 扫描并清理超时未完成的孤儿分片碎片会话（默认超时寿命 24 小时）
     *
     * @return 成功清理释放的孤儿分片会话数量
     */
    default int cleanExpiredChunkSessions() {
        return cleanExpiredChunkSessions(Duration.ofHours(24));
    }

    /**
     * 编程式按安全目录前缀与过期时长清理超期对象（使用默认批次 500、不限制单轮数量且清理空子目录）
     *
     * @param prefix 安全目录前缀（禁止根路径 / 或包含路径穿越段）
     * @param maxAge 对象最大存活保留时长（必须大于 0）
     * @return 前缀清理统计结果
     */
    default PrefixCleanupResult cleanExpiredObjects(String prefix, Duration maxAge) {
        return cleanExpiredObjects(prefix, maxAge, 500, 0, true);
    }

    /**
     * 编程式按安全目录前缀与过期时长分批清理超期对象
     *
     * @param prefix                安全目录前缀（禁止根路径 / 或包含路径穿越段）
     * @param maxAge                对象最大存活保留时长（必须大于 0）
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
        throw new UnsupportedOperationException("Current storage operations does not support prefix lifecycle cleanup");
    }

    /**
     * 计算已存储对象的散列哈希值（流式零拷贝计算）
     *
     * @param path      目标存储对象相对路径
     * @param algorithm 散列算法
     * @return 标准小写十六进制字符串
     */
    default String calculateHash(String path, HashAlgorithm algorithm) {
        return StorageHashUtil.hashHex(getResource(path), algorithm);
    }

    /**
     * 计算已存储对象的 SHA-256 散列哈希值（秒传唯一标识标配，流式零拷贝计算）
     *
     * @param path 目标存储对象相对路径
     * @return 64 位小写十六进制 SHA-256 字符串
     */
    default String calculateHash(String path) {
        return calculateHash(path, HashAlgorithm.SHA256);
    }

    /**
     * 探查当前活动存储源的健康状态与物理连通性
     *
     * @return true 连通且正常；false 异常或不可达
     */
    boolean ping();

    /**
     * 获取当前活动存储源的健康探测与诊断上下文参数字典
     *
     * @return 包含驱动类型与核心状态信息的只读字典
     */
    Map<String, Object> getDiagnostics();
}
