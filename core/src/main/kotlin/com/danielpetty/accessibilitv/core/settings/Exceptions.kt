package com.danielpetty.accessibilitv.core.settings

/** What happens to advertisements in this app, or for null in every app that has no rule for that. */
fun Settings.adsIn(app: String?): AdHandling {
    val rule = apps[app]
    return AdHandling(rule?.adAction ?: ads.action, rule?.adSoftenDb ?: ads.softenDb)
}

/** The apps that a choice about advertisements everywhere does not reach, because their own rule says something else. */
fun Settings.appsWithOtherAds(): Set<String> = apps.keys.filterTo(mutableSetOf()) { app ->
    val here = adsIn(app)
    here.action != ads.action || here.action == AdAction.SOFTEN && here.softenDb != ads.softenDb
}

/** The apps in which loud sounds are held down more or less firmly than everywhere, because their own rule says so. */
fun Settings.appsWithOtherStrength(): Set<String> = apps.filterValues { it.strength != null && it.strength != protection.strength }.keys

/** Names all of them, or two and how many more there are. */
fun List<String>.namesInWords(): String =
    if (size <= MOST_NAMES) joinToString(" and ") else "${take(MOST_NAMES).joinToString()} and ${size - MOST_NAMES} more"

private const val MOST_NAMES = 2
