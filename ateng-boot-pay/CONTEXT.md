# Pay 企业级专有多渠道支付与资金底座

面向企业电商收单、SaaS 订阅缴费、政企在线服务及资金清结算的专有支付基础设施，基于微信支付 V3 与支付宝官方权威 SDK 构建，提供双轨专有独立门面、顶层轻量统一收单门面、四模自适应证书加载、微信平台证书自动轮换、自动化 Webhook 验签解密、双轨分布式防重锁与全域 BigDecimal 元契约治理。

## Language

**Pay Channel (支付渠道)**:
系统支持的第三方支付底层服务提供商标识（WECHAT_PAY, ALIPAY）。
_Avoid_: 支付类型, 资金通道, 支付方式, PayType

**Merchant (商户 / 应用)**:
在第三方支付平台注册的具有独立资金结算资质与证书密钥的商户号（MchId）或应用（AppId）实体。
_Avoid_: 租户商户, 店铺号, 客户账号

**Out Trade No (商户订单号)**:
商户业务系统内部生成的全局唯一商业交易订单号，对应渠道底层出站交易主键。
_Avoid_: 业务单号, 支付单号, orderId, tradeId

**Transaction ID (渠道交易流水号)**:
第三方支付渠道结算中心返回的全局唯一资金记账交易单号（微信 TransactionId，支付宝 TradeNo）。
_Avoid_: 平台单号, 银行流水号, 第三方单号

**Out Refund No (商户退款单号)**:
商户业务系统内部生成的用于唯一标识单次退款申请的业务凭据单号。
_Avoid_: 退款ID, 售后单号, refundOrderId

**Refund ID (渠道退款流水号)**:
第三方支付渠道受理退款请求后生成的渠道端退款流水单号。
_Avoid_: 平台退款单号, 退款凭据

**Pay Trade Type (交易场景类型)**:
第三方支付平台定义的标准化收单交互终端场景枚举（NATIVE, JSAPI, H5, APP, BARCODE, PAGE）。
_Avoid_: 支付终端, 支付途径, 交易模式, SceneType

**Pay Trade State (交易状态机)**:
抹平各渠道状态差异的统一标准化交易生命周期状态枚举（SUCCESS, NOTPAY, USERPAYING, CLOSED, REFUND, REVOKED, PAYERROR）。
_Avoid_: 订单状态, 交易结果, 支付标记

**Pay Template (统一支付门面)**:
为常规轻量收单、查单、退款和关单场景提供高直觉统一操作的顶层门面契约。
_Avoid_: UnifiedPayClient, PayService, PayHelper

**Wechat Pay Template (微信支付专有门面)**:
基于官方 wechatpay-java SDK 封装的提供 100% 微信原生能力的专有高阶业务操作门面。
_Avoid_: WxPayService, WxPayClient, WechatPayHelper

**Alipay Template (支付宝专有门面)**:
基于官方 alipay-sdk-java 封装的提供 100% 支付宝原生能力的专有高阶业务操作门面。
_Avoid_: AliPayService, AliPayClient, AlipayHelper

**Pay Callback Listener (回调业务监听器)**:
用于接收框架验签解密并防重拦截后的标准化强类型支付成功、退款成功、订单关闭及商家转账异步回调事件的业务 SPI 契约。
_Avoid_: PayCallbackConsumer, WebhookHandler, PayEventListener

**Pay Callback Handler (回调处理门面)**:
负责从底层 HTTP 请求提取验签要素、执行公钥验签与 AES-GCM 密文解密的编程式工具门面。
_Avoid_: WebhookParser, SignVerifier, CallbackHelper

**Dual-Track Anti-Replay Lock (双轨防重并发锁)**:
在 Webhook 回调入站时基于交易单号优先获取 Redis 分布式锁并在无 Redis 时以内存并发锁保底的幂等防卫机制。
_Avoid_: 回调锁, 交易幂等锁, 本地锁

**Pay Response (扁平收单凭据响应)**:
统一收单出参模型，同时挂载 Native 二维码、H5 链接、网页表单、微信小程序调起包及 App 调起串的场景直达凭据载体。
_Avoid_: 统一支付响应, 渠道凭证, PayResultDTO

**Auto Certificate Manager (微信平台证书自动轮换器)**:
基于微信官方推荐规范定时从腾讯接口自动下载、校验有效性并在内存中平滑热更新微信支付平台证书的管理器。
_Avoid_: 证书下载器, 密钥同步器, 动态证书服务

**Fund Operation Guard (资金操作安全守卫)**:
针对单笔转账与分账等高危扣除商户真实资金池操作的物理配置总开关与权限拦截防卫机制。
_Avoid_: 资金防护网, 安全切面, 提现拦截器

**Service Provider (服务商 / ISV)**:
具有微信支付或支付宝服务商资质，代表特约商户发起交易收单或管理资金的平台级商户实体。
_Avoid_: 代理商, 平台账号, 合作商户

**Sub-Merchant (特约商户 / 子商户)**:
在服务商模式下挂载于服务商名下进行真实独立资金结算的子门店或入驻商家（微信 sub_mchid）。
_Avoid_: 二级商户, 关联商户, 门店ID

**App Auth Token (第三方应用授权令牌)**:
支付宝开放平台下服务商代表特约商家调用开放接口时必须注入的授权令牌。
_Avoid_: 授权码, 访问令牌, 代理Token

**Secondary Signing (服务端二次加签)**:
微信 JSAPI 或 App 统一下单获取预支付标识后，在服务端使用商户私钥自动计算前端 SDK 调起所需的数字签名与参数打包。
_Avoid_: 客户端加签, 预签名, 二次签名包

**Profit Sharing Unfreeze (完结分账 / 资金解冻)**:
分账执行完毕后将订单在途剩余未分资金从冻结状态彻底释放回商户可用余额的闭环操作。
_Avoid_: 释放分账, 结束分账, 解冻余额

**Partial Refund (部分退款)**:
针对同一笔订单多次发起非全额退款并通过独立退款单号与原单总额保证严格幂等的售后操作。
_Avoid_: 分次退款, 局部退款, 差额退款

**Pay Bill Entry (对账单明细条目)**:
从第三方支付渠道下载并解析后的标准化单笔交易或退款资金对账记录实体。
_Avoid_: 账单明细, 对账流水, 财务账目

**Pay Bill Parser (对账单流式解析器)**:
自动完成渠道 GZIP/ZIP 压缩包解压并流式将 CSV 文本转译为强类型明细与汇总实体的解析引擎。
_Avoid_: 账单转换器, 对账解压器, CSV解析工具

**Barcode Pay Executor (条码付收银执行器)**:
封装当面付付款码被扫、`USERPAYING` 状态阶梯轮询与超时自动主动撤销冲正的线下收银台执行器。
_Avoid_: 条码处理器, 刷卡执行器, 轮询管理器

**Trade Cancel (交易撤销 / 冲正)**:
针对条码付或当面付未支付或超时订单，由商户主动向渠道发起的解除支付授权并对已扣款项自动回退的最终性安全冲正操作。
_Avoid_: 订单取消, 关单, 撤回交易

**Out Transfer No (商户转账单号)**:
商户业务系统内部生成的用于唯一标识单次向个人或企业转账出资的业务凭据单号。
_Avoid_: 转账单号, 提现单号, transferId, batchNo

**Transfer ID (渠道转账流水号)**:
第三方支付渠道受理单笔出资金额后生成的渠道端转账订单流水单号。
_Avoid_: 平台转账单号, 支付流水, 提现凭据

**Pay Refund State (退款状态机)**:
抹平各渠道退款状态差异的标准统一生命周期枚举（PROCESSING, SUCCESS, CLOSED, ABNORMAL）。
_Avoid_: 退款标记, 退款结果, 售后状态

**Wechat Pay Public Key (微信支付平台公钥)**:
微信支付 2024 年官方全面推行的用于逐步替代平台证书自动轮换的静态 RSA 公钥（公钥ID格式为 `PUB_KEY_ID_...`），在 `wechatpay-java` 中由 `RSAPublicKeyConfig` 纳管，用于回调验签与敏感信息加密。
_Avoid_: 微信平台证书, 静态证书, 渠道公钥

**Trade Reverse (交易撤销 / 冲正)**:
针对线下付款码（条码付）支付在网络超时或用户输密超时未决时发起的终态安全处置操作（微信 `/reverse`、支付宝 `alipay.trade.cancel`）。官方定义为：若订单未支付则直接关单，若订单已支付则自动原路退还资金。
_Avoid_: 订单关闭, 取消订单, 撤回交易

**Alipay Trade Create (统一收单交易创建 / 小程序支付)**:
支付宝小程序调起收银台（`my.tradePay`）所需的前置服务端收单创建接口（`alipay.trade.create`），通过传入买家标识换取支付宝交易流水号（`trade_no`）。
_Avoid_: 网页支付, 预下单, 支付宝JSAPI

**Buyer Identifier (买家身份标识)**:
第三方支付渠道（如支付宝小程序）收单场景下的付款人身份凭证，包含旧版 16 位数字 UID（`buyer_id`，以 2088 开头）与新版 16 位开放标识（`buyer_open_id`，以 0 开头）。
_Avoid_: 买家账号, openid, 支付宝账号

**Named Merchant Registry (多商户多应用命名注册表)**:
在运行时统一纳管静态与动态多商户/多应用配置的命名注册中心，支持动静隔离懒加载、按逻辑键热驱逐（联动模板、自动证书与公钥缓存清理）及受控默认兜底开关（`fallbackToDefault=false` 时阻断隐式默认回退，严防多租户资金串户）。
_Avoid_: 商户工厂, 商户缓存, 多账号管理器, MerchantService

**Pay Merchant Config Provider (动态商户配置提供器)**:
面向多租户数据库或配置中心的按需懒加载 SPI 契约，在注册表本地静态映射与有界 LRU 动态缓存均未命中 `MerchantKey` 时提供线程安全单飞回源加载能力。
_Avoid_: MerchantLoader, TenantPayConfigService, DynamicMerchantSpi

**Pay Context Holder (支付上下文持有者)**:
基于 ThreadLocal 维护当前线程级商户与支付宝应用路由键（MerchantKey），为多租户与微服务环境提供透明请求级商户切源与隔离支持，并配套 `PayContextSnapshotProvider` 对接 Core `AsyncContext` 实现受管线程池异步快照透传与安全还原的上下文持有者。
_Avoid_: 租户切源器, 商户上下文, PayThreadLocal, MerchantHolder

**Merchant Key (商户路由键)**:
商户注册表中用于标识、路由和热切换不同渠道账号配置的逻辑别名或兼容商户/应用标识，区别于第三方渠道原生清算主号（MchId / SpMchId / SubMchId / AppId）。
_Avoid_: 商户密钥键, 路由Tag, 账号别名

**Pay Certificate Provider (支付证书扩展提供器)**:
用于对接外部 KMS、HashiCorp Vault、加密数据库或云存储以动态解密和加载商户私钥与证书的 SPI 扩展契约。
_Avoid_: 证书加载器, 私钥解密器, 证书SPI, KeyStoreHelper

**Pay Lock Manager (双轨并发防重排队锁管理器)**:
在 Webhook 回调入站时基于交易流水号与退款单号提供并发排队锁的门面组件，优先装配 Redis 分布式锁并在无 Redis 时无感以本地内存并发锁保底，并在回调完成后于 `finally` 块防御性安全释放。
_Avoid_: 回调锁, 防并发组件, 支付互斥锁, LockHelper

**Public Key Grayscale Migration (微信平台证书公钥灰度切换)**:
微信商户由 5 年周期平台证书向静态微信支付平台公钥平滑过渡期间的混合运行阶段，该阶段回调验签可能同时接收平台证书序列号与公钥标识签名，需要支持双模并发校验。
_Avoid_: 证书迁移, 公钥替换期, 混合签名

**Alipay Royalty Profit Sharing (支付宝交易分账)**:
支付宝收单体系下基于前置分账冻结声明、分账接收方关系绑定、确认结算与订单多方分账结算实现平台佣金与合作方分账的资金分润生命周期能力。
_Avoid_: 支付宝转账, 余额分润, 商家打款

**User-Confirm Merchant Transfer (微信新版用户确认模式商家转账)**:
微信支付 2025 年全面推行的单笔商家转账主链路（`/v3/fund-app/mch-transfer/transfer-bills`），发起后返回 `WAIT_USER_CONFIRM` 状态与 `package_info` 调起凭据供用户确认收款，并支持在终态前主动撤销转账单（`/cancel`）。
_Avoid_: 新版批次转账, 微信红包打款, 旧版明细单

**Transfer Scene Report Info (转账场景报备信息)**:
新版商家转账按营销活动、劳务报酬、企业赔付等固定场景ID（`transfer_scene_id`）强制附带的报备键值对集合（`info_type` + `info_content`），用于渠道风控合规核验。
_Avoid_: 转账附言, 批次备注, 拓展参数

**Transfer Notify Callback (商家转账异步回调事件)**:
微信新版商家转账单据进入终态（`SUCCESS`、`FAIL`、`CANCELLED`）后由 `MCHTRANSFER.BILL.FINISHED` Webhook 通知经验签与 AES-256-GCM 解密映射的标准化转账结果回调事件。
_Avoid_: 打款通知, 提现回调, BatchTransferCallback

**Order Closed Callback (订单关闭异步回调事件)**:
由渠道明确通知交易已关闭或已撤销（如微信 `CLOSED`/`REVOKED`、无退款语义的支付宝 `TRADE_CLOSED`）且经终态守卫分流至 `onOrderClosed` 的标准化关单回调事件。
_Avoid_: 取消通知, 超时事件, CloseNotifyDTO

**Pay HTTP Properties (全通道网络超时配置)**:
统一纳管微信支付与支付宝底层 HTTP 客户端连接、读取与写入超时时长（`Duration`）的强类型配置对象，执行非正数与整型毫秒溢出前置 Fail-Fast 防卫。
_Avoid_: HttpTimeoutConfig, NetTimeoutProps, 连接池参数
