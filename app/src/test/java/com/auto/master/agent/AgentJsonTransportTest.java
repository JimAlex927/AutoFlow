package com.auto.master.agent;

import com.google.gson.*;
import org.junit.Test;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

/** Real HTTP to loopback only, with no key or provider calls. */
public class AgentJsonTransportTest {
    private String line(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        for (int i = 0; i < 16000; i++) {
            int b = input.read(); if (b == -1 || b == '\n') return output.toString("US-ASCII").trim();
            output.write(b);
        }
        throw new IOException("header too long");
    }
    private List<JsonObject> serve(ServerSocket server, int[] statuses, String[] responses) throws Exception {
        List<JsonObject> requests = new ArrayList<>();
        for (int i = 0; i < statuses.length; i++) try (Socket socket = server.accept()) {
            socket.setSoTimeout(5000); InputStream input = socket.getInputStream();
            assertTrue(line(input).startsWith("POST /v1/chat/completions"));
            int length = 0;
            for (String header = line(input); !header.isEmpty(); header = line(input)) {
                if (header.toLowerCase(Locale.ROOT).startsWith("content-length:")) length = Integer.parseInt(header.substring(15).trim());
            }
            assertTrue(length > 0 && length < 100000);
            byte[] bytes = new byte[length]; int offset = 0;
            while (offset < length) { int count = input.read(bytes, offset, length - offset); if (count < 0) throw new EOFException(); offset += count; }
            requests.add(JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject());
            byte[] body = responses[i].getBytes(StandardCharsets.UTF_8);
            OutputStream output = socket.getOutputStream();
            output.write(("HTTP/1.1 " + statuses[i] + " Test\r\nContent-Type: application/json\r\nContent-Length: "
                    + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            output.write(body); output.flush();
        }
        return requests;
    }
    private String valid() {
        JsonObject message = new JsonObject(); message.addProperty("content", "{\"tool\":\"finish\",\"observation_id\":\"o1\"}");
        JsonObject choice = new JsonObject(); choice.add("message", message); choice.addProperty("finish_reason", "stop");
        JsonArray choices = new JsonArray(); choices.add(choice); JsonObject response = new JsonObject(); response.add("choices", choices); return response.toString();
    }
    @Test public void explicitUnsupportedJsonModeFallsBackOnceAndRemembersForThisClient() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(5000);
            Future<List<JsonObject>> received = worker.submit(() -> serve(server, new int[]{400, 400, 200, 200},
                    new String[]{"{\"error\":\"tools is not supported\"}", "{\"error\":{\"message\":\"response_format is not supported\"}}", valid(), valid()}));
            AgentProfileStore.Profile profile = new AgentProfileStore.Profile(); profile.baseUrl = "http://127.0.0.1:" + server.getLocalPort() + "/v1";
            try (AgentModelClient client = new AgentModelClient(profile, () -> 0L)) {
                for (int i = 0; i < 2; i++) assertEquals("finish", client.decide("test", new AgentEngine.Observation("o1", "s", "{}", null), Collections.emptyList()).tool);
            }
            List<JsonObject> requests = received.get(5, TimeUnit.SECONDS);
            assertTrue(requests.get(0).has("tools")); assertFalse(requests.get(0).has("response_format"));
            assertEquals("json_object", requests.get(1).getAsJsonObject("response_format").get("type").getAsString());
            assertFalse(requests.get(1).has("tools"));
            assertFalse(requests.get(2).has("response_format")); assertFalse(requests.get(3).has("response_format"));
        } finally { worker.shutdownNow(); }
    }
    @Test public void unrelatedHttpErrorOrMalformedSuccessNeverTriggersTransportFallback() throws Exception {
        for (int status : new int[]{400, 401, 429, 200}) {
            ExecutorService worker = Executors.newSingleThreadExecutor();
            try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
                server.setSoTimeout(5000);
                Future<List<JsonObject>> received = worker.submit(() -> serve(server, new int[]{status}, new String[]{"{\"error\":\"invalid request\"}"}));
                AgentProfileStore.Profile profile = new AgentProfileStore.Profile(); profile.baseUrl = "http://127.0.0.1:" + server.getLocalPort() + "/v1";
                try (AgentModelClient client = new AgentModelClient(profile, () -> 0L)) {
                    try { client.decide("test", new AgentEngine.Observation("o1", "s", "{}", null), Collections.emptyList()); fail(); }
                    catch (AgentEngine.AgentFailure expected) { assertEquals(status == 200, expected instanceof AgentEngine.ProtocolFailure); }
                }
                assertEquals(1, received.get(5, TimeUnit.SECONDS).size());
            } finally { worker.shutdownNow(); }
        }
    }
    @Test public void nativeTransportRequestsOneFunctionAndParsesItsArguments() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(5000);
            JsonObject function = new JsonObject(); function.addProperty("name", "device_action");
            function.addProperty("arguments", "{\"tool\":\"finish\",\"observation_id\":\"o1\"}");
            JsonObject call = new JsonObject(); call.addProperty("type", "function"); call.addProperty("id", "c1"); call.add("function", function);
            JsonArray calls = new JsonArray(); calls.add(call);
            JsonObject response = JsonParser.parseString(valid()).getAsJsonObject();
            JsonObject choice = response.getAsJsonArray("choices").get(0).getAsJsonObject();
            choice.addProperty("finish_reason", "tool_calls");
            choice.getAsJsonObject("message").add("tool_calls", calls);
            choice.getAsJsonObject("message").add("content", JsonNull.INSTANCE);
            Future<List<JsonObject>> received = worker.submit(() -> serve(server, new int[]{200}, new String[]{response.toString()}));
            AgentProfileStore.Profile profile = new AgentProfileStore.Profile(); profile.baseUrl = "http://127.0.0.1:" + server.getLocalPort() + "/v1";
            try (AgentModelClient client = new AgentModelClient(profile, () -> 0L)) {
                AgentEngine.Action action = client.decide("test", new AgentEngine.Observation("o1", "s", "{}", null), Collections.emptyList());
                action.validate("o1"); assertEquals("finish", action.tool);
            }
            JsonObject request = received.get(5, TimeUnit.SECONDS).get(0);
            assertEquals(1, request.getAsJsonArray("tools").size());
            assertFalse(request.get("parallel_tool_calls").getAsBoolean());
            assertFalse(request.has("response_format"));
            assertTrue(request.getAsJsonArray("messages").get(0).getAsJsonObject().get("content").getAsString().contains("Call device_action exactly once"));
        } finally { worker.shutdownNow(); }
    }
}
