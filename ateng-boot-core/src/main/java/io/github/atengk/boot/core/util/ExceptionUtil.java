package io.github.atengk.boot.core.util;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * 异常分析与堆栈序列化工具类
 * 提供多层嵌套根本原因（Root Cause）因果回溯、安全堆栈序列化与有界长度防御截断
 *
 * @author Ateng
 * @since 2026-10-26
 */
public final class ExceptionUtil {

    private static final String TRUNCATED_MARK = "\n... [truncated]";

    private ExceptionUtil() {
    }

    /**
     * 提取嵌套异常链的最深层根因异常（Root Cause）
     * 内置循环因果链检测，杜绝自引用导致的无限递归死循环
     *
     * @param throwable 待回溯的异常对象
     * @return 根因异常对象；若入参为 null 则返回 null
     */
    public static Throwable getRootCause(Throwable throwable) {
        if (throwable == null) {
            return null;
        }

        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = throwable;
        visited.add(current);

        while (current.getCause() != null) {
            Throwable cause = current.getCause();
            if (!visited.add(cause)) {
                // 检测到循环引用因果链，立即中断并返回当前节点
                break;
            }
            current = cause;
        }
        return current;
    }

    /**
     * 获取异常的自解释错误提示信息
     * 若异常未设置 message，则安全回退返回其全限定类名，杜绝返回空文本
     *
     * @param throwable 异常对象
     * @return 异常消息描述；若入参为 null 返回空串
     */
    public static String getMessage(Throwable throwable) {
        if (throwable == null) {
            return "";
        }
        String msg = throwable.getMessage();
        return (msg != null && !msg.isBlank()) ? msg : throwable.getClass().getName();
    }

    /**
     * 将异常堆栈完整序列化为字符串
     *
     * @param throwable 异常对象
     * @return 异常堆栈文本；若入参为 null 返回空串
     */
    public static String stackTraceToString(Throwable throwable) {
        if (throwable == null) {
            return "";
        }
        StringWriter sw = new StringWriter();
        try (PrintWriter pw = new PrintWriter(sw)) {
            throwable.printStackTrace(pw);
            return sw.toString();
        }
    }

    /**
     * 判定异常及其完整因果链（含 {@code cause} 与 {@code suppressed} 异常）中是否包含指定异常类型
     * 内置循环引用检测，杜绝异常自引用导致无限遍历
     *
     * @param throwable 待检查的异常对象
     * @param causeType 目标异常类型（及其子类均匹配）
     * @return 若因果链中命中指定异常类型返回 true，否则返回 false
     */
    public static boolean isCausedBy(Throwable throwable, Class<? extends Throwable> causeType) {
        if (throwable == null || causeType == null) {
            return false;
        }
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Throwable> queue = new ArrayDeque<>();
        visited.add(throwable);
        queue.add(throwable);

        while (!queue.isEmpty()) {
            Throwable current = queue.poll();
            if (causeType.isInstance(current)) {
                return true;
            }
            Throwable cause = current.getCause();
            if (cause != null && visited.add(cause)) {
                queue.add(cause);
            }
            for (Throwable suppressed : current.getSuppressed()) {
                if (suppressed != null && visited.add(suppressed)) {
                    queue.add(suppressed);
                }
            }
        }
        return false;
    }

    /**
     * 将异常堆栈序列化为字符串并限制最大字符长度
     * 超过指定长度时自动执行优雅截断并附加截断标记，且严格保证返回长度不超过 {@code maxLen}
     *
     * @param throwable 异常对象
     * @param maxLen    最大保留字符数（小于等于 0 时返回空串）
     * @return 有界堆栈字符串
     */
    public static String stackTraceToString(Throwable throwable, int maxLen) {
        if (throwable == null || maxLen <= 0) {
            return "";
        }

        String fullTrace = stackTraceToString(throwable);
        if (fullTrace.length() <= maxLen) {
            return fullTrace;
        }
        if (maxLen <= TRUNCATED_MARK.length()) {
            return fullTrace.substring(0, maxLen);
        }

        int truncateAt = maxLen - TRUNCATED_MARK.length();
        return fullTrace.substring(0, truncateAt) + TRUNCATED_MARK;
    }
}
