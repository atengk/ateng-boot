package io.github.atengk.boot.sample.flyway.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.atengk.boot.sample.flyway.entity.WorkflowDefinitionEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 工作流插件定义 Mapper
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Mapper
public interface WorkflowDefinitionMapper extends BaseMapper<WorkflowDefinitionEntity> {
}
