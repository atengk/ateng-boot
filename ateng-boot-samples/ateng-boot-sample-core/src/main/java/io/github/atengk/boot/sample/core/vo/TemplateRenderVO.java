package io.github.atengk.boot.sample.core.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Set;

/**
 * 零依赖分通道防注入模板渲染场景响应视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TemplateRenderVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 从模板中提取的有序唯一变量名集合
     */
    private Set<String> extractedVariables;

    /**
     * 按请求通道模式与缺失策略渲染后的最终文本
     */
    private String renderedContent;

    /**
     * HTML 通道防 XSS 实体转义演示输出
     */
    private String htmlSafeDemo;

    /**
     * Markdown 通道防控制符、危险协议与群提及注入演示输出
     */
    private String markdownSafeDemo;

    /**
     * 短信通道签名括号替换与控制换行清洗演示输出
     */
    private String smsSafeDemo;

    /**
     * 邮件头通道 CRLF 头注入是否成功拦截
     */
    private boolean crlfInjectionBlocked;

    /**
     * 点号路径反射访问（如 ${user.name}）是否成功拦截
     */
    private boolean dotReflectionBlocked;

    /**
     * 默认裸输出指令（$!{raw}）是否成功拦截
     */
    private boolean rawOutputDirectiveBlocked;
}
