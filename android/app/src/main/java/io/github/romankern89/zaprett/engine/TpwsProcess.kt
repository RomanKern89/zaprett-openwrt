package io.github.romankern89.zaprett.engine

import android.content.Context
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

/** A running tpws process (zapret engine in SOCKS mode) with its output kept for diagnostics. */
class TpwsProcess private constructor(private val process: Process, val config: TpwsConfig, private val log: EngineLog) : Closeable {

    val isAlive: Boolean get() = process.isAlive

    fun exitCode(): Int? = if (process.isAlive) null else process.exitValue()

    /** Blocks until the process exits; returns its exit code. */
    fun waitFor(): Int = process.waitFor()

    override fun close() {
        if (!process.isAlive) return
        process.destroy()
        if (!process.waitFor(2, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            process.waitFor(2, TimeUnit.SECONDS)
        }
        log.add("tpws stopped")
    }

    companion object {
        fun binary(context: Context): File = File(context.applicationInfo.nativeLibraryDir, "libtpws.so")

        fun freePort(): Int = ServerSocket(0, 1, UdpRelay.LOOPBACK_V4).use { it.localPort }

        /** Checks the arguments with `tpws --dry-run`; returns null when they are valid, else tpws's message. */
        fun dryRun(context: Context, args: List<String>): String? {
            val p = ProcessBuilder(listOf(binary(context).absolutePath, "--dry-run") + args).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            if (!p.waitFor(10, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                return "tpws --dry-run timed out"
            }
            return if (p.exitValue() == 0) null else out.trim().ifEmpty { "tpws exit ${p.exitValue()}" }
        }

        /**
         * Starts tpws and waits until it accepts connections on the SOCKS port.
         * Throws [IOException] with tpws's own output if it exits or does not start listening in time.
         */
        fun start(context: Context, config: TpwsConfig, log: EngineLog, timeoutMs: Long = 4000): TpwsProcess {
            val bin = binary(context)
            if (!bin.canExecute()) throw IOException("engine binary is missing or not executable: $bin")
            val cmd = listOf(bin.absolutePath) + config.toArgs()
            log.add("start: tpws " + config.toArgs().joinToString(" "))
            val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val tp = TpwsProcess(p, config, log)
            Thread({
                runCatching {
                    p.inputStream.bufferedReader().forEachLine { log.add(it) }
                }
            }, "tpws-log").apply { isDaemon = true }.start()
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                if (!p.isAlive) {
                    Thread.sleep(100) // let the log reader catch the last lines
                    throw IOException("tpws exited with code ${p.exitValue()}: " + log.tail(5).joinToString(" | "))
                }
                val ok = runCatching {
                    Socket().use { it.connect(InetSocketAddress("127.0.0.1", config.socksPort), 200) }
                }.isSuccess
                if (ok) return tp
                Thread.sleep(100)
            }
            tp.close()
            throw IOException("tpws did not start listening on 127.0.0.1:${config.socksPort}")
        }
    }
}

/** Bounded in-memory log of the engine (tpws output and service events), shown on the diagnostics screen. */
class EngineLog(private val capacity: Int = 400) {
    private val lines = ArrayDeque<String>()

    @Synchronized
    fun add(line: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())
        lines.addLast("$t $line")
        while (lines.size > capacity) lines.removeFirst()
    }

    @Synchronized
    fun tail(n: Int): List<String> = lines.toList().takeLast(n)

    @Synchronized
    fun all(): List<String> = lines.toList()

    @Synchronized
    fun clear() = lines.clear()
}
