package com.home.cinema

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One folder on the PC. share == "" means the list of shared folders itself.
 * In pick mode the user is choosing the root folder for the home screen.
 */
class BrowseActivity : BaseActivity() {
    companion object {
        private const val EXTRA_SHARE = "share"
        private const val EXTRA_PATH = "path"
        private const val EXTRA_PICK = "pick"
        fun intent(ctx: Context, share: String, path: String, pick: Boolean = false) =
            Intent(ctx, BrowseActivity::class.java).putExtra(EXTRA_SHARE, share).putExtra(EXTRA_PATH, path).putExtra(EXTRA_PICK, pick)
        fun pickIntent(ctx: Context) = intent(ctx, "", "", pick = true)
    }

    private lateinit var share: String
    private lateinit var path: String
    private var pick = false
    private lateinit var list: RecyclerView
    private lateinit var message: TextView
    private lateinit var retryHolder: FrameLayout
    private val adapter = EntryAdapter()
    private var shown = false
    private var loading = false
    private val topButtons = mutableListOf<View>()

    private val sharesMode get() = share.isEmpty()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_browse)
        share = intent.getStringExtra(EXTRA_SHARE) ?: ""
        path = intent.getStringExtra(EXTRA_PATH) ?: ""
        pick = intent.getBooleanExtra(EXTRA_PICK, false)

        val title = findViewById<TextView>(R.id.title)
        val sub = findViewById<TextView>(R.id.path)
        when {
            sharesMode -> {
                title.text = if (pick) "בחר תיקייה ראשית" else "כל התיקיות במחשב"
                sub.text = if (pick) "היכנס לתיקייה הרצויה (למשל sdarot) ולחץ \"בחר תיקייה זו\"" else ""
            }
            else -> {
                title.text = if (path.isEmpty()) share else Files.nameOf(path)
                sub.text = "/" + (listOf(share) + path.split('\\').filter { it.isNotEmpty() }).joinToString(" / ")
            }
        }

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false; setPadding(dp(14), dp(8), dp(14), dp(8)) }
        val lp = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(16) } }
        if (pick && !sharesMode) {
            val choose = bigButton("בחר תיקייה זו", R.drawable.ic_check, 22f) { choose() }
            top.addView(choose, lp())
            topButtons += choose
        }
        val back = bigButton("חזרה", R.drawable.ic_back, 22f) { finish() }
        top.addView(back, lp())
        topButtons += back
        if (!pick) {
            val home = bigButton("דף הבית", R.drawable.ic_home, 22f) {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            top.addView(home, lp())
            topButtons += home
        }
        findViewById<FrameLayout>(R.id.topButtons).addView(top)

        message = findViewById(R.id.message)
        retryHolder = findViewById(R.id.retryHolder)
        list = findViewById(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.itemAnimator = null

        // Instant: show what we saw last time, then refresh from the PC in the background.
        cached()?.let { show(it, focus = true) }
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (shown) adapter.notifyDataSetChanged()
    }

    private fun filterForMode(l: List<Smb.Entry>) = if (pick) l.filter { it.isDir } else l

    private fun cached(): List<Smb.Entry>? =
        (if (sharesMode) Cache.shares()?.map { Smb.Entry(it, true, 0) } else Cache.get(share, path))?.let(::filterForMode)

    /** While nothing is on screen, don't let a quick OK press land on "back" by accident. */
    private fun setTopFocusable(on: Boolean) = topButtons.forEach { it.isFocusable = on }

    private fun refresh() {
        if (loading) return
        loading = true
        retryHolder.removeAllViews()
        if (!shown) {
            setTopFocusable(false)
            message.visibility = View.VISIBLE
            message.setTextColor(ContextCompat.getColor(this, R.color.text))
            message.text = "טוען..."
        }
        lifecycleScope.launch {
            try {
                val entries = withContext(Dispatchers.IO) {
                    if (sharesMode) Smb.listShares().map { Smb.Entry(it, true, 0) }
                    else Smb.listMedia(share, path)
                }.let(::filterForMode)
                loading = false
                if (!shown || entries != adapter.items) show(entries, focus = !shown)
            } catch (e: Exception) {
                loading = false
                if (shown) {
                    // Keep the (cached) listing usable; just say it may be out of date.
                    message.visibility = View.VISIBLE
                    message.setTextColor(ContextCompat.getColor(this@BrowseActivity, R.color.error))
                    message.text = "לא ניתן להתעדכן מהמחשב – מוצגת הרשימה האחרונה.  " + Smb.describe(e)
                } else {
                    setTopFocusable(true)
                    message.setTextColor(ContextCompat.getColor(this@BrowseActivity, R.color.error))
                    message.text = Smb.describe(e)
                    retryHolder.addView(bigButton("נסה שוב", R.drawable.ic_refresh) { refresh() }.also { it.requestFocusFromTouch() })
                }
            }
        }
    }

    private fun show(entries: List<Smb.Entry>, focus: Boolean) {
        // Remember which row had focus so a background refresh doesn't move the cursor.
        val focusedName = list.focusedChild?.let { list.getChildAdapterPosition(it) }
            ?.takeIf { it in adapter.items.indices }?.let { adapter.items[it].name }
        shown = true
        adapter.items = entries
        adapter.notifyDataSetChanged()
        retryHolder.removeAllViews()
        if (entries.isEmpty()) {
            setTopFocusable(true)
            message.visibility = View.VISIBLE
            message.setTextColor(ContextCompat.getColor(this, R.color.text))
            message.text = when {
                sharesMode -> "לא נמצאו תיקיות משותפות במחשב.\nשתף תיקייה במחשב או הקלד את שמה במסך ההגדרות."
                pick -> "אין כאן תיקיות משנה. אפשר לבחור את התיקייה הזו."
                else -> "אין כאן סרטים או תיקיות."
            }
            (topButtons.first()).requestFocusFromTouch()
            return
        }
        message.visibility = View.GONE
        val idx = focusedName?.let { n -> entries.indexOfFirst { it.name == n } }?.takeIf { it >= 0 }
        when {
            idx != null -> focusItem(idx, 0)
            focus || list.focusedChild != null -> focusItem(0, 0)
            else -> setTopFocusable(true)
        }
    }

    /** Put the remote's focus on a row once it is laid out, then re-enable the top buttons. */
    private fun focusItem(pos: Int, attempt: Int) {
        if (attempt == 0) list.scrollToPosition(pos)
        list.post {
            val v = list.findViewHolderForAdapterPosition(pos)?.itemView
            if (v != null) {
                v.requestFocusFromTouch()
                setTopFocusable(true)
            } else if (attempt < 20) {
                list.postDelayed({ focusItem(pos, attempt + 1) }, 50)
            } else setTopFocusable(true)
        }
    }

    private fun choose() {
        Prefs.rootShare = share
        Prefs.rootPath = path
        startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    private fun open(e: Smb.Entry) {
        when {
            sharesMode -> startActivity(intent(this, e.name, "", pick))
            e.isDir -> startActivity(intent(this, share, Files.join(path, e.name), pick))
            else -> startActivity(PlayerActivity.intent(this, share, Files.join(path, e.name)))
        }
    }

    private fun options(e: Smb.Entry) {
        if (e.isDir) return
        val p = Files.join(path, e.name)
        val prog = Prefs.getProgress(share, p)
        val choices = mutableListOf(
            Choice("נגן מההתחלה", R.drawable.ic_restart) {
                Prefs.clearProgress(share, p)
                startActivity(PlayerActivity.intent(this, share, p))
            }
        )
        if (prog?.watched == true) choices += Choice("סמן כלא נצפה", R.drawable.ic_close) { Prefs.clearProgress(share, p); adapter.notifyDataSetChanged() }
        else choices += Choice("סמן כנצפה", R.drawable.ic_check) { Prefs.saveProgress(share, p, 1000, 1000); adapter.notifyDataSetChanged() }
        choices += Choice("ביטול", R.drawable.ic_back) {}
        showChoices(Files.pretty(e.name), null, choices)
    }

    inner class EntryAdapter : RecyclerView.Adapter<EntryAdapter.VH>() {
        var items: List<Smb.Entry> = emptyList()

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.icon)
            val name: TextView = v.findViewById(R.id.name)
            val info: TextView = v.findViewById(R.id.info)
            val progress: ProgressBar = v.findViewById(R.id.progress)
            val badge: ImageView = v.findViewById(R.id.badge)
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_entry, parent, false)
            val tint = ContextCompat.getColorStateList(parent.context, R.color.btn_text)
            val vh = VH(v)
            vh.icon.imageTintList = tint
            vh.badge.imageTintList = tint
            v.setOnFocusChangeListener { view, has ->
                vh.name.isSelected = has
                view.animate().scaleX(if (has) 1.02f else 1f).scaleY(if (has) 1.02f else 1f).setDuration(120).start()
            }
            v.setOnClickListener { vh.bindingAdapterPosition.takeIf { it >= 0 }?.let { open(items[it]) } }
            v.setOnLongClickListener { vh.bindingAdapterPosition.takeIf { it >= 0 }?.let { options(items[it]) }; true }
            return vh
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val e = items[position]
            if (e.isDir) {
                h.icon.setImageResource(R.drawable.ic_folder)
                h.name.text = e.name
                h.info.text = if (sharesMode) "תיקייה משותפת" else "תיקייה"
                h.progress.visibility = View.GONE
                h.badge.visibility = View.GONE
                return
            }
            h.icon.setImageResource(R.drawable.ic_movie)
            h.name.text = Files.pretty(e.name)
            val prog = Prefs.getProgress(share, Files.join(path, e.name))
            val size = Files.humanSize(e.size)
            when {
                prog?.watched == true -> {
                    h.info.text = "נצפה  ·  $size"
                    h.badge.visibility = View.VISIBLE
                    h.progress.visibility = View.GONE
                }
                prog != null && prog.pos > 10_000 -> {
                    h.info.text = "נעצר ב-${Files.formatTime(prog.pos)} מתוך ${Files.formatTime(prog.len)}  ·  $size"
                    h.badge.visibility = View.GONE
                    h.progress.visibility = View.VISIBLE
                    h.progress.progress = (prog.fraction * 1000).toInt()
                }
                else -> {
                    h.info.text = size
                    h.badge.visibility = View.GONE
                    h.progress.visibility = View.GONE
                }
            }
        }
    }
}
