package com.samfreeze.app.shizuku

import android.os.ParcelFileDescriptor
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.system.exitProcess

/**
 * Shizuku UserService running in the user-authorized Shizuku process
 * (ADB shell uid 2000 or root uid 0). Executes only SamFreeze's validated
 * commands built via [com.samfreeze.app.root.Commands], and streams APK
 * payloads directly into `pm install -r -S <size>` via Binder FD passing.
 */
class ShellUserService : IShellService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun exec(command: String?): Array<String> {
        if (command.isNullOrBlank()) {
            return arrayOf("-1", "", "Empty command")
        }
        return try {
            val process = ProcessBuilder("sh", "-c", command).start()
            val stdout = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
            val stderr = BufferedReader(InputStreamReader(process.errorStream)).use { it.readText() }
            val exitCode = process.waitFor()
            arrayOf(exitCode.toString(), stdout.trim(), stderr.trim())
        } catch (t: Throwable) {
            arrayOf("-1", "", t.message ?: t.javaClass.simpleName)
        }
    }

    override fun installApk(pfd: ParcelFileDescriptor?, sizeBytes: Long): Array<String> {
        if (pfd == null || sizeBytes <= 0L) {
            try { pfd?.close() } catch (_: Throwable) {}
            return arrayOf("-1", "", "Invalid APK file descriptor or size")
        }
        return try {
            val process = ProcessBuilder("pm", "install", "-r", "-S", sizeBytes.toString()).start()
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                process.outputStream.use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
            val stdout = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
            val stderr = BufferedReader(InputStreamReader(process.errorStream)).use { it.readText() }
            val exitCode = process.waitFor()
            arrayOf(exitCode.toString(), stdout.trim(), stderr.trim())
        } catch (t: Throwable) {
            try { pfd.close() } catch (_: Throwable) {}
            arrayOf("-1", "", t.message ?: t.javaClass.simpleName)
        }
    }
}
