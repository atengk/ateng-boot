package io.github.atengk.boot.mybatisplus.handler;

import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.spi.CurrentUserProvider;
import io.github.atengk.boot.mybatisplus.entity.Auditable;
import io.github.atengk.boot.mybatisplus.entity.LogicDeletable;
import io.github.atengk.boot.mybatisplus.entity.TenantAware;
import io.github.atengk.boot.mybatisplus.entity.TimeAuditable;
import io.github.atengk.boot.mybatisplus.entity.Versioned;
import io.github.atengk.boot.mybatisplus.util.EntityContractHelper;
import org.apache.ibatis.reflection.MetaObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 数据持久层智能审计元对象填充处理器
 * <p>
 * 插入时防御性填充创建/修改时间、操作人、多租户标识、乐观锁初始版本号（0）与逻辑删除未删占位值；
 * 更新时强制刷新修改时间与修改人。对未实现标准契约接口的普通 POJO 按字段 Setter 类型自适应转换
 * （支持 {@link LocalDateTime}/{@link Instant}/{@link OffsetDateTime}/{@link ZonedDateTime}/{@link Date}/{@link Long} 时间类型，
 * 以及 {@link String}/{@link Long} 操作人类型），并支持注入可测 {@link Clock}。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-15
 */
public class DefaultMetaObjectHandler implements MetaObjectHandler {

    private static final Logger log = LoggerFactory.getLogger(DefaultMetaObjectHandler.class);

    public static final String FIELD_CREATE_TIME = "createTime";
    public static final String FIELD_UPDATE_TIME = "updateTime";
    public static final String FIELD_CREATE_BY = "createBy";
    public static final String FIELD_UPDATE_BY = "updateBy";
    public static final String FIELD_TENANT_ID = "tenantId";
    public static final String DEFAULT_OPERATOR = "SYSTEM";

    private static final long SPI_WARN_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(60);

    private final CurrentUserProvider currentUserProvider;
    private final String defaultOperator;
    private final Clock clock;
    private final AtomicLong lastSpiWarnNanos = new AtomicLong(0L);

    public DefaultMetaObjectHandler(CurrentUserProvider currentUserProvider, String defaultOperator, Clock clock) {
        this.currentUserProvider = currentUserProvider;
        this.defaultOperator = (defaultOperator != null && !defaultOperator.isBlank()) ? defaultOperator : DEFAULT_OPERATOR;
        this.clock = (clock != null) ? clock : Clock.systemDefaultZone();
    }

    public DefaultMetaObjectHandler(CurrentUserProvider currentUserProvider, String defaultOperator) {
        this(currentUserProvider, defaultOperator, Clock.systemDefaultZone());
    }

    public DefaultMetaObjectHandler(String defaultOperator) {
        this(UserContextHolder::get, defaultOperator, Clock.systemDefaultZone());
    }

    public DefaultMetaObjectHandler() {
        this(UserContextHolder::get, DEFAULT_OPERATOR, Clock.systemDefaultZone());
    }

    @Override
    public void insertFill(MetaObject metaObject) {
        if (metaObject == null) {
            return;
        }
        Instant instantNow = clock.instant();
        LocalDateTime now = LocalDateTime.ofInstant(instantNow, clock.getZone());
        String operator = resolveCurrentUser();
        Object original = metaObject.getOriginalObject();

        // 1. 创建与修改时间防御性填充（优先走 TimeAuditable 快速通道，普通 POJO 按目标 Setter 类型自适应）
        if (original instanceof TimeAuditable timeAuditable) {
            if (timeAuditable.getCreateTime() == null) {
                timeAuditable.setCreateTime(now);
            }
            if (timeAuditable.getUpdateTime() == null) {
                timeAuditable.setUpdateTime(now);
            }
        } else {
            fillTimeIfNull(FIELD_CREATE_TIME, instantNow, now, metaObject);
            fillTimeIfNull(FIELD_UPDATE_TIME, instantNow, now, metaObject);
        }

        // 2. 创建与修改操作人防御性填充（兼容 String / Long 操作人列）
        if (original instanceof Auditable auditable) {
            if (auditable.getCreateBy() == null) {
                auditable.setCreateBy(operator);
            }
            if (auditable.getUpdateBy() == null) {
                auditable.setUpdateBy(operator);
            }
        } else {
            fillOperatorIfNull(FIELD_CREATE_BY, operator, metaObject);
            fillOperatorIfNull(FIELD_UPDATE_BY, operator, metaObject);
        }

        // 3. 多租户标识防御性填充（忽略租户态下跳过注入，防跨租户写入污染）
        if (original instanceof TenantAware<?> tenantAware) {
            EntityContractHelper.fillTenantIdIfNull(tenantAware);
        } else {
            fillTenantIdIfNull(metaObject);
        }

        // 4. 乐观锁初始版本号与逻辑删除未删占位值自愈（确保直接 mapper.insert 与批量写入口径 100% 一致）
        if (original instanceof Versioned versioned && versioned.getVersion() == null) {
            versioned.setVersion(0);
        }
        if (original instanceof LogicDeletable<?> logicDeletable && logicDeletable.getDeleted() == null) {
            EntityContractHelper.fillLogicNotDeletedIfNull(logicDeletable);
        }
    }

    @Override
    public void updateFill(MetaObject metaObject) {
        if (metaObject == null) {
            return;
        }
        Instant instantNow = clock.instant();
        LocalDateTime now = LocalDateTime.ofInstant(instantNow, clock.getZone());
        String operator = resolveCurrentUser();
        Object original = metaObject.getOriginalObject();

        // 更新时强制刷新修改时间与修改人，不受实体原有旧值阻碍
        if (original instanceof TimeAuditable timeAuditable) {
            timeAuditable.setUpdateTime(now);
        } else {
            setTimeProperty(FIELD_UPDATE_TIME, instantNow, now, metaObject);
        }

        if (original instanceof Auditable auditable) {
            auditable.setUpdateBy(operator);
        } else {
            setOperatorProperty(FIELD_UPDATE_BY, operator, metaObject);
        }
    }

    private void fillTimeIfNull(String fieldName, Instant instantNow, LocalDateTime localDateTime, MetaObject metaObject) {
        if (!metaObject.hasSetter(fieldName)) {
            return;
        }
        if (getFieldValByName(fieldName, metaObject) != null) {
            return;
        }
        Object adapted = adaptTimeValue(metaObject.getSetterType(fieldName), instantNow, localDateTime);
        if (adapted != null) {
            setFieldValByName(fieldName, adapted, metaObject);
        }
    }

    private void setTimeProperty(String fieldName, Instant instantNow, LocalDateTime localDateTime, MetaObject metaObject) {
        if (!metaObject.hasSetter(fieldName)) {
            return;
        }
        Object adapted = adaptTimeValue(metaObject.getSetterType(fieldName), instantNow, localDateTime);
        if (adapted != null) {
            setFieldValByName(fieldName, adapted, metaObject);
        }
    }

    private Object adaptTimeValue(Class<?> setterType, Instant instantNow, LocalDateTime localDateTime) {
        if (setterType == null || LocalDateTime.class.equals(setterType) || Object.class.equals(setterType)) {
            return localDateTime;
        }
        if (Instant.class.equals(setterType)) {
            return instantNow;
        }
        if (OffsetDateTime.class.equals(setterType)) {
            return OffsetDateTime.ofInstant(instantNow, clock.getZone());
        }
        if (ZonedDateTime.class.equals(setterType)) {
            return ZonedDateTime.ofInstant(instantNow, clock.getZone());
        }
        if (Date.class.equals(setterType)) {
            return Date.from(instantNow);
        }
        if (Long.class.equals(setterType) || long.class.equals(setterType)) {
            return instantNow.toEpochMilli();
        }
        return null;
    }

    private void fillOperatorIfNull(String fieldName, String operator, MetaObject metaObject) {
        if (!metaObject.hasSetter(fieldName) || operator == null) {
            return;
        }
        if (getFieldValByName(fieldName, metaObject) != null) {
            return;
        }
        Object adapted = adaptOperatorValue(metaObject.getSetterType(fieldName), operator);
        if (adapted != null) {
            setFieldValByName(fieldName, adapted, metaObject);
        }
    }

    private void setOperatorProperty(String fieldName, String operator, MetaObject metaObject) {
        if (!metaObject.hasSetter(fieldName) || operator == null) {
            return;
        }
        Object adapted = adaptOperatorValue(metaObject.getSetterType(fieldName), operator);
        if (adapted != null) {
            setFieldValByName(fieldName, adapted, metaObject);
        }
    }

    private static Object adaptOperatorValue(Class<?> setterType, String operator) {
        if (setterType == null || String.class.equals(setterType) || Object.class.equals(setterType)) {
            return operator;
        }
        if (Long.class.equals(setterType) || long.class.equals(setterType)) {
            String trimmed = operator.trim();
            if (isSignedAsciiLong(trimmed)) {
                try {
                    return Long.parseLong(trimmed);
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static boolean isSignedAsciiLong(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        int start = (text.charAt(0) == '-') ? 1 : 0;
        if (start == text.length()) {
            return false;
        }
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    /**
     * 解析当前操作人标识：优先调用 SPI，捕获业务异常（不吞 Error）并以 60s 节流输出 WARN，随后回退至 UserContextHolder 与兜底标识
     */
    private String resolveCurrentUser() {
        String user = null;
        if (currentUserProvider != null) {
            try {
                user = currentUserProvider.getCurrentUser();
            } catch (Exception ex) {
                logSpiFailureThrottled(ex);
            }
        }

        if (user == null || user.isBlank()) {
            user = UserContextHolder.get();
        }

        if (user == null || user.isBlank()) {
            user = defaultOperator;
        }

        return user;
    }

    private void logSpiFailureThrottled(Exception ex) {
        long nowNanos = System.nanoTime();
        long prev = lastSpiWarnNanos.get();
        if (prev == 0L || nowNanos - prev >= SPI_WARN_INTERVAL_NANOS) {
            if (lastSpiWarnNanos.compareAndSet(prev, nowNanos)) {
                log.warn("CurrentUserProvider 获取当前操作人异常，已自动回退至内存上下文/兜底操作人 [{}]: {}",
                        defaultOperator, ex.getMessage());
            }
        }
    }

    private void fillTenantIdIfNull(MetaObject metaObject) {
        if (metaObject == null || !metaObject.hasSetter(FIELD_TENANT_ID) || TenantContextHolder.isIgnoreTenant()) {
            return;
        }
        Object currentVal = getFieldValByName(FIELD_TENANT_ID, metaObject);
        if (currentVal != null) {
            return;
        }
        String tenantId = TenantContextHolder.getTenantId();
        if (tenantId == null || tenantId.isBlank()) {
            return;
        }
        Class<?> setterType = metaObject.getSetterType(FIELD_TENANT_ID);
        Object converted = EntityContractHelper.convertTenantId(setterType, tenantId);
        if (converted != null) {
            setFieldValByName(FIELD_TENANT_ID, converted, metaObject);
        }
    }
}
