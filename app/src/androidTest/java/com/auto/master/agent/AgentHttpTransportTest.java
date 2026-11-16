package com.auto.master.agent;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.InetAddress;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import static org.junit.Assert.*;

/** Loopback-only server with synthetic credentials. No paid provider or real user data. */
@RunWith(AndroidJUnit4.class)
public class AgentHttpTransportTest {
    @Test public void androidAllowsHttpChatCompletionsWithAuthorizationHeader() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(5000);
            Future<Boolean> received = worker.submit(() -> {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(5000);
                    BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                    String first = reader.readLine();
                    boolean authorization = false;
                    int length = 0;
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) {
                        if (line.equalsIgnoreCase("Authorization: Bearer regression-key-not-real")) authorization = true;
                        if (line.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) length = Integer.parseInt(line.substring(15).trim());
                    }
                    StringBuilder requestBody = new StringBuilder();
                    for (int count = 0; count < length; count++) {
                        int next = reader.read(); if (next < 0) break; requestBody.append((char) next);
                    }
                    String system = com.google.gson.JsonParser.parseString(requestBody.toString()).getAsJsonObject()
                            .getAsJsonArray("messages").get(0).getAsJsonObject().get("content").getAsString();
                    byte[] body = ("{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":"
                            + "\"{\\\"tool\\\":\\\"finish\\\",\\\"observation_id\\\":\\\"local-test\\\"}\"}}]}")
                            .getBytes(StandardCharsets.UTF_8);
                    OutputStream output = socket.getOutputStream();
                    output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                            + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    output.write(body);
                    output.flush();
                    return "POST /v1/chat/completions HTTP/1.1".equals(first) && authorization
                            && system.contains("Execution mode: FULL_ACCESS");
                }
            });
            AgentProfileStore.Profile profile = new AgentProfileStore.Profile();
            profile.baseUrl = "http://127.0.0.1:" + server.getLocalPort() + "/v1";
            profile.model = "regression-model";
            profile.apiKey = "regression-key-not-real";
            try (AgentModelClient client = new AgentModelClient(profile, () -> 0L, true)) {
                AgentEngine.Action action = client.decide("test", new AgentEngine.Observation("local-test", "s", "{}", null),
                        java.util.Collections.emptyList());
                action.validate("local-test");
                assertEquals("finish", action.tool);
            }
            assertTrue("HTTP request should use the configured path and synthetic authorization", received.get(5, TimeUnit.SECONDS));
        } finally { worker.shutdownNow(); }
    }
}
