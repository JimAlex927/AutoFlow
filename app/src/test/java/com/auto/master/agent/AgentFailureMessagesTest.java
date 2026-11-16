package com.auto.master.agent;

import org.junit.Test;
import static org.junit.Assert.*;

public class AgentFailureMessagesTest {
    @Test public void identifiesNetworkFailureWithoutEchoingSecrets() {
        assertTrue(AgentFailureMessages.connection(new java.net.SocketTimeoutException("sk-private")).contains("超时"));
        assertTrue(AgentFailureMessages.connection(new java.net.UnknownHostException("secret.host")).contains("域名"));
        assertTrue(AgentFailureMessages.connection(new javax.net.ssl.SSLException("key=private")).contains("证书"));
        assertFalse(AgentFailureMessages.connection(new RuntimeException("sk-private")).contains("sk-private"));
        assertFalse(AgentFailureMessages.storage(new Exception("sk-private")).contains("sk-private"));
    }
    @Test public void httpFailuresGiveActionableHints() {
        assertTrue(AgentModelClient.httpFailure(401).contains("Key"));
        assertTrue(AgentModelClient.httpFailure(404).contains("Base URL"));
        assertTrue(AgentModelClient.httpFailure(429).contains("额度"));
        assertTrue(AgentModelClient.httpFailure(500).contains("服务端"));
    }
}
