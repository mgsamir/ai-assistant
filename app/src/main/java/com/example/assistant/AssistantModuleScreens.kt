package com.example.assistant

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

/** Reusable content for the main menu's Upgrades and Health Check pages. */
object AssistantModuleScreens {
    private val worker = Executors.newSingleThreadExecutor()

    fun upgrades(context: Context, manager: UpgradeManager, upgrader: GitHubUpgrader, refresh: () -> Unit): View {
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 16, 24, 16) }
        val scroll = ScrollView(context); val cards = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }; scroll.addView(cards); root.addView(scroll)
        fun render() {
            cards.removeAllViews()
            val quarantined = manager.quarantined()
            if (quarantined.isNotEmpty()) {
                cards.addView(TextView(context).apply {
                    text = "Quarantined -- learned from the internet, not yet reviewed"
                    textSize = 13f; setTextColor(Color.parseColor("#FFB020")); typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, dp(context, 4), 0, dp(context, 8))
                })
                quarantined.forEach { item ->
                    val card = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(16, 16, 16, 16); setBackgroundColor(0xff2a2410.toInt()) }
                    card.addView(TextView(context).apply {
                        text = richText(context, "${item.title}\nSource: ${item.source}\n\n${item.reason}\n\nWhat: ${item.description}\n\nRisk: ${item.risk}\n\nWhere: ${item.location}")
                        textSize = 15f; setTextColor(Color.parseColor("#E6E6EA")); setLinkTextColor(Color.parseColor("#6EA8FF"))
                        setLineSpacing(0f, 1.3f); setPadding(0, 0, 0, dp(context, 10))
                        movementMethod = android.text.method.LinkMovementMethod.getInstance()
                    })
                    val actions = LinearLayout(context).apply { gravity = Gravity.END }
                    actions.addView(Button(context).apply { text = "Deny"; setOnClickListener { manager.deny(item.id); render(); refresh() } })
                    // No "Approve / create PR" button here on purpose: a quarantined item cannot reach
                    // GitHubUpgrader at all. Only this tap -- a genuine on-screen button press -- moves
                    // it into the normal pending queue, where the usual Approve/Deny flow (and the
                    // Approval Gate on approve_upgrade) takes over exactly like a repo-scan proposal.
                    actions.addView(Button(context).apply { text = "Release for review"; setOnClickListener { manager.releaseFromQuarantine(item.id); render(); refresh() } })
                    card.addView(actions); cards.addView(card)
                }
            }
            val items = manager.pending()
            if (items.isEmpty() && quarantined.isEmpty()) cards.addView(TextView(context).apply { text = "No pending upgrades."; setTextColor(Color.WHITE) })
            items.forEach { item ->
                val card = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(16, 16, 16, 16); setBackgroundColor(0xff202027.toInt()) }
                card.addView(TextView(context).apply {
                    text = richText(context, "${item.title}\nSource: ${item.source}\n\n${item.reason}\n\nWhat: ${item.description}\n\nRisk: ${item.risk}\n\nWhere: ${item.location}")
                    textSize = 15f; setTextColor(Color.parseColor("#E6E6EA")); setLinkTextColor(Color.parseColor("#6EA8FF"))
                    setLineSpacing(0f, 1.3f); setPadding(0, 0, 0, dp(context, 10))
                    movementMethod = android.text.method.LinkMovementMethod.getInstance()
                })
                val actions = LinearLayout(context).apply { gravity = Gravity.END }
                actions.addView(Button(context).apply { text = "Deny"; setOnClickListener { manager.deny(item.id); render(); refresh() } })
                val approve = Button(context).apply { text = "Approve / create PR" }
                approve.setOnClickListener {
                    approve.isEnabled = false; approve.text = "Drafting reviewed patch…"
                    worker.execute {
                        val result = upgrader.draftAndApprove(item.id)
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            approve.isEnabled = true
                            approve.text = if (result.ok) "PR opened" else result.message
                            if (result.ok) { render(); refresh() }
                        }
                    }
                }
                actions.addView(approve); card.addView(actions); cards.addView(card)
            }
        }
        render(); return root
    }

    private val LABEL_RE = Regex("^(\\s*)([A-Z][A-Za-z ]{1,30}):")
    private val URL_RE = Regex("https?://[^\\s)]+")
    private val WARN_RE = Regex("could not be read|\\bRisk\\b")

    private fun dp(c: Context, v: Int): Int = (v * c.resources.displayMetrics.density).toInt()

    /**
     * Chat jaisa formatting: pehli line bada bold title, "Label:" bold aur rang mein, link tap karne par khulte hain,
     * bullet lines indent ke saath, aur chetavni wale shabd amber rang mein.
     */
    fun richText(context: Context, raw: String): CharSequence {
        val sb = android.text.SpannableStringBuilder()
        val lines = raw.split("\n")
        lines.forEachIndexed { idx, line ->
            val st = sb.length
            sb.append(line)
            val en = sb.length
            if (idx == 0 && line.isNotBlank()) {
                sb.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), st, en, 0)
                sb.setSpan(android.text.style.RelativeSizeSpan(1.12f), st, en, 0)
                sb.setSpan(android.text.style.ForegroundColorSpan(Color.WHITE), st, en, 0)
            }
            LABEL_RE.find(line)?.let { m ->
                val ls = st + m.groups[2]!!.range.first
                val le = st + m.groups[2]!!.range.last + 2 // label + ":"
                sb.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), ls, le, 0)
                sb.setSpan(android.text.style.ForegroundColorSpan(Color.parseColor("#8FB4FF")), ls, le, 0)
            }
            val trimmed = line.trimStart()
            if (trimmed.startsWith("\u2022") || trimmed.startsWith("- ")) {
                sb.setSpan(android.text.style.LeadingMarginSpan.Standard(dp(context, 4), dp(context, 18)), st, en, 0)
            }
            URL_RE.findAll(line).forEach { m ->
                sb.setSpan(android.text.style.URLSpan(m.value), st + m.range.first, st + m.range.last + 1, 0)
            }
            WARN_RE.findAll(line).forEach { m ->
                sb.setSpan(android.text.style.ForegroundColorSpan(Color.parseColor("#E0A030")), st + m.range.first, st + m.range.last + 1, 0)
            }
            if (idx < lines.lastIndex) sb.append("\n")
        }
        return sb
    }

    fun health(context: Context, report: SelfAuditor.Report): View = ScrollView(context).apply {
        addView(TextView(context).apply {
            text = richText(context, report.render()); textSize = 15f; setTextColor(Color.parseColor("#E6E6EA"))
            setLinkTextColor(Color.parseColor("#6EA8FF")); setLineSpacing(0f, 1.3f); setPadding(24, 16, 24, 16)
            movementMethod = android.text.method.LinkMovementMethod.getInstance()
        })
    }
}
