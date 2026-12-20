# OpenAPI Context

`ateng-boot-openapi` 负责基于 OpenAPI 3.0 与原生 SpringDoc 标准的接口契约治理、生产安全访问守卫拦截、全链路请求头切面透传、强类型模型增强与多业务域分组管理。

## Language

**OpenApiProperties**:
OpenAPI 3.0 / Swagger 接口契约治理与生产安全配置属性类，以 `ateng.boot.openapi` 为前缀，强类型纳管文档元数据、多环境网关 Servers、全局/自定义请求头清单、顶层 Sa-Token 锁头与白名单协同配置（`satoken.enabled`、`login-type`、`token-name`、`auto-whitelist`）、五模生产安全守卫（含 IP 白名单、Token 凭据与 `guard.satoken.login-type` 守卫体系覆盖）、多安全方案（SecuritySchemes）、多业务分组列表及离线导出门面配置。
_Avoid_: SwaggerProperties, DocProperties, SpringDocProperties

**OpenApiGuardFilter**:
最高优先级访问守卫 Servlet 过滤器，在生产环境 `enabled=false` 时执行 404 物理切断防御渗透探测，在开启状态下支持 HTTP Basic 认证挑战、Sa-Token 多账号体系 `StpLogic` 单一真源会话凭据与细粒度角色/权限守卫（`401`/`403` 分级拦截，未注册体系 Fail-Closed 拒绝）、静态 Token 标头守卫及基于 Core `CidrMatcher` 的前置 CIDR / IP 白名单网络防火墙（支持 `trusted-proxies` 授信反代校验），并放行静态前端资源。
_Avoid_: SwaggerFilter, DocAuthFilter, SecurityGuardFilter, OpenApiCidrMatcher

**GuardMode**:
接口文档生产访问守卫模式枚举，定义免密模式（NONE）、HTTP Basic 浏览器原生弹窗模式（BASIC）、Sa-Token 会话凭据桥接模式（SATOKEN）、CIDR/IP 白名单防火墙模式（IP_WHITELIST）与静态令牌标头模式（TOKEN）。
_Avoid_: AuthMode, SecurityMode, DocMode

**GlobalHeaderCustomizer**:
基于 SpringDoc `OperationCustomizer` 的全局请求头自动注入切面，在 AST 构建期自动向每个接口 Operation 追加全链路追踪 `X-Trace-Id`、多租户 `X-Tenant-Id` 及配置驱动的自定义全局请求头列表（如 `X-App-Version` 等），杜绝样板注解膨胀。
_Avoid_: HeaderInjector, OperationHeaderFilter, CommonParamCustomizer

**SecuritySchemesCustomizer**:
通用多鉴权方案自动化配置定制器，支持通过配置驱动向 OpenAPI `Components.securitySchemes` 注册 HTTP Bearer、ApiKey (Header/Query)、OAuth2 等通用安全方案并挂载全局安全要求，激活 Swagger UI 锁头交互。
_Avoid_: AuthSchemeCustomizer, SecurityConfigurator, SchemeRegistrar

**SaTokenSecurityCustomizer**:
弱依赖联动 Sa-Token 鉴权中心的 OpenAPI 定制器，与 `ateng-boot-satoken` 共存时作为唯一锁头拥有者接管配置推导；支持按显式 `token-name` > 自定义 `login-type` 目标 `StpLogic` > 兼容旧配置 > 全局 `tokenName` 级联生成 `Components.securitySchemes` APIKey 认证方案并在全局 `OpenAPI.security` 幂等挂载要求，激活 Swagger UI 右上角“Authorize / 锁头”弹窗。
_Avoid_: SecuritySchemeCustomizer, SaTokenDocCustomizer, SwaggerAuthCustomizer

**OpenApiModelConverter**:
基于 SpringDoc `ModelConverter` 的接口契约模型治理增强器，自动探测实现 Core 模块 `IBaseEnum` 的枚举字段及标注 `@InEnum` 的基础类型字段并追加代码与描述全景字典、保障 `ValidList<E>` 批量入参 100% 渲染为原生 Array JSON 契约，并为 `@FieldSensitive` 脱敏字段无感注入掩码安全警示标签（全量覆盖 Core 18 项 `SensitiveType`）。
_Avoid_: ModelEnhancer, SchemaModifier, ModelInterceptor

**OpenApiExportHelper**:
OpenAPI 3.0 规范契约标准化离线导出门面类，提供将指定业务分组的 OpenAPI 契约高效导出为格式化 JSON / YAML 字符串、`byte[]`、输出流或安全落地至本地文件（`exportToFile`）的能力，支撑 CI/CD 自动化校验与前端 SDK 生成。
_Avoid_: SpecExporter, DocDumper, OpenApiWriter

**OpenApiExportController**:
受管离线契约导出 REST 控制器，受 `OpenApiGuardFilter` 安全防火墙与 `ateng.boot.openapi.export.enabled` 强类型开关管辖，自动为 OpenAPI 规范提供挂载 `Content-Disposition: attachment` 标头的 JSON 与 YAML 规范文件附件下载响应。
_Avoid_: DocExportEndpoint, SpecDownloadController, OpenApiDownloadController

**OpenApiFormat**:
OpenAPI 离线契约导出格式强类型枚举，定义 JSON（对应 `application/json`）与 YAML（对应 `application/yaml`）两种标准契约格式与 MIME 类型映射。
_Avoid_: SpecFormat, DocExportFormat, ExportFormatEnum

**ResultCodeProvider**:
业务状态码字典扩展点 SPI 接口，允许各业务子模块（如订单、支付、用户等）向系统文档 `Info.description` 动态追加专属状态码字典，支持多错误码体系协同。
_Avoid_: ErrorCodeSPI, StatusDictionaryProvider, ResultCodeHook

**ResultCodeDictionaryCustomizer**:
基于 Core 模块通用状态码规范及 `ResultCodeProvider` SPI 的文档字典定制器，自动向 `Info.description` 尾部追加 Markdown 格式的系统状态码全景字典，统一全链路错误码认知。
_Avoid_: ErrorCodeCustomizer, StatusDictionaryCustomizer, ResultCodeTableInjector

**@IgnoreGlobalHeaders**:
声明于 Controller 类或方法上的全局请求头豁免注解，支持精准声明忽略指定的请求头参数名称列表（如 `@IgnoreGlobalHeaders({"X-Tenant-Id"})`），或留空全量豁免所有全局头，由 `GlobalHeaderCustomizer` 识别并跳过注入。
_Avoid_: @SkipHeaders, @ExcludeHeaders, @NoGlobalHeaders

**StandardApiResponseCustomizer**:
标准 HTTP 响应语义补全定制器，自动为 Operation 补全 200/400/401/500 标准响应模型与语义说明，且防御性保留开发者自定义说明。
_Avoid_: ApiResponseFilter, CommonResponseCustomizer, ResponseDescriptor

**OperationGovernanceCustomizer**:
基于零编译期强依赖注解内省的接口治理契约定制器，在 AST 构建期自动探测 `@SaIgnore` 摘除公开接口锁头，并为 `@SaCheckLogin`、`@SaCheckRole`、`@SaCheckPermission`、`@Idempotent`、`@RateLimiter`、`@ApiSign`、`@IpAccessControl`、`@ApiVersion` 自动追加 Markdown 治理契约说明块及 `@ApiSign` 四大验签请求头。
_Avoid_: GovernanceOperationInterceptor, AnnotationDocEnhancer, SecurityNoteCustomizer

**DynamicGroupedOpenApiRegistrar**:
配置驱动的多业务分组动态注册器，实现 `ImportBeanDefinitionRegistrar`，依据 `ateng.boot.openapi.groups` 强类型配置列表（支持正向匹配与 `pathsToExclude` / `packagesToExclude` 排除规则）动态向 Spring 容器注册 `GroupedOpenApi` Bean，并在未配置分组时兜底注册 `default` 全量分组。
_Avoid_: GroupRegistrar, OpenApiGroupConfig, GroupedApiFactory

**OpenApiAutoConfiguration**:
OpenAPI 3.0 接口文档自动化装配入口类，由 Spring Boot 3 规范通过 `AutoConfiguration.imports` 注册并显式早于 `AtengSaTokenAutoConfiguration` 协调顺序，统一装配基础 OpenAPI 契约、/docs 友好重定向路由、安全守卫过滤器、模型转换器、Sa-Token 动态白名单协同配置及各定制器 Bean。
_Avoid_: SwaggerAutoConfiguration, SpringDocAutoConfiguration, DocConfiguration

**OpenApiEnvironmentPostProcessor**:
注册于 `META-INF/spring.factories` 的双关防呆环境后处理器，在 `ateng.boot.openapi.enabled=false` 时以高优先级强制置 `springdoc.api-docs.enabled=false` 与 `springdoc.swagger-ui.enabled=false`，确保关闭总开关后原生 SpringDoc 零端点装配并消除生产自检告警。
_Avoid_: SpringDocDisableProcessor, SwaggerEnvProcessor

**OpenApiSaTokenWhitelistProvider**:
按可选依赖条件装配的 OpenAPI 文档入口动态白名单提供者，在 `ateng.boot.openapi.enabled=true` 且 `auto-whitelist=true` 时按最小权限动态向 `AtengSaTokenInterceptor` 注册已启用的 Swagger UI、OpenAPI 元数据、友好重定向与导出端点路径，禁用时严格不装配并拦截危险通配或根路径误放行。
_Avoid_: SwaggerWhitelistProvider, DocPathWhitelist
