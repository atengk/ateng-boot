package io.github.atengk.boot.notification;

import io.github.atengk.boot.notification.adapter.DingTalkPayloadBuilder;
import io.github.atengk.boot.notification.adapter.NotificationPayloadOptions;
import io.github.atengk.boot.notification.exception.NotificationException;
import io.github.atengk.boot.notification.exception.NotificationResultCode;
import io.github.atengk.boot.notification.model.CardActionFallbackStrategy;
import io.github.atengk.boot.notification.model.CardButton;
import io.github.atengk.boot.notification.model.CardButtonOrientation;
import io.github.atengk.boot.notification.model.CardMessage;
import io.github.atengk.boot.notification.model.ImageMessage;
import io.github.atengk.boot.notification.model.LinkMessage;
import io.github.atengk.boot.notification.model.MarkdownMessage;
import io.github.atengk.boot.notification.model.RawMessage;
import io.github.atengk.boot.notification.model.TextMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 钉钉群机器人报文构建适配器单元测试
 *
 * @author Ateng
 * @since 2026-10-23
 */
class DingTalkPayloadBuilderTest {

    private final DingTalkPayloadBuilder builder = new DingTalkPayloadBuilder();

    @Test
    @DisplayName("验证 TextMessage 转译为钉钉 text 报文并携带 at 节点")
    @SuppressWarnings("unchecked")
    void testBuildTextPayload() {
        TextMessage text = TextMessage.of("CPU 负载超过 90%")
                .atAll()
                .atMobiles("13800000001")
                .atUserIds("ding_user_123");

        Map<String, Object> payload = builder.buildPayload(text);

        assertEquals("text", payload.get("msgtype"));
        Map<String, Object> textObj = (Map<String, Object>) payload.get("text");
        assertEquals("CPU 负载超过 90%", textObj.get("content"));

        Map<String, Object> atObj = (Map<String, Object>) payload.get("at");
        assertNotNull(atObj);
        assertEquals(true, atObj.get("isAtAll"));
        assertEquals(List.of("13800000001"), atObj.get("atMobiles"));
        assertEquals(List.of("ding_user_123"), atObj.get("atUserIds"));
    }

    @Test
    @DisplayName("验证 MarkdownMessage 转译为钉钉 markdown 报文并幂等追加 @成员 文本")
    @SuppressWarnings("unchecked")
    void testBuildMarkdownPayload() {
        MarkdownMessage md = MarkdownMessage.of("构建告警", "### 编译失败\n- 模块: `core`")
                .atMobiles("13900000000")
                .atUserIds("ding_dev_01");

        Map<String, Object> payload = builder.buildPayload(md);

        assertEquals("markdown", payload.get("msgtype"));
        Map<String, Object> mdObj = (Map<String, Object>) payload.get("markdown");
        assertEquals("构建告警", mdObj.get("title"));
        assertEquals("### 编译失败\n- 模块: `core`\n\n@13900000000 @ding_dev_01", mdObj.get("text"));

        Map<String, Object> atObj = (Map<String, Object>) payload.get("at");
        assertNotNull(atObj);
        assertEquals(false, atObj.get("isAtAll"));
        assertEquals(List.of("13900000000"), atObj.get("atMobiles"));
        assertEquals(List.of("ding_dev_01"), atObj.get("atUserIds"));
    }

    @Test
    @DisplayName("验证 MarkdownMessage 正文已存在 @ 成员文本时不会重复追加")
    @SuppressWarnings("unchecked")
    void testBuildMarkdownPayloadWithExistingMentions() {
        MarkdownMessage md = MarkdownMessage.of("告警提醒", "注意：@所有人 @13900000000 请尽快上线核查")
                .atAll()
                .atMobiles("13900000000");

        Map<String, Object> payload = builder.buildPayload(md);

        Map<String, Object> mdObj = (Map<String, Object>) payload.get("markdown");
        // 正文已包含 @所有人 和 @13900000000，保持原样，不重复追加
        assertEquals("注意：@所有人 @13900000000 请尽快上线核查", mdObj.get("text"));

        Map<String, Object> atObj = (Map<String, Object>) payload.get("at");
        assertNotNull(atObj);
        assertEquals(true, atObj.get("isAtAll"));
        assertEquals(List.of("13900000000"), atObj.get("atMobiles"));
    }

    @Test
    @DisplayName("验证 CardMessage 具备单跳转行动时转译为钉钉 singleAction actionCard")
    @SuppressWarnings("unchecked")
    void testBuildSingleActionCardPayload() {
        CardMessage card = CardMessage.of("发布单待确认", "v1.2.0 发布申请已提交")
                .singleAction("进入控制台审批", "https://ops.example.com/deploy/1");

        Map<String, Object> payload = builder.buildPayload(card);

        assertEquals("actionCard", payload.get("msgtype"));
        Map<String, Object> actionCard = (Map<String, Object>) payload.get("actionCard");
        assertEquals("发布单待确认", actionCard.get("title"));
        assertEquals("v1.2.0 发布申请已提交", actionCard.get("text"));
        assertEquals("进入控制台审批", actionCard.get("singleTitle"));
        assertEquals("https://ops.example.com/deploy/1", actionCard.get("singleURL"));
        assertNull(actionCard.get("btns"));
    }

    @Test
    @DisplayName("验证 CardMessage 多按钮时转译为钉钉 btns 列表 actionCard 并内嵌主图")
    @SuppressWarnings("unchecked")
    void testBuildMultiButtonActionCardPayload() {
        CardMessage card = CardMessage.of("P0 故障通报", "核心支付服务响应超时")
                .mainImageUrl("https://img.example.com/alert.png")
                .button(CardButton.of("查看监控", "https://monitor.example.com"))
                .button(CardButton.of("处理故障", "https://ops.example.com"));

        Map<String, Object> payload = builder.buildPayload(card);

        assertEquals("actionCard", payload.get("msgtype"));
        Map<String, Object> actionCard = (Map<String, Object>) payload.get("actionCard");
        assertEquals("P0 故障通报", actionCard.get("title"));
        assertTrue(((String) actionCard.get("text")).contains("![P0 故障通报](https://img.example.com/alert.png)"));
        assertTrue(((String) actionCard.get("text")).contains("核心支付服务响应超时"));

        assertEquals("0", actionCard.get("btnOrientation"));
        List<Map<String, String>> btns = (List<Map<String, String>>) actionCard.get("btns");
        assertEquals(2, btns.size());
        assertEquals("查看监控", btns.get(0).get("title"));
        assertEquals("https://monitor.example.com", btns.get(0).get("actionURL"));
    }

    @Test
    @DisplayName("验证 CardMessage 携带 @人 时钉钉 ActionCard 正确生成 at 节点并在正文幂等追加 @ 提醒文本")
    @SuppressWarnings("unchecked")
    void testBuildCardPayloadWithMention() {
        CardMessage card = CardMessage.of("发布单待确认", "v1.2.0 发布申请已提交")
                .singleAction("进入控制台审批", "https://ops.example.com/deploy/1")
                .atAll()
                .atMobiles("13800000001")
                .atUserIds("ding_user_456");

        Map<String, Object> payload = builder.buildPayload(card);

        Map<String, Object> actionCard = (Map<String, Object>) payload.get("actionCard");
        String cardText = (String) actionCard.get("text");
        assertTrue(cardText.contains("v1.2.0 发布申请已提交"));
        assertTrue(cardText.contains("@所有人"));
        assertTrue(cardText.contains("@13800000001"));
        assertTrue(cardText.contains("@ding_user_456"));

        Map<String, Object> atObj = (Map<String, Object>) payload.get("at");
        assertNotNull(atObj);
        assertEquals(true, atObj.get("isAtAll"));
        assertEquals(List.of("13800000001"), atObj.get("atMobiles"));
        assertEquals(List.of("ding_user_456"), atObj.get("atUserIds"));
    }

    @Test
    @DisplayName("验证 CardMessage 无有效按钮 URL 时默认降级为原生 markdown（消除 open.dingtalk.com 伪链接）并支持多策略切换")
    @SuppressWarnings("unchecked")
    void testBuildCardPayloadWithoutButtonsFallbackStrategies() {
        CardMessage card = CardMessage.of("纯展示通知", "无任何交互跳转按钮")
                .singleAction("只有文案没有链接", "   ");

        // 1. 默认 DOWNGRADE_TO_MARKDOWN
        Map<String, Object> mdPayload = builder.buildPayload(card);
        assertEquals("markdown", mdPayload.get("msgtype"));
        Map<String, Object> mdNode = (Map<String, Object>) mdPayload.get("markdown");
        assertEquals("纯展示通知", mdNode.get("title"));
        String mdText = (String) mdNode.get("text");
        assertTrue(mdText.contains("### 纯展示通知"));
        assertTrue(mdText.contains("无任何交互跳转按钮"));
        assertFalse(mdText.contains("open.dingtalk.com"));

        // 2. FALLBACK_DEFAULT_URL
        NotificationPayloadOptions fallbackOpts = NotificationPayloadOptions.builder()
                .cardActionFallbackStrategy(CardActionFallbackStrategy.FALLBACK_DEFAULT_URL)
                .build();
        Map<String, Object> fallbackPayload = builder.buildPayload(card, fallbackOpts);
        assertEquals("actionCard", fallbackPayload.get("msgtype"));
        Map<String, Object> fallbackCard = (Map<String, Object>) fallbackPayload.get("actionCard");
        assertEquals("查看详情", fallbackCard.get("singleTitle"));
        assertEquals("https://open.dingtalk.com", fallbackCard.get("singleURL"));
        assertNull(fallbackCard.get("btns"));

        // 3. OMIT_ACTION
        NotificationPayloadOptions omitOpts = NotificationPayloadOptions.builder()
                .cardActionFallbackStrategy(CardActionFallbackStrategy.OMIT_ACTION)
                .build();
        Map<String, Object> omitPayload = builder.buildPayload(card, omitOpts);
        assertEquals("actionCard", omitPayload.get("msgtype"));
        Map<String, Object> omitCard = (Map<String, Object>) omitPayload.get("actionCard");
        assertNull(omitCard.get("singleURL"));
        assertNull(omitCard.get("btns"));
    }

    @Test
    @DisplayName("验证 RawMessage 原生透传钉钉自定义报文")
    void testBuildRawPayload() {
        RawMessage raw = RawMessage.of(Map.of("msgtype", "feedCard", "feedCard", Map.of("links", List.of())));
        Map<String, Object> payload = builder.buildPayload(raw);

        assertEquals("feedCard", payload.get("msgtype"));
        assertNotNull(payload.get("feedCard"));
    }

    @Test
    @DisplayName("验证 LinkMessage 转译为钉钉原生 link 报文并携带 at 节点")
    @SuppressWarnings("unchecked")
    void testBuildLinkPayload() {
        LinkMessage link = LinkMessage.of("版本的火车向前开", "这个即将发布的新版本...", "https://www.dingtalk.com/detail", "https://img.example.com/cover.png")
                .atAll()
                .atMobiles("13800000001");

        Map<String, Object> payload = builder.buildPayload(link);

        assertEquals("link", payload.get("msgtype"));
        Map<String, Object> linkObj = (Map<String, Object>) payload.get("link");
        assertNotNull(linkObj);
        assertEquals("版本的火车向前开", linkObj.get("title"));
        assertEquals("这个即将发布的新版本...", linkObj.get("text"));
        assertEquals("https://www.dingtalk.com/detail", linkObj.get("messageUrl"));
        assertEquals("https://img.example.com/cover.png", linkObj.get("picUrl"));

        Map<String, Object> atObj = (Map<String, Object>) payload.get("at");
        assertNotNull(atObj);
        assertEquals(true, atObj.get("isAtAll"));
        assertEquals(List.of("13800000001"), atObj.get("atMobiles"));
    }

    @Test
    @DisplayName("验证 CardMessage 设置 btnOrientation 为 HORIZONTAL 时钉钉 actionCard 正确下发 1")
    @SuppressWarnings("unchecked")
    void testBuildCardPayloadWithHorizontalOrientation() {
        CardMessage card = CardMessage.of("请假审批", "员工张三申请年假 3 天")
                .btnOrientation(CardButtonOrientation.HORIZONTAL)
                .button("同意", "https://oa.example.com/agree")
                .button("拒绝", "https://oa.example.com/reject");

        Map<String, Object> payload = builder.buildPayload(card);

        assertEquals("actionCard", payload.get("msgtype"));
        Map<String, Object> actionCard = (Map<String, Object>) payload.get("actionCard");
        assertEquals("1", actionCard.get("btnOrientation"));
        List<Map<String, String>> btns = (List<Map<String, String>>) actionCard.get("btns");
        assertEquals(2, btns.size());
    }

    @Test
    @DisplayName("验证 ImageMessage 在钉钉支持 imageUrl 自适应图文，纯 Base64 抛出受控异常")
    @SuppressWarnings("unchecked")
    void testBuildImagePayload() {
        ImageMessage urlImage = ImageMessage.ofUrl("https://img.example.com/chart.png").atAll();
        Map<String, Object> payload = builder.buildPayload(urlImage);

        assertEquals("markdown", payload.get("msgtype"));
        Map<String, Object> mdNode = (Map<String, Object>) payload.get("markdown");
        assertTrue(((String) mdNode.get("text")).contains("https://img.example.com/chart.png"));
        assertTrue(((String) mdNode.get("text")).contains("@所有人"));

        ImageMessage base64Only = ImageMessage.ofBase64("aGVsbG8=", "5d41402abc4b2a76b9719d911017c592");
        NotificationException ex = assertThrows(NotificationException.class, () -> builder.buildPayload(base64Only));
        assertEquals(NotificationResultCode.NOTIFICATION_UNSUPPORTED_PLATFORM, ex.getResultCode());

        ImageMessage feishuOnly = ImageMessage.ofFeishuKey("img_v2_only_feishu");
        NotificationException feishuEx = assertThrows(NotificationException.class, () -> builder.buildPayload(feishuOnly));
        assertEquals(NotificationResultCode.NOTIFICATION_UNSUPPORTED_PLATFORM, feishuEx.getResultCode());
    }

    @Test
    @DisplayName("验证 CardMessage（降级 markdown 与 actionCard）@提醒文本幂等去重及手机号前缀边界匹配")
    @SuppressWarnings("unchecked")
    void testCardMentionIdempotencyAndPrefixBoundary() {
        CardMessage alreadyMentionedCard = (CardMessage) CardMessage.of("发布审批", "通知 @所有人 与 @138000000010 处理工单")
                .atAll()
                .atMobiles("13800000001");

        Map<String, Object> payload = builder.buildPayload(alreadyMentionedCard);
        assertEquals("markdown", payload.get("msgtype"));
        Map<String, Object> mdNode = (Map<String, Object>) payload.get("markdown");
        String text = (String) mdNode.get("text");

        assertEquals(1, text.split("@所有人", -1).length - 1);
        // 正文仅有 138000000010 前缀相似号时，仍应正确注入 @13800000001
        assertTrue(text.contains("@13800000001\n") || text.endsWith("@13800000001"));
    }
}
