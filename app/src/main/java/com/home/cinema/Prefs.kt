package com.home.cinema

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    private lateinit var sp: SharedPreferences
    private lateinit var prog: SharedPreferences

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        prog = ctx.getSharedPreferences("progress", Context.MODE_PRIVATE)
    }

    private fun str(key: String) = sp.getString(key, "") ?: ""
    private fun put(key: String, v: String) = sp.edit().putString(key, v.trim()).apply()

    var host: String get() = str("host"); set(v) = put("host", v)
    var user: String get() = str("user"); set(v) = put("user", v)
    var pass: String get() = sp.getString("pass", "") ?: ""; set(v) = sp.edit().putString("pass", v).apply()
    var domain: String get() = str("domain"); set(v) = put("domain", v)
    var manualShares: String get() = str("shares"); set(v) = put("shares", v)
    var subScale: Int get() = sp.getInt("subScale", 100); set(v) = sp.edit().putInt("subScale", v).apply()
    var hostIsName: Boolean get() = sp.getBoolean("hostIsName", false); set(v) = sp.edit().putBoolean("hostIsName", v).apply()

    /** Root folder shown on the home screen, e.g. share "sdarot", path "" (or a subfolder, "\\"-separated). */
    var rootShare: String get() = str("rootShare"); set(v) = put("rootShare", v)
    var rootPath: String get() = str("rootPath"); set(v) = put("rootPath", v)
    fun hasRoot() = rootShare.isNotBlank()

    /** "sdarot", "/sdarot/סדרות", "\\\\PC\\sdarot" -> share + path. */
    fun parseRoot(text: String): Pair<String, String> {
        var t = text.trim().replace('/', '\\').trim('\\')
        val parts = t.split('\\').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return "" to ""
        return parts[0] to parts.drop(1).joinToString("\\")
    }

    fun rootDisplay(): String = if (!hasRoot()) "" else "/" + (listOf(rootShare) + rootPath.split('\\').filter { it.isNotEmpty() }).joinToString("/")

    var autoNext: Boolean get() = sp.getBoolean("autoNext", true); set(v) = sp.edit().putBoolean("autoNext", v).apply()

    fun isConfigured() = host.isNotBlank()

    fun manualShareList(): List<String> =
        manualShares.split(',', ';', '\n').map { it.trim().trim('\\', '/') }.filter { it.isNotEmpty() }

    // ---------- playback progress ----------

    data class Progress(val share: String, val path: String, val pos: Long, val len: Long, val time: Long) {
        val fraction: Float get() = if (len > 0) pos.toFloat() / len else 0f
        val watched: Boolean get() = len > 0 && fraction >= WATCHED_FRACTION
    }

    const val WATCHED_FRACTION = 0.92f
    private const val SEP = "\u0001"

    private fun key(share: String, path: String) = share + SEP + path

    fun saveProgress(share: String, path: String, pos: Long, len: Long) {
        if (len <= 0) return
        prog.edit().putString(key(share, path), "$pos|$len|${System.currentTimeMillis()}").apply()
    }

    fun clearProgress(share: String, path: String) = prog.edit().remove(key(share, path)).apply()

    private fun parse(k: String, v: String?): Progress? {
        if (v == null) return null
        val parts = v.split('|')
        val kp = k.split(SEP)
        if (parts.size < 3 || kp.size < 2) return null
        return Progress(kp[0], kp[1], parts[0].toLongOrNull() ?: 0, parts[1].toLongOrNull() ?: 0, parts[2].toLongOrNull() ?: 0)
    }

    fun getProgress(share: String, path: String): Progress? {
        val k = key(share, path)
        return parse(k, prog.getString(k, null))
    }

    /** Partially watched videos, newest first. */
    fun continueWatching(limit: Int): List<Progress> =
        prog.all.mapNotNull { (k, v) -> parse(k, v as? String) }
            .filter { !it.watched && it.pos > 60_000 }
            .sortedByDescending { it.time }
            .take(limit)

    fun removeFromContinue(p: Progress) = clearProgress(p.share, p.path)
}
