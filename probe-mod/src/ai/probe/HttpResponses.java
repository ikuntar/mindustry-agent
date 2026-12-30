package ai.probe;

import ai.probe.http.HttpExchange;
import arc.util.serialization.Jval;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Minimal HTTP response helpers shared by the session API and the data plane. */
final class HttpResponses {

    private HttpResponses() {
    }

    static boolean constantTimeEquals(String expected, String supplied) {
        if (expected == null || expected.isEmpty() || supplied == null) return false;
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                supplied.getBytes(StandardCharsets.UTF_8));
    }

    static String sessionBearer(HttpExchange exchange) {
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if (auth == null || !auth.startsWith("Bearer ")) return "";
        return auth.substring("Bearer ".length()).trim();
    }

    static void sendText(HttpExchange exchange, int status, String text, String contentType, boolean head) {
        sendBytes(exchange, status, text.getBytes(StandardCharsets.UTF_8), contentType, null, head);
    }

    static void sendUnauthorized(HttpExchange exchange, String supplied, boolean bootstrapRequired) {
        boolean hadToken = supplied != null && !supplied.isEmpty();
        Jval body = Jval.newObject()
                .put("code", hadToken ? "session_expired" : "unauthorized")
                .put("message", hadToken ? "Session token is missing, expired, or invalid" : "Authorization is required")
                .put("bootstrapRequired", bootstrapRequired);
        sendText(exchange, 401, body.toString(Jval.Jformat.plain), "application/json", false);
    }

    static void sendBytes(HttpExchange exchange, int status, byte[] bytes, String contentType, String etag, boolean head) {
        sendBytes(exchange, status, bytes, contentType, etag, head, true);
    }

    static void sendBytes(HttpExchange exchange, int status, byte[] bytes, String contentType, String etag, boolean head, boolean acceptRanges) {
        try {
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            if (etag != null) {
                if (acceptRanges) exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
                exchange.getResponseHeaders().set("ETag", etag);
                String ifNoneMatch = exchange.getRequestHeaders().getFirst("If-None-Match");
                if (ifNoneMatch != null && (ifNoneMatch.equals(etag) || "*".equals(ifNoneMatch))) {
                    exchange.sendResponseHeaders(304, -1);
                    return;
                }
            }
            if (head) {
                exchange.getResponseHeaders().set("Content-Length", Integer.toString(bytes.length));
                exchange.sendResponseHeaders(status, -1);
                return;
            }
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        } catch (IOException ignored) {
        }
    }
}
