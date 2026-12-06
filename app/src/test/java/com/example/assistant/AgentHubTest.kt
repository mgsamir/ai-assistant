package com.example.assistant

import org.junit.Assert.assertEquals
import org.junit.Test

class AgentHubTest {
    @Test fun securityOnlyRequestGoesToSecurityAgent() {
        assertEquals(AgentHub.Which.SECURITY, AgentHub.classify("check my phone for malware"))
        assertEquals(AgentHub.Which.SECURITY, AgentHub.classify("run a security audit"))
    }
    @Test fun linuxOnlyRequestGoesToLinuxAgent() {
        assertEquals(AgentHub.Which.LINUX, AgentHub.classify("how much battery is left"))
        assertEquals(AgentHub.Which.LINUX, AgentHub.classify("run df -h"))
    }
    @Test fun requestTouchingBothAreasGoesToBothAgents() {
        assertEquals(AgentHub.Which.BOTH, AgentHub.classify("check for malware and also my network status"))
    }
    @Test fun vagueRequestRunsOnlyTheLinuxAgentNeverTheSecurityScan() {
        listOf("help me with my phone", "what's going on", "kuch check karo", "").forEach {
            assertEquals("\"$it\"", AgentHub.Which.LINUX, AgentHub.classify(it))
        }
    }
    @Test fun securityScanRunsOnlyWithASecurityKeyword() {
        assertEquals(AgentHub.Which.SECURITY, AgentHub.classify("is this app a scam"))
        assertEquals(AgentHub.Which.SECURITY, AgentHub.classify("any phishing links on my phone"))
    }
    @Test fun mergedTextLabelsEachAgentWhenMoreThanOneAnswered() {
        val result = AgentHub.TaskResult(listOf(
            AgentHub.AgentReply("Security Agent", "🛡️", "no threats found"),
            AgentHub.AgentReply("Linux Agent", "🐧", "battery 80%")
        ))
        val merged = result.merged()
        assertEquals(true, merged.contains("Security Agent"))
        assertEquals(true, merged.contains("Linux Agent"))
    }
    @Test fun singleAgentReplyIsReturnedPlain() {
        val result = AgentHub.TaskResult(listOf(AgentHub.AgentReply("Linux Agent", "🐧", "battery 80%")))
        assertEquals("battery 80%", result.merged())
    }
}
