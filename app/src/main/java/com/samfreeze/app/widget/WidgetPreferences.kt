package com.samfreeze.app.widget

import android.content.Context

/**
 * Lightweight SharedPreferences store mapping each home-screen App Freeze
 * widget instance (`appWidgetId`) to its configured target package and
 * cached app label (used as a fallback if the target app is later removed).
 */
object WidgetPreferences {
    private const val PREFS_NAME = "samfreeze_app_widgets"
    private const val KEY_PKG_PREFIX = "widget_pkg_"
    private const val KEY_LABEL_PREFIX = "widget_label_"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveWidget(context: Context, appWidgetId: Int, packageName: String, appLabel: String) {
        prefs(context).edit()
            .putString(KEY_PKG_PREFIX + appWidgetId, packageName)
            .putString(KEY_LABEL_PREFIX + appWidgetId, appLabel)
            .apply()
    }

    fun getPackageName(context: Context, appWidgetId: Int): String? =
        prefs(context).getString(KEY_PKG_PREFIX + appWidgetId, null)

    fun getSavedLabel(context: Context, appWidgetId: Int): String? =
        prefs(context).getString(KEY_LABEL_PREFIX + appWidgetId, null)

    fun deleteWidget(context: Context, appWidgetId: Int) {
        prefs(context).edit()
            .remove(KEY_PKG_PREFIX + appWidgetId)
            .remove(KEY_LABEL_PREFIX + appWidgetId)
            .apply()
    }

    fun findWidgetIdsForPackage(context: Context, packageName: String): List<Int> {
        val all = prefs(context).all
        val matching = mutableListOf<Int>()
        for ((key, value) in all) {
            if (key.startsWith(KEY_PKG_PREFIX) && value == packageName) {
                key.removePrefix(KEY_PKG_PREFIX).toIntOrNull()?.let { matching.add(it) }
            }
        }
        return matching
    }
}
