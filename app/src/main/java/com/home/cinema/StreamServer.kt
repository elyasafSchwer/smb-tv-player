package com.home.cinema

import android.util.Log
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Tiny HTTP server on 127.0.0.1 that streams files from the SMB share to the
 * video player, with Range (seek) support. Subtitles are converted to UTF-8
 * (Hebrew subtitles are often Windows-1255).
 */
object StreamServer {
    private const val TAG = "StreamServer"
    private const val CHUNK = 1 shl 20

    private class Item(val share: String, val path: String, var size: Long, val isSub: Boolean)

    private val items = ConcurrentHashMap<Int, Item>()
    private val subCache = ConcurrentHashMap<Int, ByteArray>()
    private val ids = AtomicInteger(1)
    private var server: ServerSocket? = null

    @Synchronized
    private fun port(): Int {
        server?.let { if (!it.isClosed) return it.localPort }
        val ss = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        server = ss
        thread(name = "stream-accept", isDaemon = true) {
            while (!ss.isClosed) {
                val s = try { ss.accept() } catch (e: Exception) { break }
                thread(name = "stream-conn", isDaemon = true) { handle(s) }
            }
        }
        return ss.localPort
    }

    private fun safeExt(name: String): String {
        val e = Files.ext(name)
        return if (e.isNotEmpty() && e.all { it in 'a'..'z' || it in '0'..'9' }) e else "bin"
    }

    fun videoUrl(share: String, path: String, size: Long): String {
        val id = ids.getAndIncrement()
        items[id] = Item(share, path, size, false)
        return "http://127.0.0.1:${port()}/v/$id/video.${safeExt(path)}"
    }

    fun subUrl(share: String, path: String): String {
        val id = ids.getAndIncrement()
        items[id] = Item(share, path, -1, true)
        return "http://127.0.0.1:${port()}/s/$id/sub.${safeExt(path)}"
    }

    private fun handle(sock: Socket) {
        try {
            sock.soTimeout = 120_000
            sock.tcpNoDelay = true
            val input = sock.getInputStream()
            val out = BufferedOutputStream(sock.getOutputStream(), 256 * 1024)
            val requestLine = readLine(input) ?: return
            var range: String? = null
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val c = line.indexOf(':')
                if (c > 0 && line.substring(0, c).trim().equals("range", true)) range = line.substring(c + 1).trim()
            }
            Log.i(TAG, "request: $requestLine range=$range")
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val seg = parts[1].trim('/').split('/')
            val item = seg.getOrNull(1)?.toIntOrNull()?.let { items[it] }
            if (item == null) {
                writeHead(out, "404 Not Found", 0, null, "text/plain"); out.flush(); return
            }
            if (item.isSub) serveSub(item, seg[1].toInt(), method, range, out)
            else serveVideo(item, method, range, out)
        } catch (e: Exception) {
            Log.d(TAG, "connection ended: $e")
        } finally {
            runCatching { sock.close() }
        }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
            if (sb.length > 8192) return sb.toString()
        }
    }

    /** Returns (start, endInclusive) or null when no/invalid range. */
    private fun parseRange(range: String?, size: Long): LongArray? {
        if (range == null || !range.startsWith("bytes=")) return null
        val spec = range.removePrefix("bytes=").substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val a = spec.substring(0, dash).trim()
        val b = spec.substring(dash + 1).trim()
        return if (a.isEmpty()) {
            val n = b.toLongOrNull() ?: return null
            longArrayOf((size - n).coerceAtLeast(0), size - 1)
        } else {
            val s = a.toLongOrNull() ?: return null
            val e = b.toLongOrNull()?.coerceAtMost(size - 1) ?: (size - 1)
            longArrayOf(s, e)
        }
    }

    private fun writeHead(out: OutputStream, status: String, length: Long, contentRange: String?, type: String) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append("\r\n")
        sb.append("Content-Type: ").append(type).append("\r\n")
        sb.append("Content-Length: ").append(length).append("\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
        if (contentRange != null) sb.append("Content-Range: ").append(contentRange).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }

    private fun serveVideo(item: Item, method: String, range: String?, out: OutputStream) {
        if (item.size <= 0) item.size = Smb.size(item.share, item.path)
        val size = item.size
        val r = parseRange(range, size)
        val start: Long
        val end: Long
        if (r == null) {
            start = 0; end = size - 1
            writeHead(out, "200 OK", size, null, "application/octet-stream")
        } else {
            if (r[0] >= size || r[0] > r[1]) {
                writeHead(out, "416 Range Not Satisfiable", 0, "bytes */$size", "application/octet-stream")
                out.flush(); return
            }
            start = r[0]; end = r[1]
            writeHead(out, "206 Partial Content", end - start + 1, "bytes $start-$end/$size", "application/octet-stream")
        }
        if (method == "HEAD") { out.flush(); return }

        // Reader thread prefetches from SMB while we write to the player.
        val queue = ArrayBlockingQueue<ByteArray>(6)
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val reader = thread(name = "smb-read", isDaemon = true) {
            try {
                Smb.open(item.share, item.path).use { f ->
                    var off = start
                    while (off <= end && !stop.get()) {
                        val n = minOf(CHUNK.toLong(), end - off + 1).toInt()
                        val buf = ByteArray(n)
                        var got = 0
                        while (got < n) {
                            val k = f.read(buf, off + got, got, n - got)
                            if (k <= 0) break
                            got += k
                        }
                        if (got == 0) break
                        val chunk = if (got == n) buf else buf.copyOf(got)
                        while (!queue.offer(chunk, 300, TimeUnit.MILLISECONDS)) if (stop.get()) return@use
                        off += got
                        if (got < n) break
                    }
                }
            } catch (e: Exception) {
                if (!stop.get()) Log.w(TAG, "smb read failed", e)
            } finally {
                done.set(true)
            }
        }
        try {
            while (true) {
                val b = queue.poll(500, TimeUnit.MILLISECONDS)
                if (b == null) {
                    if (done.get() && queue.isEmpty()) break
                    continue
                }
                out.write(b)
            }
            out.flush()
        } finally {
            stop.set(true)
            queue.clear()
        }
    }

    private fun serveSub(item: Item, id: Int, method: String, range: String?, out: OutputStream) {
        val data = subCache.getOrPut(id) { toUtf8(Smb.readAll(item.share, item.path)) }
        val size = data.size.toLong()
        val r = parseRange(range, size)
        val type = "text/plain; charset=utf-8"
        if (r == null || size == 0L) {
            writeHead(out, "200 OK", size, null, type)
            if (method != "HEAD") out.write(data)
        } else {
            if (r[0] >= size) {
                writeHead(out, "416 Range Not Satisfiable", 0, "bytes */$size", type); out.flush(); return
            }
            val s = r[0].toInt(); val e = r[1].toInt()
            writeHead(out, "206 Partial Content", (e - s + 1).toLong(), "bytes $s-$e/$size", type)
            if (method != "HEAD") out.write(data, s, e - s + 1)
        }
        out.flush()
    }

    /** Detects UTF-8 / UTF-16 / Windows-1255 and returns UTF-8 bytes (with BOM so the player is sure). */
    fun toUtf8(raw: ByteArray): ByteArray {
        val text: String = when {
            raw.size >= 3 && raw[0] == 0xEF.toByte() && raw[1] == 0xBB.toByte() && raw[2] == 0xBF.toByte() ->
                String(raw, 3, raw.size - 3, Charsets.UTF_8)
            raw.size >= 2 && raw[0] == 0xFF.toByte() && raw[1] == 0xFE.toByte() ->
                String(raw, 2, raw.size - 2, Charsets.UTF_16LE)
            raw.size >= 2 && raw[0] == 0xFE.toByte() && raw[1] == 0xFF.toByte() ->
                String(raw, 2, raw.size - 2, Charsets.UTF_16BE)
            isValidUtf8(raw) -> String(raw, Charsets.UTF_8)
            else -> String(raw, Charset.forName("windows-1255"))
        }
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        return bom + text.toByteArray(Charsets.UTF_8)
    }

    private fun isValidUtf8(raw: ByteArray): Boolean = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(raw))
        true
    } catch (_: Exception) {
        false
    }
}
