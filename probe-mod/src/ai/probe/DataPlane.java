package ai.probe;

import ai.probe.http.HttpExchange;
import arc.util.Log;
import arc.util.serialization.Jval;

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

    void handleData(HttpExchange exchange) {
        try {
            String method = exchange.getRequestMethod();
            if (!"GET".equals(method) && !"HEAD".equals(method)) {
                HttpResponses.sendText(exchange, 405, "method not allowed", "text/plain", true);
                return;
            }
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            boolean dataAuth = ("Bearer " + mod.dataToken).equals(auth);
            if (!dataAuth) {
                HttpResponses.sendUnauthorized(exchange, HttpResponses.sessionBearer(exchange), mod.sessionBootstrapToken != null && !mod.sessionBootstrapToken.isEmpty());
                return;
            }
            if (System.currentTimeMillis() > mod.dataTokenExpires) {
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
            String dataQuery = exchange.getRequestURI().getQuery();
            boolean rawV2 = dataQuery != null && (dataQuery.contains("format=raw-v2") || dataQuery.contains("format=v2"));
            if (!path.startsWith("/data/")) {
                HttpResponses.sendText(exchange, 404, "not found", "text/plain", false);
                return;
            }
            String[] parts = path.substring("/data/".length()).split("/");
            if (parts.length < 2) {
                HttpResponses.sendText(exchange, 404, "not found", "text/plain", false);
                return;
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
                Jval manifest = rawV2 ? snapshot.manifestV2(dataBase) : snapshot.manifest(dataBase);
                String tag = rawV2 ? "\"map-v2-" + revision + "\"" : "\"map-" + revision + "\"";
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
                    body = rawV2 ? snapshot.toBytesV2() : snapshot.toBytes();
                    etag = rawV2 ? "\"map-v2-" + revision + "\"" : "\"map-" + revision + "\"";
                } else if (parts.length == 5 && "chunk".equals(parts[2])) {
                    try {
                        int cx = Integer.parseInt(parts[3]);
                        int cy = Integer.parseInt(parts[4]);
                        body = rawV2 ? snapshot.chunkBytesV2(cx, cy) : snapshot.chunkBytes(cx, cy);
                        if (body == null) {
                            HttpResponses.sendText(exchange, 404, "chunk out of range", "text/plain", false);
                            return;
                        }
                        etag = rawV2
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
                if (ifNoneMatch != null && ifNoneMatch.equals(etag)) {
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
                    int cursor;
                    try {
                        cursor = Integer.parseInt(parts[3]);
                    } catch (NumberFormatException error) {
                        HttpResponses.sendText(exchange, 400, "bad cursor", "text/plain", false);
                        return;
                    }
                    int limit = 50;
                    String query = exchange.getRequestURI().getQuery();
                    if (query != null) {
                        for (String pair : query.split("&")) {
                            if (pair.startsWith("limit=")) {
                                try {
                                    limit = Math.max(1, Math.min(200, Integer.parseInt(pair.substring(6))));
                                } catch (NumberFormatException ignored) {
                                }
                            }
                        }
                    }
                    int next = cursor;
                    boolean hasMore = false;
                    StringBuilder output = new StringBuilder();
                    synchronized (mod.eventLog) {
                        int count = 0;
                        for (Jval event : mod.eventLog) {
                            int id = event.getInt("id", 0);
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
                    HttpResponses.sendBytes(exchange, 200, output.toString().getBytes(StandardCharsets.UTF_8), "application/x-ndjson", "\"events-" + revision + "-page-" + cursor + "\"", method.equals("HEAD"));
                    return;
                }
                if (parts.length > 2) {
                    HttpResponses.sendText(exchange, 404, "not found", "text/plain", false);
                    return;
                }
                synchronized (mod.eventLog) {
                    StringBuilder output = new StringBuilder();
                    for (Jval event : mod.eventLog) {
                        if (event.getInt("id", 0) <= revision) {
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
