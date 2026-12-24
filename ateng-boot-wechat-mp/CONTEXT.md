# 微信小程序协议底座 (ateng-boot-wechat-mp)

`ateng-boot-wechat-mp` 是基于 JDK 17 与 Spring 6 `RestClient` 纯原生构建的轻量零重依赖微信小程序服务端协议底座，提供多应用动静双轨配置治理、`stable_token` 分布式防击穿令牌供给与登录换码、手机号、小程序码、订阅消息等高频核心协议门面，严格解耦业务持久化表结构与控制器。

## Language

**WechatMpTemplate**:
微信小程序服务端编程式对称主门面，对外提供 `code2Session`、`getPhoneNumber`、`getUnlimitedQrCode`、`sendSubscribeMessage`、受管通用令牌调用逃生舱以及访问令牌与配置热驱逐入口。
_Avoid_: WxMaService, WechatMpClient, MiniProgramUtil, WechatHelper

**WechatMpAppConfig**:
单个微信小程序应用的不可变配置模型，承载 `appKey`、`appId`、`appSecret` 与 `enabled` 状态，并在序列化日志展示时强制掩码 `appSecret`。
_Avoid_: WxAccount, MiniAppSecretConfig, WechatTenantEntity

**AppKey**:
注册表中用于路由、隔离与热切换不同小程序应用配置的逻辑业务键，严格区别于微信开放平台颁发的 `AppId`。
_Avoid_: TenantAppKey, AccountAlias, ChannelId

**AppId**:
微信公众平台分配的小程序唯一平台标识，同时作为 `stable_token` 缓存隔离键、手机号响应水印归属核验基准与反向配置索引键。
_Avoid_: ClientId, MpId, WxKey

**WechatMpConfigProvider**:
面向多租户数据库或外部配置中心的动态小程序应用配置供给 SPI，支持按 `appKey` 或 `appId` 按需懒加载并接收可选失效通知钩子。
_Avoid_: WechatAppLoader, TenantWechatSpi, DynamicAppService

**WechatMpConfigRegistry**:
动静隔离的多小程序应用命名注册表，以动态 SPI 优先回退静态 YAML 方式解析应用配置，内建有界 LRU+TTL 正负缓存、对称注册注销及可选 Redis Pub/Sub 跨节点集群热驱逐。
_Avoid_: AppConfigCache, WechatTenantManager, WechatAppFactory

**WechatMpAccessTokenProvider**:
高阶微信访问令牌供给 SPI，负责按应用配置获取令牌、在令牌失效时执行 CAS 代际比对防风暴重刷以及主动失效，便于企业直接接入统一中控服务。
_Avoid_: AccessTokenService, WxTokenManager, TokenFetcher

**WechatMpAccessTokenStore**:
底层访问令牌持久化与分布式刷新互斥锁存储 SPI，专注纯令牌键值存取、集群刷新冷却键与原子锁原语，内置纯 JDK 内存与可选 `StringRedisTemplate` 双实现。
_Avoid_: TokenCacheClient, WechatTokenRepository, AccessTokenDao

**JsCode**:
微信小程序前端调用 `wx.login()` 获取的一次性临时登录凭证，仅用于向服务端换取 `openId`、`unionId` 与 `sessionKey`。
_Avoid_: code, authCode, wxCode, loginCode

**PhoneCode**:
微信小程序手机号快速验证组件返回的一次性动态令牌，仅用于换取绑定手机号及水印归属校验，与 `JsCode` 语义严格正交。
_Avoid_: code, mobileCode, wxPhoneToken

**WechatMpSessionResult**:
登录换码接口的强类型出参模型，封装 `openId`、可选 `unionId` 与内存中保持明文但 `toString()` 强制掩码的 `sessionKey`。
_Avoid_: LoginVO, SessionDTO, Code2SessionResp

**WechatMpPhoneInfo**:
手机号换取接口的强类型出参模型，承载内存明文而 `toString()` 脱敏的 `phoneNumber`、`purePhoneNumber`、`countryCode` 以及水印归属元数据。
_Avoid_: PhoneDTO, MobileVO, UserPhoneResult

**WechatMpQrCodeResult**:
无限制小程序码二进制响应模型，封装图片字节数组、`contentType`、`contentLength` 及 Base64/DataURI 便捷视图，且 `toString()` 不输出原始字节流。
_Avoid_: QrCodeBytes, WxaCodeVO, MiniCodeImage

**WechatMpEnvVersion**:
小程序码目标版本强类型枚举（实现 `IBaseEnum<String>`），限定为 `RELEASE`（`release`）、`TRIAL`（`trial`）与 `DEVELOP`（`develop`）。
_Avoid_: EnvType, QrCodeEnv, VersionMode

**WechatMpMiniprogramState**:
订阅消息跳转小程序类型强类型枚举（实现 `IBaseEnum<String>`），限定为 `DEVELOPER`（`developer`）、`TRIAL`（`trial`）与 `FORMAL`（`formal`）。
_Avoid_: MpState, SubscribeEnv, AppReleaseState

**WechatMpResultCode**:
微信小程序协议底座独占技术状态码枚举（实现 `IResultCode`），独占 `70001 ~ 70999` 号段，精准区分配额限流、令牌故障、水印不匹配与网络异常。
_Avoid_: WxErrorCode, MpStatusCode, WechatCodeEnum

**WechatMpException**:
继承 `BusinessException` 的微信协议语义化异常，携带可选 `appKey`、`wechatErrCode`、`wechatErrMsg` 与脱敏因果根因，严禁暴露密钥或敏感令牌。
_Avoid_: WechatApiException, WxRuntimeException, MpBusinessError

**WechatMpConfigEvictedEvent**:
小程序应用配置热驱逐或注销时发布的零凭据 Spring 领域事件，携带驱逐范围与 `fromCluster` 防回环标记，用于触发本地与跨节点联动清理。
_Avoid_: AppCacheClearedEvent, WechatConfigRefreshNotice
