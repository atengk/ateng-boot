package io.github.atengk.boot.auditdiff.template;

import io.github.atengk.boot.auditdiff.core.AuditDiffBuilder;
import io.github.atengk.boot.auditdiff.core.AuditDiffDispatcher;
import io.github.atengk.boot.auditdiff.core.AuditDiffEngine;
import io.github.atengk.boot.auditdiff.exception.AuditDiffException;
import io.github.atengk.boot.auditdiff.exception.AuditDiffResultCode;
import io.github.atengk.boot.auditdiff.model.AuditDiffOptions;
import io.github.atengk.boot.auditdiff.model.AuditDiffRecord;
import io.github.atengk.boot.auditdiff.model.AuditDiffResult;
import io.github.atengk.boot.auditdiff.properties.AuditDiffProperties;
import io.github.atengk.boot.auditdiff.spi.DefaultAuditDiffStorageProvider;
import io.github.atengk.boot.core.audit.OperateTypeEnum;

import java.util.Objects;

/**
 * 轻量显式对象级字段变更 Diff 主操作门面
 * 作为业务代码与框架接入层交互的唯一无状态编程式门面，保持显式可控且不引入隐式 AOP 切面
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class AuditDiffTemplate {

    private final AuditDiffEngine engine;
    private final AuditDiffDispatcher dispatcher;

    /**
     * 构造主操作门面实例（回退默认单机日志分发器）
     *
     * @param engine 对象比对计算引擎
     */
    public AuditDiffTemplate(AuditDiffEngine engine) {
        this(engine, new AuditDiffDispatcher(
                new AuditDiffProperties(),
                new DefaultAuditDiffStorageProvider(),
                () -> null,
                null,
                null
        ));
    }

    /**
     * 构造主操作门面实例（完整注入计算引擎与分发协调器）
     *
     * @param engine     对象比对计算引擎
     * @param dispatcher 变更审计分发协调器
     */
    public AuditDiffTemplate(AuditDiffEngine engine, AuditDiffDispatcher dispatcher) {
        this.engine = Objects.requireNonNull(engine, "engine 不能为空");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher 不能为空");
    }

    /**
     * 对新旧业务对象执行纯差异计算（使用类级元数据与全局默认配置）
     *
     * @param oldObj 变更前对象（可为 null 表示新增）
     * @param newObj 变更后对象（可为 null 表示删除）
     * @return 不可变差异计算结果
     */
    public AuditDiffResult diff(Object oldObj, Object newObj) {
        return engine.diff(oldObj, newObj, AuditDiffOptions.defaults());
    }

    /**
     * 对新旧业务对象执行带单次选项覆盖的纯差异计算
     *
     * @param oldObj  变更前对象（可为 null 表示新增）
     * @param newObj  变更后对象（可为 null 表示删除）
     * @param options 单次参数覆写选项
     * @return 不可变差异计算结果
     */
    public AuditDiffResult diff(Object oldObj, Object newObj, AuditDiffOptions options) {
        return engine.diff(oldObj, newObj, options);
    }

    /**
     * 显式指定业务对象类型与主键执行差异计算
     *
     * @param bizType 业务对象类型编码（不可为空白）
     * @param bizId   业务主键标识（可为空）
     * @param oldObj  变更前对象
     * @param newObj  变更后对象
     * @return 不可变差异计算结果
     */
    public AuditDiffResult diff(String bizType, String bizId, Object oldObj, Object newObj) {
        return diff(bizType, bizId, null, oldObj, newObj);
    }

    /**
     * 显式指定业务对象类型、主键与操作动作执行差异计算
     *
     * @param bizType     业务对象类型编码（不可为空白）
     * @param bizId       业务主键标识（可为空）
     * @param operateType 操作动作类型（为 null 时按新旧对象空态自动推导）
     * @param oldObj      变更前对象
     * @param newObj      变更后对象
     * @return 不可变差异计算结果
     */
    public AuditDiffResult diff(String bizType,
                                String bizId,
                                OperateTypeEnum operateType,
                                Object oldObj,
                                Object newObj) {
        if (bizType == null || bizType.isBlank()) {
            throw new AuditDiffException(AuditDiffResultCode.INVALID_PARAMETER, "bizType 不能为空");
        }
        AuditDiffOptions options = AuditDiffOptions.builder()
                .bizType(bizType.trim())
                .bizId(bizId)
                .operateType(operateType)
                .build();
        return engine.diff(oldObj, newObj, options);
    }

    /**
     * 计算双对象差异并在主线程冻结上下文后投递审计记录（默认选项）
     *
     * @param oldObj 变更前对象
     * @param newObj 变更后对象
     * @return 主线程冻结的不可变审计记录；无变更且未强制留痕时返回 null
     */
    public AuditDiffRecord diffAndRecord(Object oldObj, Object newObj) {
        return diffAndRecord(oldObj, newObj, AuditDiffOptions.defaults());
    }

    /**
     * 计算双对象差异并在主线程冻结上下文后投递审计记录（带单次选项覆盖）
     *
     * @param oldObj  变更前对象
     * @param newObj  变更后对象
     * @param options 单次参数覆写选项
     * @return 主线程冻结的不可变审计记录；无变更且未强制留痕时返回 null
     */
    public AuditDiffRecord diffAndRecord(Object oldObj, Object newObj, AuditDiffOptions options) {
        AuditDiffResult result = engine.diff(oldObj, newObj, options);
        return dispatcher.dispatch(result, options);
    }

    /**
     * 显式指定业务类型与主键执行比对并分发审计记录
     *
     * @param bizType 业务对象类型编码（不可为空白）
     * @param bizId   业务主键标识（可为空）
     * @param oldObj  变更前对象
     * @param newObj  变更后对象
     * @return 主线程冻结的不可变审计记录；无变更且未强制留痕时返回 null
     */
    public AuditDiffRecord diffAndRecord(String bizType, String bizId, Object oldObj, Object newObj) {
        return diffAndRecord(bizType, bizId, null, oldObj, newObj);
    }

    /**
     * 显式指定业务类型、主键与操作类型执行比对并分发审计记录
     *
     * @param bizType     业务对象类型编码（不可为空白）
     * @param bizId       业务主键标识（可为空）
     * @param operateType 操作动作类型（可为 null）
     * @param oldObj      变更前对象
     * @param newObj      变更后对象
     * @return 主线程冻结的不可变审计记录；无变更且未强制留痕时返回 null
     */
    public AuditDiffRecord diffAndRecord(String bizType,
                                         String bizId,
                                         OperateTypeEnum operateType,
                                         Object oldObj,
                                         Object newObj) {
        if (bizType == null || bizType.isBlank()) {
            throw new AuditDiffException(AuditDiffResultCode.INVALID_PARAMETER, "bizType 不能为空");
        }
        AuditDiffOptions options = AuditDiffOptions.builder()
                .bizType(bizType.trim())
                .bizId(bizId)
                .operateType(operateType)
                .build();
        AuditDiffResult result = engine.diff(oldObj, newObj, options);
        return dispatcher.dispatch(result, options);
    }

    /**
     * 对既成 {@link AuditDiffResult} 冻结主线程上下文并投递分发
     *
     * @param result 差异计算结果
     * @return 主线程冻结的不可变审计记录；无变更且未强制留痕时返回 null
     */
    public AuditDiffRecord record(AuditDiffResult result) {
        return dispatcher.dispatch(result, AuditDiffOptions.defaults());
    }

    /**
     * 对既成 {@link AuditDiffResult} 冻结主线程上下文并带选项覆盖投递分发
     *
     * @param result  差异计算结果
     * @param options 单次参数覆写选项
     * @return 主线程冻结的不可变审计记录；无变更且未强制留痕时返回 null
     */
    public AuditDiffRecord record(AuditDiffResult result, AuditDiffOptions options) {
        return dispatcher.dispatch(result, options);
    }

    /**
     * 创建多表/多来源显式聚合变更构建器
     *
     * @return 聚合构建器实例
     */
    public AuditDiffBuilder builder() {
        return new AuditDiffBuilder(engine, dispatcher);
    }

    /**
     * 创建绑定指定业务对象类型与主键的聚合变更构建器
     *
     * @param bizType 业务对象类型编码（不可为空白）
     * @param bizId   业务主键标识（可为空）
     * @return 聚合构建器实例
     */
    public AuditDiffBuilder builder(String bizType, String bizId) {
        return builder(bizType, bizId, null);
    }

    /**
     * 创建绑定指定业务对象类型、主键与操作动作的聚合变更构建器
     *
     * @param bizType     业务对象类型编码（不可为空白）
     * @param bizId       业务主键标识（可为空）
     * @param operateType 操作动作类型（可为 null）
     * @return 聚合构建器实例
     */
    public AuditDiffBuilder builder(String bizType, String bizId, OperateTypeEnum operateType) {
        if (bizType == null || bizType.isBlank()) {
            throw new AuditDiffException(AuditDiffResultCode.INVALID_PARAMETER, "bizType 不能为空");
        }
        return new AuditDiffBuilder(engine, dispatcher)
                .bizType(bizType.trim())
                .bizId(bizId)
                .operateType(operateType);
    }

    /**
     * 获取底层无状态对象差异计算引擎
     *
     * @return 计算引擎实例
     */
    public AuditDiffEngine getEngine() {
        return engine;
    }

    /**
     * 获取底层事务级审计记录分发协调器
     *
     * @return 分发协调器实例
     */
    public AuditDiffDispatcher getDispatcher() {
        return dispatcher;
    }
}
