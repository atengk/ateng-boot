package io.github.atengk.boot.sample.mybatisplus.service;

import io.github.atengk.boot.mybatisplus.slowsql.SlowSqlEvent;
import io.github.atengk.boot.sample.mybatisplus.model.UserDynamicVO;

import java.util.List;

/**
 * 慢 SQL 性能拦截、敏感脱敏与告警业务场景服务契约
 * 演示慢 SQL 执行耗时拦截、格式化可执行 SQL 美化、调用栈定位与敏感字段掩码（零持久层实体泄露）
 *
 * @author Ateng
 * @since 2026-10-28
 */
public interface SlowSqlAlertScenarioService {

    /**
     * 创建包含敏感加密字段的用户（演示插入时 @FieldEncrypt 字段掩码）
     *
     * @param name   用户姓名
     * @param age    年龄
     * @param email  邮箱（加密字段）
     * @param phone  手机号（加密字段）
     * @param deptId 部门 ID
     * @return 保存后的用户强类型视图对象（零 Entity 泄露）
     */
    UserDynamicVO createUserWithEncryptedFields(String name, Integer age, String email, String phone, Long deptId);

    /**
     * 根据主键查询用户视图（演示查询触发慢 SQL 拦截）
     *
     * @param id 用户主键 ID
     * @return 用户强类型视图对象，未查询到返回 null
     */
    UserDynamicVO getUserById(Long id);

    /**
     * 查询符合年龄条件的用户视图列表
     *
     * @param minAge 最小年龄
     * @return 用户强类型视图对象列表（保底空列表，严禁返回 null）
     */
    List<UserDynamicVO> listUsersByAge(Integer minAge);

    /**
     * 执行包含明文密码参数的查询以触发慢 SQL 拦截器密码脱敏实测
     *
     * @param username 用户名
     * @param password 密码凭据
     * @return 匹配的用户视图列表
     */
    List<UserDynamicVO> triggerSlowSqlWithPasswordParam(String username, String password);

    /**
     * 执行带受控延迟的密码参数查询，在默认阈值下真实触发慢 SQL 告警与凭据脱敏
     *
     * @param username 用户名
     * @param password 密码凭据
     * @param delayMs  H2 离线模式模拟执行耗时（毫秒，0 表示直接执行）
     * @return 匹配的用户视图列表
     */
    List<UserDynamicVO> triggerSlowSqlWithPasswordParam(String username, String password, long delayMs);

    /**
     * 获取所有收集到的慢 SQL 告警事件
     *
     * @return 慢 SQL 事件列表
     */
    List<SlowSqlEvent> getCapturedAlerts();

    /**
     * 清空已收集的慢 SQL 告警事件
     */
    void clearAlerts();
}
