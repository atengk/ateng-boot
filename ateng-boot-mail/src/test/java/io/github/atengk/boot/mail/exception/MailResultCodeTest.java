package io.github.atengk.boot.mail.exception;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 邮件状态码测试用例
 *
 * @author Ateng
 * @since 2026-10-22
 */
class MailResultCodeTest {

    @Test
    @DisplayName("测试状态码枚举定义与契约规范")
    void testResultCodeContract() {
        for (MailResultCode code : MailResultCode.values()) {
            assertNotNull(code.getCode());
            assertNotNull(code.getMsg());
            assertFalse(code.getMsg().isBlank());
        }

        assertEquals(52001, MailResultCode.MAIL_SEND_ERROR.getCode());
        assertEquals(52002, MailResultCode.MAIL_CONNECT_TIMEOUT.getCode());
        assertEquals(52003, MailResultCode.MAIL_AUTHENTICATION_ERROR.getCode());
        assertEquals(52004, MailResultCode.MAIL_RECIPIENT_EMPTY.getCode());
        assertEquals(52005, MailResultCode.MAIL_ACCOUNT_NOT_FOUND.getCode());
        assertEquals(52006, MailResultCode.MAIL_ATTACHMENT_SIZE_EXCEEDED.getCode());
        assertEquals(52007, MailResultCode.MAIL_TEMPLATE_RENDER_ERROR.getCode());
        assertEquals(52008, MailResultCode.MAIL_TOTAL_SIZE_EXCEEDED.getCode());
        assertEquals(52009, MailResultCode.MAIL_INVALID_ADDRESS.getCode());
        assertEquals(52010, MailResultCode.MAIL_RATE_LIMITED.getCode());
        assertEquals(52011, MailResultCode.MAIL_QUOTA_EXCEEDED.getCode());
        assertEquals(52012, MailResultCode.MAIL_IDEMPOTENT_REJECTED.getCode());
    }
}
