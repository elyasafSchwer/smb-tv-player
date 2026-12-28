package com.home.cinema

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.util.Locale

class PlayerActivity : BaseActivity() {
    companion object {
        private const val TAG = "Player"
        private const val EXTRA_SHARE = "share"
        private const val EXTRA_PATH = "path"
        private const val HIDE_DELAY = 5000L
        private const val UP_NEXT_SECONDS = 10

        fun intent(ctx: Context, share: String, path: String) =
            Intent(ctx, PlayerActivity::class.java).putExtra(EXTRA_SHARE, share).putExtra(EXTRA_PATH, path)
    }

    private lateinit var share: String
    private lateinit var path: String

    private var libVlc: LibVLC? = null
    private var player: MediaPlayer? = null

    private lateinit var videoLayout: VLCVideoLayout
    private lateinit var loading: View
    private lateinit var loadingText: TextView
    private lateinit var seekToast: TextView
    private lateinit var overlay: View
    private lateinit var controls: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var timeView: TextView
    private lateinit var durationView: TextView
    private lateinit var seekBar: ProgressBar
    private lateinit var seekFrame: View
    private lateinit var seekHint: View
    private var scrubPresses = 0
    private var lastScrubAt = 0L
    private var scrubPending = false
    private lateinit var playBtn: TextView
    private lateinit var prevBtn: TextView
    private lateinit var nextBtn: TextView
    private lateinit var upNext: View

    private val handler = Handler(Looper.getMainLooper())
    /** libVLC stop/release can block for seconds on a stalled network stream: never do it on the UI thread. */
    private val vlcThread = java.util.concurrent.Executors.newSingleThreadExecutor()

    // Current item state
    private var siblings: List<Smb.Entry> = emptyList()   // videos in same folder, sorted
    private var subtitleUrls: List<String> = emptyList()
    private var subsAdded = false
    private var lengthMs = 0L
    private var lastSave = 0L
    private var ended = false
    private var loadToken = 0
    private var lastTickTime = -1L
    private var lastProgressAt = 0L

    // Seeking with the remote (accumulates fast presses)
    private var seekTarget = -1L
    private var seekOnly = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_player)
        share = intent.getStringExtra(EXTRA_SHARE)!!
        path = intent.getStringExtra(EXTRA_PATH)!!

        videoLayout = findViewById(R.id.video)
        loading = findViewById(R.id.loading)
        loadingText = findViewById(R.id.loadingText)
        seekToast = findViewById(R.id.seekToast)
        overlay = findViewById(R.id.overlay)
        controls = findViewById(R.id.controls)
        titleView = findViewById(R.id.title)
        timeView = findViewById(R.id.time)
        durationView = findViewById(R.id.duration)
        seekBar = findViewById(R.id.seek)
        seekFrame = findViewById(R.id.seekFrame)
        seekHint = findViewById(R.id.seekHint)
        seekFrame.setOnFocusChangeListener { _, has ->
            seekHint.visibility = if (has) View.VISIBLE else View.GONE
            seekBar.scaleY = if (has) 1.4f else 1f
            if (!has && scrubPending) commitScrub()
        }
        seekFrame.setOnClickListener { if (scrubPending) commitScrub() else togglePause() }
        upNext = findViewById(R.id.upNext)

        prevBtn = controlButton(R.drawable.ic_prev, "הקודם") { playSibling(-1) }
        controlButton(R.drawable.ic_rewind, "אחורה 10") { seekBy(-10_000) }
        playBtn = controlButton(R.drawable.ic_pause, "השהה") { togglePause() }
        controlButton(R.drawable.ic_forward, "קדימה 30") { seekBy(30_000) }
        nextBtn = controlButton(R.drawable.ic_next, "הבא") { playSibling(1) }
        controlButton(R.drawable.ic_subtitles, "כתוביות") { subtitlesMenu() }
        controlButton(R.drawable.ic_audio, "שפת שמע") { audioMenu() }
        controlButton(R.drawable.ic_close, "יציאה") { exit() }

        createPlayer()
        prepare()
    }

    // ---------------------------------------------------------------- setup

    private fun controlButton(icon: Int, text: String, onClick: () -> Unit): TextView {
        val b = TextView(this)
        b.text = text
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        b.setTextColor(ContextCompat.getColorStateList(this, R.color.btn_text))
        b.setBackgroundResource(R.drawable.btn_bg)
        b.gravity = Gravity.CENTER
        b.isFocusable = true
        b.isClickable = true
        b.minWidth = dp(96)
        b.textDirection = View.TEXT_DIRECTION_RTL
        b.setPadding(dp(6), dp(10), dp(6), dp(8))
        val d = ContextCompat.getDrawable(this, icon)!!.mutate()
        d.setBounds(0, 0, dp(46), dp(46))
        b.setCompoundDrawables(null, d, null, null)
        b.compoundDrawablePadding = dp(4)
        b.compoundDrawableTintList = ContextCompat.getColorStateList(this, R.color.btn_text)
        b.setOnClickListener { onClick(); scheduleHide() }
        b.focusZoom(1.1f)
        controls.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(6); marginEnd = dp(6)
        })
        return b
    }

    private fun setIcon(b: TextView, icon: Int, text: String) {
        val d = ContextCompat.getDrawable(this, icon)!!.mutate()
        d.setBounds(0, 0, dp(46), dp(46))
        b.setCompoundDrawables(null, d, null, null)
        b.text = text
    }

    private fun createPlayer() {
        val opts = arrayListOf(
            "--network-caching=3000",
            "--file-caching=3000",
            "--http-reconnect",
            "--audio-time-stretch",
            "--sub-text-scale=${Prefs.subScale}",
            "--freetype-bold",
            "--freetype-outline-thickness=6",
            "--freetype-color=16777215",
            "--no-sub-autodetect-file",
            "--avcodec-skiploopfilter=1",
            "-v"
        )
        val vlc = try {
            LibVLC(this, opts)
        } catch (e: Throwable) {
            Log.w(TAG, "LibVLC options rejected, using defaults", e)
            LibVLC(this, arrayListOf("--network-caching=3000"))
        }
        libVlc = vlc
        val mp = MediaPlayer(vlc)
        player = mp
        mp.attachViews(videoLayout, null, true, false)
        mp.setEventListener { ev -> onPlayerEvent(ev) }
    }

    /** Look at the folder (episodes, subtitles), then ask about resuming and start. */
    private fun prepare() {
        val token = ++loadToken
        subsAdded = false
        ended = false
        lengthMs = 0
        seekTarget = -1
        upNext.visibility = View.GONE
        titleView.text = Files.pretty(Files.nameOf(path))
        showLoading("טוען...")
        lifecycleScope.launch {
            try {
                val dir = Files.parent(path)
                val name = Files.nameOf(path)
                val entries = withContext(Dispatchers.IO) { Smb.list(share, dir) }
                if (token != loadToken) return@launch
                siblings = entries.filter { !it.isDir && Files.isVideo(it.name) }.sortedWith(compareBy(Files.naturalOrder) { it.name })
                val me = siblings.firstOrNull { it.name.equals(name, true) }
                val size = me?.size ?: withContext(Dispatchers.IO) { Smb.size(share, path) }
                Log.i(TAG, "entries: ${entries.map { it.name }} subs for $name: ${findSubtitles(entries, name)}")
                subtitleUrls = findSubtitles(entries, name).map { StreamServer.subUrl(share, Files.join(dir, it)) }
                updateNavButtons()
                val videoUrl = StreamServer.videoUrl(share, path, size)

                val prog = Prefs.getProgress(share, path)
                if (prog != null && !prog.watched && prog.pos > 30_000) {
                    loading.visibility = View.GONE
                    showChoices(
                        Files.pretty(name),
                        "צפית עד ${Files.formatTime(prog.pos)} מתוך ${Files.formatTime(prog.len)}",
                        listOf(
                            Choice("המשך מ-${Files.formatTime(prog.pos)}", R.drawable.ic_play) { start(videoUrl, prog.pos) },
                            Choice("התחל מההתחלה", R.drawable.ic_restart) { start(videoUrl, 0) }
                        ),
                        onCancel = { exit() }
                    )
                } else start(videoUrl, 0)
            } catch (e: Exception) {
                Log.w(TAG, "prepare failed", e)
                loading.visibility = View.GONE
                showChoices("לא ניתן לפתוח את הקובץ", Smb.describe(e), listOf(
                    Choice("נסה שוב", R.drawable.ic_refresh) { Smb.reset(); prepare() },
                    Choice("חזרה", R.drawable.ic_back) { exit() }
                ), onCancel = { exit() })
            }
        }
    }

    /** Subtitle files belonging to [video]: same base name first, Hebrew first. */
    private fun findSubtitles(entries: List<Smb.Entry>, video: String): List<String> {
        val subs = entries.filter { !it.isDir && Files.isSub(it.name) }.map { it.name }
        if (subs.isEmpty()) return emptyList()
        val base = Files.baseName(video).lowercase(Locale.ROOT)
        var matched = subs.filter { Files.baseName(it).lowercase(Locale.ROOT).startsWith(base) }
        val videoCount = entries.count { !it.isDir && Files.isVideo(it.name) }
        if (matched.isEmpty() && videoCount == 1) matched = subs
        fun hebrewScore(n: String): Int {
            val l = n.lowercase(Locale.ROOT)
            return if (Regex("(^|[._\\- \\[(])(he|heb|hebrew|iw)([._\\- \\])]|$)").containsMatchIn(l) || l.contains("עברית") || l.contains("hebrew")) 0 else 1
        }
        return matched.sortedWith(compareBy<String> { hebrewScore(it) }.thenBy { it.length })
    }

    private fun start(url: String, positionMs: Long) {
        val vlc = libVlc ?: return
        val mp = player ?: return
        showLoading("טוען...")
        val media = Media(vlc, Uri.parse(url))
        media.setHWDecoderEnabled(true, false)
        media.addOption(":network-caching=3000")
        media.addOption(":sub-language=he,heb,hebrew,iw")
        if (positionMs > 0) media.addOption(":start-time=${positionMs / 1000.0}")
        vlcThread.execute {
            runCatching {
                mp.stop()
                mp.media = media
                media.release()
                mp.play()
            }.onFailure { Log.w(TAG, "start failed", it) }
        }
        setIcon(playBtn, R.drawable.ic_pause, "השהה")
        handler.removeCallbacks(tick)
        handler.post(tick)
        showOverlay(focusPlay = false)
    }

    // ---------------------------------------------------------------- events

    private fun onPlayerEvent(ev: MediaPlayer.Event) {
        val mp = player ?: return
        when (ev.type) {
            MediaPlayer.Event.Buffering -> {
                val stalled = System.currentTimeMillis() - lastProgressAt > 1000
                if (ev.buffering < 100f && stalled) showLoading("טוען... ${ev.buffering.toInt()}%")
                else if (ev.buffering >= 100f) loading.visibility = View.GONE
            }
            MediaPlayer.Event.Playing -> {
                loading.visibility = View.GONE
                setIcon(playBtn, R.drawable.ic_pause, "השהה")
                if (!subsAdded) {
                    subsAdded = true
                    subtitleUrls.forEachIndexed { i, u ->
                        val ok = mp.addSlave(IMedia.Slave.Type.Subtitle, Uri.parse(u), i == 0)
                        Log.i(TAG, "addSlave $u -> $ok")
                    }
                }
            }
            MediaPlayer.Event.Paused -> {
                setIcon(playBtn, R.drawable.ic_play, "נגן")
                saveProgress()
            }
            MediaPlayer.Event.LengthChanged -> lengthMs = ev.lengthChanged
            MediaPlayer.Event.EndReached -> onEnded()
            MediaPlayer.Event.EncounteredError -> {
                loading.visibility = View.GONE
                val choices = mutableListOf<Choice>()
                if (siblingIndex(1) != null) choices += Choice("לפרק הבא", R.drawable.ic_next) { playSibling(1) }
                choices += Choice("נסה שוב", R.drawable.ic_refresh) { Smb.reset(); prepare() }
                choices += Choice("חזרה", R.drawable.ic_back) { exit() }
                showChoices("לא ניתן לנגן את הקובץ", "ייתכן שהפורמט לא נתמך, או שהחיבור למחשב נותק.", choices, onCancel = { exit() })
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val mp = player ?: return
            val len = if (lengthMs > 0) lengthMs else mp.length
            updateBar()
            val now = System.currentTimeMillis()
            val vt = mp.time
            if (vt != lastTickTime) {
                lastTickTime = vt
                lastProgressAt = now
                if (mp.isPlaying && vt > 0) loading.visibility = View.GONE
            }
            if (now - lastSave > 10_000 && mp.isPlaying) { lastSave = now; saveProgress() }
            handler.postDelayed(this, 500)
        }
    }

    private fun saveProgress() {
        val mp = player ?: return
        if (ended) return
        val len = if (lengthMs > 0) lengthMs else mp.length
        val t = mp.time
        if (len > 0 && t > 0) Prefs.saveProgress(share, path, t, len)
    }

    private fun onEnded() {
        ended = true
        val len = if (lengthMs > 0) lengthMs else 1
        Prefs.saveProgress(share, path, len, len)
        val next = siblingIndex(1)
        if (next == null || !Prefs.autoNext) {
            if (next == null) exit() else showUpNext(siblings[next], countdown = false)
            return
        }
        showUpNext(siblings[next], countdown = true)
    }

    // ---------------------------------------------------------------- up next

    private var countdownLeft = 0
    private val countdown = object : Runnable {
        override fun run() {
            countdownLeft--
            if (countdownLeft <= 0) { upNext.visibility = View.GONE; playSibling(1); return }
            findViewById<TextView>(R.id.upNextTitle).text = "הפרק הבא יתחיל בעוד $countdownLeft שניות"
            handler.postDelayed(this, 1000)
        }
    }

    private fun showUpNext(e: Smb.Entry, countdown: Boolean) {
        hideOverlay()
        upNext.visibility = View.VISIBLE
        findViewById<TextView>(R.id.upNextName).text = Files.pretty(e.name)
        val box = findViewById<LinearLayout>(R.id.upNextButtons)
        box.removeAllViews()
        val play = bigButton("נגן עכשיו", R.drawable.ic_play, 22f) { handler.removeCallbacks(this.countdown); upNext.visibility = View.GONE; playSibling(1) }
        val stop = bigButton("יציאה", R.drawable.ic_close, 22f) { handler.removeCallbacks(this.countdown); exit() }
        box.addView(play, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(16) })
        box.addView(stop, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        play.requestFocusFromTouch()
        if (countdown) {
            countdownLeft = UP_NEXT_SECONDS + 1
            handler.removeCallbacks(this.countdown)
            handler.post(this.countdown)
        } else findViewById<TextView>(R.id.upNextTitle).text = "הפרק הבא"
    }

    // ---------------------------------------------------------------- actions

    private fun siblingIndex(delta: Int): Int? {
        val i = siblings.indexOfFirst { it.name.equals(Files.nameOf(path), true) }
        if (i < 0) return null
        val j = i + delta
        return if (j in siblings.indices) j else null
    }

    private fun updateNavButtons() {
        prevBtn.visibility = if (siblingIndex(-1) != null) View.VISIBLE else View.GONE
        nextBtn.visibility = if (siblingIndex(1) != null) View.VISIBLE else View.GONE
    }

    private fun playSibling(delta: Int) {
        val j = siblingIndex(delta) ?: return
        handler.removeCallbacks(countdown)
        saveProgress()
        path = Files.join(Files.parent(path), siblings[j].name)
        prepare()
    }

    private fun togglePause() {
        val mp = player ?: return
        if (ended) return
        if (mp.isPlaying) mp.pause() else mp.play()
    }

    private fun seekBy(deltaMs: Long) {
        val mp = player ?: return
        if (!mp.isSeekable && lengthMs <= 0) return
        val len = if (lengthMs > 0) lengthMs else mp.length
        val base = if (seekTarget >= 0) seekTarget else mp.time
        val target = (base + deltaMs).coerceIn(0, (len - 2000).coerceAtLeast(0))
        seekTarget = target
        mp.time = target
        val sign = if (deltaMs >= 0) "⏩" else "⏪"
        seekToast.text = "$sign  ${Files.formatTime(target)}"
        seekToast.visibility = View.VISIBLE
        handler.removeCallbacks(clearSeek)
        handler.postDelayed(clearSeek, 1200)
    }

    private fun updateBar() {
        val mp = player ?: return
        val len = if (lengthMs > 0) lengthMs else mp.length
        val t = if (seekTarget >= 0) seekTarget else mp.time
        if (len > 0) {
            seekBar.progress = (t * 1000 / len).toInt().coerceIn(0, 1000)
            durationView.text = Files.formatTime(len)
        }
        timeView.text = Files.formatTime(t)
    }

    /**
     * Moving along the progress bar: the target moves immediately on screen, the actual
     * (slow, over the network) seek happens once the user stops pressing or presses OK.
     * Repeated presses take bigger steps: 30s, 1m, 2m, 5m, 10m.
     */
    private fun scrub(direction: Int, repeat: Int, eventTime: Long) {
        val mp = player ?: return
        val len = if (lengthMs > 0) lengthMs else mp.length
        if (len <= 0) return
        // Use the key's own timestamp: on a slow box, handling may lag but the presses were quick.
        scrubPresses = if (eventTime - lastScrubAt < 2000) scrubPresses + 1 else 0
        lastScrubAt = eventTime
        val n = maxOf(scrubPresses, repeat)
        val step = when {
            n < 3 -> 30_000L
            n < 6 -> 60_000L
            n < 10 -> 120_000L
            n < 16 -> 300_000L
            else -> 600_000L
        }
        val base = if (seekTarget >= 0) seekTarget else mp.time
        seekTarget = (base + direction * step).coerceIn(0, (len - 2000).coerceAtLeast(0))
        scrubPending = true
        updateBar()
        val sign = if (direction > 0) "⏩" else "⏪"
        val stepText = if (step < 60_000) "${step / 1000} שנ'" else "${step / 60_000} דק'"
        seekToast.text = "$sign  ${Files.formatTime(seekTarget)}   ($stepText)"
        seekToast.visibility = View.VISIBLE
        handler.removeCallbacks(clearSeek)
        handler.removeCallbacks(commitScrubRunnable)
        handler.postDelayed(commitScrubRunnable, 1000)
    }

    private val commitScrubRunnable = Runnable { commitScrub() }

    private fun commitScrub() {
        handler.removeCallbacks(commitScrubRunnable)
        if (!scrubPending) return
        scrubPending = false
        val mp = player ?: return
        if (seekTarget >= 0) mp.time = seekTarget
        handler.removeCallbacks(clearSeek)
        handler.postDelayed(clearSeek, 1200)
    }

    /** Number keys: 0 = start, 5 = middle, 9 = 90%. */
    private fun jumpToPercent(digit: Int) {
        val mp = player ?: return
        val len = if (lengthMs > 0) lengthMs else mp.length
        if (len <= 0) return
        handler.removeCallbacks(commitScrubRunnable)
        scrubPending = false
        val target = len * digit / 10
        seekTarget = target
        mp.time = target
        updateBar()
        seekToast.text = "${digit * 10}%   ${Files.formatTime(target)}"
        seekToast.visibility = View.VISIBLE
        handler.removeCallbacks(clearSeek)
        handler.postDelayed(clearSeek, 1500)
    }

    private val clearSeek = Runnable {
        seekTarget = -1
        seekToast.visibility = View.GONE
    }

    private fun subtitlesMenu() {
        val mp = player ?: return
        val tracks = mp.spuTracks ?: emptyArray()
        val current = mp.spuTrack
        val choices = tracks.map { t ->
            val name = if (t.id == -1) "ללא כתוביות" else trackName(t.name, "כתובית", t.id)
            Choice((if (t.id == current) "✓ " else "") + name, if (t.id == -1) R.drawable.ic_close else R.drawable.ic_subtitles) {
                mp.spuTrack = t.id
            }
        }.toMutableList()
        val delayMs = mp.spuDelay / 1000
        choices += Choice("כתוביות מוקדם יותר (חצי שנייה)", R.drawable.ic_rewind) {
            mp.spuDelay = mp.spuDelay - 500_000; subtitlesMenu()
        }
        choices += Choice("כתוביות מאוחר יותר (חצי שנייה)", R.drawable.ic_forward) {
            mp.spuDelay = mp.spuDelay + 500_000; subtitlesMenu()
        }
        val focus = tracks.indexOfFirst { it.id == current }.coerceAtLeast(0)
        val msg = if (tracks.isEmpty()) "לא נמצאו כתוביות לסרט הזה." else
            "הזזת כתוביות נוכחית: ${String.format(Locale.US, "%+.1f", delayMs / 1000.0)} שניות"
        showChoices("כתוביות", msg, choices, focus)
    }

    /** VLC names tracks like "Track 1 - [English]"; make that Hebrew-friendly. */
    private fun trackName(raw: String?, word: String, id: Int): String {
        if (raw.isNullOrBlank()) return "$word $id"
        return raw.replace(Regex("^Track", RegexOption.IGNORE_CASE), word)
            .replace("[Hebrew]", "[עברית]").replace("[English]", "[אנגלית]")
            .replace("[Russian]", "[רוסית]").replace("[Arabic]", "[ערבית]")
    }

    private fun audioMenu() {
        val mp = player ?: return
        val tracks = (mp.audioTracks ?: emptyArray()).filter { it.id != -1 }
        val current = mp.audioTrack
        if (tracks.isEmpty()) { showChoices("שפת שמע", "אין רצועות שמע נוספות.", listOf(Choice("סגור", R.drawable.ic_close) {})); return }
        val choices = tracks.map { t ->
            Choice((if (t.id == current) "✓ " else "") + trackName(t.name, "רצועה", t.id), R.drawable.ic_audio) { mp.audioTrack = t.id }
        }
        showChoices("שפת שמע", null, choices, tracks.indexOfFirst { it.id == current }.coerceAtLeast(0))
    }

    private fun exit() {
        saveProgress()
        finish()
    }

    // ---------------------------------------------------------------- overlay

    private fun showLoading(text: String) {
        loadingText.text = text
        loading.visibility = View.VISIBLE
    }

    private fun showOverlay(focusPlay: Boolean, focusBar: Boolean = false) {
        seekOnly = false
        overlay.visibility = View.VISIBLE
        controls.visibility = View.VISIBLE
        when {
            focusBar -> seekFrame.requestFocusFromTouch()
            focusPlay || currentFocus == null || (currentFocus?.parent != controls && currentFocus != seekFrame) -> playBtn.requestFocusFromTouch()
        }
        scheduleHide()
    }

    private fun hideOverlay() {
        handler.removeCallbacks(autoHide)
        overlay.visibility = View.GONE
        seekOnly = false
    }

    private val autoHide = Runnable {
        if (player?.isPlaying == true && openDialogs == 0) hideOverlay() else scheduleHide()
    }

    private fun scheduleHide() {
        handler.removeCallbacks(autoHide)
        handler.postDelayed(autoHide, HIDE_DELAY)
    }

    // ---------------------------------------------------------------- remote keys

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        val big = event.repeatCount >= 4
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> { togglePause(); showOverlay(false); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (player?.isPlaying == false) togglePause(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (player?.isPlaying == true) togglePause(); showOverlay(false); return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(if (big) 120_000 else 30_000); return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(if (big) -60_000 else -10_000); return true }
            KeyEvent.KEYCODE_MEDIA_NEXT -> { playSibling(1); return true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { playSibling(-1); return true }
            KeyEvent.KEYCODE_MEDIA_STOP -> { exit(); return true }
            KeyEvent.KEYCODE_CAPTIONS -> { subtitlesMenu(); return true }
        }
        if (upNext.visibility == View.VISIBLE) return super.dispatchKeyEvent(event)
        if (event.keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 && openDialogs == 0) {
            jumpToPercent(event.keyCode - KeyEvent.KEYCODE_0); return true
        }

        val overlayFull = overlay.visibility == View.VISIBLE && !seekOnly
        if (!overlayFull) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> { seekBy(if (big) 60_000 else 30_000); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> { seekBy(if (big) -60_000 else -10_000); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    togglePause(); showOverlay(true); return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> { showOverlay(false, focusBar = true); return true }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> {
                    showOverlay(true); return true
                }
            }
        } else {
            scheduleHide()
            if (currentFocus === seekFrame && openDialogs == 0) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { scrub(1, event.repeatCount, event.eventTime); return true }
                    KeyEvent.KEYCODE_DPAD_LEFT -> { scrub(-1, event.repeatCount, event.eventTime); return true }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            upNext.visibility == View.VISIBLE -> { handler.removeCallbacks(countdown); exit() }
            overlay.visibility == View.VISIBLE -> { if (scrubPending) commitScrub(); hideOverlay() }
            else -> exit()
        }
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onPause() {
        super.onPause()
        saveProgress()
    }

    override fun onStop() {
        super.onStop()
        saveProgress()
        if (!isFinishing) finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        val mp = player
        val vlc = libVlc
        player = null
        libVlc = null
        mp?.setEventListener(null)
        runCatching { mp?.detachViews() }
        vlcThread.execute {
            runCatching { mp?.stop() }
            runCatching { mp?.release() }
            runCatching { vlc?.release() }
        }
        vlcThread.shutdown()
    }
}
