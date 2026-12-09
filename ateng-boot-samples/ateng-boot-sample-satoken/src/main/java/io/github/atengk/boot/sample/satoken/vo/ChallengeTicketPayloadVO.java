package io.github.atengk.boot.sample.satoken.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 挑战令牌内部载荷视图对象（持久化存储用）
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChallengeTicketPayloadVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 业务场景标识
     */
    private String bizScene;

    /**
     * 关联业务目标标识
     */
    private String targetId;

    /**
     * 服务端期望核验的挑战码（只读端点不会返回该字段）
     */
    private String expectedCode;

    /**
     * 签发申请人唯一标识
     */
    private String requesterId;
}
