package com.samfreeze.app.root

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import java.io.File
import android.util.Log
import com.samfreeze.app.shizuku.IShellService
import com.samfreeze.app.shizuku.ShellUserService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

private const val TAG = "SamFreeze"

/**
 * Legitimate Shizuku backend using official `dev.rikka.shizuku:api`
 * UserService binding. Works on non-rooted devices when the user has
 * started Shizuku (via Wireless Debugging / ADB) and granted permission
 * to SamFreeze.
 */
class ShizukuShell(private val context: Context) {

    companion object {
        const val REQUEST_CODE_SHIZUKU_PERMISSION = 1001
    }

    private val lock = Mutex()
    @Volatile
    private var shellService: IShellService? = null
    private var serviceConnection: ServiceConnection? = null

    fun isBinderAlive(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun getStatus(): ShizukuStatus {
        if (!isBinderAlive()) return ShizukuStatus.NOT_RUNNING
        return try {
            if (Shizuku.isPreV11()) {
                ShizukuStatus.NOT_RUNNING
            } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                ShizukuStatus.GRANTED
            } else {
                ShizukuStatus.PERMISSION_REQUIRED
            }
        } catch (_: Throwable) {
            ShizukuStatus.NOT_RUNNING
        }
    }

    fun isReady(): Boolean = getStatus() == ShizukuStatus.GRANTED

    fun requestPermission(): Boolean {
        if (!isBinderAlive()) return false
        return try {
            if (!Shizuku.isPreV11() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(REQUEST_CODE_SHIZUKU_PERMISSION)
                true
            } else {
                false
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Shizuku requestPermission failed: ${t.javaClass.simpleName}")
            false
        }
    }

    private fun userServiceArgs(): Shizuku.UserServiceArgs =
        Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShellUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_service")
            .debuggable(false)
            .version(2)

    private suspend fun getOrBindService(timeoutMs: Long = 5000): IShellService? {
        val current = shellService
        if (current != null && current.asBinder().isBinderAlive) {
            return current
        }
        if (!isReady()) return null

        val deferred = CompletableDeferred<IShellService?>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val iface = service?.let { IShellService.Stub.asInterface(it) }
                shellService = iface
                if (!deferred.isCompleted) deferred.complete(iface)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                shellService = null
                if (!deferred.isCompleted) deferred.complete(null)
            }
        }

        serviceConnection = conn
        return try {
            withContext(Dispatchers.Main) {
                Shizuku.bindUserService(userServiceArgs(), conn)
            }
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } catch (t: Throwable) {
            Log.w(TAG, "Shizuku bindUserService failed: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    suspend fun checkShizuku(timeoutMs: Long = 6000): Boolean {
        if (!isReady()) return false
        val res = execute("id", timeoutMs = timeoutMs)
        return res.success && (res.stdout.contains("uid=0") || res.stdout.contains("uid=2000"))
    }

    suspend fun execute(command: String, timeoutMs: Long = 15000): RootResult = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!isReady()) {
                return@withLock RootResult(
                    success = false,
                    exitCode = -1,
                    stdout = "",
                    stderr = "Shizuku is not running or permission is not granted."
                )
            }
            val service = getOrBindService() ?: return@withLock RootResult(
                success = false,
                exitCode = -1,
                stdout = "",
                stderr = "Could not bind Shizuku user service."
            )
            try {
                val result = withTimeoutOrNull(timeoutMs) {
                    service.exec(command)
                }
                if (result == null || result.size < 3) {
                    RootResult(
                        success = false,
                        exitCode = -1,
                        stdout = "",
                        stderr = "Shizuku command timed out."
                    )
                } else {
                    val exitCode = result[0].toIntOrNull() ?: -1
                    RootResult(
                        success = exitCode == 0,
                        exitCode = exitCode,
                        stdout = result[1],
                        stderr = result[2]
                    )
                }
            } catch (t: Throwable) {
                shellService = null
                Log.w(TAG, "Shizuku exec failed: ${t.javaClass.simpleName}: ${t.message}")
                RootResult(
                    success = false,
                    exitCode = -1,
                    stdout = "",
                    stderr = t.message ?: "Shizuku execution failed"
                )
            }
        }
    }


    suspend fun installApk(apkFile: File, timeoutMs: Long = 120000): RootResult = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!isReady()) {
                return@withLock RootResult(
                    success = false,
                    exitCode = -1,
                    stdout = "",
                    stderr = "Shizuku is not running or permission is not granted."
                )
            }
            if (!apkFile.exists() || !apkFile.canRead() || apkFile.length() <= 0L) {
                return@withLock RootResult(
                    success = false,
                    exitCode = -1,
                    stdout = "",
                    stderr = "APK file is missing or unreadable."
                )
            }
            val service = getOrBindService() ?: return@withLock RootResult(
                success = false,
                exitCode = -1,
                stdout = "",
                stderr = "Could not bind Shizuku user service."
            )
            var pfd: ParcelFileDescriptor? = null
            try {
                pfd = ParcelFileDescriptor.open(apkFile, ParcelFileDescriptor.MODE_READ_ONLY)
                val sizeBytes = apkFile.length()
                val result = withTimeoutOrNull(timeoutMs) {
                    service.installApk(pfd, sizeBytes)
                }
                if (result == null || result.size < 3) {
                    RootResult(
                        success = false,
                        exitCode = -1,
                        stdout = "",
                        stderr = "Shizuku APK install timed out."
                    )
                } else {
                    val exitCode = result[0].toIntOrNull() ?: -1
                    val stdout = result[1]
                    RootResult(
                        success = exitCode == 0 && stdout.contains("Success", ignoreCase = true),
                        exitCode = exitCode,
                        stdout = stdout,
                        stderr = result[2]
                    )
                }
            } catch (t: Throwable) {
                shellService = null
                Log.w(TAG, "Shizuku installApk failed: ${t.javaClass.simpleName}: ${t.message}")
                RootResult(
                    success = false,
                    exitCode = -1,
                    stdout = "",
                    stderr = t.message ?: "Shizuku APK install failed."
                )
            } finally {
                try { pfd?.close() } catch (_: Throwable) {}
            }
        }
    }

    fun unbind() {
        val conn = serviceConnection ?: return
        try {
            Shizuku.unbindUserService(userServiceArgs(), conn, true)
        } catch (_: Throwable) {
        }
        serviceConnection = null
        shellService = null
    }
}
