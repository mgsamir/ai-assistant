package com.example.assistant

import android.content.Context
import android.content.SharedPreferences

/**
 * Kill Switch: one flag the owner can flip from Settings to immediately stop every automation
 * path the assistant has. It is the single choke point for "is automation allowed right now",
 * wired into:
 *   - ToolShield.gate() -- every model/voice tool call (web_search, run_phone_command,
 *     approve_upgrade, send_sms, everything the model can invoke) is refused while active.
 *   - LearningWorker.doWork() -- the autonomous self-learning background job (reads the internet
 *     on its own schedule, not via a tool call at all) exits immediately while active.
 *   - GitHubUpgrader.draftAndApprove()/approveAndOpenPullRequest() -- self-upgrade execution is
 *     refused, even from a genuine Upgrades-screen tap, while active.
 *   - VtScan's background installed-app scan queue -- stops making VirusTotal network calls while
 *     active.
 *
 * It never re-implements or replaces any gate above it (SecurityManager's CONFIRM dialog, the
 * Approval Gate, the Learning & Memory quarantine, ToolShield's own rate limiting, etc. all still
 * apply too, unchanged) -- it is simply the one place that can override all of them at once to
 * OFF. Only a real on-screen Settings toggle tap may call set(); nothing in the app can turn
 * itself back on, and no tool/model call can flip this flag.
 */
object KillSwitch {
    private const val KEY = "kill_switch_active"

    @Volatile private var cached: Boolean? = null

    fun isActive(p: SharedPreferences): Boolean {
        cached?.let { return it }
        val v = p.getBoolean(KEY, false)
        cached = v
        return v
    }

    fun isActive(c: Context): Boolean = isActive(c.getSharedPreferences("p", Context.MODE_PRIVATE))

    /** Call ONLY from the owner's own on-screen Settings toggle tap. */
    fun set(p: SharedPreferences, active: Boolean) {
        p.edit().putBoolean(KEY, active).apply()
        cached = active
    }

    const val MESSAGE = "The Kill Switch is ON. All automation, tool calls, self-learning and " +
        "self-upgrade are stopped until the owner turns it off from Settings."
}
