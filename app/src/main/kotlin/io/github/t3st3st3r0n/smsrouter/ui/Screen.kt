package io.github.t3st3st3r0n.smsrouter.ui

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.widget.*
import io.github.t3st3st3r0n.smsrouter.health.Health
import io.github.t3st3st3r0n.smsrouter.App
import io.github.t3st3st3r0n.smsrouter.R
import java.util.concurrent.Executors

abstract class Screen : Activity() {
    internal lateinit var page: LinearLayout
    internal var ready = false
    private lateinit var footer: LinearLayout
    private var initial: List<Pair<Any?, Any>>? = null
    private var edited: () -> Boolean = { false }
    protected fun watchEdits(extra: () -> Boolean = { false }) {
        if (initial == null) initial = inputs(page)
        edited = extra
    }

    private fun inputs(view: View): List<Pair<Any?, Any>> = when (view) {
        is EditText -> listOf(view.tag to view.value())
        is CompoundButton -> listOf(view.tag to view.isChecked)
        is Spinner -> listOf(view.tag to view.selectedItemPosition)
        is ViewGroup -> (0 until view.childCount).flatMap { inputs(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun leave() {
        if (initial != null && (edited() || inputs(page) != initial)) {
            confirm(getString(R.string.discard_changes)) { finish() }
        } else finish()
    }

    // API 26-32 use this callback. The platform gesture callback is registered in onCreate on API 33+.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("System Back on older Android versions")
    override fun onBackPressed() {
        if (initial != null) leave() else super.onBackPressed()
    }

    internal var confirmation: AlertDialog? = null
    protected val app get() = application as App
    protected val itemId get() = intent.getStringExtra("id")
    private lateinit var errorText: TextView
    private var container: LinearLayout? = null
    private var generation = 0

    private data class Tab(val name: Int, val icon: Int, val key: String, val type: Class<out Screen>)

    companion object {
        private const val FROM_TAB = "fromTab"
        private val tabs = listOf(
            Tab(R.string.home, R.drawable.ic_home, "home", HomeActivity::class.java),
            Tab(R.string.rules, R.drawable.ic_rule, "rules", RulesActivity::class.java),
            Tab(R.string.destinations, R.drawable.ic_dest, "destinations", DestinationsActivity::class.java),
            Tab(R.string.log, R.drawable.ic_log, "log", LogActivity::class.java),
        )
        internal const val SMS_REQUEST = 41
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
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = resources.configuration.layoutDirection
            setBackgroundColor(getColor(if (this@Screen is HomeActivity) R.color.head else R.color.paper))
        }
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.paper))
            if (!tab) setPadding(dp(20), 0, dp(20), dp(20))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(getColor(R.color.paper))
            addView(page)
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.paper))
        }
        root.addView(footer, LinearLayout.LayoutParams(-1, -2))
        if (Build.VERSION.SDK_INT >= 30) {
            if (Build.VERSION.SDK_INT < 35) {
                window.statusBarColor = android.graphics.Color.TRANSPARENT
                window.navigationBarColor = android.graphics.Color.TRANSPARENT
            }
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or
                    WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, 0)
                // Below the bar the color of the bar goes on, not the color of the header.
                footer.setPadding(0, 0, 0, bars.bottom)
                WindowInsets.CONSUMED
            }
        }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 30 &&
            resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK != Configuration.UI_MODE_NIGHT_YES) {
            // The header of Home is dark in both themes.
            val light = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS or
                if (this is HomeActivity) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            window.insetsController?.setSystemBarsAppearance(light, light)
        }
        if (Build.VERSION.SDK_INT >= 33 && !tab) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                leave()
            }
        }
        render()
        if (state == null && tab) enterTab(intent)
    }

    // Tapping Home usually brings its existing activity back to the front.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (tab) enterTab(intent)
    }

    internal var tabEnterOffset = 0
        private set

    private fun enterTab(intent: Intent) {
        val from = intent.getIntExtra(FROM_TAB, -1)
        if (from !in tabs.indices) return
        val step = if (resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) -dp(28) else dp(28)
        tabEnterOffset = tabIndex.compareTo(from) * step
        if (tabEnterOffset == 0 || !ValueAnimator.areAnimatorsEnabled()) return
        page.animate().cancel()
        page.translationX = tabEnterOffset.toFloat()
        page.alpha = 0.65f
        page.animate().translationX(0f).alpha(1f).setDuration(180).setInterpolator(DecelerateInterpolator()).start()
    }

    protected abstract fun render()

    protected fun openSettings(vararg choices: Intent) {
        if (!VendorHelp.open(this, choices.toList()) { startActivity(it) }) problem(R.string.cannot_complete)
    }

    protected fun requestSms() {
        requestPermissions(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS), SMS_REQUEST)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == SMS_REQUEST && (results.isEmpty() || results.any {
                it != android.content.pm.PackageManager.PERMISSION_GRANTED
            } || !Health.smsAllowed(this))) {
            confirm(getString(R.string.restricted)) { openSettings() }
        }
    }

    protected fun secure() = window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

    internal fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()

    private val tabIndex = tabs.indexOfFirst { it.type == javaClass }
    private val tab get() = tabIndex >= 0

    protected fun startPage(title: Int) {
        ready = false
        generation++
        page.removeAllViews()
        footer.removeAllViews()
        if (tab) inside(footer) { column { navigation() } }
        if (this !is HomeActivity) row {
            if (!tab) iconButton(R.drawable.ic_back, R.string.back, "back") { leave() }.atEdge(start = true)
            label(getString(title), 22, R.color.ink, true).flex()
        }.apply {
            minimumHeight = dp(60)
            if (tab) pad(20, 0)
        }
        errorText = label("", 16, R.color.danger, true).apply {
            tag = "error"
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            if (tab) pad(20, 8)
        }
    }

    private fun navigation() {
        divider()
        row {
            for ((name, icon, key, type) in tabs) {
                val selected = type.isInstance(this@Screen)
                val color = if (selected) R.color.accent else R.color.muted
                button(getString(name), key) { if (!selected) go(type) }.apply {
                    isSelected = selected
                    textSize = 12.5f
                    typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(getColor(color))
                    minimumHeight = dp(74)
                    gravity = Gravity.CENTER
                    pad(0, 8)
                    setCompoundDrawablesRelativeWithIntrinsicBounds(null, graphic(icon, color), null, null)
                    compoundDrawablePadding = dp(2)
                }.flex(if (key == "destinations") 1.55f else 1f)
            }
        }
    }

    protected fun fixed(draw: () -> Unit) = inside(footer) {
        val actions = column {
            if (!tab) divider()
            row(draw).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                pad(20, 12)
            }
        }
        if (tab) {
            footer.removeView(actions)
            footer.addView(actions, 0)
        }
    }

    protected fun addButton(title: Int, click: () -> Unit) = fixed {
        action(title, "add", true, click).apply {
            minimumHeight = dp(54)
            setCompoundDrawablesRelativeWithIntrinsicBounds(graphic(R.drawable.ic_plus, R.color.on_accent), null, null, null)
            compoundDrawablePadding = dp(8)
        }
    }

    protected fun editorActions(test: Int, onTest: () -> Unit, save: () -> Unit) = fixed {
        action(test, "test", onClick = onTest).apply {
            background = shape(R.color.panel, 24)
            gravity = Gravity.CENTER
            textSize = 16f
        }.flex()
        gap(12)
        action(R.string.save, "save", true, save).apply { textSize = 16f }.flex()
    }

    protected fun problem(id: Int) {
        errorText.setText(id)
        errorText.visibility = View.VISIBLE
        errorText.post { (page.parent as ScrollView).smoothScrollTo(0, 0) }
    }

    protected fun shape(color: Int, radius: Int = 16) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(getColor(color))
    }

    protected fun View.pad(x: Int, y: Int) = setPadding(dp(x), dp(y), dp(x), dp(y))

    protected fun <T : View> T.flex(weight: Float = 1f): T = apply {
        layoutParams = LinearLayout.LayoutParams(0, -2, weight)
    }

    protected fun <T : View> add(view: T, space: Int = 0): T {
        val parent = container ?: page
        val width = if (parent.orientation == LinearLayout.HORIZONTAL) -2 else -1
        val params = LinearLayout.LayoutParams(width, -2).apply { topMargin = dp(space) }
        parent.addView(view, params)
        return view
    }

    protected fun inside(target: LinearLayout, draw: () -> Unit) {
        val outer = container
        container = target
        try { draw() } finally { container = outer }
    }

    protected fun row(draw: () -> Unit) = add(LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
    }).also { inside(it, draw) }

    protected fun column(draw: () -> Unit) = add(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }).also { inside(it, draw) }

    protected fun gap(size: Int) {
        add(Space(this)).layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    protected fun divider() {
        add(View(this)).apply {
            setBackgroundColor(getColor(R.color.line))
            layoutParams.height = dp(1)
        }
    }

    protected fun card(draw: () -> Unit) {
        column(draw).pad(if (tab) 20 else 0, 12)
        divider()
    }

    protected fun graphic(icon: Int, color: Int) = requireNotNull(getDrawable(icon)).mutate().apply {
        setTint(getColor(color))
    }

    protected fun iconButton(icon: Int, title: Int, key: String, color: Int = R.color.muted, click: () -> Unit) =
        add(ImageButton(this).apply {
            tag = key
            contentDescription = getString(title)
            setImageDrawable(graphic(icon, color))
            background = null
            setOnClickListener { click() }
        }).apply { layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)) }

    /** Draws the icon at the edge of its touch area, in line with the text above and below. */
    protected fun ImageButton.atEdge(start: Boolean) {
        sides(if (start) 0 else dp(24), if (start) dp(24) else 0, dp(12))
    }

    /** Not setPaddingRelative or the padding of a background: Android sometimes swaps their sides in Persian. */
    private fun View.sides(start: Int, end: Int, y: Int) {
        val rtl = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        setPadding(if (rtl) end else start, y, if (rtl) start else end, y)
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
            setPadding(0, dp(6), 0, dp(16))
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

    protected val comma get() = getString(R.string.comma)

    /** Keeps the plus of a phone number on its left in Persian. A name keeps its own direction. */
    protected fun isolated(value: String) = "\u2068$value\u2069"

    protected fun heading(res: Int) = label(getString(res), 14).apply { pad(0, 10) }

    protected fun button(value: String, key: String, primary: Boolean = false, onClick: () -> Unit) =
        add(Button(this).apply {
            text = value
            tag = key
            isAllCaps = false
            backgroundTintList = null
            background = if (primary) shape(R.color.accent, 24) else null
            setTextColor(getColor(if (primary) R.color.on_accent else R.color.accent))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            minWidth = dp(48)
            minimumWidth = dp(48)
            minHeight = dp(48)
            minimumHeight = dp(48)
            setSingleLine(false)
            ellipsize = null
            gravity = if (primary) Gravity.CENTER else Gravity.START or Gravity.CENTER_VERTICAL
            pad(if (primary) 16 else 0, 6)
            stateListAnimator = null
            setOnClickListener { onClick() }
        })

    protected fun action(res: Int, key: String, primary: Boolean = false, onClick: () -> Unit) =
        button(getString(res), key, primary, onClick)

    protected fun field(res: Int, key: String, initial: String = "", secret: Boolean = false,
                        multi: Boolean = false, numeric: Boolean = false): EditText {
        lateinit var input: EditText
        gap(8)
        column {
            val title = label(getString(res), 13)
            input = add(EditText(this).apply {
                id = View.generateViewId()
                title.labelFor = id
                tag = key
                inputType = if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                    (if (multi) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0) or
                    (if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else 0)
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                isSaveEnabled = false
                if (secret) transformationMethod = PasswordTransformationMethod.getInstance()
                setText(initial)
                setTextColor(getColor(R.color.ink))
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                background = null
                minimumHeight = dp(48)
                minHeight = dp(48)
                textSize = 16f
                pad(0, 0)
            })
        }.apply {
            background = shape(R.color.panel, 12)
            setPadding(dp(14), dp(8), dp(14), 0)
        }
        return input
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

    private fun switchColors(on: Int, off: Int) = android.content.res.ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(getColor(on), getColor(off)))

    protected fun check(value: String, key: String, checked: Boolean) = add(Switch(this).apply {
        tag = key
        text = value
        minHeight = dp(48)
        minimumHeight = dp(48)
        minimumWidth = dp(48)
        switchMinWidth = dp(48)
        switchPadding = dp(10)
        textSize = 15f
        isChecked = checked
        setTextColor(getColor(R.color.ink))
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        trackDrawable = shape(R.color.line, 13).apply { setSize(dp(46), dp(26)) }
        // Draw the rim inside the thumb so Switch cannot offset it using optical insets.
        fun thumb(fill: Int, rim: Int) = shape(fill, 13).apply {
            setSize(dp(26), dp(26))
            setStroke(dp(3), getColor(rim))
        }
        thumbTintList = null
        thumbDrawable = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), thumb(R.color.on_accent, R.color.accent))
            addState(intArrayOf(), thumb(R.color.muted, R.color.line))
        }
        trackTintList = switchColors(R.color.accent, R.color.line)
        splitTrack = false
    })

    protected fun choose(res: Int, key: String, names: List<String>, index: Int = 0): Spinner {
        val title = label(getString(res), 13).apply { pad(0, 6) }
        return add(Spinner(this).apply {
            id = View.generateViewId()
            title.labelFor = id
            tag = key
            minimumHeight = dp(48)
            adapter = object : ArrayAdapter<String>(this@Screen, android.R.layout.simple_spinner_dropdown_item, names) {
                override fun getView(position: Int, convert: View?, parent: ViewGroup) =
                    TextView(this@Screen).apply {
                        text = names[position]
                        textSize = 16f
                        setTextColor(getColor(R.color.ink))
                        minimumHeight = dp(48)
                        gravity = Gravity.CENTER_VERTICAL
                    }
            }
            setSelection(index.coerceAtLeast(0))
            // Room for the arrow.
            sides(0, dp(48), 0)
        })
    }

    protected fun chooseSetup() {
        val choices = arrayOf(R.string.scan_qr, R.string.paste_setup, R.string.manual_setup)
        confirmation = AlertDialog.Builder(this).setTitle(R.string.add_setup)
            .setItems(choices.map { getString(it) }.toTypedArray()) { _, index ->
                when (choices[index]) {
                    R.string.scan_qr -> go(ScanImportActivity::class.java)
                    R.string.paste_setup -> go(ImportActivity::class.java)
                    R.string.manual_setup -> go(DestinationEditActivity::class.java)
                }
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    protected fun confirm(message: String, accept: () -> Unit) {
        confirmation = AlertDialog.Builder(this).setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.proceed) { _, _ -> accept() }.show()
    }

    protected fun go(target: Class<out Screen>, id: String? = null) {
        val intent = Intent(this, target).putExtra("id", id)
        if (target == HomeActivity::class.java) {
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        if (!tab || tabs.none { it.type == target }) {
            startActivity(intent)
            return
        }
        // Only the page moves. Suppress both the new window opening and the old one closing.
        intent.putExtra(FROM_TAB, tabIndex).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        if (Build.VERSION.SDK_INT >= 34 && this !is HomeActivity) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
        startActivity(intent)
        if (this !is HomeActivity) {
            finish()
            if (Build.VERSION.SDK_INT < 34) overridePendingTransition(0, 0)
        }
    }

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
