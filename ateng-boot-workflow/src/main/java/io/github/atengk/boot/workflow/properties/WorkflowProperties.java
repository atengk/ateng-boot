package io.github.atengk.boot.workflow.properties;

import io.github.atengk.boot.core.util.SpelUtil;
import io.github.atengk.boot.workflow.enums.EmptyAssigneePolicy;
import io.github.atengk.boot.workflow.enums.FieldPermissionMode;
import io.github.atengk.boot.workflow.enums.WorkflowStorageMode;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 轻量持久化审批工作流引擎企业级配置属性
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.workflow")
public class WorkflowProperties {

    /**
     * 工作流表前缀合法性校验正则（仅允许小写字母开头及小写字母/数字/下划线，长度 1~32）
     */
    public static final Pattern TABLE_PREFIX_PATTERN = Pattern.compile("^[a-z][a-z0-9_]{0,31}$");

    /**
     * 是否启用 ateng-boot-workflow 自动装配（默认 true）
     */
    private boolean enabled = true;

    /**
     * 工作流 7 张逻辑表的动态表前缀（默认 wf_，须匹配 ^[a-z][a-z0-9_]{0,31}$）
     */
    private String tablePrefix = "wf_";

    /**
     * 仓储装配模式（AUTO: 自定义 > 持久 > 内存兜底; MYBATIS_PLUS/CUSTOM_ONLY 禁内存兜底）
     */
    private WorkflowStorageMode storageMode = WorkflowStorageMode.AUTO;

    /**
     * 单次流转推进允许连续经过的自动节点最大步数上限（防死循环或异常深递归，默认 64）
     */
    private int maxAutoSteps = 64;

    /**
     * 结构化条件树最大允许嵌套深度（默认 16）
     */
    private int maxConditionDepth = 16;

    /**
     * 节点表单字段越权写入默认处置策略（默认 REJECT 严格报错）
     */
    private FieldPermissionMode fieldPermissionMode = FieldPermissionMode.REJECT;

    /**
     * 节点未显式声明时的默认空审批人兜底策略（默认 FAIL_FAST）
     */
    private EmptyAssigneePolicy defaultEmptyAssigneePolicy = EmptyAssigneePolicy.FAIL_FAST;

    /**
     * 全局默认兜底审批人用户标识列表（当节点启用 FALLBACK_ASSIGNEE 且未单独配置兜底人时生效）
     */
    private List<String> defaultFallbackAssignees = new ArrayList<>();

    /**
     * 内存参考仓储每个实体集合的最大保留容量上限（防止测试/嵌入式长跑无界增长，默认 10000）
     */
    private int inMemoryMaxEntries = 10_000;

    /**
     * 双层条件求值配置
     */
    @NestedConfigurationProperty
    private ConditionProperties condition = new ConditionProperties();

    /**
     * 流程实例并发协调短锁配置
     */
    @NestedConfigurationProperty
    private LockProperties lock = new LockProperties();

    /**
     * Flyway 模块化自动建表迁移协同配置
     */
    @NestedConfigurationProperty
    private FlywayProperties flyway = new FlywayProperties();

    /**
     * Micrometer 低基数指标度量配置
     */
    @NestedConfigurationProperty
    private MetricsProperties metrics = new MetricsProperties();

    /**
     * 启动期强校验全部配置合法性（Fail-Fast）
     */
    public void validate() {
        if (!StringUtils.hasText(tablePrefix) || !TABLE_PREFIX_PATTERN.matcher(tablePrefix).matches()) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID,
                    "ateng.boot.workflow.table-prefix 非法，必须匹配正则 ^[a-z][a-z0-9_]{0,31}$: " + tablePrefix);
        }
        if (storageMode == null) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID, "ateng.boot.workflow.storage-mode 不能为空");
        }
        if (maxAutoSteps < 1 || maxAutoSteps > 1024) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID,
                    "ateng.boot.workflow.max-auto-steps 必须位于 [1, 1024] 区间: " + maxAutoSteps);
        }
        if (maxConditionDepth < 1 || maxConditionDepth > 64) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID,
                    "ateng.boot.workflow.max-condition-depth 必须位于 [1, 64] 区间: " + maxConditionDepth);
        }
        if (fieldPermissionMode == null) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID,
                    "ateng.boot.workflow.field-permission-mode 不能为空");
        }
        if (defaultEmptyAssigneePolicy == null) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID,
                    "ateng.boot.workflow.default-empty-assignee-policy 不能为空");
        }
        if (inMemoryMaxEntries < 1) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID,
                    "ateng.boot.workflow.in-memory-max-entries 必须大于 0: " + inMemoryMaxEntries);
        }
        if (condition == null) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID, "ateng.boot.workflow.condition 不能为空");
        }
        if (condition.getMaxSpelLength() < 16 || condition.getMaxSpelAstDepth() < 1 || condition.getMaxSpelAstNodes() < 1) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID, "SpEL 安全护栏上限参数必须为正数");
        }
        if (lock == null) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID, "ateng.boot.workflow.lock 不能为空");
        }
        if (lock.getWaitTimeout() == null || lock.getWaitTimeout().isNegative()) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID,
                    "ateng.boot.workflow.lock.wait-timeout 不能为 null 或负数");
        }
        if (lock.getLeaseTime() == null || lock.getLeaseTime().isNegative() || lock.getLeaseTime().isZero()) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID,
                    "ateng.boot.workflow.lock.lease-time 必须为正数");
        }
        if (!StringUtils.hasText(lock.getKeyPrefix())) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID,
                    "ateng.boot.workflow.lock.key-prefix 不能为空");
        }
        if (flyway == null) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID, "ateng.boot.workflow.flyway 不能为空");
        }
        if (flyway.isEnabled() && (!StringUtils.hasText(flyway.getModuleName()) || !StringUtils.hasText(flyway.getHistoryTable()))) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID,
                    "ateng.boot.workflow.flyway.module-name 与 history-table 不能为空");
        }
        if (metrics == null) {
            throw new WorkflowException(WorkflowResultCode.CONFIG_INVALID, "ateng.boot.workflow.metrics 不能为空");
        }
    }

    /**
     * 条件求值安全护栏配置
     */
    @Data
    public static class ConditionProperties {

        /**
         * 是否启用受控只读 SpEL 条件兜底（默认 false 物理关闭，开启时委托 Core SpelUtil）
         */
        private boolean spelEnabled = false;

        /**
         * 允许的 SpEL 表达式最大字符长度（默认 512）
         */
        private int maxSpelLength = SpelUtil.DEFAULT_MAX_EXPRESSION_LENGTH;

        /**
         * 允许的 SpEL AST 语法树最大嵌套深度（默认 32）
         */
        private int maxSpelAstDepth = SpelUtil.DEFAULT_MAX_AST_DEPTH;

        /**
         * 允许的 SpEL AST 语法树最大节点数（默认 128）
         */
        private int maxSpelAstNodes = SpelUtil.DEFAULT_MAX_AST_NODES;
    }

    /**
     * 流程实例外置并发短锁配置
     */
    @Data
    public static class LockProperties {

        /**
         * 等待获取实例锁的最大超时时间（默认 5 秒）
         */
        private Duration waitTimeout = Duration.ofSeconds(5);

        /**
         * 分布式短锁最大防死锁租约时长（默认 30 秒）
         */
        private Duration leaseTime = Duration.ofSeconds(30);

        /**
         * Redis 分布式短锁键前缀（默认 ateng:wf:lock:）
         */
        private String keyPrefix = "ateng:wf:lock:";
    }

    /**
     * Flyway 模块化数据库版本迁移协同配置
     */
    @Data
    public static class FlywayProperties {

        /**
         * 是否启用工作流 FlywayModuleRegistration 自动注册（默认 true）
         */
        private boolean enabled = true;

        /**
         * Flyway 注册模块唯一标识（默认 workflow）
         */
        private String moduleName = "workflow";

        /**
         * 独立迁移历史表名称（默认 flyway_schema_history_workflow）
         */
        private String historyTable = "flyway_schema_history_workflow";
    }

    /**
     * Micrometer 低基数指标度量配置
     */
    @Data
    public static class MetricsProperties {

        /**
         * 是否启用低基数工作流度量指标采集（默认 true）
         */
        private boolean enabled = true;
    }
}
