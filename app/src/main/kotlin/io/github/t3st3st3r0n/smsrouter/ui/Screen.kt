package io.github.t3st3st3r0n.smsrouter.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.*
import android.widget.*
import io.github.t3st3st3r0n.smsrouter.App
import io.github.t3st3st3r0n.smsrouter.R
import java.util.concurrent.Executors

abstract class Screen : Activity() {
    internal lateinit var page: LinearLayout
    internal var ready = false
    internal var confirmation: AlertDialog? = null
    protected val app get() = application as App
    protected val itemId get() = intent.getStringExtra("id")
    private lateinit var errorText: TextView
    private var container: LinearLayout? = null
    private var generation = 0

    companion object {
        internal var overrideConfig: Configuration? = null
        private val worker = Executors.newSingleThreadExecutor()
        private val requests = Executors.newFixedThreadPool(2)
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(overrideConfig?.let { base.createConfigurationContext(it) } ?: base)
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = resources.configuration.layoutDirection
            setBackgroundColor(getColor(R.color.paper))
            setPadding(dp(20), dp(16), dp(20), dp(36))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(page)
            fitsSystemWindows = true
        }
        setContentView(scroll)
        render()
    }

    protected abstract fun render()

    protected fun secure() = window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

    protected fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()

    protected fun startPage(title: Int) {
        ready = false
        generation++
        page.removeAllViews()
        if (this !is HomeActivity) {
            button(getString(R.string.back), "back") { finish() }.apply {
                layoutParams.width = ViewGroup.LayoutParams.WRAP_CONTENT
                setCompoundDrawablesRelativeWithIntrinsicBounds(android.R.drawable.ic_menu_revert, 0, 0, 0)
            }
        } else {
            label(getString(R.string.app_name), 18, R.color.accent, true).apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.router_icon, 0, 0, 0)
                compoundDrawablePadding = dp(12)
            }
        }
        label(getString(title), 30, R.color.ink, true)
        errorText = label("", 16, R.color.danger, true).apply {
            tag = "error"
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
    }

    protected fun problem(id: Int) {
        errorText.setText(id)
        errorText.visibility = View.VISIBLE
        errorText.post { (page.parent as ScrollView).smoothScrollTo(0, 0) }
    }

    private fun shape(color: Int, radius: Int = 16) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(getColor(color))
    }

    private fun <T : View> add(view: T, space: Int = 6): T {
        val params = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(space) }
        (container ?: page).addView(view, params)
        return view
    }

    protected fun card(tint: Boolean = false, draw: () -> Unit) {
        val outer = container
        container = add(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(16))
            background = shape(if (tint) R.color.tint else R.color.panel, 20)
        }, 14)
        try { draw() } finally { container = outer }
    }

    protected fun section(title: Int, key: String, expanded: Boolean, draw: () -> Unit) {
        lateinit var content: LinearLayout
        fun caption(open: Boolean) = getString(if (open) R.string.collapse else R.string.expand, getString(title))
        button(caption(expanded), key) {
            val show = content.visibility != View.VISIBLE
            content.visibility = if (show) View.VISIBLE else View.GONE
            page.findViewWithTag<Button>(key).text = caption(show)
        }
        val outer = container
        content = add(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (expanded) View.VISIBLE else View.GONE
            background = shape(R.color.panel)
            setPadding(dp(14), dp(6), dp(14), dp(16))
        })
        container = content
        try { draw() } finally { container = outer }
    }

    protected fun fieldList(title: Int, key: String, values: List<Pair<String, String>>,
                            privateFields: MutableList<EditText>): () -> List<Pair<String, String>> {
        heading(title)
        val rows = mutableListOf<Pair<EditText, EditText>>()
        val list = add(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL })
        fun append(name: String, value: String) {
            val outer = container
            container = list
            val n = rows.size
            try {
                val left = field(R.string.field_key, "$key-key$n", name, secret = true)
                val right = field(R.string.field_value, "$key-value$n", value, secret = true, multi = true)
                if (privateFields.firstOrNull()?.transformationMethod == null) {
                    left.transformationMethod = null
                    right.transformationMethod = null
                }
                privateFields.addAll(listOf(left, right))
                rows.add(left to right)
            } finally { container = outer }
        }
        values.forEach { (k, v) -> append(k, v) }
        action(R.string.add_field, key) {
            append("", "")
            rows.last().first.requestFocus()
        }
        return { rows.map { (k, v) -> k.value() to v.value() }.filterNot { it.first.isEmpty() && it.second.isEmpty() } }
    }

    protected fun label(value: String, size: Int = 15, color: Int = R.color.muted, bold: Boolean = false) =
        add(TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(getColor(color))
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setLineSpacing(dp(2).toFloat(), 1f)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        })

    /** Keeps the plus of a phone number on its left in Persian. A name keeps its own direction. */
    protected fun isolated(value: String) = "\u2068$value\u2069"

    protected fun heading(res: Int) = label(getString(res), 19, R.color.ink, true)

    protected fun button(value: String, key: String, primary: Boolean = false, onClick: () -> Unit) =
        add(Button(this).apply {
            text = value
            tag = key
            isAllCaps = false
            backgroundTintList = null
            background = shape(if (primary) R.color.accent else R.color.tint)
            setTextColor(getColor(if (primary) R.color.on_accent else R.color.accent))
            minHeight = dp(50)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            stateListAnimator = null
            setOnClickListener { onClick() }
        }, 10)

    protected fun action(res: Int, key: String, primary: Boolean = false, onClick: () -> Unit) =
        button(getString(res), key, primary, onClick)

    protected fun field(res: Int, key: String, initial: String = "", secret: Boolean = false,
                        multi: Boolean = false, numeric: Boolean = false): EditText {
        val title = label(getString(res))
        return add(EditText(this).apply {
            id = View.generateViewId()
            title.labelFor = id
            tag = key
            minHeight = dp(48)
            inputType = if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                (if (multi) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0) or
                (if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else 0)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            isSaveEnabled = false
            if (secret) transformationMethod = PasswordTransformationMethod.getInstance()
            setText(initial)
            setTextColor(getColor(R.color.ink))
        }, 0)
    }

    protected fun EditText.value() = text.toString()

    protected fun disclose(fields: List<EditText>) {
        var visible = false
        action(R.string.reveal, "reveal") {
            secure()
            visible = !visible
            fields.forEach { it.transformationMethod = if (visible) null else PasswordTransformationMethod.getInstance() }
            page.findViewWithTag<Button>("reveal").setText(if (visible) R.string.hide else R.string.reveal)
        }
    }

    protected fun check(value: String, key: String, checked: Boolean) = add(CheckBox(this).apply {
        tag = key
        text = value
        minHeight = dp(48)
        isChecked = checked
        setTextColor(getColor(R.color.ink))
    })

    protected fun choose(res: Int, key: String, names: List<String>, index: Int = 0): Spinner {
        val title = label(getString(res))
        return add(Spinner(this).apply {
            id = View.generateViewId()
            title.labelFor = id
            tag = key
            minimumHeight = dp(48)
            adapter = ArrayAdapter(this@Screen, android.R.layout.simple_spinner_dropdown_item, names)
            setSelection(index.coerceAtLeast(0))
        })
    }

    protected fun confirm(message: String, accept: () -> Unit) {
        confirmation = AlertDialog.Builder(this).setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.proceed) { _, _ -> accept() }.show()
    }

    protected fun go(target: Class<out Screen>, id: String? = null) =
        startActivity(Intent(this, target).putExtra("id", id))

    protected fun <T> async(network: Boolean = false, work: () -> T, done: (T) -> Unit) {
        val current = generation
        (if (network) requests else worker).execute {
            val result = runCatching(work)
            runOnUiThread {
                if (!isFinishing && !isDestroyed && generation == current) {
                    result.fold(done) { problem(R.string.cannot_complete) }
                }
            }
        }
    }
}
