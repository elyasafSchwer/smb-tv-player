package com.home.cinema

import java.text.Collator
import java.util.Locale

object Files {
    val VIDEO_EXT = setOf(
        "mkv", "mp4", "m4v", "avi", "mov", "wmv", "ts", "m2ts", "mts", "mpg", "mpeg",
        "webm", "flv", "vob", "3gp", "divx", "xvid", "ogv", "rmvb", "asf"
    )
    val SUB_EXT = setOf("srt", "ass", "ssa", "sub", "vtt", "smi", "txt")

    fun ext(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    fun baseName(name: String): String = if (name.contains('.')) name.substringBeforeLast('.') else name

    fun isVideo(name: String) = ext(name) in VIDEO_EXT
    fun isSub(name: String) = ext(name) in SUB_EXT && ext(name) != "txt"

    fun join(dir: String, name: String) = if (dir.isEmpty()) name else "$dir\\$name"
    fun parent(path: String) = if (path.contains('\\')) path.substringBeforeLast('\\') else ""
    fun nameOf(path: String) = path.substringAfterLast('\\')

    /** Display name for a video: no extension, dots/underscores -> spaces. */
    fun pretty(name: String): String {
        var n = baseName(name)
        if (!n.contains(' ') && n.count { it == '.' } >= 2) n = n.replace('.', ' ')
        return n.replace('_', ' ').trim()
    }

    fun humanSize(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(Locale.US, "%.1f GB", bytes / (1L shl 30).toDouble())
        bytes >= 1L shl 20 -> String.format(Locale.US, "%.0f MB", bytes / (1L shl 20).toDouble())
        else -> String.format(Locale.US, "%d KB", bytes / 1024)
    }

    fun formatTime(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.US, "%d:%02d", m, sec)
    }

    private val collator: Collator by lazy { Collator.getInstance(Locale("he", "IL")).apply { strength = Collator.SECONDARY } }

    /** ICU loading is slow on first use; do it off the UI thread at startup. */
    fun warmUp() { collator.compare("א", "ב") }
    private val chunk = Regex("\\d+|\\D+")

    /** Natural sort: "פרק 2" < "פרק 10", Hebrew-aware. */
    val naturalOrder: Comparator<String> = Comparator { a, b ->
        val ca = chunk.findAll(a).map { it.value }.toList()
        val cb = chunk.findAll(b).map { it.value }.toList()
        for (i in 0 until minOf(ca.size, cb.size)) {
            val x = ca[i]
            val y = cb[i]
            val r = if (x[0].isDigit() && y[0].isDigit()) {
                val nx = x.trimStart('0')
                val ny = y.trimStart('0')
                if (nx.length != ny.length) nx.length - ny.length else nx.compareTo(ny)
            } else collator.compare(x, y)
            if (r != 0) return@Comparator r
        }
        ca.size - cb.size
    }
}
