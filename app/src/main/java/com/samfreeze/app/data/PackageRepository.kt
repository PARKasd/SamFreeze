package com.samfreeze.app.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.Log
import com.samfreeze.app.model.AppInfo
import com.samfreeze.app.model.AppSource
import com.samfreeze.app.model.AppState
import com.samfreeze.app.root.Commands
import com.samfreeze.app.R
import com.samfreeze.app.root.ActiveBackend
import com.samfreeze.app.root.PrivilegeExecutor
import com.samfreeze.app.util.ProtectedPackages
import com.samfreeze.app.widget.AppFreezeWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "SamFreeze"

/**
 * Discovers installed applications and their real enabled/disabled state
 * directly from PackageManager (the authoritative source — never trusted
 * from a local cache), and performs freeze/unfreeze operations through
 * [RootShell], always re-querying actual state afterward so the UI can
 * never show a state that doesn't match reality.
 *
 * Packages in the hidden safety list ([ProtectedPackages]) are filtered
 * out of every result here — they never reach the UI at all, not even as
 * a disabled/locked row, per design: nothing about them is user-editable.
 */
class PackageRepository(
    private val context: Context,
    private val executor: PrivilegeExecutor
) {
    private val pm: PackageManager get() = context.packageManager

    /**
     * In-memory icon cache. This is the fix for the scroll stutter: without
     * it, every row re-fetched its icon from PackageManager (a real decode,
     * not free) every single time it scrolled back into view, since
     * LazyColumn recycles and recomposes rows constantly while scrolling.
     * Icons never change during a session, so caching them once is safe.
     */
    private val iconCache = ConcurrentHashMap<String, Drawable>()

    /**
     * Loads the full installed-app list (not just launchable apps) with
     * their current enabled state, minus the hidden safety-list packages.
     * Icons are NOT loaded here — see [loadIcon] which callers should
     * invoke lazily per-row off the main thread (e.g. as items become visible).
     */
    suspend fun loadInstalledApps(): List<AppInfo> = withContext(Dispatchers.Default) {
        val apps: List<ApplicationInfo> = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "getInstalledApplications failed: ${t.javaClass.simpleName}: ${t.message}")
            emptyList()
        }

        val hidden = ProtectedPackages.defaultProtectedSet(apps.map { it.packageName })

        apps.filter { it.packageName !in hidden }
            .map { appInfo ->
                val label = try {
                    pm.getApplicationLabel(appInfo).toString()
                } catch (t: Throwable) {
                    appInfo.packageName
                }
                val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val versionName = try {
                    pm.getPackageInfo(appInfo.packageName, 0).versionName
                } catch (t: Throwable) {
                    null
                }
                AppInfo(
                    packageName = appInfo.packageName,
                    label = label,
                    isSystemApp = isSystem,
                    state = resolveState(appInfo.packageName),
                    versionName = versionName,
                    uid = appInfo.uid,
                    source = classifySource(appInfo.packageName),
                    apkPath = apkDirOf(appInfo)
                )
            }.sortedBy { it.label.lowercase() }
    }

    /**
     * Directory the APK actually lives in (e.g. /system/priv-app/Foo), derived
     * from sourceDir with the base.apk filename stripped off — that's the part
     * that tells the user "where the app is from" (/system/app, /product, /data/app, etc).
     */
    private fun apkDirOf(appInfo: ApplicationInfo): String? {
        val source = appInfo.sourceDir ?: return null
        return try {
            source.substringBeforeLast('/')
        } catch (t: Throwable) {
            null
        }
    }

    private fun classifySource(pkg: String): AppSource = when {
        pkg.startsWith("com.samsung.") || pkg.startsWith("com.sec.") -> AppSource.SAMSUNG
        pkg.startsWith("com.google.") -> AppSource.GOOGLE
        pkg == "android" || pkg.startsWith("com.android.") -> AppSource.AOSP
        else -> AppSource.OTHER
    }

    /** Loads a single app's icon off the calling (background) thread, cached after first fetch. */
    suspend fun loadIcon(packageName: String): Drawable? = withContext(Dispatchers.IO) {
        iconCache[packageName]?.let { return@withContext it }
        try {
            val icon = pm.getApplicationIcon(packageName)
            iconCache[packageName] = icon
            icon
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * Resolves the authoritative current state using the PackageManager
     * API (not a root command, not a cache) — this covers reboot, another
     * package manager, system updates, etc.
     */
    fun resolveState(packageName: String): AppState {
        return try {
            when (pm.getApplicationEnabledSetting(packageName)) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> AppState.ACTIVE

                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> AppState.FROZEN

                else -> AppState.UNKNOWN
            }
        } catch (t: Throwable) {
            AppState.UNKNOWN
        }
    }

    suspend fun refreshState(packageName: String): AppState = withContext(Dispatchers.Default) {
        resolveState(packageName)
    }

    sealed class OpResult {
        data class Success(val newState: AppState) : OpResult()
        data class Failure(val message: String, val details: String) : OpResult()
    }

    /** Hard client-side gate: never even attempt a root command for a hidden-list package. */
    fun isHidden(packageName: String): Boolean = ProtectedPackages.isCriticalDefault(packageName) ||
        ProtectedPackages.isLikelyLauncher(packageName)

    suspend fun freeze(packageName: String): OpResult = withContext(Dispatchers.IO) {
        if (isHidden(packageName)) {
            return@withContext OpResult.Failure(context.getString(R.string.error_protected_freeze), "")
        }
        val result = executor.execute(Commands.disableUser(packageName))
        val actual = resolveState(packageName)
        if (result.success && actual == AppState.FROZEN) {
            AppFreezeWidgetProvider.notifyPackageStateChanged(context, packageName)
            OpResult.Success(actual)
        } else {
            OpResult.Failure(
                message = context.getString(R.string.error_unable_to_freeze),
                details = if (result.stderr.isNotBlank()) result.stderr else result.stdout
            )
        }
    }

    suspend fun unfreeze(packageName: String): OpResult = withContext(Dispatchers.IO) {
        val result = executor.execute(Commands.enable(packageName))
        val actual = resolveState(packageName)
        if (result.success && actual == AppState.ACTIVE) {
            AppFreezeWidgetProvider.notifyPackageStateChanged(context, packageName)
            OpResult.Success(actual)
        } else {
            OpResult.Failure(
                message = context.getString(R.string.error_unable_to_unfreeze),
                details = if (result.stderr.isNotBlank()) result.stderr else result.stdout
            )
        }
    }

    suspend fun forceStop(packageName: String): Boolean = withContext(Dispatchers.IO) {
        executor.execute(Commands.forceStop(packageName)).success
    }

    /**
     * Soft uninstall for the current user only (`pm uninstall --user 0`).
     * Never touches /system, /product, or any partition — fully restorable
     * by reinstalling. Gated behind the Advanced Settings toggle in the UI.
     */
    suspend fun uninstallForUser(packageName: String): OpResult = withContext(Dispatchers.IO) {
        if (isHidden(packageName)) {
            return@withContext OpResult.Failure(context.getString(R.string.error_protected_uninstall), "")
        }
        val result = executor.execute(Commands.uninstallForUser(packageName), timeoutMs = 30000)
        if (result.success) {
            OpResult.Success(AppState.UNKNOWN)
        } else {
            OpResult.Failure(
                message = context.getString(R.string.error_unable_to_uninstall),
                details = if (result.stderr.isNotBlank()) result.stderr else result.stdout
            )
        }
    }

    fun launchIntent(packageName: String) = pm.getLaunchIntentForPackage(packageName)

    fun canLaunch(packageName: String): Boolean = launchIntent(packageName) != null

    /** Clears one app's cache only — never its data, never the APK. */
    suspend fun clearCache(packageName: String): Boolean = withContext(Dispatchers.IO) {
        executor.execute(Commands.clearAppCache(packageName), timeoutMs = 20000).success
    }

    /**
     * Clears cache for every installed app in one root round trip, and
     * reports how many KB were actually freed (measured before/after, not
     * just "the shell command exited 0" — that used to be true even when
     * the underlying rm matched nothing or silently failed, since the
     * command intentionally swallows individual rm errors).
     */
    suspend fun clearAllCaches(): CacheClearResult = withContext(Dispatchers.IO) {
        val before = footprintKb()
        val ran = executor.execute(Commands.clearAllCaches(), timeoutMs = 90000).success
        val after = footprintKb()
        CacheClearResult(ranOk = ran, freedKb = (before - after).coerceAtLeast(0))
    }

    private suspend fun footprintKb(): Long {
        val result = executor.execute(Commands.cacheFootprintKb(), timeoutMs = 30000)
        return result.stdout.trim().toLongOrNull() ?: 0L
    }

    companion object {
        val SAMSUNG_OTA_PACKAGES = listOf(
            "com.sec.android.soagent",
            "com.wssyncmldm"
        )
    }

    private fun isPackageInstalled(packageName: String): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(packageName, 0)
        }
        true
    } catch (_: Throwable) {
        false
    }

    /**
     * Checks actual installed & enabled/disabled state for Samsung's OTA
     * update packages (`com.sec.android.soagent`, `com.wssyncmldm`) directly
     * via PackageManager so the toggle always reflects reality.
     */
    fun resolveOtaBlockStatus(): OtaBlockInfo {
        val installed = SAMSUNG_OTA_PACKAGES.filter { isPackageInstalled(it) }
        if (installed.isEmpty()) {
            return OtaBlockInfo(
                status = OtaBlockStatus.NOT_INSTALLED,
                installedPackages = emptyList(),
                disabledPackages = emptyList(),
                activePackages = emptyList()
            )
        }
        val disabled = installed.filter { resolveState(it) == AppState.FROZEN }
        val active = installed.filter { resolveState(it) == AppState.ACTIVE }
        val status = when {
            disabled.size == installed.size -> OtaBlockStatus.BLOCKED
            disabled.isEmpty() -> OtaBlockStatus.ACTIVE
            else -> OtaBlockStatus.PARTIAL
        }
        return OtaBlockInfo(
            status = status,
            installedPackages = installed,
            disabledPackages = disabled,
            activePackages = active
        )
    }

    /**
     * Enables or disables Samsung's OTA update packages via [PrivilegeExecutor]
     * (Root or official Shizuku). Re-queries real PackageManager state afterward.
     */
    suspend fun setOtaUpdateBlocked(block: Boolean): OtaBlockResult = withContext(Dispatchers.IO) {
        val before = resolveOtaBlockStatus()
        if (before.status == OtaBlockStatus.NOT_INSTALLED) {
            return@withContext OtaBlockResult.NotInstalled(before)
        }
        val backend = executor.checkAvailability()
        if (backend == ActiveBackend.NONE) {
            return@withContext OtaBlockResult.NoPrivilege(before)
        }

        val errors = mutableListOf<String>()
        for (pkg in before.installedPackages) {
            val cmd = if (block) Commands.disableUser(pkg, userId = 0) else Commands.enable(pkg, userId = 0)
            val result = executor.execute(cmd)
            if (!result.success) {
                val detail = result.stderr.ifBlank { result.stdout }.ifBlank { "exit=${result.exitCode}" }
                errors.add("$pkg: $detail")
            } else {
                AppFreezeWidgetProvider.notifyPackageStateChanged(context, pkg)
            }
        }

        val after = resolveOtaBlockStatus()
        val expected = if (block) OtaBlockStatus.BLOCKED else OtaBlockStatus.ACTIVE
        if (errors.isEmpty() && after.status == expected) {
            OtaBlockResult.Success(after)
        } else {
            OtaBlockResult.Failure(after, errors.joinToString("\n"))
        }
    }
}

data class CacheClearResult(val ranOk: Boolean, val freedKb: Long)

enum class OtaBlockStatus {
    BLOCKED,
    ACTIVE,
    PARTIAL,
    NOT_INSTALLED
}

data class OtaBlockInfo(
    val status: OtaBlockStatus = OtaBlockStatus.NOT_INSTALLED,
    val installedPackages: List<String> = emptyList(),
    val disabledPackages: List<String> = emptyList(),
    val activePackages: List<String> = emptyList()
)

sealed class OtaBlockResult {
    data class Success(val info: OtaBlockInfo) : OtaBlockResult()
    data class NoPrivilege(val info: OtaBlockInfo) : OtaBlockResult()
    data class NotInstalled(val info: OtaBlockInfo) : OtaBlockResult()
    data class Failure(val info: OtaBlockInfo, val details: String) : OtaBlockResult()
}
