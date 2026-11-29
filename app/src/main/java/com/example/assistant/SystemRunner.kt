package com.example.assistant

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.StatFs
import java.io.File
import java.util.concurrent.TimeUnit

/** Read-only Android inventory plus explicitly gated local commands and existing Lab bridge. */
class SystemRunner(private val context: Context, private val prefs: android.content.SharedPreferences, private val memory: MemoryManager) {
    data class Result(val ok: Boolean, val output: String, val level: SecurityManager.Level)

    fun battery(): Result {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100 / scale) else -1
        val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        return Result(true, "Battery: $pct%; charging=${status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL}", SecurityManager.Level.SAFE)
    }
    fun network(): Result {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val n = cm.activeNetwork ?: return Result(true, "Network: offline", SecurityManager.Level.SAFE)
        val caps = cm.getNetworkCapabilities(n)
        val kind = when { caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "Wi-Fi"; caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "cellular"; else -> "other" }
        return Result(true, "Network: $kind; validated=${caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true}", SecurityManager.Level.SAFE)
    }
    fun storage(): Result {
        val stat = StatFs(context.filesDir.path); val total = stat.totalBytes; val free = stat.availableBytes
        return Result(true, "App storage: ${format(free)} free of ${format(total)}", SecurityManager.Level.SAFE)
    }
    fun apps(): Result {
        val names = context.packageManager.getInstalledApplications(0).map { context.packageManager.getApplicationLabel(it).toString() }.distinct().sorted().take(250)
        return Result(true, names.joinToString("\n"), SecurityManager.Level.SAFE)
    }
    fun listDownloadFiles(): Result {
        val dir = File("/sdcard/Download")
        if (!SecurityManager.isAllowedPath(dir.path, SecurityManager.allowedRoots(context))) return Result(false, "Download folder is unavailable or not approved.", SecurityManager.Level.BLOCKED)
        return Result(true, (dir.listFiles()?.take(200)?.joinToString("\n") { it.name } ?: "No files / permission unavailable").take(8000), SecurityManager.Level.SAFE)
    }

    // Note: there is deliberately no "confirmed" flag here any more. Whether a CONFIRM-level command
    // is allowed to actually run is decided entirely inside SecurityManager, from its own pending,
    // UI-verified approval store -- never from a boolean this (or any) caller passes in.
    fun runLocal(command: String): Result {
        val decision = SecurityManager.decide(command, context, prefs)
        memory.log("command_${decision.level.name.lowercase()}", command)
        if (decision.level == SecurityManager.Level.BLOCKED || decision.level == SecurityManager.Level.CONFIRM) return Result(false, decision.reason, decision.level)
        if (decision.command.size == 1) return when (decision.command[0]) { "battery" -> battery(); "wifi" -> network(); "storage" -> storage(); "apps" -> apps(); else -> runProcess(decision.command) }
        return runProcess(decision.command)
    }
    fun runPc(command: String): Result {
        val decision = SecurityManager.decide(command, context, prefs)
        memory.log("pc_command_${decision.level.name.lowercase()}", command)
        if (decision.level != SecurityManager.Level.SAFE) return Result(false, decision.reason, decision.level)
        val response = Lab.runCommand(prefs, command)
        return Result(!response.startsWith("Error:") && !response.startsWith("Lab backend"), response.take(8000), decision.level)
    }
    private fun runProcess(args: List<String>): Result {
        return try {
            val process = ProcessBuilder(args).redirectErrorStream(true).start()
            process.outputStream.close()
            // Drain output on a separate thread WHILE the process runs. Reading only after waitFor()
            // let a large output fill the pipe buffer, which blocked the process until the timeout.
            // We keep the first MAX_OUTPUT chars and discard the rest, but always keep reading.
            val captured = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().use { r ->
                        val buf = CharArray(4096)
                        while (true) {
                            val n = r.read(buf); if (n < 0) break
                            synchronized(captured) { if (captured.length < MAX_OUTPUT) captured.append(buf, 0, minOf(n, MAX_OUTPUT - captured.length)) }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }
            val timeoutSec = if (args.firstOrNull()?.substringAfterLast('/') in setOf("ping", "traceroute", "nmap")) 30L else 10L
            val completed = process.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!completed) process.destroyForcibly()
            reader.join(2000)
            val output = synchronized(captured) { captured.toString() }
            if (!completed) return Result(false, if (output.isBlank()) "Command timed out." else "$output\n\nCommand timed out.", SecurityManager.Level.SAFE)
            Result(process.exitValue() == 0, output, SecurityManager.Level.SAFE)
        } catch (e: Exception) { Result(false, "Command unavailable: ${e.javaClass.simpleName}", SecurityManager.Level.SAFE) }
    }
    private companion object { const val MAX_OUTPUT = 8000 }
    private fun format(bytes: Long): String = "%.1f MB".format(bytes / (1024.0 * 1024.0))
}
