package com.v2ray.ang.service

import android.content.Context
import android.os.Build
import android.util.Log
import com.v2ray.ang.AppConfig.ANG_PACKAGE
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicInteger

/**
 * Sidecar process holder. Mod6: stop is bounded (destroy, wait up to
 * 700ms, destroyForcibly), starting a new process stops the previous
 * one first (no leaked sidecars holding ports), and unexpected exits
 * are reported for watchdog restart.
 */
class ProcessService {
    @Volatile
    private var process: Process? = null

    @Volatile
    var exitCode: Int? = null
        private set

    private val generation = AtomicInteger(0)
    @Volatile private var intentionalStop = false
    var onUnexpectedExit: ((Int) -> Unit)? = null

    private val logBuffer = ArrayDeque<String>()

    fun isAlive(): Boolean = process?.isAlive == true

    fun recentLog(): String = synchronized(logBuffer) { logBuffer.joinToString("\n") }

    fun runProcess(context: Context, cmd: MutableList<String>) {
        stopProcess()
        intentionalStop = false
        val gen = generation.incrementAndGet()
        Log.d(ANG_PACKAGE, cmd.toString())
        exitCode = null
        try {
            val proBuilder = ProcessBuilder(cmd)
            proBuilder.redirectErrorStream(true)
            val proc = proBuilder.directory(context.filesDir).start()
            process = proc
            Thread {
                try {
                    BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                        lines.forEach { line ->
                            Log.d(ANG_PACKAGE, "plugin: $line")
                            synchronized(logBuffer) {
                                logBuffer.addLast(line)
                                while (logBuffer.size > 200) logBuffer.removeFirst()
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.d(ANG_PACKAGE, "plugin log drain: $e")
                }
            }.apply { isDaemon = true }.start()
            Thread {
                val code = proc.waitFor()
                if (generation.get() == gen) {
                    exitCode = code
                    Log.d(ANG_PACKAGE, "runProcess exited code=$code intentional=$intentionalStop")
                    if (!intentionalStop) {
                        try {
                            onUnexpectedExit?.invoke(code)
                        } catch (e: Exception) {
                            Log.d(ANG_PACKAGE, e.toString())
                        }
                    }
                }
            }.apply { isDaemon = true }.start()
        } catch (e: Exception) {
            Log.d(ANG_PACKAGE, e.toString())
        }
    }

    fun stopProcess() {
        intentionalStop = true
        generation.incrementAndGet()
        val proc = process ?: return
        process = null
        try {
            Log.d(ANG_PACKAGE, "runProcess destroy")
            proc.destroy()
            val deadline = System.currentTimeMillis() + 700
            while (proc.isAlive && System.currentTimeMillis() < deadline) {
                Thread.sleep(10)
            }
            if (proc.isAlive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                proc.destroyForcibly()
            }
        } catch (e: Exception) {
            Log.d(ANG_PACKAGE, e.toString())
        }
    }
}
