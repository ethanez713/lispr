package com.ezhou.sttbutton

import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout

/** How takes are written: the five categories, and which one each app and field gets. A change is read on the next tap. */
class WritingPage(private val activity: MainActivity, state: Bundle) : Page {
    private val ui = activity.ui
    private val prefs = activity.getSharedPreferences(StyleStore.PREFS, Context.MODE_PRIVATE)
    private val cfg by lazy { PipelineConfig.fromAssets(activity.assets, activity.assets.open("pipeline.json").use { it.readBytes() }) }
    private val table = ui.panel()
    private val detail = ui.panel()
    private val apps = ui.panel()
    private var category = Category.entries[state.getInt(STATE_CATEGORY, Category.CHAT.ordinal)]
    private var builtInShown = state.getBoolean(STATE_BUILT_IN)
    private var sheet: Sheet? = null
    private var sheetApp: String? = state.getString(STATE_APP)
    private var sheetField: String? = state.getString(STATE_FIELD)
    private var fields: List<SeenField> = emptyList()

    override val view: View = ui.column().apply {
        addView(activity.header(activity.getString(R.string.tab_writing), ui.button(activity.getString(R.string.reset_all), onClick = ::resetAll)))
        addView(ui.scroll(ui.column().apply {
            addView(table)
            addView(detail)
            addView(apps)
            for (panel in listOf(detail, apps)) (panel.layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(10)
            setPadding(0, ui.dp(2), 0, ui.dp(12))
        }), ui.params(MATCH, 0, 1f))
    }

    override fun refresh() {
        activity.history.latest?.let { fields = it.fields }
        buildAll()
        activity.history.refresh { read ->
            activity.runOnUiThread {
                if (read != null && read.fields != fields) {
                    fields = read.fields
                    buildApps()
                }
            }
        }
        if (sheet == null) sheetApp?.let(::openSheet)
    }

    override fun leave() {
        sheet?.dismiss()
    }

    override fun save(state: Bundle) {
        state.putInt(STATE_CATEGORY, category.ordinal)
        state.putBoolean(STATE_BUILT_IN, builtInShown)
        state.putString(STATE_APP, sheetApp)
        state.putString(STATE_FIELD, sheetField)
    }

    private fun buildAll() {
        buildTable()
        buildDetail()
        buildApps()
    }

    private fun store() = StyleStore.load(prefs)

    private fun change(next: StyleStore) {
        next.save(prefs)
        buildAll()
        fillSheet()
    }

    private fun resetAll() {
        val before = store()
        change(StyleStore())
        activity.toast(activity.getString(R.string.writing_reset)) { change(before) }
    }

    private fun buildTable() {
        val book = StyleBook(cfg, store().overrides())
        val columns = columns()
        table.removeAllViews()
        table.addView(tableHead(columns))
        for (entry in Category.entries) table.addView(tableRow(columns, entry, book.styleFor(entry)))
    }

    /** The table's text columns, as wide as what they hold, or null when that leaves its marks too little room. */
    private class Columns(val where: Int, val styling: Int, val shape: Int)

    private fun columns(): Columns? {
        val columns = Columns(
            widest(Type.LABEL, *Category.entries.map(StylingNames::category).toIntArray()),
            widest(Type.LABEL_PLAIN, *StylingNames.STYLING_LABELS.toIntArray()),
            maxOf(widest(Type.META, *StylingNames.STRUCTURE_LABELS.toIntArray()), widest(Type.TINY, R.string.column_shape)),
        )
        val marks = MARKS.sumOf { ui.widthOf(activity.getString(it), Type.TINY) }
        val room = table.width.takeIf { it > 0 } ?: (activity.resources.displayMetrics.widthPixels - 2 * ui.dp(12))
        val gaps = (2 + MARKS.size) * ui.dp(GAP) + 2 * ui.dp(12)
        return columns.takeIf { it.where + it.styling + it.shape + marks + gaps <= room }
    }

    private fun tableHead(columns: Columns?) = ui.line(gap = GAP).apply {
        minimumHeight = ui.dp(26)
        setPadding(ui.dp(12), 0, ui.dp(12), 0)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        fun head(name: Int) = ui.oneLine(ui.muted(activity.getString(name), Type.TINY))
        if (columns == null) {
            addView(head(R.string.column_where), ui.params(0, WRAP, MARKS.sumOf { ui.widthOf(activity.getString(it), Type.TINY) } * WIDE_COLUMN))
        } else {
            addView(head(R.string.column_where), ui.params(columns.where, WRAP))
            addView(head(R.string.column_styling), ui.params(columns.styling, WRAP))
            addView(head(R.string.column_shape), ui.params(columns.shape, WRAP))
        }
        for (name in MARKS) addView(head(name).apply { gravity = Gravity.CENTER }, ui.params(0, WRAP, markWeight(name)))
    }

    private fun tableRow(columns: Columns?, entry: Category, style: Style) = ui.line(gap = GAP).apply {
        val chosen = entry == category
        val name = StylingNames.category(activity, entry)
        val styling = StylingNames.of(activity, style.styling).orEmpty()
        val structure = StylingNames.structure(activity, style.structure)
        minimumHeight = ui.dp(Ui.TOUCH)
        setPadding(ui.dp(12), 0, ui.dp(12), 0)
        if (chosen) background = android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.ColorDrawable(ui.color(R.color.red)),
            android.graphics.drawable.ColorDrawable(ui.color(R.color.raised)),
        )).apply { setLayerInsetLeft(1, ui.dp(3)) }
        if (columns == null) {
            addView(ui.column().apply {
                setPadding(0, ui.dp(4), 0, ui.dp(4))
                addView(ui.text(name, Type.LABEL))
                addView(ui.muted(activity.getString(R.string.app_detail, styling, structure)))
            }, ui.params(0, WRAP, MARKS.sumOf { ui.widthOf(activity.getString(it), Type.TINY) } * WIDE_COLUMN))
        } else {
            addView(ui.oneLine(ui.text(name, Type.LABEL)), ui.params(columns.where, WRAP))
            addView(ui.oneLine(ui.text(styling, Type.LABEL_PLAIN)), ui.params(columns.styling, WRAP))
            addView(ui.oneLine(ui.muted(structure)), ui.params(columns.shape, WRAP))
        }
        val knobs = knobsOf(style)
        for ((heading, knob) in MARKS.zip(knobs)) {
            val on = knob.second
            addView(android.widget.FrameLayout(activity).apply {
                val mark = if (on) ui.icon(R.drawable.ic_check, 15, ui.color(R.color.good))
                else View(activity).apply { background = ui.oval(ui.color(R.color.faint)) }
                val side = ui.dp(if (on) 15 else 4)
                addView(mark, android.widget.FrameLayout.LayoutParams(side, side, Gravity.CENTER))
            }, ui.params(0, ui.dp(16), markWeight(heading)))
        }
        val onKnobs = knobs.filter { it.second }.map { activity.getString(R.string.knob_on, activity.getString(it.first)) }
        contentDescription = (listOf(name, styling, structure) + onKnobs).joinToString(", ")
        ui.tappable(this) {
            category = entry
            buildTable()
            buildDetail()
        }
        ui.asChoice(this, chosen)
    }

    /** In proportion to its heading, so that every heading fits or none does. */
    private fun markWeight(heading: Int) = ui.widthOf(activity.getString(heading), Type.TINY).toFloat()

    private fun knobsOf(style: Style) = listOf(
        R.string.knob_casual to style.casual, R.string.knob_lowercase_starts to style.lowercaseStarts,
        R.string.knob_keep_end to style.keepEnd, R.string.knob_clean_short to style.cleanShort,
    )

    private fun buildDetail() {
        val entry = category
        val shipped = cfg.styles.getValue(entry)
        val style = StyleBook(cfg, store().overrides()).styleFor(entry)
        detail.removeAllViews()
        detail.addView(ui.line().apply {
            minimumHeight = ui.dp(34)
            setPadding(ui.dp(12), 0, ui.dp(4), 0)
            addView(ui.text(StylingNames.category(activity, entry), Type.HEADING).apply { isAccessibilityHeading = true }, ui.params(0, WRAP, 1f))
            addView(ui.link(activity.getString(R.string.reset)) { reset(entry) }.apply {
                contentDescription = "${activity.getString(R.string.reset)} ${StylingNames.category(activity, entry)}"
            })
        })
        for ((index, styling) in StylingNames.STYLING.withIndex()) {
            detail.addView(ui.choice(
                activity.getString(StylingNames.STYLING_LABELS[index]), activity.getString(StylingNames.STYLING_SAMPLES[index]), style.styling == styling,
            ) { edit(entry, StyleStore.STYLING, styling, shipped.styling, redraw = true) })
        }
        detail.addView(ui.line(gap = 8).apply {
            minimumHeight = ui.dp(44)
            setPadding(ui.dp(12), 0, ui.dp(12), 0)
            addView(ui.text(activity.getString(R.string.structure_label), Type.ROW), ui.params(0, WRAP, 1f))
            addView(ui.segments(StylingNames.STRUCTURE_LABELS.map { activity.getString(it) }, StylingNames.STRUCTURE.indexOf(style.structure)) {
                edit(entry, StyleStore.STRUCTURE, StylingNames.STRUCTURE[it], shipped.structure, redraw = true)
            }, ui.params(ui.dp(if (ui.largeText) 180 else 150), WRAP))
        })
        val casual = knob(R.string.knob_casual, style.casual) { edit(entry, StyleStore.CASUAL, it, shipped.casual) }
        val lowercase = knob(R.string.knob_lowercase_starts, style.lowercaseStarts) { edit(entry, StyleStore.LOWERCASE_STARTS, it, shipped.lowercaseStarts) }
        val keepEnd = knob(R.string.knob_keep_end, style.keepEnd) { edit(entry, StyleStore.KEEP_END, it, shipped.keepEnd) }
        val cleanShort = knob(R.string.knob_clean_short, style.cleanShort) { edit(entry, StyleStore.CLEAN_SHORT, it, shipped.cleanShort) }
        if (ui.largeText) {
            for (toggle in listOf(casual, lowercase, keepEnd, cleanShort)) detail.addView(toggle, ui.params(MATCH, WRAP))
        } else {
            detail.addView(pair(casual, lowercase))
            detail.addView(pair(keepEnd, cleanShort))
        }
    }

    private fun knob(name: Int, on: Boolean, onChange: (Boolean) -> Unit): View {
        var ready = false
        return ui.toggle(activity.getString(name)) { if (ready) onChange(it) }.apply {
            isChecked = on
            ready = true
        }
    }

    private fun pair(left: View, right: View) = LinearLayout(activity).apply {
        addView(left, ui.params(0, MATCH, 1f))
        addView(View(activity).apply { setBackgroundColor(ui.color(R.color.line)) }, LinearLayout.LayoutParams(ui.hairline(), MATCH))
        addView(right, ui.params(0, MATCH, 1f))
    }

    /** A switch moves by itself, and drawing it anew would cut its movement short. */
    private fun edit(entry: Category, knob: String, value: Any, shipped: Any, redraw: Boolean = false) {
        val next = if (value == shipped) store().clearKnob(entry, knob) else store().setKnob(entry, knob, value)
        next.save(prefs)
        buildTable()
        if (redraw) buildDetail()
    }

    private fun reset(entry: Category) {
        val before = store()
        change(KNOBS.fold(before) { store, knob -> store.clearKnob(entry, knob) })
        activity.toast(activity.getString(R.string.category_reset, StylingNames.category(activity, entry))) { change(before) }
    }

    private fun buildApps() {
        val overrides = store().overrides()
        val latest = fields.withIndex().associate { (index, field) -> field.pkg to index }
        val chosen = fun(row: AppRow) = row.pkg in overrides.apps || overrides.fields.keys.any { it.startsWith("${row.pkg}/") }
        val rows = AppRows.rows(cfg, fields, overrides)
        val (used, unused) = rows.partition { it.pkg in latest || chosen(it) }
        apps.removeAllViews()
        apps.addView(ui.line(gap = 8).apply {
            minimumHeight = ui.dp(28)
            setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4))
            addView(ui.text(activity.getString(R.string.apps), Type.HEADING).apply { isAccessibilityHeading = true }, ui.params(0, WRAP, 1f))
            addView(ui.muted(activity.getString(R.string.apps_count, latest.size, rows.count(chosen))))
        })
        for (row in used.sortedByDescending { latest[it.pkg] ?: -1 }) apps.addView(appRow(row))
        if (unused.isEmpty()) return
        apps.addView(ui.line(gap = 8).apply {
            minimumHeight = ui.dp(Ui.TOUCH)
            setPadding(ui.dp(12), 0, ui.dp(12), 0)
            addView(ui.muted(activity.resources.getQuantityString(R.plurals.apps_builtin, unused.size, unused.size)), ui.params(0, WRAP, 1f))
            addView(ui.chevron(14).apply { rotation = if (builtInShown) 270f else 90f })
            ui.tappable(this) {
                builtInShown = !builtInShown
                buildApps()
            }
        })
        if (builtInShown) for (row in unused.sortedBy { activity.names.of(it.pkg).lowercase() }) apps.addView(appRow(row))
    }

    private fun widest(type: Type, vararg names: Int) = names.maxOf { ui.widthOf(activity.getString(it), type) }

    private fun appRow(row: AppRow) = ui.line(gap = 8).apply {
        val name = activity.names.of(row.pkg)
        val reason = StylingNames.source(activity, row.source)
        val style = ui.oneLine(ui.text(StylingNames.category(activity, row.category), Type.LABEL)).apply { gravity = Gravity.END }
        minimumHeight = ui.dp(Ui.TOUCH)
        setPadding(ui.dp(12), ui.dp(3), ui.dp(12), ui.dp(3))
        addView(ui.tile(name, row.pkg))
        val title = ui.text(name, Type.LABEL).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        if (ui.largeText) {
            addView(ui.column().apply {
                addView(title)
                addView(ui.muted(activity.getString(R.string.app_detail, fieldCount(row), reason)))
            }, ui.params(0, WRAP, 1f))
            addView(style)
        } else {
            addView(title, ui.params(0, WRAP, 1f))
            addView(ui.muted(fieldCount(row)))
            addView(ui.muted(reason).apply { gravity = Gravity.END }, ui.params(ui.dp(REASON), WRAP))
            addView(style, ui.params(widest(Type.LABEL, *Category.entries.map(StylingNames::category).toIntArray()), WRAP))
        }
        addView(ui.chevron(14))
        ui.tappable(this) { openSheet(row.pkg) }
    }

    private fun fieldCount(row: AppRow): String =
        if (row.fields.isEmpty()) activity.getString(R.string.fields_none)
        else activity.resources.getQuantityString(R.plurals.fields, row.fields.size, row.fields.size)

    private fun openSheet(pkg: String) {
        sheetApp = pkg
        sheet = Sheet(activity).apply {
            setOnDismissListener {
                sheet = null
                // A rotation tears the sheet down with the screen, and the next screen opens it again.
                if (!activity.isChangingConfigurations) {
                    sheetApp = null
                    sheetField = null
                }
            }
        }
        fillSheet()
        sheet?.show()
    }

    private fun fillSheet() {
        val open = sheet ?: return
        val pkg = sheetApp ?: return
        val overrides = store().overrides()
        val row = AppRows.rows(cfg, fields, overrides).firstOrNull { it.pkg == pkg } ?: AppRow(pkg, Category.DEFAULT, StyleSource.DEFAULT, emptyList())
        val field = sheetField?.let { id -> row.fields.firstOrNull { it.viewId == id } }
        open.onBack = if (field == null) null else ({ showField(null) })
        open.fill { if (field == null) appSheet(it, row, overrides) else fieldSheet(it, row, field, overrides) }
    }

    private fun showField(viewId: String?) {
        sheetField = viewId
        fillSheet()
    }

    private fun appSheet(into: LinearLayout, row: AppRow, overrides: StyleOverrides) {
        val name = activity.names.of(row.pkg)
        into.addView(ui.line(gap = 8).apply {
            minimumHeight = ui.dp(46)
            setPadding(ui.dp(12), ui.dp(4), ui.dp(4), ui.dp(4))
            addView(ui.tile(name, row.pkg))
            addView(ui.column().apply {
                addView(ui.text(name, Type.HEADING).apply { isAccessibilityHeading = true })
                if (name != row.pkg) addView(ui.muted(row.pkg))
            }, ui.params(0, WRAP, 1f))
            addView(ui.muted(fieldCount(row)))
            addView(closeButton())
        })
        val automatic = AppRows.rows(cfg, fields, overrides.copy(apps = overrides.apps - row.pkg)).firstOrNull { it.pkg == row.pkg }
        val without = automatic?.let { activity.getString(R.string.app_detail, StylingNames.category(activity, it.category), StylingNames.source(activity, it.source)) }
        choices(into, activity.getString(R.string.style_automatic), without, overrides.apps[row.pkg]) { picked ->
            change(if (picked == null) store().clearApp(row.pkg) else store().setApp(row.pkg, picked))
        }
        if (row.fields.isEmpty()) return
        into.addView(ui.section(activity.getString(R.string.fields_head)).apply { setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(4)) })
        for (field in row.fields.asReversed()) into.addView(fieldRow(field))
    }

    private fun fieldRow(field: FieldRow): View {
        val viewId = field.viewId
        val end = ui.column().apply {
            layoutParams = ui.params(WRAP, WRAP)
            gravity = Gravity.END
            addView(ui.text(StylingNames.category(activity, field.category), Type.LABEL))
            addView(ui.muted(StylingNames.source(activity, field.source)))
        }
        val title = viewId ?: activity.getString(R.string.field_no_view_id)
        val more = listOfNotNull(describe(field), activity.getString(R.string.field_no_view_id_detail).takeIf { viewId == null }).joinToString("\n")
        return if (viewId == null) ui.row(title, more, end) else ui.row(title, more, end, ui.chevron(14)) { showField(viewId) }
    }

    private fun describe(field: FieldRow): String {
        val line = if (field.multiLine) R.string.field_multi_line else R.string.field_single_line
        return "${field.hint ?: activity.getString(R.string.field_no_hint)}\n${activity.getString(line, field.inputType)}"
    }

    private fun fieldSheet(into: LinearLayout, row: AppRow, field: FieldRow, overrides: StyleOverrides) {
        val viewId = field.viewId ?: return
        into.addView(ui.line(gap = 4).apply {
            minimumHeight = ui.dp(46)
            setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4))
            addView(ui.iconButton(R.drawable.ic_back, 18, activity.getString(R.string.back)) { showField(null) })
            addView(ui.column().apply {
                addView(ui.text(viewId, Type.HEADING).apply { isAccessibilityHeading = true })
                addView(ui.muted("${activity.names.of(row.pkg)}\n${describe(field)}"))
            }, ui.params(0, WRAP, 1f))
            addView(closeButton())
        })
        val key = StyleOverrides.fieldKey(row.pkg, viewId)
        val without = AppRows.rows(cfg, fields, overrides.copy(fields = overrides.fields - key))
            .firstOrNull { it.pkg == row.pkg }?.fields?.firstOrNull { it.viewId == viewId }
            ?.let { activity.getString(R.string.app_detail, StylingNames.category(activity, it.category), StylingNames.source(activity, it.source)) }
        choices(into, activity.getString(R.string.style_same_as_app), without, overrides.fields[key]) { picked ->
            change(if (picked == null) store().clearField(row.pkg, viewId) else store().setField(row.pkg, viewId, picked))
        }
    }

    private fun closeButton() = ui.iconButton(R.drawable.ic_close, 18, activity.getString(R.string.close)) { sheet?.dismiss() }

    private fun choices(into: LinearLayout, first: String, without: String?, chosen: Category?, onPick: (Category?) -> Unit) {
        into.addView(ui.choice(first, null, chosen == null, without) { onPick(null) })
        for (entry in Category.entries) into.addView(ui.choice(StylingNames.category(activity, entry), null, chosen == entry) { onPick(entry) })
    }

    private companion object {
        const val STATE_CATEGORY = "category"
        const val STATE_BUILT_IN = "built_in"
        const val STATE_APP = "sheet_app"
        const val STATE_FIELD = "sheet_field"
        const val GAP = 5
        val MARKS = listOf(R.string.column_casual, R.string.column_lowercase, R.string.column_keep_end, R.string.column_clean_short)
        
        /** The column that holds all three texts, next to the four marks together. */
        const val WIDE_COLUMN = 0.75f

        /** Holds the longest reason on two lines and every other on one. */
        const val REASON = 82
        val KNOBS = listOf(
            StyleStore.STYLING, StyleStore.STRUCTURE, StyleStore.CASUAL, StyleStore.LOWERCASE_STARTS, StyleStore.KEEP_END, StyleStore.CLEAN_SHORT,
        )
    }
}
