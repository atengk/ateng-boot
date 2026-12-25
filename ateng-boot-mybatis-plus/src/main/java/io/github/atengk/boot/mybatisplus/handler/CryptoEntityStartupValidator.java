package io.github.atengk.boot.mybatisplus.handler;

import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import io.github.atengk.boot.mybatisplus.annotation.FieldEncrypt;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * 透明字段加密实体启动期一致性体检器
 * <p>
 * 在应用启动完成且所有 MyBatis-Plus {@link TableInfo} 初始化完毕后执行四重 Fail-Fast 守卫：
 * <ol>
 *     <li>标注 {@link FieldEncrypt} 却遗漏 {@code @TableField(typeHandler = ...EncryptTypeHandler.class)}（防静默明文落库）；</li>
 *     <li>配置加密 {@code TypeHandler} 却未在实体类开启 {@code @TableName(autoResultMap = true)}（防查询返回未解密密文）；</li>
 *     <li>{@link FieldEncrypt#deterministic()} 与显式子类（{@code Deterministic*} / {@code StrictEncryptTypeHandler}）策略冲突；</li>
 *     <li>存在启用加密字段的实体但未配置独立 {@code secret-key} / {@code keys}（默认阻断启动，仅在显式开启 {@code allow-insecure-dev-key=true} 时放行并输出醒目 ERROR 横幅）。</li>
 * </ol>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-25
 */
public final class CryptoEntityStartupValidator {

    private static final Logger log = LoggerFactory.getLogger(CryptoEntityStartupValidator.class);

    private CryptoEntityStartupValidator() {
    }

    /**
     * 扫描当前已注册的全部 MyBatis-Plus 实体元数据并执行加解密一致性与密钥安全校验
     *
     * @param cryptoProperties 加密模块配置属性
     */
    public static void validateRegisteredEntities(MybatisPlusProperties.CryptoProperties cryptoProperties) {
        validateTableInfos(TableInfoHelper.getTableInfos(), cryptoProperties);
    }

    /**
     * 校验指定 {@link TableInfo} 集合的透明加密配置一致性与默认密钥安全策略（便于单测精准覆盖）
     *
     * @param tableInfos       待校验实体元数据集合
     * @param cryptoProperties 加密模块配置属性
     */
    public static void validateTableInfos(
            List<TableInfo> tableInfos,
            MybatisPlusProperties.CryptoProperties cryptoProperties) {
        if (tableInfos == null || tableInfos.isEmpty()) {
            return;
        }
        boolean checkEntities = cryptoProperties == null || cryptoProperties.isValidateEntitiesOnStartup();
        boolean allowInsecureDevKey = cryptoProperties != null && cryptoProperties.isAllowInsecureDevKey();

        List<String> violations = new ArrayList<>();
        boolean hasAnyEncryptedEntity = false;

        for (TableInfo tableInfo : tableInfos) {
            if (tableInfo == null || tableInfo.getEntityType() == null) {
                continue;
            }
            Class<?> entityType = tableInfo.getEntityType();
            boolean entityHasCryptoHandler = false;

            for (TableFieldInfo fieldInfo : tableInfo.getFieldList()) {
                Field field = fieldInfo.getField();
                FieldEncrypt fieldEncrypt = field != null ? field.getAnnotation(FieldEncrypt.class) : null;
                Class<?> handlerClass = fieldInfo.getTypeHandler();
                boolean isEncryptHandler = handlerClass != null && EncryptTypeHandler.class.isAssignableFrom(handlerClass);

                if (fieldEncrypt != null || isEncryptHandler) {
                    hasAnyEncryptedEntity = true;
                }
                if (!checkEntities) {
                    continue;
                }

                // 规则 1：标注了 @FieldEncrypt 但未绑定 EncryptTypeHandler 及其子类
                if (fieldEncrypt != null && !isEncryptHandler) {
                    violations.add(String.format(
                            "实体 [%s#%s] 标注了 @FieldEncrypt 但未配置 EncryptTypeHandler（可能导致敏感数据静默明文落库），请添加 @TableField(typeHandler = %s.class)",
                            entityType.getName(),
                            fieldInfo.getProperty(),
                            fieldEncrypt.deterministic() ? "DeterministicEncryptTypeHandler" : "EncryptTypeHandler"));
                }

                // 规则 2 & 3：校验 autoResultMap 与确定性注解/处理器冲突
                if (isEncryptHandler) {
                    entityHasCryptoHandler = true;
                    if (fieldEncrypt != null) {
                        boolean isDeterministicSubHandler = DeterministicEncryptTypeHandler.class.isAssignableFrom(handlerClass);
                        boolean isStrictRandomHandler = StrictEncryptTypeHandler.class.isAssignableFrom(handlerClass);
                        if (!fieldEncrypt.deterministic() && isDeterministicSubHandler) {
                            violations.add(String.format(
                                    "实体 [%s#%s] 声明了 @FieldEncrypt(deterministic = false) 却绑定了确定性处理器 [%s]，请统一设置 deterministic = true 或改用 EncryptTypeHandler / StrictEncryptTypeHandler",
                                    entityType.getName(), fieldInfo.getProperty(), handlerClass.getSimpleName()));
                        }
                        if (fieldEncrypt.deterministic() && isStrictRandomHandler) {
                            violations.add(String.format(
                                    "实体 [%s#%s] 声明了 @FieldEncrypt(deterministic = true) 却绑定了随机 IV 处理器 [StrictEncryptTypeHandler]，请改用 StrictDeterministicEncryptTypeHandler",
                                    entityType.getName(), fieldInfo.getProperty()));
                        }
                    }
                }
            }

            if (checkEntities && entityHasCryptoHandler
                    && !tableInfo.isAutoInitResultMap()
                    && (tableInfo.getResultMap() == null || tableInfo.getResultMap().isBlank())) {
                violations.add(String.format(
                        "实体 [%s] 配置了加密 TypeHandler 但未开启 @TableName(autoResultMap = true) 且未指定显式 resultMap（查询将直接返回密文而非明文）",
                        entityType.getName()));
            }
        }

        if (!violations.isEmpty()) {
            throw new IllegalStateException(
                    "MyBatis-Plus 透明字段加密启动期体检发现 " + violations.size() + " 处配置错误，拒绝启动:\n - "
                            + String.join("\n - ", violations));
        }

        // 规则 4：存在加密实体时严禁无声退回内置开发态默认密钥
        if (hasAnyEncryptedEntity && EncryptTypeHandler.isUsingDefaultDevKey()) {
            if (!allowInsecureDevKey) {
                throw new IllegalStateException(
                        "检测到已注册实体启用了透明字段加密，但未配置独立密钥（ateng.boot.mybatis-plus.crypto.secret-key 或 keys）。"
                                + "生产环境严禁使用内置开发态默认密钥，请注入独立安全密钥；若确需本地联调，请显式设置 ateng.boot.mybatis-plus.crypto.allow-insecure-dev-key=true");
            }
            log.error("========================================================================");
            log.error("[SECURITY WARNING] MyBatis-Plus 透明字段加密当前正在使用内置开发态默认密钥！");
            log.error("请勿在生产环境开启 allow-insecure-dev-key=true，务必通过 secret-key 或 keys 注入独立密钥。");
            log.error("========================================================================");
        }
    }
}
