package io.github.atengk.boot.sample.workflow.dto;

import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 轻量附言与抄送动作请求 DTO（适用于驳回、撤回与强终操作）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class CommentActionHttpRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    private String comment;

    private List<String> ccUserIds = new ArrayList<>();
}
