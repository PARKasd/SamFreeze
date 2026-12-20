package com.samfreeze.app.data

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.samfreeze.app.root.ActiveBackend
import com.samfreeze.app.root.Commands
import com.samfreeze.app.root.PrivilegeExecutor
import com.samfreeze.app.util.ProtectedPackages
import com.samfreeze.app.widget.ApkInstallWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Manages a user-selected local `.apk` file stored safely inside the app's
 * internal `filesDir/custom_apks/` directory and toggles its installation
 * state via [PrivilegeExecutor] (Root `su` or official Shizuku `pm install` /
 * `pm uninstall`).
 */
class CustomApkRepository(
    private val context: Context,
    private val executor: PrivilegeExecutor,
    private val preferencesRepository: PreferencesRepository
) {
    private val pm: PackageManager get() = context.packageManager
    private val storageDir: File get() = File(context.filesDir, "custom_apks").apply { mkdirs() }
    private val savedApkFile: File get() = File(storageDir, "selected.apk")

    fun isInstalled(packageName: String): Boolean = try {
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

    suspend fun loadCurrentState(): CustomApkState = withContext(Dispatchers.IO) {
        val meta = preferencesRepository.customApkMetadata.first() ?: return@withContext CustomApkState()
        val fileExists = File(meta.filePath).let { it.exists() && it.length() > 0L }
        CustomApkState(
            metadata = meta,
            isFileAvailable = fileExists,
            isInstalled = isInstalled(meta.packageName)
        )
    }

    /**
     * Copies the picked document URI to an internal temp file, parses APK
     * metadata via [PackageManager.getPackageArchiveInfo], promotes it to
     * `selected.apk`, and persists metadata so future toggles work even if
     * the original picker URI expires.
     */
    suspend fun importApk(uri: Uri): CustomApkImportResult = withContext(Dispatchers.IO) {
        val tempFile = File(storageDir, "import_temp.apk")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: return@withContext CustomApkImportResult.InvalidFile("Could not open selected file.")
            input.use { stream ->
                FileOutputStream(tempFile).use { out ->
                    stream.copyTo(out, bufferSize = 64 * 1024)
                }
            }
            if (tempFile.length() <= 0L) {
                tempFile.delete()
                return@withContext CustomApkImportResult.InvalidFile("Selected file is empty.")
            }

            val pkgInfo = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageArchiveInfo(tempFile.absolutePath, PackageManager.PackageInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageArchiveInfo(tempFile.absolutePath, 0)
                }
            } catch (_: Throwable) {
                null
            }

            val appInfo = pkgInfo?.applicationInfo
            if (pkgInfo == null || appInfo == null || pkgInfo.packageName.isNullOrBlank()) {
                tempFile.delete()
                return@withContext CustomApkImportResult.InvalidFile("Not a valid APK archive.")
            }

            appInfo.sourceDir = tempFile.absolutePath
            appInfo.publicSourceDir = tempFile.absolutePath

            val label = try {
                pm.getApplicationLabel(appInfo).toString().ifBlank { pkgInfo.packageName }
            } catch (_: Throwable) {
                pkgInfo.packageName
            }
            val versionName = pkgInfo.versionName ?: ""
            val sizeBytes = tempFile.length()

            if (savedApkFile.exists()) savedApkFile.delete()
            if (!tempFile.renameTo(savedApkFile)) {
                tempFile.copyTo(savedApkFile, overwrite = true)
                tempFile.delete()
            }

            val meta = CustomApkMetadata(
                filePath = savedApkFile.absolutePath,
                packageName = pkgInfo.packageName,
                label = label,
                versionName = versionName,
                sizeBytes = sizeBytes
            )
            preferencesRepository.saveCustomApkMetadata(meta)

            val state = CustomApkState(
                metadata = meta,
                isFileAvailable = true,
                isInstalled = isInstalled(meta.packageName)
            )
            ApkInstallWidgetProvider.refreshAll(context)
            CustomApkImportResult.Success(state)
        } catch (t: Throwable) {
            tempFile.delete()
            CustomApkImportResult.InvalidFile(t.message ?: t.javaClass.simpleName)
        }
    }

    suspend fun clearApk(): CustomApkState = withContext(Dispatchers.IO) {
        try { savedApkFile.delete() } catch (_: Throwable) {}
        preferencesRepository.clearCustomApkMetadata()
        ApkInstallWidgetProvider.refreshAll(context)
        CustomApkState()
    }

    /**
     * Installs (`shouldInstall = true`) or uninstalls (`shouldInstall = false`)
     * the saved APK via [PrivilegeExecutor] (`pm install -r -S <size>` or
     * `pm uninstall <packageName>`) and re-verifies real PackageManager state.
     */
    suspend fun setInstalled(shouldInstall: Boolean): CustomApkOpResult = withContext(Dispatchers.IO) {
        val current = loadCurrentState()
        val meta = current.metadata ?: return@withContext CustomApkOpResult.NoApkSelected

        val backend = executor.checkAvailability()
        if (backend == ActiveBackend.NONE) {
            return@withContext CustomApkOpResult.NoPrivilege(current)
        }

        if (shouldInstall) {
            val file = File(meta.filePath)
            if (!file.exists() || file.length() <= 0L) {
                return@withContext CustomApkOpResult.Failure(
                    current.copy(isFileAvailable = false),
                    "Saved APK file is missing."
                )
            }
            val result = executor.installApk(file)
            val nowInstalled = isInstalled(meta.packageName)
            val updated = current.copy(isFileAvailable = true, isInstalled = nowInstalled)
            ApkInstallWidgetProvider.refreshAll(context)
            if (result.success && nowInstalled) {
                CustomApkOpResult.Success(updated, installed = true)
            } else {
                val detail = result.stderr.ifBlank { result.stdout }.ifBlank { "exit=${result.exitCode}" }
                CustomApkOpResult.Failure(updated, detail)
            }
        } else {
            if (ProtectedPackages.isCriticalDefault(meta.packageName) ||
                ProtectedPackages.isLikelyLauncher(meta.packageName)
            ) {
                return@withContext CustomApkOpResult.ProtectedPackage(current)
            }
            val result = executor.execute(Commands.uninstall(meta.packageName), timeoutMs = 30000)
            val nowInstalled = isInstalled(meta.packageName)
            val updated = current.copy(isInstalled = nowInstalled)
            val ok = (result.success || result.stdout.contains("Success", ignoreCase = true)) && !nowInstalled
            ApkInstallWidgetProvider.refreshAll(context)
            if (ok) {
                CustomApkOpResult.Success(updated, installed = false)
            } else {
                val detail = result.stderr.ifBlank { result.stdout }.ifBlank { "exit=${result.exitCode}" }
                CustomApkOpResult.Failure(updated, detail)
            }
        }
    }
}

data class CustomApkState(
    val metadata: CustomApkMetadata? = null,
    val isFileAvailable: Boolean = false,
    val isInstalled: Boolean = false
)

sealed class CustomApkImportResult {
    data class Success(val state: CustomApkState) : CustomApkImportResult()
    data class InvalidFile(val details: String) : CustomApkImportResult()
}

sealed class CustomApkOpResult {
    data class Success(val state: CustomApkState, val installed: Boolean) : CustomApkOpResult()
    data class NoPrivilege(val state: CustomApkState) : CustomApkOpResult()
    data class ProtectedPackage(val state: CustomApkState) : CustomApkOpResult()
    data object NoApkSelected : CustomApkOpResult()
    data class Failure(val state: CustomApkState, val details: String) : CustomApkOpResult()
}
