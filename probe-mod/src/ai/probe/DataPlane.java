package ai.probe;

import ai.probe.http.HttpExchange;
import arc.util.Log;
import arc.util.serialization.Jval;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/** Read-only data plane: map/event references, ranges and rate limiting. */
final class DataPlane {
    private final ProbeMod mod;

    DataPlane(ProbeMod mod) {
        this.mod = mod;
    }

    synchronized boolean allowDataRequest() {
        long now = System.currentTimeMillis();
        while (!mod.dataRequestTimes.isEmpty() && now - mod.dataRequestTimes.peekFirst() >= 1000L) {
            mod.dataRequestTimes.removeFirst();
        }
        if (mod.dataRequestTimes.size() >= mod.dataRateLimit) return false;
        mod.dataRequestTimes.addLast(now);
        return true;
    }

    private static boolean ifNoneMatchMatches(String header, String etag) {
        if (header == null || etag == null) return false;
        for (String part : header.split(",")) {
            String candidate = part.trim();
            if ("*".equals(candidate) || etag.equals(candidate)) return true;
        }
        return false;
    }

    private static String queryParam(String rawQuery, String targetKey) {
        if (rawQuery == null || rawQuery.isEmpty()) return null;
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            try {
                String key = URLDecoder.decode(pair.substring(0, eq), "UTF-8");
                if (targetKey.equals(key)) {
                    return URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    void handleData(HttpExchange exchange) {
        try {
            String method = exchange.getRequestMethod();
            if (!"GET".equals(method) && !"HEAD".equals(method)) {
                HttpResponses.sendText(exchange, 405, "method not allowed", "text/plain", false);
                return;
            }
            ProbeMod.DataTokenState tokenState = mod.currentDataToken();
            String supplied = HttpResponses.sessionBearer(exchange);
            boolean dataAuth = HttpResponses.constantTimeEquals(tokenState.token, supplied);
            if (!dataAuth) {
                HttpResponses.sendUnauthorized(exchange, supplied, mod.sessionBootstrapToken != null && !mod.sessionBootstrapToken.isEmpty());
                return;
            }
            if (System.currentTimeMillis() > tokenState.expires) {
                HttpResponses.sendText(exchange, 410, "ref_expired", "text/plain", false);
                return;
            }
            String dataBase = mod.requestDataBaseUrl(exchange);
            if (!allowDataRequest()) {
                exchange.getResponseHeaders().set("Retry-After", "1");
                HttpResponses.sendText(exchange, 429, "rate_limited", "text/plain", false);
                return;
            }
            String path = exchange.getRequestURI().getPath();
            String rawQuery = exchange.getRequestURI().getRawQuery();
            String format = queryParam(rawQuery, "format");
            boolean refresh = "1".equals(queryParam(rawQuery, "refresh")) || "true".equalsIgnoreCase(queryParam(rawQuery, "refresh"));
            boolean rawV3 = "raw-v3".equals(format) || "v3".equals(format);
            boolean rawV2 = "raw-v2".equals(format) || "v2".equals(format);
            if (!path.startsWith("/data/")) {
                HttpResponses.sendText(exchange, 404, "not found", "text/plain", false);
                return;
            }
            String[] parts = path.substring("/data/".length()).split("/");
            if (parts.length == 1 && "content".equals(parts[0])) {
                String body;
                try {
                    body = mod.runOnGameThread(() -> mod.contentJson("all", "", "", false, 0, 0).toString(Jval.Jformat.plain));
                } catch (Throwable error) {
                    HttpResponses.sendText(exchange, 503, "content_unavailable", "text/plain", false);
                    return;
                }
                String tag = "\"content-" + mod.worldEpoch + "-" + ProbeMod.VERSION + "\"";
                HttpResponses.sendBytes(exchange, 200, body.getBytes(StandardCharsets.UTF_8), "application/json", tag, method.equals("HEAD"), false);
                return;
            }
            if (parts.length >= 1 && "buildings".equals(parts[0])) {
                String body;
                try {
                    body = mod.runOnGameThread(mod::captureBuildingsNdjson);
                } catch (Throwable error) {
                    HttpResponses.sendText(exchange, 503, "buildings_unavailable", "text/plain", false);
                    return;
                }
                String tag = "\"buildings-" + mod.worldEpoch + "-" + mod.lastUpdateTick + "\"";
                HttpResponses.sendBytes(exchange, 200, body.getBytes(StandardCharsets.UTF_8), "application/x-ndjson", tag, method.equals("HEAD"), false);
                return;
            }
            if (parts.length >= 1 && "units".equals(parts[0])) {
                String body;
                try {
                    body = mod.runOnGameThread(mod::captureUnitsNdjson);
                } catch (Throwable error) {
                    HttpResponses.sendText(exchange, 503, "units_unavailable", "text/plain", false);
                    return;
                }
                String tag = "\"units-" + mod.worldEpoch + "-" + mod.lastUpdateTick + "\"";
                HttpResponses.sendBytes(exchange, 200, body.getBytes(StandardCharsets.UTF_8), "application/x-ndjson", tag, method.equals("HEAD"), false);
                return;
            }
            if (parts.length < 2) {
                HttpResponses.sendText(exchange, 404, "not found", "text/plain", false);
                return;
            }
            if (refresh && ("manifest".equals(parts[0]) || "map".equals(parts[0]))) {
                try {
                    mod.runOnGameThread(() -> {
                        mod.refreshMapSnapshotIfStale(10L);
                        return null;
                    });
                } catch (Throwable ignored) {
                }
            }
            long revision;
            try {
                if ("current".equals(parts[1]) || "latest".equals(parts[1])) {
                    revision = "events".equals(parts[0]) ? mod.eventSeq : mod.mapRevision;
                } else {
                    revision = Long.parseLong(parts[1]);
                }
            } catch (NumberFormatException error) {
                HttpResponses.sendText(exchange, 400, "bad revision", "text/plain", false);
                return;
            }
            if ("manifest".equals(parts[0])) {
                MapSnapshot snapshot = mod.findMapSnapshot(revision);
                if (snapshot == null) {
                    HttpResponses.sendText(exchange, 410, "ref_expired", "text/plain", false);
                    return;
                }
                Jval manifest = rawV3 ? snapshot.manifestV3(dataBase)
                        : rawV2 ? snapshot.manifestV2(dataBase)
                        : snapshot.manifest(dataBase);
                String tag = rawV3 ? "\"map-v3-" + revision + "\""
                        : rawV2 ? "\"map-v2-" + revision + "\""
                        : "\"map-" + revision + "\"";
                HttpResponses.sendBytes(exchange, 200, manifest.toString(Jval.Jformat.plain).getBytes(StandardCharsets.UTF_8), "application/json", tag, method.equals("HEAD"));
                return;
            }
            if ("map".equals(parts[0])) {
                MapSnapshot snapshot = mod.findMapSnapshot(revision);
                if (snapshot == null) {
                    HttpResponses.sendText(exchange, 410, "ref_expired", "text/plain", false);
                    return;
                }
                byte[] body;
                String etag;
                if (parts.length == 2) {
                    body = rawV3 ? snapshot.toBytesV3()
                            : rawV2 ? snapshot.toBytesV2()
                            : snapshot.toBytes();
                    etag = rawV3 ? "\"map-v3-" + revision + "\""
                            : rawV2 ? "\"map-v2-" + revision + "\""
                            : "\"map-" + revision + "\"";
                } else if (parts.length == 5 && "chunk".equals(parts[2])) {
                    try {
                        int cx = Integer.parseInt(parts[3]);
                        int cy = Integer.parseInt(parts[4]);
                        body = rawV3 ? snapshot.chunkBytesV3(cx, cy)
                                : rawV2 ? snapshot.chunkBytesV2(cx, cy)
                                : snapshot.chunkBytes(cx, cy);
                        if (body == null) {
                            HttpResponses.sendText(exchange, 404, "chunk out of range", "text/plain", false);
                            return;
                        }
                        etag = rawV3
                                ? "\"map-v3-" + revision + "-chunk-" + cx + "-" + cy + "\""
                                : rawV2
                                ? "\"map-v2-" + revision + "-chunk-" + cx + "-" + cy + "\""
                                : "\"map-" + revision + "-chunk-" + cx + "-" + cy + "\"";
                    } catch (NumberFormatException error) {
                        HttpResponses.sendText(exchange, 400, "bad chunk coordinates", "text/plain", false);
                        return;
                    }
                } else {
                    HttpResponses.sendText(exchange, 404, "not found", "text/plain", false);
                    return;
                }

                String ifNoneMatch = exchange.getRequestHeaders().getFirst("If-None-Match");
                if (ifNoneMatchMatches(ifNoneMatch, etag)) {
                    exchange.getResponseHeaders().set("ETag", etag);
                    exchange.getResponseHeaders().set("Cache-Control", "no-store");
                    exchange.sendResponseHeaders(304, -1);
                    return;
                }

                int start = 0;
                int end = body.length - 1;
                int status = 200;
                String rangeHeader = exchange.getRequestHeaders().getFirst("Range");
                if (rangeHeader != null) {
                    if (body.length == 0) {
                        exchange.getResponseHeaders().set("Content-Range", "bytes */0");
                        HttpResponses.sendText(exchange, 416, "invalid range", "text/plain", false);
                        return;
                    }
                    String trimmed = rangeHeader.trim();
                    if (!trimmed.startsWith("bytes=") || trimmed.contains(",")) {
                        exchange.getResponseHeaders().set("Content-Range", "bytes */" + body.length);
                        HttpResponses.sendText(exchange, 416, "invalid range", "text/plain", false);
                        return;
                    }
                    String spec = trimmed.substring("bytes=".length());
                    int dash = spec.indexOf('-');
                    try {
                        if (dash < 0) throw new NumberFormatException();
                        if (dash == 0) {
                            int suffix = Integer.parseInt(spec.substring(1));
                            if (suffix <= 0) throw new NumberFormatException();
                            start = Math.max(0, body.length - suffix);
                        } else {
                            start = Integer.parseInt(spec.substring(0, dash));
                            if (dash + 1 < spec.length()) {
                                end = Integer.parseInt(spec.substring(dash + 1));
                            }
                        }
                        if (start < 0 || start >= body.length || end < start) throw new NumberFormatException();
                        end = Math.min(end, body.length - 1);
                        status = 206;
                        exchange.getResponseHeaders().set(
                                "Content-Range", "bytes " + start + "-" + end + "/" + body.length);
                    } catch (NumberFormatException error) {
                        exchange.getResponseHeaders().set("Content-Range", "bytes */" + body.length);
                        HttpResponses.sendText(exchange, 416, "invalid range", "text/plain", false);
                        return;
                    }
                }
                byte[] payload = status == 206
                        ? java.util.Arrays.copyOfRange(body, start, end + 1)
                        : body;
                HttpResponses.sendBytes(exchange, status, payload, "application/octet-stream", etag, method.equals("HEAD"));
                return;
            }
            if ("events".equals(parts[0])) {
                if (parts.length == 4 && "page".equals(parts[2])) {
                    long cursor;
                    try {
                        cursor = Long.parseLong(parts[3]);
                    } catch (NumberFormatException error) {
                        HttpResponses.sendText(exchange, 400, "bad cursor", "text/plain", false);
                        return;
                    }
                    int limit = 50;
                    String limitParam = queryParam(rawQuery, "limit");
                    if (limitParam != null) {
                        try {
                            limit = Math.max(1, Math.min(200, Integer.parseInt(limitParam)));
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    long next = cursor;
                    boolean hasMore = false;
                    StringBuilder output = new StringBuilder();
                    synchronized (mod.eventLog) {
                        int count = 0;
                        for (Jval event : mod.eventLog) {
                            long id = event.getLong("id", 0L);
                            if (id <= cursor || id > revision) continue;
                            if (count >= limit) {
                                hasMore = true;
                                break;
                            }
                            output.append(event.toString(Jval.Jformat.plain)).append('\n');
                            next = id;
                            count++;
                        }
                    }
                    exchange.getResponseHeaders().set("X-Next-Cursor", String.valueOf(next));
                    exchange.getResponseHeaders().set("X-Has-More", String.valueOf(hasMore));
                    HttpResponses.sendBytes(exchange, 200, output.toString().getBytes(StandardCharsets.UTF_8), "application/x-ndjson", "\"events-" + revision + "-page-" + cursor + "-limit-" + limit + "\"", method.equals("HEAD"));
                    return;
                }
                if (parts.length > 2) {
                    HttpResponses.sendText(exchange, 404, "not found", "text/plain", false);
                    return;
                }
                synchronized (mod.eventLog) {
                    StringBuilder output = new StringBuilder();
                    for (Jval event : mod.eventLog) {
                        if (event.getLong("id", 0L) <= revision) {
                            output.append(event.toString(Jval.Jformat.plain)).append('\n');
                        }
                    }
                    HttpResponses.sendBytes(exchange, 200, output.toString().getBytes(StandardCharsets.UTF_8), "application/x-ndjson", "\"events-" + revision + "\"", method.equals("HEAD"));
                }
                return;
            }
            HttpResponses.sendText(exchange, 404, "not found", "text/plain", false);
        } catch (Throwable error) {
            try {
                HttpResponses.sendText(exchange, 500, "internal error", "text/plain", false);
            } catch (Throwable ignored) {
            }
        } finally {
            exchange.close();
        }
    }
}
