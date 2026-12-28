package com.ezhou.sttbutton

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.LinearLayout

enum class Tab(val title: Int, val icon: Int) {
    TAKES(R.string.tab_takes, R.drawable.ic_takes),
    WRITING(R.string.tab_writing, R.drawable.ic_writing),
    BUTTON(R.string.tab_button, R.drawable.ic_mic),
    SETUP(R.string.tab_setup, R.drawable.ic_setup),
}

/** One tab's screen. */
interface Page {
    val view: View

    /** The page came into view, or something it shows may have changed while it was. */
    fun refresh()

    /** The page is about to be left for another tab. */
    fun leave() = Unit

    fun save(state: Bundle) = Unit
}

/** The app's screen: four tabs, and what they share. */
class MainActivity : Activity() {
    lateinit var ui: Ui
        private set
    val names by lazy { AppNames(this) }
    val history by lazy { TakeHistory.of(filesDir) }
    private lateinit var pages: Map<Tab, Page>
    private lateinit var frame: FrameLayout
    private lateinit var nav: LinearLayout
    private lateinit var toasts: FrameLayout
    private var tab = Tab.TAKES
    private val refusals by lazy { getSharedPreferences("refused_permissions", MODE_PRIVATE) }
    private var couldExplain = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        val state = savedInstanceState ?: Bundle.EMPTY
        pages = mapOf(
            Tab.TAKES to TakesPage(this, state),
            Tab.WRITING to WritingPage(this, state),
            Tab.BUTTON to ButtonPage(this),
            Tab.SETUP to SetupPage(this),
        )
        frame = FrameLayout(this)
        toasts = FrameLayout(this)
        nav = LinearLayout(this).apply { setBackgroundColor(ui.color(R.color.panel)) }
        val root = ui.column().apply {
            addView(FrameLayout(context).apply {
                addView(frame, FrameLayout.LayoutParams(MATCH, MATCH))
                addView(toasts, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
            }, ui.params(MATCH, 0, 1f))
            addView(ui.rule())
            addView(nav, ui.params(MATCH, WRAP))
        }
        setContentView(root)
        root.setOnApplyWindowInsetsListener { v, insets -> v.fit(insets) }
        tab = Tab.entries[state.getInt(STATE_TAB, tab.ordinal)]
        if (savedInstanceState == null) follow(intent) else show(tab)
    }

    private fun View.fit(insets: WindowInsets): WindowInsets {
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom
        val typing = keyboard > bars.bottom
        setPadding(bars.left, bars.top, bars.right, if (typing) keyboard else 0)
        // The page has little height left over a keyboard, and none of the tabs is where the user is typing.
        nav.visibility = if (typing) View.GONE else View.VISIBLE
        nav.setPadding(0, 0, 0, bars.bottom)
        return insets
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        follow(intent)
    }

    private fun follow(intent: Intent) {
        intent.getStringExtra(EXTRA_TAKE)?.let {
            intent.removeExtra(EXTRA_TAKE)
            (pages.getValue(Tab.TAKES) as TakesPage).reveal(it)
        }
        show(Tab.entries.getOrElse(intent.getIntExtra(EXTRA_TAB, tab.ordinal)) { Tab.TAKES })
        if (intent.getBooleanExtra(EXTRA_ALLOW_MICROPHONE, false)) {
            intent.removeExtra(EXTRA_ALLOW_MICROPHONE)
            allowMicrophone()
        }
    }

    fun show(next: Tab) {
        if (next != tab) pages.getValue(tab).leave()
        tab = next
        frame.removeAllViews()
        frame.addView(pages.getValue(next).view, FrameLayout.LayoutParams(MATCH, MATCH))
        buildNav()
        pages.getValue(next).refresh()
    }

    fun tryDictation() {
        show(Tab.BUTTON)
        (pages.getValue(Tab.BUTTON) as ButtonPage).openKeyboard()
    }

    private fun buildNav() {
        nav.removeAllViews()
        for (entry in Tab.entries) nav.addView(navItem(entry, entry == tab), ui.params(0, WRAP, 1f))
    }

    private fun navItem(entry: Tab, chosen: Boolean): View {
        val color = ui.color(if (chosen) R.color.ink else R.color.muted)
        return ui.column().apply {
            gravity = Gravity.CENTER
            minimumHeight = ui.dp(52)
            background = ui.pressable(null)
            isSelected = chosen
            contentDescription = getString(entry.title)
            addView(ui.icon(entry.icon, 20, color))
            addView(ui.oneLine(ui.text(getString(entry.title), if (chosen) Type.TINY_BOLD else Type.TINY, color)).apply {
                gravity = Gravity.CENTER
                setPadding(0, ui.dp(2), 0, 0)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            setOnClickListener { if (entry != tab) show(entry) }
        }
    }

    override fun onResume() {
        super.onResume()
        pages.getValue(tab).refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, tab.ordinal)
        for (page in pages.values) page.save(outState)
    }

    /** A tab's top line: its name, then [end]. */
    fun header(title: String, vararg end: View) = ui.line(gap = 4).apply {
        minimumHeight = ui.dp(44)
        setPadding(ui.dp(14), 0, ui.dp(12), 0)
        addView(ui.oneLine(ui.text(title, Type.TITLE)).apply {
            isAccessibilityHeading = true
            layoutParams = ui.params(0, WRAP, 1f)
        })
        for (view in end) addView(view)
    }

    /** Says what just happened, with a way back when [onUndo] is given. */
    fun toast(message: String, icon: Int = R.drawable.ic_check, onUndo: (() -> Unit)? = null) {
        val ink = ui.color(R.color.on_ink)
        val panel = ui.line(gap = 8).apply {
            minimumHeight = ui.dp(44)
            setPadding(ui.dp(12), 0, ui.dp(if (onUndo == null) 12 else 4), 0)
            background = ui.rounded(ui.color(R.color.ink), 12)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            addView(ui.icon(icon, 16, ink))
            addView(ui.text(message, Type.HEAD, ink).apply {
                typeface = Fonts.of(context, 700)
                layoutParams = ui.params(0, WRAP, 1f)
            })
        }
        if (onUndo != null) panel.addView(ui.text(getString(R.string.undo), Type.HEAD, ink).apply {
            gravity = Gravity.CENTER
            minHeight = ui.dp(Ui.TOUCH)
            setPadding(ui.dp(12), 0, ui.dp(12), 0)
            background = ui.pressable(null, ui.rounded(ink, 8))
            ui.asButton(this)
            setOnClickListener {
                toasts.removeAllViews()
                onUndo()
            }
        })
        toasts.removeAllViews()
        toasts.addView(panel, FrameLayout.LayoutParams(MATCH, WRAP).apply { setMargins(ui.dp(12), 0, ui.dp(12), ui.dp(10)) })
        val flags = AccessibilityManager.FLAG_CONTENT_TEXT or if (onUndo == null) 0 else AccessibilityManager.FLAG_CONTENT_CONTROLS
        val hold = getSystemService(AccessibilityManager::class.java).getRecommendedTimeoutMillis(if (onUndo == null) 2_000 else 6_000, flags)
        panel.postDelayed({ if (panel.parent === toasts) toasts.removeView(panel) }, hold.toLong())
    }

    /** Android itself says that something was copied, so only a failure needs words. */
    fun copy(text: String) {
        try {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("dictation", text))
        } catch (e: RuntimeException) {
            Log.w(DictationService.TAG, "could not copy the dictation", e)
            toast(getString(R.string.copy_failed), R.drawable.ic_close)
        }
    }

    fun openAccessibilitySettings() = startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

    fun openAppSettings() = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    fun allowMicrophone() = ask(Manifest.permission.RECORD_AUDIO)

    fun allowNotifications() = ask(Manifest.permission.POST_NOTIFICATIONS)

    private fun ask(permission: String) {
        couldExplain = shouldShowRequestPermissionRationale(permission)
        requestPermissions(arrayOf(permission), 0)
    }

    /**
     * After a second refusal Android answers for the user without showing its dialog, so the only way left is the
     * app's settings page. The refusal itself does not open it: the user has just said no.
     */
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        val permission = permissions.firstOrNull() ?: return
        val refused = grantResults.firstOrNull() == PackageManager.PERMISSION_DENIED
        val canExplain = shouldShowRequestPermissionRationale(permission)
        val refusedBefore = refusals.getBoolean(permission, false)
        if (refused && refusedBefore && !canExplain && !couldExplain) openAppSettings()
        refusals.edit().putBoolean(permission, refused && (canExplain || refusedBefore)).apply()
        pages.getValue(tab).refresh()
    }

    companion object {
        private const val STATE_TAB = "tab"
        private const val EXTRA_TAB = "tab"
        private const val EXTRA_TAKE = "take"
        private const val EXTRA_ALLOW_MICROPHONE = "allow_microphone"

        /** [take] is the id of one to bring into view on Takes. */
        fun intent(context: Context, tab: Tab, allowMicrophone: Boolean = false, take: String? = null): Intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_TAB, tab.ordinal)
            .putExtra(EXTRA_ALLOW_MICROPHONE, allowMicrophone)
            .putExtra(EXTRA_TAKE, take)
    }
}
