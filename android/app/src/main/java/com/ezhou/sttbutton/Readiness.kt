package com.ezhou.sttbutton

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/** What the button still needs before it can take a dictation. */
class Readiness(val serviceOn: Boolean, val microphoneAllowed: Boolean, val missingFiles: List<String>, val buttonHidden: Boolean) {
    val ready: Boolean get() = serviceOn && microphoneAllowed && missingFiles.isEmpty()

    companion object {
        fun of(context: Context) = Readiness(
            serviceOn(context),
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
            ModelFiles.missing(context.filesDir),
            Overlay.isHidden(context),
        )

        private fun serviceOn(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            // The app has one accessibility service, whichever class a build registers for it.
            return enabled.split(':').mapNotNull(ComponentName::unflattenFromString).any { it.packageName == context.packageName }
        }
    }
}
