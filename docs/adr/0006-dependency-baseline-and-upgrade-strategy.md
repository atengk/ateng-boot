# 依赖版本基线锁定与升级治理策略

作为通用企业级 Starter 套件与基础设施底座，`ateng-boot` 遵循“**LTS 稳态优先、次版本克制演进、补丁版本及时跟进（Patch Up-to-date）**”的依赖治理原则。

1. **Spring Boot 基线**：锁定 `3.3.x` LTS 生命周期支柱（升级至 `3.3.13` 最新稳定补丁版），暂不跨次版本激进升级至 `3.4.x`。这确保了与下游微服务生态（`ateng-cloud` 所依赖的 Spring Cloud 2023.0.x 及 Spring Cloud Alibaba 生态）保持 100% 二进制兼容，规避底层 Bean 注入规则调整与破坏性变更。
2. **MyBatis-Plus 基线**：升级至 `3.5.19`，全面受益于 `mybatis-plus-jsqlparser`（JSqlParser `5.4`）增强与多租户/数据权限/防全表安全修复，并修复 `3.5.17` 上游 JAR 清单缺失 `Implementation-Version` 导致启动 Banner 打印 `null` 的问题。
3. **生态协同锁定与受控演进**：对与 Spring Boot 3.3.x 强绑定的生态组件（`org.springdoc:*` 锁定 `2.6.x`）及跨库耦合组件（`dev.langchain4j:*` 锁定 `0.36.x`、`org.bsc.langgraph4j:*` 锁定 `1.3.x`），在 Dependabot 中显式屏蔽 `semver-major` 与 `semver-minor`；对已通过全量回归验证并人工锁定基线的外部 SDK、测试替身与构建发布插件（`redisson`、`software.amazon.awssdk:*`、`commons-net`、`commons-io`、`org.apache.sshd:*`、`pdfbox`、`milvus-sdk-java`、`spring-boot-admin-*`、`alipay-sdk-java`、`greenmail-junit5`、`maven-jar-plugin`、`maven-source-plugin`、`central-publishing-maven-plugin`），在 `.github/dependabot.yml` 中全量忽略常规版本更新，后续按需人工立项升级。
4. **双分支与双轨 Dependabot 升级通道**：`.github/dependabot.yml` 统一以活跃开发分支 `dev` 为目标分支（对齐 [ADR-0009](./0009-dual-branch-workflow-main-release-and-dev-active.md)），不再直接冲击只读发布分支 `main`；Maven 自动更新拆分为 `maven-patches`（仅补丁）与 `maven-minors`（仅次版本）双轨分组，避免大跨度次版本升级阻塞低风险安全补丁合入。
5. **准出测试红线**：任何外部依赖版本的升级调整，均以全工程自动化测试套件（含 H2 内存库端到端集成测试）100% 绿色回归作为准出验收标准。
