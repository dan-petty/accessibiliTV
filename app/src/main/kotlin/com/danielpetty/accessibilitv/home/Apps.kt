package com.danielpetty.accessibilitv.home

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.danielpetty.accessibilitv.core.assistant.KnownApp

/** The name that people know an app by. */
fun Context.appLabel(app: String?): String = try {
    if (app == null) "This app" else packageManager.getApplicationLabel(packageManager.getApplicationInfo(app, 0)).toString()
} catch (e: PackageManager.NameNotFoundException) {
    "This app"
}

/** Every app that the home screen of the TV can start, except this one, by name. */
fun Context.installedApps(): List<KnownApp> =
    listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)
        .flatMap { packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(it), 0) }
        .filter { it.activityInfo.packageName != packageName }
        .distinctBy { it.activityInfo.packageName }
        .map { KnownApp(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }
        .sortedBy { it.label.lowercase() }
