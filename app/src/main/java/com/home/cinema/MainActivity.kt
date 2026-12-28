package com.home.cinema

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Home screen. Draws instantly from the cached listing of the root folder (or the share list),
 * then refreshes from the PC in the background without moving the remote's focus.
 */
class MainActivity : BaseActivity() {
    private lateinit var content: LinearLayout
    private lateinit var status: TextView
    private var items: List<Smb.Entry>? = null
    private var error: String? = null
    private var loading = false
    /** Which listing [items] belongs to, so a settings change triggers a reload. */
    private var loadedFor = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(56), dp(32), dp(56), dp(32))
            clipChildren = false; clipToPadding = false
        }
        scroll.addView(root)

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(label(getString(R.string.app_name), 40f, R.color.accent, bold = true))
        status = label("", 20f, R.color.text_dim).apply { gravity = Gravity.END; textAlignment = View.TEXT_ALIGNMENT_VIEW_END }
        header.addView(status, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)

        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        root.addView(content)
        setContentView(scroll)

        if (!Prefs.isConfigured()) {
            startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_FIRST_RUN, true))
        }
        // Test hook, only in debug builds: open a file directly.
        val debuggable = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        val ps = intent.getStringExtra("play_share")
        val pp = intent.getStringExtra("play_path")
        if (debuggable && ps != null && pp != null) startActivity(PlayerActivity.intent(this, ps, pp))
    }

    private fun listingKey() = "${Prefs.host}|${Prefs.rootShare}|${Prefs.rootPath}"

    override fun onResume() {
        super.onResume()
        if (!Prefs.isConfigured()) { render(); return }
        if (loadedFor != listingKey()) {
            loadedFor = listingKey()
            items = cached()
            error = null
        }
        render()
        load()
    }

    private fun cached(): List<Smb.Entry>? =
        if (Prefs.hasRoot()) Cache.get(Prefs.rootShare, Prefs.rootPath)
        else Cache.shares()?.map { Smb.Entry(it, true, 0) }

    private fun load() {
        if (loading) return
        loading = true
        val key = listingKey()
        updateStatus()
        lifecycleScope.launch {
            var changed: Boolean
            try {
                val list = withContext(Dispatchers.IO) {
                    if (Prefs.hasRoot()) Smb.listMedia(Prefs.rootShare, Prefs.rootPath)
                    else Smb.listShares().map { Smb.Entry(it, true, 0) }
                }
                changed = list != items || error != null
                if (key == listingKey()) { items = list; error = null }
            } catch (e: Exception) {
                changed = error == null
                error = Smb.describe(e)
            }
            loading = false
            if (changed) render() else updateStatus()
        }
    }

    private fun updateStatus() {
        if (!Prefs.isConfigured()) { status.text = ""; return }
        status.setTextColor(ContextCompat.getColor(this, if (error != null && items != null) R.color.error else R.color.text_dim))
        status.text = when {
            loading && items != null -> "מתעדכן מהמחשב..."
            error != null && items != null -> "המחשב לא זמין – מוצגת הרשימה האחרונה"
            else -> "מחשב: ${Prefs.host}"
        }
    }

    private fun section(title: String) {
        val t = label(title, 26f, R.color.text_dim, bold = true)
        t.setPadding(0, dp(28), 0, dp(10))
        content.addView(t)
    }

    private fun grid(buttons: List<View>, columns: Int) {
        buttons.chunked(columns).forEach { rowItems ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
            rowItems.forEachIndexed { i, b ->
                row.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = if (i < columns - 1) dp(20) else 0
                    bottomMargin = dp(18)
                })
            }
            repeat(columns - rowItems.size) { row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { marginEnd = dp(20) }) }
            content.addView(row)
        }
    }

    private fun render() {
        val focusedTag = currentFocus?.tag as? String
        content.removeAllViews()
        updateStatus()
        var firstFocus: View? = null

        if (!Prefs.isConfigured()) {
            content.addView(label("עדיין לא הוגדר חיבור למחשב.", 26f).apply { setPadding(0, dp(40), 0, dp(20)) })
            val b = bigButton("הגדרת חיבור למחשב", R.drawable.ic_settings) { openSettings() }
            content.addView(b, LinearLayout.LayoutParams(dp(480), ViewGroup.LayoutParams.WRAP_CONTENT))
            b.requestFocusFromTouch()
            return
        }

        // Continue watching
        val recent = Prefs.continueWatching(6)
        if (recent.isNotEmpty()) {
            section("המשך צפייה")
            val btns = recent.map { p ->
                bigButton("${Files.pretty(Files.nameOf(p.path))}   ·   ${Files.formatTime(p.pos)}", R.drawable.ic_play, 22f) {
                    startActivity(PlayerActivity.intent(this, p.share, p.path))
                }.also { b ->
                    b.tag = "cw:${p.share}:${p.path}"
                    b.setOnLongClickListener { askRemove(p); true }
                }
            }
            grid(btns, 2)
            firstFocus = btns.first()
        }

        section(if (Prefs.hasRoot()) Prefs.rootDisplay().trimStart('/').replace("/", " / ") else "תיקיות במחשב")
        val list = items
        when {
            list == null && error == null -> content.addView(label("מתחבר למחשב...", 26f).apply { setPadding(0, dp(10), 0, dp(10)) })
            list == null -> {
                content.addView(label(error!!, 24f, R.color.error).apply { setPadding(0, dp(6), 0, dp(16)) })
                val retry = bigButton("נסה שוב", R.drawable.ic_refresh) { Smb.reset(); load() }.apply { tag = "retry" }
                content.addView(retry, LinearLayout.LayoutParams(dp(360), ViewGroup.LayoutParams.WRAP_CONTENT))
                if (firstFocus == null) firstFocus = retry
            }
            list.isEmpty() -> content.addView(label(
                if (Prefs.hasRoot()) "התיקייה ריקה – אין בה סרטים או תיקיות."
                else "לא נמצאו תיקיות משותפות במחשב.\nשתף תיקייה במחשב או הקלד את שמה במסך ההגדרות.", 24f
            ))
            else -> {
                val btns = list.map { e -> tile(e) }
                grid(btns, 3)
                if (firstFocus == null) firstFocus = btns.first()
            }
        }

        section("")
        val settings = bigButton("הגדרות", R.drawable.ic_settings) { openSettings() }.apply { tag = "settings" }
        val refresh = bigButton("רענון", R.drawable.ic_refresh) { Smb.reset(); load() }.apply { tag = "refresh" }
        val all = bigButton("כל התיקיות", R.drawable.ic_computer) {
            startActivity(BrowseActivity.intent(this, "", ""))
        }.apply { tag = "all" }
        grid(if (Prefs.hasRoot()) listOf(all, settings, refresh) else listOf(settings, refresh, View(this)), 3)

        val keep = focusedTag?.let { content.findViewWithTag<View>(it) }
        val target = keep ?: firstFocus ?: settings
        target.requestFocusFromTouch()
        // On a cold start the window isn't ready yet; try again once it has been laid out.
        content.post { if (currentFocus == null || !target.isFocused && currentFocus?.tag == null) target.requestFocusFromTouch() }
        content.postDelayed({ if (currentFocus?.tag == null) target.requestFocusFromTouch() }, 400)
    }

    private fun tile(e: Smb.Entry): View {
        val share: String
        val path: String
        if (Prefs.hasRoot()) { share = Prefs.rootShare; path = Files.join(Prefs.rootPath, e.name) }
        else { share = e.name; path = "" }
        val text = if (e.isDir) e.name else Files.pretty(e.name)
        return bigButton(text, if (e.isDir) R.drawable.ic_folder else R.drawable.ic_movie, 26f) {
            if (e.isDir) startActivity(BrowseActivity.intent(this, share, path))
            else startActivity(PlayerActivity.intent(this, share, path))
        }.apply {
            minHeight = dp(96)
            tag = "item:${e.name}"
        }
    }

    private fun askRemove(p: Prefs.Progress) {
        showChoices(
            "הסרה מ\"המשך צפייה\"?", Files.pretty(Files.nameOf(p.path)),
            listOf(
                Choice("הסר מהרשימה", R.drawable.ic_close) { Prefs.removeFromContinue(p); render() },
                Choice("ביטול", R.drawable.ic_back) {}
            )
        )
    }

    private fun openSettings() = startActivity(Intent(this, SettingsActivity::class.java))
}
