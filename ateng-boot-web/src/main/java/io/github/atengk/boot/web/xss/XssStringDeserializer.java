package io.github.atengk.boot.web.xss;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.BeanProperty;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.deser.ContextualDeserializer;
import com.fasterxml.jackson.databind.deser.std.StdScalarDeserializer;
import com.fasterxml.jackson.databind.deser.std.StringDeserializer;
import com.fasterxml.jackson.databind.introspect.AnnotatedMember;
import io.github.atengk.boot.web.util.ServletUtil;
import io.github.atengk.boot.web.xss.annotation.XssIgnore;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.annotation.AnnotatedElementUtils;

import java.io.IOException;
import java.lang.reflect.AnnotatedElement;

/**
 * Jackson JSON 字符串反序列化 XSS 安全清洗器
 * <p>
 * 继承 {@link StdScalarDeserializer} 并委托 Jackson 原生 {@link StringDeserializer} 解析标量 Token，
 * 避免对象/数组 Token 被静默吞咽为 {@code null}；支持基于 {@link XssIgnore} 注解在字段、方法、
 * Java Record 构造参数、类及组合元注解维度豁免放行。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-27
 */
public class XssStringDeserializer extends StdScalarDeserializer<String> implements ContextualDeserializer {

    private final XssCleaner cleaner;
    private final boolean ignore;

    public XssStringDeserializer(XssCleaner cleaner) {
        this(cleaner, false);
    }

    public XssStringDeserializer(XssCleaner cleaner, boolean ignore) {
        super(String.class);
        this.cleaner = cleaner != null ? cleaner : new XssCleaner();
        this.ignore = ignore;
    }

    @Override
    public JsonDeserializer<?> createContextual(DeserializationContext ctxt, BeanProperty property) {
        boolean shouldIgnore = isAnnotatedWithXssIgnore(property);
        if (shouldIgnore != this.ignore) {
            return new XssStringDeserializer(this.cleaner, shouldIgnore);
        }
        return this;
    }

    private static boolean isAnnotatedWithXssIgnore(BeanProperty property) {
        if (property == null) {
            return false;
        }
        // 1. 字段、getter/setter 或 Record 构造参数上的直接 @XssIgnore
        if (property.getAnnotation(XssIgnore.class) != null
                || property.getContextAnnotation(XssIgnore.class) != null) {
            return true;
        }
        AnnotatedMember member = property.getMember();
        if (member == null) {
            return false;
        }
        // 2. 成员底层 AnnotatedElement（含元注解组合、Record 组件/构造参数）
        AnnotatedElement element = member.getAnnotated();
        if (element != null && AnnotatedElementUtils.hasAnnotation(element, XssIgnore.class)) {
            return true;
        }
        // 3. 声明类及其父类/接口/元注解上的 @XssIgnore
        Class<?> declaringClass = member.getDeclaringClass();
        if (declaringClass != null) {
            if (AnnotatedElementUtils.hasAnnotation(declaringClass, XssIgnore.class)) {
                return true;
            }
            // 4. Java Record 兜底：检查对应字段或 RecordComponent 上的 @XssIgnore
            if (declaringClass.isRecord()) {
                try {
                    var field = declaringClass.getDeclaredField(property.getName());
                    if (AnnotatedElementUtils.hasAnnotation(field, XssIgnore.class)) {
                        return true;
                    }
                } catch (NoSuchFieldException ignored) {
                    // 忽略重命名 JSON 属性
                }
            }
        }
        return false;
    }

    @Override
    public String deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
        if (p.hasToken(JsonToken.VALUE_NULL)) {
            return null;
        }
        String value = StringDeserializer.instance.deserialize(p, ctxt);
        if (value == null) {
            return null;
        }
        // 若当前字段/类标注了 @XssIgnore，或者当前 HTTP 请求命中了 excludeUrls / Controller 级 @XssIgnore 豁免，跳过清洗
        if (ignore || isRequestExcluded()) {
            return value;
        }
        return cleaner != null ? cleaner.clean(value) : value;
    }

    private boolean isRequestExcluded() {
        try {
            HttpServletRequest request = ServletUtil.getRequest();
            if (request != null) {
                Object skipAttr = request.getAttribute(XssFilter.XSS_SKIP_ATTRIBUTE);
                return Boolean.TRUE.equals(skipAttr);
            }
        } catch (Exception ignored) {
            // 非 Web 上下文或异常时忽略
        }
        return false;
    }

    public XssCleaner getCleaner() {
        return cleaner;
    }

    public boolean isIgnore() {
        return ignore;
    }
}
