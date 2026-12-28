package com.home.cinema

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/** All screens are right-to-left (Hebrew) regardless of the TV's system language. */
open class BaseActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
    }
}

fun Context.dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

/** Grow slightly when focused so it's obvious where the remote is pointing. */
fun View.focusZoom(scale: Float = 1.06f) {
    val prev = onFocusChangeListener
    setOnFocusChangeListener { v, has ->
        prev?.onFocusChange(v, has)
        v.animate().scaleX(if (has) scale else 1f).scaleY(if (has) scale else 1f).setDuration(120).start()
        if (v is TextView) v.isSelected = has // marquee
    }
}

/** A big, high-contrast, remote-friendly button. */
fun Context.bigButton(text: String, icon: Int? = null, textSize: Float = 24f, onClick: (View) -> Unit): TextView {
    val b = TextView(this)
    b.text = text
    b.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSize)
    b.setTextColor(ContextCompat.getColorStateList(this, R.color.btn_text))
    b.setBackgroundResource(R.drawable.btn_bg)
    b.isFocusable = true
    b.isClickable = true
    b.gravity = Gravity.CENTER_VERTICAL or Gravity.START
    b.textAlignment = View.TEXT_ALIGNMENT_VIEW_START
    b.setPadding(dp(24), dp(16), dp(24), dp(16))
    b.minHeight = dp(72)
    b.setSingleLine(true)
    b.ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
    b.marqueeRepeatLimit = -1
    if (icon != null) {
        val d = ContextCompat.getDrawable(this, icon)!!.mutate()
        d.setBounds(0, 0, dp(40), dp(40))
        b.setCompoundDrawablesRelative(d, null, null, null)
        b.compoundDrawablePadding = dp(16)
        b.compoundDrawableTintList = ContextCompat.getColorStateList(this, R.color.btn_text)
    }
    b.setOnClickListener(onClick)
    b.focusZoom(1.04f)
    return b
}

fun Context.label(text: String, sizeSp: Float = 22f, colorRes: Int = R.color.text, bold: Boolean = false): TextView =
    TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(ContextCompat.getColor(context, colorRes))
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

/** Number of our dialogs currently showing (the player keeps its controls up meanwhile). */
var openDialogs = 0

class Choice(val text: String, val icon: Int? = null, val action: () -> Unit)

/**
 * Remote-friendly dialog: a title, optional message, and a column of big buttons.
 * [focusIndex] picks which button starts focused.
 */
fun Activity.showChoices(
    title: String,
    message: String? = null,
    choices: List<Choice>,
    focusIndex: Int = 0,
    onCancel: (() -> Unit)? = null
): Dialog {
    val dialog = Dialog(this, R.style.BigDialog)
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        setBackgroundResource(R.drawable.panel_bg)
        setPadding(dp(16), dp(28), dp(16), dp(28))
        clipChildren = false; clipToPadding = false
    }
    root.addView(label(title, 28f, bold = true).apply { setPadding(dp(24), 0, dp(24), 0) })
    if (message != null) {
        root.addView(label(message, 20f, R.color.text_dim).apply { setPadding(dp(24), dp(8), dp(24), 0) })
    }
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), dp(8)); clipChildren = false; clipToPadding = false }
    val buttons = choices.map { c ->
        bigButton(c.text, c.icon, 22f) { dialog.dismiss(); c.action() }.also { btn ->
            list.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14)
            })
        }
    }
    val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false; clipChildren = false; addView(list) }
    root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    dialog.setContentView(root)
    dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.6).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
    dialog.setOnCancelListener { onCancel?.invoke() }
    dialog.show()
    openDialogs++
    dialog.setOnDismissListener { openDialogs-- }
    // Cap height so long lists scroll instead of overflowing the screen.
    val maxH = (resources.displayMetrics.heightPixels * 0.88).toInt()
    root.post {
        if (root.height > maxH) dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.6).toInt(), maxH)
    }
    val target = buttons.getOrNull(focusIndex.coerceIn(0, (buttons.size - 1).coerceAtLeast(0)))
    target?.requestFocusFromTouch()
    target?.post { target.requestFocusFromTouch() }
    target?.postDelayed({ if (dialog.isShowing && dialog.currentFocus == null) target.requestFocusFromTouch() }, 300)
    return dialog
}

fun Activity.showError(message: String, onRetry: (() -> Unit)? = null) {
    val choices = mutableListOf<Choice>()
    if (onRetry != null) choices += Choice("נסה שוב", R.drawable.ic_refresh, onRetry)
    choices += Choice("סגור", R.drawable.ic_close) {}
    showChoices("אופס...", message, choices)
}
