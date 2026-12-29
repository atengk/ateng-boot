package io.github.atengk.boot.satoken.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;

/**
 * 在线会话多维度条件分页查询对象
 * <p>
 * 支持按所属租户精确隔离、模糊关键字及细粒度账号/设备/IP（精确 IP 与 CIDR 网段）条件筛选；
 * 所有字符串过滤条件均自动 {@code trim} 并忽略空白字符。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-23
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Accessors(chain = true)
public class OnlineUserQuery implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 可选账号体系类型标识（为空时使用调用方传入 loginType 或默认 "login" 体系）
     */
    private String loginType;

    /**
     * 所属多租户标识（精确匹配）
     */
    private String tenantId;

    /**
     * 综合模糊关键字（大小写不敏感匹配 userId / userAccount / userName / tokenValue）
     */
    private String keyword;

    /**
     * 用户唯一标识（精确匹配）
     */
    private String userId;

    /**
     * 登录账号（大小写不敏感包含匹配）
     */
    private String userAccount;

    /**
     * 用户姓名或昵称（大小写不敏感包含匹配）
     */
    private String userName;

    /**
     * 登录终端设备类型（大小写不敏感精确匹配，如 PC / APP / WEB / DESKTOP）
     */
    private String loginDevice;

    /**
     * 登录客户端 IP 或 CIDR 网段条件（如 192.168.1.10 或 10.10.2.0/24）
     */
    private String loginIp;

    /**
     * 本次查询单次安全扫描上限覆盖值（可选，大于 0 时覆盖全局默认扫描上限）
     */
    private Integer maxScanLimit;

    /**
     * 是否按登录时间（loginTime）倒序排列（可选；为空时跟随全局默认配置，默认 true）
     */
    private Boolean sortByLoginTimeDesc;

    /**
     * 需要置顶展示在第一页首位的目标 Token 凭据值（可选；仍严格受全部过滤条件与会话有效性约束）
     */
    private String prioritizeTokenValue;

    /**
     * 终端设备唯一指纹标识（trim 后大小写敏感精确匹配，对应 {@code SaTerminalInfo#getDeviceId()}）
     */
    private String deviceId;

    /**
     * 保留既有 9 参构造器以维持源码与二进制向后兼容
     *
     * @param loginType    可选账号体系类型标识
     * @param tenantId     所属多租户标识
     * @param keyword      综合模糊关键字
     * @param userId       用户唯一标识
     * @param userAccount  登录账号
     * @param userName     用户姓名或昵称
     * @param loginDevice  登录终端设备类型
     * @param loginIp      登录客户端 IP 或 CIDR 网段条件
     * @param maxScanLimit 本次查询单次安全扫描上限覆盖值
     */
    public OnlineUserQuery(String loginType, String tenantId, String keyword, String userId,
                           String userAccount, String userName, String loginDevice, String loginIp,
                           Integer maxScanLimit) {
        this(loginType, tenantId, keyword, userId, userAccount, userName, loginDevice, loginIp,
                maxScanLimit, null, null, null);
    }

    /**
     * 保留既有 11 参构造器以维持源码与二进制向后兼容
     *
     * @param loginType            可选账号体系类型标识
     * @param tenantId             所属多租户标识
     * @param keyword              综合模糊关键字
     * @param userId               用户唯一标识
     * @param userAccount          登录账号
     * @param userName             用户姓名或昵称
     * @param loginDevice          登录终端设备类型
     * @param loginIp              登录客户端 IP 或 CIDR 网段条件
     * @param maxScanLimit         本次查询单次安全扫描上限覆盖值
     * @param sortByLoginTimeDesc  是否按登录时间倒序排列
     * @param prioritizeTokenValue 需要置顶展示在第一页首位的目标 Token 凭据值
     */
    public OnlineUserQuery(String loginType, String tenantId, String keyword, String userId,
                           String userAccount, String userName, String loginDevice, String loginIp,
                           Integer maxScanLimit, Boolean sortByLoginTimeDesc, String prioritizeTokenValue) {
        this(loginType, tenantId, keyword, userId, userAccount, userName, loginDevice, loginIp,
                maxScanLimit, sortByLoginTimeDesc, prioritizeTokenValue, null);
    }

    /**
     * 判断当前查询对象是否未设置任何实质性过滤条件
     * <p>
     * 仅判定业务过滤条件（不包含 {@code maxScanLimit}、{@code sortByLoginTimeDesc} 与 {@code prioritizeTokenValue}）。
     * </p>
     *
     * @return true 表示无任何条件筛选，可结合排序开关走快速分页路径
     */
    public boolean hasNoFilterCriteria() {
        return isBlank(tenantId)
                && isBlank(keyword)
                && isBlank(userId)
                && isBlank(userAccount)
                && isBlank(userName)
                && isBlank(loginDevice)
                && isBlank(loginIp)
                && isBlank(deviceId);
    }

    private static boolean isBlank(String val) {
        return val == null || val.isBlank();
    }
}
