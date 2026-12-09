package io.github.atengk.boot.sample.realtime.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.util.Set;

/**
 * 一次性 WebSocket 握手短票据签发响应 VO
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TicketIssueVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String ticket;
    private String authType;
    private String endpointId;
    private boolean readOnly;
    private Set<String> scopes;
    private long ttlSeconds;
}
