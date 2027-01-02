package ca.artemis.debug.http;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import ca.artemis.debug.DebugCommand;
import ca.artemis.debug.DebugCommandQueueFullException;
import ca.artemis.debug.DebugControlContext;
import ca.artemis.debug.DebugRenderStats;
import ca.artemis.debug.DebugRequestSnapshot;
import ca.artemis.debug.DebugResourceInfo;

/**
 * Loopback-only HTTP adapter for the engine debug-control facade.
 */
final class HttpDebugServer implements AutoCloseable {

    static final String API_ROOT = "/debug/v1";
    static final String TOKEN_HEADER = "X-Artemis-Debug-Token";

    private final DebugControlContext context;
    private final int requestedPort;
    private final String token;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String debugUiHtml = loadDebugUiHtml();
    private HttpServer server;
    private ExecutorService executor;

    HttpDebugServer(DebugControlContext context, int requestedPort, String token) {
        this.context = context;
        this.requestedPort = requestedPort;
        this.token = token;
    }

    synchronized void start() throws IOException {
        if(server != null) {
            throw new IllegalStateException("Debug HTTP server is already started");
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", requestedPort), 0);
        AtomicInteger threadIndex = new AtomicInteger();
        executor = Executors.newFixedThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "artemis-debug-http-" + threadIndex.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        server.createContext(API_ROOT, this::handle);
        server.start();
    }

    int getPort() {
        if(server == null) {
            throw new IllegalStateException("Debug HTTP server is not started");
        }
        return server.getAddress().getPort();
    }

    @Override
    public synchronized void close() {
        if(server != null) {
            server.stop(0);
            server = null;
        }
        if(executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    private void handle(HttpExchange exchange) {
        try {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();

            if(!isLoopbackHostHeader(exchange.getRequestHeaders().getFirst("Host"))) {
                sendError(exchange, 403, "invalid-host", "Debug endpoints accept only loopback Host headers");
                return;
            }

            if("GET".equals(method) && (path.equals(API_ROOT) || path.equals(API_ROOT + "/") || path.equals(API_ROOT + "/ui"))) {
                sendHtml(exchange, 200, debugUiHtml);
                return;
            }

            if(!isAuthorized(exchange)) {
                sendError(exchange, 401, "unauthorized", "A valid " + TOKEN_HEADER + " header is required");
                return;
            }
            drainRequestBody(exchange);

            Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());

            if("GET".equals(method) && path.equals(API_ROOT + "/resources")) {
                sendJson(exchange, 200, resourcesNode());
            } else if("GET".equals(method) && path.equals(API_ROOT + "/stats")) {
                sendJson(exchange, 200, statsNode(context.getRenderStats()));
            } else if("GET".equals(method) && path.equals(API_ROOT + "/parameters")) {
                sendJson(exchange, 200, parametersNode(context.getRendererParameters()));
            } else if("POST".equals(method) && path.equals(API_ROOT + "/parameters")) {
                DebugRequestSnapshot snapshot = context.submit(DebugCommand.setRendererParameters(parseRendererParameters(query)));
                sendJson(exchange, 202, requestNode(snapshot));
            } else if("GET".equals(method) && path.startsWith(API_ROOT + "/requests/")) {
                handleGetRequest(exchange, path);
            } else if("POST".equals(method) && path.equals(API_ROOT + "/framebuffer/capture")) {
                DebugRequestSnapshot snapshot = context.submit(DebugCommand.captureFramebuffer(outputName(query)));
                sendJson(exchange, 202, requestNode(snapshot));
            } else if("POST".equals(method) && path.equals(API_ROOT + "/time-of-day")) {
                DebugRequestSnapshot snapshot = context.submit(DebugCommand.setTimeOfDay(parseHour(query)));
                sendJson(exchange, 202, requestNode(snapshot));
            } else if("POST".equals(method) && path.equals(API_ROOT + "/buffers/dump-all")) {
                DebugRequestSnapshot snapshot = context.submit(DebugCommand.dumpAllBuffers());
                sendJson(exchange, 202, requestNode(snapshot));
            } else if("POST".equals(method) && path.startsWith(API_ROOT + "/buffers/") && path.endsWith("/dump")) {
                handleDumpBuffer(exchange, path, query);
            } else {
                sendError(exchange, 404, "not-found", "Unknown debug endpoint");
            }
        } catch(HttpStatusException e) {
            sendErrorQuietly(exchange, e.status, e.error, e.getMessage());
        } catch(DebugCommandQueueFullException e) {
            sendErrorQuietly(exchange, 429, "debug-queue-full", e.getMessage());
        } catch(IllegalArgumentException e) {
            sendErrorQuietly(exchange, 400, "bad-request", e.getMessage());
        } catch(Exception e) {
            sendErrorQuietly(exchange, 500, "internal-error", e.getMessage() == null ? "Debug request failed" : e.getMessage());
        } finally {
            exchange.close();
        }
    }

    private void handleGetRequest(HttpExchange exchange, String path) throws IOException {
        String prefix = API_ROOT + "/requests/";
        String id = path.substring(prefix.length());
        if(id.isBlank() || id.contains("/")) {
            throw new HttpStatusException(400, "bad-request", "Debug request id is invalid");
        }
        Optional<DebugRequestSnapshot> snapshot = context.getRequest(id);
        if(snapshot.isEmpty()) {
            sendError(exchange, 404, "not-found", "Unknown debug request id");
            return;
        }
        sendJson(exchange, 200, requestNode(snapshot.get()));
    }

    private void handleDumpBuffer(HttpExchange exchange, String path, Map<String, String> query) throws IOException {
        String prefix = API_ROOT + "/buffers/";
        String suffix = "/dump";
        String resourceName = path.substring(prefix.length(), path.length() - suffix.length());
        if(resourceName.isBlank() || resourceName.contains("/")) {
            throw new HttpStatusException(400, "bad-request", "Debug buffer resource name is invalid");
        }
        boolean resourceExists = context.listResources().stream()
            .anyMatch(resource -> resource.kind() == DebugResourceInfo.Kind.BUFFER && resource.name().equals(resourceName));
        if(!resourceExists) {
            sendError(exchange, 404, "not-found", "Unknown debug buffer resource: " + resourceName);
            return;
        }
        DebugRequestSnapshot snapshot = context.submit(DebugCommand.dumpBuffer(resourceName, outputName(query)));
        sendJson(exchange, 202, requestNode(snapshot));
    }

    private ObjectNode resourcesNode() {
        ObjectNode root = objectMapper.createObjectNode();
        ArrayNode resources = root.putArray("resources");
        for(DebugResourceInfo resource : context.listResources()) {
            ObjectNode node = resources.addObject();
            node.put("name", resource.name());
            node.put("kind", resource.kind().name().toLowerCase());
            node.put("byteSize", resource.byteSize());
            node.put("elementSize", resource.elementSize());
            node.put("hostVisible", resource.hostVisible());
            if(resource.frameInFlightIndex().isPresent()) {
                node.put("frameInFlightIndex", resource.frameInFlightIndex().getAsInt());
            }
        }
        return root;
    }

    private ObjectNode parametersNode(Map<String, Float> parameters) {
        ObjectNode root = objectMapper.createObjectNode();
        ObjectNode values = root.putObject("parameters");
        for(Map.Entry<String, Float> entry : parameters.entrySet()) {
            values.put(entry.getKey(), entry.getValue());
        }
        return root;
    }

    private ObjectNode statsNode(DebugRenderStats stats) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("renderedFrames", stats.renderedFrames());
        node.put("acquiredImages", stats.acquiredImages());
        node.put("successfulPresents", stats.successfulPresents());
        node.put("acquireTimeouts", stats.acquireTimeouts());
        node.put("swapchainRecreations", stats.swapchainRecreations());
        node.put("width", stats.width());
        node.put("height", stats.height());
        node.put("renderingSuspended", stats.renderingSuspended());
        node.set("visibleInstanceStream", streamStatsNode(stats.visibleInstanceStream()));
        ArrayNode shadowStreams = node.putArray("shadowInstanceStreams");
        for(DebugRenderStats.InstanceStreamStats stream : stats.shadowInstanceStreams()) {
            shadowStreams.add(streamStatsNode(stream));
        }
        return node;
    }

    private ObjectNode streamStatsNode(DebugRenderStats.InstanceStreamStats stats) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("used", stats.used());
        node.put("capacity", stats.capacity());
        node.put("overflow", stats.overflow());
        node.put("saturated", stats.saturated());
        return node;
    }

    private ObjectNode requestNode(DebugRequestSnapshot snapshot) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("id", snapshot.id());
        node.put("type", commandTypeName(snapshot));
        snapshot.resourceName().ifPresent(resource -> node.put("resource", resource));
        node.put("status", snapshot.status().name().toLowerCase());
        node.put("createdAt", snapshot.createdAt().toString());
        snapshot.completedAt().ifPresent(completedAt -> node.put("completedAt", completedAt.toString()));
        snapshot.error().ifPresent(error -> node.put("error", error));
        ArrayNode outputFiles = node.putArray("outputFiles");
        for(String outputFile : snapshot.outputFiles()) {
            outputFiles.add(outputFile);
        }
        return node;
    }

    private static String commandTypeName(DebugRequestSnapshot snapshot) {
        return snapshot.type().name().toLowerCase().replace('_', '-');
    }

    private static Optional<String> outputName(Map<String, String> query) {
        return Optional.ofNullable(query.get("output"));
    }

    private static Map<String, Float> parseRendererParameters(Map<String, String> query) {
        if(query.isEmpty()) {
            throw new HttpStatusException(400, "bad-request", "At least one renderer parameter query value is required");
        }
        Map<String, Float> parameters = new HashMap<>();
        for(Map.Entry<String, String> entry : query.entrySet()) {
            float value;
            try {
                value = Float.parseFloat(entry.getValue());
            } catch(NumberFormatException e) {
                throw new HttpStatusException(400, "bad-request", entry.getKey() + " must be a finite number");
            }
            if(!Float.isFinite(value)) {
                throw new HttpStatusException(400, "bad-request", entry.getKey() + " must be a finite number");
            }
            parameters.put(entry.getKey(), value);
        }
        return parameters;
    }

    private static float parseHour(Map<String, String> query) {
        String value = query.get("hour");
        if(value == null || value.isBlank()) {
            throw new HttpStatusException(400, "bad-request", "Missing required query parameter: hour");
        }
        try {
            return Float.parseFloat(value);
        } catch(NumberFormatException e) {
            throw new HttpStatusException(400, "bad-request", "hour must be a finite number in the range [0, 24)");
        }
    }

    static boolean isLoopbackHostHeader(String hostHeader) {
        if(hostHeader == null) {
            return false;
        }
        String host = hostHeader.trim().toLowerCase(java.util.Locale.ROOT);
        if(host.isEmpty() || host.indexOf('/') >= 0 || host.indexOf('@') >= 0) {
            return false;
        }
        if(host.startsWith("[")) {
            int end = host.indexOf(']');
            if(end < 0) {
                return false;
            }
            String remainder = host.substring(end + 1);
            if(!remainder.isEmpty() && (!remainder.startsWith(":") || remainder.indexOf(':', 1) >= 0)) {
                return false;
            }
            host = host.substring(1, end);
        } else {
            int firstColon = host.indexOf(':');
            if(firstColon >= 0) {
                if(host.indexOf(':', firstColon + 1) >= 0) {
                    return false;
                }
                host = host.substring(0, firstColon);
            }
        }
        while(host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        return host.equals("127.0.0.1") || host.equals("localhost") || host.equals("::1");
    }

    private boolean isAuthorized(HttpExchange exchange) {
        String providedToken = exchange.getRequestHeaders().getFirst(TOKEN_HEADER);
        return providedToken != null && MessageDigest.isEqual(
            token.getBytes(StandardCharsets.UTF_8),
            providedToken.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static void drainRequestBody(HttpExchange exchange) throws IOException {
        try(InputStream input = exchange.getRequestBody()) {
            input.transferTo(OutputStream.nullOutputStream());
        }
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> query = new HashMap<>();
        if(rawQuery == null || rawQuery.isBlank()) {
            return query;
        }
        for(String pair : rawQuery.split("&")) {
            if(pair.isBlank()) {
                continue;
            }
            int separator = pair.indexOf('=');
            String rawKey = separator < 0 ? pair : pair.substring(0, separator);
            String rawValue = separator < 0 ? "" : pair.substring(separator + 1);
            String key = URLDecoder.decode(rawKey, StandardCharsets.UTF_8);
            String value = URLDecoder.decode(rawValue, StandardCharsets.UTF_8);
            if(query.putIfAbsent(key, value) != null) {
                throw new HttpStatusException(400, "bad-request", "Duplicate query parameter: " + key);
            }
        }
        return query;
    }

    private void sendHtml(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try(OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private static String loadDebugUiHtml() {
        try(InputStream input = HttpDebugServer.class.getResourceAsStream("/debug-ui.html")) {
            if(input == null) {
                throw new IllegalStateException("Missing debug UI resource /debug-ui.html");
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch(IOException e) {
            throw new IllegalStateException("Failed to load debug UI resource", e);
        }
    }

    private void sendJson(HttpExchange exchange, int status, ObjectNode body) throws IOException {
        byte[] bytes = objectMapper.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try(OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private void sendError(HttpExchange exchange, int status, String error, String message) throws IOException {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("error", error);
        body.put("message", message == null ? "" : message);
        sendJson(exchange, status, body);
    }

    private void sendErrorQuietly(HttpExchange exchange, int status, String error, String message) {
        try {
            sendError(exchange, status, error, message);
        } catch(IOException ignored) {
        }
    }

    private static final class HttpStatusException extends IllegalArgumentException {

        private final int status;
        private final String error;

        private HttpStatusException(int status, String error, String message) {
            super(message);
            this.status = status;
            this.error = error;
        }
    }
}
