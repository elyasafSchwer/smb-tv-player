package com.home.cinema

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.text.method.DigitsKeyListener
import android.text.method.PasswordTransformationMethod
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : BaseActivity() {
    companion object { const val EXTRA_FIRST_RUN = "first" }

    private lateinit var host: EditText
    private lateinit var hostTitle: TextView
    private lateinit var hostModeBtn: TextView
    private lateinit var user: EditText
    private lateinit var pass: EditText
    private lateinit var showPassBtn: TextView
    private lateinit var domain: EditText
    private lateinit var shares: EditText
    private lateinit var root: EditText
    private lateinit var status: TextView
    private lateinit var subButtons: List<TextView>
    private lateinit var autoNextBtn: TextView
    private var subScale = Prefs.subScale
    private var autoNext = Prefs.autoNext
    private var hostIsName = Prefs.hostIsName
    private var passVisible = false
    /** Set when we sent the user to pick a root folder right after connecting. */
    private var finishAfterPick = false

    private val subSizes = listOf("קטן" to 75, "רגיל" to 100, "גדול" to 130, "ענק" to 165)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        val root0 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(56), dp(28), dp(56), dp(40))
            clipChildren = false; clipToPadding = false
        }
        scroll.addView(root0)
        root0.addView(label("הגדרות חיבור למחשב", 36f, R.color.accent, bold = true))
        root0.addView(label("לחץ על שדה כדי להקליד. בסיום לחץ \"שמור והתחבר\".", 20f, R.color.text_dim).apply { setPadding(0, dp(4), 0, dp(12)) })

        hostTitle = fieldTitle(root0, "")
        val hostRow = row(root0)
        host = editText(Prefs.host)
        hostRow.addView(host, LinearLayout.LayoutParams(dp(520), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(20) })
        hostModeBtn = bigButton("", null, 20f) { hostIsName = !hostIsName; applyHostMode(); host.requestFocus() }
        hostRow.addView(hostModeBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        applyHostMode()

        fieldTitle(root0, "שם משתמש במחשב")
        user = editText(Prefs.user, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        root0.addView(user, LinearLayout.LayoutParams(dp(520), ViewGroup.LayoutParams.WRAP_CONTENT))

        fieldTitle(root0, "סיסמה")
        val passRow = row(root0)
        pass = editText(Prefs.pass)
        passRow.addView(pass, LinearLayout.LayoutParams(dp(520), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(20) })
        showPassBtn = bigButton("הצג סיסמה", null, 20f) { passVisible = !passVisible; applyPassMode() }
        passRow.addView(showPassBtn)
        applyPassMode()

        fieldTitle(root0, "תיקייה ראשית – מה שיוצג במסך הבית (למשל sdarot)")
        val rootRow = row(root0)
        root = editText(Prefs.rootDisplay(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        root.hint = "ריק = כל התיקיות המשותפות"
        rootRow.addView(root, LinearLayout.LayoutParams(dp(520), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(20) })
        rootRow.addView(bigButton("בחר מהמחשב...", R.drawable.ic_folder, 20f) { pickRoot(afterConnect = false) })

        fieldTitle(root0, "דומיין / קבוצת עבודה (בדרך כלל להשאיר ריק)")
        domain = editText(Prefs.domain, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        root0.addView(domain, LinearLayout.LayoutParams(dp(520), ViewGroup.LayoutParams.WRAP_CONTENT))

        fieldTitle(root0, "שמות תיקיות משותפות (לא חובה – רק אם המחשב לא מציג אותן)")
        shares = editText(Prefs.manualShares, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        root0.addView(shares, LinearLayout.LayoutParams(dp(520), ViewGroup.LayoutParams.WRAP_CONTENT))

        // Subtitle size
        root0.addView(label("גודל כתוביות", 24f, bold = true).apply { setPadding(0, dp(28), 0, dp(8)) })
        val subRow = row(root0)
        subButtons = subSizes.map { (_, value) ->
            bigButton("", null, 22f) { subScale = value; refreshToggles() }.also { b ->
                b.gravity = Gravity.CENTER
                b.textAlignment = View.TEXT_ALIGNMENT_CENTER
                subRow.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(16) })
            }
        }

        root0.addView(label("סדרות", 24f, bold = true).apply { setPadding(0, dp(28), 0, dp(8)) })
        autoNextBtn = bigButton("", null, 22f) { autoNext = !autoNext; refreshToggles() }
        root0.addView(autoNextBtn, LinearLayout.LayoutParams(dp(560), ViewGroup.LayoutParams.WRAP_CONTENT))

        status = label("", 22f).apply { setPadding(0, dp(24), 0, dp(8)) }
        root0.addView(status)

        val actions = row(root0)
        val save = bigButton("שמור והתחבר", R.drawable.ic_check, 26f) { saveAndTest() }
        saveBtn = save
        val cancel = bigButton("ביטול", R.drawable.ic_close, 26f) { finish() }
        actions.addView(save, LinearLayout.LayoutParams(dp(380), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(20) })
        actions.addView(cancel, LinearLayout.LayoutParams(dp(260), ViewGroup.LayoutParams.WRAP_CONTENT))

        root0.addView(label(
            "טיפים:\n" +
                "• במחשב Windows: קליק ימני על התיקייה ← מאפיינים ← שיתוף ← שיתוף מתקדם.\n" +
                "• אם נכנסים ל-Windows עם חשבון Microsoft, שם המשתמש הוא כתובת המייל והסיסמה היא סיסמת החשבון.\n" +
                "• כדאי לקבוע למחשב כתובת IP קבועה בנתב.",
            18f, R.color.text_dim
        ).apply { setPadding(0, dp(28), 0, 0) })

        setContentView(scroll)
        refreshToggles()
        val first = if (Prefs.host.isBlank()) host else save
        first.requestFocusFromTouch()
        scroll.post { first.requestFocusFromTouch(); if (first === save) scroll.smoothScrollTo(0, save.bottom) }
    }

    override fun onResume() {
        super.onResume()
        window.decorView.post { if (currentFocus == null) saveBtn?.requestFocusFromTouch() }
    }

    private var saveBtn: View? = null

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Back from the folder picker.
        root.setText(Prefs.rootDisplay())
        if (finishAfterPick && Prefs.hasRoot()) finish()
    }

    // ---------------------------------------------------------------- fields

    private fun row(parent: LinearLayout) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false; clipToPadding = false
        parent.addView(this)
    }

    private fun fieldTitle(parent: LinearLayout, text: String) =
        label(text, 20f).apply { setPadding(0, dp(16), 0, dp(6)); parent.addView(this) }

    private fun editText(value: String, type: Int = InputType.TYPE_CLASS_TEXT): EditText {
        val e = EditText(this)
        // singleLine must come BEFORE inputType, otherwise it silently un-masks passwords.
        e.isSingleLine = true
        e.inputType = type
        e.setText(value)
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
        e.setTextColor(ContextCompat.getColor(this, R.color.bg))
        e.setHintTextColor(0xFF7A8296.toInt())
        e.setBackgroundResource(R.drawable.edit_bg)
        e.setPadding(dp(18), dp(12), dp(18), dp(12))
        e.imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        e.textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        e.textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        e.setOnKeyListener { v, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                v.focusSearch(View.FOCUS_DOWN)?.requestFocus(); true
            } else false
        }
        return e
    }

    private fun applyHostMode() {
        val text = host.text.toString()
        if (hostIsName) {
            host.keyListener = null
            host.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_URI
            hostTitle.text = "שם המחשב ברשת (למשל DESKTOP-1234)"
            hostModeBtn.text = "הקלד כתובת IP"
        } else {
            host.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            host.keyListener = DigitsKeyListener.getInstance("0123456789.:")
            hostTitle.text = "כתובת IP של המחשב (למשל 192.168.1.20)"
            hostModeBtn.text = "הקלד שם מחשב"
        }
        host.setText(text)
        host.setSelection(host.text.length)
    }

    private fun applyPassMode() {
        pass.inputType = InputType.TYPE_CLASS_TEXT or
            if (passVisible) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
        pass.transformationMethod = if (passVisible) null else PasswordTransformationMethod.getInstance()
        pass.setSelection(pass.text.length)
        showPassBtn.text = if (passVisible) "הסתר סיסמה" else "הצג סיסמה"
    }

    private fun refreshToggles() {
        subButtons.forEachIndexed { i, b ->
            val (name, value) = subSizes[i]
            b.text = if (value == subScale) "✓ $name" else name
        }
        autoNextBtn.text = if (autoNext) "✓ ניגון אוטומטי של הפרק הבא: פעיל" else "ניגון אוטומטי של הפרק הבא: כבוי"
    }

    // ---------------------------------------------------------------- save

    private fun setStatus(text: String, color: Int) {
        status.setTextColor(ContextCompat.getColor(this, color))
        status.text = text
    }

    /** Store everything typed so far. Returns false if the address is missing. */
    private fun saveFields(): Boolean {
        val h = host.text.toString().trim()
        if (h.isEmpty()) {
            setStatus(if (hostIsName) "יש להקליד את שם המחשב." else "יש להקליד את כתובת ה-IP של המחשב.", R.color.error)
            host.requestFocus()
            return false
        }
        val connectionChanged = h != Prefs.host || user.text.toString().trim() != Prefs.user ||
            pass.text.toString() != Prefs.pass || domain.text.toString().trim() != Prefs.domain
        Prefs.host = h
        Prefs.hostIsName = hostIsName
        Prefs.user = user.text.toString().trim()
        Prefs.pass = pass.text.toString()
        Prefs.domain = domain.text.toString().trim()
        Prefs.manualShares = shares.text.toString()
        Prefs.subScale = subScale
        Prefs.autoNext = autoNext
        val (rs, rp) = Prefs.parseRoot(root.text.toString())
        Prefs.rootShare = rs
        Prefs.rootPath = rp
        if (connectionChanged) {
            Cache.clear()
            Smb.reset()
        }
        return true
    }

    private fun pickRoot(afterConnect: Boolean) {
        if (!saveFields()) return
        finishAfterPick = afterConnect
        startActivity(BrowseActivity.pickIntent(this))
    }

    private fun saveAndTest() {
        if (!saveFields()) return
        setStatus("מתחבר למחשב...", R.color.text)
        lifecycleScope.launch {
            try {
                val msg = withContext(Dispatchers.IO) {
                    if (Prefs.hasRoot()) {
                        val n = Smb.listMedia(Prefs.rootShare, Prefs.rootPath).size
                        "התחברות הצליחה! בתיקייה ${Prefs.rootDisplay()} יש $n פריטים."
                    } else {
                        val n = Smb.listShares().size
                        "התחברות הצליחה! נמצאו $n תיקיות משותפות."
                    }
                }
                setStatus(msg, R.color.ok)
                if (!Prefs.hasRoot()) {
                    setStatus("$msg\nעכשיו בחר את התיקייה הראשית שתוצג במסך הבית.", R.color.ok)
                    status.postDelayed({ if (!isFinishing) pickRoot(afterConnect = true) }, 1200)
                } else status.postDelayed({ if (!isFinishing) finish() }, 1200)
            } catch (e: Exception) {
                setStatus("ההגדרות נשמרו, אבל: " + Smb.describe(e), R.color.error)
            }
        }
    }
}
