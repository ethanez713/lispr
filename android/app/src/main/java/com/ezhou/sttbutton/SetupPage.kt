package com.ezhou.sttbutton

import android.Manifest
import android.content.pm.PackageManager
import android.text.format.Formatter
import android.view.View
import android.widget.LinearLayout
import java.io.File
import java.text.NumberFormat
import java.util.concurrent.Executors

/** The rows that say what the app may do and what it lacks, shown whole in Setup and as a to-do list on Takes. */
class SetupRows(private val activity: MainActivity) {
    private val ui = activity.ui

    fun unfinished(readiness: Readiness): LinearLayout = ui.panel().apply {
        if (!readiness.serviceOn) addView(service(false))
        if (!readiness.microphoneAllowed) addView(microphone(false))
        val missing = readiness.missingFiles.size
        if (missing > 0) addView(ui.row(activity.getString(R.string.model_files), activity.getString(R.string.model_missing_detail), missingOf(missing, ModelFiles.required.size)))
    }

    fun service(on: Boolean): View {
        val title = activity.getString(R.string.service_title)
        return if (on) granted(title, R.string.service_detail, R.string.on, activity::openAccessibilitySettings)
        else ui.row(title, activity.getString(R.string.off), ui.button(activity.getString(R.string.turn_on), primary = true, onClick = activity::openAccessibilitySettings))
    }

    fun microphone(allowed: Boolean): View {
        val title = activity.getString(R.string.microphone_title)
        return if (allowed) granted(title, R.string.microphone_detail, R.string.allowed, activity::openAppSettings)
        else ui.row(title, activity.getString(R.string.not_allowed), ui.button(activity.getString(R.string.allow), primary = true, onClick = activity::allowMicrophone))
    }

    /** Dictation works without it, so it is not on the to-do list; copied text then goes unannounced once the bar closes. */
    fun notification(allowed: Boolean): View {
        val title = activity.getString(R.string.notification_title)
        return if (allowed) granted(title, R.string.notification_detail, R.string.on, activity::openAppSettings)
        else ui.row(title, activity.getString(R.string.notification_off_detail), ui.button(activity.getString(R.string.allow), onClick = activity::allowNotifications))
    }

    private fun granted(title: String, detail: Int, state: Int, onClick: () -> Unit) =
        ui.row(title, activity.getString(detail), ui.text(activity.getString(state), Type.LABEL, ui.color(R.color.good)), ui.chevron(), onClick = onClick)

    fun models(missing: List<String>): List<View> {
        val rows = MODELS.map { model ->
            val files = ModelFiles.required.filter { it.startsWith(model.path) }
            val gone = files.count { it in missing }
            val state = if (gone > 0) missingOf(gone, files.size)
            else ui.muted(Formatter.formatShortFileSize(activity, files.sumOf { File(activity.filesDir, it).length() }))
            ui.row(activity.getString(model.name), activity.getString(model.detail), state)
        }
        return if (missing.isEmpty()) rows else rows + ui.row(activity.getString(R.string.model_files), activity.getString(R.string.model_missing_detail))
    }

    private fun missingOf(gone: Int, all: Int) = ui.text(activity.getString(R.string.model_missing, gone, all), Type.META_BOLD, ui.color(R.color.red_text))

    private class Model(val path: String, val name: Int, val detail: Int)

    private companion object {
        val MODELS = listOf(
            Model(ModelFiles.UNIFIED, R.string.model_speech, R.string.model_speech_detail),
            Model(ModelFiles.PREVIEW, R.string.model_preview, R.string.model_preview_detail),
            Model(ModelFiles.S1_MINI, R.string.model_cleanup, R.string.model_cleanup_detail),
        )
    }
}

/** What the app may do, what it has on the phone, and whose work it is built on. */
class SetupPage(private val activity: MainActivity) : Page {
    private val ui = activity.ui
    private val rows = SetupRows(activity)
    private val content = ui.column()
    private var recordingsBytes: Long? = null

    override val view: View = ui.column().apply {
        addView(activity.header(activity.getString(R.string.tab_setup)))
        addView(ui.scroll(content), ui.params(MATCH, 0, 1f))
    }

    override fun refresh() {
        build()
        activity.history.refresh { activity.runOnUiThread(::build) }
        measure.execute {
            val bytes = File(activity.filesDir, "takes").listFiles()?.sumOf { it.length() } ?: 0
            activity.runOnUiThread {
                recordingsBytes = bytes
                build()
            }
        }
    }

    private fun build() {
        val readiness = Readiness.of(activity)
        val notifications = activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        content.removeAllViews()
        content.setPadding(0, 0, 0, ui.dp(12))
        block(R.string.section_access,
            rows.service(readiness.serviceOn), rows.microphone(readiness.microphoneAllowed), rows.notification(notifications),
            ui.row(activity.getString(R.string.restricted_title), activity.getString(R.string.restricted_detail),
                ui.button(activity.getString(R.string.open), onClick = activity::openAppSettings)),
        )
        block(R.string.section_models, *rows.models(readiness.missingFiles).toTypedArray())
        val history = activity.history.latest
        block(R.string.section_kept,
            ui.row(activity.getString(R.string.kept_takes), activity.getString(R.string.kept_takes_detail),
                ui.muted(history?.let { NumberFormat.getIntegerInstance().format(it.takes.size) }.orEmpty()), ui.chevron()) { activity.show(Tab.TAKES) },
            ui.row(activity.getString(R.string.kept_log), activity.getString(R.string.kept_log_detail), size(history?.logBytes)),
            ui.row(activity.getString(R.string.kept_audio), activity.getString(R.string.kept_audio_detail), size(recordingsBytes)),
        )
        block(R.string.section_about,
            ui.row(activity.getString(R.string.version), null, ui.muted(activity.packageManager.getPackageInfo(activity.packageName, 0).versionName.orEmpty())),
            ui.row(activity.getString(R.string.licences), activity.getString(R.string.licences_detail), ui.chevron(), onClick = ::showLicences),
        )
    }

    private fun size(bytes: Long?) = ui.muted(bytes?.let { Formatter.formatShortFileSize(activity, it) }.orEmpty())

    private fun block(title: Int, vararg lines: View) {
        content.addView(ui.section(activity.getString(title)))
        content.addView(ui.panel().apply { for (line in lines) addView(line) })
    }

    private fun showLicences() {
        val sheet = Sheet(activity)
        sheet.fill { into ->
            into.addView(ui.line().apply {
                minimumHeight = ui.dp(46)
                setPadding(ui.dp(12), 0, ui.dp(4), 0)
                addView(ui.text(activity.getString(R.string.licences), Type.HEADING).apply { isAccessibilityHeading = true }, ui.params(0, WRAP, 1f))
                addView(ui.iconButton(R.drawable.ic_close, 18, activity.getString(R.string.close)) { sheet.dismiss() })
            })
            for ((name, terms) in LICENCES) into.addView(ui.row(activity.getString(name), activity.getString(terms)))
        }
        sheet.show()
    }

    private companion object {
        val measure = Executors.newSingleThreadExecutor()
        val LICENCES = listOf(
            R.string.model_speech_detail to R.string.licence_nvidia,
            R.string.model_preview_detail to R.string.licence_cc_by,
            R.string.model_cleanup_detail to R.string.licence_s1,
            R.string.licence_sherpa_title to R.string.licence_sherpa,
            R.string.licence_onnx_title to R.string.licence_mit,
            R.string.licence_manrope_title to R.string.licence_manrope,
            R.string.licence_piazzolla_title to R.string.licence_piazzolla,
            R.string.licence_lucide_title to R.string.licence_lucide,
        )
    }
}
