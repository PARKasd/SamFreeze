package com.samfreeze.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import com.samfreeze.app.R
import com.samfreeze.app.SamFreezeApp
import com.samfreeze.app.data.PackageRepository
import com.samfreeze.app.model.AppState
import com.samfreeze.app.root.ActiveBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Per-app Freeze/Unfreeze toggle widget.
 *
 * Each widget instance is bound to a single app chosen during widget setup
 * (or reconfigured later via [AppFreezeWidgetConfigActivity]). Tapping the
 * widget acts as an ON/OFF toggle switch for that app's enabled state:
 *   - ACTIVE (ON)  -> freezes/disables the app
 *   - FROZEN (OFF) -> unfreezes/enables the app
 * using SamFreeze's existing [PackageRepository] and [com.samfreeze.app.root.RootShell],
 * then updates every widget instance bound to that package.
 */
class AppFreezeWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_TOGGLE_FREEZE = "com.samfreeze.app.widget.ACTION_TOGGLE_FREEZE"
        private const val ICON_SIZE_PX = 96

        fun updateWidget(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_app_freeze)
            val packageName = WidgetPreferences.getPackageName(context, appWidgetId)

            if (packageName.isNullOrBlank()) {
                bindUnconfiguredState(context, views, appWidgetId)
                appWidgetManager.updateAppWidget(appWidgetId, views)
                return
            }

            val pm = context.packageManager
            val appInfo = getInstalledApplicationInfo(pm, packageName)
            if (appInfo == null) {
                val savedLabel = WidgetPreferences.getSavedLabel(context, appWidgetId) ?: packageName
                bindRemovedState(context, views, appWidgetId, savedLabel)
                appWidgetManager.updateAppWidget(appWidgetId, views)
                return
            }

            val label = try {
                pm.getApplicationLabel(appInfo).toString()
            } catch (_: Throwable) {
                WidgetPreferences.getSavedLabel(context, appWidgetId) ?: packageName
            }

            val appCtx = context.applicationContext as SamFreezeApp
            val state = appCtx.packageRepository.resolveState(packageName)
            val isFrozen = state == AppState.FROZEN

            views.setInt(
                R.id.widget_root,
                "setBackgroundResource",
                if (isFrozen) R.drawable.widget_freeze_bg_frozen else R.drawable.widget_freeze_bg_active
            )
            views.setTextViewText(R.id.widget_app_name, label)
            views.setViewVisibility(R.id.widget_toggle_icon, View.VISIBLE)
            views.setImageViewResource(
                R.id.widget_toggle_icon,
                if (isFrozen) R.drawable.ic_widget_toggle_off else R.drawable.ic_widget_toggle_on
            )
            views.setTextViewText(
                R.id.widget_status_badge,
                context.getString(if (isFrozen) R.string.frozen else R.string.active)
            )
            views.setInt(
                R.id.widget_status_badge,
                "setBackgroundResource",
                if (isFrozen) R.drawable.widget_badge_frozen else R.drawable.widget_badge_active
            )

            val iconBitmap = loadIconBitmap(pm, packageName, frozenEffect = isFrozen)
            if (iconBitmap != null) {
                views.setImageViewBitmap(R.id.widget_app_icon, iconBitmap)
            } else {
                views.setImageViewResource(R.id.widget_app_icon, R.mipmap.ic_launcher)
            }

            val toggleIntent = Intent(context, AppFreezeWidgetProvider::class.java).apply {
                action = ACTION_TOGGLE_FREEZE
                // Unique URI per widget prevents Android from collapsing PendingIntents across widgets.
                data = Uri.parse("samfreeze://app_freeze_widget/$appWidgetId")
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                appWidgetId,
                toggleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, pendingIntent)

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        /**
         * Refreshes all active home-screen widgets bound to [packageName].
         * Called both after a widget tap and after in-app freeze/unfreeze actions.
         */
        fun notifyPackageStateChanged(context: Context, packageName: String) {
            try {
                val manager = AppWidgetManager.getInstance(context)
                val activeIds = manager.getAppWidgetIds(
                    ComponentName(context, AppFreezeWidgetProvider::class.java)
                ).toSet()
                val matchingIds = WidgetPreferences.findWidgetIdsForPackage(context, packageName)
                for (id in matchingIds) {
                    if (id in activeIds) {
                        updateWidget(context, manager, id)
                    }
                }
            } catch (_: Throwable) {
                // Never break in-app operations if widget manager is unavailable.
            }
        }

        private fun bindUnconfiguredState(context: Context, views: RemoteViews, appWidgetId: Int) {
            views.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_freeze_bg_neutral)
            views.setImageViewResource(R.id.widget_app_icon, R.mipmap.ic_launcher)
            views.setTextViewText(R.id.widget_app_name, context.getString(R.string.widget_app_freeze_tap_to_setup))
            views.setViewVisibility(R.id.widget_toggle_icon, View.GONE)
            views.setTextViewText(R.id.widget_status_badge, context.getString(R.string.widget_status_setup))
            views.setInt(R.id.widget_status_badge, "setBackgroundResource", R.drawable.widget_badge_frozen)
            views.setOnClickPendingIntent(R.id.widget_root, createConfigurePendingIntent(context, appWidgetId))
        }

        private fun bindRemovedState(
            context: Context,
            views: RemoteViews,
            appWidgetId: Int,
            savedLabel: String
        ) {
            views.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_freeze_bg_neutral)
            views.setImageViewResource(R.id.widget_app_icon, R.mipmap.ic_launcher)
            views.setTextViewText(R.id.widget_app_name, savedLabel)
            views.setViewVisibility(R.id.widget_toggle_icon, View.GONE)
            views.setTextViewText(R.id.widget_status_badge, context.getString(R.string.widget_status_removed))
            views.setInt(R.id.widget_status_badge, "setBackgroundResource", R.drawable.widget_badge_error)
            views.setOnClickPendingIntent(R.id.widget_root, createConfigurePendingIntent(context, appWidgetId))
        }

        private fun createConfigurePendingIntent(context: Context, appWidgetId: Int): PendingIntent {
            val configIntent = Intent(context, AppFreezeWidgetConfigActivity::class.java).apply {
                action = AppWidgetManager.ACTION_APPWIDGET_CONFIGURE
                data = Uri.parse("samfreeze://app_freeze_widget_config/$appWidgetId")
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            return PendingIntent.getActivity(
                context,
                appWidgetId,
                configIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun getInstalledApplicationInfo(pm: PackageManager, packageName: String) = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
        } catch (_: Throwable) {
            null
        }

        private fun loadIconBitmap(pm: PackageManager, packageName: String, frozenEffect: Boolean): Bitmap? {
            val drawable: Drawable = try {
                pm.getApplicationIcon(packageName)
            } catch (_: Throwable) {
                return null
            }

            val base = Bitmap.createBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888)
            val baseCanvas = Canvas(base)
            drawable.setBounds(0, 0, ICON_SIZE_PX, ICON_SIZE_PX)
            drawable.draw(baseCanvas)

            if (!frozenEffect) return base

            // Desaturate and lightly dim the icon when frozen for instant OFF/Frozen feedback.
            val frozenBitmap = Bitmap.createBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(frozenBitmap)
            val colorMatrix = ColorMatrix().apply { setSaturation(0.25f) }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(colorMatrix)
                alpha = 205
            }
            canvas.drawBitmap(base, 0f, 0f, paint)
            base.recycle()
            return frozenBitmap
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (appWidgetId in appWidgetIds) {
            updateWidget(context, appWidgetManager, appWidgetId)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        for (appWidgetId in appWidgetIds) {
            WidgetPreferences.deleteWidget(context, appWidgetId)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action != ACTION_TOGGLE_FREEZE) return

        val appWidgetId = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        )
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return

        val manager = AppWidgetManager.getInstance(context)
        val packageName = WidgetPreferences.getPackageName(context, appWidgetId)

        if (packageName.isNullOrBlank()) {
            updateWidget(context, manager, appWidgetId)
            val configIntent = Intent(context, AppFreezeWidgetConfigActivity::class.java).apply {
                action = AppWidgetManager.ACTION_APPWIDGET_CONFIGURE
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            context.startActivity(configIntent)
            return
        }

        val appInfo = getInstalledApplicationInfo(context.packageManager, packageName)
        if (appInfo == null) {
            updateWidget(context, manager, appWidgetId)
            Toast.makeText(
                context,
                context.getString(R.string.widget_app_uninstalled),
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        val appLabel = try {
            context.packageManager.getApplicationLabel(appInfo).toString()
        } catch (_: Throwable) {
            WidgetPreferences.getSavedLabel(context, appWidgetId) ?: packageName
        }

        val pendingResult = goAsync()
        val appCtx = context.applicationContext as SamFreezeApp

        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (appCtx.packageRepository.isHidden(packageName)) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.widget_app_protected),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    return@launch
                }

                val backend = appCtx.privilegeExecutor.checkAvailability()
                if (backend == ActiveBackend.NONE) {
                    updateWidget(context, manager, appWidgetId)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.widget_no_access),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    return@launch
                }

                val currentState = appCtx.packageRepository.resolveState(packageName)
                val shouldUnfreeze = currentState == AppState.FROZEN
                val result = if (shouldUnfreeze) {
                    appCtx.packageRepository.unfreeze(packageName)
                } else {
                    appCtx.packageRepository.freeze(packageName)
                }

                notifyPackageStateChanged(context, packageName)

                withContext(Dispatchers.Main) {
                    val toastText = when (result) {
                        is PackageRepository.OpResult.Success -> {
                            if (result.newState == AppState.FROZEN) {
                                context.getString(R.string.widget_app_frozen_toast, appLabel)
                            } else {
                                context.getString(R.string.widget_app_unfrozen_toast, appLabel)
                            }
                        }
                        is PackageRepository.OpResult.Failure -> result.message
                    }
                    Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
