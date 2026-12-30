package io.github.atengk.boot.mybatisplus.handler;

import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.core.util.HexUtil;
import io.github.atengk.boot.core.util.HkdfUtil;
import io.github.atengk.boot.core.util.HmacUtil;
import io.github.atengk.boot.mybatisplus.annotation.FieldEncrypt;
import io.github.atengk.boot.mybatisplus.enums.CryptoAlgorithm;
import io.github.atengk.boot.mybatisplus.enums.CryptoWriteVersion;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.AEADBadTagException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 数据持久层透明加解密 MyBatis 类型处理器
 * <p>
 * 主协议流程与安全契约：
 * <ol>
 *     <li>默认以 {@code v2:<alg>:<keyId>:<base64(iv || cipher || tag)>} AEAD 认证加密协议写入，
 *     支持 {@code AES_GCM} / {@code SM4_GCM}（随机 12 字节 IV）及 {@code AES_SIV} / {@code SM4_SIV}
 *     （域隔离 HKDF 子密钥 + HMAC-SHA256 / HmacSM3 合成 12 字节 SIV + 128-bit GCM 认证标签，解密时恒定时间二次复算校验 SIV）；</li>
 *     <li>读取时自动识别 {@code v2:} 多密钥环密文、{@code v1:} 历史 AES-CBC 密文与无前缀存量密文/明文，实现零停机算法演进与密钥轮换；</li>
 *     <li>通过 {@link #EncryptTypeHandler(Class, Field)} 自动感知字段上的 {@link FieldEncrypt#deterministic()} 与
 *     {@link FieldEncrypt#failOnDecryptError()} 元数据，同时兼容显式子类（{@code Deterministic*} / {@code Strict*}）；</li>
 *     <li>全局密钥环以不可变快照 {@code CryptoKeyState} 原子替换，热路径无锁读取、返回防御性副本且所有临时明文/MAC 缓冲确定性抹零。</li>
 * </ol>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class EncryptTypeHandler extends BaseTypeHandler<String> {

    private static final Logger log = LoggerFactory.getLogger(EncryptTypeHandler.class);

    // ==================== 协议常量与域隔离标识 ====================

    /**
     * V1 历史密文版本前缀标识（AES-CBC + 16 字节 IV，保持跨版本读取与灰度回滚兼容）
     */
    public static final String CIPHER_PREFIX_V1 = "v1:";

    /**
     * V2 认证加密密文版本前缀标识（格式：{@code v2:<alg>:<keyId>:<base64Payload>}）
     */
    public static final String CIPHER_PREFIX_V2 = "v2:";

    /**
     * 默认密钥环标识
     */
    public static final String DEFAULT_KEY_ID = "default";

    private static final String ALG_AES_GCM = "AES_GCM";
    private static final String ALG_SM4_GCM = "SM4_GCM";
    private static final String ALG_AES_SIV = "AES_SIV";
    private static final String ALG_SM4_SIV = "SM4_SIV";

    private static final String PREFIX_BASE64 = "base64:";
    private static final String PREFIX_HEX = "hex:";
    private static final String PREFIX_RAW = "raw:";

    private static final int V2_MIN_PACKED_BYTES = CryptoUtil.DEFAULT_GCM_IV_SIZE + (CryptoUtil.GCM_TAG_LENGTH / 8);

    /**
     * 固定 HKDF 域盐值（确保相同主密钥与 keyId 在各节点派生结果完全一致）
     */
    private static final byte[] HKDF_SALT_V2 =
            "io.github.atengk.boot.mybatisplus.crypto.v2".getBytes(StandardCharsets.UTF_8);

    /**
     * 开发态兜底默认密钥种子（生产环境开启加密实体时须配置独立密钥，由启动体检强制守卫）
     */
    private static final byte[] DEFAULT_SECRET_KEY_BYTES =
            DigestUtil.sha256("io.github.atengk.boot.mybatisplus.crypto.default");

    private static final KeyMaterial DEFAULT_KEY_MATERIAL =
            deriveKeyMaterial(DEFAULT_KEY_ID, DEFAULT_SECRET_KEY_BYTES, DEFAULT_SECRET_KEY_BYTES);

    private static final CryptoKeyState DEFAULT_STATE = new CryptoKeyState(
            CryptoAlgorithm.AES_GCM,
            CryptoWriteVersion.V2,
            DEFAULT_KEY_ID,
            null,
            true,
            Map.of(DEFAULT_KEY_ID, DEFAULT_KEY_MATERIAL)
    );

    // ==================== 原子不可变全局密钥状态 ====================

    /**
     * 当前全局生效的不可变加密配置快照（原子发布，热路径无锁读取）
     */
    private static volatile CryptoKeyState keyState = DEFAULT_STATE;

    /**
     * 全局解密失败快速报错开关（默认 false，支持通过 ateng.boot.mybatis-plus.crypto.fail-on-decrypt-error 注入）
     */
    private static volatile boolean globalFailOnDecryptError = false;

    // ==================== 实例级字段策略 ====================

    /**
     * 当前处理器实例是否启用确定性加密模式
     */
    private final boolean deterministic;

    /**
     * 当前处理器实例的列级解密失败快速报错覆盖配置（null 表示继承全局开关）
     */
    private final Boolean failOnDecryptErrorOverride;

    /**
     * 默认构造器（随机 IV 加密，遵循全局 failOnDecryptError 配置）
     */
    public EncryptTypeHandler() {
        this(false, null);
    }

    /**
     * MyBatis 类型构造器（仅传入目标类型时沿用默认随机 IV 与全局报错策略）
     *
     * @param type 目标字段类型
     */
    public EncryptTypeHandler(Class<?> type) {
        this(false, null);
    }

    /**
     * MyBatis-Plus 字段感知构造器：自动读取字段上的 {@link FieldEncrypt} 注解属性，
     * 原生激活列级 {@code deterministic} 与 {@code failOnDecryptError} 策略。
     *
     * @param type  目标字段类型
     * @param field 目标实体字段元信息
     */
    public EncryptTypeHandler(Class<?> type, Field field) {
        this(resolveFieldDeterministic(field), resolveFieldFailOnDecryptError(field));
    }

    /**
     * 受保护构造器（支持列级严格模式处理器显式覆写 failOnDecryptError 策略）
     *
     * @param failOnDecryptError 检测到受管密文解密失败时是否快速报错
     */
    protected EncryptTypeHandler(boolean failOnDecryptError) {
        this(false, failOnDecryptError);
    }

    /**
     * 受保护全参构造器（供子类显式指定确定性与严格报错覆写策略）
     *
     * @param deterministic              是否启用确定性加密
     * @param failOnDecryptErrorOverride 列级严格报错覆写（null 表示继承全局配置）
     */
    protected EncryptTypeHandler(boolean deterministic, Boolean failOnDecryptErrorOverride) {
        this.deterministic = deterministic;
        this.failOnDecryptErrorOverride = failOnDecryptErrorOverride;
    }

    // ==================== 全局配置与密钥环治理 API ====================

    /**
     * 基于完整强类型属性一次性原子更新全局加密策略、算法、写入版本与多密钥环快照
     *
     * @param props 透明加密配置属性（为 null 时重置为出厂默认状态）
     */
    public static void configure(MybatisPlusProperties.CryptoProperties props) {
        if (props == null) {
            resetGlobalConfig();
            return;
        }
        CryptoAlgorithm algorithm = props.getAlgorithm() != null ? props.getAlgorithm() : CryptoAlgorithm.AES_GCM;
        CryptoWriteVersion writeVersion = props.getWriteVersion() != null ? props.getWriteVersion() : CryptoWriteVersion.V2;
        String activeKeyId = (props.getActiveKeyId() != null && !props.getActiveKeyId().isBlank())
                ? props.getActiveKeyId().trim()
                : DEFAULT_KEY_ID;
        String rawLegacySecret = (props.getSecretKey() != null && !props.getSecretKey().isBlank())
                ? props.getSecretKey().trim()
                : null;
        Map<String, String> configuredKeys = props.getKeys() != null ? props.getKeys() : Collections.emptyMap();

        Map<String, KeyMaterial> ring = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : configuredKeys.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()
                    || entry.getValue() == null || entry.getValue().isBlank()) {
                continue;
            }
            String keyId = entry.getKey().trim();
            ring.put(keyId, buildKeyMaterial(keyId, entry.getValue().trim()));
        }

        boolean usingDevKey;
        if (ring.isEmpty()) {
            if (rawLegacySecret != null) {
                ring.put(activeKeyId, buildKeyMaterial(activeKeyId, rawLegacySecret));
                usingDevKey = false;
            } else {
                ring.put(activeKeyId, deriveKeyMaterial(activeKeyId, DEFAULT_SECRET_KEY_BYTES, DEFAULT_SECRET_KEY_BYTES));
                usingDevKey = true;
            }
        } else {
            // 若同时保留了历史 secretKey 且当前环中尚未收录 activeKeyId 或 default，则一并纳入以兼容历史 v1 密文解密
            if (rawLegacySecret != null) {
                if (!ring.containsKey(activeKeyId)) {
                    ring.put(activeKeyId, buildKeyMaterial(activeKeyId, rawLegacySecret));
                } else if (!ring.containsKey(DEFAULT_KEY_ID)) {
                    ring.put(DEFAULT_KEY_ID, buildKeyMaterial(DEFAULT_KEY_ID, rawLegacySecret));
                }
            }
            if (!ring.containsKey(activeKeyId)) {
                throw new IllegalArgumentException(
                        "加密密钥环 ateng.boot.mybatis-plus.crypto.keys 未包含激活主密钥 activeKeyId=[" + activeKeyId + "]");
            }
            usingDevKey = false;
        }

        keyState = new CryptoKeyState(
                algorithm,
                writeVersion,
                activeKeyId,
                rawLegacySecret,
                usingDevKey,
                Map.copyOf(ring)
        );
        globalFailOnDecryptError = props.isFailOnDecryptError();
    }

    /**
     * 对称重置全部全局加密静态状态至出厂默认值（容器销毁或单测 {@code @AfterEach} 复位用）
     */
    public static void resetGlobalConfig() {
        keyState = DEFAULT_STATE;
        globalFailOnDecryptError = false;
    }

    /**
     * 配置全局解密失败快速报错开关
     *
     * @param failOnDecryptError true 时针对受管密文解密失败快速抛出 {@link IllegalStateException}；false 时保持 WARN 降级返回原值
     */
    public static void setGlobalFailOnDecryptError(boolean failOnDecryptError) {
        globalFailOnDecryptError = failOnDecryptError;
    }

    /**
     * 获取当前全局解密失败快速报错开关状态
     *
     * @return true 若已开启全局解密失败快速报错
     */
    public static boolean isGlobalFailOnDecryptError() {
        return globalFailOnDecryptError;
    }

    /**
     * 配置全局加解密主密钥（单密钥快捷入口，保留向后兼容）
     *
     * @param secretKey 密钥字符串（支持 {@code base64:} / {@code hex:} / {@code raw:} 前缀、标准 Base64 或口令）；
     *                  若为 null 或空串则回退至开发态默认派生密钥
     */
    public static void setGlobalSecretKey(String secretKey) {
        CryptoKeyState current = keyState;
        if (secretKey == null || secretKey.isBlank()) {
            keyState = new CryptoKeyState(
                    current.algorithm,
                    current.writeVersion,
                    DEFAULT_KEY_ID,
                    null,
                    true,
                    Map.of(DEFAULT_KEY_ID, DEFAULT_KEY_MATERIAL)
            );
        } else {
            String trimmed = secretKey.trim();
            KeyMaterial material = buildKeyMaterial(DEFAULT_KEY_ID, trimmed);
            keyState = new CryptoKeyState(
                    current.algorithm,
                    current.writeVersion,
                    DEFAULT_KEY_ID,
                    trimmed,
                    false,
                    Map.of(DEFAULT_KEY_ID, material)
            );
        }
    }

    /**
     * 获取当前生效的全局单密钥配置字符串
     *
     * @return 密钥字符串；未显式配置时返回 null
     */
    public static String getGlobalSecretKey() {
        return keyState.legacyGlobalSecretKey;
    }

    /**
     * 设置全局对称算法（AES_GCM 或国密 SM4_GCM）
     *
     * @param algorithm 对称算法枚举
     */
    public static void setGlobalAlgorithm(CryptoAlgorithm algorithm) {
        CryptoKeyState current = keyState;
        CryptoAlgorithm resolved = algorithm != null ? algorithm : CryptoAlgorithm.AES_GCM;
        keyState = new CryptoKeyState(
                resolved,
                current.writeVersion,
                current.activeKeyId,
                current.legacyGlobalSecretKey,
                current.usingDefaultDevKey,
                current.keyRing
        );
    }

    /**
     * 获取当前生效的全局对称算法
     *
     * @return 当前加密算法
     */
    public static CryptoAlgorithm getGlobalAlgorithm() {
        return keyState.algorithm;
    }

    /**
     * 设置全局密文写入协议版本（V2 或兼容回滚用的 V1）
     *
     * @param writeVersion 写入协议版本
     */
    public static void setGlobalWriteVersion(CryptoWriteVersion writeVersion) {
        CryptoKeyState current = keyState;
        CryptoWriteVersion resolved = writeVersion != null ? writeVersion : CryptoWriteVersion.V2;
        keyState = new CryptoKeyState(
                current.algorithm,
                resolved,
                current.activeKeyId,
                current.legacyGlobalSecretKey,
                current.usingDefaultDevKey,
                current.keyRing
        );
    }

    /**
     * 获取当前生效的全局密文写入协议版本
     *
     * @return 写入协议版本
     */
    public static CryptoWriteVersion getGlobalWriteVersion() {
        return keyState.writeVersion;
    }

    /**
     * 获取当前激活的写入主密钥标识
     *
     * @return 激活密钥 ID
     */
    public static String getActiveKeyId() {
        return keyState.activeKeyId;
    }

    /**
     * 判断当前是否仍处于内置开发态默认密钥状态（未显式配置 secretKey 或 keys）
     *
     * @return true 若仍使用内置默认密钥
     */
    public static boolean isUsingDefaultDevKey() {
        return keyState.usingDefaultDevKey;
    }

    /**
     * 判断给定文本是否带有框架受管密文协议前缀（{@code v1:} 或 {@code v2:}）
     *
     * @param value 待探测字符串
     * @return true 若为框架受管密文
     */
    public static boolean isManagedCiphertext(String value) {
        return value != null && (value.startsWith(CIPHER_PREFIX_V2) || value.startsWith(CIPHER_PREFIX_V1));
    }

    /**
     * 获取当前实例是否启用确定性加密模式
     *
     * @return true 若为确定性模式
     */
    public boolean isDeterministic() {
        return deterministic;
    }

    /**
     * 解析当前 TypeHandler 实例实际生效的解密失败快速报错策略
     *
     * @return true 若应快速报错
     */
    protected boolean resolveFailOnDecryptError() {
        return failOnDecryptErrorOverride != null ? failOnDecryptErrorOverride : globalFailOnDecryptError;
    }

    // ==================== MyBatis TypeHandler 读写入口 ====================

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, String parameter, JdbcType jdbcType) throws SQLException {
        ps.setString(i, deterministic ? encryptDeterministic(parameter) : encrypt(parameter));
    }

    @Override
    public String getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return decrypt(rs.getString(columnName), resolveFailOnDecryptError());
    }

    @Override
    public String getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return decrypt(rs.getString(columnIndex), resolveFailOnDecryptError());
    }

    @Override
    public String getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return decrypt(cs.getString(columnIndex), resolveFailOnDecryptError());
    }

    // ==================== 核心加解密门面 ====================

    /**
     * 对明文字符串执行概率性随机 IV 加密
     * <p>
     * 默认输出 {@code v2:<AES_GCM|SM4_GCM>:<keyId>:<base64(12B IV || cipher || 16B Tag)>}；
     * 当全局 {@code writeVersion=V1} 时输出历史兼容的 {@code v1:} AES-CBC 密文。
     * </p>
     *
     * @param plaintext 明文字符串
     * @return 带版本前缀的 Base64 组合密文字符串；若明文为 null 或空串则原样返回
     */
    public static String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isEmpty()) {
            return plaintext;
        }
        CryptoKeyState state = keyState;
        KeyMaterial material = state.activeKey();
        if (state.writeVersion == CryptoWriteVersion.V1) {
            return encryptV1Random(plaintext, material.v1AesKey);
        }
        return encryptV2Random(plaintext, state.algorithm, state.activeKeyId, material);
    }

    /**
     * 对明文字符串执行确定性加密（支持 EQ / NE / IN / NOT_IN 等精确等值检索）
     * <p>
     * 默认输出 {@code v2:<AES_SIV|SM4_SIV>:<keyId>:<base64(12B SIV || cipher || 16B Tag)>}，
     * 兼具“同密文可检索”与“AEAD 128-bit 完整性防篡改 + 域隔离防跨用途攻击”；
     * 当全局 {@code writeVersion=V1} 时输出历史兼容的 {@code v1:} HMAC-SHA256 SIV + AES-CBC 密文。
     * </p>
     *
     * @param plaintext 明文字符串
     * @return 带版本前缀的确定性密文字符串；若明文为 null 或空串则原样返回
     */
    public static String encryptDeterministic(String plaintext) {
        if (plaintext == null || plaintext.isEmpty()) {
            return plaintext;
        }
        CryptoKeyState state = keyState;
        KeyMaterial material = state.activeKey();
        if (state.writeVersion == CryptoWriteVersion.V1) {
            return encryptV1Deterministic(plaintext, material.v1AesKey);
        }
        return encryptV2Deterministic(plaintext, state.algorithm, state.activeKeyId, material);
    }

    /**
     * 对受管密文执行透明解密（自动识别 {@code v2:} 多密钥环 AEAD/SIV、{@code v1:} AES-CBC 与无前缀历史数据，遵循全局报错策略）
     *
     * @param ciphertext 密文字符串
     * @return 解密后的真实明文；若密文为 null 或空串则原样返回
     */
    public static String decrypt(String ciphertext) {
        return decrypt(ciphertext, globalFailOnDecryptError);
    }

    /**
     * 对受管密文执行透明解密（显式控制受管密文解密失败时的快速报错策略）
     *
     * @param ciphertext         密文字符串
     * @param failOnDecryptError true 时检测到 {@code v2:} 或 {@code v1:} 受管密文发生格式非法、密钥缺失/错配、
     *                           认证标签篡改或截断立即抛出 {@link IllegalStateException}；false 时记录 WARN 日志并降级返回原值
     * @return 解密后的真实明文；若密文为 null、空串或无受管前缀的合法历史明文则安全原样返回
     */
    public static String decrypt(String ciphertext, boolean failOnDecryptError) {
        if (ciphertext == null || ciphertext.isEmpty()) {
            return ciphertext;
        }
        CryptoKeyState state = keyState;
        if (ciphertext.startsWith(CIPHER_PREFIX_V2)) {
            return decryptV2(ciphertext, state, failOnDecryptError);
        }
        return decryptV1OrLegacy(ciphertext, state, failOnDecryptError);
    }

    /**
     * 获取当前生效的 16/24/32 字节兼容主密钥数组防御性副本（杜绝调用方原地篡改内部密钥状态）
     *
     * @return 当前激活主密钥字节数组的独立拷贝
     */
    public static byte[] resolveKeyBytes() {
        return keyState.activeKey().v1AesKey.clone();
    }

    // ==================== V2 AEAD / SIV-AEAD 实现 ====================

    private static String encryptV2Random(String plaintext, CryptoAlgorithm algorithm, String keyId, KeyMaterial material) {
        String algToken = (algorithm == CryptoAlgorithm.SM4_GCM) ? ALG_SM4_GCM : ALG_AES_GCM;
        String header = CIPHER_PREFIX_V2 + algToken + ":" + keyId;
        byte[] aad = header.getBytes(StandardCharsets.UTF_8);
        byte[] plainBytes = plaintext.getBytes(StandardCharsets.UTF_8);
        try {
            byte[] packed = (algorithm == CryptoAlgorithm.SM4_GCM)
                    ? CryptoUtil.encryptSm4GcmPacked(plainBytes, material.sm4GcmKey, aad)
                    : CryptoUtil.encryptGcmPacked(plainBytes, material.aesGcmKey, aad);
            return header + ":" + CryptoUtil.encodeBase64(packed);
        } catch (Exception e) {
            throw new IllegalStateException("数据持久化 v2 加密失败（算法: " + algToken + "）", e);
        } finally {
            Arrays.fill(plainBytes, (byte) 0);
        }
    }

    private static String encryptV2Deterministic(String plaintext, CryptoAlgorithm algorithm, String keyId, KeyMaterial material) {
        boolean isSm4 = (algorithm == CryptoAlgorithm.SM4_GCM);
        String algToken = isSm4 ? ALG_SM4_SIV : ALG_AES_SIV;
        String header = CIPHER_PREFIX_V2 + algToken + ":" + keyId;
        byte[] aad = header.getBytes(StandardCharsets.UTF_8);
        byte[] plainBytes = plaintext.getBytes(StandardCharsets.UTF_8);
        byte[] siv = null;
        try {
            siv = computeV2Siv(isSm4, aad, plainBytes, isSm4 ? material.sm4SivMacKey : material.aesSivMacKey);
            byte[] cipherAndTag = isSm4
                    ? CryptoUtil.encryptSm4Gcm(plainBytes, material.sm4SivEncKey, siv, aad)
                    : CryptoUtil.encryptGcm(plainBytes, material.aesSivEncKey, siv, aad);
            byte[] packed = new byte[siv.length + cipherAndTag.length];
            System.arraycopy(siv, 0, packed, 0, siv.length);
            System.arraycopy(cipherAndTag, 0, packed, siv.length, cipherAndTag.length);
            return header + ":" + CryptoUtil.encodeBase64(packed);
        } catch (Exception e) {
            throw new IllegalStateException("数据持久化 v2 确定性加密失败（算法: " + algToken + "）", e);
        } finally {
            Arrays.fill(plainBytes, (byte) 0);
            if (siv != null) {
                Arrays.fill(siv, (byte) 0);
            }
        }
    }

    private static String decryptV2(String ciphertext, CryptoKeyState state, boolean failOnDecryptError) {
        // 解析头部协议格式：v2:<alg>:<keyId>:<base64Payload>
        int firstColon = CIPHER_PREFIX_V2.length() - 1;
        int secondColon = ciphertext.indexOf(':', firstColon + 1);
        int thirdColon = secondColon > 0 ? ciphertext.indexOf(':', secondColon + 1) : -1;
        if (secondColon <= firstColon + 1 || thirdColon <= secondColon + 1 || thirdColon >= ciphertext.length() - 1) {
            return handleManagedDecryptError(
                    ciphertext, failOnDecryptError,
                    "数据持久化 v2 密文解密失败：协议头格式非法（期望 v2:<alg>:<keyId>:<payload>）", null);
        }

        String algToken = ciphertext.substring(firstColon + 1, secondColon);
        String keyId = ciphertext.substring(secondColon + 1, thirdColon);
        String base64Payload = ciphertext.substring(thirdColon + 1);
        KeyMaterial material = state.keyRing.get(keyId);
        if (material == null) {
            return handleManagedDecryptError(
                    ciphertext, failOnDecryptError,
                    "数据持久化 v2 密文解密失败：当前密钥环未找到对应的 keyId=[" + keyId + "]（请核对 keys 轮换配置）", null);
        }

        byte[] packed;
        try {
            packed = CryptoUtil.decodeBase64(base64Payload);
        } catch (Exception e) {
            return handleManagedDecryptError(
                    ciphertext, failOnDecryptError,
                    "数据持久化 v2 密文解密失败：检测到 v2 密文前缀但 Base64 格式非法（可能存在密文损坏）", e);
        }

        if (packed == null || packed.length < V2_MIN_PACKED_BYTES) {
            return handleManagedDecryptError(
                    ciphertext, failOnDecryptError,
                    "数据持久化 v2 密文解密失败：密文载荷长度不足（可能发生截断或损坏）", null);
        }

        String header = ciphertext.substring(0, thirdColon);
        byte[] aad = header.getBytes(StandardCharsets.UTF_8);
        byte[] iv = Arrays.copyOfRange(packed, 0, CryptoUtil.DEFAULT_GCM_IV_SIZE);
        byte[] cipherAndTag = Arrays.copyOfRange(packed, CryptoUtil.DEFAULT_GCM_IV_SIZE, packed.length);
        byte[] decrypted = null;
        byte[] expectedSiv = null;
        try {
            switch (algToken) {
                case ALG_AES_GCM -> decrypted = CryptoUtil.decryptGcm(cipherAndTag, material.aesGcmKey, iv, aad);
                case ALG_SM4_GCM -> decrypted = CryptoUtil.decryptSm4Gcm(cipherAndTag, material.sm4GcmKey, iv, aad);
                case ALG_AES_SIV -> {
                    decrypted = CryptoUtil.decryptGcm(cipherAndTag, material.aesSivEncKey, iv, aad);
                    expectedSiv = computeV2Siv(false, aad, decrypted, material.aesSivMacKey);
                    if (!CryptoUtil.constantTimeEquals(iv, expectedSiv)) {
                        throw new IllegalStateException("v2 AES_SIV 合成初始化向量校验不一致",
                                new AEADBadTagException("SIV integrity verification failed"));
                    }
                }
                case ALG_SM4_SIV -> {
                    decrypted = CryptoUtil.decryptSm4Gcm(cipherAndTag, material.sm4SivEncKey, iv, aad);
                    expectedSiv = computeV2Siv(true, aad, decrypted, material.sm4SivMacKey);
                    if (!CryptoUtil.constantTimeEquals(iv, expectedSiv)) {
                        throw new IllegalStateException("v2 SM4_SIV 合成初始化向量校验不一致",
                                new AEADBadTagException("SIV integrity verification failed"));
                    }
                }
                default -> {
                    return handleManagedDecryptError(
                            ciphertext, failOnDecryptError,
                            "数据持久化 v2 密文解密失败：不支持的算法标识 [" + algToken + "]", null);
                }
            }
            return decodeUtf8(decrypted, failOnDecryptError);
        } catch (Exception e) {
            return handleManagedDecryptError(
                    ciphertext, failOnDecryptError,
                    "数据持久化 v2 密文解密或认证校验失败（算法: " + algToken + ", keyId: " + keyId + "，请检查密钥是否一致或密文是否遭篡改）",
                    e);
        } finally {
            Arrays.fill(iv, (byte) 0);
            if (decrypted != null) {
                Arrays.fill(decrypted, (byte) 0);
            }
            if (expectedSiv != null) {
                Arrays.fill(expectedSiv, (byte) 0);
            }
        }
    }

    /**
     * 计算 v2 SIV-AEAD 的 12 字节合成初始化向量：MAC(K_siv, aad || 0x00 || plaintext)[0..12)
     */
    private static byte[] computeV2Siv(boolean sm3, byte[] aad, byte[] plainBytes, byte[] macKey) {
        byte[] macInput = new byte[aad.length + 1 + plainBytes.length];
        byte[] mac = null;
        try {
            System.arraycopy(aad, 0, macInput, 0, aad.length);
            macInput[aad.length] = 0x00;
            System.arraycopy(plainBytes, 0, macInput, aad.length + 1, plainBytes.length);
            mac = sm3 ? HmacUtil.hmacSm3(macInput, macKey) : HmacUtil.hmacSha256(macInput, macKey);
            return Arrays.copyOf(mac, CryptoUtil.DEFAULT_GCM_IV_SIZE);
        } finally {
            Arrays.fill(macInput, (byte) 0);
            if (mac != null) {
                Arrays.fill(mac, (byte) 0);
            }
        }
    }

    // ==================== V1 历史兼容实现（AES-CBC） ====================

    private static String encryptV1Random(String plaintext, byte[] keyBytes) {
        byte[] plainBytes = plaintext.getBytes(StandardCharsets.UTF_8);
        try {
            byte[] iv = CryptoUtil.generateIv();
            byte[] cipherBytes = CryptoUtil.encryptCbc(plainBytes, keyBytes, iv);
            byte[] combined = new byte[iv.length + cipherBytes.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(cipherBytes, 0, combined, iv.length, cipherBytes.length);
            return CIPHER_PREFIX_V1 + CryptoUtil.encodeBase64(combined);
        } catch (Exception e) {
            throw new IllegalStateException("数据持久化 v1 加密失败", e);
        } finally {
            Arrays.fill(plainBytes, (byte) 0);
        }
    }

    private static String encryptV1Deterministic(String plaintext, byte[] keyBytes) {
        byte[] plainBytes = plaintext.getBytes(StandardCharsets.UTF_8);
        byte[] hmac = null;
        byte[] siv = null;
        try {
            hmac = HmacUtil.hmacSha256(plainBytes, keyBytes);
            siv = Arrays.copyOfRange(hmac, 0, CryptoUtil.DEFAULT_CBC_IV_SIZE);
            byte[] cipherBytes = CryptoUtil.encryptCbc(plainBytes, keyBytes, siv);
            byte[] combined = new byte[siv.length + cipherBytes.length];
            System.arraycopy(siv, 0, combined, 0, siv.length);
            System.arraycopy(cipherBytes, 0, combined, siv.length, cipherBytes.length);
            return CIPHER_PREFIX_V1 + CryptoUtil.encodeBase64(combined);
        } catch (Exception e) {
            throw new IllegalStateException("数据持久化 v1 确定性加密失败", e);
        } finally {
            Arrays.fill(plainBytes, (byte) 0);
            if (hmac != null) {
                Arrays.fill(hmac, (byte) 0);
            }
            if (siv != null) {
                Arrays.fill(siv, (byte) 0);
            }
        }
    }

    private static String decryptV1OrLegacy(String ciphertext, CryptoKeyState state, boolean failOnDecryptError) {
        boolean hasV1Prefix = ciphertext.startsWith(CIPHER_PREFIX_V1);
        String rawCiphertext = hasV1Prefix ? ciphertext.substring(CIPHER_PREFIX_V1.length()) : ciphertext;

        byte[] combined;
        try {
            combined = CryptoUtil.decodeBase64(rawCiphertext);
        } catch (Exception e) {
            if (failOnDecryptError && hasV1Prefix) {
                throw new IllegalStateException(
                        "数据持久化密文解密失败：检测到 v1 密文前缀但 Base64 格式非法（可能存在密文损坏）", e);
            }
            if (hasV1Prefix) {
                log.warn("v1 密文 Base64 解码失败，安全回退至原始值: {}", e.getMessage());
            }
            return ciphertext;
        }

        if (combined == null || combined.length <= CryptoUtil.DEFAULT_CBC_IV_SIZE) {
            if (failOnDecryptError && hasV1Prefix) {
                throw new IllegalStateException(
                        "数据持久化密文解密失败：检测到 v1 密文前缀但密文载荷长度不足（可能发生截断或损坏）");
            }
            return ciphertext;
        }

        byte[] iv = Arrays.copyOfRange(combined, 0, CryptoUtil.DEFAULT_CBC_IV_SIZE);
        byte[] cipherBytes = Arrays.copyOfRange(combined, CryptoUtil.DEFAULT_CBC_IV_SIZE, combined.length);
        Exception lastException = null;

        // 1. 优先尝试当前激活主密钥解密
        KeyMaterial active = state.activeKey();
        try {
            return decryptV1WithKey(cipherBytes, active.v1AesKey, iv, failOnDecryptError && hasV1Prefix);
        } catch (Exception e) {
            lastException = e;
        }

        // 2. 若配置了多密钥环，遍历其余历史密钥平滑解密存量 v1 密文（强制严格 UTF-8 校验防 CBC 错误填充偶发碰撞）
        if (state.keyRing.size() > 1) {
            for (Map.Entry<String, KeyMaterial> entry : state.keyRing.entrySet()) {
                if (entry.getKey().equals(state.activeKeyId)) {
                    continue;
                }
                try {
                    return decryptV1WithKey(cipherBytes, entry.getValue().v1AesKey, iv, true);
                } catch (Exception e) {
                    lastException = e;
                }
            }
        }

        if (failOnDecryptError && hasV1Prefix) {
            throw new IllegalStateException(
                    "数据持久化密文解密失败：检测到 v1 密文前缀但 AES 解密异常（请检查 ateng.boot.mybatis-plus.crypto.secret-key / keys 配置是否跨节点一致或密文是否损坏）",
                    lastException);
        }
        log.warn("密文解密失败或数据为历史明文，安全回退至原始值: {}", lastException != null ? lastException.getMessage() : "unknown");
        return ciphertext;
    }

    private static String decryptV1WithKey(byte[] cipherBytes, byte[] keyBytes, byte[] iv, boolean strictUtf8) throws Exception {
        byte[] decrypted = CryptoUtil.decryptCbc(cipherBytes, keyBytes, iv);
        try {
            return decodeUtf8(decrypted, strictUtf8);
        } finally {
            if (decrypted != null) {
                Arrays.fill(decrypted, (byte) 0);
            }
        }
    }

    // ==================== 内部工具与密钥派生 ====================

    private static String handleManagedDecryptError(String ciphertext, boolean failOnDecryptError, String message, Exception cause) {
        if (failOnDecryptError) {
            if (cause != null) {
                throw new IllegalStateException(message, cause);
            }
            throw new IllegalStateException(message);
        }
        log.warn("{}，已按降级策略安全回退至原始值", message);
        return ciphertext;
    }

    private static String decodeUtf8(byte[] bytes, boolean strictUtf8) throws Exception {
        if (bytes == null) {
            return null;
        }
        if (strictUtf8) {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static KeyMaterial buildKeyMaterial(String keyId, String rawKeyConfig) {
        ParsedKey parsed = parseKeyMaterial(rawKeyConfig);
        try {
            return deriveKeyMaterial(keyId, parsed.v1AesKey, parsed.v2Ikm);
        } finally {
            Arrays.fill(parsed.v2Ikm, (byte) 0);
        }
    }

    private static KeyMaterial deriveKeyMaterial(String keyId, byte[] v1AesKey, byte[] v2Ikm) {
        byte[] aesGcmKey = HkdfUtil.deriveKey(v2Ikm, HKDF_SALT_V2, "ateng:mp:v2:aes-gcm:" + keyId, 32);
        byte[] sm4GcmKey = HkdfUtil.deriveKeySm3(v2Ikm, HKDF_SALT_V2, "ateng:mp:v2:sm4-gcm:" + keyId, CryptoUtil.SM4_KEY_SIZE);
        byte[] aesSivMacKey = HkdfUtil.deriveKey(v2Ikm, HKDF_SALT_V2, "ateng:mp:v2:aes-siv:mac:" + keyId, 32);
        byte[] aesSivEncKey = HkdfUtil.deriveKey(v2Ikm, HKDF_SALT_V2, "ateng:mp:v2:aes-siv:enc:" + keyId, 32);
        byte[] sm4SivMacKey = HkdfUtil.deriveKeySm3(v2Ikm, HKDF_SALT_V2, "ateng:mp:v2:sm4-siv:mac:" + keyId, 32);
        byte[] sm4SivEncKey = HkdfUtil.deriveKeySm3(v2Ikm, HKDF_SALT_V2, "ateng:mp:v2:sm4-siv:enc:" + keyId, CryptoUtil.SM4_KEY_SIZE);
        return new KeyMaterial(v1AesKey, aesGcmKey, sm4GcmKey, aesSivMacKey, aesSivEncKey, sm4SivMacKey, sm4SivEncKey);
    }

    /**
     * 解析密钥配置字符串：
     * <ol>
     *     <li>显式支持 {@code base64:} / {@code hex:} / {@code raw:} 前缀（格式非法时 Fail-Fast 报错）；</li>
     *     <li>无前缀且以 Base64 填充符 {@code '='} 结尾时优先尝试 Base64 解码（修复 24 字符 AES-128 Base64 密钥被误判为 24 字节 ASCII 密钥缺陷）；</li>
     *     <li>其余无前缀输入兼容 16/24/32 字节原始 ASCII 密钥、标准 Base64 密钥与任意长度口令自适应派生。</li>
     * </ol>
     */
    private static ParsedKey parseKeyMaterial(String key) {
        if (key == null || key.isBlank()) {
            return new ParsedKey(DEFAULT_SECRET_KEY_BYTES, DEFAULT_SECRET_KEY_BYTES.clone());
        }
        String lower = key.toLowerCase(Locale.ROOT);
        if (lower.startsWith(PREFIX_BASE64)) {
            String encoded = key.substring(PREFIX_BASE64.length()).trim();
            if (encoded.isEmpty()) {
                throw new IllegalArgumentException("加密密钥 base64: 前缀后的内容不能为空");
            }
            byte[] decoded = Base64.getDecoder().decode(encoded);
            if (decoded.length == 0) {
                throw new IllegalArgumentException("加密密钥 base64: 解码结果不能为空");
            }
            return new ParsedKey(normalizeV1AesKey(decoded), decoded);
        }
        if (lower.startsWith(PREFIX_HEX)) {
            String hex = key.substring(PREFIX_HEX.length()).trim();
            if (hex.isEmpty()) {
                throw new IllegalArgumentException("加密密钥 hex: 前缀后的内容不能为空");
            }
            byte[] decoded = HexUtil.decodeHex(hex);
            if (decoded.length == 0) {
                throw new IllegalArgumentException("加密密钥 hex: 解码结果不能为空");
            }
            return new ParsedKey(normalizeV1AesKey(decoded), decoded);
        }
        if (lower.startsWith(PREFIX_RAW)) {
            String raw = key.substring(PREFIX_RAW.length());
            if (raw.isEmpty()) {
                throw new IllegalArgumentException("加密密钥 raw: 前缀后的内容不能为空");
            }
            byte[] rawBytes = raw.getBytes(StandardCharsets.UTF_8);
            return new ParsedKey(normalizeV1AesKey(rawBytes), rawBytes);
        }

        // 无前缀输入：若以 '=' 结尾，优先按 Base64 解码判定 16/24/32 字节二进制密钥
        if (key.endsWith("=")) {
            byte[] decoded = tryDecodeStandardAesBase64(key);
            if (decoded != null) {
                return new ParsedKey(decoded, decoded.clone());
            }
        }

        byte[] utf8Bytes = key.getBytes(StandardCharsets.UTF_8);
        if (isValidAesKeyLength(utf8Bytes.length)) {
            return new ParsedKey(utf8Bytes, utf8Bytes.clone());
        }

        byte[] decoded = tryDecodeStandardAesBase64(key);
        if (decoded != null) {
            return new ParsedKey(decoded, decoded.clone());
        }

        return new ParsedKey(DigestUtil.sha256(utf8Bytes), utf8Bytes);
    }

    private static byte[] tryDecodeStandardAesBase64(String key) {
        try {
            byte[] decoded = Base64.getDecoder().decode(key);
            if (isValidAesKeyLength(decoded.length)) {
                return decoded;
            }
        } catch (IllegalArgumentException ignored) {
            // 非合法 Base64 格式，回退至口令哈希路径
        }
        return null;
    }

    private static byte[] normalizeV1AesKey(byte[] rawBytes) {
        return isValidAesKeyLength(rawBytes.length) ? rawBytes.clone() : DigestUtil.sha256(rawBytes);
    }

    private static boolean isValidAesKeyLength(int len) {
        return len == 16 || len == 24 || len == 32;
    }

    private static boolean resolveFieldDeterministic(Field field) {
        if (field == null) {
            return false;
        }
        FieldEncrypt annotation = field.getAnnotation(FieldEncrypt.class);
        return annotation != null && annotation.deterministic();
    }

    private static Boolean resolveFieldFailOnDecryptError(Field field) {
        if (field == null) {
            return null;
        }
        FieldEncrypt annotation = field.getAnnotation(FieldEncrypt.class);
        return (annotation != null && annotation.failOnDecryptError()) ? Boolean.TRUE : null;
    }

    private record ParsedKey(byte[] v1AesKey, byte[] v2Ikm) {
    }

    private record KeyMaterial(
            byte[] v1AesKey,
            byte[] aesGcmKey,
            byte[] sm4GcmKey,
            byte[] aesSivMacKey,
            byte[] aesSivEncKey,
            byte[] sm4SivMacKey,
            byte[] sm4SivEncKey) {
    }

    private record CryptoKeyState(
            CryptoAlgorithm algorithm,
            CryptoWriteVersion writeVersion,
            String activeKeyId,
            String legacyGlobalSecretKey,
            boolean usingDefaultDevKey,
            Map<String, KeyMaterial> keyRing) {

        KeyMaterial activeKey() {
            KeyMaterial material = keyRing.get(activeKeyId);
            return material != null ? material : DEFAULT_KEY_MATERIAL;
        }
    }
}
