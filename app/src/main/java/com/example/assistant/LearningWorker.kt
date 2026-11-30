package com.example.assistant

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Public sources the assistant studies by itself. All are open feeds -- no API key, no daily quota.
 * The brain decides which items are worth keeping; the user never has to send anything.
 */
object LearningSources {
    data class Source(val name: String, val url: String, val topic: String)

    val all = listOf(
        // Security news and advisories
        Source("The Hacker News", "https://feeds.feedburner.com/TheHackersNews", "cybersecurity"),
        Source("BleepingComputer", "https://www.bleepingcomputer.com/feed/", "cybersecurity"),
        Source("CISA advisories", "https://www.cisa.gov/cybersecurity-advisories/all.xml", "cybersecurity"),
        // Linux and Android
        Source("LWN", "https://lwn.net/headlines/rss", "linux"),
        Source("Android Developers Blog", "https://android-developers.googleblog.com/feeds/posts/default", "android"),
        // AI models and open-source tools
        Source("Hugging Face Blog", "https://huggingface.co/blog/feed.xml", "ai models"),
        Source("arXiv AI", "https://rss.arxiv.org/rss/cs.AI", "ai research"),
        Source("Ollama releases", "https://github.com/ollama/ollama/releases.atom", "ai tools"),
        Source("llama.cpp releases", "https://github.com/ggml-org/llama.cpp/releases.atom", "ai tools"),
        Source("LiteRT-LM releases", "https://github.com/google-ai-edge/LiteRT-LM/releases.atom", "on-device ai"),
        // Coding and general tech
        Source("GitHub Blog", "https://github.blog/feed/", "coding"),
        Source("Hacker News", "https://hnrss.org/frontpage", "tech"),
        // YouTube tutorials (read through their public captions)
        Source("Fireship (YouTube)", "https://www.youtube.com/feeds/videos.xml?channel_id=UCsBjURrPoezykLs9EqgamOA", "coding"),
        Source("NetworkChuck (YouTube)", "https://www.youtube.com/feeds/videos.xml?channel_id=UC9x0AN7BWHpCDHSm9NiJFJQ", "networking")
    )
}

object LearningScheduler {
    private const val NIGHTLY = "self_learning"
    private const val NOW = "self_learning_now"

    /** Once a day, only while the phone is charging and online (Wi-Fi or mobile data), with battery not low (in practice: at night). */
    fun ensure(c: Context) {
        try {
            val constraints = Constraints.Builder()
                .setRequiresCharging(true)
                .setRequiredNetworkType(NetworkType.CONNECTED) // mobile data is fine; owner has no Wi-Fi
                .setRequiresBatteryNotLow(true)
                .build()
            val req = PeriodicWorkRequestBuilder<LearningWorker>(1, TimeUnit.DAYS).setConstraints(constraints).build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork(NIGHTLY, ExistingPeriodicWorkPolicy.KEEP, req)
        } catch (e: Exception) { android.util.Log.e("Learning", "Schedule failed", e) }
    }

    /** Manual "Learn now" from the Learning screen (still needs an internet connection). */
    fun runNow(c: Context) {
        val req = OneTimeWorkRequestBuilder<LearningWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(c).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, req)
    }
}

/** Phone notification when the assistant has an upgrade ready for approval. */
object UpgradeNotifier {
    private const val CHANNEL = "upgrades"

    fun notify(c: Context, u: MemoryManager.Upgrade) {
        try {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Upgrades", NotificationManager.IMPORTANCE_DEFAULT))
            val open = Intent(c, MainActivity::class.java).putExtra("open", "upgrades")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
            val pi = PendingIntent.getActivity(c, 7001, open, flags)
            val b = if (Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(c, CHANNEL) else android.app.Notification.Builder(c)
            b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Upgrade ready for review")
                .setContentText(u.title)
                .setStyle(android.app.Notification.BigTextStyle().bigText("${u.title}\n\n${u.reason}\n\nTap to approve or deny."))
                .setContentIntent(pi)
                .setAutoCancel(true)
            nm.notify(u.id.hashCode(), b.build())
        } catch (e: Exception) { android.util.Log.e("Learning", "Notify failed", e) }
    }
}

/**
 * Background self-learning, like Ultron reading the internet -- but on a phone, a little every night.
 *  1. reads new items from the public sources (web pages, release notes, YouTube captions)
 *  2. the on-device brain understands each one and keeps only what is useful
 *  3. saves it in the Knowledge Library, which later answers draw on
 *  4. if it spots something worth adding to the assistant, it files ONE upgrade request and notifies
 *     the user -- nothing in the app changes until the user taps Approve
 *  5. once a week it also scans its own code (read-only) for weak spots
 */
class LearningWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    companion object {
        /** WorkManager stops a job at 10 minutes; finish well before that. */
        private const val TIME_BUDGET_MS = 8 * 60 * 1000L
        private const val MAX_ITEMS_PER_RUN = 30
        private const val MAX_UPGRADES_PER_RUN = 1
        private const val STUDY_PROMPT = "You are the study brain of a personal Android assistant that focuses on cybersecurity defense, Linux, AI models, coding and automation for its owner's own devices. " +
            "Read the item and reply in exactly this format, in English:\n" +
            "TOPIC: <2 to 4 words>\n" +
            "USEFUL: <yes or no -- yes only if it teaches something concrete and new about these subjects>\n" +
            "SUMMARY: <3 to 5 sentences with the key facts: names, versions, dates, numbers, what to do>\n" +
            "UPGRADE: <one sentence describing a new defensive feature this assistant could add because of this, or none>\n" +
            "Never suggest attacking, tracking or spying on other people or devices."
    }

    override fun doWork(): Result {
        val c = applicationContext
        val p = c.getSharedPreferences("p", Context.MODE_PRIVATE)
        val started = System.currentTimeMillis()
        val deadline = started + TIME_BUDGET_MS
        val memory = MemoryManager(p)
        val upgrades = UpgradeManager(memory)
        val auditor = SelfAuditor(memory)
        val useBrain = Brain.isInstalled(c)
        var learned = 0; var proposed = 0

        try {
            // Gather fresh items from every source, mixed so one busy feed can't use the whole night.
            val queue = LearningSources.all.shuffled().flatMap { s ->
                if (System.currentTimeMillis() > deadline) emptyList()
                else WebReader.feed(s.url, 8).filterNot { KnowledgeLibrary.seen(c, it.link) }.map { s to it }
            }.shuffled()

            for ((src, item) in queue) {
                if (System.currentTimeMillis() > deadline || learned >= MAX_ITEMS_PER_RUN || isStopped) break
                KnowledgeLibrary.markSeen(c, item.link)
                val isVideo = item.link.contains("youtube.com/watch")
                val text = (if (isVideo) WebReader.youtubeTranscript(item.link) else WebReader.pageText(item.link)) ?: item.summary
                if (text.length < 150) continue

                if (!useBrain) {
                    // No brain yet: keep a short raw note so nothing is lost; it is still searchable.
                    KnowledgeLibrary.add(c, KnowledgeLibrary.Entry(item.link, item.title, src.name, src.topic, text.take(700), System.currentTimeMillis()))
                    learned++
                    continue
                }

                val answer = Brain.think(c, STUDY_PROMPT, "Title: ${item.title}\nSource: ${src.name}\n\n${text.take(6000)}") ?: continue
                val topic = field(answer, "TOPIC").ifBlank { src.topic }
                val useful = field(answer, "USEFUL").lowercase().startsWith("y")
                val summary = field(answer, "SUMMARY")
                if (!useful || summary.length < 40) continue
                KnowledgeLibrary.add(c, KnowledgeLibrary.Entry(item.link, item.title, src.name, topic, summary, System.currentTimeMillis()))
                learned++

                val idea = field(answer, "UPGRADE")
                if (proposed < MAX_UPGRADES_PER_RUN && idea.length > 20 && !idea.lowercase().startsWith("none")) {
                    // Teamwork merge: what was learned (internet) + where it fits (own repo) = one request.
                    val u = upgrades.propose(
                        title = "New idea: " + idea.trimEnd('.').take(100),
                        reason = "Learned from \"${item.title.take(120)}\" (${src.name}).",
                        description = idea + "\n\nWhat was learned: " + summary + "\n\nSource: " + item.link,
                        risk = "Based on public internet content, which can be wrong or outdated. Review the source and the drafted code before merging.",
                        location = SelfAuditor.locate(idea + " " + topic),
                        source = UpgradeManager.SOURCE_BOTH
                    )
                    if (u.status == "pending") { UpgradeNotifier.notify(c, u); proposed++ }
                }
            }

            // Weekly read-only self-scan of its own code.
            val lastAudit = p.getLong("self_audit_last", 0L)
            if (System.currentTimeMillis() < deadline && auditor.shouldRun(lastRun = lastAudit)) {
                val report = auditor.audit(SelfAuditor.githubReader(p))
                p.edit().putLong("self_audit_last", System.currentTimeMillis()).apply()
                auditor.submit(report, upgrades)?.takeIf { it.status == "pending" }?.let { UpgradeNotifier.notify(c, it) }
            }
        } catch (e: Exception) {
            android.util.Log.e("Learning", "Learning run failed", e)
        } finally {
            Brain.close()
        }

        p.edit().putLong("learning_last_run", System.currentTimeMillis())
            .putInt("learning_last_count", learned)
            .putInt("learning_total", p.getInt("learning_total", 0) + learned)
            .apply()
        memory.log("self_learning", "Learned $learned new items" + (if (useBrain) "" else " (brain not installed; saved raw notes)") + "; upgrades proposed: $proposed")
        return Result.success()
    }

    private fun field(text: String, name: String): String =
        Regex("(?im)^\\s*\\**$name\\**\\s*:\\s*(.+?)(?=^\\s*\\**(TOPIC|USEFUL|SUMMARY|UPGRADE)\\**\\s*:|\\z)", setOf(RegexOption.DOT_MATCHES_ALL))
            .find(text)?.groupValues?.get(1)?.trim() ?: ""
}
