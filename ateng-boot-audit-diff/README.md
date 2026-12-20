# ateng-boot-audit-diff 轻量显式对象级字段变更 Diff 与安全脱敏 Starter

> 基于 **JDK 17 + Spring Boot `3.3.13`** 纯原生构建的企业级对象变更差异计算与安全审计底座。严格恪守 **零 ORM 绑架、零 HTTP 耦合、零隐式 AOP 切面** 设计，开箱提供 **显式主门面 `AuditDiffTemplate` 与多源聚合 `AuditDiffBuilder`**、**Java Record/POJO 兼容 `ClassValue` 元数据缓存**、**集合 `elementKey` 主键对齐下钻与循环引用深控**、**按 `dictType` 聚合防 N+1 批量字典译文双存**、**三道 Fail-Safe 安全防线与非敏词尾防误杀**、**单值/条数/摘要防爆三重截断护栏**，以及 **主线程四维上下文冻结与 Spring 事务提交后异步留痕管道**。

---

## 0. 特性与公共 API 全景速查矩阵

| 特性分类 | 特性名称 | 核心门面 / 模型 / 注解 / SPI | 关键配置项 (`ateng.boot.audit-diff.*`) | 关键 API 签名 / 核心行为 | 锚定验证源头 (`*Test` / Sample) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **主操作门面** | 纯差异计算与异步分发留痕 | `AuditDiffTemplate` | `enabled` | `diff(oldObj, newObj[, options])`、`diff(bizType, bizId[, operateType], oldObj, newObj)`、`diffAndRecord(...)`、`record(result[, options])`、`builder([bizType, bizId, operateType])`、`getEngine()`、`getDispatcher()` | `AuditDiffTemplateBasicDiffTest` / `AuditDiffBasicController` |
| **多源聚合** | 主子表 / 关联集合协同组装 | `AuditDiffBuilder` | 无 | `bizType`、`bizName`、`bizId`、`operateType`、`options`、`extra`、`compareObject`、`compareField`、`compareCollection`、`compareKeyedCollection`、`compareMap`、`addItem`、`resolveOptions`、`build`、`buildAndRecord`、`record` | `AuditDiffComplexStructureAndBuilderTest` / `AuditDiffBasicController#employeeAggregate` |
| **无状态引擎** | 精确判等、下钻、收口计算引擎 | `AuditDiffEngine` | `default-scan-mode`、`exclude-default-noise-fields`、`extra-ignored-fields`、`treat-blank-as-null` | `diff(oldObj, newObj[, options])`；内部使用 `ClassValue` 缓存字段元数据，支持 `BigDecimal.compareTo`、数组/日期时区规范化、单边 `ADDED`/`REMOVED` 全展开及 Java `record` | `AuditDiffTemplateBasicDiffTest` / `AuditDiffBasicController` |
| **模型与注解** | 类级与字段级元数据契约 | `@DiffObject`、`@DiffField`、`@DiffIgnore` | 无 | `@DiffObject(bizType, name, scanMode)`；`@DiffField(label, order, dictType, enumClass, sensitiveType, startInclude, endExclude, keepHead, keepTail, maskChar, encrypted, nested, ordered, elementKey, datePattern, maxLength)`；`@DiffIgnore` | `AuditDiffTemplateBasicDiffTest` / `EmployeeProfile`、`OrderAggregate` |
| **强类型枚举** | 变更动作、扫描模式与保护级别 | `DiffChangeType`、`DiffScanMode`、`DiffProtectionMode` | `default-scan-mode` | 均实现 `IBaseEnum<String>`：`DiffChangeType` (`ADDED`/`MODIFIED`/`REMOVED`)；`DiffScanMode` (`DEFAULT`/`ALL_FIELDS`/`ANNOTATED_ONLY`)；`DiffProtectionMode` (`NONE`/`MASKED`/`ENCRYPTED`/`REDACTED`) | `AuditDiffResultCodeAndPropertiesTest` / `AuditDiffSecurityController` |
| **不可变载体** | 计算结果、明细、选项与冻结记录 | `AuditDiffResult`、`AuditDiffItem`、`AuditDiffOptions`、`AuditDiffRecord` | 无 | `AuditDiffOptions` 覆写 15 项单次参数（`defaults()`）；`AuditDiffResult`（`empty(...)`）与 `AuditDiffRecord` 均返回不可变明细与扩展字典 | `AuditDiffTemplateBasicDiffTest` / `AuditDiffResultVO` |
| **复杂结构下钻** | 复合集合对齐、嵌套与 Map 展平 | `AuditDiffEngine` | `auto-nested`、`max-depth`（1~32，默认 5） | `elementKey` 缺键或空值抛 `66004`；嵌套对象/集合/`Map` 使用 `IdentityHashMap` 检测环引用与 `maxDepth` 硬止损；无序集合拆条，有序集合按索引 `[i]` 比对 | `AuditDiffComplexStructureAndBuilderTest` / `AuditDiffComplexController#orderItems` |
| **批量字典双存** | 防 N+1 译文固化与枚举转换 | `DiffDictResolver` | `date-time-pattern`、`date-pattern`、`time-pattern`、`time-zone` | `resolve(dictType, rawValue)`、`default resolveBatch(dictType, Collection<String> rawValues)`；收口期按 `dictType` 去重聚合批量调用；枚举支持 `@DiffField(enumClass=...)`（`IBaseEnum`） | `AuditDiffComplexStructureAndBuilderTest` / `SampleDictResolver`、`AuditDiffComplexController#orderItems` |
| **防爆截断护栏** | 单值、条目总数与摘要长度限流 | `AuditDiffEngine`、`DiffSummaryFormatter`、`DefaultDiffSummaryFormatter` | `max-value-length`（2048）、`max-diff-items`（200）、`max-summary-length`（500） | 超长值附加 `...(truncated, total=N)` 并置位 `truncated`；超条目保留前 K 项并记录 `totalChangedCount`；同字段集合增删在摘要自动归并 | `AuditDiffComplexStructureAndBuilderTest` / `AuditDiffComplexController#truncationPreview` |
| **三道安全防线** | 零明文输出仲裁与动态 Fail-Closed | `DiffFieldRedactor`、`DiffFieldContext` | `security.detect-sensitive-field-names`、`security.detect-mybatis-field-encrypt`、`security.extra-sensitive-keywords`、`security.excluded-sensitive-fields` | 防线 1 PII 脱敏 (`MASKED`)；防线 2 `@FieldEncrypt`/显式 `encrypted`/词尾敏感熔断输出 `***[ENCRYPTED_CHANGED]`（内建非敏元数据后缀防误杀）；防线 3 `DiffFieldRedactor`（`@Order` 链、Fail-Closed 输出 `***[PROTECTED]`） | `AuditDiffSecurityDefenseTest` / `AuditDiffSecurityController` |
| **事务异步分发** | 上下文冻结、事务同步与领域事件 | `AuditDiffDispatcher`、`AuditDiffRecordedEvent`、`AuditDiffOperatorProvider`、`AuditDiffStorageProvider`、`DefaultAuditDiffStorageProvider` | `record-when-unchanged`、`dispatch.async`、`dispatch.after-commit`、`dispatch.publish-event`、`dispatch.executor-bean-name` | `dispatch(result[, options])`；主线程冻结 `traceId`/`tenantId`/`operator`/`occurredAt`；依托 Core `TransactionUtil` + `AsyncContext` 提交后异步持久化与发事件，回滚零幻影，旁路故障隔离；支持自定义线程池 Bean 或回退 `AsyncUtil.getExecutor()` | `AuditDiffDispatchAndTransactionTest` / `AuditDiffDispatchController` |
| **专属错误码** | 统一 `BusinessException` 因果转译 | `AuditDiffException`、`AuditDiffResultCode` | 无 | 号段 `66001 ~ 66006`：`INVALID_PARAMETER`、`CONFIG_INVALID`、`UNSUPPORTED_TYPE`、`ELEMENT_KEY_NOT_FOUND`、`DIFF_COMPUTE_FAILED`、`DISPATCH_FAILED`，全链保留原始 `cause` | `AuditDiffResultCodeAndPropertiesTest` / `AuditDiffException` |

---

## 1. 模块定位与快速起步

在管理后台、SaaS 订单修订、系统配置与权限变更审计中，开发者经常面临两类棘手痛点：要么引入与 JPA/MyBatis 强绑定的重型框架导致纯内存聚合根/DTO 难以复用；要么手工拼装变更日志时把明文口令、手机号直接落库，甚至在事务抛出异常回滚后依然产生"幻影审计记录"。`ateng-boot-audit-diff` 故意与持久层及 Web 切面保持物理隔离，以单一 `AuditDiffTemplate` 门面将精准 Diff 计算、三道安全防线与事务提交后留痕收拢为可控基础设施；若需配合 HTTP 入口操作日志可独立搭配 `ateng-boot-web` 使用，而不受重型依赖束缚。

### Maven 依赖引入

**方式一：已导入 `ateng-boot-bom`（推荐，免写版本号）**

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-audit-diff</artifactId>
</dependency>
```

**方式二：独立引入（显式声明当前稳定版本号）**

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-audit-diff</artifactId>
    <version>1.2.1</version>
</dependency>
```

> **可选依赖说明**：模块编译期仅依赖 `ateng-boot-core` 与 `spring-boot-autoconfigure`，绝不传递任何 ORM（MyBatis-Plus/JPA/JDBC）或 HTTP/Servlet 框架；`spring-tx` 为 `<optional>true</optional>` 依赖——宿主存在 Spring 事务管理器时自动启用 `TransactionUtil` 提交后同步调度，纯无事务环境或单元测试亦可通过 `dispatch.after-commit: true`（自动降级立即调度）或 `false` 平滑运行。

### 60 秒最小起步（1:1 提取自 Sample）

```yaml
ateng:
  boot:
    audit-diff:
      enabled: true
      default-scan-mode: ALL_FIELDS
      exclude-default-noise-fields: true
      security:
        detect-sensitive-field-names: true
      dispatch:
        async: true
        after-commit: true
```

```java
@Service
@RequiredArgsConstructor
public class SampleAuditScenarioService {

    private final AuditDiffTemplate auditDiffTemplate;

    public AuditDiffRecordVO diffAndRecordEmployeeAggregate(EmployeeAggregateRequest request) {
        EmployeeProfile oldProfile = EmployeeProfile.builder()
                .id(request.getEmployeeId())
                .name("张明")
                .deptCode("D001")
                .mobile("13812345678")
                .monthlySalary(new BigDecimal("15000.0"))
                .hireDate(LocalDate.of(2023, 5, 10))
                .address(new EmployeeAddress("上海", "A座"))
                .build();

        EmployeeProfile newProfile = EmployeeProfile.builder()
                .id(request.getEmployeeId())
                .name(request.getNewName())
                .deptCode(request.getNewDeptCode())
                .mobile(request.getNewMobile())
                .monthlySalary(request.getNewSalary())
                .hireDate(LocalDate.of(2023, 5, 10))
                .address(new EmployeeAddress(request.getNewCity(), "A座"))
                .build();

        AuditDiffRecord record = auditDiffTemplate.builder("EMPLOYEE", request.getEmployeeId(), OperateTypeEnum.UPDATE)
                .bizName("员工档案")
                .compareObject(oldProfile, newProfile)
                .compareCollection("roleCodes", "分配角色", List.of("OPERATOR", "VIEWER"), request.getNewRoleCodes(), "ROLE", false, 20)
                .extra("source", "HR_PORTAL")
                .buildAndRecord();
        return AuditDiffRecordVO.from(record);
    }
}
```

---

## 2. 核心架构与设计不变量

```mermaid
flowchart TB
    CALLER["业务 Service / 事务方法"] --> FACADE["AuditDiffTemplate 或 AuditDiffBuilder"]
    FACADE --> ENGINE["AuditDiffEngine 无状态计算引擎"]

    subgraph PIPELINE["七阶段计算与收口管道"]
        META["ClassValue 元数据缓存 与 噪音过滤"] --> CMP["规范化判等 与 集合/elementKey/Map 下钻"]
        CMP --> SEC["DiffSecurityGuard 三道安全防线仲裁"]
        SEC --> DICT["DiffDictResolver 按 dictType 批量译文"]
        DICT --> GUARD["单值/条数/摘要 防爆截断 与 摘要组装"]
    end

    ENGINE --> PIPELINE
    PIPELINE --> RESULT["AuditDiffResult 不可变结果"]
    FACADE --> DISPATCH["AuditDiffDispatcher 分发协调器"]
    RESULT --> DISPATCH

    subgraph TXASYNC["主线程冻结与事务提交后异步派发"]
        FREEZE["主线程同步冻结 MDC/Tenant/Operator/时间"] --> TXSYNC["TransactionUtil 提交后唤醒 与 回滚隔离"]
        TXSYNC --> ASYNC["AsyncContext 透传 受管线程池"]
        ASYNC --> STORE["AuditDiffStorageProvider 持久化 SPI"]
        ASYNC --> EVENT["AuditDiffRecordedEvent 领域事件"]
    end

    DISPATCH --> TXASYNC
```

核心设计不变量（Architecture Invariants）：

1. **内存真值判等，输出载体零明文**：所有值比较严格在内存中针对真实原始字段值完成；只有确认字段发生变化后，才经由三道安全防线在产出载体（`AuditDiffItem`、`AuditDiffResult`、`AuditDiffRecord`）及摘要文本上执行脱敏、高敏熔断或动态遮蔽，绝不篡改原始业务对象。
2. **显式无切面，主线程同步冻结上下文**：严禁扫描切点隐式拦截业务方法；业务方法必须在同一调用链内同步完成 `MDC` `traceId`、`TenantContextHolder`、`AuditDiffOperatorProvider` 及 `occurredAt` 的快照冻结，避免跨线程池或延迟到提交后读取已清空的请求上下文。
3. **跨层零 ORM/HTTP 绑定与纯反射协同**：依赖树中绝不出现 MyBatis-Plus/JPA/Servlet；对 `@FieldEncrypt` 采用完全中立的全限定名反射探测，既保证 `ateng-boot-audit-diff` 可嵌入纯领域微服务、批处理或测试作业，又能与 `ateng-boot-mybatis-plus` 开箱互补。
4. **防线优先于外部字典与摘要**：任何被三道防线判定保护的条目（`protectionMode != NONE`）在收口阶段严禁送入外部 `DiffDictResolver.resolveBatch`，也不允许字典文本覆写保护占位符，杜绝敏感原值在扩展 SPI 侧二次外泄。
5. **旁路故障绝对隔离**：外部字典翻译、动态遮蔽钩子、自定义存储与事件监听器均处于受控异常边界内——`DiffFieldRedactor` 遵循 **Fail-Closed**（抛异常即强制遮蔽），其余旁路存储与事件异常仅记告警日志而不反伤主业务提交。
6. **无界数据结构与深度双止损**：递归遍历通过 `IdentityHashMap` 按对象引用识别环路，并叠加 `maxDepth`（1~32）、`maxDiffItems`、`maxValueLength` 与 `maxSummaryLength` 四道硬上限，彻底消除深关联图导致的栈溢出、大字段 OOM 与表字段撑爆风险。

---

## 3. 对象精准比对与多源聚合套件

### 3.1 主子表 `AuditDiffBuilder` 多源聚合留痕

现实业务变更往往跨越主表 POJO、关联角色集合与来源批注元数据。通过 `AuditDiffTemplate.builder(...)` 可在同一次业务操作中组合多次 `compareObject`、`compareCollection`、`compareKeyedCollection`、`compareMap` 与 `compareField`，在调用 `build()` 或 `buildAndRecord()` 时统一执行排序、批量字典、安全防线与摘要收敛。

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    audit-diff:
      exclude-default-noise-fields: true
      extra-ignored-fields: []
      date-time-pattern: "yyyy-MM-dd HH:mm:ss"
      date-pattern: "yyyy-MM-dd"
      time-pattern: "HH:mm:ss"
      time-zone: "Asia/Shanghai"
```

**业务 Java 实战代码（1:1 提取自 Sample `AuditDiffBasicController` & `EmployeeProfile`）**：

```java
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@DiffObject(bizType = "EMPLOYEE", name = "员工档案")
public class EmployeeProfile {

    private String id;

    @DiffField(label = "姓名", order = 1)
    private String name;

    @DiffField(label = "所属部门", dictType = "DEPT", order = 2)
    private String deptCode;

    @FieldSensitive(SensitiveType.MOBILE_PHONE)
    @DiffField(label = "手机号", order = 3)
    private String mobile;

    @DiffField(label = "月薪", order = 4)
    private BigDecimal monthlySalary;

    @DiffField(label = "入职日期", datePattern = "yyyy/MM/dd", order = 5)
    private LocalDate hireDate;

    @DiffField(label = "办公地址", nested = true, order = 6)
    private EmployeeAddress address;

    @DiffIgnore
    private String internalNote;

    private LocalDateTime updateTime;
}
```

```java
AuditDiffRecord record = auditDiffTemplate.builder("EMPLOYEE", request.getEmployeeId(), OperateTypeEnum.UPDATE)
        .bizName("员工档案")
        .compareObject(oldProfile, newProfile)
        .compareCollection("roleCodes", "分配角色", oldRoles, newRoles, "ROLE", false, 20)
        .extra("source", "HR_PORTAL")
        .extra("approvalRemark", request.getApprovalRemark() != null ? request.getApprovalRemark() : "")
        .buildAndRecord();

// 先组合多来源构建预览结果（compareField + compareKeyedCollection + addItem），确认后再显式投递 record
AuditDiffResult previewResult = auditDiffTemplate.builder("SALES_ORDER", request.getOrderNo(), OperateTypeEnum.UPDATE)
        .bizName("销售订单")
        .compareField("remark", "审批备注", request.getOldRemark(), request.getNewRemark(), "", 1)
        .compareKeyedCollection("items", "订单明细", oldItems, newItems, "skuId", 10)
        .addItem(AuditDiffItem.builder()
                .fieldPath("manualReviewFlag")
                .fieldName("manualReviewFlag")
                .fieldLabel("人工复核项")
                .changeType(DiffChangeType.MODIFIED)
                .oldRawValue("PENDING")
                .newRawValue("APPROVED")
                .oldDisplayValue("待复核")
                .newDisplayValue(request.getManualConfirmItemLabel())
                .protectionMode(DiffProtectionMode.NONE)
                .order(20)
                .build())
        .build();
AuditDiffRecord explicitRecord = auditDiffTemplate.record(previewResult,
        AuditDiffOptions.builder().extra(Map.of("source", "ORDER_PREVIEW_CONFIRM")).build());
```

**核心机制与边界说明**：

- **噪音字段基线过滤**：开启 `exclude-default-noise-fields: true` 时，未显式标注 `@DiffField` 的 `serialVersionUID`、`createTime`、`updateTime`、`createBy`、`updateBy`、`version`、`deleted` 自动跳过；若确需审计某字段，直接在其上标注 `@DiffField` 即可穿透基线豁免。
- **精确类型判等语义**：`BigDecimal` 使用 `compareTo(...) == 0` 忽略小数标度差异（`15000.0` 与 `15000.00` 判定相等）；`Instant`/`Date`/`LocalDateTime`/`OffsetDateTime`/`ZonedDateTime` 按统一 `time-zone` 与模板格式化比对（支持字段级 `@DiffField(datePattern = "yyyy/MM/dd")` 覆写）；原生数组逐元素递归判等。

### 3.2 单边增删展开、Java Record 与精准选项覆写

框架天然支持新增创建（`oldObj == null`）、删除归档（`newObj == null`）、Java `record` 类型以及单次调用通过 `AuditDiffOptions` 局部覆写空白判等或白名单扫描策略。

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    audit-diff:
      default-scan-mode: ALL_FIELDS
      treat-blank-as-null: false
```

**业务 Java 实战代码（1:1 提取自 Sample `EmployeeBriefRecord` & `SampleAuditScenarioService`）**：

```java
@DiffObject(bizType = "EMPLOYEE_BRIEF", name = "员工摘要", scanMode = DiffScanMode.ANNOTATED_ONLY)
public record EmployeeBriefRecord(
        String employeeNo,
        @DiffField(label = "显示名", order = 1) String displayName,
        @DiffField(label = "个性签名", order = 2) String bio
) {
}
```

```java
// 1. 单边创建（oldObj=null）或单边删除（newObj=null）全字段自动展开为 ADDED / REMOVED
AuditDiffResult lifecycleResult = request.isDeleteMode()
        ? auditDiffTemplate.diff("EMPLOYEE", request.getEmployeeId(), OperateTypeEnum.DELETE, target, null)
        : auditDiffTemplate.diff("EMPLOYEE", request.getEmployeeId(), OperateTypeEnum.INSERT, null, target);

// 2. 单次选项覆写：Java Record 采用 ANNOTATED_ONLY 忽略 employeeNo，并按需将纯空白字符串视同 null
AuditDiffOptions options = AuditDiffOptions.builder()
        .bizId("NO-001")
        .treatBlankAsNull(request.isTreatBlankAsNull())
        .build();
AuditDiffResult previewResult = auditDiffTemplate.diff(oldBrief, newBrief, options);
```

**核心机制与边界说明**：

- **扫描策略优先级**：单次 `AuditDiffOptions.getScanMode()` > 类级 `@DiffObject(scanMode = ...)` > 全局 `ateng.boot.audit-diff.default-scan-mode`。标注类级 `@DiffIgnore` 时跳过该类型全部属性。
- **双非空同类型契约**：当 `oldObj` 与 `newObj` 均非空时要求两者运行期类型兼容（若跨类比对将按 `AuditDiffResultCode.UNSUPPORTED_TYPE` (`66003`) 快速失败）；若两者均为 `null`，直接返回无变更空结果 `AuditDiffResult.empty(...)`。

---

## 4. 复合结构下钻、批量字典与防爆截断套件

### 4.1 复合集合 `elementKey` 主键对齐与嵌套下钻

面向订单明细、审批单行项目等复合对象集合，引擎禁止单纯退化为大段 JSON 字符串比对，而是支持按 `@DiffField(elementKey = "skuId")` 建立双向主键索引：匹配的元素下钻对比子字段变化，缺失或新增的整行元素则拆条产出 `REMOVED`/`ADDED` 摘要。

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    audit-diff:
      auto-nested: false
      max-depth: 5
```

**业务 Java 实战代码（1:1 提取自 Sample `OrderAggregate` & `OrderLineItem`）**：

```java
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@DiffObject(bizType = "SALES_ORDER", name = "销售订单")
public class OrderAggregate {

    @DiffField(label = "订单号", order = 1)
    private String orderNo;

    @DiffField(label = "订单状态", enumClass = OrderStatusEnum.class, order = 2)
    private String statusCode;

    @DiffField(label = "主责部门", dictType = "DEPT", order = 3)
    private String ownerDept;

    @DiffField(label = "订单标签", dictType = "ORDER_TAG", order = 5)
    private List<String> tags;

    @DiffField(label = "订单明细", elementKey = "skuId", order = 6)
    private List<OrderLineItem> items;

    @DiffField(label = "审批流节点", ordered = true, order = 7)
    private List<String> approvalSteps;
}
```

**核心机制与边界说明**：

- **路径语义与缺键拦截**：命中 `elementKey = "skuId"` 对齐后，修改行元素 `SKU-A01` 的数量将生成路径 `items[skuId=SKU-A01].quantity`，新增整行 `SKU-C03` 生成路径 `items[skuId=SKU-C03]`。若集合元素缺少 `elementKey` 属性或主键值为 `null`，引擎抛出 `AuditDiffException(AuditDiffResultCode.ELEMENT_KEY_NOT_FOUND)` (`66004`)。
- **关联图爆炸防线**：默认 `auto-nested: false`，普通自定义嵌套类仅在字段显式标注 `@DiffField(nested = true)` 时才递归下钻，并同步受到 `max-depth`（允许范围 `1 ~ 32`，启动期校验）与 `IdentityHashMap` 双向循环引用保护约束。
- **简单集合与 `Map`**：未设 `elementKey` 的简单集合默认采用无序多重集差集按元素拆条（标注 `@DiffField(ordered = true)` 时严格按索引 `[i]` 逐位比对）；`Map` 类型（含顶层直接传入 `Map` 或字段级 `Map`）自动按键展平为 `properties.key` 细粒度差集对比。

### 4.2 按 `dictType` 批量字典译文防 N+1 与三级防爆截断护栏

在收口渲染阶段，引擎首先应用 `max-diff-items` 保留前 N 条变更，再对保留条目按 `dictType` 去重聚合调用 `DiffDictResolver.resolveBatch`，最后执行单值与摘要长度截断护栏。

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    audit-diff:
      max-value-length: 2048
      max-diff-items: 200
      max-summary-length: 500
```

**业务 Java 实战代码（1:1 提取自 Sample `SampleDictResolver` & `AuditDiffComplexController`）**：

```java
@Component
public class SampleDictResolver implements DiffDictResolver {

    @Override
    public String resolve(String dictType, String rawValue) {
        Map<String, String> entries = DICTIONARY.get(dictType);
        return entries != null ? entries.get(rawValue) : null;
    }

    @Override
    public Map<String, String> resolveBatch(String dictType, Collection<String> rawValues) {
        // 引擎按 dictType 去重聚合（如 DEPT、ORDER_TAG 各触发一次批量查询），彻底杜绝 N+1
        Map<String, String> entries = DICTIONARY.get(dictType);
        if (entries == null || entries.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> resolved = new LinkedHashMap<>();
        for (String raw : rawValues) {
            String label = entries.get(raw);
            if (label != null) {
                resolved.put(raw, label);
            }
        }
        return resolved;
    }
}
```

```java
// 单次预览或超大报文场景覆盖三重防爆阈值（LargePayloadSnapshot.shortNote 声明了字段级 maxLength = 12 覆写全局阈值）
AuditDiffOptions options = AuditDiffOptions.builder()
        .bizId("TRUNC-DEMO-01")
        .maxValueLength(request.getMaxValueLength())
        .maxDiffItems(request.getMaxDiffItems())
        .maxSummaryLength(request.getMaxSummaryLength())
        .build();
AuditDiffResult result = auditDiffTemplate.diff(oldSnap, newSnap, options);
```

**核心机制与边界说明**：

- **原始值与展示值双存**：字典译文与 `IBaseEnum`（`@DiffField(enumClass = OrderStatusEnum.class)`）只填充 `oldDisplayValue` / `newDisplayValue` 与可读 `summary`，而 `oldRawValue` / `newRawValue` 始终保留底层真实编码（如 `D003` -> `D004` 与 `华东履约仓` -> `华南履约仓`），兼顾机器检索与人类审计阅读。
- **三级防爆护栏细节**：① `max-diff-items` 超限后 `AuditDiffResult.isTruncated()` 置 `true`，`changedCount` 为保留条数，`totalChangedCount` 保留截断前总变更多少项，摘要尾注自动提示`（共 X 项，展示前 Y 项）`；② `max-value-length` 超限后四元组截断并附加 `...(truncated, total=L)`，同时 `AuditDiffItem.isTruncated()` 置 `true`（支持 `@DiffField(maxLength = ...)` 字段级覆写）；③ `max-summary-length` 对整段摘要执行尾截断保底。

---

## 5. 三道 Fail-Safe 安全防线与零明文治理

### 5.1 三道安全防线协同裁决与非敏元数据防误杀

为杜绝高敏业务（登录口令、密钥、加密列、动态系统秘钥参数）的明文进入审计载体与日志，引擎内置严格的 `DiffSecurityGuard` 仲裁器，**且不依赖开发者处处记忆手工打 `@DiffIgnore`**。

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    audit-diff:
      security:
        detect-sensitive-field-names: true
        detect-mybatis-field-encrypt: true
        extra-sensitive-keywords:
          - "webhookKey"
        excluded-sensitive-fields:
          - "passwordRetryCount"
```

**业务 Java 实战代码（1:1 提取自 Sample `AccountSecurityProfile`、`SystemConfigParam` & `SampleAuditDiffConfig`）**：

```java
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@DiffObject(bizType = "ACCOUNT_SECURITY", name = "账号安全档案")
public class AccountSecurityProfile {

    @FieldSensitive(SensitiveType.MOBILE_PHONE)
    @DiffField(label = "绑定手机", order = 1)
    private String mobile;

    @DiffField(label = "证件号", sensitiveType = SensitiveType.ID_CARD, order = 2)
    private String idCard;

    @DiffField(label = "登录口令", order = 4)
    private String loginPassword;          // 防线 2 单词尾 password 自动熔断

    @DiffField(label = "接口密钥", order = 5)
    private String apiSecretKey;           // 防线 2 双词尾 secretKey 自动熔断

    @DiffField(label = "Webhook 签名键", order = 6)
    private String webhookKey;             // 命中 extra-sensitive-keywords 扩展词尾

    @DiffField(label = "薪资加密档", encrypted = true, order = 7)
    private String salaryCipher;           // 防线 2 显式 encrypted=true

    @DiffField(label = "密码重试次数", order = 8)
    private Integer passwordRetryCount;    // 后缀 Count + 白名单双保险防误杀

    @DiffField(label = "令牌过期时间", order = 9)
    private LocalDateTime tokenExpireTime; // 内置后缀 Time 防误杀
}
```

```java
// 防线 3：动态条件遮蔽钩子（支持 @Order 多 Bean 链式执行与 Map 前缀匹配）
@Bean
@Order(10)
public DiffFieldRedactor systemParamFieldRedactor() {
    return context -> {
        Object oldOwner = context.getOldOwner();
        Object newOwner = context.getNewOwner();
        if ((oldOwner instanceof SystemConfigParam || newOwner instanceof SystemConfigParam)
                && "paramValue".equals(context.getFieldName())) {
            if (isSensitiveParam(oldOwner) || isSensitiveParam(newOwner)) {
                return true;
            }
        }
        return hasDynamicSensitivePrefix(context.getFieldPath())
                || hasDynamicSensitivePrefix(context.getFieldName());
    };
}
```

**防线裁决优先级与触发行为表**：

| 优先级 | 防线层级 | 触发条件 | 输出结果 (`protectionMode` / 占位值) | 边界说明 |
| :---: | :--- | :--- | :--- | :--- |
| **1** | **防线 2：高敏熔断** | `@DiffField(encrypted = true)`；无 PII 脱敏注解的 `@FieldEncrypt`（纯类名反射探测）；或驼峰词尾/无分隔复合词命中敏感词（`password`/`secret`/`token`/`apikey`/`appsecret`/`privatekey` 等及 `extra-sensitive-keywords`） | `ENCRYPTED` / 固定占位 `***[ENCRYPTED_CHANGED]`（`null` 一侧维持 `null`） | 先完成真值判等确认确有变动后输出；`extra-sensitive-keywords` 优先匹配，词尾 `count`/`time`/`expireTime`/`status`/`type`/`url`/`flag` 等元数据词尾自动豁免，另支持 `excluded-sensitive-fields` 精确放行 |
| **2** | **防线 3：动态条件遮蔽** | `DiffFieldRedactor.shouldRedact(DiffFieldContext)` 返回 `true` 或钩子执行抛出任意 `Throwable` | `REDACTED` / 固定占位 `***[PROTECTED]` | **Fail-Closed 原则**：动态扩展钩子一旦出错直接兜底遮蔽并记告警；`DiffFieldContext.toString()` 强制掩码防止打印原值 |
| **3** | **防线 1：PII 脱敏** | `@DiffField(sensitiveType != NONE)` 或 Core `@FieldSensitive`（含与 `@FieldEncrypt` 共存场景，此时 `@FieldSensitive` 优先保留可读脱敏段） | `MASKED` / Core `DesensitizeUtil` 掩码（如 `139****4321`） | 同步保护 `rawValue`、`displayValue` 与可读 `summary` 文本，杜绝 `ADDED`/`REMOVED` 复合元素摘要回漏明文 |

---

## 6. 事务提交后异步分发与四维上下文透传

### 6.1 事务提交后留痕、回滚零幻影与无变更跳过控制

所有调用 `diffAndRecord`、`buildAndRecord` 或 `record` 的请求都在业务主线程当场冻结操作人、租户、`traceId` 与时间戳，并将真正的磁盘/消息库写操作延迟到 Spring 事务物理提交之后在 Core 受管线程池异步落库。

**本节专属 YAML 配置**：

```yaml
ateng:
  boot:
    audit-diff:
      record-when-unchanged: false
      dispatch:
        async: true
        after-commit: true
        publish-event: true
        executor-bean-name: ""
```

**业务 Java 实战代码（1:1 提取自 Sample `AuditDiffDispatchController` & `SampleAuditScenarioService`）**：

```java
@PostMapping("/tx-update")
public Result<TransactionalAuditVO> txUpdate(@Valid @RequestBody TransactionalAuditRequest request) {
    return Result.success(scenarioService.executeTransactionalDiff(request));
}
```

```java
// 存在活跃事务时：回滚绝不执行 storageProvider.store 或发布 AuditDiffRecordedEvent；提交后才异步触发
transactionTemplate.executeWithoutResult(status -> {
    AuditDiffRecord frozen = auditDiffTemplate.diffAndRecord(
            "EMPLOYEE", request.getEmployeeId(), OperateTypeEnum.UPDATE, oldProfile, newProfile);
    if (request.isSimulateRollback()) {
        throw new IllegalStateException("模拟业务异常触发事务回滚");
    }
});

// 无变更场景：默认静默返回 null，可通过单次 AuditDiffOptions.recordWhenUnchanged 覆盖
AuditDiffOptions options = AuditDiffOptions.builder()
        .bizId(request.getEmployeeId())
        .operateType(OperateTypeEnum.UPDATE)
        .recordWhenUnchanged(request.isRecordWhenUnchanged())
        .build();
AuditDiffRecord record = auditDiffTemplate.diffAndRecord(sameBefore, sameAfter, options);
```

**核心机制与边界说明**：

- **事务回滚绝对零幻影**：`after-commit: true` 时依托 `ateng-boot-core` 的 `TransactionUtil.executeAfterCommitAsync` 注册事务同步器。仅当事务状态为已提交时才提交至异步线程池执行；若业务方法抛出异常回滚，同步器不会触发，彻底避免写入"未生效变更的幻影审计记录"。若当前线程无活跃 Spring 事务，`TransactionUtil` 自动平滑调度执行。
- **四维上下文透传**：分发任务的 `Runnable` 自动由 `AsyncContext.wrap(...)` 包装，进入异步存储 `AuditDiffStorageProvider.store` 与事件监听 `@EventListener(AuditDiffRecordedEvent.class)` 线程时完整还原 `MDC` `traceId`、`UserContextHolder` 与 `TenantContextHolder`，并在退出异步线程时自动清理。
- **旁路故障隔离与线程池边界**：若 `executor-bean-name` 配置了不存在的 Bean，启动期即抛出 `AuditDiffException(CONFIG_INVALID)` (`66002`)；若存储 SPI 或领域事件监听器在异步阶段抛异常，分发器记录警告并旁路隔离，不会反向回滚或污染已成功的业务请求。

---

## 7. SPI 扩展接管、错误码字典与职责边界

### 7.1 五大 SPI 扩展点与 `@ConditionalOnMissingBean` 接管方式

| SPI 接口 | 注册方式与默认装配行为 | 核心方法签名 | 典型生产定制场景 |
| :--- | :--- | :--- | :--- |
| `AuditDiffStorageProvider` | 单例 Bean (`@ConditionalOnMissingBean`)；默认 `DefaultAuditDiffStorageProvider`（SLF4J JSON 输出） | `void store(AuditDiffRecord record)` | 批量写入审计表 `sys_audit_diff_log`、投递 Kafka/MQ 或写入 ClickHouse/ES |
| `AuditDiffOperatorProvider` | 单例 Bean (`@ConditionalOnMissingBean`)；默认委托 `UserContextHolder` 提取用户 ID 与模拟态 | `String getOperatorUserName()` + default `getOperatorUserId()` / `getOriginalUserId()` / `isRunAs()` | 接入系统用户缓存或 Sa-Token 补充展示操作人姓名（`张明`）与工号 |
| `DiffDictResolver` | 可选单个 Bean（未注册时保留原值）；带默认 `resolveBatch` 降级适配器 | `String resolve(String dictType, String rawValue)` & `default Map<String, String> resolveBatch(String dictType, Collection<String> rawValues)` | 对接系统字典服务 / Redis 字典缓存实现一次性批量查询防 N+1 |
| `DiffFieldRedactor` | 有序集合注入 (`List<DiffFieldRedactor>`)，自动按 Spring `@Order` 链式评估 | `boolean shouldRedact(DiffFieldContext context)` | 动态系统参数表根据 `sensitive` 列遮蔽 `paramValue`，或按动态路由前缀遮蔽敏感属性 |
| `DiffSummaryFormatter` | 单例 Bean (`@ConditionalOnMissingBean`)；默认 `DefaultDiffSummaryFormatter`（中文分组归并摘要） | `String format(AuditDiffResult result, int maxSummaryLength)` | 统一输出英文摘要、Markdown 富文本对比卡片或适配企业审计全文规范 |

> **领域事件订阅补充**：当 `ateng.boot.audit-diff.dispatch.publish-event=true` 时，可通过标准 Spring `@EventListener(AuditDiffRecordedEvent.class)` 或 `ApplicationListener<AuditDiffRecordedEvent>` 异步接收已脱敏冻结的 `AuditDiffRecord` 做消息通知或告警联动，无需侵入存储 SPI。

### 7.2 专属错误码字典 (`AuditDiffResultCode`: `66001 ~ 66999`)

| 枚举常量 | 错误码 | 默认错误消息 | 典型触发原因 |
| :--- | :---: | :--- | :--- |
| `INVALID_PARAMETER` | `66001` | 审计比对参数非法 | `bizType` 为空、`fieldPath` 为空、`extra` 键空白或传 `null` 给 `AuditDiffResult`/`AuditDiffItem` |
| `CONFIG_INVALID` | `66002` | 审计比对配置参数非法 | `default-scan-mode` 设为 `DEFAULT`、`max-depth` 超出 `[1, 32]`、阈值 `< 1`、日期格式非法、时区非法或 `executor-bean-name` Bean 缺失 |
| `UNSUPPORTED_TYPE` | `66003` | 不支持的对象比对类型 | `oldObj` 与 `newObj` 均非空但运行期类型不兼容（如跨类型 POJO 或集合元素类型混杂） |
| `ELEMENT_KEY_NOT_FOUND` | `66004` | 复合集合元素未找到指定主键属性 | `@DiffField(elementKey = ...)` 指定的属性名在元素类型/`Map` 中缺失、元素为标量或主键值为 `null` |
| `DIFF_COMPUTE_FAILED` | `66005` | 对象变更差异计算失败 | 反射读取字段访问器异常或结构遍历内部故障（完整保留原始 `cause`） |
| `DISPATCH_FAILED` | `66006` | 变更审计记录分发失败 | 分发参数异常或底层转译故障 |

### 7.3 与 `ateng-boot-web` `@OperateLog` 的正交协作边界

- **`@OperateLog`（`ateng-boot-web`）**：侧重 **HTTP 接口请求入口级** 的 URL、方法名、入参摘要、耗时与成功失败状态记录；
- **`AuditDiffTemplate`（`ateng-boot-audit-diff`）**：侧重 **Service 领域逻辑内部** 基于提交前快照 vs 提交后状态执行的精确字段级改前/改后对比。两者在同一个请求内可通过 `traceId` 天然串联，互不耦合。

---

## 8. 完整 YAML 配置属性清单

全量属性前缀为 `ateng.boot.audit-diff`，全部通过 Spring Boot `@ConfigurationProperties` 强类型绑定，并在容器启动期执行 Fail-Fast 边界校验：

```yaml
ateng:
  boot:
    audit-diff:
      # 是否启用对象变更审计自动装配（默认 true）
      enabled: true
      # 全局默认字段扫描策略：ALL_FIELDS / ANNOTATED_ONLY（不允许设为 DEFAULT，默认 ALL_FIELDS）
      default-scan-mode: ALL_FIELDS
      # 是否自动排除默认持久化噪音字段基线（serialVersionUID/createTime/updateTime/createBy/updateBy/version/deleted，默认 true）
      exclude-default-noise-fields: true
      # 全局追加排除的字段名集合（精确匹配，默认空）
      extra-ignored-fields: []
      # 是否将空字符串 "" 与纯空白串视同 null 判等（默认 false）
      treat-blank-as-null: false
      # 是否对未显式标注 @DiffField(nested = true) 的普通嵌套 POJO 自动递归下钻（默认 false）
      auto-nested: false
      # 嵌套对象与集合下钻最大递归深度（允许范围 1 ~ 32，默认 5）
      max-depth: 5
      # 单字段原始值/展示值最大保留字符长度（>= 1，默认 2048）
      max-value-length: 2048
      # 单次 Diff 最多保留的变更明细条目数（>= 1，默认 200）
      max-diff-items: 200
      # 默认人类可读摘要最大字符长度（>= 1，默认 500）
      max-summary-length: 500
      # 默认日期时间格式化模板（默认 yyyy-MM-dd HH:mm:ss）
      date-time-pattern: "yyyy-MM-dd HH:mm:ss"
      # 默认纯日期格式化模板（默认 yyyy-MM-dd）
      date-pattern: "yyyy-MM-dd"
      # 默认纯时间格式化模板（默认 HH:mm:ss）
      time-pattern: "HH:mm:ss"
      # Instant / Date 等瞬间类型格式化时区（默认 Asia/Shanghai）
      time-zone: "Asia/Shanghai"
      # 无字段发生变更时是否仍分发留痕（默认 false 静默跳过）
      record-when-unchanged: false

      security:
        # 是否启用高敏驼峰词尾自动熔断防线（默认 true）
        detect-sensitive-field-names: true
        # 是否启用纯类名反射探测持久层 @FieldEncrypt 注解（默认 true）
        detect-mybatis-field-encrypt: true
        # 业务线额外追加的高敏词尾关键词集合（按驼峰/分隔符匹配尾词，如 webhookKey）
        extra-sensitive-keywords: []
        # 精确豁免高敏词尾熔断的字段名或路径白名单（忽略大小写，如 passwordRetryCount）
        excluded-sensitive-fields: []

      dispatch:
        # 是否启用受管线程池异步分发（默认 true；false 时就地同步执行）
        async: true
        # 存在活跃 Spring 事务时是否延迟至事务提交后才分发，杜绝回滚幻影记录（默认 true）
        after-commit: true
        # 是否在分发时同步发布 Spring 领域事件 AuditDiffRecordedEvent（默认 true）
        publish-event: true
        # 可选自定义异步线程池 Executor Bean 名称（留空委托 Core AsyncUtil.getExecutor()）
        executor-bean-name: ""
```

> 完整的多领域控制器交互示例与可一键启动的离线体验工程，请参阅配套体验卡：[ateng-boot-sample-audit-diff](../ateng-boot-samples/ateng-boot-sample-audit-diff/README.md)。
