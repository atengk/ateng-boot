package io.github.atengk.boot.core.exception;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.code.IResultCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 业务异常核心体系测试
 *
 * @author Ateng
 * @since 2026-10-15
 */
@DisplayName("业务异常核心体系测试")
class BusinessExceptionTest {

    @Test
    @DisplayName("通过 IResultCode 构造业务异常")
    void shouldConstructWithResultCode() {
        BusinessException exception = new BusinessException(CommonResultCode.BAD_REQUEST);

        assertEquals(400, exception.getCode());
        assertEquals("参数校验失败", exception.getMsg());
        assertEquals("参数校验失败", exception.getMessage());
        assertEquals(CommonResultCode.BAD_REQUEST, exception.getResultCode());
    }

    @Test
    @DisplayName("通过自定义错误码和文案构造业务异常")
    void shouldConstructWithCustomCodeAndMsg() {
        BusinessException exception = new BusinessException(10001, "账户余额不足");

        assertEquals(10001, exception.getCode());
        assertEquals("账户余额不足", exception.getMsg());
        assertEquals("账户余额不足", exception.getMessage());
        assertNull(exception.getResultCode());
    }

    @Test
    @DisplayName("通过纯文本消息构造默认 500 异常")
    void shouldConstructWithDefault500Code() {
        BusinessException exception = new BusinessException("系统处理异常");

        assertEquals(500, exception.getCode());
        assertEquals("系统处理异常", exception.getMsg());
        assertEquals(CommonResultCode.INTERNAL_SERVER_ERROR, exception.getResultCode());
    }

    @Test
    @DisplayName("携带根因异常 Cause 链并验证默认保留调用栈")
    void shouldPreserveCauseAndRetainStackTrace() {
        IllegalArgumentException cause = new IllegalArgumentException("参数格式非法");
        BusinessException exception = new BusinessException(CommonResultCode.BAD_REQUEST, cause);

        assertEquals(cause, exception.getCause());
        assertEquals(400, exception.getCode());
        assertEquals("参数校验失败", exception.getMsg());
        assertTrue(exception.getStackTrace().length > 0, "携带 cause 时默认应保留堆栈以保障排障");
    }

    @Test
    @DisplayName("纯文本消息携带根因异常并默认保留调用栈")
    void shouldPreserveCauseWithTextMessage() {
        IllegalStateException cause = new IllegalStateException("连接池耗尽");
        BusinessException exception = new BusinessException("系统服务调用异常", cause);

        assertEquals(cause, exception.getCause());
        assertEquals(500, exception.getCode());
        assertEquals("系统服务调用异常", exception.getMsg());
        assertEquals(CommonResultCode.INTERNAL_SERVER_ERROR, exception.getResultCode());
        assertTrue(exception.getStackTrace().length > 0, "携带 cause 时默认应保留堆栈以保障排障");
    }

    @Test
    @DisplayName("验证显式指定 writableStackTrace 开关行为")
    void shouldRespectExplicitWritableStackTrace() {
        BusinessException noStack = new BusinessException(1001, "无堆栈异常", null, false);
        assertEquals(0, noStack.getStackTrace().length);
        assertSame(noStack, noStack.fillInStackTrace());

        BusinessException withStack = new BusinessException(1002, "显式保留堆栈异常", null, true);
        assertTrue(withStack.getStackTrace().length > 0);

        IllegalArgumentException cause = new IllegalArgumentException("底层原因");
        BusinessException forceNoStack = new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, "强制抑制", cause, false);
        assertEquals(cause, forceNoStack.getCause());
        assertEquals(0, forceNoStack.getStackTrace().length);
    }

    @Test
    @DisplayName("验证无根因时 fillInStackTrace 被优化抑制以提升性能")
    void shouldOptimizeFillInStackTrace() {
        BusinessException exception = new BusinessException("无需堆栈追踪的业务中断");

        // 验证调用 fillInStackTrace 返回当前对象本身且不产生额外损耗
        assertSame(exception, exception.fillInStackTrace());
        assertEquals(0, exception.getStackTrace().length);
    }

    @Test
    @DisplayName("验证 fillInStackTrace 不声明 synchronized 以避免虚拟线程 Carrier Pinning")
    void shouldNotSynchronizeFillInStackTrace() throws NoSuchMethodException {
        int modifiers = BusinessException.class.getDeclaredMethod("fillInStackTrace").getModifiers();
        assertFalse(Modifier.isSynchronized(modifiers), "fillInStackTrace 不应保留 synchronized 修饰符");
    }

    @Test
    @DisplayName("默认构造 traceId 为 null，支持 withTraceId 链式原地绑定与空白归一化")
    void shouldSupportOptionalTraceIdAndWithTraceId() {
        BusinessException defaultEx = new BusinessException(CommonResultCode.BAD_REQUEST);
        assertNull(defaultEx.getTraceId());

        BusinessException chained = defaultEx.withTraceId("  remote-trace-001  ");
        assertSame(defaultEx, chained);
        assertEquals("remote-trace-001", defaultEx.getTraceId());

        defaultEx.withTraceId("   ");
        assertNull(defaultEx.getTraceId());

        defaultEx.withTraceId(null);
        assertNull(defaultEx.getTraceId());
    }

    @Test
    @DisplayName("支持 Java 序列化与反序列化保持 traceId 与原有字段完整")
    void shouldPreserveTraceIdAcrossJavaSerialization() throws Exception {
        BusinessException original = new BusinessException(4001, "下游RPC调用失败")
                .withTraceId("rpc-trace-9988");

        byte[] bytes;
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(original);
            bytes = baos.toByteArray();
        }

        BusinessException restored;
        try (ByteArrayInputStream bais = new ByteArrayInputStream(bytes);
             ObjectInputStream ois = new ObjectInputStream(bais)) {
            restored = (BusinessException) ois.readObject();
        }

        assertEquals(4001, restored.getCode());
        assertEquals("下游RPC调用失败", restored.getMsg());
        assertEquals("rpc-trace-9988", restored.getTraceId());
        assertTrue(restored.isCustomMessage());
        assertNull(restored.getMessageKey());
        assertNull(restored.getArgs());
    }

    @Test
    @DisplayName("IResultCode 默认 getMessageKey 返回 error.<code> 并支持枚举或实现类自定义覆写")
    void shouldSupportDefaultAndOverriddenResultCodeMessageKey() {
        assertEquals("error.400", CommonResultCode.BAD_REQUEST.getMessageKey());
        assertEquals("error.500", CommonResultCode.INTERNAL_SERVER_ERROR.getMessageKey());

        IResultCode nullCode = new IResultCode() {
            @Override
            public Integer getCode() {
                return null;
            }

            @Override
            public String getMsg() {
                return "空码";
            }
        };
        assertNull(nullCode.getMessageKey());

        IResultCode customKeyCode = new IResultCode() {
            @Override
            public Integer getCode() {
                return 40101;
            }

            @Override
            public String getMsg() {
                return "自定义键";
            }

            @Override
            public String getMessageKey() {
                return "auth.token.expired";
            }
        };
        assertEquals("auth.token.expired", customKeyCode.getMessageKey());
    }

    @Test
    @DisplayName("精确判定 customMessage 标志位以区分状态码默认文案与显式自定义文案")
    void shouldAccuratelyDistinguishCustomMessageFlag() {
        BusinessException fromCode = new BusinessException(CommonResultCode.BAD_REQUEST);
        assertFalse(fromCode.isCustomMessage());
        assertEquals("error.400", fromCode.getMessageKey());
        assertNull(fromCode.getArgs());

        BusinessException fromCodeWithCause = new BusinessException(CommonResultCode.FORBIDDEN, new RuntimeException("denied"));
        assertFalse(fromCodeWithCause.isCustomMessage());
        assertEquals("error.403", fromCodeWithCause.getMessageKey());

        BusinessException fromCodeWithNullMsg = new BusinessException(CommonResultCode.NOT_FOUND, (String) null);
        assertFalse(fromCodeWithNullMsg.isCustomMessage());
        assertEquals("error.404", fromCodeWithNullMsg.getMessageKey());

        BusinessException fromCodeWithCustomMsg = new BusinessException(CommonResultCode.BAD_REQUEST, "用户名格式非法");
        assertTrue(fromCodeWithCustomMsg.isCustomMessage());
        assertNull(fromCodeWithCustomMsg.getMessageKey());

        BusinessException fromRawCodeAndMsg = new BusinessException(10002, "库存扣减失败");
        assertTrue(fromRawCodeAndMsg.isCustomMessage());
        assertNull(fromRawCodeAndMsg.getMessageKey());

        BusinessException fromPlainMsg = new BusinessException("业务处理失败");
        assertTrue(fromPlainMsg.isCustomMessage());
        assertNull(fromPlainMsg.getMessageKey());
    }

    @Test
    @DisplayName("支持 withMessageKey / withArgs / 全量构造与 args 防御性拷贝及序列化保持")
    void shouldSupportMessageKeyAndDefensiveCopyAndSerialization() throws Exception {
        Object[] inputArgs = new Object[]{"ORDER-1001", 3};
        BusinessException exception = new BusinessException(CommonResultCode.CONFLICT, "订单冲突")
                .withMessageKey("  order.stock.conflict  ", inputArgs);

        // 写时防御性拷贝：篡改入参数组不影响异常内部参数
        inputArgs[0] = "MUTATED-ORDER";
        assertEquals("order.stock.conflict", exception.getMessageKey());
        assertArrayEquals(new Object[]{"ORDER-1001", 3}, exception.getArgs());

        // 读时防御性拷贝：篡改 getArgs() 返回值不影响内部参数
        Object[] leakedArgs = exception.getArgs();
        leakedArgs[1] = 999;
        assertArrayEquals(new Object[]{"ORDER-1001", 3}, exception.getArgs());

        // withArgs 仅更新参数且保留既有 messageKey
        Object[] replacedArgs = new Object[]{"ORDER-2002"};
        exception.withArgs(replacedArgs);
        replacedArgs[0] = "MUTATED-2002";
        assertEquals("order.stock.conflict", exception.getMessageKey());
        assertArrayEquals(new Object[]{"ORDER-2002"}, exception.getArgs());

        // 全量构造支持
        BusinessException fullConstructed = new BusinessException(
                CommonResultCode.TOO_MANY_REQUESTS, null, null, false, "  rate.limit.hit  ", 60);
        assertFalse(fullConstructed.isCustomMessage());
        assertEquals("rate.limit.hit", fullConstructed.getMessageKey());
        assertArrayEquals(new Object[]{60}, fullConstructed.getArgs());

        // 空白 messageKey 归一化为 null，空参数归一化为 null
        BusinessException cleared = new BusinessException(CommonResultCode.BAD_REQUEST)
                .withMessageKey("   ");
        assertNull(cleared.getMessageKey());
        assertNull(cleared.getArgs());

        // Java 序列化与反序列化完整保留 messageKey、args 与 customMessage
        byte[] bytes;
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(exception);
            bytes = baos.toByteArray();
        }

        BusinessException restored;
        try (ByteArrayInputStream bais = new ByteArrayInputStream(bytes);
             ObjectInputStream ois = new ObjectInputStream(bais)) {
            restored = (BusinessException) ois.readObject();
        }

        assertEquals("order.stock.conflict", restored.getMessageKey());
        assertArrayEquals(new Object[]{"ORDER-2002"}, restored.getArgs());
        assertTrue(restored.isCustomMessage());
    }
}
