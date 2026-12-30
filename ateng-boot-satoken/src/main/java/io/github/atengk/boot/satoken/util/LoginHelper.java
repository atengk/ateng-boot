package io.github.atengk.boot.satoken.util;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.config.SaCookieConfig;
import cn.dev33.satoken.context.SaHolder;
import cn.dev33.satoken.context.model.SaRequest;
import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.session.SaTerminalInfo;
import cn.dev33.satoken.stp.SaTokenInfo;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.stp.parameter.SaLoginParameter;
import cn.dev33.satoken.stp.parameter.SaLogoutParameter;
import cn.dev33.satoken.strategy.SaStrategy;
import com.fasterxml.jackson.core.type.TypeReference;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.util.CidrMatcher;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.satoken.constant.SaTokenConstant;
import io.github.atengk.boot.satoken.model.LoginUser;
import io.github.atengk.boot.satoken.model.OnlineUser;
import io.github.atengk.boot.satoken.model.OnlineUserQuery;
import io.github.atengk.boot.satoken.model.ParsedLoginId;
import io.github.atengk.boot.web.util.IpUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.ClassUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * 强类型登录会话操作静态门面
 * 封装 Sa-Token 底层会话操作，支持多账号体系动态路由治理与 StpLogic 动态懒加载；
 * 基于 JsonUtil 提供纯净 JSON 字符串封包存储，彻底杜绝 @class 污染与反序列化白名单异常
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
public final class LoginHelper {

    @Getter
    @AllArgsConstructor
    private static class RunAsContext {
        private final String targetUserId;
        private final String originalUserId;
    }

    private static final ThreadLocal<RunAsContext> RUN_AS_CONTEXT = new ThreadLocal<>();

    /**
     * 登录执行期间的瞬态 LoginUser 绑定（解决 Sa-Token doLogin 事件触发早于 setLoginUser 写盘的时序缺口，零额外 Redis RTT）
     */
    private static final ThreadLocal<PendingLoginUser> PENDING_LOGIN_USER = new ThreadLocal<>();

    private record PendingLoginUser(String loginType, LoginUser loginUser) {
    }

    /**
     * StpLogic 动态懒加载互斥锁（使用 ReentrantLock 防 JDK 21+ 虚拟线程 Pinning）
     */
    private static final ReentrantLock STP_LOGIC_LOCK = new ReentrantLock();

    /**
     * 全局主账号登录类型标识（多账号体系共存时优先探测），默认 "login"
     */
    private static volatile String primaryLoginType = StpUtil.TYPE;

    /**
     * 默认超级管理员角色编码集合（向后兼容默认包含 admin 与 super_admin）
     */
    private static final Set<String> DEFAULT_SUPER_ADMIN_ROLES = Set.of("admin", "super_admin");

    /**
     * 默认超级管理员通配符权限集合
     */
    private static final Set<String> DEFAULT_SUPER_ADMIN_PERMISSIONS = Set.of("*", "*:*:*");

    /**
     * 当前生效的超级管理员角色编码集合
     */
    private static volatile Set<String> superAdminRoles = DEFAULT_SUPER_ADMIN_ROLES;

    /**
     * 当前生效的超级管理员通配符权限集合（为空集时表示禁用通配符超管判定）
     */
    private static volatile Set<String> superAdminPermissions = DEFAULT_SUPER_ADMIN_PERMISSIONS;

    /**
     * 可选 Web IP 工具存在性标记，防止无 ateng-boot-web 运行时触发 NoClassDefFoundError
     */
    private static final boolean WEB_IP_UTIL_PRESENT =
            ClassUtils.isPresent("io.github.atengk.boot.web.util.IpUtil", LoginHelper.class.getClassLoader());

    /**
     * 可选 Servlet HttpServletRequest 存在性标记，防止非 Servlet 运行时触发 NoClassDefFoundError
     */
    private static final boolean SERVLET_REQUEST_PRESENT =
            ClassUtils.isPresent("jakarta.servlet.http.HttpServletRequest", LoginHelper.class.getClassLoader());

    private LoginHelper() {
    }

    /**
     * 获取全局配置的主账号体系类型标识，默认 "login"
     *
     * @return 主账号类型标识
     */
    public static String getPrimaryLoginType() {
        return primaryLoginType;
    }

    /**
     * 设置全局主账号体系类型标识
     *
     * @param type 主账号体系标识
     */
    public static void setPrimaryLoginType(String type) {
        if (type != null && !type.isBlank()) {
            primaryLoginType = type.trim();
        }
    }

    /**
     * 重置全局主账号体系类型标识为默认 {@code "login"}
     */
    public static void resetPrimaryLoginType() {
        primaryLoginType = StpUtil.TYPE;
    }

    /**
     * 捕获当前线程的瞬态 RunAs 身份模拟快照（专供异步上下文快照扩展透传）
     *
     * @return 快照对象；未处于线程级 RunAs 状态时返回 null
     */
    public static Object captureRunAsSnapshot() {
        return RUN_AS_CONTEXT.get();
    }

    /**
     * 在异步工作线程中应用父线程捕获的瞬态 RunAs 身份模拟快照
     *
     * @param snapshot 快照对象；为 null 时清空当前线程状态
     */
    public static void applyRunAsSnapshot(Object snapshot) {
        if (snapshot instanceof RunAsContext ctx) {
            RUN_AS_CONTEXT.set(ctx);
        } else {
            RUN_AS_CONTEXT.remove();
        }
    }

    /**
     * 在 finally 块中还原工作线程执行前的瞬态 RunAs 身份模拟现场
     *
     * @param previous 工作线程原有的快照对象
     */
    public static void restoreRunAsSnapshot(Object previous) {
        applyRunAsSnapshot(previous);
    }

    /**
     * 获取当前生效的超级管理员角色编码集合
     *
     * @return 不可变角色编码集合
     */
    public static Set<String> getSuperAdminRoles() {
        return superAdminRoles;
    }

    /**
     * 设置超级管理员角色编码集合（传入 null 或空集合时视为空集，即不通过角色判定超管）
     *
     * @param roles 角色编码集合
     */
    public static void setSuperAdminRoles(Collection<String> roles) {
        superAdminRoles = normalizeSuperAdminSet(roles);
    }

    /**
     * 获取当前生效的超级管理员通配符权限集合
     *
     * @return 不可变权限码集合
     */
    public static Set<String> getSuperAdminPermissions() {
        return superAdminPermissions;
    }

    /**
     * 设置超级管理员通配符权限集合（传入 null 或空集合时视为空集，即禁用通配符超管判定）
     *
     * @param permissions 通配符权限集合
     */
    public static void setSuperAdminPermissions(Collection<String> permissions) {
        superAdminPermissions = normalizeSuperAdminSet(permissions);
    }

    /**
     * 重置超级管理员角色与通配符权限配置为框架默认值
     */
    public static void resetSuperAdminConfig() {
        superAdminRoles = DEFAULT_SUPER_ADMIN_ROLES;
        superAdminPermissions = DEFAULT_SUPER_ADMIN_PERMISSIONS;
    }

    private static Set<String> normalizeSuperAdminSet(Collection<String> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String item : source) {
            if (item != null && !item.isBlank()) {
                normalized.add(item.trim());
            }
        }
        return normalized.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(normalized);
    }

    /**
     * 探测当前请求上下文中处于活跃登录态的账号类型 (loginType)
     * 探测优先级：
     * 1. 配置的主账号类型 (primaryLoginType)
     * 2. 默认标准账号类型 (StpUtil.TYPE = "login")
     * 3. 底层 SaManager 注册的其余账号体系
     *
     * @return 活跃账号类型标识，未登录时返回 null
     */
    public static String getActiveLoginType() {
        return getActiveLoginType(null);
    }

    /**
     * 探测当前请求上下文中处于活跃登录态的账号类型 (loginType)
     *
     * @param preferredType 优先探测的账号类型，若为空则默认使用 primaryLoginType
     * @return 活跃账号类型标识，未登录时返回 null
     */
    public static String getActiveLoginType(String preferredType) {
        String primary = (preferredType != null && !preferredType.isBlank()) ? preferredType : getPrimaryLoginType();
        if (primary != null && !primary.isBlank() && isLogin(primary)) {
            return primary;
        }
        if (primary != null && !StpUtil.TYPE.equals(primary) && isLogin(StpUtil.TYPE)) {
            return StpUtil.TYPE;
        }
        if (SaManager.stpLogicMap != null) {
            for (StpLogic logic : SaManager.stpLogicMap.values()) {
                if (logic != null && isLogin(logic.getLoginType())) {
                    return logic.getLoginType();
                }
            }
        }
        return null;
    }

    /**
     * 获取指定账号体系对应的 StpLogic 实例（动态路由核心机制）
     * 采用“预注册优先 + 动态懒加载保底”机制：
     * 1. 若为 null、空白或默认类型 "login"，直接返回 StpUtil.stpLogic；
     * 2. 优先通过 SaManager.getStpLogic(loginType, false) 官方 API 静默探测是否已有预注册实例；
     * 3. 若未注册，通过线程安全双重检查锁定 (DCL) 动态实例化 new StpLogic(loginType) 并注册至 SaManager；
     *    动态懒加载默认拼接独立 TokenName 键前缀防不同账号体系 Cookie/存储踩踏
     *
     * @param loginType 账号体系类型标识（如 "admin", "member", "app"）
     * @return 对应的 StpLogic 门面实例
     */
    public static StpLogic getStpLogic(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return StpUtil.stpLogic;
        }
        StpLogic logic = findStpLogicSafely(loginType);
        if (logic == null) {
            STP_LOGIC_LOCK.lock();
            try {
                logic = findStpLogicSafely(loginType);
                if (logic == null) {
                    logic = new StpLogic(loginType) {
                        @Override
                        public String splicingKeyTokenName() {
                            return super.splicingKeyTokenName() + "-" + loginType;
                        }

                        @Override
                        public String splicingKeyJustCreatedSave() {
                            return super.splicingKeyJustCreatedSave() + loginType;
                        }
                    };
                    SaManager.putStpLogic(logic);
                    log.info("动态懒加载注册 Sa-Token 独立账号体系 StpLogic [loginType={}]", loginType);
                }
            } finally {
                if (STP_LOGIC_LOCK.isHeldByCurrentThread()) {
                    STP_LOGIC_LOCK.unlock();
                }
            }
        }
        return logic;
    }

    /**
     * 显式注册自定义账号体系对应的 StpLogic 实例并与 SaManager 同步
     *
     * @param loginType 账号体系类型标识（如 "vip", "admin"）
     * @param stpLogic  已定制配置的 StpLogic 实例
     * @return 已注册的 StpLogic 实例
     */
    public static StpLogic registerStpLogic(String loginType, StpLogic stpLogic) {
        if (loginType == null || loginType.isBlank()) {
            throw new IllegalArgumentException("注册 StpLogic 失败：账号体系标识 (loginType) 不能为空");
        }
        if (stpLogic == null) {
            throw new IllegalArgumentException("注册 StpLogic 失败：stpLogic 实例不能为空");
        }
        String normalizedType = loginType.trim();
        String logicType = stpLogic.getLoginType();
        if (logicType == null || !normalizedType.equals(logicType)) {
            throw new IllegalArgumentException(
                    "注册 StpLogic 失败：loginType 与 stpLogic.getLoginType() 不一致: expected="
                            + normalizedType + ", actual=" + logicType);
        }
        STP_LOGIC_LOCK.lock();
        try {
            SaManager.putStpLogic(stpLogic);
            if (StpUtil.TYPE.equals(normalizedType)) {
                StpUtil.setStpLogic(stpLogic);
            }
            log.info("显式注册 Sa-Token 账号体系 StpLogic [loginType={}]", normalizedType);
            return stpLogic;
        } finally {
            if (STP_LOGIC_LOCK.isHeldByCurrentThread()) {
                STP_LOGIC_LOCK.unlock();
            }
        }
    }

    private static StpLogic findStpLogicSafely(String loginType) {
        try {
            return SaManager.getStpLogic(loginType, false);
        } catch (Throwable ignored) {
            return SaManager.stpLogicMap != null ? SaManager.stpLogicMap.get(loginType) : null;
        }
    }

    // ==================== 登录操作 (Login) ====================

    /**
     * 执行用户登录（标准默认模式）
     *
     * @param loginUser 登录主体数据载荷
     */
    public static void login(LoginUser loginUser) {
        login(loginUser, new SaLoginParameter());
    }

    /**
     * 执行指定账号体系的用户登录（标准模式）
     *
     * @param loginType 账号体系标识
     * @param loginUser 登录主体数据载荷
     */
    public static void login(String loginType, LoginUser loginUser) {
        login(loginType, loginUser, new SaLoginParameter());
    }

    /**
     * 执行用户登录（指定设备端类型）
     *
     * @param loginUser  登录主体数据载荷
     * @param deviceType 设备端类型（如 PC, APP, MINI_PROGRAM）
     */
    public static void login(LoginUser loginUser, String deviceType) {
        login(loginUser, new SaLoginParameter().setDeviceType(deviceType));
    }

    /**
     * 执行指定账号体系的用户登录（指定设备端类型）
     *
     * @param loginType  账号体系标识
     * @param loginUser  登录主体数据载荷
     * @param deviceType 设备端类型（如 PC, APP, MINI_PROGRAM）
     */
    public static void login(String loginType, LoginUser loginUser, String deviceType) {
        login(loginType, loginUser, new SaLoginParameter().setDeviceType(deviceType));
    }

    /**
     * 执行用户登录（完整登录参数）
     *
     * @param loginUser      登录主体数据载荷
     * @param loginParameter Sa-Token 登录扩展参数
     */
    public static void login(LoginUser loginUser, SaLoginParameter loginParameter) {
        if (loginUser == null || loginUser.getUserId() == null || loginUser.getUserId().isBlank()) {
            throw new IllegalArgumentException("登录失败：登录主体或用户唯一标识 (userId) 不能为空");
        }
        SaLoginParameter actualParam = withClientLoginIpIfAbsent(loginParameter, loginUser);

        // 1. 智能合成租户安全复合登录主键（防不同租户同数字主键碰撞踩踏）
        String compositeLoginId = buildCompositeLoginId(loginUser.getTenantId(), loginUser.getUserId());

        // 2. 在底层 StpUtil.login 触发 SaLoginEvent 前瞬态挂载 LoginUser，确保同步事件监听器可直接读取完整载荷
        PendingLoginUser previousPending = PENDING_LOGIN_USER.get();
        PENDING_LOGIN_USER.set(new PendingLoginUser(StpUtil.TYPE, loginUser));
        try {
            StpUtil.login(compositeLoginId, actualParam);
            // 3. 封包为纯净 JSON 字符串存储至当前 Account-Session，杜绝 @class 污染
            setLoginUser(loginUser);
        } finally {
            restorePendingLoginUser(previousPending);
        }
    }

    /**
     * 执行指定账号体系的用户登录（完整登录参数）
     *
     * @param loginType      账号体系标识
     * @param loginUser      登录主体数据载荷
     * @param loginParameter Sa-Token 登录扩展参数
     */
    public static void login(String loginType, LoginUser loginUser, SaLoginParameter loginParameter) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            login(loginUser, loginParameter);
            return;
        }
        if (loginUser == null || loginUser.getUserId() == null || loginUser.getUserId().isBlank()) {
            throw new IllegalArgumentException("登录失败：登录主体或用户唯一标识 (userId) 不能为空");
        }
        String normalizedType = loginType.trim();
        SaLoginParameter actualParam = withClientLoginIpIfAbsent(loginParameter, loginUser);

        // 1. 智能合成租户安全复合登录主键（防不同租户同数字主键碰撞踩踏）
        String compositeLoginId = buildCompositeLoginId(loginUser.getTenantId(), loginUser.getUserId());

        // 2. 瞬态挂载 LoginUser 后调用底层 StpLogic 完成登录与令牌签发
        PendingLoginUser previousPending = PENDING_LOGIN_USER.get();
        PENDING_LOGIN_USER.set(new PendingLoginUser(normalizedType, loginUser));
        try {
            getStpLogic(normalizedType).login(compositeLoginId, actualParam);
            // 3. 封包为纯净 JSON 字符串存储至当前 Account-Session，杜绝 @class 污染
            setLoginUser(normalizedType, loginUser);
        } finally {
            restorePendingLoginUser(previousPending);
        }
    }

    private static void restorePendingLoginUser(PendingLoginUser previous) {
        if (previous != null) {
            PENDING_LOGIN_USER.set(previous);
        } else {
            PENDING_LOGIN_USER.remove();
        }
    }

    private static SaLoginParameter withClientLoginIpIfAbsent(SaLoginParameter loginParameter, LoginUser loginUser) {
        if (loginParameter != null) {
            Object existingTerminalIp = loginParameter.getTerminalExtra("loginIp");
            if (existingTerminalIp != null && !String.valueOf(existingTerminalIp).isBlank()) {
                return loginParameter;
            }
        }
        String resolvedIp = resolveLoginIpCandidate(loginParameter, loginUser);
        if (resolvedIp == null || resolvedIp.isBlank()) {
            return loginParameter != null ? loginParameter : new SaLoginParameter();
        }
        SaLoginParameter targetParam = loginParameter != null
                ? cloneLoginParameter(loginParameter)
                : new SaLoginParameter();
        targetParam.setTerminalExtra("loginIp", resolvedIp);
        return targetParam;
    }

    private static String resolveLoginIpCandidate(SaLoginParameter loginParameter, LoginUser loginUser) {
        if (loginParameter != null) {
            Object existingParamIp = loginParameter.getExtra("loginIp");
            if (existingParamIp != null && !String.valueOf(existingParamIp).isBlank()) {
                return String.valueOf(existingParamIp).trim();
            }
        }
        if (loginUser != null && loginUser.getExtraData() != null && loginUser.getExtraData().get("loginIp") != null) {
            String userExtraIp = String.valueOf(loginUser.getExtraData().get("loginIp")).trim();
            if (!userExtraIp.isBlank()) {
                return userExtraIp;
            }
        }
        return resolveClientIpSafely();
    }

    private static SaLoginParameter cloneLoginParameter(SaLoginParameter source) {
        SaLoginParameter copy = new SaLoginParameter();
        copy.setDeviceType(source.getDeviceType());
        copy.setDeviceId(source.getDeviceId());
        copy.setReplacedRange(source.getReplacedRange());
        copy.setOverflowLogoutMode(source.getOverflowLogoutMode());
        copy.setIsLastingCookie(source.getIsLastingCookie());
        copy.setTimeout(source.getTimeout());
        if (source.getActiveTimeout() != null) {
            copy.setActiveTimeout(source.getActiveTimeout());
        }
        copy.setIsConcurrent(source.getIsConcurrent());
        copy.setIsShare(source.getIsShare());
        copy.setMaxLoginCount(source.getMaxLoginCount());
        copy.setMaxTryTimes(source.getMaxTryTimes());
        if (source.getExtraData() != null) {
            copy.setExtraData(new LinkedHashMap<>(source.getExtraData()));
        }
        copy.setToken(source.getToken());
        copy.setIsWriteHeader(source.getIsWriteHeader());
        if (source.getTerminalExtraData() != null) {
            copy.setTerminalExtraData(new LinkedHashMap<>(source.getTerminalExtraData()));
        }
        copy.setRightNowCreateTokenSession(source.getRightNowCreateTokenSession());
        if (source.getCookie() != null) {
            SaCookieConfig srcCookie = source.getCookie();
            SaCookieConfig cookieCopy = new SaCookieConfig();
            cookieCopy.setDomain(srcCookie.getDomain());
            cookieCopy.setPath(srcCookie.getPath());
            cookieCopy.setSecure(srcCookie.getSecure());
            cookieCopy.setHttpOnly(srcCookie.getHttpOnly());
            cookieCopy.setSameSite(srcCookie.getSameSite());
            if (srcCookie.getExtraAttrs() != null) {
                cookieCopy.setExtraAttrs(new LinkedHashMap<>(srcCookie.getExtraAttrs()));
            }
            copy.setCookie(cookieCopy);
        }
        copy.setReplacedLoginExitMode(source.getReplacedLoginExitMode());
        return copy;
    }

    private static String resolveClientIpSafely() {
        if (WEB_IP_UTIL_PRESENT) {
            try {
                String ip = WebClientIpResolver.getClientIp();
                if (ip != null && !ip.isBlank()) {
                    return ip;
                }
            } catch (Exception ex) {
                // 非 Web 容器或无 RequestContextHolder 时回退 SaRequest 提取
                log.debug("通过 IpUtil 提取客户端 IP 失败，回退 SaRequest 提取: {}", ex.getMessage());
            }
        }
        if (SERVLET_REQUEST_PRESENT) {
            try {
                if (SaManager.getSaTokenContext() != null && SaManager.getSaTokenContext().isValid()) {
                    return ServletRequestIpResolver.getRemoteAddr(SaHolder.getRequest());
                }
            } catch (Exception ex) {
                log.debug("通过 SaRequest 提取客户端 IP 失败: {}", ex.getMessage());
            }
        }
        return null;
    }

    private static final class WebClientIpResolver {
        private static String getClientIp() {
            return IpUtil.getClientIp();
        }
    }

    private static final class ServletRequestIpResolver {
        private static String getRemoteAddr(SaRequest request) {
            if (request != null && request.getSource() instanceof jakarta.servlet.http.HttpServletRequest servletReq) {
                String remoteAddr = servletReq.getRemoteAddr();
                if (remoteAddr != null && !remoteAddr.isBlank()) {
                    return remoteAddr.trim();
                }
            }
            return null;
        }
    }

    // ==================== 注销与下线操作 (Logout & Kickout) ====================

    /**
     * 当前会话注销下线
     */
    public static void logout() {
        StpUtil.logout();
    }

    /**
     * 指定账号体系的当前会话注销下线
     *
     * @param loginType 账号体系标识
     */
    public static void logout(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            logout();
            return;
        }
        getStpLogic(loginType).logout();
    }

    /**
     * 指定 Token 注销下线
     *
     * @param tokenValue Token 凭据
     */
    public static void logoutByTokenValue(String tokenValue) {
        StpUtil.logoutByTokenValue(tokenValue);
    }

    /**
     * 指定账号体系下的指定 Token 注销下线
     *
     * @param loginType  账号体系标识
     * @param tokenValue Token 凭据
     */
    public static void logoutByTokenValue(String loginType, String tokenValue) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            logoutByTokenValue(tokenValue);
            return;
        }
        getStpLogic(loginType).logoutByTokenValue(tokenValue);
    }

    /**
     * 当前账号在指定设备端注销下线
     *
     * @param deviceType 设备端类型（如 PC, APP）
     */
    public static void logoutByDevice(String deviceType) {
        logoutByDevice(StpUtil.TYPE, deviceType);
    }

    /**
     * 指定账号体系下的当前账号在指定设备端注销下线
     *
     * @param loginType  账号体系标识
     * @param deviceType 设备端类型（如 PC, APP）
     */
    public static void logoutByDevice(String loginType, String deviceType) {
        Object loginId = getStpLogic(loginType).getLoginIdDefaultNull();
        if (loginId != null) {
            getStpLogic(loginType).logout(loginId, deviceType);
        }
    }

    /**
     * 指定账号注销下线
     *
     * @param loginId 登录账号唯一标识
     */
    public static void logoutByLoginId(Object loginId) {
        StpUtil.logout(loginId);
    }

    /**
     * 指定账号体系下的指定账号注销下线
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     */
    public static void logoutByLoginType(String loginType, Object loginId) {
        getStpLogic(loginType).logout(loginId);
    }

    /**
     * 指定账号在指定设备端注销下线
     *
     * @param loginId    登录账号唯一标识
     * @param deviceType 设备端类型（如 PC, APP）
     */
    public static void logoutByLoginId(Object loginId, String deviceType) {
        StpUtil.logout(loginId, deviceType);
    }

    /**
     * 指定账号体系下的指定账号在指定设备端注销下线
     *
     * @param loginType  账号体系标识
     * @param loginId    登录账号唯一标识
     * @param deviceType 设备端类型（如 PC, APP）
     */
    public static void logoutByLoginType(String loginType, Object loginId, String deviceType) {
        getStpLogic(loginType).logout(loginId, deviceType);
    }

    /**
     * 将指定登录账号踢下线（全局所有设备端）
     *
     * @param loginId 登录账号唯一标识
     */
    public static void kickout(Object loginId) {
        StpUtil.kickout(loginId);
    }

    /**
     * 将指定账号体系下的登录账号踢下线（全局所有设备端）
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     */
    public static void kickoutByLoginType(String loginType, Object loginId) {
        getStpLogic(loginType).kickout(loginId);
    }

    /**
     * 将指定登录账号在指定设备端踢下线
     *
     * @param loginId    登录账号唯一标识
     * @param deviceType 设备端类型（如 PC, APP）
     */
    public static void kickout(Object loginId, String deviceType) {
        StpUtil.kickout(loginId, deviceType);
    }

    /**
     * 将指定账号体系下的登录账号在指定设备端踢下线
     *
     * @param loginType  账号体系标识
     * @param loginId    登录账号唯一标识
     * @param deviceType 设备端类型（如 PC, APP）
     */
    public static void kickoutByLoginType(String loginType, Object loginId, String deviceType) {
        getStpLogic(loginType).kickout(loginId, deviceType);
    }

    /**
     * 将指定 Token 凭据对应的会话踢下线
     *
     * @param tokenValue Token 凭据
     */
    public static void kickoutByToken(String tokenValue) {
        if (tokenValue == null || tokenValue.isBlank()) {
            return;
        }
        StpUtil.kickoutByTokenValue(tokenValue);
    }

    /**
     * 将指定账号体系下指定 Token 凭据对应的会话踢下线
     *
     * @param loginType  账号体系标识
     * @param tokenValue Token 凭据
     */
    public static void kickoutByToken(String loginType, String tokenValue) {
        if (tokenValue == null || tokenValue.isBlank()) {
            return;
        }
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            kickoutByToken(tokenValue);
            return;
        }
        getStpLogic(loginType).kickoutByTokenValue(tokenValue);
    }

    /**
     * 获取当前主账号体系下指定 Token 对应的在线会话聚合模型
     *
     * @param tokenValue Token 凭据
     * @return 在线用户模型，Token 无效或已失效时返回 null
     */
    public static OnlineUser getOnlineUserByToken(String tokenValue) {
        return getOnlineUserByToken(StpUtil.TYPE, tokenValue);
    }

    /**
     * 获取指定账号体系下指定 Token 对应的在线会话聚合模型
     *
     * @param loginType  账号体系标识（为空时回退默认 {@code "login"} 体系）
     * @param tokenValue Token 凭据
     * @return 在线用户模型，Token 无效或已失效时返回 null
     */
    public static OnlineUser getOnlineUserByToken(String loginType, String tokenValue) {
        if (tokenValue == null || tokenValue.isBlank()) {
            return null;
        }
        StpLogic logic = getStpLogic(loginType);
        Object loginId = logic.getLoginIdByToken(tokenValue);
        if (!isValidOnlineLoginId(loginId)) {
            return null;
        }
        return buildOnlineUser(logic, loginId, tokenValue);
    }

    /**
     * 提取当前主账号体系下指定 Token 所属的归属租户标识
     *
     * @param tokenValue Token 凭据
     * @return 归属租户标识，Token 无效、已过期或未绑定租户时返回 null
     */
    public static String getTokenTenantId(String tokenValue) {
        return getTokenTenantId(StpUtil.TYPE, tokenValue);
    }

    /**
     * 提取指定账号体系下指定 Token 所属的归属租户标识
     *
     * @param loginType  账号体系标识
     * @param tokenValue Token 凭据
     * @return 归属租户标识，Token 无效、已过期或未绑定租户时返回 null
     */
    public static String getTokenTenantId(String loginType, String tokenValue) {
        OnlineUser onlineUser = getOnlineUserByToken(loginType, tokenValue);
        if (onlineUser == null || onlineUser.getTenantId() == null || onlineUser.getTenantId().isBlank()) {
            return null;
        }
        return onlineUser.getTenantId().trim();
    }

    /**
     * 判定当前主账号体系下指定 Token 是否归属于期望租户
     *
     * @param tokenValue       Token 凭据
     * @param expectedTenantId 期望归属租户标识
     * @return true 表示 Token 有效且归属该租户
     */
    public static boolean isTokenBelongsToTenant(String tokenValue, String expectedTenantId) {
        return isTokenBelongsToTenant(StpUtil.TYPE, tokenValue, expectedTenantId);
    }

    /**
     * 判定指定账号体系下指定 Token 是否归属于期望租户
     *
     * @param loginType        账号体系标识
     * @param tokenValue       Token 凭据
     * @param expectedTenantId 期望归属租户标识
     * @return true 表示 Token 有效且归属该租户
     */
    public static boolean isTokenBelongsToTenant(String loginType, String tokenValue, String expectedTenantId) {
        if (expectedTenantId == null || expectedTenantId.isBlank()) {
            return false;
        }
        String actualTenantId = getTokenTenantId(loginType, tokenValue);
        return expectedTenantId.trim().equals(actualTenantId);
    }

    /**
     * 带归属租户防越权校验地将指定 Token 踢下线（默认账号体系）
     *
     * @param tokenValue       Token 凭据
     * @param expectedTenantId 期望归属租户标识
     * @return true 表示存在有效会话且校验通过并完成踢下线；false 表示 Token 已不存在或过期（幂等返回）
     * @throws BusinessException 当活跃 Token 无租户归属或与 {@code expectedTenantId} 不匹配时抛出 403 越权异常
     */
    public static boolean kickoutByTokenForTenant(String tokenValue, String expectedTenantId) {
        return kickoutByTokenForTenant(StpUtil.TYPE, tokenValue, expectedTenantId);
    }

    /**
     * 带归属租户防越权校验地将指定账号体系下的 Token 踢下线
     *
     * @param loginType        账号体系标识
     * @param tokenValue       Token 凭据
     * @param expectedTenantId 期望归属租户标识
     * @return true 表示存在有效会话且校验通过并完成踢下线；false 表示 Token 已不存在或过期（幂等返回）
     * @throws BusinessException 当活跃 Token 无租户归属或与 {@code expectedTenantId} 不匹配时抛出 403 越权异常
     */
    public static boolean kickoutByTokenForTenant(String loginType, String tokenValue, String expectedTenantId) {
        return terminateTokenForTenant(loginType, tokenValue, expectedTenantId, true);
    }

    /**
     * 带归属租户防越权校验地将指定 Token 注销下线（默认账号体系）
     *
     * @param tokenValue       Token 凭据
     * @param expectedTenantId 期望归属租户标识
     * @return true 表示存在有效会话且校验通过并完成注销；false 表示 Token 已不存在或过期（幂等返回）
     * @throws BusinessException 当活跃 Token 无租户归属或与 {@code expectedTenantId} 不匹配时抛出 403 越权异常
     */
    public static boolean logoutByTokenValueForTenant(String tokenValue, String expectedTenantId) {
        return logoutByTokenValueForTenant(StpUtil.TYPE, tokenValue, expectedTenantId);
    }

    /**
     * 带归属租户防越权校验地将指定账号体系下的 Token 注销下线
     *
     * @param loginType        账号体系标识
     * @param tokenValue       Token 凭据
     * @param expectedTenantId 期望归属租户标识
     * @return true 表示存在有效会话且校验通过并完成注销；false 表示 Token 已不存在或过期（幂等返回）
     * @throws BusinessException 当活跃 Token 无租户归属或与 {@code expectedTenantId} 不匹配时抛出 403 越权异常
     */
    public static boolean logoutByTokenValueForTenant(String loginType, String tokenValue, String expectedTenantId) {
        return terminateTokenForTenant(loginType, tokenValue, expectedTenantId, false);
    }

    private static boolean terminateTokenForTenant(String loginType, String tokenValue,
                                                   String expectedTenantId, boolean kickout) {
        if (tokenValue == null || tokenValue.isBlank()) {
            return false;
        }
        StpLogic logic = getStpLogic(loginType);
        Object loginId = logic.getLoginIdByToken(tokenValue);
        if (!isValidOnlineLoginId(loginId)) {
            return false;
        }
        OnlineUser onlineUser = buildOnlineUser(logic, loginId, tokenValue);
        String actualTenantId = (onlineUser != null && onlineUser.getTenantId() != null && !onlineUser.getTenantId().isBlank())
                ? onlineUser.getTenantId().trim()
                : null;
        if (expectedTenantId == null || expectedTenantId.isBlank()
                || actualTenantId == null
                || !expectedTenantId.trim().equals(actualTenantId)) {
            throw new BusinessException(CommonResultCode.FORBIDDEN, "越权操作：目标会话不属于当前租户或未绑定租户归属");
        }
        if (kickout) {
            kickoutByToken(loginType, tokenValue);
        } else {
            logoutByTokenValue(loginType, tokenValue);
        }
        return true;
    }

    /**
     * 将指定登录账号在指定设备端上的会话踢下线
     *
     * @param loginId    登录账号唯一标识
     * @param deviceType 终端设备类型（如 PC, APP）
     */
    public static void kickoutDevice(Object loginId, String deviceType) {
        if (loginId == null) {
            return;
        }
        StpUtil.kickout(loginId, deviceType);
    }

    /**
     * 将指定账号体系下的登录账号在指定设备端上的会话踢下线
     *
     * @param loginType  账号体系标识
     * @param loginId    登录账号唯一标识
     * @param deviceType 终端设备类型（如 PC, APP）
     */
    public static void kickoutDevice(String loginType, Object loginId, String deviceType) {
        if (loginId == null) {
            return;
        }
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            kickoutDevice(loginId, deviceType);
            return;
        }
        getStpLogic(loginType).kickout(loginId, deviceType);
    }

    /**
     * 将指定登录账号在指定设备端上的会话踢下线（语义对齐 kickoutByToken）
     *
     * @param loginId    登录账号唯一标识
     * @param deviceType 终端设备类型（如 PC, APP）
     * @see #kickoutDevice(Object, String)
     */
    public static void kickoutByDevice(Object loginId, String deviceType) {
        kickoutDevice(loginId, deviceType);
    }

    /**
     * 将指定账号体系下的登录账号在指定设备端上的会话踢下线
     *
     * @param loginType  账号体系标识
     * @param loginId    登录账号唯一标识
     * @param deviceType 终端设备类型（如 PC, APP）
     * @see #kickoutDevice(String, Object, String)
     */
    public static void kickoutByDevice(String loginType, Object loginId, String deviceType) {
        kickoutDevice(loginType, loginId, deviceType);
    }

    /**
     * 将指定登录账号顶替下线（全局所有设备端）
     *
     * @param loginId 登录账号唯一标识
     */
    public static void replaced(Object loginId) {
        StpUtil.replaced(loginId);
    }

    /**
     * 将指定账号体系下的登录账号顶替下线（全局所有设备端）
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     */
    public static void replacedByLoginType(String loginType, Object loginId) {
        getStpLogic(loginType).replaced(loginId);
    }

    /**
     * 将指定登录账号在指定设备端顶替下线
     *
     * @param loginId    登录账号唯一标识
     * @param deviceType 设备端类型（如 PC, APP）
     */
    public static void replaced(Object loginId, String deviceType) {
        StpUtil.replaced(loginId, deviceType);
    }

    /**
     * 将指定账号体系下的登录账号在指定设备端顶替下线
     *
     * @param loginType  账号体系标识
     * @param loginId    登录账号唯一标识
     * @param deviceType 设备端类型（如 PC, APP）
     */
    public static void replacedByLoginType(String loginType, Object loginId, String deviceType) {
        getStpLogic(loginType).replaced(loginId, deviceType);
    }

    // ==================== 状态校验与凭据提取 (Status & Tokens) ====================

    /**
     * 获取当前会话的登录设备端类型
     *
     * @return 设备端类型，未登录或未设置返回 null
     */
    public static String getLoginDeviceType() {
        return StpUtil.getLoginDeviceType();
    }

    /**
     * 获取指定账号体系下当前会话的登录设备端类型
     *
     * @param loginType 账号体系标识
     * @return 设备端类型，未登录或未设置返回 null
     */
    public static String getLoginDeviceType(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return getLoginDeviceType();
        }
        return getStpLogic(loginType).getLoginDeviceType();
    }

    /**
     * 判断当前会话是否已经登录
     *
     * @return true 表示已登录
     */
    public static boolean isLogin() {
        try {
            return StpUtil.isLogin();
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * 判断指定账号体系下的当前会话是否已经登录
     *
     * @param loginType 账号体系标识
     * @return true 表示已登录
     */
    public static boolean isLogin(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return isLogin();
        }
        try {
            return getStpLogic(loginType).isLogin();
        } catch (Exception ignored) {
            // 在非 Web 线程或 SaToken 上下文尚未初始化的后台线程中防御性返回 false
            return false;
        }
    }

    /**
     * 校验当前会话是否登录，未登录则抛出 NotLoginException
     */
    public static void checkLogin() {
        StpUtil.checkLogin();
    }

    /**
     * 校验指定账号体系下的当前会话是否登录，未登录则抛出 NotLoginException
     *
     * @param loginType 账号体系标识
     */
    public static void checkLogin(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            checkLogin();
            return;
        }
        getStpLogic(loginType).checkLogin();
    }

    /**
     * 获取当前会话分配的 Token 字符串值
     *
     * @return Token 字符串值
     */
    public static String getTokenValue() {
        return StpUtil.getTokenValue();
    }

    /**
     * 获取指定账号体系当前会话分配的 Token 字符串值
     *
     * @param loginType 账号体系标识
     * @return Token 字符串值
     */
    public static String getTokenValue(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return getTokenValue();
        }
        return getStpLogic(loginType).getTokenValue();
    }

    // ==================== 载荷存储与读取 (Payload & LoginUser) ====================

    /**
     * 将 LoginUser 实体纯净封包写入当前 Session
     *
     * @param loginUser 登录主体
     */
    public static void setLoginUser(LoginUser loginUser) {
        if (loginUser == null) {
            SaSession session = StpUtil.getSession(false);
            if (session != null) {
                session.delete(SaTokenConstant.LOGIN_USER_KEY);
            }
            return;
        }
        try {
            String jsonStr = JsonUtil.toJsonString(loginUser);
            SaSession session = StpUtil.getSession();
            if (session != null) {
                session.set(SaTokenConstant.LOGIN_USER_KEY, jsonStr);
            }
        } catch (Exception e) {
            log.error("LoginUser 序列化失败: ", e);
            throw new IllegalStateException("用户上下文序列化异常", e);
        }
    }

    /**
     * 将 LoginUser 实体纯净封包写入指定账号体系的当前 Session
     *
     * @param loginType 账号体系标识
     * @param loginUser 登录主体
     */
    public static void setLoginUser(String loginType, LoginUser loginUser) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            setLoginUser(loginUser);
            return;
        }
        StpLogic logic = getStpLogic(loginType);
        if (loginUser == null) {
            SaSession session = logic.getSession(false);
            if (session != null) {
                session.delete(SaTokenConstant.LOGIN_USER_KEY);
            }
            return;
        }
        try {
            String jsonStr = JsonUtil.toJsonString(loginUser);
            SaSession session = logic.getSession();
            if (session != null) {
                session.set(SaTokenConstant.LOGIN_USER_KEY, jsonStr);
            }
        } catch (Exception e) {
            log.error("LoginUser 序列化失败 [loginType={}]: ", loginType, e);
            throw new IllegalStateException("用户上下文序列化异常", e);
        }
    }

    /**
     * 获取当前会话绑定的强类型 LoginUser
     *
     * @return LoginUser 实例，未登录或未存储时返回 null
     */
    public static LoginUser getLoginUser() {
        return getLoginUser(LoginUser.class);
    }

    /**
     * 获取指定账号体系当前会话绑定的强类型 LoginUser
     *
     * @param loginType 账号体系标识
     * @return LoginUser 实例，未登录或未存储时返回 null
     */
    public static LoginUser getLoginUser(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return getLoginUser();
        }
        return getLoginUser(loginType, LoginUser.class);
    }

    /**
     * 获取当前会话绑定的强类型实体（支持自定义扩展子类泛型读取）
     *
     * @param clazz 目标类型 Class
     * @param <T>   泛型参数
     * @return 目标实体实例，未登录或未存储时返回 null
     */
    public static <T> T getLoginUser(Class<T> clazz) {
        if (!isLogin()) {
            return null;
        }
        T fromSession = extractLoginUserFromSession(StpUtil.getSession(false), clazz, StpUtil.TYPE);
        return fromSession != null ? fromSession : resolvePendingLoginUser(StpUtil.TYPE, clazz);
    }

    /**
     * 获取指定账号体系当前会话绑定的强类型实体（支持自定义扩展子类泛型读取）
     *
     * @param loginType 账号体系标识
     * @param clazz     目标类型 Class
     * @param <T>       泛型参数
     * @return 目标实体实例，未登录或未存储时返回 null
     */
    public static <T> T getLoginUser(String loginType, Class<T> clazz) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return getLoginUser(clazz);
        }
        if (!isLogin(loginType)) {
            return null;
        }
        String normalizedType = loginType.trim();
        T fromSession = extractLoginUserFromSession(getStpLogic(normalizedType).getSession(false), clazz, normalizedType);
        return fromSession != null ? fromSession : resolvePendingLoginUser(normalizedType, clazz);
    }

    private static <T> T resolvePendingLoginUser(String loginType, Class<T> clazz) {
        if (clazz == null) {
            return null;
        }
        PendingLoginUser pending = PENDING_LOGIN_USER.get();
        if (pending == null || pending.loginUser() == null || !Objects.equals(loginType, pending.loginType())) {
            return null;
        }
        if (clazz.isInstance(pending.loginUser())) {
            return clazz.cast(pending.loginUser());
        }
        try {
            return JsonUtil.parseObject(JsonUtil.toJsonString(pending.loginUser()), clazz);
        } catch (Exception ex) {
            log.debug("瞬态 PendingLoginUser 转换为 {} 失败: {}", clazz.getName(), ex.getMessage());
            return null;
        }
    }

    /**
     * 根据目标 loginId 从其活跃 Account-Session 中无侵入提取强类型 LoginUser（不新建空 Session）
     *
     * @param loginId   完整 loginId（支持普通 userId 或多租户复合 {@code tenantId_userId}）
     * @param loginType 账号体系标识（为空时回退默认 {@code "login"} 体系）
     * @return 会话绑定的 LoginUser，未找到或反序列化失败时返回 null
     */
    public static LoginUser getSessionLoginUser(String loginId, String loginType) {
        if (loginId == null || loginId.isBlank()) {
            return null;
        }
        try {
            SaSession session = (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType))
                    ? StpUtil.getSessionByLoginId(loginId, false)
                    : getStpLogic(loginType).getSessionByLoginId(loginId, false);
            return extractLoginUserFromSession(session, LoginUser.class, loginType);
        } catch (RuntimeException ex) {
            log.debug("读取会话 LoginUser 失败（安全降级）: loginId={}, loginType={}, error={}",
                    loginId, loginType, ex.toString());
            return null;
        }
    }

    /**
     * 根据目标用户标识、账号体系与可选租户归属解析目标 {@link LoginUser}
     * <p>
     * 解析顺序：
     * 1. 若当前请求线程已登录且身份与目标 userId/tenantId 兼容，直接复用当前会话快照；
     * 2. 否则按原始标识、纯净 {@code userId} 及 {@code {tenantId}_{userId}} 复合登录标识依次从 Account-Session 回退检索，
     *    杜绝跨用户权限误读与复合 loginId 找不到会话问题。
     * </p>
     *
     * @param loginIdOrUserId 原始 loginId 或剥离后的纯净 userId
     * @param loginType       账号体系标识（为空时回退默认 {@code "login"} 体系）
     * @param tenantId        目标主体归属租户标识（可选，为空时回退尝试 {@link TenantContextHolder#getTenantId()}）
     * @return 匹配的 LoginUser，未命中返回 null
     */
    public static LoginUser resolveTargetLoginUser(String loginIdOrUserId, String loginType, String tenantId) {
        if (loginIdOrUserId == null || loginIdOrUserId.isBlank()) {
            return null;
        }
        String rawInput = loginIdOrUserId.trim();
        String normalizedTenant = (tenantId != null && !tenantId.isBlank()) ? tenantId.trim() : null;

        // 1. 当显式指定归属租户时，优先检索 {tenantId}_{userId} 复合会话，避免同名无租户/他租户裸会话误匹配
        if (normalizedTenant != null) {
            String candidateComposite = buildCompositeLoginId(normalizedTenant, rawInput);
            LoginUser explicitCompositeUser = getSessionLoginUser(candidateComposite, loginType);
            if (explicitCompositeUser != null) {
                return explicitCompositeUser;
            }
            if (rawInput.startsWith(normalizedTenant + SaTokenConstant.TENANT_DELIMITER)) {
                LoginUser directCompositeUser = getSessionLoginUser(rawInput, loginType);
                if (directCompositeUser != null) {
                    return directCompositeUser;
                }
            }
        } else {
            // 未显式指定租户时，优先按原始标识尝试命中（兼容直接传入完整 {tenantId}_{userId}）
            LoginUser directSessionUser = getSessionLoginUser(rawInput, loginType);
            if (directSessionUser != null) {
                return directSessionUser;
            }
            String contextTenant = TenantContextHolder.getTenantId();
            if (contextTenant != null && !contextTenant.isBlank()) {
                LoginUser contextCompositeUser = getSessionLoginUser(
                        buildCompositeLoginId(contextTenant, rawInput), loginType);
                if (contextCompositeUser != null) {
                    return contextCompositeUser;
                }
            }
        }

        // 2. 解析复合 loginId，验证当前线程活跃会话或按拆解结果受控回退检索
        ParsedLoginId parsed = parseCompositeLoginId(rawInput, loginType);
        String effectiveUserId = (normalizedTenant != null) ? rawInput : parsed.userId();
        String effectiveTenantId = normalizedTenant != null ? normalizedTenant : parsed.tenantId();

        LoginUser threadUser = resolveActiveThreadLoginUser(loginType);
        if (isCompatibleLoginUser(threadUser, parsed, effectiveUserId, effectiveTenantId)) {
            return threadUser;
        }

        // 3. 若显式传入租户，回退检索裸 userId 会话前必须校验其租户归属一致性
        if (normalizedTenant != null) {
            LoginUser byRawForTenant = getSessionLoginUser(rawInput, loginType);
            if (isCompatibleLoginUser(byRawForTenant, parsed, rawInput, normalizedTenant)) {
                return byRawForTenant;
            }
            return null;
        }

        String contextTenant = TenantContextHolder.getTenantId();
        if (parsed.userId() != null && !parsed.userId().equals(rawInput)) {
            if (contextTenant != null && !contextTenant.isBlank()) {
                LoginUser byContextParsed = getSessionLoginUser(
                        buildCompositeLoginId(contextTenant, parsed.userId()), loginType);
                if (byContextParsed != null) {
                    return byContextParsed;
                }
            }
            LoginUser byPlain = getSessionLoginUser(parsed.userId(), loginType);
            if (isCompatibleLoginUser(byPlain, parsed, parsed.userId(), effectiveTenantId)) {
                return byPlain;
            }
        }
        if (effectiveTenantId != null && parsed.userId() != null) {
            return getSessionLoginUser(buildCompositeLoginId(effectiveTenantId, parsed.userId()), loginType);
        }
        return null;
    }

    private static LoginUser resolveActiveThreadLoginUser(String loginType) {
        if (loginType != null && !loginType.isBlank()) {
            LoginUser typedUser = getLoginUser(loginType);
            if (typedUser != null) {
                return typedUser;
            }
        }
        String activeLoginType = getActiveLoginType();
        if (activeLoginType != null && !activeLoginType.isBlank()) {
            LoginUser activeUser = getLoginUser(activeLoginType);
            if (activeUser != null) {
                return activeUser;
            }
        }
        return getLoginUser();
    }

    private static boolean isCompatibleLoginUser(LoginUser candidate, ParsedLoginId parsed,
                                                 String effectiveUserId, String effectiveTenantId) {
        if (candidate == null) {
            return false;
        }
        if (effectiveUserId != null && candidate.getUserId() != null && !candidate.getUserId().isBlank()) {
            String candidateUser = candidate.getUserId().trim();
            if (!candidateUser.equals(effectiveUserId) && !candidateUser.equals(parsed.rawLoginId())) {
                return false;
            }
        }
        if (effectiveTenantId != null) {
            if (candidate.getTenantId() == null || candidate.getTenantId().isBlank()) {
                return false;
            }
            return effectiveTenantId.equals(candidate.getTenantId().trim());
        }
        return true;
    }

    private static <T> T extractLoginUserFromSession(SaSession session, Class<T> clazz, String loginType) {
        if (session == null || clazz == null) {
            return null;
        }
        Object rawVal = session.get(SaTokenConstant.LOGIN_USER_KEY);
        if (rawVal == null) {
            return null;
        }
        if (clazz.isInstance(rawVal)) {
            return clazz.cast(rawVal);
        }
        if (rawVal instanceof String jsonStr && !jsonStr.isBlank()) {
            try {
                return JsonUtil.parseObject(jsonStr, clazz);
            } catch (Exception e) {
                log.warn("LoginUser 反序列化失败 [loginType={}]: json={}, targetClass={}",
                        loginType, jsonStr, clazz.getName(), e);
                return null;
            }
        }
        return null;
    }

    // ==================== 操作人身份识别与模拟 (User & RunAs) ====================

    /**
     * 获取当前操作人用户唯一标识（支持 RunAs 身份模拟，透明剥离多租户前缀）
     * 优先级：
     * 1. 瞬态代码块 RunAs (ThreadLocal)
     * 2. 会话 Session 模拟 (switch_target_user_id)
     * 3. 真实登录用户 ID
     *
     * @return 当前生效的用户唯一标识，未登录时返回 null
     */
    public static String getUserId() {
        // 1. 检查瞬态 RunAs 代码块
        RunAsContext runAsCtx = RUN_AS_CONTEXT.get();
        if (runAsCtx != null && runAsCtx.getTargetUserId() != null && !runAsCtx.getTargetUserId().isBlank()) {
            return runAsCtx.getTargetUserId();
        }

        if (!isLogin()) {
            return null;
        }

        // 2. 检查跨请求 Session 模拟
        SaSession session = StpUtil.getSession(false);
        if (session != null) {
            Object switchTarget = session.get(SaTokenConstant.SWITCH_TARGET_USER_ID_KEY);
            if (switchTarget != null) {
                String targetId = String.valueOf(switchTarget).trim();
                if (!targetId.isEmpty()) {
                    return targetId;
                }
            }
        }

        // 3. 返回底层真实登录用户
        return getRealUserId();
    }

    /**
     * 获取指定账号体系下的当前操作人用户唯一标识（支持 RunAs 身份模拟，透明剥离多租户前缀）
     *
     * @param loginType 账号体系标识
     * @return 当前生效的用户唯一标识，未登录时返回 null
     */
    public static String getUserId(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return getUserId();
        }
        // 1. 检查瞬态 RunAs 代码块
        RunAsContext runAsCtx = RUN_AS_CONTEXT.get();
        if (runAsCtx != null && runAsCtx.getTargetUserId() != null && !runAsCtx.getTargetUserId().isBlank()) {
            return runAsCtx.getTargetUserId();
        }

        if (!isLogin(loginType)) {
            return null;
        }

        // 2. 检查跨请求 Session 模拟
        SaSession session = getStpLogic(loginType).getSession(false);
        if (session != null) {
            Object switchTarget = session.get(SaTokenConstant.SWITCH_TARGET_USER_ID_KEY);
            if (switchTarget != null) {
                String targetId = String.valueOf(switchTarget).trim();
                if (!targetId.isEmpty()) {
                    return targetId;
                }
            }
        }

        // 3. 返回底层真实登录用户
        return getRealUserId(loginType);
    }

    /**
     * 获取底层真实登录用户唯一标识（忽略 RunAs 模拟状态，透明剥离多租户前缀）
     *
     * @return 真实登录用户唯一标识，未登录时返回 null
     */
    public static String getRealUserId() {
        if (!isLogin()) {
            return null;
        }
        LoginUser loginUser = getLoginUser();
        if (loginUser != null && loginUser.getUserId() != null) {
            return loginUser.getUserId();
        }
        Object loginIdObj = StpUtil.getLoginIdDefaultNull();
        if (loginIdObj != null) {
            return parseCompositeLoginIdWithSession(String.valueOf(loginIdObj).trim(), loginUser).userId();
        }
        return null;
    }

    /**
     * 获取指定账号体系下底层真实登录用户唯一标识（忽略 RunAs 模拟状态，透明剥离多租户前缀）
     *
     * @param loginType 账号体系标识
     * @return 真实登录用户唯一标识，未登录时返回 null
     */
    public static String getRealUserId(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return getRealUserId();
        }
        if (!isLogin(loginType)) {
            return null;
        }
        LoginUser loginUser = getLoginUser(loginType);
        if (loginUser != null && loginUser.getUserId() != null) {
            return loginUser.getUserId();
        }
        Object loginIdObj = getStpLogic(loginType).getLoginIdDefaultNull();
        if (loginIdObj != null) {
            return parseCompositeLoginIdWithSession(String.valueOf(loginIdObj).trim(), loginUser).userId();
        }
        return null;
    }

    /**
     * 获取底层真实登录用户 Long 唯一标识（忽略 RunAs 模拟状态）
     *
     * @return 真实登录用户 Long 唯一标识，未登录或非数字格式时返回 null
     */
    public static Long getRealUserIdAsLong() {
        String userId = getRealUserId();
        if (userId == null || userId.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(userId.trim());
        } catch (NumberFormatException e) {
            log.warn("真实用户唯一标识无法转换为 Long 数值: userId={}", userId);
            return null;
        }
    }

    /**
     * 获取指定账号体系下底层真实登录用户 Long 唯一标识（忽略 RunAs 模拟状态）
     *
     * @param loginType 账号体系标识
     * @return 真实登录用户 Long 唯一标识，未登录或非数字格式时返回 null
     */
    public static Long getRealUserIdAsLong(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return getRealUserIdAsLong();
        }
        String userId = getRealUserId(loginType);
        if (userId == null || userId.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(userId.trim());
        } catch (NumberFormatException e) {
            log.warn("真实用户唯一标识无法转换为 Long 数值 [loginType={}]: userId={}", loginType, userId);
            return null;
        }
    }

    /**
     * 获取当前生效操作人唯一标识并转换为 Long 类型
     *
     * @return 当前生效用户 Long 唯一标识，未登录或非数字格式时返回 null
     */
    public static Long getUserIdAsLong() {
        String userId = getUserId();
        if (userId == null || userId.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(userId.trim());
        } catch (NumberFormatException e) {
            log.warn("用户唯一标识无法转换为 Long 数值: userId={}", userId);
            return null;
        }
    }

    /**
     * 获取指定账号体系下当前生效操作人唯一标识并转换为 Long 类型
     *
     * @param loginType 账号体系标识
     * @return 当前生效用户 Long 唯一标识，未登录或非数字格式时返回 null
     */
    public static Long getUserIdAsLong(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return getUserIdAsLong();
        }
        String userId = getUserId(loginType);
        if (userId == null || userId.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(userId.trim());
        } catch (NumberFormatException e) {
            log.warn("用户唯一标识无法转换为 Long 数值 [loginType={}]: userId={}", loginType, userId);
            return null;
        }
    }

    /**
     * 判断当前会话或当前执行线程是否处于身份模拟态 (RunAs)
     *
     * @return true 表示处于身份模拟态
     */
    public static boolean isRunAs() {
        RunAsContext runAsCtx = RUN_AS_CONTEXT.get();
        if (runAsCtx != null) {
            return true;
        }
        if (!isLogin()) {
            return false;
        }
        SaSession session = StpUtil.getSession(false);
        if (session == null) {
            return false;
        }
        Object target = session.get(SaTokenConstant.SWITCH_TARGET_USER_ID_KEY);
        return target != null && !String.valueOf(target).isBlank();
    }

    /**
     * 判断指定账号体系下的当前会话或当前执行线程是否处于身份模拟态 (RunAs)
     *
     * @param loginType 账号体系标识
     * @return true 表示处于身份模拟态
     */
    public static boolean isRunAs(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return isRunAs();
        }
        RunAsContext runAsCtx = RUN_AS_CONTEXT.get();
        if (runAsCtx != null) {
            return true;
        }
        if (!isLogin(loginType)) {
            return false;
        }
        SaSession session = getStpLogic(loginType).getSession(false);
        if (session == null) {
            return false;
        }
        Object target = session.get(SaTokenConstant.SWITCH_TARGET_USER_ID_KEY);
        return target != null && !String.valueOf(target).isBlank();
    }

    /**
     * 获取身份模拟下的原始操作人唯一标识 (Original User ID)
     * 仅在处于身份模拟态时非空，未处于模拟态时返回 null
     *
     * @return 原始操作人标识，未模拟或未登录返回 null
     */
    public static String getOriginalUserId() {
        RunAsContext runAsCtx = RUN_AS_CONTEXT.get();
        if (runAsCtx != null) {
            return runAsCtx.getOriginalUserId();
        }
        if (!isLogin()) {
            return null;
        }
        SaSession session = StpUtil.getSession(false);
        if (session != null) {
            Object orig = session.get(SaTokenConstant.ORIGINAL_USER_ID_KEY);
            if (orig != null) {
                String origStr = String.valueOf(orig).trim();
                if (!origStr.isEmpty()) {
                    return origStr;
                }
            }
        }
        return null;
    }

    /**
     * 获取指定账号体系下身份模拟的原始操作人唯一标识 (Original User ID)
     *
     * @param loginType 账号体系标识
     * @return 原始操作人标识，未模拟或未登录返回 null
     */
    public static String getOriginalUserId(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return getOriginalUserId();
        }
        RunAsContext runAsCtx = RUN_AS_CONTEXT.get();
        if (runAsCtx != null) {
            return runAsCtx.getOriginalUserId();
        }
        if (!isLogin(loginType)) {
            return null;
        }
        SaSession session = getStpLogic(loginType).getSession(false);
        if (session != null) {
            Object orig = session.get(SaTokenConstant.ORIGINAL_USER_ID_KEY);
            if (orig != null) {
                String origStr = String.valueOf(orig).trim();
                if (!origStr.isEmpty()) {
                    return origStr;
                }
            }
        }
        return null;
    }

    /**
     * 获取当前操作人账号
     *
     * @return 用户账号，未登录返回 null
     */
    public static String getUserAccount() {
        return getUserAccount(StpUtil.TYPE);
    }

    /**
     * 获取指定账号体系下的当前操作人账号
     *
     * @param loginType 账号体系标识
     * @return 用户账号，未登录返回 null
     */
    public static String getUserAccount(String loginType) {
        LoginUser user = getLoginUser(loginType);
        return user != null ? user.getUserAccount() : null;
    }

    /**
     * 获取当前操作人姓名/昵称
     *
     * @return 用户姓名，未登录返回 null
     */
    public static String getUserName() {
        return getUserName(StpUtil.TYPE);
    }

    /**
     * 获取指定账号体系下的当前操作人姓名/昵称
     *
     * @param loginType 账号体系标识
     * @return 用户姓名，未登录返回 null
     */
    public static String getUserName(String loginType) {
        LoginUser user = getLoginUser(loginType);
        return user != null ? user.getUserName() : null;
    }

    /**
     * 获取当前登录用户归属的租户唯一标识
     *
     * @return 租户标识，未设置或未登录返回 null
     */
    public static String getTenantId() {
        LoginUser user = getLoginUser();
        if (user != null) {
            if (user.getTenantId() != null && !user.getTenantId().isBlank()) {
                return user.getTenantId();
            }
            // 会话内已绑定单租户 LoginUser（tenantId 为空），使用会话消歧逻辑避免将含下划线 userId（如 user_1001）误切为租户
            Object loginIdObj = StpUtil.getLoginIdDefaultNull();
            return loginIdObj != null
                    ? parseCompositeLoginIdWithSession(String.valueOf(loginIdObj).trim(), user).tenantId()
                    : null;
        }
        if (!isLogin()) {
            return null;
        }
        Object loginIdObj = StpUtil.getLoginIdDefaultNull();
        if (loginIdObj != null) {
            return parseCompositeLoginIdWithSession(String.valueOf(loginIdObj).trim(), null).tenantId();
        }
        return null;
    }

    /**
     * 获取指定账号体系下当前登录用户归属的租户唯一标识
     *
     * @param loginType 账号体系标识
     * @return 租户标识，未设置或未登录返回 null
     */
    public static String getTenantId(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return getTenantId();
        }
        LoginUser user = getLoginUser(loginType);
        if (user != null) {
            if (user.getTenantId() != null && !user.getTenantId().isBlank()) {
                return user.getTenantId();
            }
            Object loginIdObj = getStpLogic(loginType).getLoginIdDefaultNull();
            return loginIdObj != null
                    ? parseCompositeLoginIdWithSession(String.valueOf(loginIdObj).trim(), user).tenantId()
                    : null;
        }
        if (!isLogin(loginType)) {
            return null;
        }
        Object loginIdObj = getStpLogic(loginType).getLoginIdDefaultNull();
        if (loginIdObj != null) {
            return parseCompositeLoginIdWithSession(String.valueOf(loginIdObj).trim(), null).tenantId();
        }
        return null;
    }

    /**
     * 获取当前登录用户所属部门标识
     *
     * @return 部门标识，未设置或未登录返回 null
     */
    public static String getDeptId() {
        return getDeptId(StpUtil.TYPE);
    }

    /**
     * 获取指定账号体系下当前登录用户所属部门标识
     *
     * @param loginType 账号体系标识
     * @return 部门标识，未设置或未登录返回 null
     */
    public static String getDeptId(String loginType) {
        LoginUser user = getLoginUser(loginType);
        return user != null ? user.getDeptId() : null;
    }

    // ==================== 角色与权限查询 (Roles & Permissions) ====================

    /**
     * 获取当前登录用户拥有的角色标识集合（统一经由 StpInterface 权威数据源，空安全防御）
     * <p>
     * 严禁绕过 {@code StpInterface} 直接回退 {@code LoginUser} 登录快照，确保管理员在后台实时撤销角色并刷新缓存后，
     * 编程式 {@code getRoles() / hasRole() / isSuperAdmin()} 与注解 {@code @SaCheckRole} 保持 100% 权威口径一致。
     * </p>
     *
     * @return 不可变角色集合，未登录或无角色时返回空集合
     */
    public static Set<String> getRoles() {
        if (!isLogin()) {
            return Collections.emptySet();
        }
        return toImmutableNonBlankSet(StpUtil.getRoleList());
    }

    /**
     * 获取指定账号体系下当前登录用户拥有的角色标识集合（统一经由 StpInterface 权威数据源，空安全防御）
     *
     * @param loginType 账号体系标识
     * @return 不可变角色集合，未登录或无角色时返回空集合
     */
    public static Set<String> getRoles(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return getRoles();
        }
        if (!isLogin(loginType)) {
            return Collections.emptySet();
        }
        return toImmutableNonBlankSet(getStpLogic(loginType).getRoleList());
    }

    /**
     * 获取当前登录用户拥有的权限码集合（统一经由 StpInterface 权威数据源，空安全防御）
     *
     * @return 不可变权限码集合，未登录或无权限时返回空集合
     */
    public static Set<String> getPermissions() {
        if (!isLogin()) {
            return Collections.emptySet();
        }
        return toImmutableNonBlankSet(StpUtil.getPermissionList());
    }

    /**
     * 获取指定账号体系下当前登录用户拥有的权限码集合（统一经由 StpInterface 权威数据源，空安全防御）
     *
     * @param loginType 账号体系标识
     * @return 不可变权限码集合，未登录或无权限时返回空集合
     */
    public static Set<String> getPermissions(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return getPermissions();
        }
        if (!isLogin(loginType)) {
            return Collections.emptySet();
        }
        return toImmutableNonBlankSet(getStpLogic(loginType).getPermissionList());
    }

    private static Set<String> toImmutableNonBlankSet(List<String> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> result = new LinkedHashSet<>(source.size());
        for (String item : source) {
            if (item != null && !item.isBlank()) {
                result.add(item.trim());
            }
        }
        return result.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(result);
    }

    /**
     * 判断当前登录用户是否具备指定角色（支持 Sa-Token 原生通配符匹配）
     *
     * @param role 待校验角色码
     * @return true 表示具备
     */
    public static boolean hasRole(String role) {
        if (role == null || role.isBlank()) {
            return false;
        }
        Set<String> roles = getRoles();
        return !roles.isEmpty() && SaStrategy.instance.hasElement.apply(new ArrayList<>(roles), role.trim());
    }

    /**
     * 判断指定账号体系下当前登录用户是否具备指定角色（支持 Sa-Token 原生通配符匹配）
     *
     * @param loginType 账号体系标识
     * @param role      待校验角色码
     * @return true 表示具备
     */
    public static boolean hasRole(String loginType, String role) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return hasRole(role);
        }
        if (role == null || role.isBlank()) {
            return false;
        }
        Set<String> roles = getRoles(loginType);
        return !roles.isEmpty() && SaStrategy.instance.hasElement.apply(new ArrayList<>(roles), role.trim());
    }

    /**
     * 判断当前登录用户是否具备指定权限码（支持 Sa-Token 原生通配符匹配，如 {@code user:*}）
     *
     * @param permission 待校验权限码
     * @return true 表示具备
     */
    public static boolean hasPermission(String permission) {
        if (permission == null || permission.isBlank()) {
            return false;
        }
        Set<String> permissions = getPermissions();
        return !permissions.isEmpty() && SaStrategy.instance.hasElement.apply(new ArrayList<>(permissions), permission.trim());
    }

    /**
     * 判断指定账号体系下当前登录用户是否具备指定权限码（支持 Sa-Token 原生通配符匹配，如 {@code user:*}）
     *
     * @param loginType  账号体系标识
     * @param permission 待校验权限码
     * @return true 表示具备
     */
    public static boolean hasPermission(String loginType, String permission) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return hasPermission(permission);
        }
        if (permission == null || permission.isBlank()) {
            return false;
        }
        Set<String> permissions = getPermissions(loginType);
        return !permissions.isEmpty() && SaStrategy.instance.hasElement.apply(new ArrayList<>(permissions), permission.trim());
    }

    /**
     * 判断当前登录用户是否具备超级管理员特权
     * 判定标准：忽略大小写命中已配置的 {@link #getSuperAdminRoles()} 角色，或命中已配置的 {@link #getSuperAdminPermissions()} 通配符权限
     *
     * @return true 表示具备超级管理员特权
     */
    public static boolean isSuperAdmin() {
        return matchesSuperAdmin(getRoles(), getPermissions());
    }

    /**
     * 判断指定账号体系下当前登录用户是否具备超级管理员特权
     *
     * @param loginType 账号体系标识
     * @return true 表示具备超级管理员特权
     */
    public static boolean isSuperAdmin(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return isSuperAdmin();
        }
        return matchesSuperAdmin(getRoles(loginType), getPermissions(loginType));
    }

    private static boolean matchesSuperAdmin(Set<String> roles, Set<String> permissions) {
        Set<String> configuredRoles = superAdminRoles;
        if (!configuredRoles.isEmpty() && roles != null && !roles.isEmpty()) {
            for (String ownedRole : roles) {
                if (ownedRole == null) {
                    continue;
                }
                for (String configuredRole : configuredRoles) {
                    if (ownedRole.equalsIgnoreCase(configuredRole)) {
                        return true;
                    }
                }
            }
        }
        Set<String> configuredPermissions = superAdminPermissions;
        if (!configuredPermissions.isEmpty() && permissions != null && !permissions.isEmpty()) {
            for (String perm : configuredPermissions) {
                if (permissions.contains(perm)) {
                    return true;
                }
            }
        }
        return false;
    }

    // ==================== 二级安全认证 (Safe Mode) ====================

    /**
     * 开启当前会话的二级安全认证模式（强类型 Duration 规范，必须 >= 1 秒）
     *
     * @param duration 安全模式维持时长
     */
    public static void openSafe(Duration duration) {
        long seconds = validateSafeDurationSeconds(duration);
        StpUtil.openSafe(seconds);
    }

    /**
     * 开启当前会话指定业务的二级安全认证模式（强类型 Duration 规范，必须 >= 1 秒）
     *
     * @param service  指定业务标识
     * @param duration 安全模式维持时长
     */
    public static void openSafe(String service, Duration duration) {
        long seconds = validateSafeDurationSeconds(duration);
        StpUtil.openSafe(service, seconds);
    }

    /**
     * 开启指定账号体系当前会话的二级安全认证模式（强类型 Duration 规范，必须 >= 1 秒）
     *
     * @param loginType 账号体系标识
     * @param duration  安全模式维持时长
     */
    public static void openSafeByLoginType(String loginType, Duration duration) {
        long seconds = validateSafeDurationSeconds(duration);
        getStpLogic(loginType).openSafe(seconds);
    }

    /**
     * 开启指定账号体系当前会话指定业务的二级安全认证模式（强类型 Duration 规范，必须 >= 1 秒）
     *
     * @param loginType 账号体系标识
     * @param service   指定业务标识
     * @param duration  安全模式维持时长
     */
    public static void openSafeByLoginType(String loginType, String service, Duration duration) {
        long seconds = validateSafeDurationSeconds(duration);
        getStpLogic(loginType).openSafe(service, seconds);
    }

    private static long validateSafeDurationSeconds(Duration duration) {
        if (duration == null) {
            throw new IllegalArgumentException("开启二级安全认证失败：维持时长不能为空");
        }
        long seconds = duration.toSeconds();
        if (duration.isZero() || duration.isNegative() || seconds <= 0L) {
            throw new IllegalArgumentException("开启二级安全认证失败：维持时长必须为正数且不少于 1 秒: " + duration);
        }
        return seconds;
    }

    /**
     * 判断当前会话是否处于二级安全认证有效状态
     *
     * @return true 表示处于安全状态
     */
    public static boolean isSafe() {
        return StpUtil.isSafe();
    }

    /**
     * 判断当前会话指定业务是否处于二级安全认证有效状态
     *
     * @param service 指定业务标识
     * @return true 表示处于安全状态
     */
    public static boolean isSafe(String service) {
        return StpUtil.isSafe(service);
    }

    /**
     * 判断指定账号体系当前会话是否处于二级安全认证有效状态
     *
     * @param loginType 账号体系标识
     * @return true 表示处于安全状态
     */
    public static boolean isSafeByLoginType(String loginType) {
        return getStpLogic(loginType).isSafe();
    }

    /**
     * 判断指定账号体系当前会话指定业务是否处于二级安全认证有效状态
     *
     * @param loginType 账号体系标识
     * @param service   指定业务标识
     * @return true 表示处于安全状态
     */
    public static boolean isSafeByLoginType(String loginType, String service) {
        return getStpLogic(loginType).isSafe(service);
    }

    /**
     * 校验当前会话是否处于二级安全认证有效状态，未通过则抛出 NotSafeException
     */
    public static void checkSafe() {
        StpUtil.checkSafe();
    }

    /**
     * 校验当前会话指定业务是否处于二级安全认证有效状态，未通过则抛出 NotSafeException
     *
     * @param service 指定业务标识
     */
    public static void checkSafe(String service) {
        StpUtil.checkSafe(service);
    }

    /**
     * 校验指定账号体系当前会话是否处于二级安全认证有效状态，未通过则抛出 NotSafeException
     *
     * @param loginType 账号体系标识
     */
    public static void checkSafeByLoginType(String loginType) {
        getStpLogic(loginType).checkSafe();
    }

    /**
     * 校验指定账号体系当前会话指定业务是否处于二级安全认证有效状态，未通过则抛出 NotSafeException
     *
     * @param loginType 账号体系标识
     * @param service   指定业务标识
     */
    public static void checkSafeByLoginType(String loginType, String service) {
        getStpLogic(loginType).checkSafe(service);
    }

    /**
     * 关闭当前会话二级认证安全状态
     */
    public static void closeSafe() {
        StpUtil.closeSafe();
    }

    /**
     * 关闭当前会话指定业务的二级认证安全状态
     *
     * @param service 指定业务标识
     */
    public static void closeSafe(String service) {
        StpUtil.closeSafe(service);
    }

    /**
     * 关闭指定账号体系当前会话二级认证安全状态
     *
     * @param loginType 账号体系标识
     */
    public static void closeSafeByLoginType(String loginType) {
        getStpLogic(loginType).closeSafe();
    }

    /**
     * 关闭指定账号体系当前会话指定业务的二级认证安全状态
     *
     * @param loginType 账号体系标识
     * @param service   指定业务标识
     */
    public static void closeSafeByLoginType(String loginType, String service) {
        getStpLogic(loginType).closeSafe(service);
    }

    /**
     * 获取当前会话二级安全认证剩余有效时间（秒），-1 表示永久有效，-2 表示未通过或已失效
     *
     * @return 剩余有效秒数
     */
    public static long getSafeTime() {
        return StpUtil.getSafeTime();
    }

    /**
     * 获取当前会话指定业务二级安全认证剩余有效时间（秒）
     *
     * @param service 指定业务标识
     * @return 剩余有效秒数
     */
    public static long getSafeTime(String service) {
        return StpUtil.getSafeTime(service);
    }

    /**
     * 获取指定账号体系当前会话二级安全认证剩余有效时间（秒）
     *
     * @param loginType 账号体系标识
     * @return 剩余有效秒数
     */
    public static long getSafeTimeByLoginType(String loginType) {
        return getStpLogic(loginType).getSafeTime();
    }

    /**
     * 获取指定账号体系当前会话指定业务二级安全认证剩余有效时间（秒）
     *
     * @param loginType 账号体系标识
     * @param service   指定业务标识
     * @return 剩余有效秒数
     */
    public static long getSafeTimeByLoginType(String loginType, String service) {
        return getStpLogic(loginType).getSafeTime(service);
    }

    // ==================== 账号封禁治理 (Account Disabling) ====================

    /**
     * 封禁指定账号（强类型 Duration 规范，必须 >= 1 秒；永久封禁请使用 {@link #disablePermanently(Object)}）
     *
     * @param loginId  登录账号唯一标识
     * @param duration 封禁时长
     */
    public static void disable(Object loginId, Duration duration) {
        long seconds = validateDisableDurationSeconds(duration, "封禁账号");
        StpUtil.disable(loginId, seconds);
    }

    /**
     * 封禁指定账号指定服务（强类型 Duration 规范，必须 >= 1 秒）
     *
     * @param loginId  登录账号唯一标识
     * @param service  指定服务标识
     * @param duration 封禁时长
     */
    public static void disable(Object loginId, String service, Duration duration) {
        long seconds = validateDisableDurationSeconds(duration, "封禁服务");
        StpUtil.disable(loginId, service, seconds);
    }

    /**
     * 封禁指定账号体系下的指定账号（强类型 Duration 规范，必须 >= 1 秒）
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @param duration  封禁时长
     */
    public static void disableByLoginType(String loginType, Object loginId, Duration duration) {
        long seconds = validateDisableDurationSeconds(duration, "封禁账号");
        getStpLogic(loginType).disable(loginId, seconds);
    }

    /**
     * 封禁指定账号体系下的指定账号指定服务（强类型 Duration 规范，必须 >= 1 秒）
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @param service   指定服务标识
     * @param duration  封禁时长
     */
    public static void disableByLoginType(String loginType, Object loginId, String service, Duration duration) {
        long seconds = validateDisableDurationSeconds(duration, "封禁服务");
        getStpLogic(loginType).disable(loginId, service, seconds);
    }

    private static long validateDisableDurationSeconds(Duration duration, String action) {
        if (duration == null) {
            throw new IllegalArgumentException(action + "失败：封禁时长不能为空");
        }
        long seconds = duration.toSeconds();
        if (duration.isZero() || duration.isNegative() || seconds <= 0L) {
            throw new IllegalArgumentException(action + "失败：封禁时长必须为正数且不少于 1 秒（永久封禁请调用 disablePermanently）: " + duration);
        }
        return seconds;
    }

    /**
     * 永久封禁指定账号（底层使用 Sa-Token {@code -1L} 语义）
     *
     * @param loginId 登录账号唯一标识
     */
    public static void disablePermanently(Object loginId) {
        StpUtil.disable(loginId, -1L);
    }

    /**
     * 永久封禁指定账号的指定业务服务
     *
     * @param loginId 登录账号唯一标识
     * @param service 指定服务标识
     */
    public static void disablePermanently(Object loginId, String service) {
        StpUtil.disable(loginId, service, -1L);
    }

    /**
     * 永久封禁指定账号体系下的指定账号
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     */
    public static void disablePermanentlyByLoginType(String loginType, Object loginId) {
        getStpLogic(loginType).disable(loginId, -1L);
    }

    /**
     * 永久封禁指定账号体系下指定账号的指定服务
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @param service   指定服务标识
     */
    public static void disablePermanentlyByLoginType(String loginType, Object loginId, String service) {
        getStpLogic(loginType).disable(loginId, service, -1L);
    }

    /**
     * 按阶梯封禁等级封禁指定账号（如 1=轻度限流、2=禁言、3=禁止登录）
     *
     * @param loginId  登录账号唯一标识
     * @param level    封禁等级（必须 >= 1）
     * @param duration 封禁时长（必须 >= 1 秒）
     */
    public static void disableLevel(Object loginId, int level, Duration duration) {
        validateDisableLevel(level);
        long seconds = TempTokenHelper.validatePositiveDurationSeconds(duration, "阶梯封禁账号");
        StpUtil.disableLevel(loginId, level, seconds);
    }

    /**
     * 按阶梯封禁等级封禁指定账号的指定服务
     *
     * @param loginId  登录账号唯一标识
     * @param service  指定服务标识
     * @param level    封禁等级（必须 >= 1）
     * @param duration 封禁时长（必须 >= 1 秒）
     */
    public static void disableLevel(Object loginId, String service, int level, Duration duration) {
        validateDisableLevel(level);
        long seconds = TempTokenHelper.validatePositiveDurationSeconds(duration, "阶梯封禁服务");
        StpUtil.disableLevel(loginId, service, level, seconds);
    }

    /**
     * 按阶梯封禁等级封禁指定账号体系下的指定账号
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @param level     封禁等级（必须 >= 1）
     * @param duration  封禁时长（必须 >= 1 秒）
     */
    public static void disableLevelByLoginType(String loginType, Object loginId, int level, Duration duration) {
        validateDisableLevel(level);
        long seconds = TempTokenHelper.validatePositiveDurationSeconds(duration, "阶梯封禁账号");
        getStpLogic(loginType).disableLevel(loginId, level, seconds);
    }

    /**
     * 按阶梯封禁等级封禁指定账号体系下指定账号的指定服务
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @param service   指定服务标识
     * @param level     封禁等级（必须 >= 1）
     * @param duration  封禁时长（必须 >= 1 秒）
     */
    public static void disableLevelByLoginType(String loginType, Object loginId, String service, int level, Duration duration) {
        validateDisableLevel(level);
        long seconds = TempTokenHelper.validatePositiveDurationSeconds(duration, "阶梯封禁服务");
        getStpLogic(loginType).disableLevel(loginId, service, level, seconds);
    }

    /**
     * 判断指定账号是否已达到指定封禁等级
     *
     * @param loginId 登录账号唯一标识
     * @param level   封禁等级（必须 >= 1）
     * @return true 表示已达到或超过该封禁等级
     */
    public static boolean isDisableLevel(Object loginId, int level) {
        validateDisableLevel(level);
        return StpUtil.isDisableLevel(loginId, level);
    }

    /**
     * 判断指定账号指定服务是否已达到指定封禁等级
     *
     * @param loginId 登录账号唯一标识
     * @param service 指定服务标识
     * @param level   封禁等级（必须 >= 1）
     * @return true 表示已达到或超过该封禁等级
     */
    public static boolean isDisableLevel(Object loginId, String service, int level) {
        validateDisableLevel(level);
        return StpUtil.isDisableLevel(loginId, service, level);
    }

    /**
     * 判断指定账号体系下指定账号是否已达到指定封禁等级
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @param level     封禁等级（必须 >= 1）
     * @return true 表示已达到或超过该封禁等级
     */
    public static boolean isDisableLevelByLoginType(String loginType, Object loginId, int level) {
        validateDisableLevel(level);
        return getStpLogic(loginType).isDisableLevel(loginId, level);
    }

    /**
     * 判断指定账号体系下指定账号指定服务是否已达到指定封禁等级
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @param service   指定服务标识
     * @param level     封禁等级（必须 >= 1）
     * @return true 表示已达到或超过该封禁等级
     */
    public static boolean isDisableLevelByLoginType(String loginType, Object loginId, String service, int level) {
        validateDisableLevel(level);
        return getStpLogic(loginType).isDisableLevel(loginId, service, level);
    }

    /**
     * 校验指定账号是否已达到指定封禁等级，命中则抛出 DisableServiceException
     *
     * @param loginId 登录账号唯一标识
     * @param level   封禁等级（必须 >= 1）
     */
    public static void checkDisableLevel(Object loginId, int level) {
        validateDisableLevel(level);
        StpUtil.checkDisableLevel(loginId, level);
    }

    /**
     * 校验指定账号指定服务是否已达到指定封禁等级，命中则抛出 DisableServiceException
     *
     * @param loginId 登录账号唯一标识
     * @param service 指定服务标识
     * @param level   封禁等级（必须 >= 1）
     */
    public static void checkDisableLevel(Object loginId, String service, int level) {
        validateDisableLevel(level);
        StpUtil.checkDisableLevel(loginId, service, level);
    }

    /**
     * 校验指定账号体系下指定账号是否已达到指定封禁等级
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @param level     封禁等级（必须 >= 1）
     */
    public static void checkDisableLevelByLoginType(String loginType, Object loginId, int level) {
        validateDisableLevel(level);
        getStpLogic(loginType).checkDisableLevel(loginId, level);
    }

    /**
     * 校验指定账号体系下指定账号指定服务是否已达到指定封禁等级
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @param service   指定服务标识
     * @param level     封禁等级（必须 >= 1）
     */
    public static void checkDisableLevelByLoginType(String loginType, Object loginId, String service, int level) {
        validateDisableLevel(level);
        getStpLogic(loginType).checkDisableLevel(loginId, service, level);
    }

    /**
     * 获取指定账号当前的封禁等级（未封禁返回 -2）
     *
     * @param loginId 登录账号唯一标识
     * @return 封禁等级
     */
    public static int getDisableLevel(Object loginId) {
        return StpUtil.getDisableLevel(loginId);
    }

    /**
     * 获取指定账号指定服务当前的封禁等级（未封禁返回 -2）
     *
     * @param loginId 登录账号唯一标识
     * @param service 指定服务标识
     * @return 封禁等级
     */
    public static int getDisableLevel(Object loginId, String service) {
        return StpUtil.getDisableLevel(loginId, service);
    }

    /**
     * 获取指定账号体系下指定账号当前的封禁等级（未封禁返回 -2）
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @return 封禁等级
     */
    public static int getDisableLevelByLoginType(String loginType, Object loginId) {
        return getStpLogic(loginType).getDisableLevel(loginId);
    }

    /**
     * 获取指定账号体系下指定账号指定服务当前的封禁等级（未封禁返回 -2）
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @param service   指定服务标识
     * @return 封禁等级
     */
    public static int getDisableLevelByLoginType(String loginType, Object loginId, String service) {
        return getStpLogic(loginType).getDisableLevel(loginId, service);
    }

    private static void validateDisableLevel(int level) {
        if (level < 1) {
            throw new IllegalArgumentException("阶梯封禁等级 level 必须大于等于 1: " + level);
        }
    }

    /**
     * 解封指定账号
     *
     * @param loginId 登录账号唯一标识
     */
    public static void untieDisable(Object loginId) {
        StpUtil.untieDisable(loginId);
    }

    /**
     * 解封指定账号体系下的指定账号
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     */
    public static void untieDisableByLoginType(String loginType, Object loginId) {
        getStpLogic(loginType).untieDisable(loginId);
    }

    /**
     * 解封指定账号指定服务
     *
     * @param loginId 登录账号唯一标识
     * @param service 指定服务标识
     */
    public static void untieDisable(Object loginId, String service) {
        StpUtil.untieDisable(loginId, service);
    }

    /**
     * 解封指定账号体系下的指定账号指定服务
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @param service   指定服务标识
     */
    public static void untieDisableByLoginType(String loginType, Object loginId, String service) {
        getStpLogic(loginType).untieDisable(loginId, service);
    }

    /**
     * 判断指定账号是否已被封禁
     *
     * @param loginId 登录账号唯一标识
     * @return true 表示已被封禁
     */
    public static boolean isDisable(Object loginId) {
        return StpUtil.isDisable(loginId);
    }

    /**
     * 判断指定账号体系下的指定账号是否已被封禁
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @return true 表示已被封禁
     */
    public static boolean isDisableByLoginType(String loginType, Object loginId) {
        return getStpLogic(loginType).isDisable(loginId);
    }

    /**
     * 判断指定账号指定服务是否已被封禁
     *
     * @param loginId 登录账号唯一标识
     * @param service 指定服务标识
     * @return true 表示已被封禁
     */
    public static boolean isDisable(Object loginId, String service) {
        return StpUtil.isDisable(loginId, service);
    }

    /**
     * 判断指定账号体系下的指定账号指定服务是否已被封禁
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @param service   指定服务标识
     * @return true 表示已被封禁
     */
    public static boolean isDisableByLoginType(String loginType, Object loginId, String service) {
        return getStpLogic(loginType).isDisable(loginId, service);
    }

    /**
     * 校验指定账号是否处于封禁状态，若被封禁则抛出 DisableServiceException
     *
     * @param loginId 登录账号唯一标识
     */
    public static void checkDisable(Object loginId) {
        StpUtil.checkDisable(loginId);
    }

    /**
     * 校验指定账号体系下的指定账号是否处于封禁状态，若被封禁则抛出 DisableServiceException
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     */
    public static void checkDisableByLoginType(String loginType, Object loginId) {
        getStpLogic(loginType).checkDisable(loginId);
    }

    /**
     * 校验指定账号指定服务是否处于封禁状态，若被封禁则抛出 DisableServiceException
     *
     * @param loginId 登录账号唯一标识
     * @param service 指定服务标识
     */
    public static void checkDisable(Object loginId, String service) {
        StpUtil.checkDisable(loginId, service);
    }

    /**
     * 校验指定账号体系下的指定账号指定服务是否处于封禁状态，若被封禁则抛出 DisableServiceException
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @param service   指定服务标识
     */
    public static void checkDisableByLoginType(String loginType, Object loginId, String service) {
        getStpLogic(loginType).checkDisable(loginId, service);
    }

    /**
     * 获取指定账号封禁剩余时间（秒），-1 表示永久封禁，-2 表示未被封禁
     *
     * @param loginId 登录账号唯一标识
     * @return 剩余封禁秒数
     */
    public static long getDisableTime(Object loginId) {
        return StpUtil.getDisableTime(loginId);
    }

    /**
     * 获取指定账号体系下的指定账号封禁剩余时间（秒），-1 表示永久封禁，-2 表示未被封禁
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @return 剩余封禁秒数
     */
    public static long getDisableTimeByLoginType(String loginType, Object loginId) {
        return getStpLogic(loginType).getDisableTime(loginId);
    }

    /**
     * 获取指定账号指定服务封禁剩余时间（秒），-1 表示永久封禁，-2 表示未被封禁
     *
     * @param loginId 登录账号唯一标识
     * @param service 指定服务标识
     * @return 剩余封禁秒数
     */
    public static long getDisableTime(Object loginId, String service) {
        return StpUtil.getDisableTime(loginId, service);
    }

    /**
     * 获取指定账号体系下的指定账号指定服务封禁剩余时间（秒），-1 表示永久封禁，-2 表示未被封禁
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @param service   指定服务标识
     * @return 剩余封禁秒数
     */
    public static long getDisableTimeByLoginType(String loginType, Object loginId, String service) {
        return getStpLogic(loginType).getDisableTime(loginId, service);
    }

    // ==================== 凭据与会话生命周期查询 (Token & Session Lifecycle) ====================

    /**
     * 获取指定账号当前分配的 Token 字符串值
     *
     * @param loginId 登录账号唯一标识
     * @return Token 字符串值，不存在返回 null
     */
    public static String getTokenValueByLoginId(Object loginId) {
        return StpUtil.getTokenValueByLoginId(loginId);
    }

    /**
     * 获取指定账号体系下指定账号当前分配的 Token 字符串值
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @return Token 字符串值，不存在返回 null
     */
    public static String getTokenValueByLoginType(String loginType, Object loginId) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return getTokenValueByLoginId(loginId);
        }
        return getStpLogic(loginType).getTokenValueByLoginId(loginId);
    }

    /**
     * 获取指定账号在指定设备端当前分配的 Token 字符串值
     *
     * @param loginId    登录账号唯一标识
     * @param deviceType 设备端类型（如 PC, APP）
     * @return Token 字符串值，不存在返回 null
     */
    public static String getTokenValueByLoginId(Object loginId, String deviceType) {
        return StpUtil.getTokenValueByLoginId(loginId, deviceType);
    }

    /**
     * 获取指定账号体系下指定账号在指定设备端当前分配的 Token 字符串值
     *
     * @param loginType  账号体系标识
     * @param loginId    登录账号唯一标识
     * @param deviceType 设备端类型（如 PC, APP）
     * @return Token 字符串值，不存在返回 null
     */
    public static String getTokenValueByLoginType(String loginType, Object loginId, String deviceType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return getTokenValueByLoginId(loginId, deviceType);
        }
        return getStpLogic(loginType).getTokenValueByLoginId(loginId, deviceType);
    }

    /**
     * 获取当前 Token 的剩余有效时间（秒），-1 表示永久有效，-2 表示未登录或已失效
     *
     * @return 剩余有效秒数
     */
    public static long getTokenTimeout() {
        return StpUtil.getTokenTimeout();
    }

    /**
     * 获取指定账号体系下当前 Token 的剩余有效时间（秒），-1 表示永久有效，-2 表示未登录或已失效
     *
     * @param loginType 账号体系标识
     * @return 剩余有效秒数
     */
    public static long getTokenTimeout(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return getTokenTimeout();
        }
        return getStpLogic(loginType).getTokenTimeout();
    }

    /**
     * 获取当前 Session 的剩余有效时间（秒），-1 表示永久有效，-2 表示未登录或已失效
     *
     * @return 剩余有效秒数
     */
    public static long getSessionTimeout() {
        return StpUtil.getSessionTimeout();
    }

    /**
     * 获取指定账号体系下当前 Session 的剩余有效时间（秒），-1 表示永久有效，-2 表示未登录或已失效
     *
     * @param loginType 账号体系标识
     * @return 剩余有效秒数
     */
    public static long getSessionTimeout(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            return getSessionTimeout();
        }
        return getStpLogic(loginType).getSessionTimeout();
    }

    /**
     * 主动续期当前登录会话的 Token 剩余有效时间（默认账号体系）
     *
     * @param timeout 新的剩余有效期（必须为正且不少于 1 秒）
     */
    public static void renewTimeout(Duration timeout) {
        renewTimeout(StpUtil.TYPE, timeout);
    }

    /**
     * 主动续期指定账号体系当前登录会话的 Token 剩余有效时间
     *
     * @param loginType 账号体系标识
     * @param timeout   新的剩余有效期（必须为正且不少于 1 秒）
     */
    public static void renewTimeout(String loginType, Duration timeout) {
        long seconds = TempTokenHelper.validatePositiveDurationSeconds(timeout, "续期");
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            StpUtil.renewTimeout(seconds);
            return;
        }
        getStpLogic(loginType).renewTimeout(seconds);
    }

    /**
     * 主动续期指定 Token 凭据的剩余有效时间（默认账号体系）
     *
     * @param tokenValue 目标 Token 凭据
     * @param timeout    新的剩余有效期（必须为正且不少于 1 秒）
     */
    public static void renewTimeoutByToken(String tokenValue, Duration timeout) {
        renewTimeoutByToken(StpUtil.TYPE, tokenValue, timeout);
    }

    /**
     * 主动续期指定账号体系下指定 Token 凭据的剩余有效时间
     *
     * @param loginType  账号体系标识
     * @param tokenValue 目标 Token 凭据
     * @param timeout    新的剩余有效期（必须为正且不少于 1 秒）
     */
    public static void renewTimeoutByToken(String loginType, String tokenValue, Duration timeout) {
        if (tokenValue == null || tokenValue.isBlank()) {
            throw new IllegalArgumentException("按 Token 续期失败：tokenValue 不能为空");
        }
        long seconds = TempTokenHelper.validatePositiveDurationSeconds(timeout, "续期");
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            StpUtil.renewTimeout(tokenValue.trim(), seconds);
            return;
        }
        getStpLogic(loginType).renewTimeout(tokenValue.trim(), seconds);
    }

    // ==================== 活跃超时与终端设备治理 (Active Timeout & Terminals - Sa-Token 1.46.0) ====================

    /**
     * 刷新当前会话 Token 的最后活跃时间为当前时刻（用于关闭 autoRenew 时的按需续签或长连接心跳保活）
     */
    public static void updateLastActiveToNow() {
        StpUtil.updateLastActiveToNow();
    }

    /**
     * 刷新指定账号体系下当前会话 Token 的最后活跃时间为当前时刻
     *
     * @param loginType 账号体系标识
     */
    public static void updateLastActiveToNow(String loginType) {
        getStpLogic(loginType).updateLastActiveToNow();
    }

    /**
     * 校验当前会话 Token 是否已因空闲超过 activeTimeout 被冻结，若已冻结则抛出 NotLoginException(TOKEN_FREEZE)
     */
    public static void checkActiveTimeout() {
        StpUtil.checkActiveTimeout();
    }

    /**
     * 校验指定账号体系下当前会话 Token 是否已因空闲超过 activeTimeout 被冻结
     *
     * @param loginType 账号体系标识
     */
    public static void checkActiveTimeout(String loginType) {
        getStpLogic(loginType).checkActiveTimeout();
    }

    /**
     * 判断当前会话 Token 是否处于活跃超时冻结状态
     *
     * @return true 表示已冻结
     */
    public static boolean isFreeze() {
        return isFreeze(StpUtil.TYPE);
    }

    /**
     * 判断指定账号体系下当前会话 Token 是否处于活跃超时冻结状态
     *
     * @param loginType 账号体系标识
     * @return true 表示已冻结
     */
    public static boolean isFreeze(String loginType) {
        StpLogic logic = getStpLogic(loginType);
        String tokenValue = logic.getTokenValue();
        return tokenValue != null && !tokenValue.isBlank() && logic.isFreeze(tokenValue);
    }

    /**
     * 判断指定 Token 凭据是否处于活跃超时冻结状态
     *
     * @param tokenValue Token 凭据
     * @return true 表示已冻结
     */
    public static boolean isFreezeByToken(String tokenValue) {
        return isFreezeByToken(StpUtil.TYPE, tokenValue);
    }

    /**
     * 判断指定账号体系下指定 Token 凭据是否处于活跃超时冻结状态
     *
     * @param loginType  账号体系标识
     * @param tokenValue Token 凭据
     * @return true 表示已冻结
     */
    public static boolean isFreezeByToken(String loginType, String tokenValue) {
        if (tokenValue == null || tokenValue.isBlank()) {
            return false;
        }
        return getStpLogic(loginType).isFreeze(tokenValue.trim());
    }

    /**
     * 获取当前会话 Token 距离活跃超时被冻结的剩余时间（秒），-1 表示永不冻结，-2 表示已冻结或未登录
     *
     * @return 剩余活跃秒数
     */
    public static long getTokenActiveTimeout() {
        return StpUtil.getTokenActiveTimeout();
    }

    /**
     * 获取指定账号体系下当前会话 Token 距离活跃超时被冻结的剩余时间（秒）
     *
     * @param loginType 账号体系标识
     * @return 剩余活跃秒数
     */
    public static long getTokenActiveTimeout(String loginType) {
        return getStpLogic(loginType).getTokenActiveTimeout();
    }

    /**
     * 获取当前会话 Token 最后一次活跃时间戳（毫秒）
     *
     * @return 毫秒时间戳；未记录返回 -2
     */
    public static long getTokenLastActiveTime() {
        return StpUtil.getTokenLastActiveTime();
    }

    /**
     * 获取指定账号体系下当前会话 Token 最后一次活跃时间戳（毫秒）
     *
     * @param loginType 账号体系标识
     * @return 毫秒时间戳；未记录返回 -2
     */
    public static long getTokenLastActiveTime(String loginType) {
        return getStpLogic(loginType).getTokenLastActiveTime();
    }

    /**
     * 获取当前会话完整的 Sa-Token 凭据元数据对象
     *
     * @return SaTokenInfo
     */
    public static SaTokenInfo getTokenInfo() {
        return StpUtil.getTokenInfo();
    }

    /**
     * 获取指定账号体系下当前会话完整的 Sa-Token 凭据元数据对象
     *
     * @param loginType 账号体系标识
     * @return SaTokenInfo
     */
    public static SaTokenInfo getTokenInfo(String loginType) {
        return getStpLogic(loginType).getTokenInfo();
    }

    /**
     * 判断指定账号当前是否存在至少一个有效在线终端会话
     *
     * @param loginId 登录账号唯一标识
     * @return true 表示在线
     */
    public static boolean isOnline(Object loginId) {
        return isOnlineByLoginType(StpUtil.TYPE, loginId);
    }

    /**
     * 判断指定账号体系下指定账号当前是否存在至少一个有效在线终端会话
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @return true 表示在线
     */
    public static boolean isOnlineByLoginType(String loginType, Object loginId) {
        if (loginId == null) {
            return false;
        }
        return getStpLogic(loginType).isLogin(loginId);
    }

    /**
     * 查询指定账号的全部在线终端信息列表（空安全保底，无终端时返回空列表）
     *
     * @param loginId 登录账号唯一标识
     * @return 在线终端列表
     */
    public static List<SaTerminalInfo> getTerminalList(Object loginId) {
        return getTerminalListByLoginType(StpUtil.TYPE, loginId);
    }

    /**
     * 查询指定账号在指定设备类型下的在线终端信息列表
     *
     * @param loginId    登录账号唯一标识
     * @param deviceType 设备端类型（如 PC、APP）
     * @return 在线终端列表
     */
    public static List<SaTerminalInfo> getTerminalList(Object loginId, String deviceType) {
        return getTerminalListByLoginType(StpUtil.TYPE, loginId, deviceType);
    }

    /**
     * 查询指定账号体系下指定账号的全部在线终端信息列表
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @return 在线终端列表
     */
    public static List<SaTerminalInfo> getTerminalListByLoginType(String loginType, Object loginId) {
        if (loginId == null) {
            return Collections.emptyList();
        }
        List<SaTerminalInfo> list = getStpLogic(loginType).getTerminalListByLoginId(loginId);
        return list != null ? list : Collections.emptyList();
    }

    /**
     * 查询指定账号体系下指定账号在指定设备类型下的在线终端信息列表
     *
     * @param loginType  账号体系标识
     * @param loginId    登录账号唯一标识
     * @param deviceType 设备端类型
     * @return 在线终端列表
     */
    public static List<SaTerminalInfo> getTerminalListByLoginType(String loginType, Object loginId, String deviceType) {
        if (loginId == null) {
            return Collections.emptyList();
        }
        List<SaTerminalInfo> list = getStpLogic(loginType).getTerminalListByLoginId(loginId, deviceType);
        return list != null ? list : Collections.emptyList();
    }

    /**
     * 获取当前会话的终端详情对象
     *
     * @return 当前终端信息；未登录时返回 null
     */
    public static SaTerminalInfo getTerminalInfo() {
        return StpUtil.getTerminalInfo();
    }

    /**
     * 获取指定账号体系下当前会话的终端详情对象
     *
     * @param loginType 账号体系标识
     * @return 当前终端信息；未登录时返回 null
     */
    public static SaTerminalInfo getTerminalInfo(String loginType) {
        return getStpLogic(loginType).getTerminalInfo();
    }

    /**
     * 获取指定 Token 对应的终端详情对象
     *
     * @param tokenValue Token 凭据
     * @return 终端信息；不存在时返回 null
     */
    public static SaTerminalInfo getTerminalInfoByToken(String tokenValue) {
        return getTerminalInfoByToken(StpUtil.TYPE, tokenValue);
    }

    /**
     * 获取指定账号体系下指定 Token 对应的终端详情对象
     *
     * @param loginType  账号体系标识
     * @param tokenValue Token 凭据
     * @return 终端信息；不存在时返回 null
     */
    public static SaTerminalInfo getTerminalInfoByToken(String loginType, String tokenValue) {
        if (tokenValue == null || tokenValue.isBlank()) {
            return null;
        }
        return getStpLogic(loginType).getTerminalInfoByToken(tokenValue.trim());
    }

    /**
     * 获取当前会话绑定的设备唯一指纹标识 (deviceId)
     *
     * @return 设备唯一标识；未设置或未登录时返回 null
     */
    public static String getLoginDeviceId() {
        return StpUtil.getLoginDeviceId();
    }

    /**
     * 获取指定账号体系下当前会话绑定的设备唯一指纹标识 (deviceId)
     *
     * @param loginType 账号体系标识
     * @return 设备唯一标识；未设置或未登录时返回 null
     */
    public static String getLoginDeviceId(String loginType) {
        return getStpLogic(loginType).getLoginDeviceId();
    }

    /**
     * 判断指定设备标识是否属于目标账号的受信任历史登录设备（可用于异地/新设备登录风控告警与 MFA 免检）
     *
     * @param loginId  登录账号唯一标识
     * @param deviceId 设备唯一指纹标识
     * @return true 表示该设备为历史可信设备
     */
    public static boolean isTrustDeviceId(Object loginId, String deviceId) {
        return isTrustDeviceIdByLoginType(StpUtil.TYPE, loginId, deviceId);
    }

    /**
     * 判断指定账号体系下目标设备标识是否为指定账号的受信任历史设备
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @param deviceId  设备唯一指纹标识
     * @return true 表示该设备为历史可信设备
     */
    public static boolean isTrustDeviceIdByLoginType(String loginType, Object loginId, String deviceId) {
        if (loginId == null || deviceId == null || deviceId.isBlank()) {
            return false;
        }
        return getStpLogic(loginType).isTrustDeviceId(loginId, deviceId.trim());
    }

    /**
     * 按设备唯一指纹标识将指定账号的对应终端踢下线
     *
     * @param loginId  登录账号唯一标识
     * @param deviceId 设备唯一指纹标识
     */
    public static void kickoutByDeviceId(Object loginId, String deviceId) {
        kickoutByDeviceIdByLoginType(StpUtil.TYPE, loginId, deviceId);
    }

    /**
     * 按设备唯一指纹标识将指定账号体系下的对应终端踢下线
     *
     * @param loginType 账号体系标识
     * @param loginId   登录账号唯一标识
     * @param deviceId  设备唯一指纹标识
     */
    public static void kickoutByDeviceIdByLoginType(String loginType, Object loginId, String deviceId) {
        if (loginId == null || deviceId == null || deviceId.isBlank()) {
            return;
        }
        getStpLogic(loginType).kickout(loginId, new SaLogoutParameter().setDeviceId(deviceId.trim()));
    }

    /**
     * 按完整注销参数精确控制指定账号下线策略（支持 deviceType/deviceId/keepTokenSession/keepFreezeOps 等）
     *
     * @param loginId         登录账号唯一标识
     * @param logoutParameter 细粒度注销参数
     */
    public static void logout(Object loginId, SaLogoutParameter logoutParameter) {
        logoutByLoginType(StpUtil.TYPE, loginId, logoutParameter);
    }

    /**
     * 按完整注销参数精确控制指定账号体系下目标账号的下线策略
     *
     * @param loginType       账号体系标识
     * @param loginId         登录账号唯一标识
     * @param logoutParameter 细粒度注销参数
     */
    public static void logoutByLoginType(String loginType, Object loginId, SaLogoutParameter logoutParameter) {
        if (loginId == null) {
            return;
        }
        SaLogoutParameter actual = logoutParameter != null ? logoutParameter : new SaLogoutParameter();
        getStpLogic(loginType).logout(loginId, actual);
    }

    /**
     * 按 Token 凭据精准顶替指定会话下线
     *
     * @param tokenValue Token 凭据
     */
    public static void replacedByTokenValue(String tokenValue) {
        replacedByTokenValue(StpUtil.TYPE, tokenValue);
    }

    /**
     * 按 Token 凭据精准顶替指定账号体系下的目标会话下线
     *
     * @param loginType  账号体系标识
     * @param tokenValue Token 凭据
     */
    public static void replacedByTokenValue(String loginType, String tokenValue) {
        if (tokenValue == null || tokenValue.isBlank()) {
            return;
        }
        getStpLogic(loginType).replacedByTokenValue(tokenValue.trim());
    }

    /**
     * 应急批量踢出指定租户下的所有活跃在线会话（默认账号体系，SaaS 租户停服/欠费/安全应急处置原语）
     *
     * @param tenantId 目标租户唯一标识
     * @return 本次成功踢下线的活跃 Token 会话数量
     */
    public static int kickoutByTenant(String tenantId) {
        return kickoutByTenant(StpUtil.TYPE, tenantId);
    }

    /**
     * 应急批量踢出指定账号体系与指定租户下的所有活跃在线会话
     *
     * @param loginType 账号体系标识
     * @param tenantId  目标租户唯一标识
     * @return 本次成功踢下线的活跃 Token 会话数量
     */
    public static int kickoutByTenant(String loginType, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("按租户批量下线失败：tenantId 不能为空");
        }
        String normalizedTenant = tenantId.trim();
        StpLogic logic = getStpLogic(loginType);
        List<String> rawTokens = logic.searchTokenValue("", 0, -1, false);
        if (rawTokens == null || rawTokens.isEmpty()) {
            return 0;
        }
        String tokenPrefix = logic.splicingKeyTokenValue("");
        Set<String> seenTokens = new HashSet<>();
        Map<Object, SaSession> sessionCache = new HashMap<>();
        int kickedCount = 0;
        for (String rawKey : rawTokens) {
            String tokenValue = extractPureTokenValue(rawKey, tokenPrefix);
            if (tokenValue.isBlank() || !seenTokens.add(tokenValue)) {
                continue;
            }
            Object loginId = logic.getLoginIdByToken(tokenValue);
            if (!isValidOnlineLoginId(loginId)) {
                continue;
            }
            OnlineUser onlineUser = buildOnlineUser(logic, loginId, tokenValue, sessionCache);
            if (onlineUser != null && onlineUser.getTenantId() != null
                    && normalizedTenant.equals(onlineUser.getTenantId().trim())) {
                logic.kickoutByTokenValue(tokenValue);
                kickedCount++;
            }
        }
        log.info("【SaaS 应急处置】按租户批量踢出在线会话完成: loginType={}, tenantId={}, kickedCount={}",
                logic.getLoginType(), normalizedTenant, kickedCount);
        return kickedCount;
    }

    // ==================== 临时业务令牌便捷委托 (TempToken Delegation) ====================

    /**
     * 签发临时业务令牌（委托 {@link TempTokenHelper#createTempToken(Object, Duration)}）
     *
     * @param value   业务载荷（支持字符串与任意 POJO，零 @class 存储）
     * @param timeout 令牌有效期（必须为正数且不少于 1 秒）
     * @return 生成的临时令牌凭据
     */
    public static String createTempToken(Object value, Duration timeout) {
        return TempTokenHelper.createTempToken(value, timeout);
    }

    /**
     * 解析临时业务令牌为原始字符串载荷（委托 {@link TempTokenHelper#parseTempToken(String)}）
     *
     * @param token 临时令牌凭据
     * @return 原始字符串载荷；过期或不存在返回 null
     */
    public static String parseTempToken(String token) {
        return TempTokenHelper.parseTempToken(token);
    }

    /**
     * 解析临时业务令牌并反序列化为目标强类型对象（委托 {@link TempTokenHelper#parseTempToken(String, Class)}）
     *
     * @param token 临时令牌凭据
     * @param clazz 目标类型 Class
     * @param <T>   目标返回类型泛型
     * @return 强类型对象；过期或不存在返回 null
     */
    public static <T> T parseTempToken(String token, Class<T> clazz) {
        return TempTokenHelper.parseTempToken(token, clazz);
    }

    /**
     * 获取临时业务令牌剩余有效秒数（委托 {@link TempTokenHelper#getTempTokenTimeout(String)}）
     *
     * @param token 临时令牌凭据
     * @return 剩余有效秒数
     */
    public static long getTempTokenTimeout(String token) {
        return TempTokenHelper.getTempTokenTimeout(token);
    }

    /**
     * 主动销毁临时业务令牌（委托 {@link TempTokenHelper#deleteTempToken(String)}）
     *
     * @param token 临时令牌凭据
     */
    public static void deleteTempToken(String token) {
        TempTokenHelper.deleteTempToken(token);
    }

    /**
     * 单次原子消费临时业务令牌并还原为原始字符串载荷（委托 {@link TempTokenHelper#consumeTempToken(String)}）
     *
     * @param token 临时令牌凭据
     * @return 原始字符串载荷；过期、不存在或已被其他请求消费返回 {@code null}
     */
    public static String consumeTempToken(String token) {
        return TempTokenHelper.consumeTempToken(token);
    }

    /**
     * 单次原子消费临时业务令牌并反序列化为目标强类型对象（委托 {@link TempTokenHelper#consumeTempToken(String, Class)}）
     *
     * @param token 临时令牌凭据
     * @param clazz 目标类型 Class
     * @param <T>   目标返回类型泛型
     * @return 强类型对象；过期、不存在或已被其他请求消费返回 {@code null}
     */
    public static <T> T consumeTempToken(String token, Class<T> clazz) {
        return TempTokenHelper.consumeTempToken(token, clazz);
    }

    /**
     * 签发临时业务令牌并按需记录反向索引（委托 {@link TempTokenHelper#createTempToken(Object, Duration, boolean)}）
     *
     * @param value         业务载荷
     * @param timeout       令牌有效期
     * @param isRecordIndex 是否记录反向索引
     * @return 生成的临时令牌凭据
     */
    public static String createTempToken(Object value, Duration timeout, boolean isRecordIndex) {
        return TempTokenHelper.createTempToken(value, timeout, isRecordIndex);
    }

    /**
     * 反查指定载荷的活跃临时令牌列表（委托 {@link TempTokenHelper#getTempTokenList(Object)}）
     *
     * @param value 业务载荷
     * @return 活跃临时令牌列表
     */
    public static List<String> getTempTokenList(Object value) {
        return TempTokenHelper.getTempTokenList(value);
    }

    /**
     * 解析临时业务令牌并反序列化为复杂泛型对象（委托 {@link TempTokenHelper#parseTempToken(String, TypeReference)}）
     *
     * @param token         临时令牌凭据
     * @param typeReference Jackson 泛型类型引用
     * @param <T>           目标返回类型泛型
     * @return 强类型对象；过期或不存在返回 null
     */
    public static <T> T parseTempToken(String token, TypeReference<T> typeReference) {
        return TempTokenHelper.parseTempToken(token, typeReference);
    }

    /**
     * 单次原子消费临时业务令牌并反序列化为复杂泛型对象（委托 {@link TempTokenHelper#consumeTempToken(String, TypeReference)}）
     *
     * @param token         临时令牌凭据
     * @param typeReference Jackson 泛型类型引用
     * @param <T>           目标返回类型泛型
     * @return 强类型对象；过期、不存在或已被其他请求消费返回 {@code null}
     */
    public static <T> T consumeTempToken(String token, TypeReference<T> typeReference) {
        return TempTokenHelper.consumeTempToken(token, typeReference);
    }

    /**
     * 构建多租户复合 LoginId
     */
    public static String buildCompositeLoginId(String tenantId, String userId) {
        if (tenantId != null && !tenantId.isBlank()) {
            return tenantId.trim() + SaTokenConstant.TENANT_DELIMITER + userId.trim();
        }
        return userId.trim();
    }

    /**
     * 安全拆解多租户复合 LoginId（默认账号体系）
     *
     * @param loginId 待解析的 Sa-Token 原生 loginId
     * @return 不可变 {@link ParsedLoginId} 拆解结果
     */
    public static ParsedLoginId parseCompositeLoginId(Object loginId) {
        return parseCompositeLoginId(loginId, null);
    }

    /**
     * 安全拆解多租户复合 LoginId（支持会话优先精准消歧）
     * <p>
     * 解析优先级：
     * 1. 优先从活跃 Account-Session 读取 {@link LoginUser}：若存在明确归属租户且 {@code rawLoginId} 以
     *    {@code {tenantId}_} 开头，则按真实租户前缀长度精确剥离（兼容 tenantId 与 userId 均含下划线场景）；
     *    若会话明确无租户且 {@code userId} 与 {@code rawLoginId} 一致，则整串视为纯用户 ID 不作切分；
     * 2. 当无活跃会话或会话无可用上下文时，回退按首个 {@code _} 分隔符拆解。
     * </p>
     *
     * @param loginId   待解析的 Sa-Token 原生 loginId
     * @param loginType 账号体系类型标识（为空时回退默认 {@code "login"} 体系）
     * @return 不可变 {@link ParsedLoginId} 拆解结果
     */
    public static ParsedLoginId parseCompositeLoginId(Object loginId, String loginType) {
        if (loginId == null) {
            return new ParsedLoginId(null, null, null);
        }
        String rawLoginId = String.valueOf(loginId).trim();
        if (rawLoginId.isEmpty()) {
            return new ParsedLoginId(null, null, null);
        }
        LoginUser sessionUser = getSessionLoginUser(rawLoginId, loginType);
        return parseCompositeLoginIdWithSession(rawLoginId, sessionUser);
    }

    private static ParsedLoginId parseCompositeLoginIdWithSession(String rawLoginId, LoginUser sessionUser) {
        if (sessionUser != null) {
            String sessionTenantId = sessionUser.getTenantId();
            if (sessionTenantId != null && !sessionTenantId.isBlank()) {
                String normalizedTenantId = sessionTenantId.trim();
                String prefix = normalizedTenantId + SaTokenConstant.TENANT_DELIMITER;
                if (rawLoginId.startsWith(prefix) && rawLoginId.length() > prefix.length()) {
                    return new ParsedLoginId(normalizedTenantId, rawLoginId.substring(prefix.length()), rawLoginId);
                }
                if (sessionUser.getUserId() != null && rawLoginId.equals(sessionUser.getUserId().trim())) {
                    return new ParsedLoginId(normalizedTenantId, rawLoginId, rawLoginId);
                }
            } else if (sessionUser.getUserId() != null && rawLoginId.equals(sessionUser.getUserId().trim())) {
                return new ParsedLoginId(null, rawLoginId, rawLoginId);
            }
        }
        int delimiterIdx = rawLoginId.indexOf(SaTokenConstant.TENANT_DELIMITER);
        if (delimiterIdx > 0 && delimiterIdx < rawLoginId.length() - 1) {
            String tenantId = rawLoginId.substring(0, delimiterIdx);
            if (!tenantId.isBlank()) {
                return new ParsedLoginId(tenantId.trim(), rawLoginId.substring(delimiterIdx + 1), rawLoginId);
            }
        }
        return new ParsedLoginId(null, rawLoginId, rawLoginId);
    }

    // ==================== 身份所有权与多租户校验 (Self & Tenant Assertions) ====================

    /**
     * 断言目标用户标识为当前登录用户（非本人且非管理员时立即抛出 BusinessException 403 异常）
     *
     * @param targetUserId 目标用户标识
     */
    public static void checkSelf(String targetUserId) {
        checkSelf(targetUserId, "无权访问该资源");
    }

    /**
     * 断言目标用户标识为当前登录用户（带自定义提示消息）
     *
     * @param targetUserId 目标用户标识
     * @param message      越权提示消息
     */
    public static void checkSelf(String targetUserId, String message) {
        if (targetUserId == null || targetUserId.isBlank()) {
            throw new BusinessException(CommonResultCode.FORBIDDEN, message != null ? message : "无权访问该资源");
        }
        if (isSuperAdmin()) {
            return;
        }
        if (!isSelf(targetUserId)) {
            throw new BusinessException(CommonResultCode.FORBIDDEN, message != null ? message : "无权访问该资源");
        }
    }

    /**
     * 断言目标用户 Long 标识为当前登录用户（非本人且非管理员时立即抛出 BusinessException 403 异常）
     *
     * @param targetUserId 目标用户 Long 标识
     */
    public static void checkSelf(Long targetUserId) {
        checkSelf(targetUserId != null ? String.valueOf(targetUserId) : null);
    }

    /**
     * 断言目标用户 Long 标识为当前登录用户（带自定义提示消息）
     *
     * @param targetUserId 目标用户 Long 标识
     * @param message      越权提示消息
     */
    public static void checkSelf(Long targetUserId, String message) {
        checkSelf(targetUserId != null ? String.valueOf(targetUserId) : null, message);
    }

    /**
     * 断言指定账号体系下目标用户标识为当前登录用户（非本人且非管理员时立即抛出 BusinessException 403 异常）
     *
     * @param loginType    账号体系标识
     * @param targetUserId 目标用户标识
     */
    public static void checkSelfByLoginType(String loginType, String targetUserId) {
        checkSelfByLoginType(loginType, targetUserId, "无权访问该资源");
    }

    /**
     * 断言指定账号体系下目标用户标识为当前登录用户（带自定义提示消息）
     *
     * @param loginType    账号体系标识
     * @param targetUserId 目标用户标识
     * @param message      越权提示消息
     */
    public static void checkSelfByLoginType(String loginType, String targetUserId, String message) {
        if (targetUserId == null || targetUserId.isBlank()) {
            throw new BusinessException(CommonResultCode.FORBIDDEN, message != null ? message : "无权访问该资源");
        }
        if (isSuperAdmin(loginType)) {
            return;
        }
        if (!isSelf(loginType, targetUserId)) {
            throw new BusinessException(CommonResultCode.FORBIDDEN, message != null ? message : "无权访问该资源");
        }
    }

    /**
     * 断言指定账号体系下目标用户 Long 标识为当前登录用户（非本人且非管理员时立即抛出 BusinessException 403 异常）
     *
     * @param loginType    账号体系标识
     * @param targetUserId 目标用户 Long 标识
     */
    public static void checkSelfByLoginType(String loginType, Long targetUserId) {
        checkSelfByLoginType(loginType, targetUserId != null ? String.valueOf(targetUserId) : null);
    }

    /**
     * 断言指定账号体系下目标用户 Long 标识为当前登录用户（带自定义提示消息）
     *
     * @param loginType    账号体系标识
     * @param targetUserId 目标用户 Long 标识
     * @param message      越权提示消息
     */
    public static void checkSelfByLoginType(String loginType, Long targetUserId, String message) {
        checkSelfByLoginType(loginType, targetUserId != null ? String.valueOf(targetUserId) : null, message);
    }

    /**
     * 判断目标用户标识是否为当前登录用户本人（纯身份断言，不掺杂特权豁免）
     *
     * @param targetUserId 目标用户标识
     * @return true 表示为本人
     */
    public static boolean isSelf(String targetUserId) {
        return isSelf(StpUtil.TYPE, targetUserId);
    }

    /**
     * 判断目标用户标识是否为指定账号体系下的当前登录用户本人（纯身份断言，不掺杂特权豁免）
     *
     * @param loginType    账号体系标识
     * @param targetUserId 目标用户标识
     * @return true 表示为本人
     */
    public static boolean isSelf(String loginType, String targetUserId) {
        if (targetUserId == null || targetUserId.isBlank()) {
            return false;
        }
        String currentUserId = getUserId(loginType);
        return currentUserId != null && currentUserId.trim().equals(targetUserId.trim());
    }

    /**
     * 判断目标用户 Long 标识是否为当前登录用户本人（纯身份断言，不掺杂特权豁免）
     *
     * @param targetUserId 目标用户 Long 标识
     * @return true 表示为本人
     */
    public static boolean isSelf(Long targetUserId) {
        return isSelf(StpUtil.TYPE, targetUserId);
    }

    /**
     * 判断目标用户 Long 标识是否为指定账号体系下的当前登录用户本人（纯身份断言，不掺杂特权豁免）
     *
     * @param loginType    账号体系标识
     * @param targetUserId 目标用户 Long 标识
     * @return true 表示为本人
     */
    public static boolean isSelf(String loginType, Long targetUserId) {
        if (targetUserId == null) {
            return false;
        }
        Long currentUserId = getUserIdAsLong(loginType);
        return currentUserId != null && currentUserId.equals(targetUserId);
    }

    /**
     * 判断目标用户标识对象是否为指定账号体系下的当前登录用户本人（纯身份断言，不掺杂特权豁免）
     *
     * @param loginType    账号体系标识
     * @param targetUserId 目标用户标识对象（支持 String、Long、Integer 等类型）
     * @return true 表示为本人
     */
    public static boolean isSelf(String loginType, Object targetUserId) {
        if (targetUserId == null) {
            return false;
        }
        if (targetUserId instanceof Long idLong) {
            return isSelf(loginType, idLong);
        }
        return isSelf(loginType, String.valueOf(targetUserId));
    }

    /**
     * 判断目标用户标识是否为当前登录用户本人，或当前登录用户具备超级管理员特权
     *
     * @param targetUserId 目标用户标识
     * @return true 表示为本人或具备超级管理员特权
     */
    public static boolean isSelfOrAdmin(String targetUserId) {
        return isSelfOrAdmin(StpUtil.TYPE, targetUserId);
    }

    /**
     * 判断目标用户标识是否为指定账号体系下的当前登录用户本人，或具备超级管理员特权
     *
     * @param loginType    账号体系标识
     * @param targetUserId 目标用户标识
     * @return true 表示为本人或具备超级管理员特权
     */
    public static boolean isSelfOrAdmin(String loginType, String targetUserId) {
        return isSuperAdmin(loginType) || isSelf(loginType, targetUserId);
    }

    /**
     * 判断目标用户 Long 标识是否为当前登录用户本人，或当前登录用户具备超级管理员特权
     *
     * @param targetUserId 目标用户 Long 标识
     * @return true 表示为本人或具备超级管理员特权
     */
    public static boolean isSelfOrAdmin(Long targetUserId) {
        return isSelfOrAdmin(StpUtil.TYPE, targetUserId);
    }

    /**
     * 判断目标用户 Long 标识是否为指定账号体系下的当前登录用户本人，或具备超级管理员特权
     *
     * @param loginType    账号体系标识
     * @param targetUserId 目标用户 Long 标识
     * @return true 表示为本人或具备超级管理员特权
     */
    public static boolean isSelfOrAdmin(String loginType, Long targetUserId) {
        return isSuperAdmin(loginType) || isSelf(loginType, targetUserId);
    }

    /**
     * 判断目标租户标识是否为当前登录用户的归属租户
     *
     * @param targetTenantId 目标租户标识
     * @return true 表示归属于目标租户
     */
    public static boolean isBelongsToTenant(String targetTenantId) {
        return isBelongsToTenant(StpUtil.TYPE, targetTenantId);
    }

    /**
     * 判断目标租户标识是否为指定账号体系下当前登录用户的归属租户
     *
     * @param loginType      账号体系标识
     * @param targetTenantId 目标租户标识
     * @return true 表示归属于目标租户
     */
    public static boolean isBelongsToTenant(String loginType, String targetTenantId) {
        if (targetTenantId == null || targetTenantId.isBlank()) {
            return false;
        }
        String currentTenantId = getTenantId(loginType);
        return currentTenantId != null && currentTenantId.trim().equals(targetTenantId.trim());
    }

    /**
     * 判断目标租户 Long 标识是否为当前登录用户的归属租户
     *
     * @param targetTenantId 目标租户 Long 标识
     * @return true 表示归属于目标租户
     */
    public static boolean isBelongsToTenant(Long targetTenantId) {
        return isBelongsToTenant(StpUtil.TYPE, targetTenantId);
    }

    /**
     * 判断目标租户 Long 标识是否为指定账号体系下当前登录用户的归属租户
     *
     * @param loginType      账号体系标识
     * @param targetTenantId 目标租户 Long 标识
     * @return true 表示归属于目标租户
     */
    public static boolean isBelongsToTenant(String loginType, Long targetTenantId) {
        return targetTenantId != null && isBelongsToTenant(loginType, String.valueOf(targetTenantId));
    }

    /**
     * 校验目标租户标识是否为当前登录用户的归属租户
     *
     * @param targetTenantId 目标租户标识
     */
    public static void checkBelongsToTenant(String targetTenantId) {
        checkBelongsToTenant(targetTenantId, "非法跨租户数据访问");
    }

    /**
     * 校验目标租户标识是否为当前登录用户的归属租户（带自定义提示消息）
     *
     * @param targetTenantId 目标租户标识
     * @param message        越权提示消息
     */
    public static void checkBelongsToTenant(String targetTenantId, String message) {
        if (!isBelongsToTenant(targetTenantId)) {
            throw new BusinessException(CommonResultCode.FORBIDDEN, message != null ? message : "非法跨租户数据访问");
        }
    }

    /**
     * 校验目标租户 Long 标识是否为当前登录用户的归属租户
     *
     * @param targetTenantId 目标租户 Long 标识
     */
    public static void checkBelongsToTenant(Long targetTenantId) {
        checkBelongsToTenant(targetTenantId != null ? String.valueOf(targetTenantId) : null);
    }

    /**
     * 校验目标租户 Long 标识是否为当前登录用户的归属租户（带自定义提示消息）
     *
     * @param targetTenantId 目标租户 Long 标识
     * @param message        越权提示消息
     */
    public static void checkBelongsToTenant(Long targetTenantId, String message) {
        checkBelongsToTenant(targetTenantId != null ? String.valueOf(targetTenantId) : null, message);
    }

    /**
     * 校验目标租户标识是否为指定账号体系下当前登录用户的归属租户
     *
     * @param loginType      账号体系标识
     * @param targetTenantId 目标租户标识
     */
    public static void checkBelongsToTenantByLoginType(String loginType, String targetTenantId) {
        checkBelongsToTenantByLoginType(loginType, targetTenantId, "非法跨租户数据访问");
    }

    /**
     * 校验目标租户标识是否为指定账号体系下当前登录用户的归属租户（带自定义提示消息）
     *
     * @param loginType      账号体系标识
     * @param targetTenantId 目标租户标识
     * @param message        越权提示消息
     */
    public static void checkBelongsToTenantByLoginType(String loginType, String targetTenantId, String message) {
        if (!isBelongsToTenant(loginType, targetTenantId)) {
            throw new BusinessException(CommonResultCode.FORBIDDEN, message != null ? message : "非法跨租户数据访问");
        }
    }

    /**
     * 校验目标租户 Long 标识是否为指定账号体系下当前登录用户的归属租户
     *
     * @param loginType      账号体系标识
     * @param targetTenantId 目标租户 Long 标识
     */
    public static void checkBelongsToTenantByLoginType(String loginType, Long targetTenantId) {
        checkBelongsToTenantByLoginType(loginType, targetTenantId != null ? String.valueOf(targetTenantId) : null);
    }

    /**
     * 校验目标租户 Long 标识是否为指定账号体系下当前登录用户的归属租户（带自定义提示消息）
     *
     * @param loginType      账号体系标识
     * @param targetTenantId 目标租户 Long 标识
     * @param message        越权提示消息
     */
    public static void checkBelongsToTenantByLoginType(String loginType, Long targetTenantId, String message) {
        checkBelongsToTenantByLoginType(loginType, targetTenantId != null ? String.valueOf(targetTenantId) : null, message);
    }

    // ==================== 身份切换与瞬态模拟 (SwitchTo & RunAs) ====================

    /**
     * 切换当前会话为指定目标用户的身份（跨请求持久于 Session）
     * 适用于运维支撑、客服代客操作、技术排障等场景
     * 若已处于模拟态，则继续切换目标用户，但保留最初的 originalUserId，防止审计链路漂移
     *
     * @param targetUserId 目标用户唯一标识
     */
    public static void switchTo(String targetUserId) {
        if (targetUserId == null || targetUserId.isBlank()) {
            throw new IllegalArgumentException("切换身份失败：目标用户唯一标识不能为空");
        }
        checkLogin();
        SaSession session = StpUtil.getSession();
        if (session == null) {
            throw new IllegalStateException("切换身份失败：无法获取当前会话 Session");
        }
        // 如果当前尚未处于会话模拟态，则记录底层真实登录用户为 originalUserId
        if (session.get(SaTokenConstant.ORIGINAL_USER_ID_KEY) == null) {
            String realUserId = getRealUserId();
            if (realUserId != null && !realUserId.isBlank()) {
                session.set(SaTokenConstant.ORIGINAL_USER_ID_KEY, realUserId.trim());
            }
        }
        String trimmedTarget = targetUserId.trim();
        session.set(SaTokenConstant.SWITCH_TARGET_USER_ID_KEY, trimmedTarget);
        // 若当前线程已由 Web 拦截器显式压入真实用户上下文，同步刷新使其在同一请求后续链路立即生效
        if (UserContextHolder.getExplicit() != null) {
            UserContextHolder.set(trimmedTarget);
        }
        log.info("会话身份模拟切换: originalUserId={}, targetUserId={}",
                session.get(SaTokenConstant.ORIGINAL_USER_ID_KEY), trimmedTarget);
    }

    /**
     * 切换指定账号体系下的当前会话为指定目标用户的身份（跨请求持久于 Session）
     *
     * @param loginType    账号体系标识
     * @param targetUserId 目标用户唯一标识
     */
    public static void switchTo(String loginType, String targetUserId) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            switchTo(targetUserId);
            return;
        }
        if (targetUserId == null || targetUserId.isBlank()) {
            throw new IllegalArgumentException("切换身份失败：目标用户唯一标识不能为空");
        }
        checkLogin(loginType);
        SaSession session = getStpLogic(loginType).getSession();
        if (session == null) {
            throw new IllegalStateException("切换身份失败：无法获取当前会话 Session");
        }
        // 如果当前尚未处于会话模拟态，则记录底层真实登录用户为 originalUserId
        if (session.get(SaTokenConstant.ORIGINAL_USER_ID_KEY) == null) {
            String realUserId = getRealUserId(loginType);
            if (realUserId != null && !realUserId.isBlank()) {
                session.set(SaTokenConstant.ORIGINAL_USER_ID_KEY, realUserId.trim());
            }
        }
        String trimmedTarget = targetUserId.trim();
        session.set(SaTokenConstant.SWITCH_TARGET_USER_ID_KEY, trimmedTarget);
        if (UserContextHolder.getExplicit() != null) {
            UserContextHolder.set(trimmedTarget);
        }
        log.info("会话身份模拟切换 [loginType={}]: originalUserId={}, targetUserId={}",
                loginType, session.get(SaTokenConstant.ORIGINAL_USER_ID_KEY), trimmedTarget);
    }

    /**
     * 切换当前会话为指定目标 Long 用户标识的身份
     *
     * @param targetUserId 目标用户 Long 标识
     */
    public static void switchTo(Long targetUserId) {
        switchTo(StpUtil.TYPE, targetUserId);
    }

    /**
     * 切换指定账号体系下的当前会话为指定目标 Long 用户标识的身份
     *
     * @param loginType    账号体系标识
     * @param targetUserId 目标用户 Long 标识
     */
    public static void switchTo(String loginType, Long targetUserId) {
        if (targetUserId == null) {
            throw new IllegalArgumentException("切换身份失败：目标用户唯一标识不能为空");
        }
        switchTo(loginType, String.valueOf(targetUserId));
    }

    /**
     * 结束当前会话的身份模拟，还原为真实登录用户身份
     */
    public static void endSwitch() {
        if (!isLogin()) {
            return;
        }
        SaSession session = StpUtil.getSession(false);
        if (session != null) {
            Object originalUserId = session.get(SaTokenConstant.ORIGINAL_USER_ID_KEY);
            session.delete(SaTokenConstant.ORIGINAL_USER_ID_KEY);
            session.delete(SaTokenConstant.SWITCH_TARGET_USER_ID_KEY);
            if (UserContextHolder.getExplicit() != null) {
                String realUserId = getRealUserId();
                if (realUserId != null && !realUserId.isBlank()) {
                    UserContextHolder.set(realUserId);
                }
            }
            log.info("会话身份模拟结束，已恢复原始身份: originalUserId={}", originalUserId);
        }
    }

    /**
     * 结束指定账号体系下当前会话的身份模拟，还原为真实登录用户身份
     *
     * @param loginType 账号体系标识
     */
    public static void endSwitch(String loginType) {
        if (loginType == null || loginType.isBlank() || StpUtil.TYPE.equals(loginType)) {
            endSwitch();
            return;
        }
        if (!isLogin(loginType)) {
            return;
        }
        SaSession session = getStpLogic(loginType).getSession(false);
        if (session != null) {
            Object originalUserId = session.get(SaTokenConstant.ORIGINAL_USER_ID_KEY);
            session.delete(SaTokenConstant.ORIGINAL_USER_ID_KEY);
            session.delete(SaTokenConstant.SWITCH_TARGET_USER_ID_KEY);
            if (UserContextHolder.getExplicit() != null) {
                String realUserId = getRealUserId(loginType);
                if (realUserId != null && !realUserId.isBlank()) {
                    UserContextHolder.set(realUserId);
                }
            }
            log.info("会话身份模拟结束，已恢复原始身份 [loginType={}]: originalUserId={}", loginType, originalUserId);
        }
    }

    /**
     * 在当前线程瞬态切换为指定目标用户身份执行逻辑（带返回值）
     * 采用 ThreadLocal 栈式暂存现场并同步压栈 {@link UserContextHolder}，确保 Web 请求内 MyBatis-Plus 审计字段与
     * {@code @OperateLog} 双维身份实时生效，finally 严格恢复，杜绝线程污染与嵌套失效
     *
     * @param targetUserId 目标用户唯一标识
     * @param supplier     待执行业务代码块
     * @param <T>          返回值泛型
     * @return 执行结果
     */
    public static <T> T runAs(String targetUserId, Supplier<T> supplier) {
        if (targetUserId == null || targetUserId.isBlank()) {
            throw new IllegalArgumentException("RunAs 执行失败：目标用户标识不能为空");
        }
        if (supplier == null) {
            throw new IllegalArgumentException("RunAs 执行失败：执行体 supplier 不能为空");
        }
        String normalizedTarget = targetUserId.trim();
        RunAsContext previous = RUN_AS_CONTEXT.get();
        // 原始用户：优先沿用外层 RunAs -> 会话模拟原人 -> 默认/路由体系真实登录人 -> 当前线程显式 UserContextHolder 操作人
        String originalUserId = resolveRunAsOriginalUserId(previous);
        try {
            RUN_AS_CONTEXT.set(new RunAsContext(normalizedTarget, originalUserId));
            // 同步覆盖 UserContextHolder 显式栈，防止 Web 拦截器预先写入的真实操作人遮蔽模拟身份
            return UserContextHolder.runWithUser(normalizedTarget, supplier);
        } finally {
            if (previous != null) {
                RUN_AS_CONTEXT.set(previous);
            } else {
                RUN_AS_CONTEXT.remove();
            }
        }
    }

    private static String resolveRunAsOriginalUserId(RunAsContext previous) {
        if (previous != null && previous.getOriginalUserId() != null) {
            return previous.getOriginalUserId();
        }
        if (isRunAs()) {
            String orig = getOriginalUserId();
            if (orig != null && !orig.isBlank()) {
                return orig;
            }
        }
        String realUser = getRealUserId();
        if (realUser != null && !realUser.isBlank()) {
            return realUser;
        }
        String routeType = io.github.atengk.boot.satoken.context.SaTokenRouteContextHolder.get();
        if (routeType != null && !routeType.isBlank() && !StpUtil.TYPE.equals(routeType.trim())) {
            String routeRealUser = getRealUserId(routeType.trim());
            if (routeRealUser != null && !routeRealUser.isBlank()) {
                return routeRealUser;
            }
        }
        String currentUser = getUserId();
        if (currentUser != null && !currentUser.isBlank()) {
            return currentUser;
        }
        return UserContextHolder.getExplicit();
    }

    /**
     * 在当前线程瞬态切换为指定目标用户身份执行逻辑（无返回值）
     *
     * @param targetUserId 目标用户唯一标识
     * @param runnable     待执行业务代码块
     */
    public static void runAs(String targetUserId, Runnable runnable) {
        if (runnable == null) {
            throw new IllegalArgumentException("RunAs 执行失败：执行体 runnable 不能为空");
        }
        runAs(targetUserId, () -> {
            runnable.run();
            return null;
        });
    }

    /**
     * 在当前线程瞬态切换为指定目标 Long 用户标识的身份执行逻辑（带返回值）
     *
     * @param targetUserId 目标用户 Long 标识
     * @param supplier     待执行业务代码块
     * @param <T>          返回值泛型
     * @return 执行结果
     */
    public static <T> T runAs(Long targetUserId, Supplier<T> supplier) {
        if (targetUserId == null) {
            throw new IllegalArgumentException("RunAs 执行失败：目标用户标识不能为空");
        }
        return runAs(String.valueOf(targetUserId), supplier);
    }

    /**
     * 在当前线程瞬态切换为指定目标 Long 用户标识的身份执行逻辑（无返回值）
     *
     * @param targetUserId 目标用户 Long 标识
     * @param runnable     待执行业务代码块
     */
    public static void runAs(Long targetUserId, Runnable runnable) {
        if (targetUserId == null) {
            throw new IllegalArgumentException("RunAs 执行失败：目标用户标识不能为空");
        }
        runAs(String.valueOf(targetUserId), runnable);
    }

    // ==================== 在线会话监控与治理 (Online Sessions) ====================

    /**
     * 获取当前主账号体系的在线会话总数（基于安全增量游标检索，彻底杜绝 KEYS *）
     *
     * @return 当前在线会话总数
     */
    public static long getOnlineUserCount() {
        return getOnlineUserCount(StpUtil.TYPE);
    }

    /**
     * 获取指定账号体系的在线会话总数（基于安全增量游标检索，彻底杜绝 KEYS *）
     *
     * @param loginType 账号体系标识
     * @return 当前在线会话总数
     */
    public static long getOnlineUserCount(String loginType) {
        StpLogic logic = getStpLogic(loginType);
        List<String> rawTokens = logic.searchTokenValue("", 0, -1, false);
        if (rawTokens == null || rawTokens.isEmpty()) {
            return 0L;
        }
        return filterValidTokens(logic, rawTokens).size();
    }

    /**
     * 分页查询当前主账号体系的在线用户列表（支持按账号/用户名/用户标识/Token 关键字过滤）
     *
     * @param keyword 检索关键字（为空时检索全部）
     * @param page    当前页码（从 1 开始，兼容传入 0 自动按第 1 页处理）
     * @param size    每页显示条数
     * @return 分页在线用户列表
     */
    public static List<OnlineUser> searchOnlineUsers(String keyword, int page, int size) {
        return searchOnlineUsers(StpUtil.TYPE, keyword, page, size);
    }

    /**
     * 分页查询当前主账号体系的在线用户列表
     *
     * @param page 当前页码
     * @param size 每页显示条数
     * @return 分页在线用户列表
     */
    public static List<OnlineUser> searchOnlineUsers(int page, int size) {
        return searchOnlineUsers(StpUtil.TYPE, null, page, size);
    }

    /**
     * 分页查询指定账号体系的在线用户列表
     *
     * @param loginType 账号体系标识
     * @param page      当前页码
     * @param size      每页显示条数
     * @return 分页在线用户列表
     */
    public static List<OnlineUser> searchOnlineUsersByLoginType(String loginType, int page, int size) {
        return searchOnlineUsers(loginType, null, page, size);
    }

    /**
     * 在线会话条件检索默认最大安全扫描上限（默认 2000，防御海量 Token 场景下的慢查询与拒绝服务风险）
     */
    public static final int DEFAULT_ONLINE_SESSION_MAX_SCAN_LIMIT = 2000;

    /**
     * 在线会话分页查询默认是否按登录时间（loginTime）倒序排列（默认 true）
     */
    public static final boolean DEFAULT_ONLINE_SESSION_SORT_BY_LOGIN_TIME_DESC = true;

    /**
     * 在线会话按登录时间倒序排序比较器（loginTime 为 null 置后，同毫秒内按 tokenValue 升序确定性兜底）
     */
    private static final Comparator<OnlineUser> ONLINE_USER_LOGIN_TIME_DESC_COMPARATOR =
            Comparator.comparing(OnlineUser::getLoginTime, Comparator.nullsLast(Comparator.reverseOrder()))
                    .thenComparing(OnlineUser::getTokenValue, Comparator.nullsLast(Comparator.naturalOrder()));

    /**
     * 当前全局生效的在线会话条件检索单次安全扫描上限
     */
    private static volatile int onlineSessionMaxScanLimit = DEFAULT_ONLINE_SESSION_MAX_SCAN_LIMIT;

    /**
     * 当前全局生效的在线会话默认登录时间倒序开关
     */
    private static volatile boolean onlineSessionDefaultSortByLoginTimeDesc = DEFAULT_ONLINE_SESSION_SORT_BY_LOGIN_TIME_DESC;

    /**
     * 获取当前全局生效的在线会话条件检索最大安全扫描上限
     *
     * @return 单次最大安全扫描条数
     */
    public static int getOnlineSessionMaxScanLimit() {
        return onlineSessionMaxScanLimit;
    }

    /**
     * 设置全局在线会话条件检索最大安全扫描上限（非正数时自动回退默认值 {@value #DEFAULT_ONLINE_SESSION_MAX_SCAN_LIMIT}）
     *
     * @param maxScanLimit 单次最大安全扫描条数
     */
    public static void setOnlineSessionMaxScanLimit(int maxScanLimit) {
        onlineSessionMaxScanLimit = maxScanLimit > 0 ? maxScanLimit : DEFAULT_ONLINE_SESSION_MAX_SCAN_LIMIT;
    }

    /**
     * 获取当前全局生效的在线会话分页是否默认按登录时间倒序排列
     *
     * @return true 表示默认按 loginTime 倒序排列
     */
    public static boolean isOnlineSessionDefaultSortByLoginTimeDesc() {
        return onlineSessionDefaultSortByLoginTimeDesc;
    }

    /**
     * 设置全局在线会话分页是否默认按登录时间倒序排列
     *
     * @param sortByLoginTimeDesc 是否默认按 loginTime 倒序排列
     */
    public static void setOnlineSessionDefaultSortByLoginTimeDesc(boolean sortByLoginTimeDesc) {
        onlineSessionDefaultSortByLoginTimeDesc = sortByLoginTimeDesc;
    }

    /**
     * 重置在线会话监控扫描上限与排序配置为框架默认值
     */
    public static void resetOnlineSessionConfig() {
        onlineSessionMaxScanLimit = DEFAULT_ONLINE_SESSION_MAX_SCAN_LIMIT;
        onlineSessionDefaultSortByLoginTimeDesc = DEFAULT_ONLINE_SESSION_SORT_BY_LOGIN_TIME_DESC;
    }

    /**
     * 分页查询指定账号体系的在线用户列表（支持按账号/用户名/用户标识/Token 关键字过滤）
     *
     * @param loginType 账号体系标识
     * @param keyword   检索关键字（支持匹配账号、用户名、用户唯一标识与 Token；为空时检索全部）
     * @param page      当前页码（从 1 开始，兼容传入 0 自动按第 1 页处理）
     * @param size      每页显示条数
     * @return 分页在线用户列表（空安全保底，无匹配时返回空集合）
     */
    public static List<OnlineUser> searchOnlineUsers(String loginType, String keyword, int page, int size) {
        OnlineUserQuery query = (keyword != null && !keyword.isBlank())
                ? OnlineUserQuery.builder().keyword(keyword).build()
                : null;
        PageResult<OnlineUser> pageResult = searchOnlineUserPage(loginType, query, page, size);
        return pageResult != null && pageResult.getRecords() != null
                ? pageResult.getRecords()
                : Collections.emptyList();
    }

    /**
     * 分页查询当前主账号体系的在线用户 PageResult
     *
     * @param keyword 检索关键字
     * @param page    当前页码
     * @param size    每页显示条数
     * @return 强类型 PageResult 对象
     */
    public static PageResult<OnlineUser> searchOnlineUserPage(String keyword, int page, int size) {
        return searchOnlineUserPage(StpUtil.TYPE, keyword, page, size);
    }

    /**
     * 分页查询当前主账号体系的在线用户 PageResult
     *
     * @param page 当前页码
     * @param size 每页显示条数
     * @return 强类型 PageResult 对象
     */
    public static PageResult<OnlineUser> searchOnlineUserPage(int page, int size) {
        return searchOnlineUserPage(StpUtil.TYPE, (String) null, page, size);
    }

    /**
     * 分页查询指定账号体系的在线用户 PageResult
     *
     * @param loginType 账号体系标识
     * @param page      当前页码
     * @param size      每页显示条数
     * @return 强类型 PageResult 对象
     */
    public static PageResult<OnlineUser> searchOnlineUserPageByLoginType(String loginType, int page, int size) {
        return searchOnlineUserPage(loginType, (String) null, page, size);
    }

    /**
     * 分页查询指定账号体系的在线用户 PageResult
     *
     * @param loginType 账号体系标识
     * @param keyword   检索关键字
     * @param page      当前页码
     * @param size      每页显示条数
     * @return 强类型 PageResult 对象
     */
    public static PageResult<OnlineUser> searchOnlineUserPage(String loginType, String keyword, int page, int size) {
        OnlineUserQuery query = (keyword != null && !keyword.isBlank())
                ? OnlineUserQuery.builder().keyword(keyword).build()
                : null;
        return searchOnlineUserPage(loginType, query, page, size);
    }

    /**
     * 分页查询满足多维过滤条件的在线用户 PageResult（默认采用 {@code query.getLoginType()} 或主账号体系）
     *
     * @param page  当前页码
     * @param size  每页显示条数
     * @param query 多维组合查询条件（支持 tenantId 精确筛选、keyword 模糊检索、userId/账号/姓名/设备与精确 IP/CIDR 网段匹配）
     * @return 强类型 PageResult 对象
     */
    public static PageResult<OnlineUser> searchOnlineUserPage(int page, int size, OnlineUserQuery query) {
        return searchOnlineUserPage(null, query, page, size);
    }

    /**
     * 分页查询指定账号体系下满足多维过滤条件的在线用户 PageResult
     *
     * @param loginType 账号体系标识（为空时回退使用 {@code query.getLoginType()} 或默认 {@code "login"}）
     * @param query     多维组合查询条件（允许为 null）
     * @param page      当前页码
     * @param size      每页显示条数
     * @return 强类型 PageResult 对象
     */
    public static PageResult<OnlineUser> searchOnlineUserPage(String loginType, OnlineUserQuery query, int page, int size) {
        return searchOnlineUserPageInternal(loginType, query, page, size);
    }

    /**
     * 分页查询当前主账号体系的在线用户 PageResult（语义对齐 searchOnlineUserPage）
     *
     * @param page    当前页码
     * @param size    每页显示条数
     * @param keyword 检索关键字
     * @return 强类型 PageResult 对象
     * @see #searchOnlineUserPage(String, int, int)
     */
    public static PageResult<OnlineUser> getOnlineUsers(long page, long size, String keyword) {
        OnlineUserQuery query = (keyword != null && !keyword.isBlank())
                ? OnlineUserQuery.builder().keyword(keyword).build()
                : null;
        return searchOnlineUserPageInternal(StpUtil.TYPE, query, page, size);
    }

    /**
     * 分页查询指定账号体系的在线用户 PageResult
     *
     * @param loginType 账号体系标识
     * @param page      当前页码
     * @param size      每页显示条数
     * @param keyword   检索关键字
     * @return 强类型 PageResult 对象
     * @see #searchOnlineUserPage(String, String, int, int)
     */
    public static PageResult<OnlineUser> getOnlineUsers(String loginType, long page, long size, String keyword) {
        OnlineUserQuery query = (keyword != null && !keyword.isBlank())
                ? OnlineUserQuery.builder().keyword(keyword).build()
                : null;
        return searchOnlineUserPageInternal(loginType, query, page, size);
    }

    private static PageResult<OnlineUser> searchOnlineUserPageInternal(String loginType,
                                                                       OnlineUserQuery query,
                                                                       long page,
                                                                       long size) {
        if (page <= 0L || size <= 0L) {
            return PageResult.empty(Math.max(page, 1L), Math.max(size, 10L));
        }
        int actualSize = (int) Math.min(size, 100L);
        long pageIndex = page - 1L;
        // 先判防 long 乘法溢出，杜绝超大页码乘法回绕成负数导致 subList/get 越界异常
        boolean offsetOverflow = pageIndex > Long.MAX_VALUE / actualSize;
        long startOffset = offsetOverflow ? Long.MAX_VALUE : pageIndex * actualSize;

        String effectiveLoginType = (loginType != null && !loginType.isBlank())
                ? loginType.trim()
                : (query != null && query.getLoginType() != null && !query.getLoginType().isBlank()
                ? query.getLoginType().trim()
                : StpUtil.TYPE);
        StpLogic logic = getStpLogic(effectiveLoginType);

        boolean hasFilters = query != null && !query.hasNoFilterCriteria();
        boolean sortByLoginTimeDesc = (query != null && query.getSortByLoginTimeDesc() != null)
                ? query.getSortByLoginTimeDesc()
                : onlineSessionDefaultSortByLoginTimeDesc;
        String prioritizeToken = (query != null && query.getPrioritizeTokenValue() != null
                && !query.getPrioritizeTokenValue().isBlank())
                ? query.getPrioritizeTokenValue().trim()
                : null;

        if (!hasFilters && !sortByLoginTimeDesc) {
            // 无过滤且显式关闭默认排序时的快速分页路径：先获取有效总数，仅对当前页做重型 Session 组装
            List<String> rawTokens = logic.searchTokenValue("", 0, -1, true);
            List<String> validTokens = filterValidTokens(logic, rawTokens);
            if (prioritizeToken != null) {
                validTokens = prioritizeValidToken(logic, validTokens, prioritizeToken);
            }
            int total = validTokens.size();
            List<OnlineUser> records;
            if (startOffset < 0L || startOffset >= total) {
                records = Collections.emptyList();
            } else {
                int start = (int) startOffset;
                int end = (int) Math.min(startOffset + actualSize, total);
                records = new ArrayList<>(end - start);
                Map<Object, SaSession> sessionCache = new HashMap<>();
                for (int i = start; i < end; i++) {
                    String tokenValue = validTokens.get(i);
                    Object loginId = logic.getLoginIdByToken(tokenValue);
                    OnlineUser user = buildOnlineUser(logic, loginId, tokenValue, sessionCache);
                    if (user != null) {
                        records.add(user);
                    }
                }
            }
            return PageResult.of(records, total, page, actualSize);
        }

        // 条件过滤或默认按登录时间倒序排序：受全局/单次 maxScanLimit 安全采样上限约束
        List<OnlineUser> matchedList = collectOnlineUsers(logic, query, hasFilters, sortByLoginTimeDesc, prioritizeToken);
        int total = matchedList.size();
        List<OnlineUser> records;
        if (startOffset < 0L || startOffset >= total) {
            records = Collections.emptyList();
        } else {
            int start = (int) startOffset;
            int end = (int) Math.min(startOffset + actualSize, total);
            records = new ArrayList<>(matchedList.subList(start, end));
        }
        return PageResult.of(records, total, page, actualSize);
    }

    private static List<String> prioritizeValidToken(StpLogic logic, List<String> validTokens, String prioritizeToken) {
        List<String> mutable = new ArrayList<>(validTokens);
        int idx = mutable.indexOf(prioritizeToken);
        if (idx > 0) {
            mutable.remove(idx);
            mutable.add(0, prioritizeToken);
        } else if (idx < 0) {
            Object loginId = logic.getLoginIdByToken(prioritizeToken);
            if (isValidOnlineLoginId(loginId) && buildOnlineUser(logic, loginId, prioritizeToken) != null) {
                mutable.add(0, prioritizeToken);
            }
        }
        return mutable;
    }

    private static List<String> filterValidTokens(StpLogic logic, List<String> rawTokens) {
        if (rawTokens == null || rawTokens.isEmpty()) {
            return Collections.emptyList();
        }
        String tokenPrefix = logic.splicingKeyTokenValue("");
        List<String> validTokens = new ArrayList<>(rawTokens.size());
        for (String rawKey : rawTokens) {
            String tokenValue = extractPureTokenValue(rawKey, tokenPrefix);
            Object loginId = logic.getLoginIdByToken(tokenValue);
            if (isValidOnlineLoginId(loginId)) {
                validTokens.add(tokenValue);
            }
        }
        return validTokens;
    }

    private static List<OnlineUser> collectOnlineUsers(StpLogic logic,
                                                         OnlineUserQuery query,
                                                         boolean hasFilters,
                                                         boolean sortByLoginTimeDesc,
                                                         String prioritizeToken) {
        List<String> rawTokens = logic.searchTokenValue("", 0, -1, true);
        int scanLimit = (query != null && query.getMaxScanLimit() != null && query.getMaxScanLimit() > 0)
                ? Math.min(query.getMaxScanLimit(), onlineSessionMaxScanLimit)
                : onlineSessionMaxScanLimit;

        String tokenPrefix = logic.splicingKeyTokenValue("");
        List<OnlineUser> matchedList = new ArrayList<>();
        Set<String> seenTokens = new HashSet<>();
        Map<Object, SaSession> sessionCache = new HashMap<>();
        int scannedCount = 0;

        if (rawTokens != null && !rawTokens.isEmpty()) {
            for (String rawKey : rawTokens) {
                String tokenValue = extractPureTokenValue(rawKey, tokenPrefix);
                if (tokenValue.isBlank() || seenTokens.contains(tokenValue)) {
                    continue;
                }
                if (++scannedCount > scanLimit) {
                    log.warn("【在线用户监控】会话检索已达到最大安全扫描采样上限 {}，终止后续扫描: tenantId={}, keyword={}",
                            scanLimit,
                            query != null ? query.getTenantId() : null,
                            query != null ? query.getKeyword() : null);
                    break;
                }
                seenTokens.add(tokenValue);

                OnlineUser onlineUser = resolveMatchedOnlineUser(logic, tokenValue, query, hasFilters, sessionCache);
                if (onlineUser != null) {
                    matchedList.add(onlineUser);
                }
            }
        }

        // 未落入扫描窗口的置顶目标执行 O(1) 直查兜底（仍严格执行有效性及全部过滤条件校验）
        if (prioritizeToken != null && !seenTokens.contains(prioritizeToken)) {
            OnlineUser prioritizedUser = resolveMatchedOnlineUser(logic, prioritizeToken, query, hasFilters, sessionCache);
            if (prioritizedUser != null) {
                matchedList.add(prioritizedUser);
            }
        }

        applySortingAndPrioritization(matchedList, sortByLoginTimeDesc, prioritizeToken, scanLimit);
        return matchedList;
    }

    private static OnlineUser resolveMatchedOnlineUser(StpLogic logic,
                                                       String tokenValue,
                                                       OnlineUserQuery query,
                                                       boolean hasFilters,
                                                       Map<Object, SaSession> sessionCache) {
        Object loginId = logic.getLoginIdByToken(tokenValue);
        if (!isValidOnlineLoginId(loginId)) {
            return null;
        }
        OnlineUser onlineUser = buildOnlineUser(logic, loginId, tokenValue, sessionCache);
        if (onlineUser == null) {
            return null;
        }
        if (hasFilters && !matchesOnlineUserQuery(onlineUser, query)) {
            return null;
        }
        return onlineUser;
    }

    private static void applySortingAndPrioritization(List<OnlineUser> matchedList,
                                                      boolean sortByLoginTimeDesc,
                                                      String prioritizeToken,
                                                      int scanLimit) {
        if (matchedList.isEmpty()) {
            return;
        }
        if (sortByLoginTimeDesc) {
            matchedList.sort(ONLINE_USER_LOGIN_TIME_DESC_COMPARATOR);
        }
        if (prioritizeToken != null) {
            for (int i = 0; i < matchedList.size(); i++) {
                if (Objects.equals(prioritizeToken, matchedList.get(i).getTokenValue())) {
                    if (i > 0) {
                        OnlineUser target = matchedList.remove(i);
                        matchedList.add(0, target);
                    }
                    break;
                }
            }
        }
        if (matchedList.size() > scanLimit) {
            matchedList.subList(scanLimit, matchedList.size()).clear();
        }
    }

    private static boolean matchesOnlineUserQuery(OnlineUser user, OnlineUserQuery query) {
        if (query.getTenantId() != null && !query.getTenantId().isBlank()) {
            String actualTenant = user.getTenantId() != null ? user.getTenantId().trim() : null;
            if (!Objects.equals(query.getTenantId().trim(), actualTenant)) {
                return false;
            }
        }
        if (query.getUserId() != null && !query.getUserId().isBlank()) {
            String actualUserId = user.getUserId() != null ? user.getUserId().trim() : null;
            if (!Objects.equals(query.getUserId().trim(), actualUserId)) {
                return false;
            }
        }
        if (query.getLoginDevice() != null && !query.getLoginDevice().isBlank()) {
            if (user.getLoginDevice() == null
                    || !query.getLoginDevice().trim().equalsIgnoreCase(user.getLoginDevice().trim())) {
                return false;
            }
        }
        if (query.getDeviceId() != null && !query.getDeviceId().isBlank()) {
            String actualDeviceId = user.getDeviceId() != null ? user.getDeviceId().trim() : null;
            if (!Objects.equals(query.getDeviceId().trim(), actualDeviceId)) {
                return false;
            }
        }
        if (query.getUserAccount() != null && !query.getUserAccount().isBlank()) {
            String targetAcct = query.getUserAccount().trim().toLowerCase();
            if (user.getUserAccount() == null || !user.getUserAccount().toLowerCase().contains(targetAcct)) {
                return false;
            }
        }
        if (query.getUserName() != null && !query.getUserName().isBlank()) {
            String targetName = query.getUserName().trim().toLowerCase();
            if (user.getUserName() == null || !user.getUserName().toLowerCase().contains(targetName)) {
                return false;
            }
        }
        if (query.getLoginIp() != null && !query.getLoginIp().isBlank()) {
            if (!CidrMatcher.matches(user.getLoginIp(), query.getLoginIp().trim())) {
                return false;
            }
        }
        if (query.getKeyword() != null && !query.getKeyword().isBlank()) {
            String kw = query.getKeyword().trim().toLowerCase();
            boolean keywordMatched = (user.getUserId() != null && user.getUserId().toLowerCase().contains(kw))
                    || (user.getUserAccount() != null && user.getUserAccount().toLowerCase().contains(kw))
                    || (user.getUserName() != null && user.getUserName().toLowerCase().contains(kw))
                    || (user.getTokenValue() != null && user.getTokenValue().toLowerCase().contains(kw));
            if (!keywordMatched) {
                return false;
            }
        }
        return true;
    }

    private static OnlineUser buildOnlineUser(StpLogic logic, Object loginId, String tokenValue) {
        return buildOnlineUser(logic, loginId, tokenValue, null);
    }

    private static OnlineUser buildOnlineUser(StpLogic logic,
                                              Object loginId,
                                              String tokenValue,
                                              Map<Object, SaSession> sessionCache) {
        if (loginId == null || tokenValue == null || tokenValue.isBlank()) {
            return null;
        }
        long timeout = logic.getTokenTimeout(tokenValue);
        if (timeout <= 0 && timeout != -1L) {
            return null;
        }

        String userId = null;
        String userAccount = null;
        String userName = null;
        String tenantId = null;
        String loginType = (logic != null && logic.getLoginType() != null && !logic.getLoginType().isBlank())
                ? logic.getLoginType()
                : StpUtil.TYPE;
        String loginDevice = "default";
        String deviceId = null;
        String loginIp = "";
        Long loginTime = null;

        SaSession userSession;
        if (sessionCache != null) {
            if (sessionCache.containsKey(loginId)) {
                userSession = sessionCache.get(loginId);
            } else {
                userSession = logic.getSessionByLoginId(loginId, false);
                sessionCache.put(loginId, userSession);
            }
        } else {
            userSession = logic.getSessionByLoginId(loginId, false);
        }
        SaSession tokenSession = null;
        LoginUser loginUser = null;
        if (userSession != null) {
            loginUser = extractLoginUserFromSession(userSession, LoginUser.class, loginType);

            SaTerminalInfo term = userSession.getTerminal(tokenValue);
            if (term != null) {
                if (term.getDeviceType() != null && !term.getDeviceType().isBlank()) {
                    loginDevice = term.getDeviceType();
                }
                if (term.getDeviceId() != null && !term.getDeviceId().isBlank()) {
                    deviceId = term.getDeviceId().trim();
                }
                if (term.getCreateTime() > 0) {
                    loginTime = term.getCreateTime();
                }
                if (term.getExtra("loginIp") != null) {
                    loginIp = String.valueOf(term.getExtra("loginIp"));
                }
            }

            if (loginTime == null && userSession.getCreateTime() > 0) {
                loginTime = userSession.getCreateTime();
            }
        }

        if (loginUser == null) {
            tokenSession = logic.getTokenSessionByToken(tokenValue, false);
            if (tokenSession != null) {
                loginUser = extractLoginUserFromSession(tokenSession, LoginUser.class, loginType);
                if (tokenSession.get("loginIp") != null) {
                    loginIp = String.valueOf(tokenSession.get("loginIp"));
                }
                if (tokenSession.get("loginDevice") != null) {
                    loginDevice = String.valueOf(tokenSession.get("loginDevice"));
                }
            }
        }

        if (loginTime == null) {
            if (tokenSession == null) {
                tokenSession = logic.getTokenSessionByToken(tokenValue, false);
            }
            if (tokenSession != null && tokenSession.getCreateTime() > 0) {
                loginTime = tokenSession.getCreateTime();
            }
        }

        ParsedLoginId parsed = parseCompositeLoginIdWithSession(loginId.toString().trim(), loginUser);
        if (loginUser != null) {
            userId = (loginUser.getUserId() != null && !loginUser.getUserId().isBlank())
                    ? loginUser.getUserId() : parsed.userId();
            userAccount = loginUser.getUserAccount();
            userName = loginUser.getUserName();
            tenantId = (loginUser.getTenantId() != null && !loginUser.getTenantId().isBlank())
                    ? loginUser.getTenantId() : parsed.tenantId();
            if ((loginIp == null || loginIp.isBlank()) && loginUser.getExtraData() != null && loginUser.getExtraData().get("loginIp") != null) {
                loginIp = String.valueOf(loginUser.getExtraData().get("loginIp"));
            }
        } else {
            userId = parsed.userId();
            tenantId = parsed.tenantId();
            userAccount = userId;
            userName = userId;
        }

        return OnlineUser.builder()
                .userId(userId)
                .userAccount(userAccount)
                .userName(userName)
                .tenantId(tenantId)
                .loginType(loginType)
                .tokenValue(tokenValue)
                .loginDevice(loginDevice)
                .deviceId(deviceId)
                .loginIp(loginIp)
                .loginTime(loginTime)
                .tokenTimeout(timeout)
                .build();
    }

    private static String extractPureTokenValue(String rawKey, String tokenPrefix) {
        if (rawKey == null) {
            return "";
        }
        if (tokenPrefix != null && !tokenPrefix.isEmpty() && rawKey.startsWith(tokenPrefix)) {
            return rawKey.substring(tokenPrefix.length());
        }
        return rawKey;
    }

    private static boolean isValidOnlineLoginId(Object loginId) {
        if (loginId == null) {
            return false;
        }
        return !NotLoginException.ABNORMAL_LIST.contains(loginId.toString());
    }
}
