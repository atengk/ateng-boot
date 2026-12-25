package io.github.atengk.boot.core.context;

import java.util.Deque;
import java.util.LinkedList;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 线程上下文栈内部共用原语
 * 统一封装惰性 ThreadLocal 栈式压栈、覆盖、只读无残留探测与快照恢复，消除 User/Tenant 双维上下文重复实现
 *
 * @author Ateng
 * @since 2026-11-12
 */
final class ContextStackSupport {

    /**
     * 单线程上下文最大允许嵌套压栈深度（防无限递归或未闭合上下文调用链引发内存泄漏/栈溢出）
     */
    static final int MAX_STACK_DEPTH = 64;

    private ContextStackSupport() {
    }

    static String peekExplicit(ThreadLocal<Deque<String>> holder) {
        Deque<String> stack = holder.get();
        if (stack == null || stack.isEmpty()) {
            holder.remove();
            return null;
        }
        return stack.peek();
    }

    /**
     * 判断当前线程是否存在显式压栈帧（即使栈顶显式为 null 也返回 true，用于区分“未绑定需回退 SPI”与“显式置空遮蔽 SPI”）
     *
     * @param holder 线程局部变量栈
     * @return 存在显式帧返回 true，空栈返回 false
     */
    static boolean hasExplicitFrame(ThreadLocal<Deque<String>> holder) {
        Deque<String> stack = holder.get();
        if (stack == null || stack.isEmpty()) {
            holder.remove();
            return false;
        }
        return true;
    }

    static void setTop(ThreadLocal<Deque<String>> holder, String value) {
        Deque<String> stack = holder.get();
        if (stack == null || stack.isEmpty()) {
            if (value != null) {
                Deque<String> newStack = new LinkedList<>();
                newStack.push(value);
                holder.set(newStack);
            } else {
                holder.remove();
            }
            return;
        }
        stack.pop();
        if (value != null || !stack.isEmpty()) {
            stack.push(value);
        } else {
            holder.remove();
        }
    }

    static <T> T pushAndRun(ThreadLocal<Deque<String>> holder, String value, Supplier<T> supplier) {
        Objects.requireNonNull(supplier, "supplier 不能为空");
        Deque<String> stack = holder.get();
        if (stack != null && stack.size() >= MAX_STACK_DEPTH) {
            throw new IllegalStateException("上下文嵌套深度超出最大限制 (" + MAX_STACK_DEPTH + ")，请排查是否存在无限递归或未闭合压栈");
        }
        Deque<String> previous = (stack == null || stack.isEmpty()) ? null : new LinkedList<>(stack);
        if (stack == null) {
            stack = new LinkedList<>();
            holder.set(stack);
        }
        stack.push(value);
        try {
            return supplier.get();
        } finally {
            // 若闭包内通过 clear()/restore()/根级 set(null) 替换或移除了 holder，则严格恢复进入前现场
            if (holder.get() == stack) {
                if (!stack.isEmpty()) {
                    stack.pop();
                }
                if (stack.isEmpty()) {
                    holder.remove();
                }
            } else {
                restoreStack(holder, previous);
            }
        }
    }

    static Deque<String> captureWithFallback(ThreadLocal<Deque<String>> holder, Supplier<String> fallbackSupplier) {
        Deque<String> stackCopy = copyStack(holder);
        if (stackCopy.isEmpty()) {
            String effective = fallbackSupplier.get();
            if (effective != null && !effective.isBlank()) {
                stackCopy.push(effective);
            }
        }
        return stackCopy;
    }

    static Deque<String> copyStack(ThreadLocal<Deque<String>> holder) {
        Deque<String> stack = holder.get();
        if (stack == null || stack.isEmpty()) {
            holder.remove();
            return new LinkedList<>();
        }
        return new LinkedList<>(stack);
    }

    static void restoreStack(ThreadLocal<Deque<String>> holder, Deque<String> snapshotStack) {
        if (snapshotStack == null || snapshotStack.isEmpty()) {
            holder.remove();
        } else {
            holder.set(new LinkedList<>(snapshotStack));
        }
    }

    static boolean hasNonNullValue(ThreadLocal<?> holder) {
        Object value = holder.get();
        if (value == null) {
            holder.remove();
            return false;
        }
        return true;
    }
}
