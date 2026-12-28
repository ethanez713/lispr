package com.ezhou.sttbutton

import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.StaticLayout
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/** Which takes the list shows. */
sealed interface TakeFilter {
    data object All : TakeFilter
    data object NotInserted : TakeFilter
    data class App(val pkg: String) : TakeFilter

    fun passes(take: RecentTake): Boolean = when (this) {
        All -> true
        NotInserted -> take.missedItsField
        is App -> take.pkg == pkg
    }
}

/** What has been dictated, newest first, over the figures for the week. */
class TakesPage(private val activity: MainActivity, state: Bundle) : Page {
    private val ui = activity.ui
    private val above = ui.column()
    private val rows = Rows()
    private val list = ListView(activity).apply {
        adapter = rows
        divider = null
        isVerticalScrollBarEnabled = true
        defaultFocusHighlightEnabled = false
        setSelector(android.R.color.transparent)
        layoutParams = ui.params(MATCH, 0, 1f)
    }
    override val view: View = ui.column().apply {
        addView(above)
        addView(list)
    }
    private var snapshot: TakeHistory.Snapshot? = null
    private var unreadable = false
    private var filter: TakeFilter = when (val saved = state.getString(STATE_FILTER)) {
        null -> TakeFilter.All
        NOT_INSERTED -> TakeFilter.NotInserted
        else -> TakeFilter.App(saved)
    }
    private var query: String? = state.getString(STATE_QUERY)
    private val opened = HashSet<Instant>()
    private val closeSearch = OnBackInvokedCallback { search(null) }
    private var chipsAt = 0

    /** A take to scroll to as soon as the log read so far holds it. */
    private var wanted: String? = null

    override fun refresh() {
        snapshot = activity.history.latest
        build()
        activity.history.refresh { read ->
            activity.runOnUiThread {
                unreadable = read == null
                val grew = read != null && read !== snapshot
                if (read != null) snapshot = read
                if (grew || unreadable) build()
            }
        }
    }

    /** Brings one take into view, whatever the list was narrowed to. */
    fun reveal(id: String) {
        if (query != null) search(null)
        filter = TakeFilter.All
        wanted = id
    }

    override fun leave() {
        if (query != null) search(null)
    }

    override fun save(state: Bundle) {
        state.putString(STATE_QUERY, query)
        state.putString(STATE_FILTER, when (val f = filter) {
            TakeFilter.All -> null
            TakeFilter.NotInserted -> NOT_INSERTED
            is TakeFilter.App -> f.pkg
        })
    }

    private fun search(next: String?) {
        query = next
        if (next == null) {
            activity.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
            activity.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(closeSearch)
        }
        build()
        list.setSelection(0)
    }

    private fun build() {
        val takes = snapshot?.takes
        val readiness = Readiness.of(activity)
        above.removeAllViews()
        val typed = query
        if (typed == null) {
            above.addView(activity.header(activity.getString(R.string.app_name), status(readiness),
                ui.iconButton(R.drawable.ic_search, 19, activity.getString(R.string.search)) { search("") }))
        } else {
            above.addView(searchField(typed))
        }
        if (!readiness.ready && typed == null) {
            above.addView(ui.section(activity.getString(R.string.setup_unfinished)).apply { setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(4)) })
            above.addView(SetupRows(activity).unfinished(readiness).apply { (layoutParams as LinearLayout.LayoutParams).bottomMargin = ui.dp(8) })
        }
        when {
            unreadable && takes == null -> above.addView(alone(R.string.takes_unreadable))
            takes == null -> above.addView(alone(R.string.takes_loading))
            takes.isEmpty() -> above.addView(noTakes())
            else -> {
                if (typed == null) {
                    above.addView(strip(TakeStats.of(takes, Instant.now(), ZoneId.systemDefault())))
                    above.addView(chips(takes))
                }
            }
        }
        showRows()
    }

    private fun showRows() {
        val takes = snapshot?.takes.orEmpty()
        val typed = query?.trim().orEmpty()
        val shown = if (query != null) {
            takes.filter { typed.isEmpty() || it.text.contains(typed, ignoreCase = true) || activity.names.of(it.pkg).contains(typed, ignoreCase = true) }
        } else {
            takes.filter(filter::passes)
        }
        searchCount?.let {
            val number = NumberFormat.getIntegerInstance()
            it.text = activity.getString(R.string.search_count, number.format(shown.size), number.format(takes.size))
        }
        rows.show(shown)
        val at = wanted?.let(rows::positionOf) ?: return
        wanted = null
        list.setSelection(at)
    }

    private fun status(readiness: Readiness): View {
        val (words, color, open) = when {
            !readiness.ready -> Triple(R.string.status_not_ready, R.color.red_text, Tab.SETUP)
            readiness.buttonHidden -> Triple(R.string.status_hidden, R.color.copied, Tab.BUTTON)
            else -> Triple(R.string.status_ready, R.color.good, Tab.SETUP)
        }
        return ui.line(gap = 6).apply {
            layoutParams = ui.params(WRAP, WRAP)
            minimumHeight = ui.dp(Ui.TOUCH)
            setPadding(ui.dp(8), 0, ui.dp(8), 0)
            addView(View(activity).apply {
                background = ui.oval(ui.color(color))
                layoutParams = ui.params(ui.dp(7), ui.dp(7))
            })
            addView(ui.text(activity.getString(words), Type.META_BOLD, ui.color(color)))
            ui.tappable(this) { activity.show(open) }
        }
    }

    private fun strip(stats: TakeStats) = LinearLayout(activity).apply {
        background = ui.rounded(ui.color(R.color.panel), 8)
        layoutParams = ui.params(MATCH, WRAP, start = 14, end = 14, bottom = 8)
        minimumHeight = ui.dp(42)
        gravity = Gravity.CENTER_VERTICAL
        val number = NumberFormat.getIntegerInstance()
        val missed = stats.notInserted > 0
        val cells = listOf(
            Triple(number.format(stats.today), R.string.stat_today, false),
            Triple(number.format(stats.words), R.string.stat_words, false),
            Triple(stats.averageMs?.let(::clockTime) ?: activity.getString(R.string.none_yet), R.string.stat_average, false),
            Triple(number.format(stats.notInserted), R.string.stat_not_inserted, missed),
        )
        for ((index, cell) in cells.withIndex()) {
            val (value, name, alarm) = cell
            if (index > 0) addView(View(activity).apply {
                setBackgroundColor(ui.color(R.color.line))
                layoutParams = LinearLayout.LayoutParams(ui.hairline(), ui.dp(30))
            })
            addView(ui.column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(ui.dp(2), ui.dp(5), ui.dp(2), ui.dp(5))
                layoutParams = ui.params(0, WRAP, 1f)
                addView(ui.text(value, Type.HEAD, ui.color(if (alarm) R.color.red_text else R.color.ink)))
                addView(ui.muted(activity.getString(name), Type.TINY).apply {
                    typeface = Fonts.of(activity, 400)
                    gravity = Gravity.CENTER
                    maxLines = 2
                })
                contentDescription = "$value ${activity.getString(name)}" + if (index >= 2) ", ${activity.getString(R.string.stat_days)}" else ""
            })
        }
    }

    /** The three apps used most come first, then the takes that need a look, then the other apps. */
    private fun chips(takes: List<RecentTake>): View {
        val apps = takes.groupingBy { it.pkg }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
        val missed = takes.any { it.missedItsField }
        val current = filter
        if (current == TakeFilter.NotInserted && !missed || current is TakeFilter.App && current.pkg !in apps) filter = TakeFilter.All
        val order = buildList {
            add(TakeFilter.All)
            addAll(apps.take(FIRST_APPS).map { TakeFilter.App(it) })
            if (missed) add(TakeFilter.NotInserted)
            addAll(apps.drop(FIRST_APPS).map { TakeFilter.App(it) })
        }
        val line = ui.line(gap = 6).apply { setPadding(ui.dp(14), 0, ui.dp(14), 0) }
        for (choice in order) line.addView(chip(choice))
        return HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = ui.params(MATCH, WRAP, bottom = 3)
            addView(line)
            setOnScrollChangeListener { _, x, _, _, _ -> chipsAt = x }
            post { scrollTo(chipsAt, 0) }
        }
    }

    private fun chip(choice: TakeFilter): View {
        val on = choice == filter
        val name = when (choice) {
            TakeFilter.All -> activity.getString(R.string.filter_all)
            TakeFilter.NotInserted -> activity.getString(R.string.filter_not_inserted)
            is TakeFilter.App -> activity.names.of(choice.pkg)
        }
        return ui.oneLine(ui.text(name, Type.META_BOLD, ui.color(if (on) R.color.on_ink else R.color.ink))).apply {
            gravity = Gravity.CENTER
            minHeight = ui.dp(Ui.TOUCH)
            maxWidth = ui.dp(180)
            background = android.graphics.drawable.InsetDrawable(ui.pressable(ui.rounded(ui.color(if (on) R.color.ink else R.color.raised), 8)), 0, ui.dp(5), 0, ui.dp(5))
            setPadding(ui.dp(10), 0, ui.dp(10), 0)
            ui.asChoice(this, on)
            setOnClickListener {
                filter = choice
                build()
                list.setSelection(0)
            }
        }
    }

    private var searchCount: android.widget.TextView? = null

    private fun searchField(typed: String): View {
        val field = EditText(activity)
        ui.style(field, Type.ROW)
        field.apply {
            setText(typed)
            hint = activity.getString(R.string.search_hint)
            setHintTextColor(ui.color(R.color.muted))
            background = null
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_FILTER
            // Setting the input type puts the cursor back at the start.
            setSelection(typed.length)
            typeface = Fonts.of(activity, Type.ROW.weight)
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setPadding(0, 0, 0, 0)
            layoutParams = ui.params(0, MATCH, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable) {
                    query = s.toString()
                    showRows()
                    list.setSelection(0)
                }
            })
        }
        searchCount = ui.text("", Type.ROW).apply { layoutParams = ui.params(0, WRAP, 1f) }
        activity.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(closeSearch)
        activity.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, closeSearch)
        field.post {
            field.requestFocus()
            activity.getSystemService(InputMethodManager::class.java).showSoftInput(field, 0)
        }
        return ui.panel().apply {
            layoutParams = ui.params(MATCH, WRAP, start = 12, end = 12, top = 4, bottom = 8)
            addView(ui.line(gap = 8).apply {
                minimumHeight = ui.dp(Ui.ROW)
                setPadding(ui.dp(12), 0, 0, 0)
                addView(ui.icon(R.drawable.ic_search, 16, ui.color(R.color.muted)))
                addView(field)
                addView(ui.iconButton(R.drawable.ic_close, 16, activity.getString(R.string.search_close), ui.color(R.color.muted)) { search(null) })
            })
            addView(ui.line(gap = 8).apply {
                minimumHeight = ui.dp(Ui.ROW)
                setPadding(ui.dp(12), 0, ui.dp(12), 0)
                addView(searchCount)
                addView(ui.button(activity.getString(R.string.search_clear)) { field.setText("") })
            })
        }
    }

    private fun alone(words: Int) = ui.panel().apply { addView(ui.row(activity.getString(words))) }

    private fun noTakes() = ui.panel().apply {
        addView(ui.row(activity.getString(R.string.takes_none), activity.getString(R.string.takes_none_detail),
            ui.button(activity.getString(R.string.takes_try)) { activity.tryDictation() }))
    }

    /** Day headings and takes, as one list. */
    private inner class Rows : BaseAdapter() {
        private var items = emptyList<Any>()

        fun show(takes: List<RecentTake>) {
            val zone = ZoneId.systemDefault()
            items = buildList {
                var day: LocalDate? = null
                for (take in takes) {
                    val on = take.at.atZone(zone).toLocalDate()
                    if (on != day) add(on)
                    day = on
                    add(take)
                }
            }
            notifyDataSetChanged()
        }

        fun positionOf(id: String): Int? = items.indexOfFirst { it is RecentTake && it.id == id }.takeIf { it >= 0 }

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (items[position] is LocalDate) 0 else 1
        override fun areAllItemsEnabled() = false
        override fun isEnabled(position: Int) = false

        override fun getView(position: Int, old: View?, parent: ViewGroup): View = when (val item = items[position]) {
            is LocalDate -> ((old as? DayRow) ?: DayRow()).also { it.show(item, first = position == 0) }
            else -> ((old as? TakeRow) ?: TakeRow()).also { it.show(item as RecentTake) }
        }
    }

    private inner class DayRow : LinearLayout(activity) {
        private val name = ui.muted("", Type.SECTION)

        init {
            setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(4))
            addView(name)
            name.isAccessibilityHeading = true
        }

        fun show(day: LocalDate, first: Boolean) {
            setPadding(paddingLeft, ui.dp(if (first) 2 else 10), paddingRight, paddingBottom)
            val today = LocalDate.now()
            name.text = when (day) {
                today -> activity.getString(R.string.day_today)
                today.minusDays(1) -> activity.getString(R.string.day_yesterday)
                else -> DateTimeFormatter.ofPattern(
                    android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), if (day.year == today.year) "EEEdMMM" else "EEEdMMMy"),
                ).format(day)
            }
        }
    }

    private inner class TakeRow : LinearLayout(activity) {
        private val wash = ui.column()
        private val head = ui.line(gap = 6)
        private val under = ui.line(gap = 6)
        private val body = ui.text("", Type.BODY)
        private val more = ui.link("") { toggle() }.apply {
            setPadding(0, 0, ui.dp(12), 0)
            gravity = Gravity.CENTER_VERTICAL
        }
        private var take: RecentTake? = null

        init {
            orientation = VERTICAL
            addView(ui.rule())
            addView(wash)
            wash.addView(head)
            if (ui.largeText) wash.addView(under.apply { setPadding(0, 0, ui.dp(14), ui.dp(8)) })
            wash.addView(body.apply {
                layoutParams = ui.params(MATCH, WRAP, end = 14, top = -5)
            })
            wash.addView(more)
            wash.setPadding(ui.dp(14), 0, 0, 0)
        }

        private fun toggle() {
            val at = take?.at ?: return
            if (!opened.remove(at)) opened += at
            take?.let(::show)
        }

        fun show(next: RecentTake) {
            take = next
            val name = activity.names.of(next.pkg)
            val time = android.text.format.DateFormat.getTimeFormat(activity).format(Date.from(next.at))
            val whenTaken = next.audioMs?.let { activity.getString(R.string.take_when, time, clockTime(it)) } ?: time
            head.removeAllViews()
            head.addView(ui.tile(name, next.pkg))
            head.addView(ui.oneLine(ui.text(name, Type.META_BOLD)).apply {
                if (ui.largeText) layoutParams = ui.params(0, WRAP, 1f) else maxWidth = ui.dp(140)
            })
            under.removeAllViews()
            val facts = if (ui.largeText) under else head
            facts.addView(ui.oneLine(ui.muted(whenTaken)).apply { layoutParams = ui.params(0, WRAP, 1f) })
            val (words, color) = ending(next)
            if (words != null) facts.addView(ui.oneLine(ui.text(words, if (next.outcome == TakeOutcome.INSERTED) Type.META else Type.META_BOLD, ui.color(color))))
            head.addView(ui.iconButton(R.drawable.ic_copy, 15, activity.getString(R.string.take_copy_said)) { activity.copy(next.text) })

            body.text = next.text
            val cut = next.at !in opened
            body.maxLines = if (cut) CUT_LINES else Int.MAX_VALUE
            body.ellipsize = if (cut) android.text.TextUtils.TruncateAt.END else null
            val long = next.words > LONG_WORDS && linesOf(next.text) > CUT_LINES
            more.visibility = if (long) View.VISIBLE else View.GONE
            if (!long) body.maxLines = Int.MAX_VALUE
            more.text = if (cut) activity.resources.getQuantityString(R.plurals.take_show_all, next.words, next.words) else activity.getString(R.string.take_show_less)
            wash.setPadding(ui.dp(14), 0, 0, ui.dp(if (long) 0 else 8))

            wash.background = null
            if (next.missedItsField) wash.setBackgroundColor(ui.color(R.color.red_wash))
            ui.tappable(wash) { activity.copy(next.text) }
        }

        /** Before the list has a width every text counts as too long, and the next layout binds the row again. */
        private fun linesOf(text: String): Int {
            val width = list.width - ui.dp(28)
            if (width <= 0) return Int.MAX_VALUE
            return StaticLayout.Builder.obtain(text, 0, text.length, body.paint, width)
                .setBreakStrategy(body.breakStrategy).setHyphenationFrequency(body.hyphenationFrequency).build().lineCount
        }

        private fun ending(take: RecentTake): Pair<String?, Int> = when (take.outcome) {
            TakeOutcome.INSERTED -> StylingNames.of(activity, take.styling) to R.color.muted
            TakeOutcome.UNCONFIRMED -> activity.getString(R.string.take_copied_unconfirmed) to R.color.copied
            TakeOutcome.COPIED -> activity.getString(R.string.take_copied_not_inserted) to R.color.red_text
            TakeOutcome.LOST -> activity.getString(R.string.take_not_inserted) to R.color.red_text
        }
    }

    private companion object {
        const val STATE_QUERY = "query"
        const val STATE_FILTER = "filter"
        const val NOT_INSERTED = "not inserted"
        const val FIRST_APPS = 3
        const val CUT_LINES = 6

        /** About what six lines hold at the narrowest. */
        const val LONG_WORDS = 60
    }
}
