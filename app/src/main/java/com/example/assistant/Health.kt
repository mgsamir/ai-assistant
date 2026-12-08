package com.example.assistant

import android.content.SharedPreferences

// Saari API keys/connections ek saath check karo: kaunsi set hai, kaunsi nahi, aur jahan
// bina quota kharch kiye live check mumkin hai (GitHub) wahan asli connectivity bhi.
object Health {
    fun check(p: SharedPreferences): String {
        val lines = ArrayList<String>()
        fun row(label: String, ok: Boolean, note: String = "") {
            lines.add((if (ok) "OK" else "MISSING") + " - $label" + (if (note.isNotBlank()) " ($note)" else ""))
        }
        row("Gemini key", Keys.get(p).isNotBlank())
        row("Groq key", Extra.groq.isNotBlank())
        row("OpenRouter key", Extra.openrouter.isNotBlank())
        row("Brave search key", Extra.brave.isNotBlank())
        row("News key (GNews/NewsData)", Extra.gnews.isNotBlank() || Extra.newsdata.isNotBlank())
        row("Pollinations key (optional)", Extra.polli.isNotBlank())
        val gh = GitHub.checkConnection(p)
        row("GitHub (coding assistant)", gh.ok, gh.text)
        val labUrl = p.getString("lab_url", "") ?: ""
        val labSecret = p.getString("lab_secret", "") ?: ""
        if (labUrl.isBlank() || labSecret.isBlank()) row("Lab backend", false, "URL/secret not set. Optional; only needed for a PC/lab machine")
        else row("Lab backend", true, "URL and secret are set. Say 'scan localhost' to test it")
        // Optional: not counted in "missing" below, since most users won't have Shizuku installed.
        val shz = ShizukuReader.status()
        lines.add((if (shz == "ok") "OK" else "OPTIONAL") + " - Shizuku (deeper battery/storage/app checks)" + (if (shz != "ok") " ($shz)" else ""))

        val missing = lines.count { it.startsWith("MISSING") }
        val head = if (missing == 0) "Everything is set up. No problems found.\n\n" else "$missing item(s) not set up. See below.\n\n"
        return head + lines.joinToString("\n") { "- $it" }
    }
}
