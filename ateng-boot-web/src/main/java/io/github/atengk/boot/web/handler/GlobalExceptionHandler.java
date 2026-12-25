package io.github.atengk.boot.web.handler;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.code.IResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.trace.TraceFilter;
import io.github.atengk.boot.web.util.ServletUtil;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.StringUtils;
import org.springframework.validation.BindException;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.util.DisconnectedClientHelper;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 全局统一异常安全拦截处理器
 * <p>
 * 捕获控制器抛出的各类已知业务异常、Web 容器与传输层精细化异常以及未知系统异常，将其统一转译为标准 Result 结构：
 * 1. 挂载 {@link GlobalExceptionCustomizer}（含请求感知重载）与 {@link ErrorMessageResolver} SPI；
 * 2. 严守致命错误红线：对不可恢复 JVM 致命 Error（{@link VirtualMachineError} / {@link LinkageError}）绝不吞噬，记录后原样重抛；
 * 3. 全链路识别客户端断连（{@link DisconnectedClientHelper}）降噪处理，防止 Broken Pipe 刷爆 ERROR 告警；
 * 4. 所有日志输出统一执行防 CRLF 清洗，支持可选物理 HTTP 状态码（{@code exception.use-http-status}）与字段级校验明细（{@code exception.include-validation-details}）。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-15
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 请求属性标记：标识本次请求已由全局异常处理器产生语义化错误响应
     */
    public static final String ERROR_RESPONSE_ATTRIBUTE = GlobalExceptionHandler.class.getName() + ".ERROR_RESPONSE";

    private static final int MAX_CAUSE_CHAIN_DEPTH = 32;
    private static final int MAX_ROOT_CAUSE_LOG_LENGTH = 256;
    private static final String I18N_PREFIX = "i18n:";

    private static final String KEY_PARAM_NOT_READABLE = "error.web.param.not_readable";
    private static final String MSG_PARAM_NOT_READABLE = "请求参数反序列化失败，请检查 JSON 格式";
    private static final String KEY_CLIENT_PARAM_INVALID = "error.web.param.invalid";
    private static final String MSG_CLIENT_PARAM_INVALID = "请求参数非法或缺失";
    private static final String KEY_MISSING_PART = "error.web.param.missing_part";
    private static final String MSG_MISSING_PART_PREFIX = "缺少必要的文件或表单分片: ";
    private static final String KEY_METHOD_NOT_ALLOWED = "error.web.method.not_allowed";
    private static final String MSG_METHOD_NOT_ALLOWED_PREFIX = "请求方法不支持: ";
    private static final String KEY_ASYNC_TIMEOUT = "error.web.async.timeout";
    private static final String MSG_ASYNC_TIMEOUT = "异步请求处理超时";

    private static final String KEY_MULTIPART_INVALID = "error.web.multipart.invalid";
    private static final String MSG_MULTIPART_INVALID = "文件上传请求格式不合法或内容解析失败";
    private static final String KEY_MULTIPART_CLIENT_ABORT = "error.web.multipart.client_abort";
    private static final String MSG_MULTIPART_CLIENT_ABORT = "文件上传传输中断，请检查网络后重试";
    private static final String KEY_MULTIPART_FILE_COUNT_EXCEEDED = "error.web.multipart.file_count_exceeded";
    private static final String MSG_MULTIPART_FILE_COUNT_EXCEEDED = "上传文件或表单分片数量超出限制";

    private static final Set<String> CLIENT_DISCONNECT_TYPE_NAMES = Set.of(
            "AbortedException",
            "ClientAbortException",
            "EOFException",
            "EofException",
            "AsyncRequestNotUsableException"
    );

    private static final List<String> CLIENT_DISCONNECT_MESSAGE_KEYWORDS = List.of(
            "broken pipe",
            "connection reset",
            "connection was aborted",
            "connection abort",
            "closed by the remote host",
            "an established connection was aborted",
            "unexpected eof",
            "client abort",
            "远程主机强迫关闭了一个现有的连接"
    );

    private static final Set<String> CLIENT_MALFORMED_TYPE_NAMES = Set.of(
            "MalformedStreamException",
            "InvalidContentTypeException",
            "IllegalBoundaryException",
            "InvalidFileNameException",
            "ParseException"
    );

    private static final List<String> SERVER_MULTIPART_CONFIG_KEYWORDS = List.of(
            "no multipart config",
            "no multi-part configuration"
    );

    private static final List<String> SERVER_STORAGE_IO_KEYWORDS = List.of(
            "temporary upload location",
            "create the upload location",
            "no space left on device",
            "not enough space on the disk",
            "disk quota exceeded"
    );

    private final List<GlobalExceptionCustomizer> customizers;
    private final ErrorMessageResolver errorMessageResolver;
    private final WebProperties.ExceptionProperties exceptionProperties;

    public GlobalExceptionHandler() {
        this(Collections.emptyList(), null, null);
    }

    public GlobalExceptionHandler(ErrorMessageResolver errorMessageResolver) {
        this(Collections.emptyList(), errorMessageResolver, null);
    }

    public GlobalExceptionHandler(List<GlobalExceptionCustomizer> customizers) {
        this(customizers, null, null);
    }

    public GlobalExceptionHandler(List<GlobalExceptionCustomizer> customizers,
                                  ErrorMessageResolver errorMessageResolver) {
        this(customizers, errorMessageResolver, null);
    }

    public GlobalExceptionHandler(List<GlobalExceptionCustomizer> customizers,
                                  ErrorMessageResolver errorMessageResolver,
                                  WebProperties.ExceptionProperties exceptionProperties) {
        if (customizers != null) {
            this.customizers = customizers.stream()
                    .sorted(AnnotationAwareOrderComparator.INSTANCE)
                    .toList();
        } else {
            this.customizers = Collections.emptyList();
        }
        this.errorMessageResolver = errorMessageResolver;
        this.exceptionProperties = exceptionProperties != null
                ? exceptionProperties
                : new WebProperties.ExceptionProperties();
    }

    private Result<?> tryCustomize(Throwable throwable) {
        HttpServletRequest request = ServletUtil.getRequest();
        HttpServletResponse response = ServletUtil.getResponse();
        if (request != null) {
            request.setAttribute(ERROR_RESPONSE_ATTRIBUTE, Boolean.TRUE);
        }
        if (customizers != null && !customizers.isEmpty()) {
            for (GlobalExceptionCustomizer customizer : customizers) {
                try {
                    Result<?> result = customizer.customize(throwable, request, response);
                    if (result != null) {
                        return result;
                    }
                } catch (Exception ex) {
                    log.warn("GlobalExceptionCustomizer [{}] 执行异常", customizer.getClass().getName(), ex);
                }
            }
        }
        return null;
    }

    /**
     * 拦截受控业务中断异常 BusinessException
     *
     * @param e 业务异常
     * @return 业务错误响应结果
     */
    @ExceptionHandler(BusinessException.class)
    public Result<?> handleBusinessException(BusinessException e) {
        String mdcTraceId = MDC.get(TraceFilter.MDC_TRACE_ID_KEY);
        String effectiveTraceId = StringUtils.hasText(mdcTraceId) ? mdcTraceId : e.getTraceId();
        Result<?> customized = tryCustomize(e);
        if (customized != null) {
            return finalizeErrorResult(applyFallbackTraceId(customized, mdcTraceId, e.getTraceId()));
        }
        if (e.getCause() != null) {
            log.error("[TraceId: {}] 业务因果异常中断: code={}, msg={}, cause: ",
                    sanitizeLogMessage(effectiveTraceId), e.getCode(), sanitizeLogMessage(e.getMsg()), e);
        } else {
            log.info("业务逻辑中断: code={}, msg={}", e.getCode(), sanitizeLogMessage(e.getMsg()));
        }
        String resolvedMsg = resolveBusinessExceptionMessage(e);
        return finalizeErrorResult(applyFallbackTraceId(Result.fail(e.getCode(), resolvedMsg), mdcTraceId, e.getTraceId()));
    }

    private Result<?> finalizeErrorResult(Result<?> result) {
        if (result == null) {
            return null;
        }
        HttpServletRequest request = ServletUtil.getRequest();
        HttpServletResponse response = ServletUtil.getResponse();
        applyOptionalHttpStatus(result, response);
        String traceHeader = TraceFilter.resolveHeaderName(request);
        String traceId = TraceFilter.resolveTraceId(request);
        try {
            if (ServletUtil.writeDirectJsonIfNonJsonNegotiation(result, traceHeader, traceId)) {
                return null;
            }
        } catch (IOException ex) {
            log.error("写入非 JSON 协商异常响应失败", ex);
        }
        return result;
    }

    private void applyOptionalHttpStatus(Result<?> result, HttpServletResponse response) {
        if (!exceptionProperties.isUseHttpStatus() || response == null || response.isCommitted()) {
            return;
        }
        // 若上游已显式设定 >= 400 物理状态码（如 403/429），保留上游状态码
        if (response.getStatus() >= 400) {
            return;
        }
        int mappedStatus = mapBusinessCodeToHttpStatus(result.getCode());
        if (mappedStatus >= 400) {
            response.setStatus(mappedStatus);
        }
    }

    private static int mapBusinessCodeToHttpStatus(Integer code) {
        if (code == null) {
            return HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
        }
        if (code == CommonResultCode.REPEAT_SUBMIT.getCode()) {
            return HttpServletResponse.SC_CONFLICT;
        }
        return switch (code) {
            case 400, 401, 403, 404, 405, 406, 408, 409, 412, 413, 415, 422, 423, 429,
                 500, 501, 502, 503, 504 -> code;
            default -> code >= 500 ? HttpServletResponse.SC_INTERNAL_SERVER_ERROR : HttpServletResponse.SC_BAD_REQUEST;
        };
    }

    private Result<?> applyFallbackTraceId(Result<?> result, String mdcTraceId, String exceptionTraceId) {
        if (!StringUtils.hasText(mdcTraceId)
                && !StringUtils.hasText(result.getTraceId())
                && StringUtils.hasText(exceptionTraceId)) {
            result.traceId(exceptionTraceId);
        }
        return result;
    }

    /**
     * 拦截 Controller 实体参数校验异常 MethodArgumentNotValidException
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public Result<?> handleMethodArgumentNotValidException(MethodArgumentNotValidException e) {
        Result<?> customized = tryCustomize(e);
        if (customized != null) {
            return finalizeErrorResult(customized);
        }
        String errorMsg = extractBindingErrorMessage(e.getBindingResult());
        log.warn("参数校验未通过: {}", sanitizeLogMessage(errorMsg));
        return finalizeErrorResult(buildValidationFailureResult(errorMsg, extractBindingFieldErrors(e.getBindingResult())));
    }

    /**
     * 拦截方法参数校验异常 HandlerMethodValidationException (Spring 6.1+)
     */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public Result<?> handleHandlerMethodValidationException(HandlerMethodValidationException e) {
        Result<?> customized = tryCustomize(e);
        if (customized != null) {
            return finalizeErrorResult(customized);
        }
        String errorMsg = e.getAllErrors().stream()
                .findFirst()
                .map(this::resolveResolvableErrorMessage)
                .orElseGet(() -> resolveResultCodeMessage(CommonResultCode.BAD_REQUEST));
        log.warn("方法参数校验未通过: {}", sanitizeLogMessage(errorMsg));
        List<FieldValidationError> details = null;
        if (exceptionProperties.isIncludeValidationDetails()) {
            List<FieldValidationError> list = new ArrayList<>();
            e.getAllValidationResults().forEach(pr -> {
                String paramName = pr.getMethodParameter().getParameterName();
                String fallbackName = paramName != null ? paramName : ("arg" + pr.getMethodParameter().getParameterIndex());
                pr.getResolvableErrors().forEach(err -> {
                    String field = (err instanceof FieldError fe) ? fe.getField() : fallbackName;
                    list.add(new FieldValidationError(field, resolveResolvableErrorMessage(err)));
                });
            });
            details = Collections.unmodifiableList(list);
        }
        return finalizeErrorResult(buildValidationFailureResult(errorMsg, details));
    }

    /**
     * 拦截表单绑定校验异常 BindException
     */
    @ExceptionHandler(BindException.class)
    public Result<?> handleBindException(BindException e) {
        Result<?> customized = tryCustomize(e);
        if (customized != null) {
            return finalizeErrorResult(customized);
        }
        String errorMsg = extractBindingErrorMessage(e.getBindingResult());
        log.warn("表单参数绑定未通过: {}", sanitizeLogMessage(errorMsg));
        return finalizeErrorResult(buildValidationFailureResult(errorMsg, extractBindingFieldErrors(e.getBindingResult())));
    }

    /**
     * 拦截单个方法参数约束异常 ConstraintViolationException（按属性路径排序确保错误提示确定性）
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public Result<?> handleConstraintViolationException(ConstraintViolationException e) {
        Result<?> customized = tryCustomize(e);
        if (customized != null) {
            return finalizeErrorResult(customized);
        }
        List<ConstraintViolation<?>> sortedViolations = e.getConstraintViolations().stream()
                .sorted(Comparator.comparing(
                        v -> v.getPropertyPath() != null ? v.getPropertyPath().toString() : "",
                        Comparator.naturalOrder()))
                .toList();
        String errorMsg = sortedViolations.stream()
                .findFirst()
                .map(this::resolveConstraintViolationMessage)
                .orElseGet(() -> resolveResultCodeMessage(CommonResultCode.BAD_REQUEST));
        log.warn("方法级约束校验未通过: {}", sanitizeLogMessage(errorMsg));
        List<FieldValidationError> details = null;
        if (exceptionProperties.isIncludeValidationDetails()) {
            details = sortedViolations.stream()
                    .map(v -> new FieldValidationError(
                            v.getPropertyPath() != null ? v.getPropertyPath().toString() : "",
                            resolveConstraintViolationMessage(v)))
                    .toList();
        }
        return finalizeErrorResult(buildValidationFailureResult(errorMsg, details));
    }

    private Result<?> buildValidationFailureResult(String errorMsg, List<FieldValidationError> details) {
        if (exceptionProperties.isIncludeValidationDetails() && details != null && !details.isEmpty()) {
            return new Result<>(CommonResultCode.BAD_REQUEST.getCode(), errorMsg, details);
        }
        return Result.fail(CommonResultCode.BAD_REQUEST.getCode(), errorMsg);
    }

    private List<FieldValidationError> extractBindingFieldErrors(BindingResult bindingResult) {
        if (!exceptionProperties.isIncludeValidationDetails() || bindingResult == null) {
            return null;
        }
        List<FieldValidationError> list = new ArrayList<>();
        for (ObjectError error : bindingResult.getAllErrors()) {
            String field = (error instanceof FieldError fe) ? fe.getField() : error.getObjectName();
            list.add(new FieldValidationError(field, resolveResolvableErrorMessage(error)));
        }
        return Collections.unmodifiableList(list);
    }

    /**
     * 拦截请求体 JSON 反序列化解析异常 HttpMessageNotReadableException
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public Result<?> handleHttpMessageNotReadableException(HttpMessageNotReadableException e) {
        Result<?> customized = tryCustomize(e);
        if (customized != null) {
            return finalizeErrorResult(customized);
        }
        log.warn("请求体反序列化失败: {}", sanitizeLogMessage(e.getMessage()));
        return finalizeErrorResult(Result.fail(
                CommonResultCode.BAD_REQUEST.getCode(),
                resolveMessage(KEY_PARAM_NOT_READABLE, null, MSG_PARAM_NOT_READABLE)
        ));
    }

    /**
     * 拦截客户端入参缺失或类型转换异常（涵盖类型不匹配及全部 ServletRequestBindingException 家族：缺失参数/请求头/Cookie/路径变量）
     */
    @ExceptionHandler({
            MethodArgumentTypeMismatchException.class,
            ServletRequestBindingException.class
    })
    public Result<?> handleClientParamMismatchException(Exception e) {
        Result<?> customized = tryCustomize(e);
        if (customized != null) {
            return finalizeErrorResult(customized);
        }
        log.warn("客户端请求参数非法或缺失: {}", sanitizeLogMessage(e.getMessage()));
        return finalizeErrorResult(Result.fail(
                CommonResultCode.BAD_REQUEST.getCode(),
                resolveMessage(KEY_CLIENT_PARAM_INVALID, null, MSG_CLIENT_PARAM_INVALID)
        ));
    }

    /**
     * 拦截缺少必要文件或表单分片异常 MissingServletRequestPartException
     */
    @ExceptionHandler(MissingServletRequestPartException.class)
    public Result<?> handleMissingServletRequestPartException(MissingServletRequestPartException e) {
        Result<?> customized = tryCustomize(e);
        if (customized != null) {
            return finalizeErrorResult(customized);
        }
        log.warn("缺少必要文件或表单分片: partName={}", sanitizeLogMessage(e.getRequestPartName()));
        return finalizeErrorResult(Result.fail(
                CommonResultCode.BAD_REQUEST.getCode(),
                resolveMessage(KEY_MISSING_PART, new Object[]{e.getRequestPartName()}, MSG_MISSING_PART_PREFIX + e.getRequestPartName())
        ));
    }

    /**
     * 拦截不支持的 HTTP 请求方法异常 HttpRequestMethodNotSupportedException
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public Result<?> handleHttpRequestMethodNotSupportedException(HttpRequestMethodNotSupportedException e) {
        Result<?> customized = tryCustomize(e);
        if (customized != null) {
            return finalizeErrorResult(customized);
        }
        log.warn("HTTP 请求方法不支持: {}", sanitizeLogMessage(e.getMethod()));
        return finalizeErrorResult(Result.fail(
                CommonResultCode.METHOD_NOT_ALLOWED.getCode(),
                resolveMessage(KEY_METHOD_NOT_ALLOWED, new Object[]{e.getMethod()}, MSG_METHOD_NOT_ALLOWED_PREFIX + e.getMethod())
        ));
    }

    /**
     * 拦截不接受的媒体类型异常 HttpMediaTypeNotAcceptableException
     */
    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public Result<?> handleHttpMediaTypeNotAcceptableException(HttpMediaTypeNotAcceptableException e, HttpServletResponse response) {
        Result<?> customized = tryCustomize(e);
        Result<?> result = (customized != null) ? customized
                : Result.fail(CommonResultCode.NOT_ACCEPTABLE.getCode(), resolveResultCodeMessage(CommonResultCode.NOT_ACCEPTABLE));
        log.warn("不接受的媒体类型: {}", sanitizeLogMessage(e.getMessage()));
        if (response != null) {
            if (response.isCommitted()) {
                return null;
            }
            applyOptionalHttpStatus(result, response);
            HttpServletRequest request = ServletUtil.getRequest();
            try {
                ServletUtil.writeDirectJson(
                        request,
                        response,
                        result,
                        TraceFilter.resolveHeaderName(request),
                        TraceFilter.resolveTraceId(request)
                );
                return null;
            } catch (IOException ex) {
                log.error("写入 406 JSON 响应失败", ex);
            }
        }
        return result;
    }

    /**
     * 拦截上传文件大小超出限制异常 MaxUploadSizeExceededException
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public Result<?> handleMaxUploadSizeExceededException(MaxUploadSizeExceededException e) {
        Result<?> customized = tryCustomize(e);
        if (customized != null) {
            return finalizeErrorResult(customized);
        }
        log.warn("上传文件大小超出限制: maxUploadSize={}", e.getMaxUploadSize());
        return finalizeErrorResult(Result.fail(
                CommonResultCode.PAYLOAD_TOO_LARGE.getCode(),
                resolveResultCodeMessage(CommonResultCode.PAYLOAD_TOO_LARGE)
        ));
    }

    /**
     * 拦截非体积超限的 Multipart 请求解析与上传异常 MultipartException
     */
    @ExceptionHandler(MultipartException.class)
    public Result<?> handleMultipartException(MultipartException e) {
        Result<?> customized = tryCustomize(e);
        if (customized != null) {
            return finalizeErrorResult(customized);
        }

        CauseChain causeChain = collectCauseChain(e);
        MultipartFailureKind failureKind = classifyMultipartFailure(e, causeChain);
        Result<?> result = switch (failureKind) {
            case SERVER_FAILURE -> {
                String traceId = MDC.get(TraceFilter.MDC_TRACE_ID_KEY);
                log.error("[TraceId: {}] 文件上传服务端异常: ", sanitizeLogMessage(traceId), e);
                yield Result.fail(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(), resolveResultCodeMessage(CommonResultCode.INTERNAL_SERVER_ERROR));
            }
            case CLIENT_DISCONNECTED -> {
                log.warn("文件上传连接中断: rootCause={}", resolveRootCauseSummary(causeChain.causes()));
                yield Result.fail(CommonResultCode.BAD_REQUEST.getCode(),
                        resolveMessage(KEY_MULTIPART_CLIENT_ABORT, null, MSG_MULTIPART_CLIENT_ABORT));
            }
            case FILE_COUNT_EXCEEDED -> {
                log.warn("上传文件或表单分片数量超出限制: rootCause={}", resolveRootCauseSummary(causeChain.causes()));
                yield Result.fail(CommonResultCode.BAD_REQUEST.getCode(),
                        resolveMessage(KEY_MULTIPART_FILE_COUNT_EXCEEDED, null, MSG_MULTIPART_FILE_COUNT_EXCEEDED));
            }
            case INVALID_FORMAT -> {
                log.warn("文件上传请求解析失败: rootCause={}", resolveRootCauseSummary(causeChain.causes()));
                yield Result.fail(CommonResultCode.BAD_REQUEST.getCode(),
                        resolveMessage(KEY_MULTIPART_INVALID, null, MSG_MULTIPART_INVALID));
            }
        };
        return finalizeErrorResult(result);
    }

    /**
     * 拦截不支持的媒体类型异常 HttpMediaTypeNotSupportedException
     */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public Result<?> handleHttpMediaTypeNotSupportedException(HttpMediaTypeNotSupportedException e) {
        Result<?> customized = tryCustomize(e);
        if (customized != null) {
            return finalizeErrorResult(customized);
        }
        log.warn("不支持的媒体类型: contentType={}", sanitizeLogMessage(String.valueOf(e.getContentType())));
        return finalizeErrorResult(Result.fail(
                CommonResultCode.UNSUPPORTED_MEDIA_TYPE.getCode(),
                resolveResultCodeMessage(CommonResultCode.UNSUPPORTED_MEDIA_TYPE)
        ));
    }

    /**
     * 拦截异步请求处理超时异常 AsyncRequestTimeoutException
     */
    @ExceptionHandler(AsyncRequestTimeoutException.class)
    public Result<?> handleAsyncRequestTimeoutException(AsyncRequestTimeoutException e) {
        Result<?> customized = tryCustomize(e);
        if (customized != null) {
            return finalizeErrorResult(customized);
        }
        log.warn("异步请求处理超时");
        return finalizeErrorResult(Result.fail(
                CommonResultCode.SERVICE_UNAVAILABLE.getCode(),
                resolveMessage(KEY_ASYNC_TIMEOUT, null, MSG_ASYNC_TIMEOUT)
        ));
    }

    /**
     * 拦截静态资源不存在异常 NoResourceFoundException (Spring 6.1+)
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public Result<?> handleNoResourceFoundException(NoResourceFoundException e) {
        return handleNotFoundInternal(e, e != null ? e.getResourcePath() : "");
    }

    /**
     * 拦截路由处理器不存在异常 NoHandlerFoundException
     */
    @ExceptionHandler(NoHandlerFoundException.class)
    public Result<?> handleNoHandlerFoundException(NoHandlerFoundException e) {
        return handleNotFoundInternal(e, e != null ? e.getRequestURL() : "");
    }

    private Result<?> handleNotFoundInternal(Exception e, String path) {
        Result<?> customized = tryCustomize(e);
        if (customized != null) {
            return finalizeErrorResult(customized);
        }
        log.debug("请求资源或路由未找到: {}", sanitizeLogMessage(path));
        return finalizeErrorResult(Result.fail(
                CommonResultCode.NOT_FOUND.getCode(),
                resolveResultCodeMessage(CommonResultCode.NOT_FOUND)
        ));
    }

    /**
     * 放行 Spring Web 显式声明 HTTP 状态码的 {@link ResponseStatusException}
     */
    @ExceptionHandler(ResponseStatusException.class)
    public Result<?> handleResponseStatusException(ResponseStatusException e) {
        Result<?> customized = tryCustomize(e);
        if (customized != null) {
            return finalizeErrorResult(customized);
        }
        throw e;
    }

    /**
     * 兜底拦截所有未捕获的根异常 Throwable / Exception
     * 1. 致命不可恢复 JVM Error（如 OutOfMemoryError / StackOverflowError）绝不吞噬，记录后原样重抛；
     * 2. 客户端主动断开连接（Broken Pipe / ClientAbortException）降噪为 DEBUG 并返回 null，防止误报告警风暴；
     * 3. 未知系统异常强制生产脱敏并关联 MDC traceId。
     */
    @ExceptionHandler(Throwable.class)
    public Result<?> handleThrowable(Throwable e) throws Throwable {
        if (isFatalJvmError(e)) {
            log.error("[TraceId: {}] 捕获致命系统级 Error，拒绝吞噬并原样重抛: {}",
                    sanitizeLogMessage(MDC.get(TraceFilter.MDC_TRACE_ID_KEY)),
                    e.getClass().getName(), e);
            throw e;
        }
        Result<?> customized = tryCustomize(e);
        if (customized != null) {
            return finalizeErrorResult(customized);
        }
        CauseChain causeChain = collectCauseChain(e);
        if (isGenericClientDisconnected(e, causeChain)) {
            log.debug("[TraceId: {}] 客户端主动中断连接，跳过错误响应写出: rootCause={}",
                    sanitizeLogMessage(MDC.get(TraceFilter.MDC_TRACE_ID_KEY)),
                    resolveRootCauseSummary(causeChain.causes()));
            return null;
        }
        String traceId = MDC.get(TraceFilter.MDC_TRACE_ID_KEY);
        log.error("[TraceId: {}] 系统发生未处理异常: ", sanitizeLogMessage(traceId), e);
        return finalizeErrorResult(Result.fail(
                CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                resolveResultCodeMessage(CommonResultCode.INTERNAL_SERVER_ERROR)
        ));
    }

    private static boolean isFatalJvmError(Throwable e) {
        return e instanceof VirtualMachineError || e instanceof LinkageError;
    }

    private boolean isGenericClientDisconnected(Throwable throwable, CauseChain causeChain) {
        if (causeChain.acyclic() && DisconnectedClientHelper.isClientDisconnectedException(throwable)) {
            return true;
        }
        for (Throwable current : causeChain.causes()) {
            if (CLIENT_DISCONNECT_TYPE_NAMES.contains(current.getClass().getSimpleName())) {
                return true;
            }
            if ((current instanceof IOException || current instanceof ServletException)
                    && containsAnyKeyword(toLowerMessage(current), CLIENT_DISCONNECT_MESSAGE_KEYWORDS)) {
                return true;
            }
        }
        return false;
    }

    private String extractBindingErrorMessage(BindingResult bindingResult) {
        if (bindingResult == null) {
            return resolveResultCodeMessage(CommonResultCode.BAD_REQUEST);
        }
        return bindingResult.getAllErrors().stream()
                .findFirst()
                .map(this::resolveResolvableErrorMessage)
                .orElseGet(() -> resolveResultCodeMessage(CommonResultCode.BAD_REQUEST));
    }

    private String resolveBusinessExceptionMessage(BusinessException e) {
        String rawMsg = e.getMsg();
        if (this.errorMessageResolver == null) {
            return rawMsg;
        }
        String inlineKey = extractI18nInlineKey(rawMsg);
        String explicitKey = StringUtils.hasText(e.getMessageKey()) ? e.getMessageKey() : null;
        if (explicitKey == null && inlineKey == null && rawMsg != null && rawMsg.contains("{i18n:")) {
            return resolveMessage(rawMsg, e.getArgs(), rawMsg);
        }
        if (e.isCustomMessage() && explicitKey == null && inlineKey == null) {
            return rawMsg;
        }
        String targetKey = explicitKey != null ? explicitKey : inlineKey;
        if (!StringUtils.hasText(targetKey)) {
            return rawMsg;
        }
        return resolveMessage(targetKey, e.getArgs(), rawMsg);
    }

    private String resolveResolvableErrorMessage(MessageSourceResolvable resolvable) {
        if (resolvable == null) {
            return resolveResultCodeMessage(CommonResultCode.BAD_REQUEST);
        }
        String defaultMsg = resolvable.getDefaultMessage();
        if (this.errorMessageResolver == null) {
            return StringUtils.hasText(defaultMsg) ? defaultMsg : resolveResultCodeMessage(CommonResultCode.BAD_REQUEST);
        }
        Locale locale = resolveCurrentLocale();
        String inlineKey = extractI18nInlineKey(defaultMsg);
        if (inlineKey != null) {
            return resolveMessage(inlineKey, resolvable.getArguments(), defaultMsg, locale);
        }
        if (defaultMsg != null && defaultMsg.contains("{i18n:")) {
            return resolveMessage(defaultMsg, resolvable.getArguments(), defaultMsg, locale);
        }
        String braceKey = extractCurlyBraceKey(defaultMsg);
        if (braceKey != null) {
            String resolved = resolveKeySafely(braceKey, resolvable.getArguments(), locale);
            if (StringUtils.hasText(resolved)) {
                return resolved;
            }
        }
        try {
            String resolved = this.errorMessageResolver.resolve(resolvable, defaultMsg, locale);
            if (StringUtils.hasText(resolved)) {
                return resolved;
            }
        } catch (Exception ex) {
            log.warn("ErrorMessageResolver 解析校验错误消息异常", ex);
        }
        return StringUtils.hasText(defaultMsg) ? defaultMsg : resolveResultCodeMessage(CommonResultCode.BAD_REQUEST);
    }

    private String resolveConstraintViolationMessage(ConstraintViolation<?> violation) {
        if (violation == null) {
            return resolveResultCodeMessage(CommonResultCode.BAD_REQUEST);
        }
        String rawMessage = violation.getMessage();
        if (this.errorMessageResolver == null) {
            return StringUtils.hasText(rawMessage) ? rawMessage : resolveResultCodeMessage(CommonResultCode.BAD_REQUEST);
        }
        Locale locale = resolveCurrentLocale();
        String inlineKey = extractI18nInlineKey(rawMessage);
        if (inlineKey != null) {
            return resolveMessage(inlineKey, null, rawMessage, locale);
        }
        if (rawMessage != null && rawMessage.contains("{i18n:")) {
            return resolveMessage(rawMessage, null, rawMessage, locale);
        }
        String template = violation.getMessageTemplate();
        String templateInlineKey = extractI18nInlineKey(template);
        if (templateInlineKey != null) {
            return resolveMessage(templateInlineKey, null, rawMessage, locale);
        }
        String braceKey = extractCurlyBraceKey(template);
        if (braceKey != null) {
            String resolved = resolveKeySafely(braceKey, null, locale);
            if (StringUtils.hasText(resolved)) {
                return resolved;
            }
        }
        return StringUtils.hasText(rawMessage) ? rawMessage : resolveResultCodeMessage(CommonResultCode.BAD_REQUEST);
    }

    private String resolveResultCodeMessage(IResultCode resultCode) {
        if (resultCode == null) {
            return CommonResultCode.INTERNAL_SERVER_ERROR.getMsg();
        }
        return resolveMessage(resultCode.getMessageKey(), null, resultCode.getMsg());
    }

    private String resolveMessage(String messageKey, Object[] args, String defaultMessage) {
        return resolveMessage(messageKey, args, defaultMessage, resolveCurrentLocale());
    }

    private String resolveMessage(String messageKey, Object[] args, String defaultMessage, Locale locale) {
        if (this.errorMessageResolver == null || !StringUtils.hasText(messageKey)) {
            return defaultMessage;
        }
        try {
            String resolved = this.errorMessageResolver.resolve(messageKey, args, defaultMessage, locale);
            return StringUtils.hasText(resolved) ? resolved : defaultMessage;
        } catch (Exception ex) {
            log.warn("ErrorMessageResolver 解析错误消息 [{}] 异常，回退默认文案", sanitizeLogMessage(messageKey), ex);
            return defaultMessage;
        }
    }

    private String resolveKeySafely(String messageKey, Object[] args, Locale locale) {
        if (this.errorMessageResolver == null || !StringUtils.hasText(messageKey)) {
            return null;
        }
        try {
            String resolved = this.errorMessageResolver.resolve(messageKey, args, null, locale);
            return StringUtils.hasText(resolved) ? resolved : null;
        } catch (Exception ex) {
            log.warn("ErrorMessageResolver 解析消息键 [{}] 异常", sanitizeLogMessage(messageKey), ex);
            return null;
        }
    }

    private String extractI18nInlineKey(String text) {
        if (text != null && text.startsWith(I18N_PREFIX) && text.length() > I18N_PREFIX.length()) {
            String key = text.substring(I18N_PREFIX.length()).trim();
            return StringUtils.hasText(key) ? key : null;
        }
        return null;
    }

    private String extractCurlyBraceKey(String text) {
        if (text == null || text.length() < 3 || !text.startsWith("{") || !text.endsWith("}")) {
            return null;
        }
        String inner = text.substring(1, text.length() - 1).trim();
        if (!StringUtils.hasText(inner) || inner.indexOf(' ') >= 0) {
            return null;
        }
        return inner;
    }

    private Locale resolveCurrentLocale() {
        try {
            return LocaleContextHolder.getLocale();
        } catch (Throwable ignored) {
            return Locale.getDefault();
        }
    }

    private CauseChain collectCauseChain(Throwable root) {
        List<Throwable> causes = new ArrayList<>();
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = root;
        boolean acyclic = true;
        int depth = 0;
        while (current != null) {
            if (!visited.add(current) || depth >= MAX_CAUSE_CHAIN_DEPTH) {
                acyclic = false;
                break;
            }
            causes.add(current);
            current = current.getCause();
            depth++;
        }
        return new CauseChain(causes, acyclic);
    }

    private MultipartFailureKind classifyMultipartFailure(MultipartException exception, CauseChain causeChain) {
        List<Throwable> causes = causeChain.causes();
        if (isServerMultipartFailure(causes)) {
            return MultipartFailureKind.SERVER_FAILURE;
        }
        if (isClientDisconnectedMultipartFailure(exception, causeChain)) {
            return MultipartFailureKind.CLIENT_DISCONNECTED;
        }
        if (isFileCountLimitExceeded(causes)) {
            return MultipartFailureKind.FILE_COUNT_EXCEEDED;
        }
        return MultipartFailureKind.INVALID_FORMAT;
    }

    private boolean isServerMultipartFailure(List<Throwable> causes) {
        for (Throwable current : causes) {
            if (current instanceof FileSystemException) {
                return true;
            }
            if (isClientMalformedType(current)) {
                continue;
            }
            String lowerMsg = toLowerMessage(current);
            if (lowerMsg.isEmpty()) {
                continue;
            }
            if ((current instanceof IllegalStateException || current instanceof ServletException)
                    && containsAnyKeyword(lowerMsg, SERVER_MULTIPART_CONFIG_KEYWORDS)) {
                return true;
            }
            if (current instanceof IOException
                    && !isFileUploadWrapperType(current)
                    && containsAnyKeyword(lowerMsg, SERVER_STORAGE_IO_KEYWORDS)) {
                return true;
            }
        }
        return false;
    }

    private boolean isClientDisconnectedMultipartFailure(MultipartException exception, CauseChain causeChain) {
        List<Throwable> causes = causeChain.causes();
        for (Throwable current : causes) {
            if (isClientMalformedType(current)) {
                return false;
            }
        }
        return isGenericClientDisconnected(exception, causeChain);
    }

    private boolean isFileCountLimitExceeded(List<Throwable> causes) {
        for (Throwable current : causes) {
            if ("FileCountLimitExceededException".equals(current.getClass().getSimpleName())) {
                return true;
            }
            if (isClientMalformedType(current)) {
                continue;
            }
            String lowerMsg = toLowerMessage(current);
            if (lowerMsg.contains("file count") || lowerMsg.contains("part count") || lowerMsg.contains("too many parts")) {
                return true;
            }
        }
        return false;
    }

    private boolean isClientMalformedType(Throwable throwable) {
        return CLIENT_MALFORMED_TYPE_NAMES.contains(throwable.getClass().getSimpleName());
    }

    private boolean isFileUploadWrapperType(Throwable throwable) {
        String simpleName = throwable.getClass().getSimpleName();
        return "FileUploadException".equals(simpleName)
                || "IOFileUploadException".equals(simpleName)
                || "FileCountLimitExceededException".equals(simpleName);
    }

    private String toLowerMessage(Throwable throwable) {
        String message = throwable.getMessage();
        return message != null ? message.toLowerCase(Locale.ROOT) : "";
    }

    private boolean containsAnyKeyword(String lowerMessage, List<String> keywords) {
        if (lowerMessage.isEmpty()) {
            return false;
        }
        for (String keyword : keywords) {
            if (lowerMessage.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private String resolveRootCauseSummary(List<Throwable> causes) {
        if (causes.isEmpty()) {
            return MultipartException.class.getSimpleName();
        }
        for (int i = causes.size() - 1; i >= 0; i--) {
            Throwable current = causes.get(i);
            String msg = current.getMessage();
            if (msg != null && !msg.isBlank()) {
                String sanitized = sanitizeLogMessage(msg);
                return current.getClass().getSimpleName() + ": " + sanitized;
            }
        }
        return causes.get(causes.size() - 1).getClass().getSimpleName();
    }

    private String sanitizeLogMessage(String message) {
        if (message == null || message.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(message.length(), MAX_ROOT_CAUSE_LOG_LENGTH));
        int len = message.length();
        for (int i = 0; i < len && sb.length() < MAX_ROOT_CAUSE_LOG_LENGTH; i++) {
            char c = message.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        String cleaned = sb.toString().trim();
        if (len > MAX_ROOT_CAUSE_LOG_LENGTH) {
            return cleaned + " ... [TRUNCATED]";
        }
        return cleaned;
    }

    private enum MultipartFailureKind {
        SERVER_FAILURE,
        CLIENT_DISCONNECTED,
        FILE_COUNT_EXCEEDED,
        INVALID_FORMAT
    }

    private record CauseChain(List<Throwable> causes, boolean acyclic) {
    }
}
