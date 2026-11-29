package com.example.assistant

import android.content.SharedPreferences
import android.util.Base64
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/**
 * Every API key is entered by the user inside the app (Settings > API keys).
 * Nothing is baked into the APK at build time: the repo is public and its build artifacts
 * can be downloaded by anyone, so a key compiled into BuildConfig would be readable by anyone.
 * Keys are stored encrypted with an Android Keystore key and cached in memory after first read.
 */
object ApiKeys {
    data class Def(val pref: String, val label: String, val help: String)

    val all = listOf(
        Def("key", "Gemini", "Free key from aistudio.google.com"),
        Def("k_groq", "Groq", "Free key from console.groq.com"),
        Def("k_openrouter", "OpenRouter", "Free key from openrouter.ai"),
        Def("k_brave", "Brave Search", "Free key from brave.com/search/api"),
        Def("k_vt", "VirusTotal", "Free key from virustotal.com"),
        Def("k_polli", "Pollinations", "Optional key from pollinations.ai"),
        Def("k_gnews", "GNews", "Free key from gnews.io (100 requests/day)"),
        Def("k_newsdata", "NewsData.io", "Free key from newsdata.io (200 requests/day)")
    )

    private const val ALIAS = "assistant.api.keys.v1"
    private const val ENC_PREFIX = "enc_"
    private val cache = ConcurrentHashMap<String, String>()

    fun get(prefs: SharedPreferences?, pref: String): String {
        cache[pref]?.let { return it }
        prefs ?: return ""
        val value = try {
            val enc = prefs.getString(ENC_PREFIX + pref, null)
            if (enc != null) decrypt(enc) ?: ""
            else {
                // One-time migration of a key saved in plain text by an older version.
                val plain = prefs.getString(pref, "") ?: ""
                if (plain.isNotBlank()) set(prefs, pref, plain)
                plain
            }
        } catch (e: Exception) { "" }
        if (value.isNotBlank()) cache[pref] = value
        return value
    }

    fun has(prefs: SharedPreferences?, pref: String) = get(prefs, pref).isNotBlank()

    /** Returns false if the key could not be encrypted; nothing is saved in plain text. */
    fun set(prefs: SharedPreferences, pref: String, value: String): Boolean {
        val v = value.trim()
        if (v.isEmpty()) return false
        return try {
            prefs.edit().putString(ENC_PREFIX + pref, encrypt(v)).remove(pref).apply()
            cache[pref] = v
            true
        } catch (e: Exception) {
            android.util.Log.e("ApiKeys", "Encrypting API key failed", e)
            false
        }
    }

    fun remove(prefs: SharedPreferences, pref: String) {
        prefs.edit().remove(ENC_PREFIX + pref).remove(pref).apply()
        cache.remove(pref)
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun decrypt(enc: String): String? = try {
        val raw = Base64.decode(enc, Base64.DEFAULT)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
        cipher.doFinal(raw.copyOfRange(12, raw.size)).toString(Charsets.UTF_8)
    } catch (e: Exception) { null }

    private fun key(): java.security.Key {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? java.security.Key)?.let { return it }
        val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        generator.init(android.security.keystore.KeyGenParameterSpec.Builder(ALIAS, android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }
}

/** Gemini key, entered in Settings > API keys. */
object Keys {
    fun get(prefs: SharedPreferences): String = ApiKeys.get(prefs, "key")
}

/** Other service keys, entered in Settings > API keys. */
object Extra {
    private fun pick(pref: String): String = ApiKeys.get(Usage.p, pref)
    val brave: String get() = pick("k_brave")
    val vt: String get() = pick("k_vt")
    val polli: String get() = pick("k_polli")
    val groq: String get() = pick("k_groq")
    val openrouter: String get() = pick("k_openrouter")
    val eleven: String get() = ""   // ElevenLabs is turned off in this app
    val openai: String get() = ""   // paid provider; never used
    val gnews: String get() = pick("k_gnews")
    val newsdata: String get() = pick("k_newsdata")
}
