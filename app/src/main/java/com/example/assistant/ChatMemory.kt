package com.example.assistant

import android.content.SharedPreferences

/**
 * Miss Minutes per-chat memory. Each chat (identified by its Chats id) keeps its own short notes.
 * A new chat starts empty, other chats never see these notes, and deleting a chat deletes its notes.
 * Stored only on the device, in the same app preferences as the chats.
 */
object ChatMemory {
    private const val PREFIX = "chatmem_"
    const val MAX_CHARS = 3000
    const val MAX_NOTE_CHARS = 400

    private fun key(chatId: String) = PREFIX + chatId

    /** Pure helper: adds one note to the existing text, trims it, and keeps only the newest MAX_CHARS. */
    fun appendNote(existing: String, note: String): String {
        val clean = note.replace('\n', ' ').replace('\r', ' ').trim().take(MAX_NOTE_CHARS)
        if (clean.isEmpty()) return existing
        return (existing + "\n- " + clean).trim().takeLast(MAX_CHARS)
    }

    /** "Use chat memory" switch. On by default; when off, no notes are added or sent to the model. */
    fun enabled(p: SharedPreferences): Boolean = p.getBoolean("chat_memory_on", true)

    fun setEnabled(p: SharedPreferences, on: Boolean) {
        p.edit().putBoolean("chat_memory_on", on).apply()
    }

    @Synchronized
    fun get(p: SharedPreferences, chatId: String): String =
        if (chatId.isEmpty()) "" else p.getString(key(chatId), "") ?: ""

    @Synchronized
    fun add(p: SharedPreferences, chatId: String, note: String) {
        if (chatId.isEmpty()) return
        p.edit().putString(key(chatId), appendNote(get(p, chatId), note)).apply()
    }

    @Synchronized
    fun delete(p: SharedPreferences, chatId: String) {
        if (chatId.isNotEmpty()) p.edit().remove(key(chatId)).apply()
    }

    @Synchronized
    fun deleteAll(p: SharedPreferences) {
        val editor = p.edit()
        p.all.keys.filter { it.startsWith(PREFIX) }.forEach { editor.remove(it) }
        editor.apply()
    }
}
