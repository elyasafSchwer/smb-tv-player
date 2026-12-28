package com.home.cinema

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import com.rapid7.client.dcerpc.mssrvs.ServerService
import com.rapid7.client.dcerpc.transport.SMBTransportFactories
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.EnumSet
import java.util.concurrent.TimeUnit

/** All access to the PC's shared folders (SMB 2/3). Call from background threads only. */
object Smb {
    data class Entry(val name: String, val isDir: Boolean, val size: Long)

    private val lock = Any()
    private var client: SMBClient? = null
    private var session: Session? = null
    private val shares = HashMap<String, DiskShare>()

    private fun config(): SmbConfig = SmbConfig.builder()
        .withSecurityProvider(BCSecurityProvider())
        .withDfsEnabled(false)
        .withTimeout(12, TimeUnit.SECONDS)
        .withSoTimeout(30, TimeUnit.SECONDS)
        .withReadBufferSize(1 shl 20)
        .build()

    fun hostAndPort(): Pair<String, Int> {
        val h = Prefs.host.trim().removePrefix("\\\\").removePrefix("smb://").trimEnd('/', '\\')
        val idx = h.lastIndexOf(':')
        if (idx > 0) {
            val p = h.substring(idx + 1).toIntOrNull()
            if (p != null) return h.substring(0, idx) to p
        }
        return h to 445
    }

    fun reset() {
        synchronized(lock) { resetLocked() }
    }

    private fun resetLocked() {
        val old = session
        val oldClient = client
        shares.clear()
        session = null
        client = null
        // Force-close: a polite logoff can hang forever if the PC stopped answering.
        if (old != null || oldClient != null) Thread {
            runCatching { old?.connection?.close(true) }
            runCatching { oldClient?.close() }
        }.start()
    }

    private fun connectionAlive(): Boolean = synchronized(lock) { session?.connection?.isConnected == true }

    private fun sessionLocked(): Session {
        session?.let { if (it.connection.isConnected) return it }
        resetLocked()
        val (host, port) = hostAndPort()
        val t0 = System.currentTimeMillis()
        val ip = NetBios.resolve(host)
        val c = SMBClient(config())
        client = c
        val conn = c.connect(ip, port)
        android.util.Log.i("Smb", "connected to $host ($ip) in ${System.currentTimeMillis() - t0}ms")
        val auth = if (Prefs.user.isBlank()) AuthenticationContext.guest()
        else {
            var user = Prefs.user
            var domain = Prefs.domain.ifBlank { null }
            if (domain == null && user.contains('\\')) {
                domain = user.substringBefore('\\'); user = user.substringAfter('\\')
            }
            AuthenticationContext(user, Prefs.pass.toCharArray(), domain)
        }
        val s = conn.authenticate(auth)
        android.util.Log.i("Smb", "logged in after ${System.currentTimeMillis() - t0}ms")
        session = s
        return s
    }

    private fun share(name: String): DiskShare = synchronized(lock) {
        shares[name]?.let { if (it.isConnected) return it }
        val sh = sessionLocked().connectShare(name) as? DiskShare
            ?: throw IllegalStateException("\"$name\" אינה תיקייה משותפת")
        shares[name] = sh
        sh
    }

    private fun <T> retry(block: () -> T): T = try {
        block()
    } catch (e: Exception) {
        android.util.Log.w("Smb", "operation failed, retrying", e)
        if (isFatal(e)) throw e
        val transport = causes(e).any { it is com.hierynomus.protocol.transport.TransportException || it is java.io.IOException }
        if (transport || !connectionAlive()) reset() else synchronized(lock) { shares.clear() }
        block()
    }

    private fun isFatal(e: Throwable): Boolean {
        if (e is ShareListException) return true
        val st = (causes(e).firstOrNull { it is SMBApiException } as? SMBApiException)?.status
        return st == NtStatus.STATUS_LOGON_FAILURE || st == NtStatus.STATUS_ACCESS_DENIED ||
            st == NtStatus.STATUS_OBJECT_NAME_NOT_FOUND || st == NtStatus.STATUS_OBJECT_PATH_NOT_FOUND ||
            st == NtStatus.STATUS_BAD_NETWORK_NAME
    }

    class ShareListException(cause: Throwable) : Exception("share enumeration failed", cause)

    /** Disk shares on the PC (hidden "$" shares excluded) plus any typed manually in settings. */
    fun listShares(): List<String> = retry {
        val manual = Prefs.manualShareList()
        val s = synchronized(lock) { sessionLocked() } // login errors surface here
        val found = try {
            val transport = SMBTransportFactories.SRVSVC.getTransport(s)
            ServerService(transport).shares1
                .filter { (it.type and 0x0FFFFFFF) == 0 && !it.netName.endsWith("$") }
                .map { it.netName }
        } catch (e: Exception) {
            if (manual.isEmpty()) throw ShareListException(e)
            emptyList()
        }
        (manual + found).distinct().sortedWith(Files.naturalOrder).also { Cache.putShares(it) }
    }

    /** Log in ahead of time (called at app start) so the first folder opens fast. */
    fun warmUp() {
        synchronized(lock) { sessionLocked() }
        if (Prefs.hasRoot()) runCatching { share(Prefs.rootShare) }
    }

    fun list(shareName: String, path: String): List<Entry> = retry {
        share(shareName).list(path).mapNotNull {
            val n = it.fileName
            val attrs = it.fileAttributes
            val hidden = attrs and FileAttributes.FILE_ATTRIBUTE_HIDDEN.value != 0L ||
                attrs and FileAttributes.FILE_ATTRIBUTE_SYSTEM.value != 0L
            if (n == "." || n == ".." || n.startsWith(".") || n.startsWith("$") || hidden) null
            else Entry(n, attrs and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L, it.endOfFile)
        }
    }

    /** Folders and videos only, sorted (folders first, natural Hebrew order); also refreshes the cache. */
    fun listMedia(shareName: String, path: String): List<Entry> =
        list(shareName, path)
            .filter { it.isDir || Files.isVideo(it.name) }
            .sortedWith(compareBy<Entry> { !it.isDir }.thenBy(Files.naturalOrder) { it.name })
            .also { Cache.put(shareName, path, it) }

    fun size(shareName: String, path: String): Long = retry {
        share(shareName).getFileInformation(path).standardInformation.endOfFile
    }

    fun open(shareName: String, path: String): File = retry {
        share(shareName).openFile(
            path,
            EnumSet.of(AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null
        )
    }

    fun readAll(shareName: String, path: String, maxBytes: Int = 8 shl 20): ByteArray {
        open(shareName, path).use { f ->
            val size = f.fileInformation.standardInformation.endOfFile.coerceAtMost(maxBytes.toLong()).toInt()
            val buf = ByteArray(size)
            var off = 0
            while (off < size) {
                val n = try {
                    f.read(buf, off.toLong(), off, minOf(256 * 1024, size - off))
                } catch (e: SMBApiException) {
                    if (e.status == NtStatus.STATUS_END_OF_FILE) -1 else throw e
                }
                if (n <= 0) break
                off += n
            }
            return if (off == size) buf else buf.copyOf(off)
        }
    }

    private fun causes(e: Throwable): Sequence<Throwable> = generateSequence(e) { it.cause?.takeIf { c -> c !== it } }

    /** Hebrew, human-friendly explanation of a failure. */
    fun describe(e: Throwable): String {
        val host = hostAndPort().first
        if (e is ShareListException)
            return "החיבור למחשב הצליח, אבל המחשב לא מסר את רשימת התיקיות המשותפות.\nהקלד את שמות התיקיות המשותפות במסך ההגדרות (למשל: סרטים, סדרות)."
        val all = causes(e).toList()
        val api = all.firstOrNull { it is SMBApiException } as? SMBApiException
        if (api != null && api.statusCode == 0xC000006EL)
            return "המחשב חוסם כניסה למשתמש בלי סיסמה.\nהגדר סיסמה למשתמש או הכנס משתמש אחר."
        when (api?.status) {
            NtStatus.STATUS_LOGON_FAILURE -> return "שם המשתמש או הסיסמה שגויים.\nבדוק אותם במסך ההגדרות."
            NtStatus.STATUS_ACCESS_DENIED -> return "אין הרשאה לתיקייה הזו.\nבדוק את הרשאות השיתוף במחשב."
            NtStatus.STATUS_BAD_NETWORK_NAME -> return "התיקייה המשותפת לא נמצאה במחשב.\nבדוק את שם התיקייה בהגדרות."
            NtStatus.STATUS_OBJECT_NAME_NOT_FOUND, NtStatus.STATUS_OBJECT_PATH_NOT_FOUND ->
                return "הקובץ או התיקייה לא נמצאו (אולי נמחקו או שונה שמם)."
            else -> {}
        }
        if (all.any { it is UnknownHostException })
            return if (NetBios.isIp(host)) "הכתובת \"$host\" לא תקינה."
            else "לא נמצא מחשב בשם \"$host\" ברשת.\nנסה להקליד את כתובת ה-IP שלו במקום."
        if (all.any { it is ConnectException || it is NoRouteToHostException || it is SocketTimeoutException })
            return "לא מצליח להתחבר למחשב בכתובת $host.\nודא שהמחשב דלוק, מחובר לרשת, ושיתוף הקבצים פעיל."
        val msg = all.lastOrNull()?.message ?: e.toString()
        return "שגיאה בחיבור למחשב:\n$msg"
    }
}
