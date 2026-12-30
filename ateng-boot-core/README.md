# ateng-boot-core 核心通用底座

> 提供全局统一 API 响应契约、因果异常与分层防卫体系、强类型字典枚举、多维异步上下文透传、受管多业务线程池、零 XML 工业级日志引擎与纯原生分布式发号底座。

---

## 0. 特性与公共 API 全景速查矩阵

| 特性分类 | 特性名称 | 核心门面 / 注解 / SPI | 关键配置项 (`ateng.boot.*`) | 关键 API 签名 / 核心行为 | 锚定验证源头 (*Test / Sample) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **API 响应契约** | 强类型通用统一响应模型 | `Result<T>` | - | `Result.success()`, `Result.success(data)`, `Result.fail(...)`, `getOrThrow()`（失败抛出 `BusinessException` 时自动透传 `traceId`）, `map()`, `peek()`, `ifFail()`, `orElseGet()`, `orElseThrow()`, `orElseThrowSupply(Supplier)` | `ResultTest.java`, `CoreContractControllerTest.java`, `CoreResilienceScenarioServiceTest.java` |
| **标准状态码与号段治理** | 统一状态码契约、预置枚举与千位号段治理 | `IResultCode`, `CommonResultCode`, `ResultCodeSegment`, `ResultCodeUtil` | - | `CommonResultCode.SUCCESS(200)`, `BAD_REQUEST(400)`, `UNAUTHORIZED(401)`, `FORBIDDEN(403)`, `NOT_FOUND(404)`, `INTERNAL_SERVER_ERROR(500)`; `ResultCodeSegment.SYSTEM_CORE/AUTH_SECURITY/...`; `ResultCodeUtil.getSegment(code)`, `isInSegment(...)`, `assertInSegment(int, segment)`, `assertInSegment(IResultCode, segment)`, `assertUnique(...)` | `CommonResultCodeTest.java`, `ResultCodeUtilTest.java`, `CoreContractControllerTest.java`, `CoreResilienceScenarioServiceTest.java` |
| **分页传输契约** | 防越界分页入参、强类型排序、安全清洗与纯净出参模型 | `PageQuery`, `SortItem`, `PageResult<T>` | - | `PageQuery.getCurrent()`, `PageQuery.getSize()`, `PageQuery.safeCurrent()`, `PageQuery.safeSize()`, `PageQuery.normalize()`, `PageQuery.offset()` (防溢出计算), `PageQuery.addAsc/Desc()`, `SortItem.asc/desc()`, `PageResult.of(list, total, current, size)`, `PageResult.map(mapper)`, `hasPrevious()`, `hasNext()`, `isEmpty()` | `PageQueryTest.java`, `SortItemTest.java`, `PageResultTest.java`, `CoreContractControllerTest.java`, `CoreResilienceScenarioServiceTest.java` |
| **因果异常体系** | 业务受控异常、双模堆栈治理、跨进程 `traceId` 透传与幂等专用异常 | `BusinessException`, `IdempotentException` | - | `BusinessException(resultCode)`, `BusinessException(code, msg, cause)`（有 cause 默认保留完整调用栈与因果链，无 cause 零抓栈开销）, `BusinessException(..., writableStackTrace)`, `withTraceId(traceId)` / `getTraceId()`（支持跨进程透传并由 `Result.getOrThrow()` 自动绑定）; `new IdempotentException("请求重复")` 防重拦截 | `BusinessExceptionTest.java`, `ResultTest.java`, `IdempotentExceptionTest.java`, `CoreContractControllerTest.java`, `CoreResilienceScenarioServiceTest.java`, `CoreResilienceAndPipelineControllerTest.java` |
| **业务语义断言** | 快速失败业务语义前置防卫门面 | `BusinessAssert` | - | `isTrue(...)`, `isFalse(...)`, `notNull(...)`, `isNull(...)`, `hasText(...)`, `notEmpty(...)`, `equals(...)`, `{}` 占位符惰性格式化, `Supplier<String>`, 数值区间断言 (`gt`, `gte`, `lt`, `lte`, `between`) | `BusinessAssertTest.java`, `CoreContractControllerTest.java`, `CoreResilienceScenarioServiceTest.java` |
| **分层双防校验** | 批量列表防漏检、分组标记与高精度编程式防卫 | `ValidList<E>`, `ValidationGroups`, `ValidatorUtil` | - | `ValidList<E>` 解决 Spring 默认直接注入 `List<T>` 漏检 JSR-303 问题；`ValidationGroups.Create/Update/Query/Status`；`ValidatorUtil.validate(obj)` 非 Web 边界快速失败；`isSocialCreditCode` 执行 GB 32100-2015 Mod-31 校验，`isIdCard` 含闰年校验 | `ValidListTest.java`, `ValidatorUtilTest.java`, `CoreContractControllerTest.java` (`POST /sample/core/contract/customers/create`, `/update`), `CoreDataProcessingScenarioServiceTest.java` |
| **强类型通用枚举** | 通用枚举契约、标准选项模型、别名注解、高速解析门面与 JSR-303 格式防卫 | `IBaseEnum<T>`, `OptionItem<T>`, `@EnumAlias`, `EnumUtil`, `@InEnum`, `InEnumValidator` | - | `IBaseEnum.getCode()`, `getLabel()`, `matches(code)`, `toOption()`, `getValue()`; `OptionItem.of(...)`; `EnumUtil.fromCode(...)`, `getByCodeOrThrow(...)`, `getLabelByCode(...)`, `isValidCode(...)`, `toOptions(...)`, `getAllCodes(...)`; `@InEnum(value = OrderStatusEnum.class)` 第一道防线校验拦截 | `EnumUtilTest.java`, `InEnumValidatorTest.java`, `CoreContractControllerTest.java` |
| **分布式发号器与短码** | 2026 纪元雪花发号器、RFC 9562 `UUIDv7` 与 Base62 短码 | `IdUtil`, `Snowflake`, `SnowflakeIdInfo` | - | `IdUtil.nextId()`, `IdUtil.nextIdStr()`, `IdUtil.getSnowflake()`, `IdUtil.setSnowflake(snowflake)` / `resetSnowflakeIfSame(...)` / `resetSnowflake()`, `IdUtil.parseSnowflake(id)` 逆向反解元数据，`IdUtil.toBase62(long)`, `IdUtil.fromBase62(str)`, `IdUtil.uuidV7()`, `IdUtil.simpleUuidV7()`, `IdUtil.fastSimpleUUID()`, `IdUtil.fastUUID()`, `IdUtil.nanoId()`, `IdUtil.secureNanoId()` | `IdUtilTest.java`, `SnowflakeTest.java`, `CoreUtilityHardeningTest.java`, `AtengCoreAutoConfigurationTest.java`, `CoreSecurityControllerTest.java` (`GET /sample/core/security/distributed-id`), `CoreResilienceScenarioServiceTest.java` |
| **核心四维上下文与扩展快照 SPI** | 受管线程池核心四维上下文捕获、声明式作用域与多语言 SPI | `AsyncContext`, `ContextCopyingTaskDecorator`, `AsyncContextSnapshotProvider`, `LocaleAsyncContextSnapshotProvider` | `ateng.boot.async.*` | `AsyncContext.capture()`, `ContextSnapshot#openScope()`, `wrap(runnable/callable)`, `wrapSupplier(supplier)`, `registerSnapshotProviderIfAbsent(...)`, 传递核心四维上下文 $\langle\text{MDC}, \text{User}, \text{TenantId}, \text{IgnoreTenant}\rangle$ + 可扩展上下文快照 SPI（内置 `LocaleAsyncContextSnapshotProvider` 自动透传 `LocaleContextHolder`） | `AsyncContextTest.java`, `AtengAsyncAutoConfigurationTest.java`, `ContextCopyingTaskDecoratorTest.java`, `CoreAsyncAndContextControllerTest.java` (`POST /sample/core/async/context-governance`), `CoreContextScenarioServiceTest.java` |
| **多业务异步底座、可观测虚拟线程与定时调度** | 多业务受管线程池、虚拟线程活跃观测、定时调度器、动态调参与超时短路汇聚 | `AsyncProperties`, `AsyncPoolProperties`, `DynamicAsyncPoolRegistrar`, `AsyncExecutorFactory`, `ObservableVirtualTaskExecutor`, `AtengAsyncAutoConfiguration`, `AsyncExecutionMode`, `AsyncRejectedPolicy`, `AsyncUtil`, `ThreadPoolStatus` | `ateng.boot.async.enabled`, `core-pool-size`, `max-pool-size`, `queue-capacity`, `keep-alive`, `thread-name-prefix`, `virtual-thread-name-prefix`, `concurrency-limit`, `wait-for-tasks-to-complete-on-shutdown`, `await-termination`, `mode`, `rejected-policy` (`CALLER_RUNS`, `ABORT`, `DISCARD`, `DISCARD_OLDEST`, `WARN_CALLER_RUNS`, `WARN_ABORT`, `WARN_DISCARD`, `WARN_DISCARD_OLDEST`), `pools.*` | `AsyncProperties` 实现 Spring 原生 `Validator` 零三方校验器依赖启动防卫；`ObservableVirtualTaskExecutor` 实时上报虚拟线程 `activeCount`；`AsyncExecutorFactory.createScheduledExecutor(...)` 上下文感知受管定时调度；`AsyncUtil.getStatus/resize/run/supply/allOf/supplyAll/allMatches` | `AtengAsyncAutoConfigurationTest.java`, `DynamicAsyncPoolRegistrarTest.java`, `AsyncUtilTest.java`, `CoreReportExportScenarioServiceTest.java`, `CoreContextScenarioServiceTest.java`, `CoreAsyncAndContextControllerTest.java` |
| **命名线程工厂** | 线程池命名与异常处理标准件 | `NamedThreadFactory` | - | `NamedThreadFactory(prefix)`, `newThread(runnable)`（支持自定义前缀、守护属性与 UncaughtExceptionHandler，消除匿名线程池） | `NamedThreadFactoryTest.java`, `CoreContextScenarioServiceTest.java` |
| **上下文持有者** | 用户身份与多租户双维有界栈式隔离与惰性防泄漏 | `UserContextHolder`, `TenantContextHolder`, `ContextStackSupport`, `UserSnapshot`, `TenantSnapshot` | - | 共享包内 `ContextStackSupport`（深度上限 `64` 防栈溢出）；`UserContextHolder`: `set`/`setUserId`/`get`/`getExplicit`/`getUserIdAsLong`/`isRunAs`/`getOriginalUserId`/`runWithUser`/`capture`/`restore`/`clear`; `TenantContextHolder`: `setTenantId`/`getTenantId`/`getExplicit`/`getTenantIdAsLong`/`isIgnoreTenant`/`setIgnoreTenant`/`runWithTenant`/`runWithoutTenant`/`capture`/`restore`/`clear` | `UserContextHolderTest.java`, `TenantContextHolderTest.java`, `ContextStackSupportTest.java`, `CoreAsyncAndContextControllerTest.java`, `CoreContextScenarioServiceTest.java` |
| **审计/租户/白名单 SPI** | 跨中间件解耦上下文与免租户过滤表扩展点 | `CurrentUserProvider`, `CurrentTenantProvider`, `TenantIgnoreTableProvider` | - | `CurrentUserProvider`: `getCurrentUser()`, `getOriginalUser()`, `isRunAs()`; `CurrentTenantProvider`: `getCurrentTenantId()`（对接 Sa-Token / MyBatis-Plus）；`TenantIgnoreTableProvider`: `getIgnoreTables()`（`@FunctionalInterface`，聚合免行级租户过滤表清单，例如 Flyway 自动贡献全量历史表） | `UserContextHolderTest.java`, `TenantContextHolderTest.java`, `DefaultTenantLineHandlerTest.java`, `FlywayMybatisPlusBarrierTest.java`, `CoreContextScenarioServiceTest.java` |
| **安全序列化与内存深克隆** | 零 `@class` 污染高性能 Jackson 门面、上下文感知长整型转串与数值保真序列化 | `JsonUtil`, `NumericLongSerializer`, `ContextualLongToStringSerializer` | - | `toJsonString(obj)`, `toJsonStringWithLongToString(obj)`, `toJsonBytes(obj)`, `toPrettyJsonString(obj)`, `createLongToStringObjectMapper()`, `parseObject(...)`（含 `byte[]` + `TypeReference`）, `parseList(...)`（含 `byte[]`）, `parseMap(...)`（含 `byte[]`）, `reset()`, `isValidJson(json)`, `readTree(...)`, `deepClone(obj)`；`NumericLongSerializer` 与 `ContextualLongToStringSerializer` 继承 `StdScalarSerializer` 并支持 `serializeWithType`，保真非主键数值并响应 `@JsonFormat(shape = NUMBER / NUMBER_INT)` 覆写 | `JsonUtilTest.java`, `JsonUtilDeepCloneTest.java`, `NumericLongSerializerTest.java`, `ContextualLongToStringSerializerTest.java`, `CoreContractControllerTest.java` (`GET /sample/core/contract/numeric-long-demo`), `CoreDataAndTreeControllerTest.java` (`POST /sample/core/data/json-and-bean`) |
| **敏感数据脱敏** | 15 大类敏感信息动态掩码与内存真明文防护 | `@FieldSensitive`, `DesensitizeUtil`, `SensitiveJsonSerializer`, `SensitiveType` | - | `DesensitizeUtil.mobilePhone(str)`, `idCard(str)`, `unifiedCreditCode(str)`, `secretKey(str)`, `passport(str)` 等，保证“内存真明文”防脏写 | `DesensitizeUtilTest.java`, `SensitiveJsonSerializerTest.java`, `CoreSecurityControllerTest.java`, `CoreSecurityScenarioServiceTest.java` |
| **退避指数重试** | 纯原生轻量无第三方重试与动态退避配置 | `RetryUtil`, `RetryUtil.RetryConfig`, `RetryUtil.RetryListener` | - | `execute(supplier, config, fallback)`, `executeAction(runnable, config, fallback)`; `RetryConfig.builder().maxAttempts(...).delay(...).multiplier(...).maxDelay(...).jitter(...).retryPredicate(...).onRetry(...).delayFunction(ex -> Duration)` 支持 Equal Jitter 抖动、自定义异常驱动退避函数与 Fallback 降级 | `RetryUtilTest.java`, `CoreResilienceScenarioServiceTest.java`, `CoreResilienceAndPipelineControllerTest.java` |
| **加解密、流式摘要与 Hex** | 原生 AES/SM4 (CBC/ECB/GCM/Packed)、Base64URL、流式摘要与恒定比对 | `CryptoUtil`, `DigestUtil`, `HexUtil` | - | `CryptoUtil`: `generateKey`, `generateSm4Key`, `generateIv`, `generateGcmIv`, `encodeBase64/Url`, `decodeBase64/Url`, `constantTimeEquals`（恒定时间防侧信道）, `encryptGcm/decryptGcm`（含 `aad`）, `encryptGcmPacked/decryptGcmPacked`（`12B IV + 密文 + 16B Tag` 标准 Base64 自包含封装）, `encryptCbc/decryptCbc`, `encryptSm4Cbc/decryptSm4Cbc`, `encryptSm4Ecb/decryptSm4Ecb`, `encryptSm4Gcm/decryptSm4Gcm`, `encryptSm4GcmPacked/decryptSm4GcmPacked`; `DigestUtil`: `sha256/sha512/sm3`（含 `byte[]` / `String` / 非关闭 `InputStream` 流式重载）与 `*Hex`, `md5Hex`; `HexUtil`: `encodeHex`, `decodeHex` | `CryptoUtilTest.java`, `DigestUtilTest.java`, `HexUtilTest.java`, `CoreSecurityControllerTest.java` (`POST /sample/core/security/crypto`, `POST /sample/core/security/kdf-and-stream`), `CoreSecurityScenarioServiceTest.java` |
| **安全文件与流处理** | 路径穿越防御、隐性垃圾过滤、安全有界读取与临时文件 | `FileUtil` | - | `FileUtil.cleanFilename(name)`（防御 `../` 路径穿越）, `cleanPath(path)`, `resolveSafePath(baseDir, subPath)` (安全子路径解析防逃逸), `isSystemJunkFile(path)` (过滤 .DS_Store / desktop.ini), `filterValidPaths(paths)`, `getExtName(name)`, `formatSize(bytes)`, `readNBytesSafe(stream, maxBytes)` (防 OOM 安全有界读取), `createTempFile(...)` | `FileUtilTest.java`, `CoreDataProcessingScenarioServiceTest.java`, `CoreSystemAndAuditControllerTest.java` |
| **集合切片与大批量安全流转** | 零内存拷贝分批切片、分批映射聚合与安全收集器 | `CollectionUtil`, `BatchSliceUtil`, `MoreCollectors` | - | `CollectionUtil.partition(list, batchSize)`（基于 subList 视图切片，防 OOM 批量流转）, `BatchSliceUtil.slice(list, sliceSize)`, `forEachSlice(list, sliceSize, consumer)`, `mapSlice(list, sliceSize, mapper)`（分批映射聚合）, `MoreCollectors.toSafeMap(...)`, `distinctByKey(...)` | `CollectionUtilTest.java`, `BatchSliceUtilTest.java`, `MoreCollectorsTest.java`, `CoreUtilityHardeningTest.java`, `CoreDataAndTreeControllerTest.java` |
| **树形森林装配与析取** | O(N) 线性组装（防空 ID 脏节点）、递归剪枝、展平与路径探寻 | `TreeUtil` | - | `TreeUtil.build(...)`（自动过滤 `id == null` 脏节点）, `buildForest(...)`, `filter(...)`, `flatten(roots, childrenGetter)` / `flattenTree(...)`, `findPath(...)`, `getLeafNodes(...)` | `TreeUtilTest.java`, `CoreUtilityHardeningTest.java`, `CoreDataProcessingScenarioServiceTest.java`, `CoreDataAndTreeControllerTest.java` |
| **类型安全引用** | SerializedLambda 强类型字段推导与受管 LRU 缓存 | `LambdaUtil`, `PropertyFunc` | `ateng.boot.core.cache.default-max-capacity`, `default-ttl` | `LambdaUtil.getFieldName(func)`（解析 `User::getName` -> `"name"`，带本地并发缓存）, `LambdaUtil.resolve(func)`, `LambdaUtil.configureCache(maxCapacity, ttl)` (外置配置自动绑定注入) | `LambdaUtilTest.java`, `CoreDataProcessingScenarioServiceTest.java`, `CoreDataAndTreeControllerTest.java` |
| **标准日期、安全日尾与工作日** | 标准日期常量、无损互转、MySQL 安全日尾、周月季年边界与工作日推演 | `DatePattern`, `DateTimeUtil` | - | `DateTimeUtil.toLocalDateTime(date)`, `toDate(ldt)`, `toEpochMilli(ldt)`, `beginOfDay(ldt)`, `endOfDay(ldt)`, `endOfDayMillis(...)`, `endOfDaySeconds(...)`（MySQL `DATETIME(3)/(0)` 防进位）, `beginOfWeek/Month/Quarter/Year`, `endOfWeek/Month/Quarter/Year`, `betweenDays(...)`, `isWorkday(date)`, `plusWorkdays(date, workdays)`, `betweenWorkdays(start, end)` | `DatePatternTest.java`, `DateTimeUtilTest.java`, `CoreUtilityHardeningTest.java`, `CoreDataAndTreeControllerTest.java` |
| **高性能随机与 CSPRNG 令牌** | 无锁抽样洗牌与密码学安全随机令牌家族 | `RandomUtil` | - | `RandomUtil.randomNumbers(len)`（底层委托 `SecureRandom`）, `secureRandomNumbers(len)`, `secureRandomString(len)`, `secureRandomBytes(len)`, `secureRandomHex(len)`, `secureTokenBase64Url(len)`, `randomString(len)`, `randomInt(min, max)`, `randomEle(list)`, `randomEles(list, count)`, `shuffle(list)`, `shuffleNew(list)` | `RandomUtilTest.java`, `CoreUtilityHardeningTest.java`, `CoreSecurityControllerTest.java`, `CoreDataAndTreeControllerTest.java` |
| **通用辅助原语** | 对象属性安全拷贝、不可变元组与 Spring 容器门面 | `BeanUtil`, `Pair`, `Triple`, `SpringUtil`, `AtengCoreAutoConfiguration` | - | `BeanUtil.copy(...)`, `copyList(...)`, `BeanUtil.copyIgnoreNull(source, target)`, `Pair.of(...)`, `Triple.of(...)`, `SpringUtil.getBean(...)`, `containsBean(...)`, `isDev/isProd/isTest()`, `getServerPort()` | `BeanUtilTest.java`, `PairTripleTest.java`, `SpringUtilTest.java`, `CoreDataProcessingScenarioServiceTest.java`, `CoreDataAndTreeControllerTest.java`, `CoreSystemAndAuditControllerTest.java` |
| **事务同步门面与状态枚举** | 事务生命周期门面、上下文穿透与事务状态枚举 | `TransactionUtil`, `TransactionCompletionStatus` | - | `executeBeforeCommit(task)`, `executeAfterCommit(task)`, `executeAfterRollback(task)`, `executeAfterCompletion(action)`, `executeAfterCommitAsync(task)` / `executeAfterCommitAsync(task, executor)`, `publishAfterCommit(event)`, `isActualTransactionActive()`, `isSynchronizationActive()`, `TransactionCompletionStatus.COMMITTED/ROLLED_BACK/UNKNOWN` | `TransactionUtilTest.java`, `CoreContextScenarioServiceTest.java`, `CoreAsyncAndContextControllerTest.java` |
| **操作审计契约与事件发布** | 操作日志模型、操作动作枚举与解耦事件 | `OperateLogModel`, `OperateTypeEnum` (`IBaseEnum<Integer>`), `OperateLogEvent` | - | `OperateLogModel.builder()`, `getUserAgent()/getBrowser()/getOs()`, `model.isSuccess()`, `model.addExtra(k, v)`, `OperateTypeEnum.of(code)` / `fromValue(val)` / `getLabel()`、`EnumUtil.toOptions(OperateTypeEnum.class)` / `fromCode(...)` / `getLabelByCode(...)`、`new OperateLogEvent(source, model)` 异步事件解耦发布（`costTime` 标配 `NumericLongSerializer`） | `OperateLogModelTest.java`, `InEnumValidatorTest.java`, `NumericLongSerializerTest.java`, `CoreResilienceScenarioServiceTest.java`, `CoreSystemAndAuditControllerTest.java` |
| **客户端 UA 解析** | 纯 JDK 17 零外部依赖防 ReDoS User-Agent 净化与解析 | `UserAgentUtil`, `UserAgentInfo` | - | `UserAgentUtil.parse(ua[, maxLength])`, `sanitize(ua, maxLength)`, `parseBrowser(ua)`, `parseOs(ua)`, `isMobile(ua)`；`UserAgentInfo(browser, browserVersion, os, osVersion, deviceType, mobile, rawUserAgent)`（空值或未知保底返回 `"Unknown"`） | `UserAgentUtilTest.java`, `CoreSystemAndAuditControllerTest.java` (`GET /sample/core/system/user-agent`) |
| **持久层无侵入 SQL 审计** | SQL 审计结构体与语法类型判定 | `SqlLogModel`, `SqlTypeEnum` | - | `SqlLogModel.builder()`, `model.getSql()`, `model.getCostTime()`, `SqlTypeEnum.of(code)`, `SqlTypeEnum.fromValue(value)`, `isDml()`, `isQuery()` 识别 SELECT/INSERT/UPDATE/DELETE/OTHER | `SqlLogModelTest.java`, `CoreSystemAndAuditControllerTest.java` |
| **进程内滑动窗口流控** | 高性能单机内存滑动窗口限流器 | `SlidingWindowCounter` | - | `SlidingWindowCounter(duration, sliceCount)`, `incrementAndGet(delta)`, `tryAcquire(delta, threshold)`, `getCount()`, `reset()` (基于环形时间切片，零外部中间件平滑限流与防刷) | `SlidingWindowCounterTest.java`, `CoreResilienceScenarioServiceTest.java`, `CoreResilienceAndPipelineControllerTest.java` |
| **纳秒级任务秒表** | 阶梯多任务秒表与函数剖析门面 | `StopWatch` | - | `new StopWatch(id)`, `start(taskName)`, `stop()`, `getTotalTimeMillis()`, `prettyPrint()`, `measureMillis(runnable)`, `measure(supplier)` | `StopWatchTest.java`, `CoreDataProcessingScenarioServiceTest.java`, `CoreSystemAndAuditControllerTest.java` |
| **网络通信地址与网段匹配** | 内核路由嗅探、CIDR 双向匹配、虚拟网卡过滤与分级 SSRF 判定 | `NetUtil`, `CidrMatcher`, `NetProperties` | `ateng.boot.core.net.preferred-ip`, `ateng.boot.core.net.preferred-networks`, `ateng.boot.core.net.ignored-interfaces` | `NetUtil.getLocalIpv4()`（五级决策链）, `getLocalMacBytes()`, `isPortAvailable`, `findAvailablePort`, 分级 SSRF 判定 `isInternalOrReservedAddress` / `isPublicAddress` / `isLoopbackOrWildcard` / `isPrivateNetwork` / `isMetadataOrSpecialReserved`；`CidrMatcher` 支持 IPv4/IPv6 与 IPv4-mapped IPv6 双向等价匹配及 `stripPort` | `NetUtilTest.java`, `CidrMatcherTest.java`, `CoreUtilityHardeningTest.java`, `CoreSystemScenarioServiceTest.java`, `CoreSystemAndAuditControllerTest.java` (`GET /sample/core/system/ssrf-address-check`) |
| **安全类型转换** | 纯原生强类型安全转换与集合/迭代解包 | `ConvertUtil` | - | `ConvertUtil.toLong(obj, defaultVal)`, `toInt(obj, defaultVal)`, `toDouble(obj, defaultVal)`, `toBoolean(obj, defaultVal)`, `toBigDecimal(obj, defaultVal)`, `toStr(obj, defaultVal)`, `toList(obj)` / `toList(obj, type)`, `toSet(obj)` / `toSet(obj, type)`（兼容 `Iterable` / `Iterator` / 数组安全解包，杜绝 NPE 与 `ClassCastException`） | `ConvertUtilTest.java`, `CoreDataProcessingScenarioServiceTest.java`, `CoreDataAndTreeControllerTest.java` |
| **异常分析与堆栈截断** | 因果链深度分析与有界堆栈序列化 | `ExceptionUtil` | - | `ExceptionUtil.getRootCause(throwable)` (内置循环依赖防护), `getMessage(throwable)`, `stackTraceToString(throwable, maxLen)` (防日志/数据库撑爆优雅截断) | `ExceptionUtilTest.java`, `CoreDataProcessingScenarioServiceTest.java`, `CoreSystemAndAuditControllerTest.java` |
| **通用字符串算法** | 高性能占位符替换、驼峰下划线互转与安全截断 | `StringUtil` | - | `StringUtil.format(template, args)`, `toCamelCase(str)`, `toUnderlineCase(str)`, `containsAny(...)`, `containsIgnoreCase(...)`, `truncate(...)`, `mask(...)` | `StringUtilTest.java`, `CoreDataProcessingScenarioServiceTest.java`, `CoreDataAndTreeControllerTest.java` |
| **跨中间件消息传播契约与载荷序列化 SPI** | 核心四维上下文 + 扩展 SPI 默认 Fail-Closed 激活、序列化 SPI、非致命白名单与投递异常 | `MessageHeaderConstants`, `MessageContextPropagator`, `ContextProperties`, `CoreContextPolicyInitializer`, `MessagePayloadSerializer`, `DefaultJsonMessagePayloadSerializer`, `FatalExceptionClassifier`, `MessageDeliveryException` | `ateng.boot.core.context.allow-inbound-ignore-tenant`（默认 `false`，Fail-Closed） | `MessageContextPropagator.inject(headers[, bizKey])`, `activate(headers)`（默认忽略入站 `X-Ignore-Tenant: true` 防越权）, `activate(headers, allowInboundIgnoreTenant)` 局部授权, `runInContext` / `callInContext`, `extractString`; SPI `MessagePayloadSerializer`; `FatalExceptionClassifier.isFatal(ex)` / `registerTransient` / `unregisterTransient`; `MessageDeliveryException` | `MessageContextPropagatorTest.java`, `FatalExceptionClassifierTest.java`, `MessageDeliveryExceptionTest.java`, `AtengCoreAutoConfigurationTest.java`, `CoreAsyncAndContextControllerTest.java` (`POST /sample/core/async/tx-and-mq`) |
| **纯原生单飞有界 LRU 缓存** | `nanoTime` 单调时钟、按 Key Single-Flight 锁外计算、单条目 TTL 与锁外淘汰监听 | `ConcurrentLruCache<K, V>`, `EvictionListener`, `EvictionReason` | `ateng.boot.core.cache.default-max-capacity`, `default-ttl` | `ConcurrentLruCache(maxCapacity[, ttl[, evictionListener]])`, `get(key)`, `put(k, v[, entryTtl])`, `putIfAbsent(k, v[, entryTtl])`, `computeIfAbsent(k[, entryTtl], fn)`（按 Key Single-Flight 锁外执行 + 同线程递归死锁检出）, `remove`, `clear`, `size`, `containsKey`, `cleanUp` | `ConcurrentLruCacheTest.java`, `ConcurrentLruCacheHardeningTest.java`, `CoreDataAndTreeControllerTest.java` (`POST /sample/core/data/batch-and-cache`) |
| **安全受限 SpEL 求值门面** | 反 RCE & 反 DoS/ReDoS 只读沙箱与受管 AST 缓存 | `SpelUtil`, `SpelUtil.EvaluationOptions` | `ateng.boot.core.cache.default-max-capacity`, `default-ttl` | `SpelUtil.evaluate(..., EvaluationOptions)`, `evaluateMethod(...)`, `evaluateTrusted(...)`, `parseExpression(expr[, options])`（长度/AST 深度/节点数/集合变换深度/禁 `matches` ReDoS/禁写操作，校验失败不入缓存）, `configureCache`, `getCacheSize`, `clearCache` | `SpelUtilTest.java`, `CoreUtilityHardeningTest.java`, `CoreDataAndTreeControllerTest.java` (`POST /sample/core/data/spel-and-primitives`) |
| **函数式业务管道** | 轻量函数式管道编排、中断短路与阶段异常回调 | `Pipeline<C>`, `PipelineStage<C>`, `PipelineInterruptible`, `PipelineResult`, `PipelineErrorHandler` | - | `Pipeline.builder().addStage(...).setErrorHandler(...).build()`, `pipeline.execute(ctx[, errorHandler[, callback]])`, `result.isSuccess()`, `result.isTerminated()`, `result.orThrow()` | `PipelineTest.java`, `CorePipelineScenarioServiceTest.java`, `CoreResilienceAndPipelineControllerTest.java` |
| **原生安全 HMAC 加签** | 纯原生密钥散列 (`HMAC-SHA256/512` 与国密 `HmacSM3`) 及恒定时间比对 | `HmacUtil` | - | `HmacUtil.hmacSha256/Hex/Base64`, `hmacSha512/Hex/Base64` (`HMAC_SHA512`), `hmacSm3/Hex/Base64` (`HMAC_SM3`), `hmacSha1/Hex/Base64`, `hmacMd5/Hex/Base64`, `verify(byte[], byte[])`, `verifyHex`, `verifyBase64`（底层复用 `CryptoUtil.constantTimeEquals` 恒定时间安全比对，`verifyHex` 使用 `Locale.ROOT`） | `HmacUtilTest.java`, `CoreSecurityControllerTest.java` (`POST /sample/core/security/sign-and-verify`, `POST /sample/core/security/kdf-and-stream`), `CoreSecurityScenarioServiceTest.java` |
| **口令慢哈希与防枚举** | 纯 JDK 原生 `PBKDF2WithHmacSHA256` OWASP 2023+ 加盐慢哈希、防时序与防枚举校验 | `PasswordUtil` | -（静态常量：`DEFAULT_ITERATIONS=600000`, `MIN_ITERATIONS=10000`, `MAX_ITERATIONS=2000000`） | `PasswordUtil.hash(CharSequence/char[])`, `hash(raw, iterations)`, `matches(CharSequence/char[], encodedPassword)`, `needsUpgrade(encodedPassword[, targetIterations])`, `constantTimeDummyCheck(CharSequence/char[][, iterations])`（固定返回 `false`，用于“账号不存在”分支抵御时序枚举） | `PasswordUtilTest.java`, `CoreCryptoHardeningTest.java`, `CoreSecurityControllerTest.java` (`POST /sample/core/security/password`), `CoreSecurityScenarioServiceTest.java` |
| **原生 RSA 非对称与 JWK 原语** | 纯 JDK 2048/3072/4096 位 `RSA-OAEP-SHA256`、双模签验与 RFC 7517/7638 JWK | `RsaUtil` | -（`DEFAULT_KEY_SIZE=2048`, `MIN_KEY_SIZE=2048`, `MAX_KEY_SIZE=8192`, `OAEP_SHA256_OVERHEAD=66`） | `RsaUtil.generateKeyPair([2048/3072/4096])`, `encodePublicKeyBase64/ToPem`, `encodePrivateKeyBase64/ToPem`, `parsePublicKey`, `parsePrivateKey`（严格校验模数位长与奇数指数，检出 PKCS#1 引导转换）, `encryptOaep/decryptOaep`（显式 `MGF1-SHA256`）, `signSha256/verifySha256`, `signPss/verifyPss`, `toJwkMap`, `parsePublicKeyFromJwk`, `computeJwkThumbprint`（RFC 7638 43 位 `kid`） | `RsaUtilTest.java`, `CoreCryptoHardeningTest.java`, `CoreSecurityControllerTest.java` (`POST /sample/core/security/asymmetric-crypto`), `CoreSecurityScenarioServiceTest.java` |
| **原生国密 SM2 原语** | 纯 JDK 雅可比坐标 GB/T 32918 国密椭圆曲线加解密与 SM2/SM3 签验 | `Sm2Util`, `Sm2Util.Sm2Point`, `Sm2Util.Sm2KeyPair` | -（推荐 256 位常量 `P/A/B/N/GX/GY/G`, `DEFAULT_USER_ID="1234567812345678"`） | `Sm2Util.generateKeyPair()`（拒绝采样 `[1, N-2]`）, `defaultUserId()`, `isValidPrivateKey`, `isOnCurve`, `add`, `multiply`, `toFixedBytes/toBytes32`, `kdf`, `parsePrivateKey`, `parsePublicKey`（Hex/压缩/Base64/PEM/DER）, `encodePublicKeyToPem/encodePrivateKeyToPem`, `encrypt/Base64/ToDer/ToDerBase64`, `decrypt/Base64`（兼容 `C1C3C2` 65B/64B 与 ASN.1 DER，恒定时间 `C3` 校验）, `derToC1c3c2/c1c3c2ToDer`（多字节 DER 长度 >64KB）, `sign/signRaw/signBase64`, `verify/verifyBase64`（兼容 DER 与 Raw 64B）, `derSignatureToRaw/rawSignatureToDer`, `computeZa` | `Sm2UtilTest.java`, `CoreSecurityControllerTest.java` (`POST /sample/core/security/asymmetric-crypto`), `CoreSecurityScenarioServiceTest.java` |
| **RFC 5869 密钥派生** | 纯原生 `HKDF-SHA256` 与国密 `HKDF-SM3` 提取-扩展多域密钥派生 | `HkdfUtil` | -（`SHA256_HASH_LEN=32`, `SM3_HASH_LEN=32`, `MAX_EXPAND_FACTOR=255`） | `HkdfUtil.extract(salt, ikm)`, `expand(prk, info, length)`, `deriveKey(ikm, salt, info, length)`, `extractSm3`, `expandSm3`, `deriveKeySm3`（空盐自动填充 32B `0x00`，所有 `PRK`/`T(i)` 瞬态数组在 `finally` 清零） | `HkdfUtilTest.java`, `CoreSecurityControllerTest.java` (`POST /sample/core/security/kdf-and-stream`), `CoreSecurityScenarioServiceTest.java` |
| **RFC 4648 Base32 编解码** | 纯 JDK 17 原生 Base32 编码/解码（支持无填充与 TOTP 容错校验） | `Base32Util` | -（`ALPHABET="ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"`, `PADDING_CHAR='='`） | `Base32Util.encode(byte[, padding])`, `encodeWithoutPadding`, `encodeUtf8`, `encodeUtf8WithoutPadding`, `decode(str[, ignoreWhitespaceAndHyphen])`, `decodeToUtf8`, `isValid`（严格校验字母表、填充、余数长度与 RFC 4648 §3.5 非零尾位） | `Base32UtilTest.java`, `CoreSecurityControllerTest.java` (`POST /sample/core/security/base32`) |
| **数据传输与硬件校验和** | 纯原生数据传输与硬件报文校验和计算（含不关流更新重载） | `ChecksumUtil` | - | `ChecksumUtil.crc32(data)`, `crc32Hex(data)`, `crc32c(data)`, `crc32cHex(data)`, `adler32(data)`, `adler32Hex(data)`, `verifyCrc32`, `verifyCrc32c`, `verifyAdler32`, `update(Checksum, InputStream)`（不关闭调用方流） | `ChecksumUtilTest.java`, `CoreSecurityControllerTest.java`, `CoreSecurityScenarioServiceTest.java` |
| **单机流量整形与限流** | 纯无锁 CAS 纳秒级平滑令牌桶限流器 | `TokenBucketLimiter` | - | `new TokenBucketLimiter(capacity, refillRatePerSecond)`, `tryAcquire()`, `tryAcquire(permits)`, `tryAcquire(permits, timeout)`, `acquire()`, `acquire(permits)`, `getAvailableTokens()` | `TokenBucketLimiterTest.java`, `CoreResilienceScenarioServiceTest.java`, `CoreResilienceAndPipelineControllerTest.java` |
| **核心配置外置化与发号器装配** | Core 配置属性 Spring 原生校验、受管雪花发号器与上下文策略装配 | `CoreProperties`, `SnowflakeProperties`, `CacheProperties`, `ContextProperties`, `AtengCoreAutoConfiguration`, `CoreCacheInitializer`, `CoreSnowflakeInitializer`, `CoreContextPolicyInitializer`, `Snowflake` | `ateng.boot.core.snowflake.*`, `ateng.boot.core.cache.*`, `ateng.boot.core.context.allow-inbound-ignore-tenant` | `CoreProperties` 实现 Spring 原生 `Validator`（无 Hibernate Validator 依赖亦可 Fail-Fast）；`CoreSnowflakeInitializer` 原子 CAS 同步/解绑 `IdUtil`；`CoreContextPolicyInitializer` 同步/复位入站 Fail-Closed 策略；`CoreCacheInitializer` 绑定 `SpelUtil`/`LambdaUtil` 缓存 | `AtengCoreAutoConfigurationTest.java`, `SnowflakeTest.java`, `CoreSecurityControllerTest.java`, `CoreResilienceScenarioServiceTest.java` |
| **系统环境基线防卫** | 启动前置正交校准网络、Headless/Socket 超时与时区编码 | `SystemEnvironmentPostProcessor`, `SystemProperties` | `ateng.boot.core.system.enabled`, `timezone`, `timezone-guard-enabled`, `slow-bean-threshold`, `shutdown-uptime-enabled`, `temp-dir-cleanup-enabled`, `temp-dir-isolate-by-pid` | 通过 `META-INF/spring.factories` (`EnvironmentPostProcessor`) 触发三阶段正交防卫：无条件绑定 `ateng.boot.core.net.*` 至 `NetUtil`（不受 `system.enabled` 影响），激活 Headless 与底层 Socket `10000ms` 默认超时，按 `timezone-guard-enabled` 独立控制 `Asia/Shanghai` 时区与 `UTF-8` 校准 | `SystemEnvironmentPostProcessorTest.java`, `CoreSystemScenarioServiceTest.java`, `CoreSystemAndAuditControllerTest.java` |
| **零 XML 工业级日志引擎** | Spring Boot 原生格式对齐、`traceId` 关联注入与双文件滚动切片落盘 | `LoggingEnvironmentPostProcessor`, `LoggingProperties` | `ateng.boot.core.logging.enabled`, `console.enabled`（兼容保留）, `file.enabled`, `file.path`, `file.max-file-size`, `file.max-history`, `file.total-size-cap`, `file.split-error`, `file.clean-history-on-start` | 复用 Spring Boot 官方默认格式与 ANSI 配色，仅通过 `logging.pattern.correlation` 注入 MDC `traceId`（有值输出 `[<traceId>]`，无值留空）；支持正交退让与纯配置开启磁盘双文件落盘 (`${spring.application.name}-info.log` / `-error.log`，缺省 `application-info.log` / `-error.log`)、大小时间滚动切片与启动自清理 | `LoggingEnvironmentPostProcessorTest.java`, `CoreSystemScenarioServiceTest.java`, `CoreSystemAndAuditControllerTest.java` |
| **方法级慢调用主动告警** | 声明式慢方法执行耗时毫秒级监控、复合敏感参数脱敏与领域事件发布 | `@SlowAlert`, `SlowAlertAspect`, `SlowAlertEvent`, `SlowAlertProperties` | `ateng.boot.core.slow-alert.enabled`, `default-threshold`, `include-args`, `max-args-length` | `@SlowAlert(threshold = 30, includeArgs = true)` 监控耗时，超阈值输出 `[SLOW-ALERT]` WARN 并发布 `SlowAlertEvent`（含 `traceId`/异常隔离），入参复合键脱敏与 1KB 截断防爆 | `SlowAlertAspectTest.java`, `AtengCoreAutoConfigurationTest.java`, `SampleSlowAlertEventListener.java`, `CoreSystemScenarioServiceTest.java`, `CoreSystemAndAuditControllerTest.java` (`POST /sample/core/system/slow-alert`) |
| **慢 Bean 初始化耗时诊断** | Spring 容器启动期慢 Bean 耗时精准诊断定位与运行时快照回溯 | `SlowBeanDiagnosticPostProcessor`, `SlowBeanDiagnosticPostProcessor.SlowBeanInfo` | `ateng.boot.core.system.slow-bean-threshold` | 监听 Spring 容器 Bean 初始化耗时，超阈值（默认 500ms）输出 `[SLOW-BEAN]` 告警，并支持通过 `getRecordedSlowBeans()` / `getSlowBeans()` 获取不可变耗时快照 | `SlowBeanDiagnosticPostProcessorTest.java`, `CoreSystemScenarioServiceTest.java`, `CoreSystemAndAuditControllerTest.java` (`POST /sample/core/system/slow-alert`) |
| **受管临时目录与生命周期治理** | 应用专属隔离临时目录（支持 PID 隔离）、安全递归清理与关机存活时长摘要 | `FileUtil`, `AppTempDirCleanupListener`, `AppShutdownListener` | `ateng.boot.core.system.shutdown-uptime-enabled`, `temp-dir-cleanup-enabled`, `temp-dir-isolate-by-pid` | `FileUtil.getAppTempDirectory(appName)` 生成受管隔离临时目录，`cleanDirectorySafely(dir)` 递归安全清理；`AppTempDirCleanupListener` 支持按进程 PID 隔离并在关机时可控清理；`AppShutdownListener` 输出优雅关机 Uptime 摘要 | `FileUtilTest.java`, `AppTempDirCleanupListenerTest.java`, `AppShutdownListenerTest.java`, `CoreSystemScenarioServiceTest.java`, `CoreSystemAndAuditControllerTest.java` |
| **构件版本号动态解析** | 基于 `pom.properties` 与 `MANIFEST.MF` 的双级构件版本嗅探与安全回退 | `VersionUtil` | - | `VersionUtil.getVersion(anchorClass)`, `getVersion(anchorClass, groupId, artifactId)`, `getVersionOrDefault(anchorClass, defaultVersion)`, `getVersionOrDefault(anchorClass, groupId, artifactId, defaultVersion)`, `VersionUtil.UNKNOWN_VERSION`（`"unknown"`）；优先读取坐标专属 `pom.properties`（抗 Shade 覆写），缺失时回退 JAR 清单 `Implementation-Version` | `VersionUtilTest.java`, `CoreSystemAndAuditControllerTest.java` (`GET /sample/core/system/framework-version`) |
| **零依赖防注入模板渲染** | 扁平 `${var}` 占位符单趟替换、变量提取、缺失策略与五大分通道转义器 | `TemplateRenderUtil`, `ChannelEscapeMode`, `MissingVariableStrategy`, `RenderOptions` | - | `TemplateRenderUtil.render(tpl, vars[, channelMode/missingStrategy/options])`, `extractVariables(tpl)`, `escapeValue(val, channelMode/options)`（禁 `.` 反射与 `$!{}` 裸输出；覆盖 `PLAIN_TEXT`, `EMAIL_HEADER`, `HTML`, `MARKDOWN`, `SMS` 转义预设） | `TemplateRenderUtilTest.java`, `CoreDataAndTreeControllerTest.java` (`POST /sample/core/data/template-render`) |

---

## 1. 模块定位与 Maven 坐标

`ateng-boot-core` 是整个 `ateng-boot` 框架最轻量、最高内聚的核心底层基石。

- **纯原生零臃肿**：坚持 100% 依托 JDK 17 LTS 与 Spring 6 原生基础设施，严禁引入 `hutool-all`、`guava`、`commons-collections` 等重型第三方全量工具包；
- **全场景通用宿主**：无 Servlet / Web 容器强依赖，独立自洽，可平滑运行于 Spring Boot 单体应用、分布式微服务网关、CLI 终端工具、纯批处理流水线与后台守护任务；
- **底座原语收敛**：跨中间件解耦的统一传输契约、业务状态码号段治理、因果异常双模堆栈、四维异步上下文传播、数据安全脱敏与雪花发号引擎，强制收敛于本模块，并作为统一标准规范向下游所有组件（`web`, `mybatis-plus`, `redis`, `satoken`, `excel`, `storage` 等）单向赋能。

### Maven 坐标

**方式一：配合 `ateng-boot-bom` 统一版本管理（推荐，无需显式指定 `<version>`）**

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-core</artifactId>
</dependency>
```

**方式二：独立显式版本号引入（未导入 BOM 时使用）**

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-core</artifactId>
    <version>1.2.2</version>
</dependency>
```

---

## 2. 核心架构与设计不变量

### 分层架构全景

```mermaid
flowchart TD
    subgraph Client["接入与传输边界"]
        direction LR
        REST["REST API / HTTP 请求"]
        RPC["微服务 RPC / 消息队列"]
    end

    subgraph CoreContract["传输契约与分层防卫"]
        direction TB
        R["强类型统一响应契约<br/>Result&lt;T&gt;"]
        PQ["通用防越界分页契约<br/>PageQuery / PageResult&lt;T&gt; / SortItem"]
        VL["批量防漏检与分组校验<br/>ValidList&lt;E&gt; / ValidationGroups / ValidatorUtil"]
        BE["强类型字典枚举体系<br/>IBaseEnum&lt;T&gt; / OptionItem&lt;T&gt; / @InEnum"]
    end

    subgraph CoreDefense["因果异常与断言治理"]
        direction TB
        BA["前置语义化断言<br/>BusinessAssert"]
        EX["双模堆栈业务异常<br/>BusinessException / IdempotentException"]
        RC["千位错误码号段治理<br/>IResultCode / CommonResultCode / ResultCodeSegment"]
    end

    subgraph CorePlatform["上下文透传与并发基座"]
        direction TB
        CTX["多维隔离上下文<br/>UserContextHolder / TenantContextHolder"]
        ASYNC["受管多业务线程池与四维透传<br/>AsyncContext / ContextCopyingTaskDecorator / AsyncUtil"]
        TX["事务生命周期同步门面<br/>TransactionUtil / TransactionCompletionStatus"]
    end

    subgraph CoreAlgorithms["原生算法与数据安全防护"]
        direction TB
        ID["2026雪花发号与短码<br/>Snowflake / IdUtil"]
        SEC["数据脱敏与纯原生密码学<br/>DesensitizeUtil / CryptoUtil / DigestUtil / HmacUtil / PasswordUtil / RsaUtil / Sm2Util / HkdfUtil"]
        DATA["高性能数据结构与工具集<br/>JsonUtil / TreeUtil / CollectionUtil / BatchSliceUtil / FileUtil / NetUtil"]
    end

    subgraph CoreBaseline["系统环境基线与运行时诊断"]
        direction TB
        SYS["时区/字符集/网络防挂死<br/>SystemEnvironmentPostProcessor"]
        LOG["零 XML 原生日志与滚动切片<br/>LoggingEnvironmentPostProcessor"]
        SLOW["慢调用/慢 Bean 耗时诊断<br/>@SlowAlert / SlowBeanDiagnosticPostProcessor"]
    end

    subgraph Downstream["下游 Starter 全景支撑"]
        direction LR
        WEB["ateng-boot-web"]
        MP["ateng-boot-mybatis-plus"]
        RDS["ateng-boot-redis"]
        SA["ateng-boot-satoken"]
        XLS["ateng-boot-excel"]
        OSS["ateng-boot-storage"]
    end

    Client --> CoreContract
    CoreContract --> CoreDefense
    CoreDefense --> CorePlatform
    CorePlatform --> CoreAlgorithms
    CoreAlgorithms --> CoreBaseline
    CoreBaseline -.-> Downstream
```

### 四大核心设计不变量 (Core Invariants)

1. **零臃肿与底座优先 (Zero-Bloat & Core-First Invariant)**：
   - 坚持纯原生标准库与 Spring 6 核心能力优先，坚决杜绝引入第三方全量工具包；
   - 跨中间件解耦的通用原语（上下文、脱敏掩码、重试退避、批量切片、网络嗅探等）强制收敛于 `ateng-boot-core`，坚决杜绝在下游子模块重复造轮子。
2. **数据安全与“内存真明文”不变量 (In-Memory Plaintext Invariant)**：
   - 业务层与实体对象在 JVM 堆内存中始终保持 100% 原始真实明文，严禁在业务逻辑中直接对实体属性打掩码星号；
   - 脱敏展示收敛于视图展示层序列化（`SensitiveJsonSerializer`）或数据流式导出层，彻底杜绝打星号脏数据写回持久层破坏原始业务资产（[ADR-0012](../docs/adr/0012-lifecycle-separated-data-security.md)）。
3. **因果异常双模堆栈治理 (Stack Trace Duality Invariant)**：
   - **轻量无堆栈模式（纯业务校验）**：当单纯传递状态码或提示信息时（`cause == null`），`BusinessException` 重写 `fillInStackTrace() { return this; }` 抹除堆栈抓取，赋予微秒级轻量前置断言极速吞吐；
   - **全真因果链路保留模式（系统/驱动转译）**：当传入底层根因异常（`cause != null`）或显式声明时，100% 自动采集并保留当前调用栈与原始 cause 因果链，排障精确定位根因；
   - 严格遵循“要么就地降级补偿，要么转换为业务异常向外抛出”，杜绝 Log-and-Throw 双重污染。
4. **全链路追踪与四维上下文透传 (Tracing & 4D Context Propagation Invariant)**：
   - 所有进入系统的请求统一在 Web 边界注入无锁 `fastSimpleUUID` 生成的 `traceId`；
   - 异步任务与受管线程池通过 `ContextCopyingTaskDecorator` 与 `AsyncContext` 实现 $\langle\text{MDC traceId}, \text{User}, \text{TenantId}, \text{IgnoreTenant}\rangle$ 四维上下文快照的全链路自动透传，并在任务执行完毕后在 `finally` 块严格确定性清理现场，杜绝跨线程脏读。

---

## 3. 传输契约、因果异常与分层校验体系

### 3.1 统一 API 响应契约 (`Result<T>`)

#### 业务场景与痛点
传统 Spring Boot 项目常使用 `@ResponseBodyAdvice` 进行响应全局自动包装。这种方式存在严重隐患：破坏 Swagger/OpenAPI 文档契约推断、String 类型序列化 ClassCast 异常、二进制文件流下载损坏，以及微服务 Feign 调用反序列化复杂化。`ateng-boot` 坚守**显式响应契约**，Controller 统一显式声明强类型 `Result<T>` 返回。

#### 核心代码范式
代码锚定样例：[`CoreContractController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreContractController.java)

```java
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.sample.core.vo.OrderCheckVO;

// 1. 成功响应（携带强类型数据载荷）
OrderCheckVO vo = OrderCheckVO.builder()
        .orderNo("ORD-20261107-001")
        .checkStatus("CHECKED_PASSED")
        .amount(new BigDecimal("199.00"))
        .lightweightStackLength(0)
        .causalStackLength(0)
        .resultCodeSegment("SYSTEM_CORE")
        .build();
Result<OrderCheckVO> successResult = Result.success(vo);

// 2. 成功响应（无载荷）
Result<Void> emptyResult = Result.success();

// 3. 失败响应（标准状态码）
Result<OrderCheckVO> failResult = Result.fail(CommonResultCode.BAD_REQUEST);

// 4. 失败响应（自定义状态码与提示信息）
Result<Void> customFail = Result.fail(1001, "用户账户已被禁用");

// 5. 链式安全取值（成功取值，失败抛出 BusinessException）
OrderCheckVO checked = successResult.getOrThrow();

// 6. 函数式映射（成功转换载荷，失败透传状态码与 traceId）
Result<String> orderNoResult = successResult.map(OrderCheckVO::getOrderNo);

// 7. 函数式观察与消费（peek 观察成功，ifFail 捕获失败）
successResult.peek(v -> log.info("订单校验通过: {}", v.getOrderNo()))
             .ifFail(err -> log.error("校验失败: [{}] {}", err.getCode(), err.getMsg()));

// 8. 安全兜底获取（orElseGet / orElseThrow）
OrderCheckVO safeVO = failResult.orElseGet(() -> OrderCheckVO.builder()
        .orderNo("ORD-20261107-001")
        .checkStatus("DEGRADED")
        .amount(BigDecimal.ZERO)
        .lightweightStackLength(0)
        .causalStackLength(0)
        .resultCodeSegment("SYSTEM_CORE")
        .build());
```

#### 预期响应 JSON 契约
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "orderNo": "ORD-20261107-001",
    "checkStatus": "CHECKED_PASSED",
    "amount": 199.00,
    "lightweightStackLength": 0,
    "causalStackLength": 0,
    "resultCodeSegment": "SYSTEM_CORE"
  },
  "timestamp": 1794052800000,
  "success": true,
  "traceId": "91a0c841bb2f4e3c9c64be630c71049c"
}
```

---

### 3.2 通用分页传输契约 (`PageQuery` & `PageResult<T>`)

#### 业务场景与痛点
**传输层与持久层绝对解耦（Zero-Entity-Leakage）**：严禁将持久层 ORM 实体（Entity）或 MyBatis-Plus 专有的 `Page<T>` 泄露至 Web 外部。分页查询统一使用专用 `PageQuery` 接收请求，出参统一返回强类型 `PageResult<VO>`。
在非 Web 消费、RPC 调用或外部恶意传参场景下，页码可能传入 0 或负数，单页容量可能传入过大数值引发深分页或 OOM，计算偏移量 `(current - 1) * size` 时可能发生 `Long` 算术溢出。`PageQuery` 提供了编程式安全纠偏、只读安全读取与防溢出偏移量计算。

#### 核心代码范式
代码锚定样例：[`CoreContractController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreContractController.java)、[`CoreResilienceScenarioService.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/service/CoreResilienceScenarioService.java)

```java
import io.github.atengk.boot.core.model.PageQuery;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.core.vo.OrderSummaryVO;
import io.github.atengk.boot.sample.core.vo.PageNormalizeVO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/sample/core/contract")
public class CoreContractController {

    // 1. 标准分页查询与解耦输出
    @GetMapping("/orders/page")
    public Result<PageResult<OrderSummaryVO>> queryOrdersPage(PageQuery pageQuery) {
        // 使用 safeCurrent() 与 safeSize() 读取安全清洗后的分页参数（current <= 0 兜底为 1，size <= 0 兜底为 10，size > 1000 截断为 1000）
        long current = pageQuery.safeCurrent();
        long size = pageQuery.safeSize();
        long offset = pageQuery.offset(); // 计算安全偏移量 (safeCurrent - 1) * safeSize，带防乘法溢出保护

        // 模拟 Service 层持久化查询并流式解耦转换为纯净 VO
        List<OrderSummaryVO> list = List.of(
                OrderSummaryVO.builder()
                        .orderNo("ORD-20261107-001")
                        .productName("云原生开发套件")
                        .amount(new BigDecimal("199.00"))
                        .statusDesc("已支付")
                        .orderTime(LocalDateTime.of(2026, 11, 7, 10, 0))
                        .build(),
                OrderSummaryVO.builder()
                        .orderNo("ORD-20261107-002")
                        .productName("分布式架构指南")
                        .amount(new BigDecimal("388.50"))
                        .statusDesc("已发货")
                        .orderTime(LocalDateTime.of(2026, 11, 7, 11, 30))
                        .build()
        );
        long total = 100L;

        // 构建通用分页出参模型（PageResult 自带 hasPrevious/hasNext/getPages 计算）
        PageResult<OrderSummaryVO> pageResult = PageResult.of(list, total, current, size);
        return Result.success(pageResult);
    }

    // 2. 编程式安全分页纠偏与防溢出偏移量计算
    @GetMapping("/page-normalize")
    public Result<PageNormalizeVO> normalizePage(
            @RequestParam(required = false, defaultValue = "0") long current,
            @RequestParam(required = false, defaultValue = "-5") long size) {
        PageQuery query = new PageQuery(current, size);
        long rawCurrent = query.getCurrent();
        long rawSize = query.getSize();
        long safeCurrent = query.safeCurrent();
        long safeSize = query.safeSize();
        long offset = query.offset();
        query.normalize(); // 原位清洗自身属性

        PageNormalizeVO vo = PageNormalizeVO.builder()
                .rawCurrent(rawCurrent)
                .rawSize(rawSize)
                .safeCurrent(safeCurrent)
                .safeSize(safeSize)
                .offset(offset)
                .normalizedCurrent(query.getCurrent())
                .normalizedSize(query.getSize())
                .build();

        return Result.success(vo);
    }
}
```

#### 预期响应 JSON 契约 (`/page-normalize?current=0&size=-5`)
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "rawCurrent": "0",
    "rawSize": "-5",
    "safeCurrent": "1",
    "safeSize": "10",
    "offset": "0",
    "normalizedCurrent": "1",
    "normalizedSize": "10"
  },
  "timestamp": 1794052800000,
  "success": true,
  "traceId": "91a0c841bb2f4e3c9c64be630c71049c"
}
```

#### 多字段排序 (`SortItem`) 契约传参
`PageQuery` 挂载 `List<SortItem> sorts`，支持强类型安全排序：
```http
GET /sample/core/contract/orders/page?current=1&size=10&sorts[0].property=orderTime&sorts[0].direction=DESC
```

#### 核心机制与防溢出边界
- **只读安全读取 (`safeCurrent()` / `safeSize()`)**：不改变 `PageQuery` 对象内部属性，纯计算返回清洗值；
- **原位纠偏标准清洗 (`normalize()`)**：直接将 `current` 与 `size` 纠偏并赋值回对象字段，适用于进入 Service 前的数据清洗；
- **防乘法溢出计算 (`offset()`)**：底层基于 `Math.multiplyExact((safeCurrent() - 1), safeSize())` 计算，若入参极其庞大导致乘法溢出，主动捕获 `ArithmeticException` 并截断保底返回 `Long.MAX_VALUE`，彻底防止负数偏移量穿透持久层引发崩溃。

---

### 3.3 统一业务异常体系与语义化断言 (`BusinessException` & `BusinessAssert`)

#### 业务场景与痛点
1. 传统业务开发充斥着脆弱的 `if (...) throw new RuntimeException(...)`，缺乏统一状态码与多端对接标准；
2. 异常捕获要么无脑抓栈导致校验性能暴跌，要么抹除堆栈导致底层驱动通信异常的因果链丢失，排障如同盲盒。

#### 核心代码范式
代码锚定样例：[`CoreResilienceScenarioService.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/service/CoreResilienceScenarioService.java)

```java
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.exception.IdempotentException;
import io.github.atengk.boot.core.util.BusinessAssert;
import io.github.atengk.boot.sample.core.dto.OrderCheckRequest;

public class OrderCheckoutService {

    public void checkout(OrderCheckRequest request) {
        // 1. 第二道防线：Service 层业务状态语义化断言（不通过时抛出轻量级无堆栈 BusinessException）
        BusinessAssert.notNull(request, "订单校验请求参数不能为空");
        BusinessAssert.hasText(request.getOrderNo(), "订单编号不能为空");
        BusinessAssert.notNull(request.getAmount(), "订单金额不能为空");
        BusinessAssert.gt(request.getAmount(), BigDecimal.ZERO, "订单金额必须大于0");

        // 2. 幂等拦截专用异常（自动继承 BusinessException，赋予专属语义与错误码）
        if (isProcessing(request.getOrderNo())) {
            throw new IdempotentException("当前订单正在处理中，请勿重复提交");
        }

        // 3. 驱动与底层通信异常转译（必须保留原始 cause 因果链，自动开启完整调用栈追踪）
        if (Boolean.TRUE.equals(request.getSimulateDriverFailure())) {
            throw new BusinessException(
                    CommonResultCode.INTERNAL_SERVER_ERROR,
                    "外部支付网关通信超时",
                    new java.io.IOException("Socket read timeout")
            );
        }

        // 4. 跨进程 RPC/Feign 异常还原与远端 traceId 透传（1:1 提取自 CoreResilienceScenarioService#unpackRemoteFailureWithTraceId）
        Result<Void> remoteResult = Result.<Void>fail(4001, "下游库存扣减服务异常: " + request.getOrderNo())
                .traceId("rpc-inventory-trace-001");
        try {
            remoteResult.getOrThrow();
        } catch (BusinessException ex) {
            log.info("跨进程异常解包透传 traceId: code={}, msg={}, traceId={}",
                    ex.getCode(), ex.getMsg(), ex.getTraceId());
        }
    }
}
```

---

### 3.4 标准状态码与号段治理规约 (`IResultCode`, `ResultCodeSegment`, `ResultCodeUtil`)

#### 业务场景与痛点
在微服务与多团队协作中，状态码定义极易混乱冲突（例如不同的开发团队分别定义了相同的错误码 1001，但含义完全不同）。`ateng-boot-core` 提供标准化千位号段治理规约，实现全局状态码唯一性防重校验与号段语义隔离。

#### 千位号段规约设计
| 号段区间 | 归属领域 (`ResultCodeSegment`) | 说明 |
| :--- | :--- | :--- |
| `200` | `CommonResultCode.SUCCESS` | 成功固定状态码 |
| `400` ~ `500` | `CommonResultCode.*` | HTTP 标准错误码基线 (`BAD_REQUEST`, `UNAUTHORIZED`, `INTERNAL_SERVER_ERROR` 等) |
| `1000` ~ `1999` | `SYSTEM_CORE` | 系统与核心底座 |
| `2000` ~ `2999` | `AUTH_SECURITY` | 认证鉴权与安全凭据 |
| `3000` ~ `3999` | `STORAGE_FILE` | 对象存储与文件传输 |
| `4000` ~ `4999` | `NETWORK_RPC` | 网络通信与消息投递 |
| `5000` ~ `5999` | `PERSISTENCE_TX` | 数据持久化与分布式事务 |
| `6000` ~ `9999` | `BUSINESS_RESERVED` | 业务系统与垂直领域扩展预留 |

#### 核心代码范式
代码锚定样例：[`ResultCodeUtilTest.java`](./src/test/java/io/github/atengk/boot/core/code/ResultCodeUtilTest.java)、[`CoreContractController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreContractController.java)

```java
import io.github.atengk.boot.core.code.IResultCode;
import io.github.atengk.boot.core.code.ResultCodeSegment;
import io.github.atengk.boot.core.code.ResultCodeUtil;

// 1. 定义业务线错误码枚举（实现 IResultCode）
public enum SampleBusinessResultCode implements IResultCode {
    USER_NOT_FOUND(1001, "目标用户不存在"),
    ORDER_EXPIRED(1002, "订单已过支付有效期");

    private final int code;
    private final String msg;

    SampleBusinessResultCode(int code, String msg) {
        this.code = code;
        this.msg = msg;
    }
    @Override public int getCode() { return code; }
    @Override public String getMsg() { return msg; }
}

// 2. 状态码号段解析与双重载断言防卫（同时支持裸整型 code 与 IResultCode 枚举）
ResultCodeSegment segment = ResultCodeUtil.getSegment(SampleBusinessResultCode.USER_NOT_FOUND.getCode()); // SYSTEM_CORE
ResultCodeUtil.assertInSegment(1001, ResultCodeSegment.SYSTEM_CORE);
ResultCodeUtil.assertInSegment(SampleBusinessResultCode.USER_NOT_FOUND, ResultCodeSegment.SYSTEM_CORE);

// 3. 启动期状态码唯一性防重校验（防止不同枚举类定义重复冲突码）
ResultCodeUtil.assertUnique(SampleBusinessResultCode.values());
```

---

### 3.5 分层双防校验体系与批量防漏检 (`ValidList<E>`, `ValidationGroups`, `ValidatorUtil`)

#### 业务场景与痛点
- **第一道防线（传输边界 / Controller）**：负责无状态语法格式校验与 Fail-Fast。Spring MVC 存在一个著名的深坑：当 Controller 直接声明 `@RequestBody @Valid List<DTO> list` 时，Spring 会**静默跳过对列表中每个元素的 JSR-303 格式校验**，导致非法数据堂而皇之穿透至业务层；
- **第二道防线（业务边界 / Service）**：负责业务语义、上下文逻辑与状态不变量校验。通过 `BusinessAssert` 语义化断言；在非 Web 消费场景（如 MQ、批处理）通过 `ValidatorUtil.validate(obj)` 进行编程式主动防御。

#### 核心代码范式
代码锚定样例：[`CoreContractController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreContractController.java)、[`CustomerOnboardingRequest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/dto/CustomerOnboardingRequest.java)

```java
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.ValidatorUtil;
import io.github.atengk.boot.core.validation.ValidList;
import io.github.atengk.boot.core.validation.ValidationGroups;
import io.github.atengk.boot.sample.core.dto.CustomerOnboardingRequest;
import jakarta.validation.Valid;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/sample/core/contract")
@Validated
public class CoreContractController {

    // 1. Controller 第一道防线：使用 ValidList<E> 彻底解决 Spring 默认直接接收 List<T> 时的漏检漏洞
    @PostMapping("/users/batch-validate")
    public Result<Integer> batchValidateCustomers(
            @RequestBody @Valid ValidList<CustomerOnboardingRequest> customerList) {

        // 2. 非 Web 边界或二次手动编程式防卫（ValidatorUtil 快速失败 + 格式工具校验）
        for (CustomerOnboardingRequest req : customerList) {
            ValidatorUtil.validate(req, ValidationGroups.Create.class);
            ValidatorUtil.validateProperty(req, "phone");
            boolean mobileValid = ValidatorUtil.isMobile(req.getPhone());
            boolean idCardValid = req.getIdCard() == null || ValidatorUtil.isIdCard(req.getIdCard());
            boolean creditValid = req.getSocialCreditCode() == null || ValidatorUtil.isSocialCreditCode(req.getSocialCreditCode());
        }

        return Result.success(customerList.size());
    }
}
```

#### DTO 校验模型定义与常用格式断言 (`ValidatorUtil`)
```java
import io.github.atengk.boot.core.annotation.InEnum;
import io.github.atengk.boot.core.util.ValidatorUtil;
import io.github.atengk.boot.core.validation.ValidationGroups;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class CustomerOnboardingRequest {
    @NotBlank(message = "客户姓名不能为空", groups = {ValidationGroups.Create.class, ValidationGroups.Update.class})
    private String name;

    @NotBlank(message = "联系手机不能为空", groups = {ValidationGroups.Create.class, ValidationGroups.Update.class})
    private String phone;

    private String idCard;
    private String socialCreditCode;

    @NotNull(message = "初始业务状态编码不能为空")
    @InEnum(value = OrderStatusEnum.class, message = "初始业务状态编码不合法")
    private Integer statusCode;
}

// 纯原生常用数据格式编程式布尔校验（手机号 / 固话 / 18位身份证模11 / 邮箱 / IP / 车牌 / 统一社会信用代码）
boolean v1 = ValidatorUtil.isMobile("13812345678");
boolean v2 = ValidatorUtil.isPhone("010-88889999");
boolean v3 = ValidatorUtil.isIdCard("11010519491231002X");
boolean v4 = ValidatorUtil.isEmail("admin@company.com");
boolean v5 = ValidatorUtil.isIpv4("192.168.1.1") && ValidatorUtil.isIp("::1");
boolean v6 = ValidatorUtil.isCarLicense("粤B12345D");
boolean v7 = ValidatorUtil.isSocialCreditCode("91350100M000100Y43");

// Controller 分组校验：按 ValidationGroups.Create / Update 隔离新增与更新约束
// 代码锚定：POST /sample/core/contract/customers/create（customerId 须为空）
//          POST /sample/core/contract/customers/update（customerId 必填）
@PostMapping("/customers/create")
public Result<String> createCustomerGrouped(
        @RequestBody @Validated({ValidationGroups.Create.class, Default.class}) GroupedCustomerRequest request) {
    return Result.success("CREATED:" + request.getCustomerName());
}
```

---

### 3.6 强类型通用字典枚举体系 (`IBaseEnum<T>`, `OptionItem<T>`, `@EnumAlias`, `EnumUtil`, `@InEnum`)

#### 业务场景与痛点
传统枚举类在跨系统交互时常常遇到三大痛点：
1. 缺乏标准公共接口，每个模块自行定义 `code` 或 `value`，前端下拉选单组件需要编写各种适配器转换；
2. 数据入参格式校验困难，常常接收到非法枚举值穿透至数据库；
3. 需要按业务模块别名全局扫描枚举字典并对外动态暴露。

#### 核心代码范式
代码锚定样例：[`OrderStatusEnum.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/enums/OrderStatusEnum.java)、[`CoreContractController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreContractController.java)

```java
import io.github.atengk.boot.core.annotation.EnumAlias;
import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.model.OptionItem;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.EnumUtil;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.Optional;

// 1. 实现 IBaseEnum<T> 并声明别名注解 @EnumAlias（支持重写 getDisabled / getExtra）
@EnumAlias("orderStatus")
public enum OrderStatusEnum implements IBaseEnum<Integer> {
    PENDING_PAYMENT(1, "待支付"),
    PAID(2, "已支付"),
    SHIPPED(3, "已发货"),
    COMPLETED(4, "已完成"),
    CANCELLED(5, "已取消") {
        @Override
        public Boolean getDisabled() { return true; }

        @Override
        public Map<String, Object> getExtra() { return Map.of("badge", "danger"); }
    };

    private final Integer code;
    private final String label;

    OrderStatusEnum(Integer code, String label) {
        this.code = code;
        this.label = label;
    }

    @Override
    public Integer getCode() { return code; }

    @Override
    public String getLabel() { return label; }
}

// 2. 统一字典选项接口：输出前端标准 OptionItem 四字段下拉选单
@RestController
@RequestMapping("/sample/core/contract")
public class CoreContractController {
    @GetMapping("/enums/options")
    public Result<List<OptionItem<Integer>>> getOrderStatusOptions() {
        List<OptionItem<Integer>> options = EnumUtil.toOptions(OrderStatusEnum.class);
        return Result.success(options);
    }
}
```

#### 枚举高速解析门面 (`EnumUtil`)
```java
// 1. 根据 code 逆向安全查找枚举实例（O(1) 内存并发缓存，支持数字/字符串双向兼容）
Optional<OrderStatusEnum> statusOpt = EnumUtil.fromCode(OrderStatusEnum.class, 2); // Optional.of(PAID)
OrderStatusEnum required = EnumUtil.getByCodeOrThrow(OrderStatusEnum.class, 99); // 抛出 BusinessException (BAD_REQUEST)

// 2. 判断枚举码合法性
boolean valid = EnumUtil.isValidCode(OrderStatusEnum.class, 2); // true

// 3. 提取展示标签（支持缺省默认文案）
String label = EnumUtil.getLabelByCode(OrderStatusEnum.class, 3, "未知状态"); // "已发货"
```

---

## 4. 标识发号、数据脱敏与密码学防护网

### 4.1 纯原生分布式雪花发号器 (`Snowflake`)、ID 门面 (`IdUtil`) 与 Base62 短码

#### 业务场景与痛点
1. **分布式趋势有序发号**：大型分布式与高并发微服务需要趋势递增、紧凑不重复的 64 位全局主键，彻底消除数据库自增 ID 的单点瓶颈与分库分表冲突；
2. **时钟回拨隐患防护**：NTP 网络时钟同步或闰秒可能导致服务器系统时钟倒退，无保护的发号算法会直接生成重复 ID 引发重大灾难；
3. **前端精度截断与短链存储**：JavaScript 只能精确表示 53 位整数（超过 $2^{53}-1$ 将发生精度截断导致后几位全变 0）；传统 18~19 位雪花 ID 作为推广短链接或代号时体积冗长。

#### 专属 YAML 配置块
```yaml
ateng:
  boot:
    core:
      snowflake:
        enabled: true                 # 是否开启受管 Snowflake Bean 自动装配，默认 true
        worker-id: 1                  # 工作节点编号 (0~31)，未显式配置时自适应网卡/IP哈希推导
        datacenter-id: 1              # 数据中心编号 (0~31)，未显式配置时自适应推导
        epoch: 1767225600000          # 2026 自定义纪元起始时间戳 (2026-01-01 00:00:00 UTC)
        clock-backoff-tolerance: 5ms   # 时钟回拨最大容忍等待时长，默认 5ms (超出则熔断转译为 BusinessException)
```

#### 核心代码范式
代码锚定样例：[`CoreSecurityController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreSecurityController.java)、[`CoreSecurityScenarioService.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/service/CoreSecurityScenarioService.java)

```java
import io.github.atengk.boot.core.id.Snowflake;
import io.github.atengk.boot.core.id.SnowflakeIdInfo;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.sample.core.vo.IdGenerateVO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/sample/core/security")
public class CoreSecurityController {

    @Autowired
    private Snowflake snowflake;

    @GetMapping({"/ids/generate", "/distributed-id"})
    public Result<IdGenerateVO> generateDistributedId() {
        // 1. 生成 64 位全局唯一递增雪花 Long ID
        long id = snowflake.nextId(); // 如 104485532445560832L

        // 2. 生成雪花 ID 字符串（前端防 JS 精度截断）
        String idStr = String.valueOf(id);

        // 3. 纯原生零依赖 Base62 双向紧凑短码（18~19 位十进制 ID 压缩为 10~11 位紧凑短码）
        String base62 = IdUtil.toBase62(id); // 如 "7zWk0S0l8K"
        long restoredId = IdUtil.fromBase62(base62); // 100% 无损还原原始长整型 ID

        // 4. 雪花 ID 逆向反解结构化不可变元数据 (SnowflakeIdInfo)
        SnowflakeIdInfo info = IdUtil.parseSnowflake(id);

        // 5. 高性能无锁 UUID、RFC 9562 时间序 UUIDv7、URL 安全 NanoId 与密码学随机令牌
        String simpleUuid = IdUtil.fastSimpleUUID(); // 32 位无横线 UUIDv4
        String uuid = IdUtil.fastUUID();             // 36 位标准 UUIDv4
        String uuidV7 = IdUtil.uuidV7();             // 36 位 RFC 9562 单调递增时间序 UUIDv7（B+ 树友好）
        String simpleUuidV7 = IdUtil.simpleUuidV7(); // 32 位无横线 UUIDv7
        String nanoId = IdUtil.nanoId();             // 21 位高性能 NanoId（非安全场景）
        String secureNanoId = IdUtil.secureNanoId(); // 21 位 SecureRandom 密码学安全 NanoId（面向邀请码/令牌）
        String secureToken = RandomUtil.secureTokenBase64Url(24); // 24 字节无填充 Base64URL 高熵令牌

        IdGenerateVO vo = IdGenerateVO.builder()
                .id(id).idStr(idStr).base62(base62).restoredId(restoredId)
                .datacenterId(info.datacenterId()).workerId(info.workerId())
                .sequence(info.sequence()).timestamp(info.timestamp()).dateTime(info.dateTime())
                .simpleUuid(simpleUuid).uuid(uuid).uuidV7(uuidV7).simpleUuidV7(simpleUuidV7)
                .nanoId(nanoId).secureNanoId(secureNanoId).secureToken(secureToken).build();

        return Result.success(vo);
    }
}
```

#### 核心机制与生产边界
- **2026 自定义纪元**：起始基准为 `1767225600000L`，生成的 ID 更紧凑低位，提供长达 69 年的超长生命周期；
- **时钟回拨容错与受管熔断**：时钟回拨 $\le 5\text{ms}$（可配置 `clock-backoff-tolerance`）时，发号器执行无锁自旋等待追平时钟；若时钟回拨超出容忍上限，发号器立即执行**受管快速熔断**，抛出带清晰错误码的 `BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR)`，绝对杜绝发重复号；
- **四级自适应节点推导与容器桥接**：按序探测 `CoreProperties` 配置属性 -> JVM 系统属性 -> 本地环境变量 -> 网卡 MAC/IP 哈希 -> 安全随机数兜底，零配置开箱即用；支持通过 `IdUtil.setSnowflake(snowflake)` 将 Spring 容器受管 `Snowflake` Bean 桥接至静态门面，并在测试隔离或容器销毁时通过 `IdUtil.resetSnowflake()` 恢复默认实例。

#### 预期响应 JSON 契约
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "id": "104485532445560832",
    "idStr": "104485532445560832",
    "base62": "7zWk0S0l8K",
    "restoredId": "104485532445560832",
    "datacenterId": 1,
    "workerId": 1,
    "sequence": 0,
    "timestamp": 1794052800000,
    "dateTime": "2026-11-07T20:45:00",
    "simpleUuid": "4a6df7a0bc1249b8918231012ab987de",
    "uuid": "4a6df7a0-bc12-49b8-9182-31012ab987de",
    "uuidV7": "0194f0ab-7c12-7a80-8c1b-3f5c8e12a901",
    "simpleUuidV7": "0194f0ab7c127a808c1b3f5c8e12a901",
    "nanoId": "V1StGXR8_Z5jdHi6B-myT",
    "secureNanoId": "a9K2mP7xQ4_vR8nL1-wYz",
    "secureToken": "N2x5U2VjdXJlVG9rZW5CYXNlNjRVcmw1"
  },
  "timestamp": 1794052800000,
  "success": true,
  "traceId": "a1b2c3d4e5f647890abcdef123456789"
}
```

---

### 4.2 全场景敏感数据脱敏体系 (`DesensitizeUtil`, `@FieldSensitive`, `SensitiveJsonSerializer`) 与“内存真明文”防卫

#### 业务场景与“内存真明文”核心不变量
- **业务痛点**：全链路数据隐私合规监管（个保法、GDPR、等保2.0）；若直接在业务层或持久层对象属性打掩码星号（如把手机号改为 `138****5678`），一旦对象被后续业务逻辑流转或触发 MyBatis-Plus 的 `updateById`，将导致打星号的掩码脏数据永久写回数据库，造成不可逆的灾难性业务资产破坏；
- **内存真明文不变量 (In-Memory Plaintext Invariant)**：
  - **业务层与持久层**：在 JVM 堆内存中 100% 始终保持原始未脱敏真实明文；
  - **脱敏边界隔离**：脱敏仅在传输层（Controller HTTP 响应出界时通过 Jackson 注解驱动的 `SensitiveJsonSerializer` 自动掩码）或数据导出层生效；
  - **安全深克隆保障**：`JsonUtil.deepClone(obj)` 采用内存明文深克隆，杜绝任何中间状态掩码污染。

#### 15 大类敏感规则速查矩阵
| 敏感类型 (`SensitiveType`) | 掩码规则与示例 |
| :--- | :--- |
| `CHINESE_NAME` | 中文姓名：两字隐藏后一位（张\*），三字及以上仅保留首尾字符（诸\*\*明） |
| `MOBILE_PHONE` | 11 位手机号码：保留前 3 后 4，中间 4 位掩码（138\*\*\*\*5678） |
| `FIXED_PHONE` | 固定电话：保留区号与后 2 位，中间掩码（010-\*\*\*\*\*\*78） |
| `ID_CARD` | 18 位居民身份证号：保留前 6 后 4，中间 8 位掩码（110101\*\*\*\*\*\*\*\*2345） |
| `EMAIL` | 电子邮箱：保留前缀首尾字符与域名后缀（a\*\*\*\*k@example.com） |
| `BANK_CARD` | 银行卡号：保留前 6 后 4，中间掩码（622202\*\*\*\*\*\*\*\*\*4012） |
| `PASSWORD` | 密码凭据：无论原长一律输出 6 位星号（\*\*\*\*\*\*） |
| `ADDRESS` | 国内地址：保留前 6 位省市区，详细门牌全部掩码（北京市海淀区\*\*\*\*\*\*\*\*\*） |
| `CAR_LICENSE` | 车牌号：普通燃油 7 位（京A\*\*\*88）与新能源 8 位绿牌（粤B\*\*\*\*5D）自适应掩码 |
| `IPV4` | IPv4 地址：仅掩码末位段（192.168.1.\*） |
| `IPV6` | IPv6 地址：掩码中间段（2001:\*\*\*\*:7334） |
| `UNIFIED_CREDIT_CODE` | 统一社会信用代码：18 位法人证照保留前 2 后 4，中间 12 位掩码（91\*\*\*\*\*\*\*\*\*\*\*\*000X） |
| `SECRET_KEY` | 开发者密钥 / Token：保留前 4 后 4，中间等长掩码（sk-p\*\*\*\*\*\*\*\*\*\*\*\*\*\*\*\*cdef） |
| `PASSPORT` | 护照号码：保留前 2 后 3，中间等长掩码（G1\*\*\*\*678） |
| `KEEP_HEAD_TAIL` / `CUSTOM` | 首尾保留（`keepHead`, `keepTail`, `maskChar`）或自定义区间（`startInclude`, `endExclude`） |

#### 核心代码范式
代码锚定样例：[`CustomerPrivacyVO.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/vo/CustomerPrivacyVO.java)、[`CoreSecurityController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreSecurityController.java)

```java
import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.enums.SensitiveType;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.core.vo.CustomerPrivacyVO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

// 1. 视图层 VO 声明脱敏注解（严禁直接标注在数据库 Entity 实体上）
public class CustomerPrivacyVO {
    private Long customerId;

    @FieldSensitive(SensitiveType.CHINESE_NAME)
    private String realName;

    @FieldSensitive(SensitiveType.MOBILE_PHONE)
    private String phone;

    @FieldSensitive(SensitiveType.ID_CARD)
    private String idCard;

    @FieldSensitive(SensitiveType.EMAIL)
    private String email;

    @FieldSensitive(SensitiveType.BANK_CARD)
    private String bankCard;

    @FieldSensitive(SensitiveType.PASSWORD)
    private String password;

    @FieldSensitive(SensitiveType.ADDRESS)
    private String address;

    @FieldSensitive(SensitiveType.CAR_LICENSE)
    private String carLicense;

    @FieldSensitive(SensitiveType.IPV4)
    private String clientIpv4;

    @FieldSensitive(SensitiveType.UNIFIED_CREDIT_CODE)
    private String creditCode;

    @FieldSensitive(SensitiveType.SECRET_KEY)
    private String secretKey;

    @FieldSensitive(value = SensitiveType.KEEP_HEAD_TAIL, keepHead = 2, keepTail = 2, maskChar = '#')
    private String customToken;
}

// 2. Controller 正常返回明文 VO，由 SensitiveJsonSerializer 在出界序列化为 JSON 时自动动态掩码
@RestController
public class CustomerController {
    @GetMapping("/sample/core/security/customer/masked")
    public Result<CustomerPrivacyVO> getCustomerMaskedProfile() {
        CustomerPrivacyVO vo = customerService.getProfile();
        // 核心不变量：此时 vo.getPhone() 在内存中依然是 "13812345678" 真实明文
        return Result.success(vo);
    }
}
```

#### 预期响应 JSON 呈现（出界序列化结果）
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "customerId": "104485532445560832",
    "realName": "诸**明",
    "phone": "138****5678",
    "fixedPhone": "010-******78",
    "idCard": "110101********2345",
    "email": "a****k@example.com",
    "bankCard": "622202*********4012",
    "password": "******",
    "address": "北京市海淀区*********",
    "carLicense": "京A***88",
    "clientIpv4": "192.168.1.*",
    "creditCode": "91************000X",
    "secretKey": "sk-p****************cdef",
    "passport": "G1****678",
    "customToken": "AB######CD",
    "internalCode": "PR****56US"
  },
  "timestamp": 1794052800000,
  "success": true,
  "traceId": "91a0c841bb2f4e3c9c64be630c71049c"
}
```

---

### 4.3 原生安全对称加解密 (`CryptoUtil`)、哈希摘要 (`DigestUtil`) 与 Hex 编解码 (`HexUtil`)

#### 业务场景与痛点
支付敏感凭据存储、金融交易载荷签名及系统间机密通信需要高度可靠的加解密算法。传统实现常常由于误用 ECB 模式、硬编码全零 IV 或缺乏防篡改机制，导致容易遭受重放攻击与 Padding Oracle 攻击；引入第三方大型密码学包又极易引发依赖冲突。`ateng-boot-core` 提供 100% 依托 JDK 17 原生能力的安全加解密标准门面。

#### 密码学算法选型与规范
- **AES/GCM 认证加解密 (推荐现代工业级标准)**：
  - 采用 Galois/Counter Mode（GCM），自动附带 128 位 GCM Tag，集数据机密性加密与完整性防篡改认证于一身；
  - 密钥长度推荐 256 位，推荐配置 12 字节（96 位）安全随机 IV（`CryptoUtil.generateGcmIv()`），彻底杜绝 Padding Oracle 漏洞；
- **AES/CBC 对称加解密 (经典兼容模式)**：
  - 采用 Cipher Block Chaining 配合 PKCS5Padding；
  - 强制严格搭配 16 字节随机初始向量 IV（`CryptoUtil.generateIv()`），严禁复用固定静态 IV；
- **纯原生国密 SM4 对称加解密 (GB/T 32907-2016，零 BouncyCastle 依赖)**：
  - 基于纯 JDK 17 原生指令实现 SM4-128 轮密钥扩展与 CBC/ECB/GCM 加解密（零 Bouncy Castle 外部依赖）；
  - 推荐使用 `encryptSm4Gcm` / `decryptSm4Gcm`（AEAD 认证加密，基于 NIST SP 800-38D GHASH，支持 16 字节 `generateSm4Key()` + 12 字节 `generateGcmIv()` + 可选 `aad`）或 `encryptSm4Cbc` / `decryptSm4Cbc`（搭配 16 字节随机 IV `CryptoUtil.generateIv(CryptoUtil.SM4_IV_SIZE)`）；保留 `encryptSm4Ecb` / `decryptSm4Ecb` 用于硬件对齐兼容场景；
  - `encryptGcm` / `decryptGcm` 与 `encryptSm4Gcm` / `decryptSm4Gcm` 均支持传入 AAD 附加认证数据重载（`(plaintext, key, iv, aad)`），确保密文与关联业务上下文（如租户、订单号）强绑定不可拆包重放；
- **自包含 Packed AEAD、Base64URL 与恒定时间比较 (`CryptoUtil`)**：
  - `encryptGcmPacked` / `decryptGcmPacked` 与 `encryptSm4GcmPacked` / `decryptSm4GcmPacked` 自动生成 12 字节随机 IV 并按 `12B IV || 密文 || 16B Tag` 格式紧凑封装（`String` 重载输出标准 Base64；解密强制校验最小 28 字节防截断伪造），支持可选 `aad` 参数；
  - `encodeBase64Url` / `decodeBase64Url` 提供无填充 URL-safe Base64 编码；`constantTimeEquals`（支持 `byte[]` 与 `String`）提供恒定时间字节/字符比对防侧信道泄露；
  - 新增与加固底层 SM4-GCM 使用基于 64 位 `long` 的无分支恒定时间 `GF(2^128)` 乘法与 GB/T 32907 标准轮常量；新引入的 Packed AEAD 与流式摘要失败分别抛 `IllegalArgumentException` / 消息脱敏 `IllegalStateException`（保留原始 `cause`）/ `UncheckedIOException`，存量重载保持既有异常类型契约并剥离底层消息细节。
- **安全摘要、流式增量哈希与十六进制编解码 (`DigestUtil`, `HexUtil`)**：
  - `DigestUtil.sha256Hex(text)` / `sha512Hex(text)` / `md5Hex(text)`：纯原生高并发无锁散列计算；
  - `DigestUtil.sm3Hex(text)` / `sm3(byte[]... parts)`：纯 JDK 17 原生国密 SM3 (GB/T 32905-2016) 256-bit 杂凑摘要（内部 `Sm3State` 状态机零拼接拷贝）；
  - `DigestUtil.sha256(InputStream)` / `sha512(InputStream)` / `sm3(InputStream)` 及其 `*Hex` 重载：固定 8KB 缓冲流式读取超大文件防 OOM，**严格不关闭调用方传入的流**；
  - `HexUtil.encodeHex(bytes)` / `decodeHex(hexStr)`：高性能字节与 Hex 串双向转换。

#### 核心代码范式
代码锚定样例：[`PaymentCryptoRequest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/dto/PaymentCryptoRequest.java)、[`CoreSecurityController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreSecurityController.java)（`POST /sample/core/security/crypto`、`POST /sample/core/security/kdf-and-stream`）、[`CoreSecurityScenarioService.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/service/CoreSecurityScenarioService.java)

```java
import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.core.util.HexUtil;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

// 1. AES/GCM 认证加密与解密（支持 AAD 附加认证数据防密文上下文替换攻击）
byte[] gcmKey = CryptoUtil.generateKey(256); // 256 位高强度密钥
byte[] gcmIv = CryptoUtil.generateGcmIv();    // 12 字节标准 GCM IV
byte[] aadBytes = "tenant=acme&tradeNo=TX-001".getBytes(StandardCharsets.UTF_8);
byte[] sm4Key = CryptoUtil.generateSm4Key();
try {
    String gcmCiphertext = CryptoUtil.encryptGcm(rawPayload, gcmKey, gcmIv, aadBytes);
    String gcmDecrypted = CryptoUtil.decryptGcm(gcmCiphertext, gcmKey, gcmIv, aadBytes);

    // 1b. 自包含 Packed AEAD (内部自动生成 12B 随机 IV 并输出 "12B IV || 密文 || 16B Tag" 标准 Base64)
    String packedAesCipher = CryptoUtil.encryptGcmPacked(rawPayload, gcmKey, aadBytes);
    String packedAesPlain = CryptoUtil.decryptGcmPacked(packedAesCipher, gcmKey, aadBytes);

    // 2. AES/CBC 对称加密与解密（兼容存量三方系统）
    byte[] cbcKey = CryptoUtil.generateKey(128); // 128 位密钥
    try {
        byte[] cbcIv = CryptoUtil.generateIv();       // 16 字节 CBC IV
        String cbcCiphertext = CryptoUtil.encryptCbc(rawPayload, cbcKey, cbcIv);
        String cbcDecrypted = CryptoUtil.decryptCbc(cbcCiphertext, cbcKey, cbcIv);
    } finally {
        Arrays.fill(cbcKey, (byte) 0);
    }

    // 3. 纯原生国密 SM4/CBC 对称加密与解密（专用 16 字节密钥生成器与随机 16 字节 IV）
    byte[] sm4Iv = CryptoUtil.generateIv(CryptoUtil.SM4_IV_SIZE);
    String sm4CbcCiphertext = CryptoUtil.encryptSm4Cbc(rawPayload, sm4Key, sm4Iv);
    String sm4CbcDecrypted = CryptoUtil.decryptSm4Cbc(sm4CbcCiphertext, sm4Key, sm4Iv);

    // 3b. 纯 JDK 原生国密 SM4/GCM 与自包含 Packed SM4/GCM 认证加密
    byte[] sm4GcmIv = CryptoUtil.generateGcmIv();
    String sm4GcmCiphertext = CryptoUtil.encryptSm4Gcm(rawPayload, sm4Key, sm4GcmIv, aadBytes);
    String sm4GcmDecrypted = CryptoUtil.decryptSm4Gcm(sm4GcmCiphertext, sm4Key, sm4GcmIv, aadBytes);
    String packedSm4Cipher = CryptoUtil.encryptSm4GcmPacked(rawPayload, sm4Key, aadBytes);
    String packedSm4Plain = CryptoUtil.decryptSm4GcmPacked(packedSm4Cipher, sm4Key, aadBytes);
} finally {
    // 瞬态敏感密钥材料用毕在 finally 确定性原地清零
    Arrays.fill(gcmKey, (byte) 0);
    Arrays.fill(sm4Key, (byte) 0);
}

// 4. 安全哈希（含 SHA-512）与非关闭流式摘要计算
byte[] payloadBytes = rawPayload.getBytes(StandardCharsets.UTF_8);
String sha256StreamHex = DigestUtil.sha256Hex(new ByteArrayInputStream(payloadBytes)); // 64 位散列
String sha512StreamHex = DigestUtil.sha512Hex(new ByteArrayInputStream(payloadBytes)); // 128 位散列
String sm3StreamHex = DigestUtil.sm3Hex(new ByteArrayInputStream(payloadBytes));       // 64 位国密散列
String md5Hex = DigestUtil.md5Hex(rawPayload);

// 5. Hex 与 Base64URL 无填充编解码、恒定时间比较
String hexString = HexUtil.encodeHex(payloadBytes);
byte[] decodedBytes = HexUtil.decodeHex(hexString);
String base64UrlToken = CryptoUtil.encodeBase64Url(payloadBytes);
boolean equalsSafe = CryptoUtil.constantTimeEquals(sha512StreamHex, sha512StreamHex);
```

#### 预期响应 JSON 契约（含国密 SM4/CBC 与 SM3 校验）
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "tradeNo": "TX-20261107-8899",
    "gcmCiphertext": "Base64(AES/GCM 密文)",
    "gcmDecrypted": "orderId=10086&currency=CNY&amount=299.90",
    "cbcCiphertext": "Base64(AES/CBC 密文)",
    "cbcDecrypted": "orderId=10086&currency=CNY&amount=299.90",
    "sm4CbcCiphertext": "Base64(国密 SM4/CBC 随机密钥+随机 IV 密文)",
    "sm4CbcDecrypted": "orderId=10086&currency=CNY&amount=299.90",
    "hmacSha256Hex": "64位小写HMAC-SHA256十六进制签名",
    "hmacSha256Base64": "Base64(HMAC-SHA256 签名)",
    "signatureVerified": true,
    "sha256Hex": "64位小写SHA-256摘要",
    "sm3Hex": "64位小写国密SM3摘要",
    "md5Hex": "32位小写MD5摘要",
    "encodedHex": "6f7264657249643d31303038362663757272656e63793d434e5926616d6f756e743d3239392e3930",
    "crc32Hex": "8位小写CRC32校验和",
    "crc32cHex": "8位小写CRC32C校验和",
    "adler32Hex": "8位小写Adler32校验和"
  },
  "timestamp": 1794052800000,
  "success": true,
  "traceId": "91a0c841bb2f4e3c9c64be630c71049c"
}
```

---

### 4.4 原生安全 HMAC 密钥加签 (`HmacUtil`) 与硬件级数据校验和 (`ChecksumUtil`)

#### 业务场景与痛点
1. **防侧信道时序攻击 (Timing Attack)**：在开放平台 API 签名校验与 Webhook 回调验签中，若使用普通字符串 `equals` 比对签名，攻击者可通过测量比对耗时（微秒级时间差，当首字符匹配时耗时略长于首字符不匹配）逐字节暴力破解签名密文；`HmacUtil` 采用恒定时间防侧信道比对算法，比对耗时与内容无关；
2. **数据传输报文完整性检验**：网络报文或文件流流转时需要极速计算校验和防传输位翻转。

#### 核心代码范式
代码锚定样例：[`PaymentCryptoRequest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/dto/PaymentCryptoRequest.java)、[`CoreSecurityController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreSecurityController.java)（`POST /sample/core/security/sign-and-verify`）、[`CoreSecurityScenarioService.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/service/CoreSecurityScenarioService.java)

```java
import io.github.atengk.boot.core.util.ChecksumUtil;
import io.github.atengk.boot.core.util.HmacUtil;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

// 1. HMAC-SHA256、HMAC-SHA512 与原生国密 HmacSM3 密钥散列加签（支持 Hex 与 Base64 输出，兼容 HMAC-SHA1 / HMAC-MD5）
String hmacHex = HmacUtil.hmacSha256Hex(rawPayload, merchantSecretKey);
String hmacBase64 = HmacUtil.hmacSha256Base64(rawPayload, merchantSecretKey);
String hmacSha512Hex = HmacUtil.hmacSha512Hex(payloadBytes, hmacKey);
String hmacSm3Hex = HmacUtil.hmacSm3Hex(rawPayload, merchantSecretKey);
String hmacSm3Base64 = HmacUtil.hmacSm3Base64(rawPayload, merchantSecretKey);
String sha1Sign = HmacUtil.hmacSha1Hex(rawPayload, merchantSecretKey);
String md5Sign = HmacUtil.hmacMd5Hex(rawPayload, merchantSecretKey);

// 2. 恒定时间防侧信道验签（底层复用 CryptoUtil.constantTimeEquals 恒定时间比对，verifyHex 强制 Locale.ROOT）
boolean verified = HmacUtil.verifyHex(HmacUtil.hmacSha256Hex(rawPayload, merchantSecretKey), hmacHex);     // true
boolean sha512Verified = HmacUtil.verifyHex(HmacUtil.hmacSha512Hex(payloadBytes, hmacKey), hmacSha512Hex); // true
boolean sm3Verified = HmacUtil.verifyHex(HmacUtil.hmacSm3Hex(rawPayload, merchantSecretKey), hmacSm3Hex); // true
boolean verifiedBase64 = HmacUtil.verifyBase64(hmacSm3Base64, hmacSm3Base64);                             // true

// 篡改载荷或伪造密钥验签必定失败
boolean tampered = HmacUtil.verifyHex(HmacUtil.hmacSha256Hex(rawPayload + "&tampered=1", merchantSecretKey), hmacHex); // false

// 3. 数据传输校验和计算 (CRC32, 现代 CPU 硬件指令加速的 CRC32C, 轻量 Adler32 与流式安全计算)
long crc32Val = ChecksumUtil.crc32(rawPayload);
String crc32Hex = ChecksumUtil.crc32Hex(rawPayload);
boolean crc32Matched = ChecksumUtil.verifyCrc32(crc32Val, rawPayload.getBytes(StandardCharsets.UTF_8));
String crc32cHex = ChecksumUtil.crc32cHex(rawPayload);
String adler32Hex = ChecksumUtil.adler32Hex(rawPayload);
try (InputStream stream = new ByteArrayInputStream(rawPayload.getBytes(StandardCharsets.UTF_8))) {
    long streamCrc = ChecksumUtil.crc32(stream);
}
```

---

### 4.5 纯 JDK 原生口令慢哈希与恒定时间校验 (`PasswordUtil`)

#### 业务场景与痛点
业务系统在未引入 Spring Security 的轻量架构下实现用户注册、登录验密与改密时，若直接使用普通无盐摘要（如 `DigestUtil.sha256Hex` / `md5Hex`），极易遭受彩虹表与 GPU 暴力碰撞破解；而常规字符串 `equals` 比对又存在侧信道时序攻击风险。`PasswordUtil` 基于 JDK 17 原生 `SecretKeyFactory`（`PBKDF2WithHmacSHA256`）与 `SecureRandom` 提供零外部依赖的加盐慢哈希门面。

#### 核心安全参数与防卫边界（无额外 YAML 配置，常量开箱即用）
- **自描述存储格式**：`$pbkdf2-sha256$<iterations>$<base64Salt>$<base64Hash>`（采用无填充 URL-safe Base64，便于数据库存储与跨系统迁移）。
- **默认密码学基线**：对齐 OWASP 现代口令存储规范，默认迭代 `600_000` 次（`DEFAULT_ITERATIONS`）、16 字节（128-bit）随机盐（`DEFAULT_SALT_LENGTH`）、32 字节（256-bit）派生密钥（`DEFAULT_KEY_LENGTH_BITS`）；存量低迭代哈希（如 `310_000`）验证完全向后兼容，并通过 `needsUpgrade(...)` 引导登录期平滑重哈希升级。
- **生成侧 Fail-Fast 与内存擦除**：`hash(...)` 面对 `null`、空串或全空白串直接抛出 `IllegalArgumentException`，但**严格保留有效口令前后空格不裁剪**；底层临时 `char[]` 与 `PBEKeySpec` 在 `finally` 块中确定性清零（且 `char[]` 重载不篡改调用方原始数组）。
- **校验侧安全降级与防枚举/防 DoS 熔断**：`matches(...)` 与 `needsUpgrade(...)` 面对空输入、畸形段数、不支持前缀、非法 Base64 或盐/摘要字节长度异常时一律安全返回 `false`；迭代次数硬约束于 `[10_000, 2_000_000]`（`MIN_ITERATIONS` ~ `MAX_ITERATIONS`），防止恶意篡改超大迭代次数引发 CPU DoS；另提供 `constantTimeDummyCheck(...)`（固定返回 `false`），当认证流程遇到“账号不存在”时执行同等迭代成本的 PBKDF2 计算以抵御用户名时序枚举攻击。

#### 核心代码范式
代码锚定样例：[`PasswordCheckRequest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/dto/PasswordCheckRequest.java)、[`CoreSecurityController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreSecurityController.java)（`POST /sample/core/security/password`）、[`CoreSecurityScenarioService.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/service/CoreSecurityScenarioService.java)

```java
import io.github.atengk.boot.core.util.PasswordUtil;

// 1. 注册/改密：同一明文两次哈希因随机盐不同产生完全不同的存储串
String encoded = PasswordUtil.hash(rawPassword);
String secondEncoded = PasswordUtil.hash(rawPassword);
boolean saltUnique = !encoded.equals(secondEncoded); // true

// 2. 登录验密：常量时间比对正确口令，并安全拒绝错误口令与畸形哈希串
boolean matched = PasswordUtil.matches(rawPassword, encoded); // true
boolean wrongPasswordRejected = !PasswordUtil.matches(rawPassword + "-invalid", encoded)
        && !PasswordUtil.matches(rawPassword, "$pbkdf2-sha256$invalid$salt$hash"); // true

// 3. 存量低迭代哈希检测与登录后平滑重哈希升级
String legacyEncoded = PasswordUtil.hash(rawPassword, 100_000);
if (PasswordUtil.matches(rawPassword, legacyEncoded) && PasswordUtil.needsUpgrade(legacyEncoded)) {
    String upgradedPassword = PasswordUtil.hash(rawPassword);
    boolean currentNeedsUpgrade = PasswordUtil.needsUpgrade(upgradedPassword); // false
}

// 4. 账号不存在分支执行恒定时间虚拟校验，防御用户名枚举
boolean dummyCheckRejected = !PasswordUtil.constantTimeDummyCheck(rawPassword); // true
```

#### 预期响应 JSON 契约
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "username": "alice.chen",
    "encodedPassword": "$pbkdf2-sha256$600000$<16字节URL-safe随机盐>$<32字节派生摘要>",
    "secondEncodedPassword": "$pbkdf2-sha256$600000$<另一随机盐>$<另一派生摘要>",
    "saltUnique": true,
    "matched": true,
    "wrongPasswordRejected": true,
    "legacyNeedsUpgrade": true,
    "upgradedPassword": "$pbkdf2-sha256$600000$<新随机盐>$<新派生摘要>",
    "currentNeedsUpgrade": false,
    "dummyCheckRejected": true
  },
  "timestamp": 1794052800000,
  "success": true,
  "traceId": "91a0c841bb2f4e3c9c64be630c71049c"
}
```

---

### 4.6 纯 JDK 原生非对称加解密与数字签名 (`RsaUtil` & `Sm2Util`)

#### 业务场景与痛点
在网关信封加解密（混合加密会话密钥封装）、开放平台接口数字签名与信创国密改造场景中，若各业务模块自行重复编写 RSA KeyFactory 解析、SM2 椭圆曲线标量乘法与 ASN.1 DER 编解码：
1. 极易发生密钥校验疏漏（如未校验 SM2 私钥范围 `[1, N-2]` 或公钥点是否在曲线上）及曲线常量手误（如阶常量多写位数导致标量越界）；
2. SunJCE 对 `RSA/ECB/OAEPWithSHA-256AndMGF1Padding` 默认采用 MGF1-SHA1，易与 WebCrypto/OpenSSL（MGF1-SHA256）产生隐性不互通；
3. SM2 加解密空明文易引发 KDF 全零判定死循环，`C3` 摘要采用普通比较存在时序风险。

`RsaUtil` 与 `Sm2Util` 在 `ateng-boot-core` 统一提供纯 JDK 17 零外部依赖的非对称密码原语：
- **`RsaUtil`**：支持 `[2048, 8192]` 位宽校验（默认生成 2048/3072/4096 位并拦截弱密钥与非法偶数/小公钥指数）与标准 X.509 公钥 / PKCS#8 私钥（检出传统 OpenSSL PKCS#1 立即抛出明确转换提示），内置 RFC 7517 公钥 JWK 双向导出解析（`toJwkMap` / `parsePublicKeyFromJwk`）与 RFC 7638 `computeJwkThumbprint` 计算 `kid`，单块 OAEP 严格锁定显式 `MGF1-SHA256`（超长自动拒绝，长文本应使用 `RSA-OAEP + AES-GCM` 混合加密），同时支持 `SHA256withRSA` 与 `RSASSA-PSS`（`MGF1-SHA256`, `saltLen=32`）；
- **`Sm2Util`**：基于 GB/T 32918.5-2017 标准 256 位推荐参数与雅可比投影坐标系实现高效点乘，密钥生成与随机数 `k` 均采用拒绝采样，加解密强制非空明文防卫并完整兼容 `C1C3C2`（65B/64B）与 ASN.1 DER（严格拒绝尾随垃圾字节并支持大于 64KB 多字节长度），签名同时支持 DER 与裸 64 字节 `r || s` 并支持自定义 `userId`。

#### 核心代码范式
代码锚定样例：[`AsymmetricCryptoRequest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/dto/AsymmetricCryptoRequest.java)、[`CoreSecurityController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreSecurityController.java)（`POST /sample/core/security/asymmetric-crypto`）、[`CoreSecurityScenarioService.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/service/CoreSecurityScenarioService.java)

```java
import io.github.atengk.boot.core.util.RsaUtil;
import io.github.atengk.boot.core.util.Sm2Util;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;

// 1. RSA-2048 PEM 编码、OAEP-SHA256 (MGF1-SHA256) 单块加解密与双模签验
KeyPair rsaPair = RsaUtil.generateKeyPair(2048);
String rsaPubPem = RsaUtil.encodePublicKeyToPem(rsaPair.getPublic());
String rsaPriPem = RsaUtil.encodePrivateKeyToPem(rsaPair.getPrivate());
String rsaOaepCipher = RsaUtil.encryptOaepBase64("aesSessionKey=k-20261127-prod", rsaPubPem);
String rsaOaepPlain = RsaUtil.decryptOaepBase64(rsaOaepCipher, rsaPriPem);

String sha256Sig = RsaUtil.signSha256Base64("POST\n/api/settlement", rsaPriPem);
boolean sha256Ok = RsaUtil.verifySha256Base64("POST\n/api/settlement", sha256Sig, rsaPubPem);
String pssSig = RsaUtil.signPssBase64("POST\n/api/settlement", rsaPriPem);
boolean pssOk = RsaUtil.verifyPssBase64("POST\n/api/settlement", pssSig, rsaPubPem);

// 1b. RFC 7517 公钥 JWK 双向互转与 RFC 7638 规范化 Thumbprint (kid) 计算（JWKS 密钥轮换）
Map<String, Object> publicJwk = RsaUtil.toJwkMap(rsaPair.getPublic());
String jwkKid = RsaUtil.computeJwkThumbprint(rsaPair.getPublic());
boolean jwkRoundTripOk = rsaPair.getPublic().equals(RsaUtil.parsePublicKeyFromJwk(publicJwk));

// 2. 国密 SM2 密钥对、C1C3C2 / ASN.1 DER 双向加解密与 DER / Raw 64B 签验
Sm2Util.Sm2KeyPair sm2Pair = Sm2Util.generateKeyPair();
byte[] customUserId = "MERCHANT_APP_01".getBytes(StandardCharsets.UTF_8);

String sm2C1c3c2 = Sm2Util.encryptBase64("aesSessionKey=k-20261127-prod", sm2Pair.publicKeyHex());
String sm2Der = Sm2Util.encryptToDerBase64("aesSessionKey=k-20261127-prod", sm2Pair.publicKeyHex());
String plainFromC1c3c2 = Sm2Util.decryptBase64(sm2C1c3c2, sm2Pair.privateKeyHex());
String plainFromDer = Sm2Util.decryptBase64(sm2Der, sm2Pair.privateKeyHex());

String sm2DerSig = Sm2Util.signBase64("POST\n/api/settlement", sm2Pair.privateKeyHex(), customUserId);
boolean sm2DerOk = Sm2Util.verifyBase64("POST\n/api/settlement", sm2DerSig, sm2Pair.publicKeyHex(), customUserId);
byte[] sm2RawSig = Sm2Util.signRaw("POST\n/api/settlement".getBytes(StandardCharsets.UTF_8), sm2Pair.privateKey(), customUserId);
boolean sm2RawOk = Sm2Util.verify("POST\n/api/settlement".getBytes(StandardCharsets.UTF_8), sm2RawSig, sm2Pair.publicKey(), customUserId);
```

#### 预期响应 JSON 契约
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "rsaKeyPemRoundTripValid": true,
    "rsaJwkKid": "RFC7638-SHA256-Base64URL-Thumbprint",
    "rsaJwkRoundTripValid": true,
    "rsaOaepCiphertext": "Base64(RSA-OAEP-SHA256 单块密文)",
    "rsaOaepDecrypted": "aesSessionKey=k-20261127-prod",
    "rsaSha256Verified": true,
    "rsaPssVerified": true,
    "rsaTamperBlocked": true,
    "sm2PublicKeyHex": "04<64字节X+Y十六进制公钥>",
    "sm2C1c3c2Ciphertext": "Base64(04||C1||C3||C2密文)",
    "sm2DerCiphertext": "Base64(ASN.1 DER密文)",
    "sm2C1c3c2Decrypted": "aesSessionKey=k-20261127-prod",
    "sm2DerDecrypted": "aesSessionKey=k-20261127-prod",
    "sm2DerVerified": true,
    "sm2RawVerified": true,
    "sm2UserIdIsolated": true,
    "sm2TamperBlocked": true
  },
  "timestamp": 1794052800000,
  "success": true,
  "traceId": "91a0c841bb2f4e3c9c64be630c71049c"
}
```

---

### 4.7 RFC 5869 密钥派生与域隔离实践 (`HkdfUtil`)

#### 业务场景与痛点
从共享主密钥材料（如 ECDH/SM2 协商共享秘密、租户主密钥）直接截取字节同时用于加密、HMAC 认证或审计，容易造成多用途密钥串用碰撞。`HkdfUtil` 基于 `HmacUtil` 实现 RFC 5869 Extract-and-Expand 标准密钥派生，同时提供 `HKDF-SHA256` 与国密 `HKDF-SM3`：
- **空盐标准化与严格长度边界**：`salt` 为 `null` 或空数组时自动按 RFC 5869 §2.2 填充 32 字节全零；目标输出 `length` 硬限制于 `[1, 255 * 32]`（即 `[1, 8160]` 字节），非法入参快速失败抛出 `IllegalArgumentException`；
- **域隔离与瞬态清零**：通过不同 `info` 上下文标签派生完全正交独立的工作子密钥（AES 密钥、SM4 密钥、HMAC 密钥、审计密钥），全部 `PRK` 与 `T(i)` 瞬态数组在 `finally` 块中确定性归零。

#### 核心代码范式
代码锚定样例：[`KdfAndStreamRequest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/dto/KdfAndStreamRequest.java)、[`CoreSecurityController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreSecurityController.java)（`POST /sample/core/security/kdf-and-stream`）、[`CoreSecurityScenarioService.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/service/CoreSecurityScenarioService.java)

```java
import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.HkdfUtil;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

byte[] ikm = masterSecret.getBytes(StandardCharsets.UTF_8);
byte[] saltBytes = "ateng-salt-v1".getBytes(StandardCharsets.UTF_8);
byte[] aesKey = null;
byte[] derivedSm4Key = null;
byte[] sm4Key = null;
byte[] auditKey = null;
try {
    // 1. HKDF-SHA256 与国密 HKDF-SM3 按上下文 info 派生域隔离工作密钥
    aesKey = HkdfUtil.deriveKey(ikm, saltBytes, "tenant=t001:payload-enc", 32);
    derivedSm4Key = HkdfUtil.deriveKeySm3(ikm, saltBytes, "tenant=t001:payload-enc:sm4", 32);
    sm4Key = Arrays.copyOf(derivedSm4Key, CryptoUtil.SM4_KEY_SIZE);
    auditKey = HkdfUtil.deriveKey(ikm, saltBytes, "tenant=t001:payload-enc:audit", 32);
    boolean isolated = !Arrays.equals(aesKey, auditKey); // true

    // 2. 用派生子密钥直接驱动自包含 Packed AEAD 加解密
    byte[] aadBytes = "tenant=t001;scene=settlement".getBytes(StandardCharsets.UTF_8);
    String packedCipher = CryptoUtil.encryptSm4GcmPacked("OrderNo=ORD20261127001&Amount=188.00", sm4Key, aadBytes);
    String packedPlain = CryptoUtil.decryptSm4GcmPacked(packedCipher, sm4Key, aadBytes);
} finally {
    Arrays.fill(ikm, (byte) 0);
    Arrays.fill(saltBytes, (byte) 0);
    if (aesKey != null) Arrays.fill(aesKey, (byte) 0);
    if (derivedSm4Key != null) Arrays.fill(derivedSm4Key, (byte) 0);
    if (sm4Key != null) Arrays.fill(sm4Key, (byte) 0);
    if (auditKey != null) Arrays.fill(auditKey, (byte) 0);
}
```

#### 预期响应 JSON 契约
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "hkdfSha256KeyHex": "64位小写HKDF-SHA256派生子密钥",
    "hkdfSm3KeyHex": "64位小写国密HKDF-SM3派生子密钥",
    "hkdfDomainIsolated": true,
    "hmacSha512Hex": "128位小写HMAC-SHA512认证标签",
    "hmacSha512Verified": true,
    "sha256StreamHex": "64位小写流式SHA-256摘要",
    "sha512StreamHex": "128位小写流式SHA-512摘要",
    "sm3StreamHex": "64位小写流式国密SM3摘要",
    "aesGcmPackedCiphertext": "Base64(12B IV || AES-GCM密文 || 16B Tag)",
    "aesGcmPackedDecrypted": "OrderNo=ORD20261127001&Amount=188.00",
    "sm4GcmPackedCiphertext": "Base64(12B IV || SM4-GCM密文 || 16B Tag)",
    "sm4GcmPackedDecrypted": "OrderNo=ORD20261127001&Amount=188.00",
    "base64UrlToken": "无填充Base64URL编码字符串",
    "base64UrlDecoded": "OrderNo=ORD20261127001&Amount=188.00",
    "constantTimeEqualsValid": true
  },
  "timestamp": 1794052800000,
  "success": true,
  "traceId": "91a0c841bb2f4e3c9c64be630c71049c"
}
```

---

### 4.8 RFC 4648 Base32 编解码 (`Base32Util`)

#### 业务场景与痛点
在 TOTP 多因素认证种子分发、紧凑设备激活码以及区分度敏感的人工录入编码中，需严格遵循 RFC 4648 Base32 大写字母表（`A-Z` 与 `2-7`），同时兼顾无填充紧凑格式、连字符分组容错与畸形输入防伪校验。`Base32Util` 基于纯 JDK 17 实现零外部依赖编解码：
- **双模填充与大小写/分隔符容错**：支持标准 `=` 填充（`encode`/`encodeUtf8`）与去填充（`encodeWithoutPadding`/`encodeUtf8WithoutPadding`），解码默认支持大小写混合并忽略空白与连字符（`-`），也可显式传入 `ignoreWhitespaceAndHyphen = false` 开启严格校验；
- **RFC 4648 §3.5 规范尾位校验**：严格拦截非法字符、非法长度（有效字符数 `mod 8` 为 `1/3/6`）、非法填充位置及未使用填充位非零的高危变形串，统一 Fail-Fast 抛出 `IllegalArgumentException`。

#### 核心代码范式
代码锚定样例：[`Base32CodecRequest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/dto/Base32CodecRequest.java)、[`CoreSecurityController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreSecurityController.java)（`POST /sample/core/security/base32`）、[`CoreSecurityScenarioService.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/service/CoreSecurityScenarioService.java)

```java
import io.github.atengk.boot.core.util.Base32Util;

String standard = Base32Util.encodeUtf8("12345678901234567890");
String unpadded = Base32Util.encodeUtf8WithoutPadding("12345678901234567890");

// 兼容小写、空格与连字符的格式化 TOTP 种子解码
String plain = Base32Util.decodeToUtf8("gezd-gnbv gy3t-qojq gezd-gnbv gy3t-qojq");
boolean valid = Base32Util.isValid(standard); // true
```

---

## 5. 全链路多维上下文透传与受管异步并发

> 涵盖用户与多租户无状态隔离、全链路四维与扩展快照跨线程透传、多业务受管线程池舱壁治理与动态热调参、事务生命周期同步门面、跨中间件消息传播契约与原生不可变元组标准件。

### 5.1 专属 YAML 配置块 (`ateng.boot.async.*`)

`ateng-boot-core` 提供声明式多业务异步线程池底座，支持开箱即用与按需划分专属业务子池（舱壁隔离）：

```yaml
spring:
  threads:
    virtual:
      enabled: false                # 默认平台线程；JDK 21+ 下设为 true 自动切换主池为虚拟线程

ateng:
  boot:
    async:
      enabled: true                 # 全局异步线程池总开关（默认 true）
      mode: AUTO                    # 线程运行模式（AUTO：自适应跟随全局虚拟线程开关；支持 AUTO / PLATFORM / VIRTUAL）
      core-pool-size: 4             # 主线程池核心线程数（默认可用 CPU 核心数）
      max-pool-size: 8              # 主线程池最大线程数（默认可用 CPU 核心数 * 2）
      queue-capacity: 100           # 主线程池阻塞工作队列容量（默认 1000）
      keep-alive: 60s               # 空闲线程存活超时（强类型 Duration，默认 60s）
      thread-name-prefix: sample-core-async- # 主线程池线程名称前缀（默认 ateng-async-）
      virtual-thread-name-prefix: ateng-vt-async- # 虚拟线程前缀（默认 ateng-vt-async-）
      concurrency-limit: -1         # 虚拟线程并发度限制（-1 表示无界；限制时可防下游 HikariCP 连接池击穿）
      rejected-policy: CALLER_RUNS  # 平台线程饱和拒绝策略（默认 CALLER_RUNS；支持 CALLER_RUNS / WARN_CALLER_RUNS / WARN_ABORT / WARN_DISCARD / WARN_DISCARD_OLDEST / ABORT / DISCARD / DISCARD_OLDEST）
      wait-for-tasks-to-complete-on-shutdown: true # 容器关闭时是否等待任务完成（优雅停机，默认 true）
      await-termination: 60s        # 优雅停机最大等待时间（强类型 Duration，默认 60s）

      # 业务专属受管子池声明（舱壁物理隔离，彻底消除慢任务挤占在线高频任务队列）
      pools:
        # 1. 专属 export 平台线程池：针对批处理、耗时计算或重报表文件流式导出
        export:
          enabled: true
          mode: PLATFORM            # 平台线程池 (ThreadPoolTaskExecutor)
          core-pool-size: 2
          max-pool-size: 4
          queue-capacity: 50
          keep-alive: 60s
          thread-name-prefix: sample-export-async- # 自动注册 Bean: exportTaskExecutor，并挂载同名别名 export
          rejected-policy: CALLER_RUNS
          wait-for-tasks-to-complete-on-shutdown: true
          await-termination: 60s

        # 2. 专属 report 平台线程池：针对聚合计算、汇总统计任务
        report:
          enabled: true
          mode: PLATFORM
          core-pool-size: 2
          max-pool-size: 4
          queue-capacity: 50
          keep-alive: 60s
          thread-name-prefix: sample-report-async- # 自动注册 Bean: reportTaskExecutor，并挂载同名别名 report
          rejected-policy: CALLER_RUNS
          wait-for-tasks-to-complete-on-shutdown: true
          await-termination: 60s

        # 3. 专属 notification 虚拟线程池：针对高并发轻量 I/O、HTTP 调用或通知发送（JDK 21+）
        notification:
          enabled: true
          mode: VIRTUAL             # 虚拟线程执行器 (SimpleAsyncTaskExecutor，低于 JDK 21 自动安全降级)
          virtual-thread-name-prefix: sample-notify-vt-
          concurrency-limit: 64     # 虚拟线程并发度背压控制（防下游击穿，默认 -1 无界）
          wait-for-tasks-to-complete-on-shutdown: true
          await-termination: 30s
```

---

### 5.2 用户与多租户无状态隔离上下文 (`UserContextHolder`, `TenantContextHolder`)

#### 业务场景与痛点
在分布式 SaaS 多租户系统中，请求线程在整个生命周期内需要安全隔离租户 ID 与当前登录用户。若使用未受管的普通 `ThreadLocal`：
1. 线程池复用会导致线程脏读与跨租户越权漏洞；
2. 缺失动态 SPI 降级机制，无法无缝桥接 Sa-Token 或 Spring Security；
3. 缺失栈式嵌套与惰性清理机制，临时切换或全局跨租户统计时无法可靠恢复原始上下文，且空读易残留空容器引发内存泄露。

`UserContextHolder` 与 `TenantContextHolder` 采用完全对称的双维栈式隔离与惰性 `ThreadLocal` 防驻留设计：仅在压栈写入时创建 `LinkedList`（以支持 `null` 元素临时遮蔽），出栈为空或调用 `clear()` 时立即执行 `ThreadLocal.remove()`。

#### 核心代码范式
```java
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.TenantContextHolder.TenantSnapshot;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder.UserSnapshot;

// ==================== 1. 用户上下文 (UserContextHolder) ====================
UserContextHolder.set("user-prod-8888");
String userId = UserContextHolder.get();

// 支持 Long 数值重载（内部统一按十进制字符串存栈并安全转换）
UserContextHolder.setUserId(10086L);
Long numericUserId = UserContextHolder.getUserIdAsLong();

// 挂载全局 CurrentUserProvider SPI 外部动态降级兜底（例如无缝桥接 Sa-Token 会话）
UserContextHolder.setUserProvider(() -> "sa-token-user-999");

// 闭包式嵌套切换与 Run-As 执行（支持 String / Long 重载，执行后在 finally 中自动出栈恢复或 remove）
UserContextHolder.runWithUser(10087L, () -> {
    orderService.processOrder();
});

// 手工抓取双态快照与无损恢复（capture() 抓取有效身份；capturePrevious() 抓取嵌套切换前外层现场）
UserSnapshot userSnapshot = UserContextHolder.capture();
UserContextHolder.set("user-temp-override");
UserContextHolder.restore(userSnapshot);

// ==================== 2. 多租户上下文 (TenantContextHolder) ====================
TenantContextHolder.setTenantId("tenant-finance-001");
String tenantId = TenantContextHolder.getTenantId();
String explicitTenantId = TenantContextHolder.getExplicit(); // 仅返回当前线程显式压栈值，不触发 SPI 兜底
Long numericTenantId = TenantContextHolder.getAsLong();

// 闭包式在临时租户环境中执行
TenantContextHolder.runWithTenant("tenant-finance-002", () -> {
    syncService.syncTenantData();
});

// 闭包式受控忽略租户拦截（如跨租户全局大盘汇总统计）
TenantContextHolder.runWithoutTenant(() -> {
    sysDictService.initSystemCache();
});

// 租户双维快照抓取与还原
TenantSnapshot tenantSnapshot = TenantContextHolder.capture();
TenantContextHolder.setTenantId(2002L);
TenantContextHolder.restore(tenantSnapshot);
```

- **免过滤表白名单 SPI (`TenantIgnoreTableProvider`)**：跨中间件解耦的函数式契约，允许基础设施模块（如 `ateng-boot-flyway`）自动向持久层行级多租户处理器贡献全部受管基础设施表名（`getIgnoreTables()`），严防多租户拦截器误改写底层版本历史表 SQL。

---

### 5.3 全链路四维透传 (`AsyncContext`, `ContextCopyingTaskDecorator`) 与扩展快照 SPI (`AsyncContextSnapshotProvider`)

#### 业务场景与痛点
当异步任务被提交给受管线程池（`@Async`、`CompletableFuture`、`AsyncUtil`）或定时调度器时，主线程的上下文极易丢失。`ateng-boot-core` 构建了**核心四维上下文（MDC、User、TenantId、IgnoreTenant）+ 可扩展上下文快照 SPI（`AsyncContextSnapshotProvider`）**的全链路快照透传机制，内置 `LocaleAsyncContextSnapshotProvider` 自动透传 Spring 语种 `LocaleContextHolder`，并提供 `AsyncContext.capture().openScope()` 声明式 `AutoCloseable` 作用域与 `AsyncExecutorFactory.createScheduledExecutor(...)` 上下文感知定时调度器工厂。

#### 扩展快照 SPI 实现
代码锚定样例：[`SampleCustomContextSnapshotProvider.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/context/SampleCustomContextSnapshotProvider.java)、[`CoreAsyncAndContextController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreAsyncAndContextController.java)（`POST /sample/core/async/context-governance`）

```java
package io.github.atengk.boot.sample.core.context;

import io.github.atengk.boot.core.context.AsyncContextSnapshotProvider;
import org.springframework.stereotype.Component;

/**
 * 业务自定义可扩展上下文快照提供者（扩展上下文快照 SPI）
 * 标注 @Component 后由 AtengAsyncAutoConfiguration 自动收集并注入 AsyncContext，零侵入无感生效
 */
@Component
public class SampleCustomContextSnapshotProvider implements AsyncContextSnapshotProvider {

    @Override
    public Object capture() {
        return SampleCustomContextHolder.get();
    }

    @Override
    public void apply(Object snapshot) {
        if (snapshot instanceof String data) {
            SampleCustomContextHolder.set(data);
        } else {
            SampleCustomContextHolder.clear();
        }
    }

    @Override
    public void restore(Object previous) {
        if (previous instanceof String data) {
            SampleCustomContextHolder.set(data);
        } else {
            SampleCustomContextHolder.clear();
        }
    }
}
```

#### 控制器跨线程透传实战
代码锚定样例：[`CoreAsyncAndContextController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreAsyncAndContextController.java)

```java
@PostMapping("/propagate")
public Result<AsyncPropagateVO> propagateContext(@RequestBody @Valid AsyncPropagateRequest request) {
    // 1. 主线程注入核心四维上下文与自定义扩展快照上下文
    UserContextHolder.set(request.getUserId());
    TenantContextHolder.setTenantId(request.getTenantId());
    SampleCustomContextHolder.set(request.getCustomContextData());

    try {
        // 2. 调度专属受管 export 线程池异步执行，自动捕获并恢复完整快照
        CompletableFuture<AsyncPropagateVO> future = AsyncUtil.supply("export", () -> {
            String asyncTraceId = MDC.get("traceId");
            String asyncUserId = UserContextHolder.get();
            String asyncTenantId = TenantContextHolder.getTenantId();
            String asyncCustom = SampleCustomContextHolder.get();
            String threadName = Thread.currentThread().getName();

            boolean matched = request.getUserId().equals(asyncUserId)
                    && request.getTenantId().equals(asyncTenantId)
                    && Objects.equals(request.getCustomContextData(), asyncCustom);

            return AsyncPropagateVO.builder()
                    .mainTraceId(MDC.get("traceId"))
                    .asyncTraceId(asyncTraceId)
                    .mainUserId(request.getUserId())
                    .asyncUserId(asyncUserId)
                    .mainTenantId(request.getTenantId())
                    .asyncTenantId(asyncTenantId)
                    .contextMatched(matched)
                    .asyncThreadName(threadName)
                    .customSnapshotValue(asyncCustom)
                    .build();
        });

        return Result.success(future.join());
    } finally {
        UserContextHolder.clear();
        TenantContextHolder.clear();
        SampleCustomContextHolder.clear();
    }
}
```

#### 预期响应 JSON 契约
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "mainTraceId": "e9843c26afb100d33524ac7204f85586",
    "asyncTraceId": "e9843c26afb100d33524ac7204f85586",
    "mainUserId": "user-prod-8888",
    "asyncUserId": "user-prod-8888",
    "mainTenantId": "tenant-finance-001",
    "asyncTenantId": "tenant-finance-001",
    "contextMatched": true,
    "asyncThreadName": "sample-export-async-1",
    "customSnapshotValue": "CUSTOM-METRIC-TRACE-PAYLOAD"
  },
  "timestamp": 1794052800000,
  "success": true,
  "traceId": "e9843c26afb100d33524ac7204f85586"
}
```

---

### 5.4 多业务受管线程池舱壁治理、运行时监控 (`ThreadPoolStatus`)、动态热调参 (`AsyncUtil.resize`) 与超时短路批协调

#### 业务场景与痛点
1. **舱壁物理隔离 (Bulkhead)**：高耗时文件流式导出（`export`）与大批量数据聚合汇总（`report`）必须使用物理隔离的独立线程池，防止重度任务阻塞导致工作队列溢出；
2. **在线全景监控与动态弹性调优**：业务洪峰期无需重启服务即可平滑扩容核心线程与最大线程数，洪峰后平滑缩容；
3. **编程式异步批协调与超时防悬挂**：提供 `AsyncUtil.run`、`AsyncUtil.supply`、`AsyncUtil.allOf(futures, timeout)`，统一挂载四维上下文快照装饰器并防御无界悬挂；
4. **批量任务强类型超时聚合与早期短路拦截**：在微服务多源扇出调用或高并发风控并行评估中，单个慢任务会导致整个请求堆积挂死；`AsyncUtil.supplyAll` 提供带强类型 Duration 超时的结果批量有序汇聚，`AsyncUtil.allMatches` 提供快速失败**早期短路（Short-Circuit）**拦截机制，首个失败立即熔断返回，杜绝冗余无效计算。

#### 多业务线程池协同与动态调参代码范式
代码锚定样例：[`CoreAsyncAndContextController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreAsyncAndContextController.java)

```java
// 1. 多业务受管线程池舱壁并发隔离协同与带超时 allOf 汇聚
@PostMapping("/export-report")
public Result<ReportExportVO> exportReportBulkhead(@RequestBody @Valid ReportExportRequest request) {
    long start = System.currentTimeMillis();

    // 调度 export 专属池处理文件流渲染
    CompletableFuture<String> exportFuture = AsyncUtil.supply("export", () -> Thread.currentThread().getName());

    // 调度 report 专属池处理汇总聚合计算
    CompletableFuture<String> reportFuture = AsyncUtil.supply("report", () -> Thread.currentThread().getName());

    // 编程式聚合等待所有协同任务完成（支持显式指定 Duration 超时，防无限挂死）
    AsyncUtil.allOf(List.of(exportFuture, reportFuture), Duration.ofSeconds(10)).join();

    String exportThread = exportFuture.join();
    String reportThread = reportFuture.join();

    return Result.success(ReportExportVO.builder()
            .reportName(request.getReportName())
            .exportThreadName(exportThread)
            .reportThreadName(reportThread)
            .bulkheadIsolated(!exportThread.equals(reportThread))
            .executionTimeMs(System.currentTimeMillis() - start)
            .build());
}

// 2. 线程池全景状态监控探测与动态平滑热调参 (AsyncUtil.resize)
@PostMapping("/pool-governance")
public Result<PoolGovernanceVO> governThreadPool(@RequestBody @Valid PoolGovernanceRequest request) {
    String pool = request.getPoolName();

    // 获取调参前运行时指标快照 (ThreadPoolStatus)
    ThreadPoolStatus before = AsyncUtil.getStatus(pool);

    // 动态在线平滑热扩缩容（内部严格遵循 core <= max 阶梯安全顺序调节）
    AsyncUtil.resize(pool, request.getNewCorePoolSize(), request.getNewMaxPoolSize());

    // 获取调参后最新指标快照
    ThreadPoolStatus after = AsyncUtil.getStatus(pool);

    return Result.success(PoolGovernanceVO.builder()
            .poolName(pool)
            .beforeCorePoolSize(before.corePoolSize())
            .beforeMaxPoolSize(before.maxPoolSize())
            .afterCorePoolSize(after.corePoolSize())
            .afterMaxPoolSize(after.maxPoolSize())
            .isVirtual(after.virtual())
            .queueCapacity(after.queueSize() + after.remainingQueueCapacity())
            .queueRemainingCapacity(after.remainingQueueCapacity())
            .completedTaskCount(after.completedTaskCount())
            .build());
}

// 3. 异步批量任务强类型超时汇聚与受管线程池协同 (AsyncUtil.supplyAll)
@PostMapping("/batch-supply")
public Result<AsyncBatchSupplyVO> batchSupply(@RequestBody @Valid AsyncBatchSupplyRequest request) {
    long start = System.currentTimeMillis();
    List<Supplier<String>> tasks = request.getMetrics().stream()
            .<Supplier<String>>map(metric -> () -> {
                String threadName = Thread.currentThread().getName();
                log.info("专属 report 线程池并发计算指标 [thread={}]: {}", threadName, metric);
                return "FINANCE_METRIC_" + metric.toUpperCase();
            })
            .toList();

    // 调度专属 report 线程池并发计算，并强制 5 秒硬超时汇聚强类型 List<String> 结果
    List<String> results = AsyncUtil.supplyAll("report", tasks, Duration.ofSeconds(5));
    long cost = System.currentTimeMillis() - start;

    return Result.success(AsyncBatchSupplyVO.builder()
            .results(results)
            .executionTimeMs(cost)
            .totalTasks(results.size())
            .build());
}

// 4. 异步并行规则校验与快速失败早期短路拦截 (AsyncUtil.allMatches)
@PostMapping("/risk-check")
public Result<AsyncRiskCheckVO> riskCheck(@RequestBody @Valid AsyncRiskCheckRequest request) {
    long start = System.currentTimeMillis();
    List<Supplier<Integer>> tasks = request.getScores().stream()
            .<Supplier<Integer>>map(score -> () -> {
                String threadName = Thread.currentThread().getName();
                log.info("专属 export 线程池并发评估风控规则 [thread={}]: score={}", threadName, score);
                return score;
            })
            .toList();

    // 并发评估风控规则，首个得分低于安全阈值立即提前短路返回 false，不再等待其余任务
    boolean allPassed = AsyncUtil.allMatches("export", tasks, score -> score >= request.getSafetyThreshold(), Duration.ofSeconds(5));
    long cost = System.currentTimeMillis() - start;

    return Result.success(AsyncRiskCheckVO.builder()
            .allPassed(allPassed)
            .totalRules(request.getScores().size())
            .executionTimeMs(cost)
            .build());
}
```

#### 预期响应 JSON 契约 (`/pool-governance` 动态弹性调优)
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "poolName": "export",
    "beforeCorePoolSize": 2,
    "beforeMaxPoolSize": 4,
    "afterCorePoolSize": 6,
    "afterMaxPoolSize": 12,
    "virtual": false,
    "queueCapacity": 50,
    "queueRemainingCapacity": 50,
    "completedTaskCount": 1
  },
  "timestamp": 1794052800000,
  "success": true,
  "traceId": "39e558ac695a9b8a75f99a10be703296"
}
```

#### 预期响应 JSON 契约 (`/batch-supply` & `/risk-check` 批量汇聚与短路)
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "results": [
      "FINANCE_METRIC_CPU",
      "FINANCE_METRIC_MEMORY",
      "FINANCE_METRIC_DISK"
    ],
    "executionTimeMs": 15,
    "totalTasks": 3
  },
  "timestamp": 1794052800000,
  "success": true,
  "traceId": "91a0c841bb2f4e3c9c64be630c71049c"
}
```

#### 核心机制与性能边界
- **强类型有序汇聚 (`supplyAll`)**：结果列表严格保持入参任务的初始提交顺序，内部自动装配调用方父线程上下文快照，超时抛出受管 `BusinessException(INTERNAL_SERVER_ERROR)`，杜绝无界挂死；
- **首个不匹配即短路 (`allMatches`)**：内部采用早期完成控制（Early Completion），只要任一任务产出的结果使谓词返回 `false`，即刻标记聚合结果并短路，消除高负载场景无效计算；
- **在线弹性调优与虚拟线程可观测 (`resize` & `ObservableVirtualTaskExecutor`)**：支持无感实时微调受管平台线程池核心与最大并发容量；虚拟线程子池自动装配 `ObservableVirtualTaskExecutor` 实时统计活跃并发任务数（`activeCount`），配合 `AsyncUtil.getStatus(pool)` 统一透视双模执行器运行水线；`AsyncExecutorFactory.createScheduledExecutor(...)` 提供自带上下文透传的 `ThreadPoolTaskScheduler` 定时调度器工厂。

---

### 5.5 事务生命周期同步门面 (`TransactionUtil`) 与完成状态枚举 (`TransactionCompletionStatus`)

#### 业务场景与痛点
持久层物理事务提交后常需触发外部副作用（发布 MQ 消息、清理缓存、调用外部支付通知），回滚后需执行补偿清理：
1. **时序脏读漏洞**：若在事务提交前就发布 MQ 或异步通知，下游消费者抢先读取数据库时会读到未提交数据甚至脏读；
2. **次生异常逆向破坏**：若事务提交后触发的回调抛出次生异常，不能逆向导致主业务报错或崩溃；
3. **环境弹性与平滑降级**：在非事务环境或无 `spring-tx` 依赖下，钩子必须平滑降级就地同步执行，杜绝因未开启事务而静默丢失动作。

#### 核心代码范式
代码锚定样例：[`CoreAsyncAndContextController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreAsyncAndContextController.java)

```java
import io.github.atengk.boot.core.enums.TransactionCompletionStatus;
import io.github.atengk.boot.core.util.TransactionUtil;

// 1. 事务物理提交前同步执行（前置防卫与校验）
TransactionUtil.executeBeforeCommit(() -> log.info("事务物理提交前执行前置审计校验"));

// 2. 事务成功提交后同步执行（例如就地清理本地二级缓存）
TransactionUtil.executeAfterCommit(() -> localCache.invalidate(orderId));

// 3. 事务成功提交后异步调度受管线程池（自动透传四维全链路上下文快照）
TransactionUtil.executeAfterCommitAsync(() -> mqProducer.sendOrderCreated(orderId));

// 4. 事务终态全状态监听（无论物理提交还是回滚均兜底触发，透传终态枚举）
TransactionUtil.executeAfterCompletion(status -> {
    if (status == TransactionCompletionStatus.COMMITTED) {
        log.info("事务已成功物理提交");
    } else if (status == TransactionCompletionStatus.ROLLED_BACK) {
        log.warn("事务已发生物理回滚，执行资源补偿清理");
    }
});
```

---

### 5.6 跨中间件消息传播契约 (`MessageContextPropagator`, `MessagePayloadSerializer`, `FatalExceptionClassifier` & `MessageDeliveryException`)

#### 业务场景与痛点
在跨系统消息队列（RabbitMQ / Kafka / RocketMQ）与长连接（TCP）交互中：
1. **链路追踪与租户中断**：消息发出与消费后常丢失 `traceId` 与 `tenantId`；
2. **上下文污染与入站免租户提权风险**：工作线程复用若未确定性还原上下文会引发串租户越权；外部消息头若伪造 `X-Ignore-Tenant: true` 且消费端无防卫放行，将直接绕过多租户行级隔离；
3. **载荷序列化与出站投递异常契约**：统一提供零依赖强类型字节序列化门面及跨中间件出站投递异常 `MessageDeliveryException`（结构化承载 `broker`、`destination`、`messageKey` 并 100% 保留底层 `cause`）；
4. **毒丸异常与死信防护**：对于载荷格式损坏或无法自愈的毒丸异常（如 `IllegalArgumentException`），若盲目无限重试会导致消费队列阻塞并撑爆重试队列。`FatalExceptionClassifier` 快速识别毒丸异常指导直投死信，并提供 `registerTransient` / `unregisterTransient` 对称白名单逃生舱覆盖特定可恢复异常子类。

#### 就近专属 YAML 配置 (入站免租户安全开关)
```yaml
ateng:
  boot:
    core:
      context:
        # 是否允许消费端默认信任并激活入站消息头携带的 X-Ignore-Tenant=true（默认 false，Fail-Closed 安全关闭防越权）
        # 仅在全链路受控可信内网中间件集群且确需跨进程忽略租户时开启，或按场景局部调用 activate(headers, true)
        allow-inbound-ignore-tenant: false
```

#### 核心代码范式
代码锚定样例：[`CoreAsyncAndContextController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreAsyncAndContextController.java)（`POST /sample/core/async/tx-and-mq`）

```java
import io.github.atengk.boot.core.constant.MessageHeaderConstants;
import io.github.atengk.boot.core.context.MessageContextPropagator;
import io.github.atengk.boot.core.exception.MessageDeliveryException;
import io.github.atengk.boot.core.helper.FatalExceptionClassifier;
import io.github.atengk.boot.core.spi.MessagePayloadSerializer;
import org.slf4j.MDC;

// 1. 跨中间件出站消息头上下文注入（标准透传 traceId, tenantId, userId, timestamp）
Map<String, Object> headers = new HashMap<>();
MessageContextPropagator.inject(headers, "ORDER-20261107-001");
String messageTraceId = MessageContextPropagator.extractString(headers, MessageHeaderConstants.TRACE_ID);

// 2. 消费端接收消息并激活上下文：默认 Fail-Closed 阻断伪造的 X-Ignore-Tenant=true，并在退出时对称还原线程现场
try (MessageContextPropagator.ContextScope scope = MessageContextPropagator.activate(headers)) {
    // 作用域内生效消息透传的 traceId、tenantId、userId；默认不激活外部 X-Ignore-Tenant
    log.info("消息消费中当前生效上下文: traceId={}", MDC.get("traceId"));
    orderConsumer.handleOrderEvent(headers);
}
// 2.1 受控可信内部消息局部显式授权激活 X-Ignore-Tenant=true（退出作用域后严格还原为 false）
try (MessageContextPropagator.ContextScope trusted = MessageContextPropagator.activate(headers, true)) {
    crossTenantAuditConsumer.handleTrustedEvent(headers);
}

// 2.2 函数式便捷包裹执行（自动激活并在 finally 对称还原）
MessageContextPropagator.runInContext(headers, () -> orderConsumer.handleOrderEvent(headers));
String processResult = MessageContextPropagator.callInContext(headers, () -> orderConsumer.handleWithAck(headers));

// 3. 原生载荷序列化与反序列化 SPI
MessagePayloadSerializer serializer = MessagePayloadSerializer.defaultSerializer();
byte[] payloadBytes = serializer.serialize(orderPayload);
String restoredPayload = serializer.deserialize(payloadBytes, String.class);

// 4. 不可自愈毒丸异常智能判定与可重试白名单对称逃生舱
Exception poisonPill = new IllegalArgumentException("格式错误不可自愈");
if (FatalExceptionClassifier.isFatal(poisonPill)) {
    deadLetterQueue.send(headers, payloadBytes);
}
// 针对特定可自愈子类临时放行重试，用毕对称注销
FatalExceptionClassifier.registerTransient(RecoverableSchemaDriftException.class);
try {
    boolean fatal = FatalExceptionClassifier.isFatal(new RecoverableSchemaDriftException("schema lag")); // false
} finally {
    FatalExceptionClassifier.unregisterTransient(RecoverableSchemaDriftException.class);
}

// 5. 跨中间件出站投递异常转译（100% 保留 broker / destination / messageKey 与原始 cause 链）
// throw new MessageDeliveryException("rabbitmq", "order.events.exchange", bizKey, "Broker Confirm 超时", ioEx);
```

#### 核心机制与对称还原保证
- **`MessageContextPropagator.activate(headers)` Fail-Closed 与对称还原不变量**：调用 `activate` 时，首先完整快照当前工作线程原有的 $\langle\text{MDC}, \text{User}, \text{TenantId}, \text{IgnoreTenant}\rangle$ 现场，再注入消息头携带的上下文；默认受 `ateng.boot.core.context.allow-inbound-ignore-tenant=false` 保护，忽略非受信入站 `X-Ignore-Tenant=true`，防止外部伪造绕过多租户行级隔离；
- **确定性清理 (`ContextScope`)**：返回的 `ContextScope` 实现 `AutoCloseable` 接口，配合 Java 原生 `try-with-resources` 语法糖，在退出业务代码块时（无论正常结束还是抛出异常），确定性在 `close()` 中将工作线程无损恢复为原始快照，彻底消灭线程池复用时的上下文残留。

---

### 5.7 原生不可变元组标准件 (`Pair<L, R>` & `Triple<L, M, R>`)

#### 业务场景与痛点
业务方法常需要返回 2~3 个强关联字段（如“计算总数与总金额”或“最小值、平均值与最大值”），新建专用 DTO 过重，使用 `Map<String, Object>` 丧失类型安全与编译期校验。

#### 核心特性
- **JDK 17 Record 原生实现**：100% 具备值对象语义（原生不可变、自动实现 `equals`、`hashCode` 与 `toString`）；
- **全生态别名兼容**：支持 `left()/right()`、`getLeft()/getRight()` 以及 `getKey()/getValue()` 别名，平滑对接 Map 与 Stream 流；
- **原生可序列化**：标配实现 `Serializable`，安全支持 RPC、分布式缓存与文件持久化。

#### 核心代码范式
```java
import io.github.atengk.boot.core.model.Pair;
import io.github.atengk.boot.core.model.Triple;

// 1. 构造与解构双元组 Pair
Pair<String, Long> pair = Pair.of("活跃用户总数", 1024L);
String label = pair.left();     // 或 pair.getKey()
Long count = pair.right();      // 或 pair.getValue()

// 2. 构造与解构三元组 Triple
Triple<String, BigDecimal, Boolean> triple = Triple.of("VIP-01", new BigDecimal("99.9"), true);
String grade = triple.left();
BigDecimal price = triple.middle();
Boolean enabled = triple.right();
```

---

### 5.8 核心生产边界与非功能机制 (Production Boundary)

1. **`@Primary` 兜底路由守卫**：多业务池共存场景下，主池 `taskExecutor` 统一显式标注 `@Primary`。开发者直接 `@Autowired Executor defaultExecutor` 或无参数 `@Async` 方法稳定命中主池，彻底消除 Spring 多候选 Bean 导致的 `NoUniqueBeanDefinitionException`；
2. **“四维上下文快照”无损穿透与零污染保证**：所有受管子池统一强制挂载 `ContextCopyingTaskDecorator`。在任务执行前捕获调用方父线程的 $\langle\text{MDC}, \text{User}, \text{TenantId}, \text{IgnoreTenant}\rangle$ 快照并在工作线程精准还原；任务执行完毕后在 `finally` 块中严格恢复原始工作线程现场，杜绝线程复用污染与跨租户越权漏洞；
3. **虚拟线程并发背压控制 (`concurrency-limit`)**：虚拟线程执行器支持配置 `concurrency-limit`，通过轻量信号量实现并发背压，彻底防御下游关系型数据库连接池（HikariCP）被瞬间海量虚拟线程击穿；
4. **全生命周期优雅停机 (Graceful Shutdown)**：平台线程池与虚拟线程执行器统一步调注册 Spring 销毁钩子，应用关机时在 `await-termination` 超时内平滑排空队列中正在等待与执行的任务，杜绝数据丢失。

---

## 6. 高可用弹性治理、进程内流控与业务管道编排

### 场景痛点
在单体拆分、混合云调用及微服务通信场景下，外部网络波动或第三方下游网关瞬时不可用极其频繁。如果缺乏弹性机制，一次轻微的网络丢包就会导致用户提单失败或批量任务中断；而若无脑重试，又会形成“重试风暴（Retry Storm）”击垮下游系统。
同时，在进程内关键接口面对突发刷量或高并发请求时，若无进程内流量整形与防刷机制，本地内存与 CPU 很容易被打爆。
此外，复杂的业务流程（如提单前置风控、黑名单拦截、库存预占、优惠核销）若使用传统嵌套 if-else 或单一臃肿方法，不仅代码维护性极差，而且难以在任意阶段安全短路中断与优雅清理现场。

`ateng-boot-core` 提供了轻量自洽的高可用弹性治理、单机流控与管道编排套件，100% 依托原生能力，零重型第三方依赖。

---

### 6.1 平滑随机抖动指数退避重试 (`RetryUtil`)

#### 核心机制与 Equal Jitter 抖动算法
`RetryUtil` 是 100% 纯原生实现的轻量级重试执行门面。支持：
1. **指数退避因子 (`multiplier`)**：每次重试间隔按等比级数平滑增长；
2. **Equal Jitter 随机抖动打散 (`jitter(true)`)**：采用 AWS 推荐的 Equal Jitter 算法：
   $$\text{sleep} = \frac{\text{delay}}{2} + \text{random}\left(0, \frac{\text{delay}}{2}\right)$$
   将集中在同一时刻超时的重试并发平滑打散，彻底消除“重试惊群”；
3. **因果谓词匹配 (`retryPredicate`)**：只对指定的瞬态异常（如网络超时、连接重置）发起重试，业务断言异常立即快速失败；
4. **自定义函数式动态退避 (`delayFunction`)**：支持通过 `Function<Throwable, Duration>` 根据异常类型或响应 `Retry-After` 动态覆写本次等待时长（优先级高于默认指数退避）；
5. **监听器度量 (`onRetry`)**：重试发生时实时触发回调，记录审计告警与指标打点；
6. **保底降级 (`fallback`)**：多次重试耗尽后平滑触发 Fallback 回调，返回本地保底缓存数据，保障业务主链路不中断。

#### 跨境汇率网关弹性查询实战代码
```java
import io.github.atengk.boot.core.util.RetryUtil;
import java.math.BigDecimal;
import java.time.Duration;

// 1. 构建指数退避与随机抖动重试配置
RetryUtil.RetryConfig config = RetryUtil.RetryConfig.builder()
        .maxAttempts(3)                                 // 最多尝试 3 次（含首次）
        .delay(Duration.ofMillis(100))                 // 初始退避基准间隔 100ms
        .multiplier(2.0)                               // 指数倍数：100ms -> 200ms -> 400ms
        .maxDelay(Duration.ofSeconds(1))               // 最大退避上限 1s
        .jitter(true)                                  // 开启 Equal Jitter 随机抖动
        .delayFunction(ex -> ex instanceof IllegalStateException
                ? Duration.ofMillis(150)               // 针对网关限流异常自定义精准退避时长
                : null)                                // 返回 null 时平滑回退至指数退避计算
        .retryPredicate(ex -> ex instanceof IllegalStateException // 仅对网络通信超时重试
                || ex instanceof java.net.SocketTimeoutException)
        .onRetry((attempt, ex) -> {
            log.warn("跨境汇率网关第 [{}] 次尝试失败，触发弹性重试: {}", attempt, ex.getMessage());
        })
        .build();

// 2. 执行带 Fallback 降级保底的有返回值重试任务
ExchangeRateVO rateInfo = RetryUtil.execute(() -> {
    // 调用第三方境外汇率网关 HTTP 接口
    return foreignExchangeGateway.queryLiveRate("USD/CNY");
}, config, ex -> {
    // 重试耗尽时平滑触发降级兜底，返回最近一次本地缓存保底汇率
    log.error("跨境汇率网关多次重试仍不可用，平滑启用本地保底兜底汇率: {}", ex.getMessage());
    return ExchangeRateVO.builder()
            .currencyPair("USD/CNY")
            .rate(new BigDecimal("7.0000"))
            .fallbackTriggered(true)
            .source("FALLBACK_CACHE")
            .build();
});

// 3. 执行无返回值的异步消息或通知推送重试
RetryUtil.executeAction(() -> {
    smsClient.sendVerificationCode("13800138000", "6688");
}, config, ex -> {
    log.error("短信通道重试耗尽，降级将验证码写入死信待重发队列: {}", ex.getMessage());
});
```

---

### 6.2 进程内环形切片滑动窗口防刷 (`SlidingWindowCounter`)

#### 场景痛点与特性
在无需或不便引入 Redis 等外部中间件的单体服务、本地批处理或微服务边界中，接口防刷、短信频次控制、敏感 IP 频次统计及重复告警去重极其普遍。
若使用简单的固定窗口，在窗口交界处易产生 2 倍瞬时流量洪峰击穿系统；若使用传统令牌桶则需复杂的背景线程持续填充。
`SlidingWindowCounter` 基于**环形时间切片（Ring Slices）与原子累加器**实现：
- **纯内存高性能无外部依赖**：基于 `System.nanoTime()` 单调时钟动态切片滑动（免疫 NTP 时钟回拨）与 `LongAdder` 累加，无外部网络 IO 与序列化开销；
- **滑动窗口平滑削峰**：支持自定义窗口总时长（如 1 秒）与切片分片数量（如 5 片、10 片），窗口平滑向前推进，杜绝交界处流量突刺；
- **双重防刷与限流门面**：提供 `incrementAndGet(delta)` 计数并返回当前窗口累计总数；提供 `tryAcquire(delta, threshold)` 原子判定许可，未超限放行并自增，超限立即拦截快速失败。

#### 实战代码范式
```java
import io.github.atengk.boot.core.concurrent.SlidingWindowCounter;
import java.time.Duration;

// 1. 初始化滑动窗口计数器：1 秒总窗口，切分为 5 个环形时间切片（每片 200ms）
SlidingWindowCounter counter = new SlidingWindowCounter(Duration.ofSeconds(1), 5);

// 2. 原子自增 1 并获取当前滑动窗口内的总计数值
long currentCount = counter.incrementAndGet();

// 3. 快速判定限流门面：判断当前窗口计数值 + 请求增量是否 <= 阈值 10
boolean allowed = counter.tryAcquire(1, 10);
if (!allowed) {
    throw new BusinessException(CommonResultCode.TOO_MANY_REQUESTS, "接口请求过于频繁，请稍后再试");
}

// 4. 重置滑动窗口状态（测试或周期刷新）
counter.reset();
```

---

### 6.3 纯无锁 CAS 纳秒级平滑令牌桶流量整形 (`TokenBucketLimiter`)

#### 机制与架构
基于 `AtomicReference` CAS 与纳秒级惰性时间推进（Lazy Refill）打造的纯无锁单机限流器，支持突发流量缓冲、平滑限速整形与非阻塞/超时阻塞获取，零后台定时任务线程消耗：
- **纯无锁 CAS 竞争**：高并发读写下无锁同步，仅依托 CPU 原子 CAS 指令，极致吞吐；
- **惰性时间推演 (Lazy Refill)**：只有在请求发生时根据纳秒时间差计算新增令牌，杜绝无效定时器唤醒 CPU；
- **支持突发与超时等待**：支持即时非阻塞 `tryAcquire()`，支持有界超时阻塞 `tryAcquire(permits, timeout)`，支持可中断死等 `acquire()`。

#### 实战代码范式
```java
import io.github.atengk.boot.core.concurrent.TokenBucketLimiter;
import java.time.Duration;

// 1. 初始化令牌桶：桶最大容量 10，每秒恒定补充 5.0 个令牌
TokenBucketLimiter limiter = new TokenBucketLimiter(10, 5.0);

// 2. 非阻塞快速尝试获取 1 个令牌（满足突发并发时立即成功，超出容量时快速失败拦截）
if (limiter.tryAcquire()) {
    log.info("成功获取令牌，放行执行核心业务");
} else {
    log.warn("瞬时并发超限且桶内无可用令牌，执行降级流控");
}

// 3. 批量获取与带超时等待的阻塞尝试（最多等待 200ms）
boolean acquiredBatch = limiter.tryAcquire(2, Duration.ofMillis(200));

// 4. 获取当前桶内估算的可用令牌数
double available = limiter.getAvailableTokens();

// 5. 重置为满桶初始状态
limiter.reset();
```

---

### 6.4 跨中间件与业务防重幂等异常拦截 (`IdempotentException`)

#### 机制与统一错误码
在网络抖动或前端重复点击时，保证接口幂等性至关重要。
`IdempotentException` 是 `BusinessException` 的专门子类，预置绑定标准错误码 `CommonResultCode.REPEAT_SUBMIT`（`code = 40003`，消息 `"操作过于频繁，请稍后再试"`）。
当业务层或幂等拦截器抛出 `IdempotentException` 时：
1. 框架的 `GlobalExceptionHandler` 统一将其拦截并转译为标准强类型 `Result<Void>` 结构（HTTP 200，`code: 40003`）；
2. 异常具备完整的因果链堆栈，支持携带动态防重 Token 标识与业务提示语，无需业务编写重复的捕获包装逻辑。

#### 业务防重拦截实战代码
```java
import io.github.atengk.boot.core.exception.IdempotentException;
import java.util.concurrent.ConcurrentHashMap;

// 业务幂等校验实现（支持本地内存 ConcurrentHashMap 或分布式 Redis 门面）
Map<String, Long> idempotentTokens = new ConcurrentHashMap<>();

public void checkIdempotent(String reqToken) {
    Long previous = idempotentTokens.putIfAbsent(reqToken, System.currentTimeMillis());
    if (previous != null) {
        log.warn("检测到重复提交请求，触发幂等防重拦截: reqToken={}", reqToken);
        throw new IdempotentException("短时间内重复提交请求，被防重幂等拦截: " + reqToken);
    }
}
```

---

### 6.5 结构化函数式通用业务管道编排 (`Pipeline`)

#### 架构与中断契约
面向复杂的多阶段业务流程（如提单前置校验、风控审批、多级营销计算、异步流转）：
- **强类型泛型上下文 (`Pipeline<C>`)**：全阶段共享同一业务上下文模型；
- **受控短路中断契约 (`PipelineInterruptible`)**：上下文实现该接口后，任何阶段均可通过 `ctx.interrupt("原因")` 触发安全短路，后续阶段自动跳过；
- **多种阶段编排风格**：支持普通 `PipelineStage`、断言式 Predicate、只读 Consumer 与函数式闭包；
- **阶段执行结果与审计 (`PipelineResult`)**：结构化收集执行足迹、中断阶段名称、中断原因与耗时，支持 `result.orThrow()` 快速抛出异常。

#### 电商提单责任链编排实战代码
```java
import io.github.atengk.boot.core.pipeline.Pipeline;
import io.github.atengk.boot.core.pipeline.PipelineInterruptible;
import io.github.atengk.boot.core.pipeline.PipelineResult;
import io.github.atengk.boot.core.pipeline.PipelineStage;
import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

// 1. 定义业务上下文，实现 PipelineInterruptible 契约
@Getter
@Setter
public class OrderPipelineContext implements PipelineInterruptible {
    private String orderNo;
    private Long userId;
    private BigDecimal orderAmount;
    private String skuCode;
    private Integer buyCount;
    private Integer availableStock;
    private BigDecimal discountAmount = BigDecimal.ZERO;
    private final List<String> auditTrail = new ArrayList<>();
    private boolean interrupted;
    private String interruptReason;

    @Override public boolean isInterrupted() { return interrupted; }
    @Override public String getInterruptReason() { return interruptReason; }
    @Override public void interrupt(String reason) {
        this.interrupted = true;
        this.interruptReason = reason;
    }
    public void recordStage(String stageName) { this.auditTrail.add(stageName); }
}

// 2. 组装多阶段提单流水线
Pipeline<OrderPipelineContext> orderPipeline = Pipeline.<OrderPipelineContext>builder()
        // 阶段 1：基础参数合法性校验
        .addStage("基础参数校验", ctx -> {
            ctx.recordStage("基础参数校验");
            if (ctx.getOrderAmount() == null || ctx.getOrderAmount().compareTo(BigDecimal.ZERO) <= 0) {
                ctx.interrupt("订单金额非法");
                return false;
            }
            return true;
        })
        // 阶段 2：风控合规校验（命中黑名单提前短路）
        .addStage(PipelineStage.ofConsumer("风控合规校验", ctx -> {
            ctx.recordStage("风控合规校验");
            if (Long.valueOf(9999L).equals(ctx.getUserId())) {
                ctx.interrupt("用户命中欺诈风险黑名单，禁止下单");
            }
        }))
        // 阶段 3：库存充足性校验（库存不足提前短路）
        .addStage("库存充足性检查", ctx -> {
            ctx.recordStage("库存充足性检查");
            if (ctx.getAvailableStock() < ctx.getBuyCount()) {
                ctx.interrupt("商品库存不足，剩余库存: " + ctx.getAvailableStock());
                return false;
            }
            return true;
        })
        // 阶段 4：营销优惠抵扣核销
        .addStage(PipelineStage.ofConsumer("营销优惠计算", ctx -> {
            ctx.recordStage("营销优惠计算");
            if (ctx.getOrderAmount().compareTo(new BigDecimal("100.00")) >= 0) {
                ctx.setDiscountAmount(new BigDecimal("20.00"));
            }
        }))
        // 统一阶段异常补偿钩子 (PipelineErrorHandler)：捕获阶段未受控异常，记录补偿回滚动作并保留原始因果链
        .setErrorHandler((stage, context, ex) -> {
            context.recordStage("异常补偿:" + stage.getName());
            log.warn("管道阶段 [{}] 抛出未受控异常，已执行前置资源补偿: {}", stage.getName(), ex.getMessage());
        })
        .build();

// 3. 执行管道并获取结构化结果
OrderPipelineContext ctx = new OrderPipelineContext();
ctx.setOrderNo("ORD202611070001");
ctx.setUserId(1001L);
ctx.setOrderAmount(new BigDecimal("200.00"));
ctx.setSkuCode("SKU-8888");
ctx.setBuyCount(2);
ctx.setAvailableStock(20);
PipelineResult result = orderPipeline.execute(ctx);

if (result.isSuccess()) {
    log.info("订单提单责任链全部放行，最终抵扣优惠: {}", ctx.getDiscountAmount());
} else if (result.isTerminated()) {
    log.warn("提单在阶段 [{}] 被短路中断: {}", result.getTerminatedStageName(), result.getInterruptReason());
} else {
    result.orThrow(); // 重新抛出阶段中未捕获的运行时异常
}
```

---

### 6.6 核心生产边界与非功能机制 (Production Boundary)

1. **重试风暴与退避抖动**：严禁裸无限重试，生产环境调用外部三方或跨微服务时必须显式配置 `maxAttempts`（建议 3 次以内）与最大退避上限 `maxDelay`；强烈建议开启 `jitter(true)`（Equal Jitter），防止大量并发下游超时后在同一时刻发起重试产生“惊群效应”打垮下游服务；
2. **内存有界与单机流控适用边界**：`SlidingWindowCounter` 与 `TokenBucketLimiter` 纯运行于 JVM 堆内存中，适用于单机防刷、单进程流量整形与保护本地关键受限资源；多实例集群环境下需配合分布式网关（如 Spring Cloud Gateway、Sentinel）或 Redis 门面；
3. **幂等异常与事务一致性**：`IdempotentException` 为受管业务异常，触发时在事务传播边界自动触发回滚；
4. **管道短路与确定性清理**：管道阶段发生受控中断或未捕获异常时，执行链立即短路返回 `PipelineResult`，调用方可依托 `auditTrail` 与 `terminatedStageName` 追溯问题根因并执行前置资源清理。

---

## 7. 通用原语与高性能数据结构工具套件

> 为未来扩展存储（Storage）、消息队列（MQ）、分布式任务调度（Job）、邮件短信及数据处理等功能模块提供统一的纯原生零外部依赖基础设施标准件。

### 7.1 通用线性树形与森林装配工具 (`TreeUtil`)

代码锚定样例：[`CoreDataAndTreeController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreDataAndTreeController.java)、[`CoreDataAndTreeControllerTest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/test/java/io/github/atengk/boot/sample/core/CoreDataAndTreeControllerTest.java)

商品类目树、组织架构树、权限菜单树等层级结构组装是企业业务极高频操作。传统嵌套递归循环的时间复杂度为 $O(N^2)$，在数据量膨胀时极易导致响应迟缓甚至深层调用栈溢出（StackOverflowError）。`TreeUtil` 坚持纯函数式设计，依托哈希辅助索引表执行两遍线性扫描，实现严格 $O(N)$ 极速装配，并原生支持多根谓词成林、递归深拷贝剪枝、先序深度优先展平、全链路面包屑寻路与终端叶子节点提取：

```java
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.core.util.TreeUtil;
import io.github.atengk.boot.sample.core.vo.CategoryNodeVO;

// 原始商品分类扁平数据集（平铺列表）
List<CategoryNodeVO> flatCategories = categoryService.listAllCategories();

// 1. 指定根父级 ID 组装标准商品类目树（O(N) 线性装配，空安全回写子集合）
List<CategoryNodeVO> categoryTree = TreeUtil.build(
        flatCategories,
        0L,                             // 根节点父 ID 标记（0L 表示顶级分类）
        CategoryNodeVO::getId,          // 当前节点 ID 提取函数
        CategoryNodeVO::getParentId,    // 父节点 ID 提取函数
        CategoryNodeVO::setChildren     // 子节点集合回写函数
);

// 2. 基于自定义谓词成林（适用于非固定 parentId、孤儿节点或复杂根规则森林）
List<CategoryNodeVO> forest = TreeUtil.buildForest(
        flatCategories,
        node -> node.getParentId() == null || node.getParentId() <= 0,
        CategoryNodeVO::getId,
        CategoryNodeVO::getParentId,
        CategoryNodeVO::setChildren
);

// 3. 递归条件剪枝过滤（保留命中文本的节点及其完整祖先链路，剪除无关分支；深拷贝防引用脏突变）
List<CategoryNodeVO> copyForFilter = JsonUtil.deepClone(categoryTree);
List<CategoryNodeVO> filteredTree = TreeUtil.filter(
        copyForFilter,
        node -> node.getName() != null && node.getName().contains("手机"),
        CategoryNodeVO::getChildren,
        CategoryNodeVO::setChildren
);

// 4. 将嵌套树形结构反向扁平展平为一维列表（深度优先先序遍历 DFS）
List<CategoryNodeVO> allNodes = TreeUtil.flatten(categoryTree, CategoryNodeVO::getChildren);

// 5. 探寻根节点到目标节点的完整链路（电商商品详情页面包屑导航：数码电脑 -> 智能设备 -> 5G智能手机）
List<CategoryNodeVO> breadcrumbs = TreeUtil.findPath(
        categoryTree,
        node -> "5G智能手机".equals(node.getName()),
        CategoryNodeVO::getChildren
);

// 6. 提取树形结构中的所有终端叶子类目（无子节点的末端商品品类）
List<CategoryNodeVO> leafCategories = TreeUtil.getLeafNodes(categoryTree, CategoryNodeVO::getChildren);
```

#### 核心生产边界与非功能语义
- **$O(N)$ 线性时间复杂度保障**：第一遍扫描哈希分组归类，第二遍扫描回写子列表，无论节点数据量多大均维持线性执行耗时，彻底消除 $O(N^2)$ 嵌套循环性能隐患；
- **空安全与保底集合返回**：入参为空集合或无匹配根节点时保底返回 `Collections.emptyList()`，无子节点的节点自动回写空列表，彻底杜绝下游前端与业务调用产生空指针异常（NPE）；
- **深拷贝剪枝防污染不变量**：`TreeUtil.filter` 会就地重构满足条件的子节点列表；在业务流转中若需复用原始树引用，强烈推荐结合 `JsonUtil.deepClone` 深度克隆后再行剪枝，防御多线程并发脏读或视图状态污染。

### 7.2 Spring 容器静态门面 (`SpringUtil`)
在非受管 POJO、静态工具类或异步闭包中安全获取 Spring Bean、环境变量与发布事件：
```java
import io.github.atengk.boot.core.util.SpringUtil;

// 1. 获取已注册的 Bean
UserService userService = SpringUtil.getBean(UserService.class);
DataSource dataSource = SpringUtil.getBean("dataSource", DataSource.class);

// 2. 读取配置属性与环境环境
String port = SpringUtil.getProperty("server.port", "8080");
Integer timeout = SpringUtil.getProperty("rpc.timeout", Integer.class, 3000);
String activeProfile = SpringUtil.getActiveProfile();
boolean isDev = SpringUtil.isDev(); // 是否开发环境
boolean containsUserBean = SpringUtil.containsBean("userService");
Integer serverPort = SpringUtil.getServerPort(); // 智能探测 Web 服务端口

// 3. 动态向容器注册单例 Bean
SpringUtil.registerBean("dynamicService", new CustomServiceImpl());

// 4. 发布应用事件
SpringUtil.publishEvent(new UserRegisteredEvent(userId));
```

### 7.3 强类型方法引用解析 (`LambdaUtil`)
纯 JDK 17 原生通过方法引用推导 JavaBean 字段名，告别易错的硬编码字符串属性名：
```java
import io.github.atengk.boot.core.util.LambdaUtil;

// 1. 标准 Getter 方法引用推导
String nameField = LambdaUtil.getFieldName(User::getName); // "name"
String ageField = LambdaUtil.getFieldName(User::getAge);   // "age"

// 2. boolean is 方法推导
String deletedField = LambdaUtil.getFieldName(User::isDeleted); // "deleted"

// 3. 连续大写缩写保护
String urlField = LambdaUtil.getFieldName(User::getURL); // "URL"

// 4. 手动/容器动态外置缓存参数配置（默认通过 CoreCacheInitializer 自动绑定）
LambdaUtil.configureCache(2048, Duration.ofHours(1));
```

#### 就近专属 YAML 配置 (`ateng.boot.core.cache.*`)
```yaml
ateng:
  boot:
    core:
      cache:
        default-max-capacity: 1024 # 受管 LRU 缓存默认最大容量（默认 1024）
        default-ttl: 30m           # 默认存活时间 TTL（强类型 Duration，默认 30m）
```

#### 核心生产边界与受管缓存治理
- **`SerializedLambda` 原生解析**：纯 JDK 原生通过反射写入与替换解析，无字节码增强依赖；
- **受管 LRU 缓存与外置配置自动绑定**：内部持有 `ConcurrentLruCache<String, String>` 缓存字段名推导结果。Spring 容器启动时，`CoreCacheInitializer` 自动读取 `ateng.boot.core.cache.default-max-capacity` 与 `default-ttl` 配置并通过 `LambdaUtil.configureCache` 注入，彻底防御反射解析在高频高基数字段下的 CPU 开销与内存泄漏。

### 7.4 内存零拷贝分批、流式切片消费与安全收集器 (`CollectionUtil`, `BatchSliceUtil` & `MoreCollectors`)

代码锚定样例：[`CoreDataAndTreeController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreDataAndTreeController.java)、[`CoreDataAndTreeControllerTest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/test/java/io/github/atengk/boot/sample/core/CoreDataAndTreeControllerTest.java)

在大数据量分页流转、批处理插入与流式计算场景中，传统硬拆分集合往往伴随大量堆内存额外拷贝与频繁 GC；而 JDK 原生 `Collectors.toMap` 在遇到 Value 为 `null` 时会无脑抛出空指针异常，遇到重复 Key 时会抛出 `IllegalStateException`。`ateng-boot-core` 下沉纯原生集合强化标准套件：

```java
import io.github.atengk.boot.core.util.BatchSliceUtil;
import io.github.atengk.boot.core.util.CollectionUtil;
import io.github.atengk.boot.core.util.MoreCollectors;

// 1. 基于 subList 原生视图的零拷贝分批（防 OOM 批量流转与批处理落库）
List<OrderDTO> orders = orderService.queryPendingOrders();
List<List<OrderDTO>> batches = CollectionUtil.partition(orders, 500);
for (List<OrderDTO> batch : batches) {
    orderService.processBatchOrders(batch);
}

// 2. BatchSliceUtil 流式切片遍历消费与分批映射归约（语义化分批管道）
BatchSliceUtil.forEachSlice(orders, 500, batch -> {
    orderSyncService.pushToDataWarehouse(batch);
});
List<String> orderNos = BatchSliceUtil.mapSlice(orders, 500,
        batch -> batch.stream().map(OrderDTO::getOrderNo).toList());

// 3. 防 NPE 与防 DuplicateKey 的安全收集器（原生 Collectors.toMap 当 Value 为 null 时会抛出 NPE）
Map<Long, String> orderRemarkMap = orders.stream()
        .collect(MoreCollectors.toSafeMap(OrderDTO::getId, OrderDTO::getRemark));

// 4. 基于属性提取函数的 Stream.filter 去重谓词
List<OrderDTO> distinctOrders = orders.stream()
        .filter(MoreCollectors.distinctByKey(OrderDTO::getOrderNo))
        .collect(Collectors.toList());
```

#### 核心生产边界与非功能语义
- **零内存分配视图切片**：`CollectionUtil.partition` 与 `BatchSliceUtil.slice` 100% 依托 `List.subList` 原生视图实现，切片过程零额外对象拷贝，彻底防御海量数据分批引发的瞬态内存暴涨与 OOM；
- **空安全与保底返回**：原始列表为空集合或 `null` 时返回不可变空集合，切片大小非法（$\le 0$）时立即抛出语义化 `IllegalArgumentException` 快速失败；
- **Null-Tolerant Map 收集契约**：`MoreCollectors.toSafeMap` 原生兼容 `null` 值映射，并在遇到重复 Key 时执行幂等保留后项策略，消除生产级异常。

### 7.5 自动实例化反射拷贝与非空合并 (`BeanUtil`)

代码锚定样例：[`CoreDataAndTreeController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreDataAndTreeController.java)、[`CoreDataAndTreeControllerTest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/test/java/io/github/atengk/boot/sample/core/CoreDataAndTreeControllerTest.java)

基于 Spring `BeanUtils` 原生能力，提供强类型安全的单实体自动实例化拷贝、集合批量拷贝与 PATCH 增量非空覆盖原语：

```java
import io.github.atengk.boot.core.util.BeanUtil;

// 1. 单实体自动实例化拷贝（目标类型须具备无参构造方法，空安全入参返回 null）
UserVO vo = BeanUtil.copy(userEntity, UserVO.class);

// 2. 列表批量拷贝（源集合为空时保底返回不可变空集合 Collections.emptyList()）
List<UserVO> voList = BeanUtil.copyList(userEntityList, UserVO.class);

// 3. 局部非空增量合并（严格遵循 void copyIgnoreNull(Object source, Object target) 签名契约）
// 仅用 patchDTO 中非 null 的属性覆盖 existEntity，已有字段完整保留，特别适合 HTTP PATCH 局部更新
BeanUtil.copyIgnoreNull(patchDTO, existEntity);
```

#### 核心生产边界与非功能语义
- **`copyIgnoreNull` 签名一致性与原位覆盖契约**：方法签名严格为 `void copyIgnoreNull(Object source, Object target)`，底层依托 `BeanWrapperImpl` 动态扫描并提取 `source` 对象中全部为 `null` 的属性名数组，并在调用 Spring `BeanUtils.copyProperties` 时作为 `ignoreProperties` 传入，直接原位更新 `target` 实例，严禁产生冗余中间实例；
- **构造异常转译防护**：当目标类缺失公有无参构造方法或反射受阻时，底层主动捕获异常并转译为带有清晰上下文的 `IllegalArgumentException`，严禁让反射原始受检异常击穿模块边界。

### 7.6 路径穿越安全清洗、隐性垃圾过滤与容量格式化 (`FileUtil`)
```java
import io.github.atengk.boot.core.util.FileUtil;
import java.nio.file.Path;
import java.util.List;

// 1. 防御路径穿越攻击（彻底消除 ../ 与空字符路径穿越漏洞）
String cleanName = FileUtil.cleanFilename("../../etc/passwd"); // "passwd"
String safeDoc = FileUtil.cleanFilename("report\0.pdf");        // "report.pdf"

// 2. 操作系统隐性垃圾文件检测与过滤（识别 .DS_Store, desktop.ini, Thumbs.db, __MACOSX 等）
boolean isJunk = FileUtil.isSystemJunkFile(Path.of(".DS_Store")); // true
List<Path> validPaths = FileUtil.filterValidPaths(allUploadedPaths); // 自动排除系统垃圾文件

// 3. 安全子路径解析与路径穿越逃逸防御（如果子路径试图逃出 baseDir 则抛出 IllegalArgumentException）
Path safeSubPath = FileUtil.resolveSafePath(baseStorageDir, "uploads/avatar.png");

// 4. 扩展名与主文件名提取（统一转小写）
String ext = FileUtil.getExtName("archive.tar.gz"); // "gz"
String base = FileUtil.getBaseName("avatar.png");   // "avatar"

// 5. 字节容量人类可读格式化
String size1 = FileUtil.formatSize(1536);          // "1.50 KB"
String size2 = FileUtil.formatSize(10485760);       // "10.00 MB"
String size3 = FileUtil.formatSize(2684354560L);    // "2.50 GB"

// 6. 安全有界输入流读取（探测超限立即抛出异常，防 OOM 内存攻击）
byte[] safeBytes = FileUtil.readNBytesSafe(inputStream, 1024 * 1024); // 最多读取 1MB

// 7. 创建 JVM 退出自动物理销毁的安全临时文件
File tempFile = FileUtil.createTempFile("export-task-", ".xlsx");
```

#### 核心生产边界与目录逃逸防御
- **多平台隐性垃圾识别 (`isSystemJunkFile`)**：针对 Windows（`desktop.ini`、`Thumbs.db`）、macOS（`.DS_Store`、`__MACOSX`）及临时文件隐性特征进行快速判定，配合 `filterValidPaths` 提供上传目录清洗与压缩包解压过滤；
- **目录逃逸刚性拦截 (`resolveSafePath`)**：通过 `baseDir.resolve(subPath).normalize()` 解析规范化绝对路径，并严格校验 `resolvedPath.startsWith(baseDir.normalize())`。若解析结果逃逸至根目录之外，立即抛出带清晰定位的 `IllegalArgumentException`，彻底阻断越权文件读写。

### 7.7 命名线程工厂标准件 (`NamedThreadFactory`)
纯 JDK 17 原生实现，为受管线程池（如 `ThreadPoolTaskExecutor` 或需传入 `ThreadFactory` 的第三方 SDK 内部调度器）提供统一前缀、自增序号、守护线程属性与未捕获异常防护，彻底消除线上线程转储 (`jstack`) 中无意义的 `pool-N-thread-M` 命名（业务并发池仍统一通过 第 5 章受管线程池装配，严禁在业务代码中使用 `Executors` 创建野线程）：
```java
import io.github.atengk.boot.core.concurrent.NamedThreadFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

// 1. 装配命名受管线程池（线程名依次为 order-worker-1、order-worker-2、order-worker-3）
ThreadPoolTaskExecutor workerExecutor = new ThreadPoolTaskExecutor();
workerExecutor.setCorePoolSize(8);
workerExecutor.setMaxPoolSize(16);
workerExecutor.setQueueCapacity(200);
workerExecutor.setThreadFactory(new NamedThreadFactory("order-worker"));
workerExecutor.initialize();

// 2. 创建带有未捕获异常处理器的守护线程工厂（用于接入第三方 SDK 回调调度）
NamedThreadFactory daemonFactory = new NamedThreadFactory("mq-pull", true, (thread, ex) -> {
    log.error("线程 [{}] 发生未捕获致命异常: ", thread.getName(), ex);
});
```

### 7.8 操作审计标准契约 (`OperateLogModel` & `OperateTypeEnum`)

#### 场景痛点与特性
在全栈开发与分布式审计场景中，操作日志流转通常涉及 Web 切面拦截、MQ 消息异步削峰、领域事件分发以及持久层（MySQL / Elasticsearch / ClickHouse）消费落库。
若各子系统或分层自行定义散落的 Map 或不规范 POJO，极易导致字段命名割裂、操作动作歧义、Jackson 序列化 `@class` 漏洞污染以及缺失租户和全链路 TraceId 透传。
`ateng-boot-core` 下沉通用审计元数据标准契约：
- **标准枚举与统一契约接入**：`OperateTypeEnum` 实现 `IBaseEnum<Integer>` 强类型契约，集中收敛 11 种通用操作动作（`OTHER(0)`、`INSERT(1)`、`UPDATE(2)`、`DELETE(3)`、`QUERY(4)`、`EXPORT(5)`、`IMPORT(6)`、`LOGIN(7)`、`LOGOUT(8)`、`GRANT(9)`、`CLEAN(10)`），`getLabel()` 委托返回 `description` 并完整保留 `getCode()` / `getDescription()` / `of(code)` / `@JsonCreator fromValue(value)` 向后兼容（JSON 序列化维持枚举常量名），无缝对接 `EnumUtil`、`@InEnum` 与 `ateng-boot-web` `EnumDictionaryRegistry`（扫描 `io.github.atengk.boot.core.audit` 自动注册别名 `operateType`）；
- **全要素结构化元数据**：`OperateLogModel` 覆盖全链路追踪（`traceId`）、多租户（`tenantId`）、操作人（`userId`, `userName`, `originalUserId`）、功能模块与描述（`module`, `description`）、网络与客户端端点（`requestMethod`, `requestUrl`, `clientIp`, `userAgent`, `browser`, `os`, `operateLocation`）、出入参摘要（`requestParams`, `responseResult`）、执行度量（`status`, `costTime`, `errorMsg`）、扩展字典（`extra`）与时间戳（`operateTime`）；
- **语法糖与无失真序列化**：提供 `isSuccess()` 语法糖判定（`status == 0`，标配 `@JsonIgnore` 防派生字段污染），支持 `addExtra(k, v)` 便捷链式扩展，100% 适配 Jackson 规范序列化与未知属性容错。

#### 核心代码范式
```java
import io.github.atengk.boot.core.audit.OperateLogModel;
import io.github.atengk.boot.core.audit.OperateTypeEnum;
import io.github.atengk.boot.core.model.OptionItem;
import io.github.atengk.boot.core.util.EnumUtil;
import io.github.atengk.boot.core.util.JsonUtil;

import java.time.LocalDateTime;
import java.util.List;

// 1. 构建结构化操作审计日志模型
OperateLogModel logModel = OperateLogModel.builder()
        .traceId("c8a14b0365734fb4864f7bdf753b890a")
        .tenantId("tenant-001")
        .userId("user-10001")
        .userName("张三")
        .module("用户管理")
        .operateType(OperateTypeEnum.INSERT)
        .description("新增系统用户")
        .requestMethod("POST")
        .requestUrl("/api/users")
        .clientIp("192.168.1.100")
        .userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/126.0.0.0")
        .browser("Chrome")
        .os("Windows")
        .operateLocation("中国北京北京")
        .requestParams("{\"username\":\"zhangsan\"}")
        .responseResult("{\"code\":200,\"msg\":\"操作成功\"}")
        .status(0)
        .costTime(28L)
        .operateTime(LocalDateTime.now())
        .build();

// 2. 便捷链式追加自定义扩展业务要素
logModel.addExtra("browser", "Chrome")
        .addExtra("os", "Windows 11");

// 3. 语法糖判定
if (logModel.isSuccess()) {
    log.info("操作成功执行");
}

// 4. 纯净序列化与反序列化（零 @class 污染，时间格式自动对齐）
String json = JsonUtil.toJsonString(logModel);
OperateLogModel parsed = JsonUtil.parseObject(json, OperateLogModel.class);

// 5. 接入通用枚举契约：一键生成 11 项下拉选项列表
List<OptionItem<Integer>> operateOptions = EnumUtil.toOptions(OperateTypeEnum.class);
```

### 7.9 原生日期时间互转与跨度计算门面 (`DateTimeUtil`)

#### 场景痛点与特性
Java 8 引入 JSR-310（`java.time`）后，企业老代码库或外部驱动（如 JDBC、旧版 SDK）仍大量充斥 `java.util.Date` 与毫秒时间戳。
开发者在 `LocalDateTime`、`LocalDate`、`Date` 与时间戳之间互转时，常因忽略时区（`ZoneId`）、纳秒与毫秒换算失真或未防 null 产生 NPE。
`DateTimeUtil` 坚持 100% 纯 JDK 17 原生封装，坚决杜绝 `joda-time` 或第三方全量包：
- **三向安全无损互转**：支持 `LocalDateTime`、`LocalDate`、`Date` 与毫秒时间戳多向自由互转，默认绑定系统时区，严格防范 null 崩溃；
- **天首天尾起止计算**：提供 `beginOfDay`（00:00:00.000000000）与 `endOfDay`（23:59:59.999999999），支持 `LocalDateTime`、`LocalDate` 与 `Date`，涵盖今日开箱即用快捷语法糖；
- **标准化格式化与解析**：内置 `DatePattern` 标准格式串（`yyyy-MM-dd HH:mm:ss` 与 `yyyy-MM-dd`），支持自定义 Pattern 与预编译 `DateTimeFormatter`；
- **多维度跨度计算**：提供 `betweenDays`、`betweenHours`、`betweenMinutes`、`betweenSeconds`、`betweenMillis`、`betweenDuration` 与 `betweenPeriod`，缺省入参防御保底返回 0。

#### 核心代码范式
```java
import io.github.atengk.boot.core.util.DateTimeUtil;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Date;

// 1. 无损互转（自动绑定系统默认时区）
Date date = DateTimeUtil.toDate(LocalDateTime.now());
LocalDateTime ldt = DateTimeUtil.toLocalDateTime(date);
Long epochMilli = DateTimeUtil.toEpochMilli(ldt);
LocalDate localDate = DateTimeUtil.toLocalDate(epochMilli);

// 2. 天首天尾起止（提供纳秒级 endOfDay、SQL 毫秒级防进位 endOfDayMillis、秒级 endOfDaySeconds 与季度起止）
LocalDateTime dayStart = DateTimeUtil.beginOfDay(ldt);              // 2026-10-18T00:00:00
LocalDateTime dayEnd = DateTimeUtil.endOfDay(ldt);                  // 2026-10-18T23:59:59.999999999
LocalDateTime dayEndMillis = DateTimeUtil.endOfDayMillis(ldt);      // 2026-10-18T23:59:59.999 (MySQL DATETIME(3) 防次日进位)
LocalDateTime dayEndSeconds = DateTimeUtil.endOfDaySeconds(ldt);    // 2026-10-18T23:59:59 (MySQL DATETIME(0) 安全截止)
LocalDateTime quarterStart = DateTimeUtil.beginOfQuarter(ldt);      // 2026-10-01T00:00:00
LocalDateTime quarterEnd = DateTimeUtil.endOfQuarter(ldt);          // 2026-12-31T23:59:59.999999999
Date todayStart = DateTimeUtil.beginOfTodayDate();

// 3. 标准格式化与解析
String str = DateTimeUtil.format(ldt); // "2026-10-18 20:15:30"
LocalDateTime parsed = DateTimeUtil.parseDateTime(str);

// 4. 时间跨度计算
long days = DateTimeUtil.betweenDays(ldt, ldt.plusDays(3));       // 3
long hours = DateTimeUtil.betweenHours(ldt, ldt.plusHours(12));   // 12
Duration duration = DateTimeUtil.betweenDuration(ldt, ldt.plusMinutes(90)); // PT1H30M
```

### 7.10 高性能无锁安全随机标准件 (`RandomUtil`)

#### 场景痛点与特性
传统业务代码中频繁使用 `new Random()` 或 `Math.random()`，在高并发多线程争用下底层 CAS 种子自旋竞争导致吞吐断崖式下跌；而在需要定长短信验证码、指定区间闭合随机整数、随机抽样与洗牌时，容易写出边界越界、符号位溢出（如 `max == Integer.MAX_VALUE` 时加 1 溢出）或破坏原列表的脆弱代码。
`RandomUtil` 同时提供高性能无锁非敏感随机（`ThreadLocalRandom`）与密码学安全随机（`SecureRandom`）双轨 API：
- **密码学安全令牌与验证码 (`SecureRandom`，安全敏感场景首选)**：`secureTokenBase64Url(byteLen)` 生成无填充 Base64URL 高熵会话/CSRF/API 令牌；`secureRandomNumbers(len)`（`randomNumbers(len)` 默认直接委托）与 `secureRandomString(len)` / `secureRandomBytes(len)` / `secureRandomHex(len)` 生成防预测登录验证码与密钥材料；
- **无锁非敏感随机串 (`ThreadLocalRandom`，压测/模拟/抽样)**：`randomString(len)`、`randomStringLower(len)` / `randomStringUpper(len)`；
- **双向闭区间数值防溢出**：`randomInt(min, max)` 与 `randomLong(min, max)` 生成严格闭区间 `[min, max]` 数值，具备大小边界自动对调与 `Integer.MAX_VALUE` 防溢出保护；
- **防空抽样与无损洗牌**：`randomEle(list/array)` 单元素安全随机提取；`randomEles(list, count)` 无放回安全抽样（不破坏原列表）；`shuffle(list)` 就地打乱与 `shuffleNew(list)` 防变副本书写。

#### 核心代码范式
```java
import io.github.atengk.boot.core.util.RandomUtil;

import java.util.Arrays;
import java.util.List;

// 1. 密码学安全随机（登录短信验证码、重置密码 Token、防预测 API Key）
String secureSmsCode = RandomUtil.secureRandomNumbers(6);       // 基于 SecureRandom（randomNumbers(6) 等价委托）
String apiSecret = RandomUtil.secureRandomString(32);           // 32 位高熵安全随机串
String sessionToken = RandomUtil.secureTokenBase64Url(24);      // 24 字节无填充 Base64URL 令牌

// 2. 非安全场景无锁高性能随机（压测数据、非敏感编码）
String mockTag = RandomUtil.randomString(16);

// 3. 闭区间 [10, 50] 随机整数（自动防溢出与边界对调）
int randomInt = RandomUtil.randomInt(10, 50);

// 4. 列表随机抽样（防 NPE 与空列表，无放回抽样）
List<String> users = Arrays.asList("Alice", "Bob", "Charlie", "David");
String winner = RandomUtil.randomEle(users);            // 随机抽取 1 人
List<String> luckyTwo = RandomUtil.randomEles(users, 2); // 随机抽取 2 人（不重复）

// 5. 列表无损洗牌打乱（返回新副本，不破坏原列表顺序）
List<String> shuffled = RandomUtil.shuffleNew(users);
```

### 7.11 高性能纳秒级任务秒表与函数剖析 (`StopWatch`)

#### 场景痛点与特性
复杂的批处理任务、长事务链路或排查接口性能瓶颈时，传统手工打印 `System.currentTimeMillis()` 充斥散落冗余减法计算代码且精度仅达毫秒级。
`StopWatch` 坚持纯原生无重型依赖：
- **纳秒级高精度统计**：依托 `System.nanoTime()` 实现纳秒级高精度耗时测算；
- **多分段任务阶梯监控**：支持 `start("taskName")` 与 `stop()` 分步阶梯记录，计算分段绝对耗时与全链路耗时百分比（`%`）；
- **可视化美化报告输出**：`prettyPrint()` 生成格式对齐的标准表格文本，清晰呈现实测耗时与占比；
- **函数式闭包极简测量**：提供 `measureMillis(Runnable)`、`measure(Supplier<T>)` 与 `measureNanos` 静态辅助门面，一行代码测算耗时并返回结果。

#### 核心代码范式
```java
import io.github.atengk.boot.core.util.StopWatch;
import io.github.atengk.boot.core.model.Pair;

// 1. 阶梯分段任务秒表
StopWatch sw = new StopWatch("orderProcess");
sw.start("1.验证参数");
Thread.sleep(10);
sw.stop();

sw.start("2.落库持久化");
Thread.sleep(20);
sw.stop();

// 输出美化分析报告
log.info("\n{}", sw.prettyPrint());

// 2. 函数式闭包一行测算耗时与结果
Pair<UserVO, Long> result = StopWatch.measure(() -> userService.queryUserDetail(1001L));
log.info("查询耗时: {} ms, 用户: {}", result.right(), result.left().getName());
```

### 7.12 纯原生强类型安全转换门面 (`ConvertUtil`)

#### 场景痛点与特性
从 JSON 反序列化字典、外部 RPC、HTTP 参数或环境变量中读取数据时，常常遇到 `Object` 到 `Long`、`Integer`、`BigDecimal`、`Boolean` 的类型转换。直接进行 `(Long) obj` 强转在类型稍有不匹配时引发 `ClassCastException`，调用 `Long.parseLong` 遇空或非法字符直接抛出 `NumberFormatException`。
`ConvertUtil` 提供纯原生安全转换：
- **安全强转与默认值保底**：支持 `toLong(obj, defaultVal)`、`toInt`、`toBoolean`、`toDouble`、`toBigDecimal` 等，遇 `null`、空白或格式异常安全返回指定兜底值，彻底消除运行时空指针与类型转换异常；
- **强类型集合安全解包**：提供 `toList(obj, elementType)` 与 `toSet(obj, elementType)`，兼容数组、集合及迭代器对象的安全类型转换。

#### 核心代码范式
```java
import io.github.atengk.boot.core.util.ConvertUtil;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

// 1. 安全数值转换（容错字符串、Double、浮点数与异常输入）
Long userId = ConvertUtil.toLong("9876543210", 0L);
Integer port = ConvertUtil.toInt("8080", 8080);
Boolean active = ConvertUtil.toBoolean("true", false);
BigDecimal amount = ConvertUtil.toBigDecimal("99.95", BigDecimal.ZERO);

// 2. 强类型集合与 Set 解包（全面兼容数组、Collection、Iterable 与 Iterator）
Iterable<String> rawTagIterable = List.of("vip", "finance", "vip");
List<String> tagList = ConvertUtil.toList(rawTagIterable, String.class);
Set<Long> roleIdSet = ConvertUtil.toSet(List.of(101L, 102L, 101L), Long.class);
Set<Object> untypedSet = ConvertUtil.toSet(rawTagIterable.iterator());
```

### 7.13 异常深度分析、因果追溯与有界堆栈截断 (`ExceptionUtil`)

#### 场景痛点与特性
在多层抽象、中间件转译或 RPC 远程调用场景中，真实根因异常常被多层 `NestedServletException` 或 `UndeclaredThrowableException` 嵌套包裹。同时在持久化错误日志或向外输出时，未经截断的全量堆栈极易撑爆数据库字段或日志采集缓冲区。
`ExceptionUtil` 提供稳健的异常分析能力：
- **最深层根本原因 (Root Cause) 因果回溯**：`getRootCause(t)` 递归下钻提取深层根本原因，内置循环引用因果链（Cyclic Cause）检测，绝不发生死循环；
- **自解释消息提取**：`getMessage(t)` 当异常未设置 message 时安全回退为其全限定类名，杜绝返回空串；
- **安全有界堆栈序列化**：`stackTraceToString(t, maxLen)` 将异常堆栈转为字符串，超过最大长度时优雅截断并追加 `... [truncated]` 标记，防持久化与告警风暴撑爆。

#### 核心代码范式
```java
import io.github.atengk.boot.core.util.ExceptionUtil;

try {
    orderService.submitOrder();
} catch (Throwable e) {
    // 1. 递归提取最深层真实根因
    Throwable rootCause = ExceptionUtil.getRootCause(e);
    String rootMsg = ExceptionUtil.getMessage(rootCause); // 如 "连接池已被耗尽"

    // 2. 有界堆栈序列化（限制最大 2000 字符，超长优雅截断）
    String safeTrace = ExceptionUtil.stackTraceToString(e, 2000);
    log.error("订单提交失败，根因: {}, 堆栈: {}", rootMsg, safeTrace);
}
```

### 7.14 纯原生高性能十六进制编解码 (`HexUtil`)

#### 场景痛点与特性
安全加解密、校验和计算、消息签名及硬件通信中需要频繁在二进制字节数组与十六进制字符串之间互转。传统代码常引入第三方全量包，或手写循环导致前导零丢失或大小写混乱。
`HexUtil` 基于 **JDK 17 原生 `HexFormat`** 提供纯原生高吞吐实现：
- **零外部依赖与高吞吐**：100% 依托 JDK 17 `java.util.HexFormat`，消除 Commons-Codec 或 Hutool 依赖；
- **前导零严格对齐与大小写可控**：`encodeHex(bytes)` 默认小写，支持 `encodeHex(bytes, toLowerCase)`；
- **奇偶长度与非法字符安全校验**：`decodeHex(hexStr)` 自动清洗两端空白，遇到非 Hex 字符或奇数长度严密抛出 `IllegalArgumentException` 快速失败。

#### 核心代码范式
```java
import io.github.atengk.boot.core.util.HexUtil;
import java.nio.charset.StandardCharsets;

byte[] bytes = "AtengBoot2026".getBytes(StandardCharsets.UTF_8);

// 1. 编码为小写十六进制字符串
String hexStr = HexUtil.encodeHex(bytes); // "4174656e67426f6f7432303236"

// 2. 解码还原为原始二进制字节
byte[] decoded = HexUtil.decodeHex(hexStr);
String text = new String(decoded, StandardCharsets.UTF_8); // "AtengBoot2026"
```

### 7.15 纯原生高性能通用字符串算法 (`StringUtil`)

#### 场景痛点与特性
实体与数据库字段映射、DTO 属性生成及文本清洗中，下划线与驼峰命名转换极其频繁。`StringUtil` 坚持纯原生字符扫描：
- **纯原生字符状态机互转**：`toCamelCase(str)`（如 `"user_profile_name"` -> `"userProfileName"`）与 `toUnderlineCase(str)`（如 `"userProfileName"` -> `"user_profile_name"`），彻底杜绝正则替换的内存拷贝与 CPU 损耗；
- **安全文本截断与敏感探测**：`truncate(str, maxLen)` 优雅截断超长字符串并追加省略标记；`containsAny(str, testStrs)` 与 `containsIgnoreCase` 提供高效子串包含探针。

#### 核心代码范式
```java
import io.github.atengk.boot.core.util.StringUtil;

// 1. 驼峰与下划线风格双向互转
String camel = StringUtil.toCamelCase("user_profile_name"); // "userProfileName"
String snake = StringUtil.toUnderlineCase("userProfileName"); // "user_profile_name"

// 2. 安全文本截断（超长时自动保留前缀并截断）
String truncated = StringUtil.truncate("这是一个非常长的业务备注文本超过了阈值", 10);
```

### 7.16 纯原生有界 LRU 缓存容器 (`ConcurrentLruCache`)

代码锚定样例：[`CoreDataAndTreeController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreDataAndTreeController.java)、[`CoreDataAndTreeControllerTest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/test/java/io/github/atengk/boot/sample/core/CoreDataAndTreeControllerTest.java)

#### 场景痛点与特性
在高性能中间件底座与多租户业务系统中，若直接使用缺乏容量上限防护的 `ConcurrentHashMap` 缓存动态租户配额、SpEL 解析树或认证令牌，在遭遇高基数海量请求时极易导致无界内存膨胀甚至 OOM 宕机。`ateng-boot-core` 下沉纯原生高性能并发有界缓存标准件：
- **纯 JDK 17 原生零臃肿**：依托 `HashMap` 索引 + 自维护 O(1) 双向链表 + `ReentrantLock` 构建，无任何第三方缓存包引入；
- **容量上限与访问热度自动淘汰**：达到最大容量阈值时自动以 LRU 策略淘汰最久未访问条目，杜绝内存泄漏；
- **单调时钟 TTL 与条目级独立过期**：内部采用 `System.nanoTime()` 单调时钟判定过期（免疫 NTP 系统时钟回拨导致的缓存永不过期或批量提前雪崩），同时支持默认 TTL 与条目级独立 TTL（`put(key, value, ttl)`）；
- **按 Key 分段 Single-Flight 防击穿与淘汰监听器**：`computeIfAbsent` 在全局缓存锁**外部**按 Key 维度协调单飞加载，防止慢回源阻塞其他不相关 Key 的读写；支持注册 `EvictionListener<K, V>` 在容量淘汰或过期移除后于**锁外安全回调**关闭资源或上报监控。

#### 就近专属 YAML 配置
```yaml
ateng:
  boot:
    core:
      cache:
        # LRU 缓存默认最大条目容量（无量纲整型，默认 1024，防无界内存膨胀与 OOM）
        default-max-capacity: 1024
        # LRU 缓存条目存活时间 TTL（强类型 Duration 格式，支持 30m, 1h 等，默认 30m；为 null 或 0 表示永不过期）
        default-ttl: 30m
```

#### 核心代码范式（多租户配额与流控缓存演进）
```java
import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.sample.core.vo.TenantQuotaVO;

import java.time.Duration;

// 1. 构造容量上限为 2、条目 TTL 为 30 分钟的有界租户配额缓存
ConcurrentLruCache<String, TenantQuotaVO> tenantCache = new ConcurrentLruCache<>(2, Duration.ofMinutes(30));

// 2. 写入初始租户配额数据
tenantCache.put("tenant-standard-001", new TenantQuotaVO("tenant-standard-001", "标准企业租户", 200, 50));
tenantCache.put("tenant-enterprise-002", new TenantQuotaVO("tenant-enterprise-002", "旗舰企业租户", 500, 120));

// 3. 读取条目自动刷新访问热度（使 tenant-enterprise-002 成为最久未访问条目）
TenantQuotaVO standardTenant = tenantCache.get("tenant-standard-001");

// 4. 写入超限新条目，自动触发容量淘汰最久未访问条目 (tenant-enterprise-002)
tenantCache.put("tenant-vip-003", new TenantQuotaVO("tenant-vip-003", "VIP尊享租户", 1000, 0));
boolean hasEnterpriseTenant = tenantCache.containsKey("tenant-enterprise-002"); // false (已被物理淘汰出内存)
boolean hasStandardTenant = tenantCache.containsKey("tenant-standard-001");     // true (命中保留)

// 5. 条目级独立 TTL 写入与按 Key 分段 Single-Flight 并发防击穿计算
tenantCache.put("tenant-promo-005", new TenantQuotaVO("tenant-promo-005", "活动临时租户", 300, 0), Duration.ofSeconds(60));
TenantQuotaVO computedTenant = tenantCache.computeIfAbsent(
        "tenant-computed-004",
        id -> new TenantQuotaVO(id, "动态计算算力租户", 800, 0)
);

// 6. 可选淘汰监听器（在锁外安全回调，严防死锁并隔离监听器异常）
ConcurrentLruCache<String, TenantQuotaVO> observableCache = new ConcurrentLruCache<>(
        64, Duration.ofMinutes(15), (key, value, cause) -> log.debug("缓存淘汰: key={}, cause={}", key, cause));
```

#### 核心生产边界与非功能语义
- **锁粒度与防御性释放铁律**：内部写操作与访问热度调整采用独占 `ReentrantLock` 保护，并在 `finally` 块中通过状态判断范式可靠释放锁，严禁产生锁泄露；
- **内存防溢出与容量刚性约束**：写入超限时按双向链表头尾 O(1) 弹出最久未访问节点，严格保障当前容器实际大小永不超越 `maxCapacity`，彻底杜绝单机内存无界雪崩；
- **惰性清理与主动回收协同**：读取与写入时顺带触发过期探测；必要时可定时调度 `cleanUp()` 进行主动巡检，释放无效条目内存。

### 7.17 安全受限 SpEL 表达式求值门面与 AST 缓存 (`SpelUtil`)

代码锚定样例：[`CoreDataAndTreeController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreDataAndTreeController.java)、[`CoreDataAndTreeControllerTest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/test/java/io/github/atengk/boot/sample/core/CoreDataAndTreeControllerTest.java)

#### 场景痛点与特性
在分布式锁动态 Key 计算、操作审计占位符求值与业务规则解析中，直接使用 SpEL 默认配置极易触发高危 RCE 注入漏洞（如恶意反射调用 `Runtime.exec`）；且高频重复解析表达式会导致严重 CPU 尖刺与 GC 压力。
`SpelUtil` 提供跨中间件通用的安全受限表达式求值门面：
- **安全沙箱 (防 RCE) 与抗 DoS 守卫 (`EvaluationOptions`)**：默认采用 `SimpleEvaluationContext.forReadOnlyDataBinding()` 严格阻断类型加载（`T(...)`）、构造器与任意实例方法调用；同时内置 `EvaluationOptions` 限制最大表达式长度（默认 `512` 字符）、AST 最大深度（默认 `32`）、AST 节点数（默认 `128`）、集合投影/筛选嵌套深度（默认 `2`）并禁用 `matches` 正则 ReDoS、幂运算放大与写操作，彻底防御恶意表达式引发的 CPU/栈溢出 DoS；
- **AST 编译 LRU 缓存**：内部组合容量 1024 的 `ConcurrentLruCache<String, Expression>`，消除高并发重复解析开销；
- **方法参数动态绑定**：基于 `DefaultParameterNameDiscoverer` 提取形参名，并同时支持 `#paramName` 与 `#p0`/`#a0` 别名解析；
- **显式可信逃生舱**：提供带显式安全警示的 `evaluateTrusted` 开放完整反射能力，满足受控管理台脚本的反射求值诉求。

#### 核心代码范式
```java
import io.github.atengk.boot.core.util.SpelUtil;

// 1. 基础算术与只读对象属性访问
Integer math = SpelUtil.evaluate("100 * 2 + 50", Integer.class); // 250
String userName = SpelUtil.evaluate("name", user, String.class);

// 2. 外部变量映射求值（同时支持 #user 变量名绑定与直接对象属性访问）
String varResult = SpelUtil.evaluate("#prefix + '-' + #seq", Map.of("prefix", "ORD", "seq", 9999), String.class);

// 3. 针对方法形参求值（形参名与 #p0/#a0 别名双向支持）
Method method = getClass().getMethod("demonstrateSpelEvaluation", Long.class, String.class, SampleUserDTO.class);
Object[] args = new Object[]{orderId, clientType, user};
String paramBinding = SpelUtil.evaluateMethod(method, args, "#orderId + ':' + #clientType + ':' + #user.name", String.class);
String positionalBinding = SpelUtil.evaluateMethod(method, args, "#p0 + '-' + #a1", String.class);

// 4. 防高危 RCE 注入拦截验证（恶意表达式被沙箱阻断并抛出 BusinessException 400）
try {
    SpelUtil.evaluate("T(java.lang.Runtime).getRuntime().exec('calc')");
} catch (Exception ex) {
    log.warn("SpEL 安全沙箱成功拦截恶意反射调用: {}", ex.getMessage());
}

// 5. 抗 DoS 显式安全选项求值 (EvaluationOptions：限制最大表达式长度与复杂度边界)
SpelUtil.EvaluationOptions strictOptions = SpelUtil.EvaluationOptions.builder()
        .maxExpressionLength(128)
        .build();
String guardedValue = SpelUtil.evaluate("#prefix + '-' + #seq",
        Map.of("prefix", "ORD", "seq", 9999), String.class, strictOptions);

// 6. AST 编译解析树缓存状态探测、动态调优与清理
int cacheSize = SpelUtil.getCacheSize();
SpelUtil.configureCache(2048, Duration.ofMinutes(45)); // 容器启动期由 CoreCacheInitializer 自动绑定配置
SpelUtil.clearCache();
```

#### 就近专属 YAML 配置 (`ateng.boot.core.cache.*`)
```yaml
ateng:
  boot:
    core:
      cache:
        default-max-capacity: 1024 # 受管 AST/反射 LRU 缓存默认最大容量（默认 1024）
        default-ttl: 30m           # 默认存活时间 TTL（强类型 Duration，默认 30m）
```

#### 核心生产边界与非功能语义
- **只读数据绑定防逃逸机制**：`SimpleEvaluationContext` 在解析期直接拒绝类型引用 `T(...)`、反射构造与非只读属性突变，将可能被黑客利用的 RCE 风险从底层彻底清零；
- **AST 解析缓存与防 OOM**：表达式字符串统一由内部受管 `ConcurrentLruCache` 纳管，解析语法错误立即转译为清晰的 `BusinessException(BAD_REQUEST)`，严禁未受控异常穿透；
- **配置外置化自动热绑定**：Spring 容器启动时，`CoreCacheInitializer` 自动读取 `ateng.boot.core.cache` 属性并通过 `SpelUtil.configureCache` 注入最大容量与存活 TTL，保障生产高并发环境下的缓存自适应；
- **可信逃逸舱边界审计**：非受信用户输入严禁调用 `evaluateTrusted`，该方法仅限系统内网白名单环境执行受信任脚本。

### 7.18 安全序列化门面、数值保真与脱敏安全深克隆 (`JsonUtil`, `NumericLongSerializer` & `deepClone`)
基于东八区、JSR-310 日期模块与零 `@class` 漏洞的生产级 Jackson 门面。提供上下文感知长整型转字符串支持（`NumericLongSerializer` 与 `ContextualLongToStringSerializer` 均继承 `StdScalarSerializer` 支持 `serializeWithType` 与整数 JSON Schema 访问器，原生兼容 `DefaultTyping` 多态类型标识及 Redisson `JsonJacksonCodec` 泛型缓存往返；`toJsonStringWithLongToString` / `createLongToStringObjectMapper()` 支持字段级 `@JsonFormat(shape = JsonFormat.Shape.NUMBER / NUMBER_INT)` 与 `@JsonSerialize(using = NumericLongSerializer.class)` 数值保真，确保 `Result.timestamp`、`PageResult` 分页要素、`PageQuery`、审计耗时行数、`ThreadPoolStatus.completedTaskCount` 与 `SnowflakeIdInfo` 非主键元数据始终输出 JSON `number`）、`byte[]` 二进制反序列化、容器与测试场景静态隔离复位（`JsonUtil.reset()`），并独家提供严格遵从 [ADR-0012](../docs/adr/0012-lifecycle-separated-data-security.md) “内存真明文”不变量的脱敏安全深克隆（`deepClone`），在内存中克隆对象时无条件抑制 `@FieldSensitive` 打码序列化器，彻底消除掩码星号污染业务层与持久层的隐患：

代码锚定样例：[`CoreDataAndTreeController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreDataAndTreeController.java)（`POST /sample/core/data/json-and-bean`）、[`CoreContractController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreContractController.java)（`GET /sample/core/contract/numeric-long-demo`）、[`CoreDataProcessingScenarioService.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/service/CoreDataProcessingScenarioService.java)

```java
import com.fasterxml.jackson.core.type.TypeReference;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.JsonUtil;
import java.util.List;
import java.util.Map;

// 1. 标准强类型对象与 JSON / 二进制字节数组互转
String json = JsonUtil.toJsonString(userDto);
SampleUserDTO parsed = JsonUtil.parseObject(json, SampleUserDTO.class);

byte[] userBytes = JsonUtil.toJsonBytes(List.of(userDto));
List<SampleUserDTO> parsedList = JsonUtil.parseList(userBytes, SampleUserDTO.class);

byte[] envelopeBytes = JsonUtil.toJsonBytes(Result.success(parsedList));
Result<List<SampleUserDTO>> parsedEnvelope = JsonUtil.parseObject(
        envelopeBytes, new TypeReference<Result<List<SampleUserDTO>>>() {});

byte[] metadataBytes = JsonUtil.toJsonBytes(Map.of("channel", "open-api", "version", "v2"));
Map<String, String> typedMap = JsonUtil.parseMap(metadataBytes, String.class, String.class);
Map<String, Object> rawMap = JsonUtil.parseMap(metadataBytes);

// 2. 防前端 53 位精度丢失转串（同时保留 Result/PageResult 与 @JsonFormat(Shape.NUMBER) 数值契约）
String webSafeJson = JsonUtil.toJsonStringWithLongToString(Result.success(userDto));

// 3. 内存脱敏安全深克隆（内存真明文保障）
SampleUserDTO clonedUser = JsonUtil.deepClone(userDto);
// clonedUser 获得完全独立的深拷贝对象，且手机号等敏感字段依然保持 100% 原始真实明文，绝不变成 "138****5678"

// 4. 容器定制与测试隔离复位（恢复默认受管 ObjectMapper）
// JsonUtil.reset();
```

### 7.19 纯 JDK 零依赖 User-Agent 解析与净化 (`UserAgentUtil` & `UserAgentInfo`)
遵循 [ADR-0011](../docs/adr/0011-zero-bloat-and-co-located-utilities.md) 严禁引入重型外部 UA 规则库原则，基于纯 JDK 17 有界线性扫描实现常见桌面/移动端浏览器、操作系统、设备类型（`Desktop`、`Mobile`、`Tablet`、`CLI`、`Bot`）识别，并在解析前强制过滤 ASCII 控制字符（`\r`、`\n`、`\t` 等）及截断超长头防 ReDoS 与日志注入；`null` 或未识别内容确定性返回 `"Unknown"`。

代码锚定样例：[`CoreSystemAndAuditController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreSystemAndAuditController.java)（`GET /sample/core/system/user-agent`）

```java
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.model.UserAgentInfo;
import io.github.atengk.boot.core.util.UserAgentUtil;

@GetMapping("/user-agent")
public Result<UserAgentInfo> parseUserAgent(
        @RequestParam(required = false) String ua,
        @RequestHeader(value = "User-Agent", required = false) String headerUa) {
    String targetUa = StringUtils.hasText(ua) ? ua : headerUa;
    return Result.success(UserAgentUtil.parse(targetUa));
}
```

### 7.20 框架与构件版本号运行时解析 (`VersionUtil`)
提供跨模块统一的无状态版本探测原语：当传入 Maven 坐标 `(groupId, artifactId)` 时，优先读取类路径内坐标专属 `META-INF/maven/<groupId>/<artifactId>/pom.properties`（可在 Fat JAR / Shade 重打包场景下规避主清单覆盖失真），缺失时平滑回退至 `Package.getImplementationVersion()`；同时支持单参数类清单探测、路径穿越坐标参数 Fail-Fast 拦截及 `VersionUtil.UNKNOWN_VERSION`（`"unknown"`）兜底返回。

代码锚定样例：[`CoreSystemAndAuditController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreSystemAndAuditController.java)（`GET /sample/core/system/framework-version`）、[`CoreSystemScenarioService.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/service/CoreSystemScenarioService.java)

```java
import io.github.atengk.boot.core.util.VersionUtil;

String coreVersion = VersionUtil.getVersionOrDefault(
        VersionUtil.class, "io.github.atengk", "ateng-boot-core", VersionUtil.UNKNOWN_VERSION);
String springBootVersion = VersionUtil.getVersionOrDefault(
        org.springframework.boot.SpringApplication.class, VersionUtil.UNKNOWN_VERSION);
String jacksonVersion = VersionUtil.getVersionOrDefault(
        com.fasterxml.jackson.databind.ObjectMapper.class,
        "com.fasterxml.jackson.core",
        "jackson-databind",
        VersionUtil.UNKNOWN_VERSION);
```

### 7.21 零依赖分通道防注入模板渲染 (`TemplateRenderUtil`)

#### 场景痛点与特性
多端通知、邮件模板与业务文案渲染场景中，各模块重复手写正则替换不仅容易产生嵌套二次插值漏洞与反射越权风险（如 `${user.class.classLoader}`），还缺乏针对邮件头、HTML、Markdown 与短信通道的差异化注入防护。`TemplateRenderUtil` 提供纯 JDK 17 单趟线性安全模板引擎：
- **严格安全边界锁定**：仅支持扁平命名占位符 `${var}`（`[a-zA-Z0-9_-]+`），彻底禁止 `.` 路径反射与 `$!{}` 默认裸输出指令；单趟前向扫描永不二次插值变量值，并提供有序变量提取 `extractVariables(template)` 与转义字面量 `\${var}`；
- **三态缺失策略 (`MissingVariableStrategy`)**：支持 `STRICT`（默认缺失/null 报错）、`EMPTY`（置空）与 `KEEP`（保留原占位符）；
- **五大分通道防注入转义 (`ChannelEscapeMode`)**：覆盖 `PLAIN_TEXT`、`EMAIL_HEADER`（默认拦截 `\r`/`\n`/`\0` 防 CRLF 注入，可通过 `RenderOptions.builder().rejectEmailHeaderCrlf(false)` 改为清洗空格）、`HTML`（实体转义防 XSS）、`MARKDOWN`（转义控制符、行首列表防护、危险协议链接净化与可选群提及中和）及 `SMS`（签名括号替换与控制换行清洗）。

#### 核心代码范式
代码锚定样例：[`TemplateRenderRequest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/dto/TemplateRenderRequest.java)、[`CoreDataAndTreeController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreDataAndTreeController.java)（`POST /sample/core/data/template-render`）、[`CoreDataProcessingScenarioService.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/service/CoreDataProcessingScenarioService.java)

```java
import io.github.atengk.boot.core.util.TemplateRenderUtil;
import io.github.atengk.boot.core.util.TemplateRenderUtil.ChannelEscapeMode;
import io.github.atengk.boot.core.util.TemplateRenderUtil.MissingVariableStrategy;

import java.util.Map;
import java.util.Set;

String template = "<p>您好 ${userName}，订单 ${orderNo} 状态：${status}</p>";
Set<String> vars = TemplateRenderUtil.extractVariables(template); // ["userName", "orderNo", "status"]

// HTML 防 XSS 转义 + 缺失变量保留原占位符
String html = TemplateRenderUtil.render(
        template,
        Map.of("userName", "<b>张三</b>", "orderNo", "ORD-20261209-01"),
        ChannelEscapeMode.HTML,
        MissingVariableStrategy.KEEP);

// Markdown 防控制符、危险协议（javascript:/data:）与 @all 提及注入
String md = TemplateRenderUtil.render(
        "工单告警：${msg}",
        Map.of("msg", "通知 @all 查看 [链接](javascript:alert(1)) *高危*"),
        ChannelEscapeMode.MARKDOWN);
```

---

## 8. 系统基线防卫、零 XML 工业级日志引擎与运行时诊断

### 场景痛点
1. **环境差异与时区漂移**：Docker 容器默认运行在 UTC 时区，或宿主机环境编码并非 UTF-8，导致持久化时间偏移 8 小时或中文乱码；
2. **网络无界挂死与网卡干扰**：JDK 默认网络连接与读取超时为 `-1`（无限等待），当下游网络抖动时导致工作线程全部悬挂在原生 Socket 读写上引发线程耗尽与雪崩；多网卡与云原生容器环境下宿主机物理 IP 常被 VMware/VirtualBox/Docker 等虚拟网卡误判劫持；
3. **日志 XML 维护灾难**：各微服务到处拷贝冗长脆弱的 `logback-spring.xml`，格式混乱且缺乏全链路 MDC `traceId` 注入与大小/时间双维度压缩切片分流策略；
4. **性能黑盒与慢调用**：线上核心业务偶发波动缺乏轻量方法级监控；Spring 容器冷启动缓慢，排查拖慢启动的底层 Bean 如同开盲盒；
5. **临时文件失控堆积与路径穿越风险**：报表流式导出或文件上传产生的临时文件散落各处，缺乏隔离命名与自动清理机制导致磁盘被撑爆，且未防范 `../` 路径穿越攻击；
6. **运维审计契约割裂与深层异常根因丢失**：各业务自行拼装 Map 审计，缺乏标准化 18 项全要素元数据契约与事件总线解耦；深层因果链在多层框架异常包装下丢失真实 Root Cause，且未经截断的堆栈撑爆日志库。

---

### 8.1 系统运行环境基线防卫与网络探测 (`SystemEnvironmentPostProcessor`, `NetUtil` & `CidrMatcher`)

代码锚定样例：[`CoreSystemAndAuditController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreSystemAndAuditController.java)、[`CoreSystemAndAuditControllerTest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/test/java/io/github/atengk/boot/sample/core/CoreSystemAndAuditControllerTest.java)

#### 核心机制与特性
在 Spring Boot 容器与日志系统初始化前，`SystemEnvironmentPostProcessor`（通过 Spring Boot 3.3 `META-INF/spring.factories` 的 `EnvironmentPostProcessor` 契约自动触发）按三阶段正交职责执行系统安全基线防卫：
1. **网络探测配置独立无条件绑定（与 `system.enabled` 解耦）**：无论 `ateng.boot.core.system.enabled` 设为 `true` 还是 `false`，均优先独立绑定 `ateng.boot.core.net.*`（首选 IP、首选网段与排除网卡规则）并刷新至 `NetUtil`；
2. **Headless 与网络通信防挂死超时（受 `system.enabled` 控制）**：激活 `java.awt.headless=true`（防御云原生容器无图形环境崩溃），并注入 `sun.net.client.defaultConnectTimeout=10000` 与 `sun.net.client.defaultReadTimeout=10000`（10 秒默认超时）杜绝底层网络无限悬挂；
3. **时区与编码校准防卫（受 `system.timezone-guard-enabled` 独立控制）**：将当前 JVM 默认时区校准为 `Asia/Shanghai`（可通过 `ateng.boot.core.system.timezone` 定制）并前置确保 `file.encoding=UTF-8`；当仅关闭 `timezone-guard-enabled=false` 时，跳过时区与编码校准，仍完整保留 Headless 与 Socket 10s 超时防卫；
4. **五级物理网卡 IPv4 决策链 (`NetUtil.getLocalIpv4()`)**：主动过滤回环、虚拟网卡（如 `vEthernet`、`docker0`、`flannel`、`cni0`、`wsl`、`vmnet`、`virtualbox`）及下线网卡，结合 UDP Socket Dummy Probe 嗅探系统默认出口物理 IP；
5. **纯 JDK 17 原生 CIDR 子网与白名单匹配 (`CidrMatcher`)**：依托位运算实现零外部依赖的 IPv4（如 `192.168.1.0/24`）与 IPv6（如 `fe80::/10`）CIDR 掩码匹配，0 DNS 解析开销，并提供反代端口安全剥离清洗 (`CidrMatcher.stripPort`)。

#### 就近专属 YAML 配置 (系统环境与网络通信)
```yaml
ateng:
  boot:
    core:
      # 系统运行环境基线防卫配置 (SystemProperties)
      system:
        # 是否启用系统环境防卫总开关（默认 true，为 false 时彻底熔断所有系统级干预）
        enabled: true
        # 默认校准时区标识（默认 Asia/Shanghai，支持 UTC 等合法 ZoneId）
        timezone: "Asia/Shanghai"
        # 是否开启时区、UTF-8 字符集与 JVM 底层网络超时防卫（默认 true）
        timezone-guard-enabled: true
        # 慢 Bean 初始化耗时诊断阈值（强类型 Duration，默认 500ms；设为 0 或 null 禁用）
        slow-bean-threshold: 500ms
        # 应用关闭时是否输出存活 Uptime 摘要（默认 true）
        shutdown-uptime-enabled: true
        # 应用停机时是否自动清理受管临时目录（默认 true）
        temp-dir-cleanup-enabled: true
        # 是否按当前进程 PID 对受管临时目录进行隔离（默认 false，保持 ${appName} 向后兼容；同机多实例部署建议设为 true，自动隔离为 ${appName}-pid-${pid}）
        temp-dir-isolate-by-pid: false

      # 网络通信与网卡探测配置 (NetProperties)
      net:
        # 首选固定 IP（逃生舱模式，非空时最高优先级直接采用）
        preferred-ip: ""
        # 首选网段列表（支持通配符如 192.168.3.* 或 CIDR 格式如 192.168.3.0/24）
        preferred-networks:
          - "192.168.3.*"
        # 自定义排除网卡名称列表（支持通配符如 VirtualBox.* 或正则，同时匹配逻辑名与显示名）
        ignored-interfaces:
          - "VirtualBox.*"
          - "Sangfor.*"
```

#### 核心代码范式
```java
import io.github.atengk.boot.core.util.CidrMatcher;
import io.github.atengk.boot.core.util.NetUtil;
import io.github.atengk.boot.core.util.SpringUtil;

import java.time.ZoneId;

// 1. 获取精准物理网卡 IPv4 地址（五级决策链智能绕过 VMware/VirtualBox/VPN 虚拟网卡）
String physicalIpv4 = NetUtil.getLocalIpv4(); // 如 "192.168.3.41"

// 2. 本地端口占用检测与动态探测可用端口（区间 28000~29000）
boolean isPortFree = NetUtil.isUsableLocalPort(8080);
int freePort = NetUtil.findAvailablePort(28000, 29000);

// 3. 反向代理客户端 IP 端口剥离清洗（兼容 IPv4:port 与 [IPv6]:port 格式）
String cleanedIpv4 = CidrMatcher.stripPort("192.168.1.188:8443"); // "192.168.1.188"
String cleanedIpv6 = CidrMatcher.stripPort("[fe80::1]:8080");       // "fe80::1"

// 4. CIDR 子网掩码与白名单匹配判定（0 DNS 解析，高性能纯位运算）
boolean isInternal = CidrMatcher.matches("192.168.1.188", "192.168.1.0/24"); // true
boolean isIpv6Match = CidrMatcher.matches("fe80::1", "fe80::/10");           // true

// 5. 校验运行基线环境状态
ZoneId zoneId = ZoneId.systemDefault(); // Asia/Shanghai
String connectTimeout = System.getProperty("sun.net.client.defaultConnectTimeout"); // 10000
String activeProfile = SpringUtil.getActiveProfile(); // "default"

// 6. 出站 Webhook / HTTP 客户端 SSRF 分级策略与保留地址段判定（0 DNS 查询，Fail-Closed）
boolean blockMetadata = NetUtil.isInternalOrReservedAddress("169.254.169.254");      // true（总入口全阻断）
boolean blockMappedLoopback = NetUtil.isInternalOrReservedAddress("::ffff:127.0.0.1"); // true（含 IPv4-mapped IPv6）
boolean isLoopback = NetUtil.isLoopbackOrWildcard("127.0.0.1");                      // true（环回/通配）
boolean isPrivate = NetUtil.isPrivateNetwork("10.12.0.8");                           // true（RFC1918/CGNAT/ULA，内网可按策略放行）
boolean isMetadata = NetUtil.isMetadataOrSpecialReserved("169.254.169.254");         // true（云元数据/组播/基准保留段，始终阻断）
boolean mappedCidr = CidrMatcher.matches("::ffff:192.168.1.88", "192.168.1.0/24");   // true（IPv4-mapped 自动同口径匹配）
boolean allowPublic = NetUtil.isPublicAddress("8.8.8.8");                            // true
```

#### 核心生产边界与非功能语义
- **0 DNS 解析安全防卫**：`CidrMatcher` 严格执行数值点分十进制与冒号十六进制前置格式校验，遇到非法字符串立即快速失败返回 `false`，坚决杜绝因错误入参触发底层网络 DNS 解析导致请求线程挂起；`NetUtil.isInternalOrReservedAddress` 同样仅执行零 DNS 阻塞的纯字面量解析与 Fail-Closed 防御（空串、非 IP 域名与畸形串直接判定为不可信阻断，完整覆盖 Loopback、AnyLocal、RFC1918、Link-Local 含云元数据、CGNAT `100.64.0.0/10`、IPv6 ULA/Site-Local/Multicast/Benchmark 及 IPv4-mapped/NAT64/6to4 内嵌 IPv4 同口径校验）；
- **UDP Socket Dummy Probe 机制**：`NetUtil` 路由嗅探仅借由内核路由表确定最佳出口网卡，不产生任何真实网络 I/O 报文，耗时低于 1 微秒；
- **逃生舱最高优先级**：在多虚拟网卡或复杂云混合网络环境下，若自动嗅探受阻，可通过 `ateng.boot.core.net.preferred-ip` 显式硬编码指定内网 IP。

---

### 8.2 零 XML 工业级日志引擎 (`LoggingEnvironmentPostProcessor`)

代码锚定样例：[`CoreSystemScenarioServiceTest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/test/java/io/github/atengk/boot/sample/core/CoreSystemScenarioServiceTest.java)

#### 核心机制与特性
无需在各工程中维护脆弱冗长的 `logback-spring.xml`，`LoggingEnvironmentPostProcessor`（通过 `META-INF/spring.factories` 注册为 `EnvironmentPostProcessor`）纯原生协同 Spring Boot 3.3 日志体系：
1. **100% 复用 Spring Boot 原生格式 + `traceId` 关联槽位（默认开启）**：不覆写 `logging.pattern.console`、`logging.pattern.file` 与 `logging.pattern.dateformat`，完整保留官方 ISO-8601 带时区时间戳、`PID`、`---`、`%applicationName`、`%clr` ANSI 配色与 `%wEx` 异常格式；仅通过 Spring Boot 原生 `logging.pattern.correlation` 槽位注入 `DEFAULT_CORRELATION_PATTERN`（MDC 存在 `traceId` 时展示 `[<traceId>]`，无值时彻底留空消除 `[NO-TRACE]` 噪声）；
2. **正交按需退让守卫**：
   - 检测到用户自带 `logback*.xml/groovy` 或显式配置 `logging.config` 时**全量静默退让**；
   - 检测到显式配置 `logging.pattern.correlation` 时**仅跳过默认关联注入**，不阻断双文件归档；
   - 用户仅微调 `logging.pattern.console` / `logging.pattern.file` / `logging.pattern.dateformat` 时**不阻断**，由内置模板继承的 Spring Boot `defaults.xml` 自动生效；
3. **磁盘双文件滚动切片落盘（可选开启）**：
   - 仅需在 YAML 中配置 `ateng.boot.core.logging.file.enabled: true`，无需任何 XML 文件（内置模板复用官方 `defaults.xml` 与 `console-appender.xml`）；
   - 自动按应用名分流生成 `${spring.application.name}-info.log`（全量运行日志，缺省应用名时为 `application-info.log`）与 `${spring.application.name}-error.log`（`ERROR` 阈值独立分流日志，可通过 `split-error: false` 切换单文件）；
   - 支持基于大小（默认 100MB）与时间（天）的滚动压缩归档（`.gz`），支持历史保留天数（默认 30 天）与磁盘总占用上限（默认 10GB）自动清理；
   - 支持启动期自动清理过期历史归档日志（`ateng.boot.core.logging.file.clean-history-on-start` 自动桥接至 `LOG_FILE_CLEAN_HISTORY_ON_START`），适用于边缘端或临时测试容器。

#### 就近专属 YAML 配置 (日志引擎与文件切片)
```yaml
ateng:
  boot:
    core:
      # 零 XML 工业级日志引擎与持久化配置 (LoggingProperties)
      logging:
        # 日志引擎总开关（默认 true，为 false 时完全保留 Spring 官方原生裸行为）
        enabled: true
        console:
          # 是否注入默认 traceId 关联格式（兼容保留，默认 true；设为 false 时保持纯原生无关联占位）
          enabled: true
        file:
          # 是否开启磁盘文件持久化落盘（默认 false）
          enabled: false
          # 日志文件输出目录路径（默认 logs）
          path: "logs"
          # 单日志文件滚动切片阈值（强类型 DataSize 格式，默认 100MB）
          max-file-size: 100MB
          # 历史归档日志保留天数（默认 30 天）
          max-history: 30
          # 磁盘日志总占用上限（强类型 DataSize 格式，默认 10GB）
          total-size-cap: 10GB
          # 是否独立分流生成 ${spring.application.name}-error.log 错误日志（缺省为 application-error.log，默认 true）
          split-error: true
          # 是否在应用启动时清理历史日志文件（默认 false）
          clean-history-on-start: false
```

#### 控制台真实输出示例
```text
# 启动期或后台线程无 traceId 时（100% 与 Spring Boot 原生默认格式一致，无占位噪声）
2026-12-04T16:24:43.988+08:00  INFO 34808 --- [ateng-boot-sample-core] [           main] i.g.a.b.s.c.s.CoreSystemScenarioService  : 慢计算任务执行完成 [taskId=bench-task-999, cost=46ms]

# 请求链路带有 MDC traceId 时（仅在 logger 前柔和展示 [<traceId>]）
2026-12-04T16:24:43.991+08:00  INFO 34808 --- [ateng-boot-sample-core] [           main] [trace-file-001] i.g.a.b.s.c.s.CoreSystemScenarioService  : 系统运行基线校准完成
```

---

### 8.3 方法级慢调用主动告警 (`@SlowAlert` & `SlowAlertEvent`)

代码锚定样例：[`CoreSystemAndAuditController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreSystemAndAuditController.java)（`POST /sample/core/system/slow-alert`）、[`SampleSlowAlertEventListener.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/listener/SampleSlowAlertEventListener.java)、[`CoreSystemAndAuditControllerTest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/test/java/io/github/atengk/boot/sample/core/CoreSystemAndAuditControllerTest.java)

#### 核心机制与特性
对于可能存在性能波动的核心计算、第三方调用或批处理方法，直接在方法或类上标注 `@SlowAlert` 声明耗时阈值与告警策略：
- **微秒级高精度拦截**：依托 `System.nanoTime()` 精确度量方法绝对耗时，达到阈值时自动输出结构化 WARN 告警；
- **参数快照与复合敏感键脱敏**：默认记录入参 JSON 快照，内置复合敏感键匹配（如 `secretToken`、`apiKey`、`password` 等 camelCase / 下划线 / 连字符键名）与字符串形态敏感键值自动掩码替换为 `******`；
- **1KB 刚性截断防 OOM**：入参快照严格限制最大字符数（默认 1024 字符），超过时优雅追加 `... [TRUNCATED]`，防止超大报文引发内存溢出；
- **领域事件解耦发布与异常隔离 (`SlowAlertEvent`)**：触发慢调用时同步向 Spring `ApplicationEventPublisher` 发布携带 `className`、`methodName`、`elapsedMs`、`thresholdMs`、`argsSummary`、`traceId`、`occurredAt` 的 `SlowAlertEvent` 领域事件，业务侧可订阅对接钉钉/飞书/Prometheus；切面对监听器抛出的异常执行 `try/catch` 兜底隔离，绝不因通知异常反噬主业务返回。

#### 就近专属 YAML 配置 (慢调用告警)
```yaml
ateng:
  boot:
    core:
      # 方法级慢调用告警配置 (SlowAlertProperties)
      slow-alert:
        # 是否启用 @SlowAlert 慢调用告警切面（默认 true）
        enabled: true
        # 默认慢方法判定耗时阈值（强类型 Duration 格式，默认 500ms）
        default-threshold: 500ms
        # 告警日志中是否记录方法入参快照（默认 true）
        include-args: true
        # 入参快照最大字符截断长度（默认 1024 字符 = 1KB，防大报文引发 OOM）
        max-args-length: 1024
```

#### 核心代码范式
```java
import io.github.atengk.boot.core.annotation.SlowAlert;
import io.github.atengk.boot.core.event.SlowAlertEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;

@Service
public class CoreSystemScenarioService {

    // 声明慢调用阈值 30ms，自动记录入参快照并向容器发布 SlowAlertEvent（复合敏感键自动脱敏）
    @SlowAlert(threshold = 30, includeArgs = true)
    public long processSlowComputation(String taskId, String secretToken) {
        long start = System.currentTimeMillis();
        try {
            Thread.sleep(45);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        return System.currentTimeMillis() - start;
    }
}

@Component
public class SampleSlowAlertEventListener {

    @EventListener
    public void onSlowAlertEvent(SlowAlertEvent event) {
        // 读取结构化快照（event.getClassName(), event.getMethodName(), event.getElapsedMs(),
        // event.getThresholdMs(), event.getArgsSummary(), event.getTraceId(), event.getOccurredAt()）
    }
}
```

#### 告警日志输出规范
```text
2026-11-07 18:00:00.180 WARN  [           main] [a1b2c3d4e5f67890a1b2c3d4e5f67890] i.g.a.boot.core.aspect.SlowAlertAspect   : [SLOW-ALERT] 方法调用超时告警：[CoreSystemScenarioService#processSlowComputation] 执行耗时 47 ms (阈值: 30 ms), 入参: {"taskId":"bench-task-999","secretToken":"******"}
```

---

### 8.4 慢 Bean 初始化耗时诊断 (`SlowBeanDiagnosticPostProcessor`)

代码锚定样例：[`SlowBeanDiagnosticPostProcessorTest.java`](./src/test/java/io/github/atengk/boot/core/diagnostic/SlowBeanDiagnosticPostProcessorTest.java)、[`CoreSystemAndAuditController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreSystemAndAuditController.java)（`POST /sample/core/system/slow-alert`）

#### 核心机制与特性
Spring 启动时，`SlowBeanDiagnosticPostProcessor`（基于 Spring 原生 `BeanPostProcessor`）在底层纳秒级统计每个单例 Bean 的初始化耗时：
- **启动期告警定位**：凡耗时超过阈值（默认 `500ms`，由 `ateng.boot.core.system.slow-bean-threshold` 配置）的 Bean，自动在控制台输出醒目的 WARN 诊断日志，精确展示 Bean 名称、目标类与耗时毫秒数；
- **运行时快照回溯 API**：提供实例方法 `getRecordedSlowBeans()` 与静态门面方法 `SlowBeanDiagnosticPostProcessor.getSlowBeans()`，返回不可变的 `List<SlowBeanInfo>`（包含 `beanName`、`beanClassName`、`costMillis`），方便巡检端点、Actuator 或诊断看板程序化读取。

#### 核心代码范式
```java
import io.github.atengk.boot.core.diagnostic.SlowBeanDiagnosticPostProcessor;
import io.github.atengk.boot.core.diagnostic.SlowBeanDiagnosticPostProcessor.SlowBeanInfo;
import java.util.List;

// 静态读取当前最近一次受管诊断器记录到的慢 Bean 不可变快照列表
List<SlowBeanInfo> slowBeans = SlowBeanDiagnosticPostProcessor.getSlowBeans();
```

#### 诊断日志输出示例
```text
2026-12-04T16:24:43.988+08:00  WARN 34808 --- [ateng-boot-sample-core] [           main] i.g.a.b.c.d.SlowBeanDiagnosticPostProcessor : [SLOW-BEAN] Spring Bean [heavyDataEngine] 初始化耗时 752 ms (阈值: 500 ms)
```

---

### 8.5 受管临时目录治理与安全清理 (`FileUtil` & `AppShutdownListener`)

代码锚定样例：[`CoreSystemAndAuditController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreSystemAndAuditController.java)、[`CoreSystemAndAuditControllerTest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/test/java/io/github/atengk/boot/sample/core/CoreSystemAndAuditControllerTest.java)

#### 核心机制与特性
在文件上传、报表流式导出与数据批处理过程中，若临时文件散落于宿主机各处且未及时回收，极易引发磁盘占满或目录遍历逃逸。`FileUtil` 提供工业级临时文件生命周期防线：
- **路径穿越与跨平台路径规范化 (`cleanFilename`, `cleanPath`, `resolveSafePath`)**：`cleanFilename` 剔除 `\0` 与目录穿越片段；`cleanPath` 统一正斜杠并规范化合法相对路径与标准 Windows 绝对盘符路径（`C:/...`），同时刚性拦截 UNC 路径（`\\server\share`、`//server/share`）、盘符相对路径（`C:foo`）与逃逸根目录的 `..`；`resolveSafePath(baseDir, subPath)` 严格拒绝 `subPath` 携带任何绝对根或盘符并双重校验目标不逃出 `baseDir`；
- **应用进程隔离受管工作空间 (`getAppTempDirectory`)**：默认收敛于 `${java.io.tmpdir}/ateng-boot/${appName}` 保持向后兼容；同机多实例部署开启 `temp-dir-isolate-by-pid: true` 后自动隔离为 `${java.io.tmpdir}/ateng-boot/${appName}-pid-${pid}`，杜绝一个实例停机误删其他存活实例的临时文件；
- **防 OOM 有界流式安全读取 (`readNBytesSafe`)**：支持限定最大读取字节数，严格探测流实际大小，杜绝超大流撑爆内存；
- **确定性递归清理 (`cleanDirectorySafely`)**：递归清理目录内所有临时文件，并在停机监听器（`AppTempDirCleanupListener`，受 `temp-dir-cleanup-enabled` 控制）中提供终极保底销毁；
- **优雅停机存活摘要 (`AppShutdownListener`)**：应用关闭时自动计算并输出存活 Uptime 摘要。

#### 核心代码范式
```java
import io.github.atengk.boot.core.util.FileUtil;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

// 1. 安全清洗文件名（防御 ../ 恶意路径遍历提权）
String safeFilename = FileUtil.cleanFilename("../../malicious/path/export-audit.txt"); // "export-audit.txt"

// 2. 获取当前应用专属隔离受管临时目录（自动递归创建）
Path appTempDir = FileUtil.getAppTempDirectory("sample-core");
Path targetFile = appTempDir.resolve(safeFilename);

// 3. 写入业务临时文件
Files.writeString(targetFile, "Sample Content", StandardCharsets.UTF_8);

// 4. 有界安全流式读取（最大允许读取 1024 字节，超限抛出 IllegalArgumentException 快速失败）
try (InputStream in = Files.newInputStream(targetFile)) {
    byte[] safeBytes = FileUtil.readNBytesSafe(in, 1024);
    String content = new String(safeBytes, StandardCharsets.UTF_8);
}

// 5. 业务结束时确定性清理临时工作空间（保证磁盘零残留）
int cleanedCount = FileUtil.cleanDirectorySafely(appTempDir);
```

---

### 8.6 结构化操作与物理 SQL 审计契约与事件总线 (`OperateLogEvent`, `SqlLogModel` & `ExceptionUtil`)

代码锚定样例：[`CoreSystemAndAuditController.java`](../ateng-boot-samples/ateng-boot-sample-core/src/main/java/io/github/atengk/boot/sample/core/controller/CoreSystemAndAuditController.java)、[`CoreSystemAndAuditControllerTest.java`](../ateng-boot-samples/ateng-boot-sample-core/src/test/java/io/github/atengk/boot/sample/core/CoreSystemAndAuditControllerTest.java)

#### 核心机制与特性
分布式微服务审计体系通常涉及操作审计与持久层物理 SQL 审计两大核心契约。`ateng-boot-core` 下沉通用审计标准模型与解耦设施：
- **18 项全要素操作审计契约 (`OperateLogModel`)**：涵盖链路追踪（`traceId`）、多租户（`tenantId`）、操作人（`userId`, `userName`）、模块动作（`module`, `operateType`）、端点入参（`requestMethod`, `requestUrl`, `clientIp`, `requestParams`, `responseResult`）、耗时度量与扩展字典；
- **事件总线解耦发布与异步消费 (`OperateLogEvent`)**：业务通过 Spring `ApplicationEventPublisher` 发布审计事件，业务模块只需声明 `@EventListener` 即可独立消费并持久化，实现与业务主链路 100% 解耦；
- **物理 SQL 审计契约 (`SqlLogModel` & `SqlTypeEnum`)**：规范数据源标识（`datasource`）、执行语句（`sql`）、语句类型（`SqlTypeEnum` DML / SELECT 识别）、执行耗时与影响行数；
- **异常深度因果分析与有界堆栈截断 (`ExceptionUtil`)**：多层包裹异常递归提取 Root Cause（内置循环依赖防死循环），并将错误堆栈限制在安全长度内优雅截断，彻底消除日志风暴与存储溢出。

#### 核心代码范式
```java
import io.github.atengk.boot.core.audit.OperateLogEvent;
import io.github.atengk.boot.core.audit.OperateLogModel;
import io.github.atengk.boot.core.audit.OperateTypeEnum;
import io.github.atengk.boot.core.audit.SqlLogModel;
import io.github.atengk.boot.core.enums.SqlTypeEnum;
import io.github.atengk.boot.core.util.ExceptionUtil;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

// 1. 构建结构化操作审计模型
OperateLogModel operateLog = OperateLogModel.builder()
        .traceId("a1b2c3d4e5f67890")
        .tenantId("tenant-finance-001")
        .userId("user-admin-1001")
        .userName("系统管理员")
        .module("系统基线管理")
        .operateType(OperateTypeEnum.INSERT)
        .description("新增系统参数配置")
        .requestMethod("POST")
        .requestUrl("/sample/core/system/audit-and-diagnose")
        .clientIp("192.168.3.41")
        .status(0)
        .costTime(15L)
        .operateTime(LocalDateTime.now())
        .build();

// 2. 通过 Spring 事件总线解耦发布领域事件
eventPublisher.publishEvent(new OperateLogEvent(this, operateLog));

// 3. 业务模块通过 @EventListener 解耦消费审计事件
@Component
public class AuditEventListener {
    @EventListener
    public void onOperateLog(OperateLogEvent event) {
        OperateLogModel model = event.getLogModel();
        // 异步入库至 MySQL / Elasticsearch / Kafka
    }
}

// 4. 构建物理 SQL 审计模型与动作判定
SqlTypeEnum sqlType = SqlTypeEnum.of("INSERT");
boolean isDml = sqlType.isDml();     // true
boolean isQuery = sqlType.isQuery(); // false

SqlLogModel sqlLog = SqlLogModel.builder()
        .traceId("a1b2c3d4e5f67890")
        .sql("INSERT INTO sys_config (config_key, config_value) VALUES ('sys.timeout', '30s')")
        .sqlType(sqlType)
        .costTime(8L)
        .affectedRows(1L)
        .status(0)
        .build();

// 5. 异常因果链深度追溯与有界截断
try {
    // 模拟底层驱动抛出异常
} catch (Throwable e) {
    Throwable rootCause = ExceptionUtil.getRootCause(e); // 提取真正最深层根因
    String rootMessage = ExceptionUtil.getMessage(rootCause);
    String safeStackTrace = ExceptionUtil.stackTraceToString(e, 500); // 超过 500 字符安全截断并附带尾部截断标记
}
```

---

## 9. 生产扩展接管与核心非功能边界

### 9.1 扩展接管矩阵（SPI / `@ConditionalOnMissingBean` / 领域事件）

`ateng-boot-core` 遵循防御性自动装配四铁律，所有公共扩展点均支持零侵入注入或替换：

| 扩展点 / 契约接口 | 扩展方式 | 默认行为 | 典型生产接管场景 |
| :--- | :--- | :--- | :--- |
| `AsyncContextSnapshotProvider` | 声明 Spring `@Component` 自动收集 | 内置 `LocaleAsyncContextSnapshotProvider` 透传语种 | 跨线程池透传灰度路由标、分库分表键、自定义安全凭据 |
| `CurrentUserProvider` | 调用 `UserContextHolder.setUserProvider(...)` 或框架自动桥接 | 无显式用户时返回 `null` | `ateng-boot-satoken` 等认证模块自动桥接当前登录用户 ID |
| `CurrentTenantProvider` | 调用 `TenantContextHolder.setTenantProvider(...)` | 无显式租户时返回 `null` | 从 JWT / 网关头 / 会话动态回退解析当前租户 ID |
| `TenantIgnoreTableProvider` | 声明 Spring `@Component` 自动收集 | 空集合 | `ateng-boot-flyway` 等基础模块注册版本历史免多租户过滤表名 |
| `MessagePayloadSerializer` | 自定义实现替代默认序列化器 | `MessagePayloadSerializer.defaultSerializer()`（纯 Jackson） | 切换 Protobuf / Kryo 或自定义压缩序列化消息载荷 |
| `Snowflake` | 自定义 `@Bean` 覆盖（`@ConditionalOnMissingBean`） | 按 `ateng.boot.core.snowflake.*` 四级自适应推导装配 | 接入 Redis / ZooKeeper / 数据库中心化分配防碰撞 `workerId` |
| `TaskExecutor`（主池 `taskExecutor`） | 自定义 `@Bean("taskExecutor")` 覆盖（`@ConditionalOnMissingBean`） | 按 `ateng.boot.async.*` 装配并标配 `ContextCopyingTaskDecorator` | 接入企业自研监控埋点线程池并继续包装 `ContextCopyingTaskDecorator` |
| `AsyncConfigurer` | 自定义 `@Bean` 覆盖（`@ConditionalOnMissingBean(AsyncConfigurer.class)`） | 绑定受管 `taskExecutor` 并输出脱敏结构化 ERROR 日志防 `@Async void` 静默吞异常 | 自定义 `@Async` 执行器路由或接管 `AsyncUncaughtExceptionHandler` 上报 Sentry / 告警网关 |
| `Jackson2ObjectMapperBuilderCustomizer` | 声明额外 Customizer Bean 增量叠加 | 注册 JSR-310、东八区、`SensitiveJsonSerializer` 与上下文 Long 转串 | 增量定制项目级序列化策略，**严禁覆盖全局 `ObjectMapper`** |
| `SlowAlertEvent` / `OperateLogEvent` | 声明 `@EventListener`（建议配合 `@Async`） | 同步发布至 Spring 事件总线，切面兜底隔离监听器异常 | 异步推送慢调用告警至飞书/钉钉/Prometheus，异步写操作审计日志至 MySQL/ES |

### 9.2 核心生产级非功能边界

1. **零外部校验器依赖的配置启动期 Fail-Fast**：`CoreProperties` 与 `AsyncProperties` 直接实现 Spring 原生 `org.springframework.validation.Validator` 契约，即使工程未引入 `hibernate-validator`（如纯消息/Redis/批处理微服务），非法 `workerId`、非法 `corePoolSize > maxPoolSize`、负数或非法 `Duration` 依然在启动期直接快速失败，绝不产生 `NoProviderFoundException`。
2. **虚拟线程防 Carrier Pinning 契约**：底座所有涉及锁竞争或潜在 I/O 的组件（`Snowflake`、`ConcurrentLruCache`、`AsyncUtil`、受管缓存等）统一采用 `ReentrantLock` 替代 `synchronized`，并在 `finally` 中遵循“持有状态判断后解锁”范式，完全兼容 JDK 21+ 虚拟线程运行时。
3. **跨进程入站上下文 Fail-Closed 防越权**：`MessageContextPropagator.activate(headers)` 默认忽略外部伪造的 `X-Ignore-Tenant: true`（`ateng.boot.core.context.allow-inbound-ignore-tenant=false`），同时确保任何场景退出 `ContextScope` 后确定性无损恢复工作线程原始快照。
4. **“内存真明文”与瞬态密钥擦除双不变量**：`@FieldSensitive` 仅在序列化出界时生效，业务层与 `JsonUtil.deepClone` 恒持真实明文；`PasswordUtil`、`CryptoUtil` 与 `HkdfUtil` 内部瞬态 `char[]`/`byte[]` 密钥与派生中间缓冲区在 `finally` 中确定性原地清零。
5. **无界挂死与资源泄漏零容忍**：默认注入 10s Socket 连接/读写超时；异步批协调（`allOf`、`supplyAll`、`allMatches`）强制传入有限 `Duration` 超时；`ConcurrentLruCache` 单调时钟 + 有界容量防 OOM；`FileUtil.readNBytesSafe` 强制字节上限；受管临时目录按 PID 隔离并在优雅停机时回收。

---

## 10. 模块配置属性参考 (`application.yml`)

`ateng-boot-core` 提供核心底座全局配置属性（`CoreProperties`）与自适应双模受管异步任务执行器（`AtengAsyncAutoConfiguration`），支持开箱即用与按需定制：

```yaml
# 开启 Spring Boot 官方虚拟线程（仅在 JDK 21+ 运行时生效，默认 false）
spring:
  threads:
    virtual:
      enabled: false

ateng:
  boot:
    # ==================== 0. Core 核心通用底座配置 (CoreProperties) ====================
    core:
      # 系统运行环境基线防卫配置
      system:
        # 是否启用系统环境防卫总开关（默认 true）
        enabled: true
        # 默认校准时区标识（默认 Asia/Shanghai）
        timezone: "Asia/Shanghai"
        # 是否开启时区、UTF-8 字符集与 JVM 底层网络超时防卫（默认 true）
        timezone-guard-enabled: true
        # 慢 Bean 初始化耗时诊断阈值（强类型 Duration，默认 500ms；设为 0 或 null 禁用）
        slow-bean-threshold: 500ms
        # 应用关闭时是否输出存活 Uptime 摘要（默认 true）
        shutdown-uptime-enabled: true
        # 应用停机时是否自动清理受管临时目录（默认 true）
        temp-dir-cleanup-enabled: true
        # 是否按进程 PID 隔离受管临时目录（默认 false，向后兼容；同机多实例部署建议设为 true，目录为 ${appName}-pid-${pid}）
        temp-dir-isolate-by-pid: false
      # 跨中间件上下文传播安全配置 (ContextProperties)
      context:
        # 是否允许消费端默认信任入站消息头携带的 X-Ignore-Tenant=true（默认 false，Fail-Closed）
        allow-inbound-ignore-tenant: false
      # 零 XML 工业级日志引擎与持久化配置
      logging:
        # 日志引擎总开关（默认 true）
        enabled: true
        console:
          # 是否注入默认 traceId 关联格式（兼容保留，默认 true；设为 false 时保持纯原生无关联占位）
          enabled: true
        file:
          # 是否开启磁盘文件持久化落盘（默认 false）
          enabled: false
          # 日志文件输出目录路径（默认 logs）
          path: "logs"
          # 单日志文件滚动切片阈值（强类型 DataSize，默认 100MB）
          max-file-size: 100MB
          # 历史归档日志保留天数（默认 30 天）
          max-history: 30
          # 磁盘日志总占用上限（强类型 DataSize，默认 10GB）
          total-size-cap: 10GB
          # 是否独立分流生成 ${spring.application.name}-error.log 错误日志（缺省为 application-error.log，默认 true）
          split-error: true
          # 是否在应用启动时清理历史日志文件（默认 false）
          clean-history-on-start: false
      # 方法级慢调用告警配置
      slow-alert:
        # 是否启用 @SlowAlert 切面（默认 true）
        enabled: true
        # 默认慢方法耗时判定阈值（强类型 Duration，默认 500ms）
        default-threshold: 500ms
        # 告警日志中是否记录方法入参快照（默认 true）
        include-args: true
        # 入参快照最大字符截断长度（默认 1024 字符，防大报文 OOM）
        max-args-length: 1024
      # Snowflake 分布式雪花发号器配置
      snowflake:
        # 是否开启受管 Snowflake 发号器自动装配 Bean（默认 true）
        enabled: true
        # 工作节点 ID（0~31，缺省时自动从网卡 MAC / IP 优雅自适应推导）
        worker-id: 1
        # 数据中心 ID（0~31，缺省时自动从网卡 MAC / IP 优雅自适应推导）
        datacenter-id: 1
        # 基准时间戳纪元（毫秒，默认 1767225600000L - 2026-01-01 00:00:00 UTC）
        epoch: 1767225600000
        # 节点专属时钟回拨容忍阈值（强类型 Duration 格式，默认 5ms）
        clock-backoff-tolerance: 10ms
      # 内存缓存容器配置
      cache:
        # LRU 缓存默认最大条目容量（默认 1024）
        default-max-capacity: 1024
        # LRU 缓存默认条目存活时间 TTL（默认 30m）
        default-ttl: 30m
      # 网络通信与网卡探测配置 (NetProperties)
      net:
        # 首选固定 IP（逃生舱模式，默认空）
        preferred-ip: ""
        # 首选网段列表（支持通配符如 192.168.3.* 或 CIDR 格式如 192.168.3.0/24）
        preferred-networks:
          - "192.168.3.*"
        # 自定义排除网卡名称列表（支持通配符如 VirtualBox.* 或正则，同时匹配逻辑名与显示名）
        ignored-interfaces:
          - "VirtualBox.*"
          - "Sangfor.*"

    # ==================== 1. 全局默认主线程池配置 (taskExecutor) ====================
    async:
      # 是否启用受管异步执行器装配（默认 true）
      enabled: true
      # 线程运行模式（默认 AUTO：跟随全局 spring.threads.virtual.enabled 环境自适应；支持 AUTO / PLATFORM / VIRTUAL）
      mode: AUTO
      # 核心线程数（平台线程模式，默认可用 CPU 核心数）
      core-pool-size: 8
      # 最大线程数（平台线程模式，默认可用 CPU 核心数 * 2）
      max-pool-size: 16
      # 阻塞队列容量（平台线程模式，默认 1000）
      queue-capacity: 1000
      # 空闲线程存活时间（强类型 Duration 格式，支持 60s, 1m 等，默认 60s）
      keep-alive: 60s
      # 平台线程工作线程名前缀（主池默认 "ateng-async-"）
      thread-name-prefix: "ateng-async-"
      # 虚拟线程工作线程名前缀（主池默认 "ateng-vt-async-"，虚拟线程模式下生效）
      virtual-thread-name-prefix: "ateng-vt-async-"
      # 虚拟线程并发任务限制数（默认 -1 即无界；可按需配置限制防下游 HikariCP 连接池击穿）
      concurrency-limit: -1
      # 平台线程饱和拒绝策略（默认 CALLER_RUNS；支持 CALLER_RUNS / WARN_CALLER_RUNS / WARN_ABORT / WARN_DISCARD / WARN_DISCARD_OLDEST / ABORT / DISCARD / DISCARD_OLDEST）
      rejected-policy: WARN_CALLER_RUNS
      # 容器关闭时是否等待任务执行完成（优雅停机，默认 true）
      wait-for-tasks-to-complete-on-shutdown: true
      # 优雅停机等待超时时间（强类型 Duration 格式，支持 60s, 1m 等，默认 60s）
      await-termination: 60s

      # ==================== 2. 多业务专属受管子池声明 (pools: 舱壁物理隔离) ====================
      pools:
        # 业务专属子池 1：平台线程池（适用于计算密集型、大数据批处理或耗时报表流式导出）
        export:
          enabled: true                 # 是否启用当前子池（默认 true）
          mode: PLATFORM                # 强制平台线程池（装配为 ThreadPoolTaskExecutor）
          core-pool-size: 2             # 专属核心线程数（默认 CPU 核心数）
          max-pool-size: 4              # 专属最大线程数（默认 CPU 核心数 * 2）
          queue-capacity: 50            # 专属阻塞队列容量（默认 1000）
          keep-alive: 60s               # 空闲线程存活时间（强类型 Duration，默认 60s）
          thread-name-prefix: "sample-export-async-" # 专属线程名前缀（缺省时自动推导为 ateng-async-export-）
          rejected-policy: WARN_CALLER_RUNS # 饱和拒绝策略（CALLER_RUNS / WARN_CALLER_RUNS / WARN_ABORT / WARN_DISCARD / WARN_DISCARD_OLDEST / ABORT / DISCARD / DISCARD_OLDEST）
          wait-for-tasks-to-complete-on-shutdown: true # 容器关闭时是否等待任务执行完毕（默认 true）
          await-termination: 60s        # 优雅停机最大等待时间（强类型 Duration，默认 60s）

        # 业务专属子池 2：虚拟线程执行器（适用于高并发轻量 I/O、HTTP 调用或通知发送，JDK 21+）
        notification:
          enabled: true                 # 是否启用当前子池（默认 true）
          mode: VIRTUAL                 # 强制虚拟线程（装配为 SimpleAsyncTaskExecutor，低于 JDK 21 自动安全降级）
          virtual-thread-name-prefix: "sample-notify-vt-" # 专属虚拟线程名前缀（缺省自动推导为 ateng-vt-async-notification-）
          concurrency-limit: 64         # 虚拟线程并发任务限制数（信号量背压限流，防下游连接池击穿，默认 -1 无界）
          wait-for-tasks-to-complete-on-shutdown: true # 容器关闭时是否等待任务执行完毕（默认 true）
          await-termination: 30s        # 优雅停机最大等待时间（强类型 Duration，默认 60s）

        # 业务专属子池 3：按需禁用的子池（支持多环境灵活切换）
        disabledPool:
          enabled: false                # 设为 false 则跳过该子池的动态装配
```

---

> 完整交互式体验工程与 cURL 体验清单，请参阅：[ateng-boot-sample-core README](../ateng-boot-samples/ateng-boot-sample-core/README.md)；核心领域词汇表与架构决策，请参阅：[CONTEXT.md](./CONTEXT.md)、[ADR-0025](../docs/adr/0025-core-module-expansion-and-future-proof-middleware-foundations.md) 与 [ADR-0122](../docs/adr/0122-core-security-concurrency-and-reliability-hardening-architecture.md)。
