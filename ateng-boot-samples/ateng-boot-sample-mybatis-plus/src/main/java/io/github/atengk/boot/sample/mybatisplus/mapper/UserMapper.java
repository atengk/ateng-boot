package io.github.atengk.boot.sample.mybatisplus.mapper;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Constants;
import io.github.atengk.boot.mybatisplus.annotation.DataScope;
import io.github.atengk.boot.mybatisplus.annotation.IgnoreSqlLog;
import io.github.atengk.boot.mybatisplus.mapper.AtengBaseMapper;
import io.github.atengk.boot.sample.mybatisplus.entity.UserEntity;
import io.github.atengk.boot.sample.mybatisplus.model.UserDeptDetailVO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 系统用户持久层 Mapper 接口
 * 继承 AtengBaseMapper 挂载原生批量 Insert/Upsert/Update 与原生 Cursor 流式查询方法
 *
 * @author Ateng
 * @since 2026-10-19
 */
public interface UserMapper extends AtengBaseMapper<UserEntity> {

    /**
     * 声明 @DataScope 细粒度数据权限过滤查询（同时绑定部门列 dept_id 与本人审计列 create_by）
     *
     * @param wrapper 条件构造器
     * @return 过滤后可见用户列表
     */
    @DataScope(deptColumn = "dept_id", userColumn = "create_by")
    @Select("SELECT * FROM sys_user ${ew.customSqlSegment}")
    List<UserEntity> selectAccessibleUsers(@Param(Constants.WRAPPER) Wrapper<UserEntity> wrapper);

    /**
     * 多表联查部门与用户分页方法（XML 实现，支持 AST 别名自愈与动态条件注入）
     *
     * @param page    分页对象
     * @param wrapper 包含动态条件与排序的 Wrapper
     * @return 包含用户与部门联合投影的 IPage 分页结果
     */
    IPage<UserDeptDetailVO> selectUserDeptPage(IPage<UserDeptDetailVO> page, @Param(Constants.WRAPPER) Wrapper<UserDeptDetailVO> wrapper);

    /**
     * 多表联查部门与用户列表方法（XML 实现，支持 AST 别名自愈与 listDynamic 方法引用直出）
     *
     * @param wrapper 包含动态条件与排序的 Wrapper
     * @return 包含用户与部门联合投影的 VO 列表
     */
    List<UserDeptDetailVO> selectUserDeptList(@Param(Constants.WRAPPER) Wrapper<UserDeptDetailVO> wrapper);

    /**
     * 演示包含密码/凭据敏感参数的查询方法（用于慢 SQL 拦截器密码脱敏实测）
     *
     * @param username 用户名
     * @param password 密码凭据
     * @return 匹配的用户列表
     */
    @Select("SELECT * FROM sys_user WHERE name = #{username} AND #{password} IS NOT NULL")
    List<UserEntity> selectByUsernameAndPassword(@Param("username") String username, @Param("password") String password);

    /**
     * H2 离线模式带受控休眠的慢 SQL 演示查询（真实触发 SlowSqlInterceptor 阈值告警与密码脱敏）
     *
     * @param username 用户名
     * @param password 密码凭据
     * @param delayMs  受控休眠毫秒数
     * @return 匹配的用户列表
     */
    @Select("SELECT id, name, age, email, phone, dept_id FROM sys_user WHERE name = #{username} AND #{password} IS NOT NULL "
            + "UNION ALL SELECT NULL, NULL, NULL, NULL, NULL, NULL FROM (SELECT 1 AS _one) _d WHERE SAMPLE_SLEEP(#{delayMs}) = 1")
    List<UserEntity> selectByUsernameAndPasswordWithDelay(
            @Param("username") String username,
            @Param("password") String password,
            @Param("delayMs") long delayMs);

    /**
     * MySQL / MariaDB 真实数据库模式下使用原生 {@code SLEEP(seconds)} 的慢 SQL 演示查询
     *
     * @param username     用户名
     * @param password     密码凭据
     * @param delaySeconds 受控休眠秒数（已钳制上限）
     * @return 匹配的用户列表
     */
    @Select("SELECT id, name, age, email, phone, dept_id FROM sys_user WHERE name = #{username} AND #{password} IS NOT NULL "
            + "UNION ALL SELECT NULL, NULL, NULL, NULL, NULL, NULL FROM (SELECT 1 AS _one) _d WHERE SLEEP(#{delaySeconds}) = 1")
    List<UserEntity> selectByUsernameAndPasswordWithMysqlDelay(
            @Param("username") String username,
            @Param("password") String password,
            @Param("delaySeconds") double delaySeconds);

    /**
     * PostgreSQL 真实数据库模式下使用原生 {@code pg_sleep(seconds)} 的慢 SQL 演示查询
     * <p>
     * 严禁附加 {@code AND 1 = 0}，否则 PostgreSQL 优化器会直接常量折叠跳过 {@code pg_sleep} 执行；
     * 利用 {@code pg_sleep}（VOLATILE 返回非空 void）配合 {@code IS NULL} 恒假，确保必然休眠且不产生脏行。
     * </p>
     *
     * @param username     用户名
     * @param password     密码凭据
     * @param delaySeconds 受控休眠秒数（已钳制上限）
     * @return 匹配的用户列表
     */
    @Select("SELECT id, name, age, email, phone, dept_id FROM sys_user WHERE name = #{username} AND #{password} IS NOT NULL "
            + "UNION ALL SELECT NULL, NULL, NULL, NULL, NULL, NULL FROM (SELECT 1 AS _one) _d WHERE pg_sleep(#{delaySeconds}) IS NULL")
    List<UserEntity> selectByUsernameAndPasswordWithPgDelay(
            @Param("username") String username,
            @Param("password") String password,
            @Param("delaySeconds") double delaySeconds);

    /**
     * 心跳探测查询方法（声明 @IgnoreSqlLog 豁免 SQL 审计拦截与控制台看板输出）
     *
     * @return 探测返回值 1
     */
    @IgnoreSqlLog
    @Select("SELECT 1")
    Integer pingHeartbeat();
}
