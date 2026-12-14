# ateng-boot-sample-audit-diff 对象级字段变更 Diff 与安全脱敏体验工程

> 专注于演示与自验 `ateng-boot-audit-diff` 在多源聚合、集合主键对齐、批量字典译文、三道 Fail-Safe 安全防线及事务提交后异步留痕等真实业务场景下的开箱使用。

---

## 1. 快速启动与服务端口

- **默认 HTTP 端口**：`8080`（可在 `src/main/resources/application.yml` 中修改）
- **启动方式**：
  ```bash
  # 方式一：IDE 中运行 SampleAuditDiffApplication.java 的 main 方法
  # 方式二：命令行启动
  mvn spring-boot:run -pl ateng-boot-samples/ateng-boot-sample-audit-diff
  ```

---

## 2. 运行环境与双模切换

- **默认/CI 模式**：零外部数据库与消息中间件依赖，内置内存级 `PlatformTransactionManager`、内存审计存储与领域事件监听器 `SampleAuditRecordStore`、批量样例字典 `SampleDictResolver` 及动态参数遮蔽 `DiffFieldRedactor`，启动即可 100% 离线体验全部接口；
- **Local 真实模式**：如需调整异步分发策略或追加本地调试敏感关键词，复制 `src/main/resources/application-local.example.yml` 为 `application-local.yml`（已被 Git 忽略，CI 零风险），附加 `-Dspring-boot.run.profiles=local` 启动即可。

---

## 3. 核心 Controller 接口与一键体验

应用按业务领域拆分为 **4 大高内聚场景控制器**（统一采用 JSR-303 DTO 校验、严守零实体泄漏并返回 `Result<T>`）：

### 3.1 领域一：基础比对与多源聚合 (`AuditDiffBasicController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **员工主档案 + 角色集合多源聚合留痕 (`AuditDiffBuilder`)** | `POST /sample/audit-diff/basic/employee-aggregate` | `curl -X POST "http://localhost:8080/sample/audit-diff/basic/employee-aggregate" -H "Content-Type: application/json" -H "X-Trace-Id: trace-demo-01" -H "X-Tenant-Id: tenant-hr" -H "X-User-Id: u-1001" -d "{\"employeeId\":\"EMP-1001\",\"newName\":\"张明（技术总监）\",\"newDeptCode\":\"D002\",\"newMobile\":\"13987654321\",\"newSalary\":15000.00,\"newCity\":\"杭州\",\"newRoleCodes\":[\"ADMIN\",\"AUDITOR\"]}"` |
| **单边新增（`oldObj=null`）或删除（`newObj=null`）全字段展开** | `POST /sample/audit-diff/basic/employee-lifecycle` | `curl -X POST "http://localhost:8080/sample/audit-diff/basic/employee-lifecycle" -H "Content-Type: application/json" -d "{\"employeeId\":\"EMP-2002\",\"name\":\"王磊\",\"deptCode\":\"D001\",\"mobile\":\"13700008888\",\"deleteMode\":false}"` |
| **Java `record`、`ANNOTATED_ONLY` 与 `treatBlankAsNull` 覆写预览** | `POST /sample/audit-diff/basic/preview-options` | `curl -X POST "http://localhost:8080/sample/audit-diff/basic/preview-options" -H "Content-Type: application/json" -d "{\"oldDisplayName\":\"张明\",\"newDisplayName\":\"张明\",\"oldBio\":null,\"newBio\":\"   \",\"treatBlankAsNull\":true}"` |
| **多源聚合预览（`compareField`/`compareKeyedCollection`/`addItem`）后显式 `record` 留痕** | `POST /sample/audit-diff/basic/preview-and-record` | `curl -X POST "http://localhost:8080/sample/audit-diff/basic/preview-and-record" -H "Content-Type: application/json" -d "{\"orderNo\":\"SO-20261214-009\",\"oldRemark\":\"常规发货\",\"newRemark\":\"加急冷链直发\",\"item1NewQty\":3,\"manualConfirmItemLabel\":\"客户加急确认\"}"` |

### 3.2 领域二：复合结构对齐与防爆截断 (`AuditDiffComplexController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **订单明细 `elementKey="skuId"` 对齐、枚举译文与防 N+1 批量字典** | `POST /sample/audit-diff/complex/order-items` | `curl -X POST "http://localhost:8080/sample/audit-diff/complex/order-items" -H "Content-Type: application/json" -d "{\"orderNo\":\"SO-20261214-001\",\"newStatusCode\":\"SHIPPED\",\"newOwnerDept\":\"D004\",\"item1NewQty\":5,\"item1NewPrice\":299.00,\"addItem3\":true,\"removeItem2\":false}"` |
| **大报文单值长度、明细条数与摘要长度防爆截断预览** | `POST /sample/audit-diff/complex/truncation-preview` | `curl -X POST "http://localhost:8080/sample/audit-diff/complex/truncation-preview" -H "Content-Type: application/json" -d "{\"maxValueLength\":24,\"maxDiffItems\":4,\"maxSummaryLength\":60,\"textLength\":100,\"mapEntryCount\":8}"` |

### 3.3 领域三：三道安全防线与动态遮蔽 (`AuditDiffSecurityController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **账号安全三道防线零明文对照（含 `Count`/`Time` 防误杀）** | `POST /sample/audit-diff/security/account-update` | `curl -X POST "http://localhost:8080/sample/audit-diff/security/account-update" -H "Content-Type: application/json" -d "{}"` |
| **系统参数与动态 `Map` 敏感键防线 3 条件遮蔽 (`DiffFieldRedactor`)** | `POST /sample/audit-diff/security/system-params` | `curl -X POST "http://localhost:8080/sample/audit-diff/security/system-params" -H "Content-Type: application/json" -d "{\"paramKey\":\"sms.gateway.endpoint\",\"oldValue\":\"demo-old-param-value\",\"newValue\":\"demo-new-param-value\",\"sensitive\":true}"` |

### 3.4 领域四：事务后异步留痕与流水观测 (`AuditDiffDispatchController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **Spring 事务提交异步留痕 vs 抛异常回滚零幻影记录** | `POST /sample/audit-diff/dispatch/tx-update` | `curl -X POST "http://localhost:8080/sample/audit-diff/dispatch/tx-update" -H "Content-Type: application/json" -d "{\"employeeId\":\"EMP-TX-01\",\"newName\":\"陈晓（事务验证）\",\"newDeptCode\":\"D002\",\"simulateRollback\":false}"` |
| **无变更默认静默跳过 vs `recordWhenUnchanged` 强制留痕** | `POST /sample/audit-diff/dispatch/unchanged-check` | `curl -X POST "http://localhost:8080/sample/audit-diff/dispatch/unchanged-check" -H "Content-Type: application/json" -d "{\"employeeId\":\"EMP-SAME-01\",\"recordWhenUnchanged\":true}"` |
| **查询内存审计存储、事件计数与异步上下文透传快照** | `GET /sample/audit-diff/dispatch/records` | `curl "http://localhost:8080/sample/audit-diff/dispatch/records"` |
| **清空内存审计快照与批量字典统计计数器** | `DELETE /sample/audit-diff/dispatch/records` | `curl -X DELETE "http://localhost:8080/sample/audit-diff/dispatch/records"` |

---

## 4. 全真自动化回归命令

```bash
mvn test -pl ateng-boot-audit-diff,ateng-boot-samples/ateng-boot-sample-audit-diff -am -T 1C -nsu -B
```

> 详细原理机制、全景 API 速查矩阵与完整配置属性清单，请参阅核心 Starter 文档：[ateng-boot-audit-diff README](../../ateng-boot-audit-diff/README.md)。
