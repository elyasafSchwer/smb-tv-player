package com.home.cinema

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

/**
 * Remembers the last listing of every folder (and the share list) so screens can
 * appear instantly, like a local file manager, while the PC is contacted in the background.
 */
object Cache {
    private lateinit var sp: SharedPreferences
    private val mem = HashMap<String, List<Smb.Entry>>()
    private const val SHARES = "\u0002shares"

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("listing_cache", Context.MODE_PRIVATE)
    }

    private fun key(share: String, path: String) = share + "\u0001" + path

    @Synchronized
    fun get(share: String, path: String): List<Smb.Entry>? = load(key(share, path))

    @Synchronized
    fun put(share: String, path: String, entries: List<Smb.Entry>) = save(key(share, path), entries)

    @Synchronized
    fun shares(): List<String>? = load(SHARES)?.map { it.name }

    @Synchronized
    fun putShares(names: List<String>) = save(SHARES, names.map { Smb.Entry(it, true, 0) })

    @Synchronized
    fun clear() {
        mem.clear()
        sp.edit().clear().apply()
    }

    private fun load(k: String): List<Smb.Entry>? {
        mem[k]?.let { return it }
        val raw = sp.getString(k, null) ?: return null
        return try {
            val arr = JSONArray(raw)
            val list = (0 until arr.length()).map {
                val o = arr.getJSONArray(it)
                Smb.Entry(o.getString(0), o.getBoolean(1), o.getLong(2))
            }
            mem[k] = list
            list
        } catch (_: Exception) {
            null
        }
    }

    private fun save(k: String, entries: List<Smb.Entry>) {
        if (mem[k] == entries) return
        mem[k] = entries
        val arr = JSONArray()
        entries.forEach { arr.put(JSONArray().put(it.name).put(it.isDir).put(it.size)) }
        sp.edit().putString(k, arr.toString()).apply()
    }
}
