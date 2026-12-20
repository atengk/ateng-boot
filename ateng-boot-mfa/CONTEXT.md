# MFA 多因素认证底座

`ateng-boot-mfa` 是基于 JDK 17 与 Spring 6 纯原生构建的零外置重依赖通用多因素认证（MFA）基础设施底座，提供 RFC 6238 TOTP 动态口令生成与全窗口恒定时间校验、RFC 3986 安全 `otpauth://totp/` URI 双向编解码、一次性高熵恢复码与防时序批量核销，以及同时间窗单调高水位防重放能力，并严格保持与上层业务账户体系及持久层解耦。

## Language

**MfaTemplate**:
多因素认证对外唯一编程式主操作门面，对称提供 TOTP 密钥与开户编排、无状态与带防重放双轨口令校验、防重放水位清理以及一次性恢复码签发与核销能力。
_Avoid_: TotpService, MfaUtil, OtpManager, MfaHelper

**TotpAlgorithm**:
TOTP 底层 HMAC 摘要算法强类型枚举（`SHA1` / `SHA256` / `SHA512`，实现 `IBaseEnum<String>`），同时声明对应的 JCA 算法标识与推荐密钥字节长度。
_Avoid_: HmacType, OtpHashAlg, TotpDigestEnum

**TotpOptions**:
单次 TOTP 签发、绑定与校验的可选参数覆写值对象，按需覆盖算法、验证码位数（`6~8`）、时间步长（`period`）及允许漂移窗口（`allowedSkew`），缺省字段自动回退全局配置基线。
_Avoid_: TotpParam, OtpSettings, VerifyConfig

**TotpEnrollment**:
一站式 TOTP 启用开户载体，封装新生成的无填充 Base32 密钥、`otpauth://totp/` 绑定 URI 与生效参数摘要，并在 `toString()` 中强制掩码敏感凭据。
_Avoid_: TotpBindInfo, MfaSetupVO, SecretPair

**TotpUri**:
解析或构建 RFC 3986 `otpauth://totp/` 绑定链接后的强类型不可变领域视图，承载校验通过的签发方、账户名、密钥与算法参数，并在 `toString()` 中强制掩码密钥。
_Avoid_: OtpAuthLink, QrPayload, AuthenticatorUrl

**TotpVerifyResult**:
TOTP 非异常探测模式的结构化不可变校验结果，清晰表征是否通过、失败原因枚举 `MfaVerifyFailureReason`、命中时间步长 `matchedStep` 及相对当前时间步的偏移量 `stepDrift`。
_Avoid_: VerifyResponse, OtpCheckVO, TotpCheckResult

**MfaVerifyFailureReason**:
TOTP 校验结果原因枚举（`NONE` / `INVALID_FORMAT` / `MISMATCH` / `REPLAYED`，实现 `IBaseEnum<String>`），用于在非异常流中精确区分格式非法、口令错误与同窗重放拦截。
_Avoid_: FailType, ErrorReason, MfaRejectCode

**MfaReplayGuard**:
同时间窗 TOTP 防重放 SPI，围绕 `subjectKey` 与命中时间步 `acceptedStep` 执行原子的严格单调高水位检查与推进（`acceptedStep > lastAcceptedStep`），并支持对称清理 `clear(subjectKey)` 与只读水位探查。
_Avoid_: ReplayCache, OtpNonceStore, UsedCodeRepository

**MfaReplayFailurePolicy**:
分布式防重放存储（如 Redis）发生运行期通信异常时的降级策略枚举（`FAIL_CLOSED` 默认阻断放行 vs `FAIL_OPEN` 告警降级放行，实现 `IBaseEnum<String>`）。
_Avoid_: DegradeMode, RedisFallbackStrategy, ReplayErrorMode

**RecoveryCodeBatch**:
一次性紧急恢复码签发结果载体，成对暴露本次展示给用户的明文分组码列表与供宿主持久化的加盐慢哈希列表，`toString()` 严格抑制明文与哈希外泄。
_Avoid_: BackupCodesVO, ScratchCodePair, EmergencyCodeSet

**RecoveryCodeMatchResult**:
一次性恢复码无早退全量扫描核销的结构化结果，明确返回是否命中、命中下标 `matchedIndex` 及匹配的存储哈希 `matchedHash`，便于宿主按索引或哈希值原子删减已消费恢复码。
_Avoid_: RecoveryVerifyVO, BackupCodeResult, ScratchMatchVO

**MfaResultCode**:
MFA 领域专属强类型业务错误码枚举（实现 `IResultCode`），独占 `63001 ~ 63020` 号段，精确区分口令失效、格式错误、重放拦截、密钥非法、URI 注入及防重放不可用等异常场景。
_Avoid_: MfaErrorCode, TotpStatusCode, AuthMfaCode

**MfaTotpVerifiedEvent**:
在带 `subjectKey` 的正式 TOTP 校验完成后发布的零凭据 Spring 领域事件，仅承载主体标识、校验结果、失败原因、步长偏移与时间戳，绝不携带密钥与动态口令。
_Avoid_: MfaAuditMessage, TotpCheckEvent, MfaVerifyNotice
