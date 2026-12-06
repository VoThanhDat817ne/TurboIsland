package com.turboisland

import androidx.annotation.Keep
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.system.exitProcess

@Keep
class ShizukuFileService : IModShellService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun execCommand(cmd: String): String {
        return try {
            val proc = ProcessBuilder("sh", "-c", cmd)
                .redirectErrorStream(true)
                .start()
            val out = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText() }.trim()
            val code = proc.waitFor()
            if (code == 0) "OK:$out" else "ERR($code):$out"
        } catch (e: Exception) {
            "ERR:${e.message}"
        }
    }
}
