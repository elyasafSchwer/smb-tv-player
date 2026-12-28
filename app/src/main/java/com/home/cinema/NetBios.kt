package com.home.cinema

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Resolves a computer name ("DESKTOP-1234") to an IP address.
 * Tries normal DNS first, then a Windows NetBIOS broadcast query on the local network.
 */
object NetBios {
    private val ipv4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private val cache = HashMap<String, String>()

    fun isIp(host: String) = ipv4.matches(host)

    @Synchronized
    fun resolve(host: String): String {
        if (isIp(host)) return host
        cache[host.lowercase(Locale.ROOT)]?.let { return it }
        val ip = dns(host) ?: (if (!host.contains('.')) query(host) ?: dns("$host.local") else null)
            ?: throw java.net.UnknownHostException(host)
        cache[host.lowercase(Locale.ROOT)] = ip
        return ip
    }

    private fun dns(host: String): String? {
        val ex = Executors.newSingleThreadExecutor()
        return try {
            ex.submit(Callable { InetAddress.getAllByName(host).firstOrNull { it.address.size == 4 }?.hostAddress })
                .get(3, TimeUnit.SECONDS)
        } catch (_: Exception) {
            null
        } finally {
            ex.shutdownNow()
        }
    }

    /** NetBIOS Name Service query (UDP 137), broadcast, for the "file server" (0x20) record. */
    fun query(name: String, timeoutMs: Int = 2000): String? {
        val padded = name.uppercase(Locale.ROOT).take(15).padEnd(15, ' ').toByteArray(Charsets.US_ASCII) + byteArrayOf(0x20)
        val pkt = java.io.ByteArrayOutputStream()
        val id = (System.nanoTime() and 0xFFFF).toInt()
        pkt.write(id shr 8); pkt.write(id and 0xFF)
        pkt.write(0x01); pkt.write(0x10)              // flags: recursion desired, broadcast
        pkt.write(byteArrayOf(0, 1, 0, 0, 0, 0, 0, 0)) // 1 question
        pkt.write(0x20)
        for (b in padded) {
            val v = b.toInt() and 0xFF
            pkt.write('A'.code + (v shr 4)); pkt.write('A'.code + (v and 0x0F))
        }
        pkt.write(0)
        pkt.write(byteArrayOf(0, 0x20, 0, 1))          // type NB, class IN
        val data = pkt.toByteArray()
        return try {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                sock.soTimeout = timeoutMs
                sock.send(DatagramPacket(data, data.size, InetAddress.getByName("255.255.255.255"), 137))
                val buf = ByteArray(1024)
                val resp = DatagramPacket(buf, buf.size)
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    sock.receive(resp)
                    if (resp.length < 62) continue
                    if ((buf[0].toInt() and 0xFF) != (id shr 8) || (buf[1].toInt() and 0xFF) != (id and 0xFF)) continue
                    if ((buf[7].toInt() and 0xFF) < 1) continue // no answers
                    // header(12) + name(34) + type/class(4) + ttl(4) + rdlength(2) + flags(2) = 58
                    return "${buf[58].toInt() and 0xFF}.${buf[59].toInt() and 0xFF}.${buf[60].toInt() and 0xFF}.${buf[61].toInt() and 0xFF}"
                }
                null
            }
        } catch (_: Exception) {
            null
        }
    }
}
