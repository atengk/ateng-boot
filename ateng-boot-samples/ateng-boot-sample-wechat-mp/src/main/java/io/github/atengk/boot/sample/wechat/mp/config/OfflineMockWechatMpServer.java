package io.github.atengk.boot.sample.wechat.mp.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.atengk.boot.core.util.JsonUtil;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 面向 {@code !local} 离线模式的轻量微信开放平台协议模拟服务端
 * 基于 JDK 17 原生 {@link HttpServer} 绑定随机空闲端口，零外网依赖模拟登录换码、稳定令牌、
 * 手机号换取、小程序码二进制、订阅消息与受管逃生舱协议，并在容器销毁时确定性释放端口
 *
 * @author Ateng
 * @since 2026-12-24
 */
public class OfflineMockWechatMpServer implements AutoCloseable {

    /**
     * 合法最小 1x1 透明 PNG 二进制载荷（67 字节）
     */
    private static final byte[] MINIMAL_PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="
    );

    private final HttpServer httpServer;
    private final String baseUrl;
    private final ConcurrentHashMap<String, String> tokenToAppId = new ConcurrentHashMap<>();
    private final AtomicLong tokenSeq = new AtomicLong(1);

    public OfflineMockWechatMpServer() {
        try {
            this.httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException ex) {
            throw new IllegalStateException("启动离线微信协议模拟服务失败", ex);
        }
        // 使用 HttpServer 默认单线程派发，严禁创建野线程或 Executors 池
        this.httpServer.setExecutor(null);
        registerRoutes();
        this.httpServer.start();
        int port = this.httpServer.getAddress().getPort();
        this.baseUrl = "http://127.0.0.1:" + port;
    }

    /**
     * 获取当前随机端口绑定的本地模拟服务根地址
     *
     * @return 本地 HTTP 基础地址
     */
    public String getBaseUrl() {
        return baseUrl;
    }

    @Override
    public void close() {
        httpServer.stop(0);
    }

    private void registerRoutes() {
        httpServer.createContext("/sns/jscode2session", this::handleCode2Session);
        httpServer.createContext("/cgi-bin/stable_token", this::handleStableToken);
        httpServer.createContext("/cgi-bin/token", this::handleLegacyToken);
        httpServer.createContext("/wxa/business/getuserphonenumber", this::handleGetPhoneNumber);
        httpServer.createContext("/wxa/getwxacodeunlimit", this::handleGetUnlimitedQrCode);
        httpServer.createContext("/cgi-bin/message/subscribe/send", this::handleSubscribeSend);
        httpServer.createContext("/wxa/generatescheme", this::handleGenerateScheme);
        httpServer.createContext("/wxaapi/newtmpl/gettemplate", this::handleGetTemplates);
    }

    private void handleCode2Session(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String appId = query.getOrDefault("appid", "");
        String secret = query.getOrDefault("secret", "");
        String jsCode = query.getOrDefault("js_code", "");
        String grantType = query.getOrDefault("grant_type", "");

        if (appId.isBlank() || secret.isBlank() || jsCode.isBlank() || !"authorization_code".equals(grantType)) {
            writeJson(exchange, 200, errorBody(40013, "invalid appid or params"));
            return;
        }
        if ("expired_code".equals(jsCode)) {
            writeJson(exchange, 200, errorBody(40029, "invalid code"));
            return;
        }
        if ("rate_limit_code".equals(jsCode)) {
            writeJson(exchange, 200, errorBody(45011, "api minute-quota limit reached"));
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("openid", "oDemo_" + appId + "_" + jsCode);
        body.put("unionid", "uDemo_" + jsCode);
        body.put("session_key", "demo_session_key_secret_value");
        writeJson(exchange, 200, body);
    }

    private void handleStableToken(HttpExchange exchange) throws IOException {
        JsonNode root = readJsonBody(exchange);
        String appId = root.path("appid").asText("");
        String secret = root.path("secret").asText("");
        if (appId.isBlank() || secret.isBlank()) {
            writeJson(exchange, 200, errorBody(40013, "invalid appid"));
            return;
        }
        String token = "mock_stable_token_" + appId + "_" + tokenSeq.getAndIncrement();
        tokenToAppId.put(token, appId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("access_token", token);
        body.put("expires_in", 7200);
        writeJson(exchange, 200, body);
    }

    private void handleLegacyToken(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String appId = query.getOrDefault("appid", "");
        String secret = query.getOrDefault("secret", "");
        if (appId.isBlank() || secret.isBlank()) {
            writeJson(exchange, 200, errorBody(40013, "invalid appid"));
            return;
        }
        String token = "mock_legacy_token_" + appId + "_" + tokenSeq.getAndIncrement();
        tokenToAppId.put(token, appId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("access_token", token);
        body.put("expires_in", 7200);
        writeJson(exchange, 200, body);
    }

    private void handleGetPhoneNumber(HttpExchange exchange) throws IOException {
        String appId = resolveAuthorizedAppId(exchange);
        if (appId == null) {
            writeJson(exchange, 200, errorBody(40001, "invalid credential"));
            return;
        }
        JsonNode root = readJsonBody(exchange);
        String code = root.path("code").asText("");
        if (code.isBlank()) {
            writeJson(exchange, 200, errorBody(40029, "invalid phone code"));
            return;
        }
        String watermarkAppId = "mismatch_watermark".equals(code) ? "wx_other_app" : appId;

        Map<String, Object> watermark = new LinkedHashMap<>();
        watermark.put("appid", watermarkAppId);
        watermark.put("timestamp", Instant.now().getEpochSecond());

        Map<String, Object> phoneInfo = new LinkedHashMap<>();
        phoneInfo.put("phoneNumber", "13800138000");
        phoneInfo.put("purePhoneNumber", "13800138000");
        phoneInfo.put("countryCode", "86");
        phoneInfo.put("watermark", watermark);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("errcode", 0);
        body.put("errmsg", "ok");
        body.put("phone_info", phoneInfo);
        writeJson(exchange, 200, body);
    }

    private void handleGetUnlimitedQrCode(HttpExchange exchange) throws IOException {
        String appId = resolveAuthorizedAppId(exchange);
        if (appId == null) {
            writeJson(exchange, 200, errorBody(40001, "invalid credential"));
            return;
        }
        JsonNode root = readJsonBody(exchange);
        String scene = root.path("scene").asText("");
        if (scene.isBlank() || "err_page".equals(scene)) {
            writeJson(exchange, 200, errorBody(41030, "invalid page"));
            return;
        }
        writeBytes(exchange, 200, "image/png", MINIMAL_PNG);
    }

    private void handleSubscribeSend(HttpExchange exchange) throws IOException {
        String appId = resolveAuthorizedAppId(exchange);
        if (appId == null) {
            writeJson(exchange, 200, errorBody(40001, "invalid credential"));
            return;
        }
        JsonNode root = readJsonBody(exchange);
        String toUser = root.path("touser").asText("");
        String templateId = root.path("template_id").asText("");
        JsonNode data = root.path("data");
        if (toUser.isBlank() || templateId.isBlank() || !data.isObject() || data.isEmpty()) {
            writeJson(exchange, 200, errorBody(47003, "argument invalid"));
            return;
        }
        if ("refused_user".equals(toUser)) {
            writeJson(exchange, 200, errorBody(43101, "user refuse to accept the msg"));
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("errcode", 0);
        body.put("errmsg", "ok");
        writeJson(exchange, 200, body);
    }

    private void handleGenerateScheme(HttpExchange exchange) throws IOException {
        String appId = resolveAuthorizedAppId(exchange);
        if (appId == null) {
            writeJson(exchange, 200, errorBody(40001, "invalid credential"));
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("errcode", 0);
        body.put("errmsg", "ok");
        body.put("openlink", "weixin://dl/business/?t=demo_scheme_001");
        writeJson(exchange, 200, body);
    }

    private void handleGetTemplates(HttpExchange exchange) throws IOException {
        String appId = resolveAuthorizedAppId(exchange);
        if (appId == null) {
            writeJson(exchange, 200, errorBody(40001, "invalid credential"));
            return;
        }
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("priTmplId", "TMPL_ORDER_SHIPPED_001");
        template.put("title", "订单发货通知");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("errcode", 0);
        body.put("errmsg", "ok");
        body.put("data", List.of(template));
        writeJson(exchange, 200, body);
    }

    private String resolveAuthorizedAppId(HttpExchange exchange) {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String token = query.get("access_token");
        if (token == null || token.isBlank()) {
            return null;
        }
        return tokenToAppId.get(token);
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> result = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return result;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq >= 0) {
                String key = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String val = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                result.put(key, val);
            } else {
                result.put(URLDecoder.decode(pair, StandardCharsets.UTF_8), "");
            }
        }
        return result;
    }

    private static JsonNode readJsonBody(HttpExchange exchange) throws IOException {
        try (InputStream in = exchange.getRequestBody()) {
            String raw = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            if (raw.isBlank()) {
                return JsonUtil.readTree("{}");
            }
            return JsonUtil.readTree(raw);
        }
    }

    private static Map<String, Object> errorBody(int errCode, String errMsg) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("errcode", errCode);
        map.put("errmsg", errMsg);
        return map;
    }

    private static void writeJson(HttpExchange exchange, int status, Object payload) throws IOException {
        byte[] bytes = JsonUtil.toJsonString(payload).getBytes(StandardCharsets.UTF_8);
        writeBytes(exchange, status, "application/json; charset=UTF-8", bytes);
    }

    private static void writeBytes(HttpExchange exchange, int status, String contentType, byte[] bytes)
            throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
