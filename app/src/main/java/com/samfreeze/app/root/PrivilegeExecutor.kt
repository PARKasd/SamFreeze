package com.samfreeze.app.root

import com.samfreeze.app.data.PreferencesRepository
import kotlinx.coroutines.flow.first
import java.io.File

/**
 * Unified command executor that routes SamFreeze operations through either
 * Root ([RootShell]) or Shizuku ([ShizukuShell]) according to the user's
 * selected [ExecutionMode] (Auto / Root / Shizuku).
 */
class PrivilegeExecutor(
    val rootShell: RootShell,
    val shizukuShell: ShizukuShell,
    private val preferencesRepository: PreferencesRepository
) {
    @Volatile
    private var cachedBackend: ActiveBackend = ActiveBackend.NONE

    fun currentBackend(): ActiveBackend = cachedBackend

    fun shizukuStatus(): ShizukuStatus = shizukuShell.getStatus()

    fun requestShizukuPermission(): Boolean = shizukuShell.requestPermission()

    suspend fun getMode(): ExecutionMode =
        ExecutionMode.fromPref(preferencesRepository.executionMode.first())

    /**
     * Checks availability according to the user's configured [ExecutionMode]:
     *  - AUTO: prefers Root if available, otherwise falls back to Shizuku.
     *  - ROOT: checks Root only.
     *  - SHIZUKU: checks Shizuku only.
     */
    suspend fun checkAvailability(): ActiveBackend {
        val mode = getMode()
        val resolved = when (mode) {
            ExecutionMode.ROOT -> {
                if (rootShell.checkRoot()) ActiveBackend.ROOT else ActiveBackend.NONE
            }
            ExecutionMode.SHIZUKU -> {
                if (shizukuShell.checkShizuku()) ActiveBackend.SHIZUKU else ActiveBackend.NONE
            }
            ExecutionMode.AUTO -> {
                if (rootShell.checkRoot()) {
                    ActiveBackend.ROOT
                } else if (shizukuShell.checkShizuku()) {
                    ActiveBackend.SHIZUKU
                } else {
                    ActiveBackend.NONE
                }
            }
        }
        cachedBackend = resolved
        return resolved
    }

    suspend fun execute(command: String, timeoutMs: Long = 15000): RootResult {
        val mode = getMode()
        val backend = when (mode) {
            ExecutionMode.ROOT -> ActiveBackend.ROOT
            ExecutionMode.SHIZUKU -> ActiveBackend.SHIZUKU
            ExecutionMode.AUTO -> {
                when (cachedBackend) {
                    ActiveBackend.ROOT -> ActiveBackend.ROOT
                    ActiveBackend.SHIZUKU -> {
                        if (shizukuShell.isReady()) ActiveBackend.SHIZUKU
                        else checkAvailability()
                    }
                    ActiveBackend.NONE -> checkAvailability()
                }
            }
        }

        return when (backend) {
            ActiveBackend.ROOT -> rootShell.execute(command, timeoutMs)
            ActiveBackend.SHIZUKU -> shizukuShell.execute(command, timeoutMs)
            ActiveBackend.NONE -> RootResult(
                success = false,
                exitCode = -1,
                stdout = "",
                stderr = "Neither Root nor Shizuku is available."
            )
        }
    }

    suspend fun installApk(apkFile: File, timeoutMs: Long = 120000): RootResult {
        val mode = getMode()
        val backend = when (mode) {
            ExecutionMode.ROOT -> ActiveBackend.ROOT
            ExecutionMode.SHIZUKU -> ActiveBackend.SHIZUKU
            ExecutionMode.AUTO -> {
                when (cachedBackend) {
                    ActiveBackend.ROOT -> ActiveBackend.ROOT
                    ActiveBackend.SHIZUKU -> {
                        if (shizukuShell.isReady()) ActiveBackend.SHIZUKU
                        else checkAvailability()
                    }
                    ActiveBackend.NONE -> checkAvailability()
                }
            }
        }

        return when (backend) {
            ActiveBackend.ROOT -> rootShell.installApk(apkFile, timeoutMs)
            ActiveBackend.SHIZUKU -> shizukuShell.installApk(apkFile, timeoutMs)
            ActiveBackend.NONE -> RootResult(
                success = false,
                exitCode = -1,
                stdout = "",
                stderr = "Neither Root nor Shizuku is available."
            )
        }
    }
}