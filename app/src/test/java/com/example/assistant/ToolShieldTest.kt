package com.example.assistant

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolShieldTest {

    @After fun reset() = ToolShield.resetForTest()

    @Test fun unknownToolNameIsBlocked() {
        val v = ToolShield.gate("delete_everything")
        assertTrue("an unregistered tool must never be allowed", v is ToolShield.Verdict.UnknownTool)
    }

    @Test fun knownReadOnlyAndSensitiveToolsAreAllowedOnce() {
        assertEquals(ToolShield.Verdict.Allow, ToolShield.gate("get_weather"))
        assertEquals(ToolShield.Verdict.Allow, ToolShield.gate("run_phone_command"))
    }

    @Test fun sensitiveToolIsThrottledTighterThanGlobalCap() {
        // SENSITIVE_MAX_PER_MINUTE is 6: the 7th call to the same sensitive tool in a minute must
        // be refused even though the global cap (30) has plenty of room left.
        repeat(6) { n ->
            val v = ToolShield.gate("send_sms")
            assertTrue("call #$n should be allowed", v is ToolShield.Verdict.Allow)
        }
        val seventh = ToolShield.gate("send_sms")
        assertTrue(seventh is ToolShield.Verdict.RateLimited)
    }

    @Test fun perToolCapDoesNotBlockADifferentSensitiveTool() {
        repeat(6) { ToolShield.gate("send_sms") }
        // whatsapp_message has its own independent counter from send_sms.
        val v = ToolShield.gate("whatsapp_message")
        assertTrue(v is ToolShield.Verdict.Allow)
    }

    @Test fun globalCapBlocksEvenReadOnlyToolsOnceExceeded() {
        repeat(30) { n ->
            val v = ToolShield.gate("list_apps")
            assertTrue("call #$n should be allowed", v is ToolShield.Verdict.Allow)
        }
        val next = ToolShield.gate("list_apps")
        assertTrue(next is ToolShield.Verdict.RateLimited)
    }

    @Test fun everyToolAssistantDeclaresIsClassified() {
        // Keep in sync with the fn(...) names in Assistant.tools(); a tool missing from ToolShield's
        // registry would otherwise be silently refused as "unknown" even though it is a real tool.
        val declared = listOf(
            "open_app", "list_apps", "security_scan", "close_app", "set_alarm", "set_timer",
            "call_contact", "whatsapp_message", "send_sms", "flashlight", "get_weather",
            "web_search", "youtube_search", "show_on_earth", "open_settings", "remember", "forget",
            "set_incognito", "wake_screen", "stop_assistant", "health_check", "check_usage",
            "lab_run_command", "lab_check_web", "lab_scan_local", "get_news", "update_app",
            "repo_check_connection", "repo_list_repos", "repo_list_files", "repo_search_code",
            "repo_read_file", "repo_write_file", "repo_create", "repo_delete_file", "system_check",
            "shizuku_check", "shizuku_request_permission", "run_phone_command",
            "confirm_phone_command", "self_audit", "agent_task", "research_upgrades",
            "list_upgrades", "approve_upgrade", "deny_upgrade", "list_pending_sources",
            "approve_source", "deny_source", "threat_intel_lookup", "threat_intel_add_source"
        )
        declared.forEach { name ->
            val v = ToolShield.gate(name)
            assertTrue("\"$name\" must be classified, not refused as unknown", v !is ToolShield.Verdict.UnknownTool)
        }
    }
}
