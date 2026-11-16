package com.auto.master.agent;

import org.junit.Test;
import static org.junit.Assert.*;

public class AgentProfileStoreTest {
    @Test public void buildsCompatibleEndpoint() {
        assertEquals("https://example.com/v1/chat/completions", AgentProfileStore.endpoint("https://example.com/v1/"));
        assertEquals("https://example.com/chat/completions", AgentProfileStore.endpoint("https://example.com/chat/completions"));
        assertEquals("http://192.168.1.2:8000/v1/chat/completions", AgentProfileStore.endpoint("http://192.168.1.2:8000/v1/"));
        assertEquals("http://localhost:11434/v1/chat/completions", AgentProfileStore.endpoint("http://localhost:11434/v1"));
        assertEquals("http://[::1]:8000/v1/chat/completions", AgentProfileStore.endpoint("http://[::1]:8000/v1"));
    }
    @Test public void rejectsUnsupportedSchemesAndCredentialsInUrl() {
        for (String value : new String[]{"ftp://example.com/v1", "https://key@example.com/v1", "http://key@example.com/v1",
                "https://example.com/v1?key=secret", "https://example.com/v1#fragment", "file:///tmp"}) {
            try { AgentProfileStore.endpoint(value); fail(value); }
            catch (IllegalArgumentException expected) { /* Credentials must not enter logs or redirects. */ }
        }
    }
}
