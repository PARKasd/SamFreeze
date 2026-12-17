package com.samfreeze.app.shizuku

import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.system.exitProcess

/**
 * Shizuku UserService running in the user-authorized Shizuku process
 * (ADB shell uid 2000 or root uid 0). Executes only SamFreeze's validated
 * commands built via [com.samfreeze.app.root.Commands].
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
}
