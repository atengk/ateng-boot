package io.github.atengk.boot.satoken.cache;

import java.util.Collections;
import java.util.List;

/**
 * 业务数据源角色与权限加载器契约
 * 供业务系统自定义实现从底层持久层加载角色与权限映射，未自定义时默认从当前会话载荷读取
 *
 * @author Ateng
 * @since 2026-10-17
 */
public interface UserRolePermissionLoader {

    /**
     * 根据用户 ID 加载其拥有的角色编码列表
     *
     * @param userId 用户唯一标识
     * @return 角色列表
     */
    List<String> loadRolesByUserId(String userId);

    /**
     * 根据用户 ID 与账号体系标识加载其拥有的角色编码列表（多账号隔离扩展）
     *
     * @param userId    用户唯一标识
     * @param loginType 账号体系类型标识（如 admin / member）
     * @return 角色列表
     */
    default List<String> loadRolesByUserId(String userId, String loginType) {
        return loadRolesByUserId(userId);
    }

    /**
     * 根据用户 ID、账号体系标识与租户标识加载其拥有的角色编码列表（多租户与多账号隔离扩展）
     *
     * @param userId    剥离租户前缀后的业务侧纯净用户唯一标识
     * @param loginType 账号体系类型标识（如 admin / member）
     * @param tenantId  用户主体归属租户标识（可能为 null）
     * @return 角色列表
     */
    default List<String> loadRolesByUserId(String userId, String loginType, String tenantId) {
        return (loginType == null || loginType.isBlank())
                ? loadRolesByUserId(userId)
                : loadRolesByUserId(userId, loginType);
    }

    /**
     * 根据角色编码加载该角色关联的权限码列表
     *
     * @param roleCode 角色编码
     * @return 权限码列表
     */
    List<String> loadPermissionsByRole(String roleCode);

    /**
     * 根据角色编码与账号体系标识加载该角色关联的权限码列表（多账号隔离扩展）
     *
     * @param roleCode  角色编码
     * @param loginType 账号体系类型标识（如 admin / member）
     * @return 权限码列表
     */
    default List<String> loadPermissionsByRole(String roleCode, String loginType) {
        return loadPermissionsByRole(roleCode);
    }

    /**
     * 根据角色编码、账号体系标识与租户标识加载该角色关联的权限码列表（多租户角色缓存隔离扩展）
     *
     * @param roleCode  角色编码
     * @param loginType 账号体系类型标识（如 admin / member）
     * @param tenantId  租户唯一标识（可能为 null）
     * @return 权限码列表
     */
    default List<String> loadPermissionsByRole(String roleCode, String loginType, String tenantId) {
        return (loginType == null || loginType.isBlank())
                ? loadPermissionsByRole(roleCode)
                : loadPermissionsByRole(roleCode, loginType);
    }

    /**
     * 根据用户 ID 加载用户个人特有的额外直属权限码列表（可选）
     *
     * @param userId 用户唯一标识
     * @return 直属权限码列表
     */
    default List<String> loadDirectPermissionsByUserId(String userId) {
        return Collections.emptyList();
    }

    /**
     * 根据用户 ID 与账号体系标识加载用户个人特有的额外直属权限码列表（多账号隔离扩展）
     *
     * @param userId    用户唯一标识
     * @param loginType 账号体系类型标识（如 admin / member）
     * @return 直属权限码列表
     */
    default List<String> loadDirectPermissionsByUserId(String userId, String loginType) {
        return loadDirectPermissionsByUserId(userId);
    }

    /**
     * 根据用户 ID、账号体系标识与租户标识加载用户个人特有的额外直属权限码列表（多租户与多账号隔离扩展）
     *
     * @param userId    剥离租户前缀后的业务侧纯净用户唯一标识
     * @param loginType 账号体系类型标识（如 admin / member）
     * @param tenantId  用户主体归属租户标识（可能为 null）
     * @return 直属权限码列表
     */
    default List<String> loadDirectPermissionsByUserId(String userId, String loginType, String tenantId) {
        return (loginType == null || loginType.isBlank())
                ? loadDirectPermissionsByUserId(userId)
                : loadDirectPermissionsByUserId(userId, loginType);
    }

    /**
     * 校验指定用户在业务持久层中是否处于封禁/禁用状态（对接 Sa-Token 1.46.0 {@code StpInterface#isDisabled}）
     * <p>
     * 当 Redis 重启或封禁键缺失时，Sa-Token 自动回源此方法核实数据库账号封禁状态；
     * 默认返回 {@code false}，业务侧可按需覆写以实现数据库级持久化封禁联动。
     * </p>
     *
     * @param userId    剥离租户前缀后的业务侧纯净用户唯一标识
     * @param service   封禁业务标识（如 {@code login}、{@code comment}）
     * @param loginType 账号体系类型标识（如 admin / member）
     * @param tenantId  用户主体归属租户标识（可能为 null）
     * @return true 表示该账号在业务数据源中处于封禁状态
     */
    default boolean isDisabled(String userId, String service, String loginType, String tenantId) {
        return false;
    }
}
