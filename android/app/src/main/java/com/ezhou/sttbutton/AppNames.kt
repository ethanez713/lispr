package com.ezhou.sttbutton

import android.content.Context
import android.content.pm.PackageManager

/** Names of other apps as the launcher shows them, or the package name of one that is not installed. */
class AppNames(private val context: Context) {
    private val known = HashMap<String, String>()

    fun of(pkg: String): String = known.getOrPut(pkg) {
        try {
            val info = context.packageManager.getApplicationInfo(pkg, 0)
            context.packageManager.getApplicationLabel(info).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            pkg
        }
    }
}
