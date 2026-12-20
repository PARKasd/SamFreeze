package com.samfreeze.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import com.samfreeze.app.R
import com.samfreeze.app.SamFreezeApp
import com.samfreeze.app.data.CustomApkOpResult
import com.samfreeze.app.data.CustomApkState
import com.samfreeze.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Home-screen toggle widget for the user's selected Custom APK.
 *
 * Reads metadata and real install state from [com.samfreeze.app.data.CustomApkRepository]:
 *  - No APK selected -> tapping opens SamFreeze Settings tab.
 *  - Not installed   -> tapping installs via PrivilegeExecutor (`pm install -r -S <size>`).
 *  - Installed       -> tapping uninstalls via PrivilegeExecutor (`pm uninstall <pkg>`).
 */
class ApkInstallWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_TOGGLE_APK = "com.samfreeze.app.widget.ACTION_TOGGLE_APK"

        fun refreshAll(
            context: Context,
            busy: Boolean = false,
            busyInstalling: Boolean? = null
        ) {
            try {
                val appCtx = context.applicationContext as SamFreezeApp
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(
                    ComponentName(context, ApkInstallWidgetProvider::class.java)
                )
                if (ids.isEmpty()) return

                CoroutineScope(Dispatchers.IO).launch {
                    val state = appCtx.customApkRepository.loadCurrentState()
                    for (id in ids) {
                        updateWidget(context, manager, id, state, busy, busyInstalling)
                    }
                }
            } catch (_: Throwable) {
                // Never break callers if widget manager is unavailable.
            }
        }

        private fun updateWidget(
            context: Context,
            manager: AppWidgetManager,
            appWidgetId: Int,
            state: CustomApkState,
            busy: Boolean = false,
            busyInstalling: Boolean? = null
        ) {
            val views = RemoteViews(context.packageName, R.layout.widget_apk_install)
            val meta = state.metadata

            if (meta == null) {
                views.setInt(R.id.widget_apk_root, "setBackgroundResource", R.drawable.widget_freeze_bg_neutral)
                views.setImageViewResource(R.id.widget_apk_icon, R.drawable.ic_widget_apk)
                views.setTextViewText(R.id.widget_apk_name, context.getString(R.string.widget_apk_tap_to_pick))
                views.setViewVisibility(R.id.widget_apk_pkg, View.GONE)
                views.setViewVisibility(R.id.widget_apk_toggle_icon, View.GONE)
                views.setTextViewText(R.id.widget_apk_status_badge, context.getString(R.string.widget_status_setup))
                views.setInt(R.id.widget_apk_status_badge, "setBackgroundResource", R.drawable.widget_badge_frozen)
                views.setOnClickPendingIntent(R.id.widget_apk_root, createOpenSettingsPendingIntent(context, appWidgetId))
                manager.updateAppWidget(appWidgetId, views)
                return
            }

            views.setImageViewResource(R.id.widget_apk_icon, R.drawable.ic_widget_apk)
            views.setTextViewText(R.id.widget_apk_name, meta.label)
            views.setTextViewText(R.id.widget_apk_pkg, meta.packageName)
            views.setViewVisibility(R.id.widget_apk_pkg, View.VISIBLE)

            when {
                busy -> {
                    val labelRes = if (busyInstalling == true) {
                        R.string.custom_apk_status_installing
                    } else {
                        R.string.custom_apk_status_uninstalling
                    }
                    views.setInt(R.id.widget_apk_root, "setBackgroundResource", R.drawable.widget_freeze_bg_frozen)
                    views.setViewVisibility(R.id.widget_apk_toggle_icon, View.GONE)
                    views.setTextViewText(R.id.widget_apk_status_badge, context.getString(labelRes))
                    views.setInt(R.id.widget_apk_status_badge, "setBackgroundResource", R.drawable.widget_badge_frozen)
                }
                state.isInstalled -> {
                    views.setInt(R.id.widget_apk_root, "setBackgroundResource", R.drawable.widget_freeze_bg_active)
                    views.setViewVisibility(R.id.widget_apk_toggle_icon, View.VISIBLE)
                    views.setImageViewResource(R.id.widget_apk_toggle_icon, R.drawable.ic_widget_toggle_on)
                    views.setTextViewText(R.id.widget_apk_status_badge, context.getString(R.string.widget_apk_badge_installed))
                    views.setInt(R.id.widget_apk_status_badge, "setBackgroundResource", R.drawable.widget_badge_active)
                }
                !state.isFileAvailable -> {
                    views.setInt(R.id.widget_apk_root, "setBackgroundResource", R.drawable.widget_freeze_bg_neutral)
                    views.setViewVisibility(R.id.widget_apk_toggle_icon, View.GONE)
                    views.setTextViewText(R.id.widget_apk_status_badge, context.getString(R.string.widget_status_removed))
                    views.setInt(R.id.widget_apk_status_badge, "setBackgroundResource", R.drawable.widget_badge_error)
                }
                else -> {
                    views.setInt(R.id.widget_apk_root, "setBackgroundResource", R.drawable.widget_freeze_bg_neutral)
                    views.setViewVisibility(R.id.widget_apk_toggle_icon, View.VISIBLE)
                    views.setImageViewResource(R.id.widget_apk_toggle_icon, R.drawable.ic_widget_toggle_off)
                    views.setTextViewText(R.id.widget_apk_status_badge, context.getString(R.string.widget_apk_badge_not_installed))
                    views.setInt(R.id.widget_apk_status_badge, "setBackgroundResource", R.drawable.widget_badge_frozen)
                }
            }

            val tapIntent = if (!state.isInstalled && !state.isFileAvailable) {
                createOpenSettingsPendingIntent(context, appWidgetId)
            } else {
                createTogglePendingIntent(context, appWidgetId)
            }
            views.setOnClickPendingIntent(R.id.widget_apk_root, tapIntent)
            manager.updateAppWidget(appWidgetId, views)
        }

        private fun createOpenSettingsPendingIntent(context: Context, appWidgetId: Int): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                data = Uri.parse("samfreeze://apk_widget_settings/$appWidgetId")
                putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            return PendingIntent.getActivity(
                context,
                appWidgetId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun createTogglePendingIntent(context: Context, appWidgetId: Int): PendingIntent {
            val intent = Intent(context, ApkInstallWidgetProvider::class.java).apply {
                action = ACTION_TOGGLE_APK
                data = Uri.parse("samfreeze://apk_widget_toggle/$appWidgetId")
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            }
            return PendingIntent.getBroadcast(
                context,
                appWidgetId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pendingResult = goAsync()
        val appCtx = context.applicationContext as SamFreezeApp
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val state = appCtx.customApkRepository.loadCurrentState()
                for (id in appWidgetIds) {
                    updateWidget(context, appWidgetManager, id, state)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action != ACTION_TOGGLE_APK) return

        val pendingResult = goAsync()
        val appCtx = context.applicationContext as SamFreezeApp

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val current = appCtx.customApkRepository.loadCurrentState()
                val meta = current.metadata
                if (meta == null || (!current.isInstalled && !current.isFileAvailable)) {
                    refreshAll(context, busy = false)
                    withContext(Dispatchers.Main) {
                        val openIntent = Intent(context, MainActivity::class.java).apply {
                            putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        }
                        context.startActivity(openIntent)
                    }
                    return@launch
                }

                val shouldInstall = !current.isInstalled
                refreshAll(context, busy = true, busyInstalling = shouldInstall)

                val result = appCtx.customApkRepository.setInstalled(shouldInstall)
                refreshAll(context, busy = false)

                withContext(Dispatchers.Main) {
                    val msg = when (result) {
                        is CustomApkOpResult.Success -> {
                            if (result.installed) {
                                context.getString(R.string.custom_apk_toast_installed, meta.label)
                            } else {
                                context.getString(R.string.custom_apk_toast_uninstalled, meta.label)
                            }
                        }
                        is CustomApkOpResult.NoPrivilege -> context.getString(R.string.widget_no_access)
                        is CustomApkOpResult.ProtectedPackage -> context.getString(R.string.error_protected_uninstall)
                        is CustomApkOpResult.NoApkSelected -> context.getString(R.string.custom_apk_status_none)
                        is CustomApkOpResult.Failure -> context.getString(R.string.custom_apk_toast_failed, result.details)
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
