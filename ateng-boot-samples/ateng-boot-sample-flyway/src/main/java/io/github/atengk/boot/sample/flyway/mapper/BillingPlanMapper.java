package io.github.atengk.boot.sample.flyway.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.atengk.boot.sample.flyway.entity.BillingPlanEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 计费套餐插件配置 Mapper
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Mapper
public interface BillingPlanMapper extends BaseMapper<BillingPlanEntity> {
}
