package com.example.assistant

import android.content.SharedPreferences

// Gemini/ChatGPT-style tool-calling plugin registry.
// Assistant.kt ke tools() mein jitne bhi function_declarations hain (open_app, web_search,
// call_contact, repo_read_file, waghera), unme se har ek yahan ek "plugin" ke roop mein list hua
// hai -- Customize > Plugins screen se on/off kiya ja sakta hai. OFF matlab: Assistant.kt ka
// tools() us function ko Gemini ko bhejta hi nahi, isliye model us tool ko kabhi call nahi karega.
// Naya tool banate waqt sirf yahan ek line add karo aur Assistant.kt ke tools() mein us naam se
// fn(...) already hona chahiye -- dono jagah ka "name" field exactly match hona zaroori hai.
// Default sab ON hain, taaki purana behavior kisi ke liye bina bataye na badle.
object Plugins {

    data class Def(val id: String, val label: String, val emoji: String, val group: String)

    // group order yahan jo hai, UI mein wahi order dikhega
    val GROUPS = listOf(
        "Phone & apps", "Calling & messages", "Device & monitoring", "Internet & info",
        "Memory", "Assistant control", "Security", "Lab (your PC)", "Code / GitHub", "Upgrades"
    )

    val all: List<Def> = listOf(
        Def("open_app", "Open app", "📱", "Phone & apps"),
        Def("list_apps", "List installed apps", "📋", "Phone & apps"),
        Def("close_app", "Close app", "✖️", "Phone & apps"),
        Def("set_alarm", "Set alarm", "⏰", "Phone & apps"),
        Def("set_timer", "Set timer", "⏱️", "Phone & apps"),

        Def("call_contact", "Make a call", "📞", "Calling & messages"),
        Def("whatsapp_message", "Send WhatsApp message", "💬", "Calling & messages"),
        Def("send_sms", "Send SMS", "✉️", "Calling & messages"),

        Def("flashlight", "Flashlight", "🔦", "Device & monitoring"),
        Def("wake_screen", "Wake screen", "📟", "Device & monitoring"),
        Def("open_settings", "Open phone settings", "⚙️", "Device & monitoring"),
        Def("system_check", "Battery / wifi / storage check", "🔋", "Device & monitoring"),
        Def("shizuku_check", "Shizuku deep phone check", "🔬", "Device & monitoring"),
        Def("shizuku_request_permission", "Ask Shizuku permission", "🔐", "Device & monitoring"),
        Def("run_phone_command", "Run allow-listed phone command", "💻", "Device & monitoring"),
        Def("confirm_phone_command", "Confirm a pending phone command", "✅", "Device & monitoring"),

        Def("get_weather", "Weather", "🌤️", "Internet & info"),
        Def("web_search", "Web search", "🔎", "Internet & info"),
        Def("youtube_search", "YouTube search", "▶️", "Internet & info"),
        Def("show_on_earth", "Show place on map", "🌍", "Internet & info"),
        Def("get_news", "News headlines", "📰", "Internet & info"),

        Def("remember", "Remember something", "🧠", "Memory"),
        Def("forget", "Forget something", "🗑️", "Memory"),

        Def("set_incognito", "Incognito mode", "🕶️", "Assistant control"),
        Def("stop_assistant", "Stop assistant", "⏹️", "Assistant control"),
        Def("health_check", "Health check (keys/backends)", "❤️", "Assistant control"),
        Def("check_usage", "Check free-tier usage", "📊", "Assistant control"),

        Def("security_scan", "Security / virus scan", "🛡️", "Security"),
        Def("self_audit", "Self-audit own code", "🔍", "Security"),
        Def("agent_task", "Security / Linux specialist agent", "🕵️", "Security"),
        Def("threat_intel_lookup", "Threat intel library lookup", "📚", "Security"),
        Def("threat_intel_add_source", "Add threat intel source", "🔗", "Security"),

        Def("lab_run_command", "Run command on lab PC", "🖥️", "Lab (your PC)"),
        Def("lab_check_web", "Check a website (via lab)", "🌐", "Lab (your PC)"),
        Def("lab_scan_local", "Scan lab PC's own ports", "🔒", "Lab (your PC)"),

        Def("update_app", "Build & update this app", "🔄", "Code / GitHub"),
        Def("repo_check_connection", "Check GitHub connection", "🔗", "Code / GitHub"),
        Def("repo_list_repos", "List GitHub repos", "📁", "Code / GitHub"),
        Def("repo_list_files", "List files in a repo", "📄", "Code / GitHub"),
        Def("repo_search_code", "Search code in a repo", "🔎", "Code / GitHub"),
        Def("repo_read_file", "Read a file from a repo", "📖", "Code / GitHub"),
        Def("repo_write_file", "Write a file to a repo", "✏️", "Code / GitHub"),
        Def("repo_create", "Create a new repo", "➕", "Code / GitHub"),
        Def("repo_delete_file", "Delete a file from a repo", "🗑️", "Code / GitHub"),

        Def("research_upgrades", "Research upgrades online", "🔭", "Upgrades"),
        Def("list_upgrades", "List pending upgrades", "📋", "Upgrades"),
        Def("approve_upgrade", "Approve an upgrade", "✅", "Upgrades"),
        Def("deny_upgrade", "Deny an upgrade", "❌", "Upgrades"),
        Def("list_pending_sources", "List pending learning sources", "📋", "Upgrades"),
        Def("approve_source", "Approve a learning source", "✅", "Upgrades"),
        Def("deny_source", "Deny a learning source", "❌", "Upgrades")
    )

    private const val PREF_PREFIX = "plugin_"

    // Assistant.kt ke tools() se call hota hai har function_declaration bhejne se pehle
    fun isOn(p: SharedPreferences, toolName: String): Boolean = p.getBoolean(PREF_PREFIX + toolName, true)

    fun setOn(p: SharedPreferences, toolName: String, on: Boolean) {
        p.edit().putBoolean(PREF_PREFIX + toolName, on).apply()
    }

    fun grouped(): List<Pair<String, List<Def>>> =
        GROUPS.map { g -> g to all.filter { it.group == g } }.filter { it.second.isNotEmpty() }

    fun enabledCount(p: SharedPreferences): Int = all.count { isOn(p, it.id) }
}
