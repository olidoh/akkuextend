package de.olidoh.akkuextend.charge

import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Führt Befehle mit Root-Rechten aus (über `su`, z. B. von Magisk oder KernelSU). */
object RootShell {
    data class Result(val exitCode: Int, val output: String)

    /** Gibt null zurück, wenn `su` fehlt, abgelehnt wurde oder nicht rechtzeitig antwortet. */
    fun run(script: String, timeoutSeconds: Long = 20): Result? = try {
        val p = ProcessBuilder("su").redirectErrorStream(true).start()
        val out = StringBuilder()
        val reader = thread(isDaemon = true) {
            runCatching { p.inputStream.bufferedReader().forEachLine { out.appendLine(it) } }
        }
        p.outputStream.bufferedWriter().use {
            it.write(script)
            it.write("\nexit\n")
        }
        if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            p.destroy()
            null
        } else {
            reader.join(1000)
            Result(p.exitValue(), synchronized(out) { out.toString() })
        }
    } catch (e: Exception) {
        null
    }

    fun hasRoot(): Boolean = run("id")?.output?.contains("uid=0") == true

    /** Setzt einen Text für die Shell in einfache Anführungszeichen. */
    fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
}
