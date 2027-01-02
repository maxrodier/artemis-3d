package ca.artemis.debug.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ca.artemis.debug.DebugCommand;
import ca.artemis.debug.DebugCommandCenter;
import ca.artemis.debug.DebugControlContext;
import ca.artemis.debug.DebugRenderStats;
import ca.artemis.debug.DebugRequestSnapshot;
import ca.artemis.debug.DebugResourceInfo;

class HttpDebugServerTest {

    private static final String TOKEN = "test-token";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private FakeDebugControlContext context;
    private HttpDebugServer server;
    private HttpClient client;
    private String baseUri;

    @BeforeEach
    void startServer() throws IOException {
        context = new FakeDebugControlContext();
        server = new HttpDebugServer(context, 0, TOKEN);
        server.start();
        client = HttpClient.newHttpClient();
        baseUri = "http://127.0.0.1:" + server.getPort() + HttpDebugServer.API_ROOT;
    }

    @AfterEach
    void stopServer() {
        server.close();
    }

    @Test
    void servesControlPageWithoutTokenButDoesNotExposeToken() throws Exception {
        HttpResponse<String> response = send(request("").build());

        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("Artemis Debug Control"));
        assertTrue(response.body().contains("/time-of-day"));
        assertTrue(response.body().contains("Exposure adaptation"));
        assertTrue(!response.body().contains(TOKEN));
    }

    @Test
    void controlPageIsAlsoAvailableAtUiPath() throws Exception {
        HttpResponse<String> response = send(request("/ui").build());

        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("Debug token"));
    }

    @Test
    void rejectsRequestsWithoutToken() throws Exception {
        HttpResponse<String> response = send(request("/resources").build());

        assertEquals(401, response.statusCode());
        assertTrue(response.body().contains("unauthorized"));
    }

    @Test
    void rejectsNonLoopbackHostHeadersBeforeAuthentication() throws Exception {
        String response = rawGet("/resources", "evil.example");

        assertTrue(response.startsWith("HTTP/1.1 403"), response);
        assertTrue(response.contains("invalid-host"), response);
    }

    @Test
    void acceptsLoopbackHostHeaders() throws Exception {
        String localhost = rawGet("/resources", "localhost:" + server.getPort());
        String numeric = rawGet("/resources", "127.0.0.1:" + server.getPort());

        assertTrue(localhost.startsWith("HTTP/1.1 401"), localhost);
        assertTrue(numeric.startsWith("HTTP/1.1 401"), numeric);
    }

    @Test
    void loopbackHostParserHandlesPortsDotsAndIpv6Loopback() {
        assertTrue(HttpDebugServer.isLoopbackHostHeader("localhost."));
        assertTrue(HttpDebugServer.isLoopbackHostHeader("127.0.0.1:43111"));
        assertTrue(HttpDebugServer.isLoopbackHostHeader("[::1]"));
        assertTrue(HttpDebugServer.isLoopbackHostHeader("[::1]:43111"));
        assertTrue(!HttpDebugServer.isLoopbackHostHeader("[::1"));
        assertTrue(!HttpDebugServer.isLoopbackHostHeader("[::1]extra"));
        assertTrue(!HttpDebugServer.isLoopbackHostHeader("127.0.0.1:80:90"));
    }

    @Test
    void returnsRegisteredResources() throws Exception {
        HttpResponse<String> response = send(authorized(request("/resources")).build());

        assertEquals(200, response.statusCode());
        JsonNode resources = objectMapper.readTree(response.body()).get("resources");
        assertEquals("swapchain.framebuffer", resources.get(0).get("name").asText());
        assertEquals("framebuffer", resources.get(0).get("kind").asText());
        assertEquals("sprite.vertex[0]", resources.get(1).get("name").asText());
        assertEquals(0, resources.get(1).get("frameInFlightIndex").asInt());
    }

    @Test
    void framebufferCaptureReturnsAcceptedRequestThatCanBePolled() throws Exception {
        HttpResponse<String> response = send(authorized(request("/framebuffer/capture").POST(HttpRequest.BodyPublishers.noBody())).build());

        assertEquals(202, response.statusCode());
        JsonNode created = objectMapper.readTree(response.body());
        assertEquals("pending", created.get("status").asText());
        assertEquals("capture-framebuffer", created.get("type").asText());

        String id = created.get("id").asText();
        HttpResponse<String> pendingResponse = send(authorized(request("/requests/" + id)).build());
        assertEquals(200, pendingResponse.statusCode());
        assertEquals("pending", objectMapper.readTree(pendingResponse.body()).get("status").asText());

        DebugCommandCenter.PendingCommand pending = context.commandCenter.poll().orElseThrow();
        pending.complete(List.of("/tmp/frame.png"));

        HttpResponse<String> completedResponse = send(authorized(request("/requests/" + id)).build());
        JsonNode completed = objectMapper.readTree(completedResponse.body());
        assertEquals("completed", completed.get("status").asText());
        assertEquals("/tmp/frame.png", completed.get("outputFiles").get(0).asText());
    }

    @Test
    void bufferDumpUsesDecodedResourceNameAndOutputQuery() throws Exception {
        HttpResponse<String> response = send(authorized(request("/buffers/sprite.vertex%5B0%5D/dump?output=vertices.bin")
            .POST(HttpRequest.BodyPublishers.noBody())).build());

        assertEquals(202, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());
        assertEquals("sprite.vertex[0]", body.get("resource").asText());
        DebugCommandCenter.PendingCommand pending = context.commandCenter.poll().orElseThrow();
        assertEquals(Optional.of("vertices.bin"), pending.command().outputName());
    }

    @Test
    void unknownBufferReturnsNotFound() throws Exception {
        HttpResponse<String> response = send(authorized(request("/buffers/missing.buffer/dump")
            .POST(HttpRequest.BodyPublishers.noBody())).build());

        assertEquals(404, response.statusCode());
    }

    @Test
    void invalidOutputNameIsRejectedBeforeSubmission() throws Exception {
        int initialRequestCount = context.submittedCount;
        HttpResponse<String> response = send(authorized(request("/framebuffer/capture?output=../frame.png")
            .POST(HttpRequest.BodyPublishers.noBody())).build());

        assertEquals(400, response.statusCode());
        assertEquals(initialRequestCount, context.submittedCount);
    }

    @Test
    void duplicateOutputParametersAreRejected() throws Exception {
        HttpResponse<String> response = send(authorized(request("/framebuffer/capture?output=a.png&output=b.png")
            .POST(HttpRequest.BodyPublishers.noBody())).build());

        assertEquals(400, response.statusCode());
    }

    @Test
    void returnsRendererStats() throws Exception {
        HttpResponse<String> response = send(authorized(request("/stats")).build());

        assertEquals(200, response.statusCode());
        JsonNode stats = objectMapper.readTree(response.body());
        assertEquals(12, stats.get("renderedFrames").asLong());
        assertEquals(800, stats.get("width").asInt());
        assertEquals(false, stats.get("renderingSuspended").asBoolean());
        assertEquals(0, stats.get("visibleInstanceStream").get("capacity").asInt());
        assertEquals(0, stats.get("shadowInstanceStreams").size());
    }


    @Test
    void returnsRendererParameters() throws Exception {
        HttpResponse<String> response = send(authorized(request("/parameters")).build());

        assertEquals(200, response.statusCode());
        JsonNode parameters = objectMapper.readTree(response.body()).get("parameters");
        assertEquals(1.5f, (float) parameters.get("artemis.exposureBrightenStops").asDouble(), 0.001f);
        assertEquals(0.6f, (float) parameters.get("artemis.exposureDarkenSeconds").asDouble(), 0.001f);
    }

    @Test
    void rendererParametersSubmitImmutableNumericCommand() throws Exception {
        HttpResponse<String> response = send(authorized(request(
            "/parameters?artemis.exposureBrightenStops=0.75&artemis.exposureDarkenSeconds=2.5")
            .POST(HttpRequest.BodyPublishers.noBody())).build());

        assertEquals(202, response.statusCode());
        assertEquals("set-renderer-parameters", objectMapper.readTree(response.body()).get("type").asText());
        DebugCommandCenter.PendingCommand pending = context.commandCenter.poll().orElseThrow();
        assertEquals(0.75f, pending.command().numericValues().get("artemis.exposureBrightenStops"));
        assertEquals(2.5f, pending.command().numericValues().get("artemis.exposureDarkenSeconds"));
    }

    @Test
    void rendererParametersRejectMissingOrNonNumericValuesBeforeSubmission() throws Exception {
        int initialRequestCount = context.submittedCount;

        assertEquals(400, send(authorized(request("/parameters")
            .POST(HttpRequest.BodyPublishers.noBody())).build()).statusCode());
        assertEquals(400, send(authorized(request("/parameters?artemis.exposureBrightenStops=never")
            .POST(HttpRequest.BodyPublishers.noBody())).build()).statusCode());
        assertEquals(400, send(authorized(request("/parameters?artemis.exposureBrightenStops=NaN")
            .POST(HttpRequest.BodyPublishers.noBody())).build()).statusCode());
        assertEquals(initialRequestCount, context.submittedCount);
    }

    @Test
    void timeOfDaySubmitsNumericHourCommand() throws Exception {
        HttpResponse<String> response = send(authorized(request("/time-of-day?hour=12")
            .POST(HttpRequest.BodyPublishers.noBody())).build());

        assertEquals(202, response.statusCode());
        assertEquals("set-time-of-day", objectMapper.readTree(response.body()).get("type").asText());
        DebugCommandCenter.PendingCommand pending = context.commandCenter.poll().orElseThrow();
        assertEquals(Optional.of(12f), pending.command().numericValue());
    }

    @Test
    void timeOfDayRejectsMissingOrInvalidHourBeforeSubmission() throws Exception {
        int initialRequestCount = context.submittedCount;

        assertEquals(400, send(authorized(request("/time-of-day")
            .POST(HttpRequest.BodyPublishers.noBody())).build()).statusCode());
        assertEquals(400, send(authorized(request("/time-of-day?hour=never")
            .POST(HttpRequest.BodyPublishers.noBody())).build()).statusCode());
        assertEquals(400, send(authorized(request("/time-of-day?hour=24")
            .POST(HttpRequest.BodyPublishers.noBody())).build()).statusCode());
        assertEquals(initialRequestCount, context.submittedCount);
    }

    @Test
    void unknownEndpointsReturnNotFound() throws Exception {
        HttpResponse<String> response = send(authorized(request("/missing")).build());

        assertEquals(404, response.statusCode());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(baseUri + path));
    }

    private static HttpRequest.Builder authorized(HttpRequest.Builder builder) {
        return builder.header(HttpDebugServer.TOKEN_HEADER, TOKEN);
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String rawGet(String path, String hostHeader) throws IOException {
        try(Socket socket = new Socket("127.0.0.1", server.getPort())) {
            String request = "GET " + HttpDebugServer.API_ROOT + path + " HTTP/1.1\r\n"
                + "Host: " + hostHeader + "\r\n"
                + "Connection: close\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static final class FakeDebugControlContext implements DebugControlContext {

        private final DebugCommandCenter commandCenter = new DebugCommandCenter();
        private final List<DebugResourceInfo> resources = List.of(
            DebugResourceInfo.framebuffer("swapchain.framebuffer"),
            new DebugResourceInfo("sprite.vertex[0]", DebugResourceInfo.Kind.BUFFER, 128, 32, OptionalInt.of(0), true)
        );
        private int submittedCount;

        @Override
        public DebugRequestSnapshot submit(DebugCommand command) {
            submittedCount++;
            return commandCenter.submit(command);
        }

        @Override
        public Optional<DebugRequestSnapshot> getRequest(String id) {
            return commandCenter.getRequest(id);
        }

        @Override
        public List<DebugResourceInfo> listResources() {
            return resources;
        }

        @Override
        public DebugRenderStats getRenderStats() {
            return new DebugRenderStats(12, 12, 12, 0, 1, 800, 600, false);
        }

        @Override
        public Map<String, Float> getRendererParameters() {
            return Map.of(
                "artemis.exposureBrightenStops", 1.5f,
                "artemis.exposureDarkenStops", 1.5f,
                "artemis.exposureBrightenSeconds", 1.5f,
                "artemis.exposureDarkenSeconds", 0.6f
            );
        }
    }
}
