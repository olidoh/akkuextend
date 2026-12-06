package de.olidoh.akkuextend.charge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Schaltet das Laden über Root und Kernel-Schalter. Alle Funktionen geben an, ob es geklappt hat. */
class ChargeController {

    suspend fun checkRoot(): Boolean = withContext(Dispatchers.IO) { RootShell.hasRoot() }

    /** Sucht alle bekannten Ladeschalter, die es auf diesem Gerät gibt. */
    suspend fun findNodes(): List<ChargeNode>? = withContext(Dispatchers.IO) {
        val script = ChargeNodes.all.joinToString("\n") { "[ -e ${RootShell.quote(it.path)} ] && echo FOUND:${it.id}" }
        val out = RootShell.run(script)?.output ?: return@withContext null
        val ids = out.lines().map { it.trim() }.filter { it.startsWith("FOUND:") }.map { it.removePrefix("FOUND:") }.toSet()
        ChargeNodes.all.filter { it.id in ids }
    }

    /** Laden erlauben (true) oder stoppen (false). Nur für Schalter vom Typ SWITCH. */
    suspend fun setCharging(node: ChargeNode, allowed: Boolean): Boolean =
        write(node.path, if (allowed) node.chargeOn else node.chargeOff)

    /** Für Schalter vom Typ LIMIT: Grenze und Wert zum Weiterladen setzen. */
    suspend fun applyLimit(node: ChargeNode, limit: Int, resume: Int): Boolean {
        val ok = write(node.path, limit.toString())
        node.startPath?.let { write(it, resume.toString()) }
        return ok
    }

    /** Alles so hinterlassen, wie das Gerät normalerweise lädt. */
    suspend fun restore(node: ChargeNode): Boolean = when (node.kind) {
        ChargeNode.Kind.SWITCH -> setCharging(node, true)
        ChargeNode.Kind.LIMIT -> {
            node.startPath?.let { write(it, node.startDefault) }
            write(node.path, node.chargeOn)
        }
    }

    suspend fun read(path: String): String? = withContext(Dispatchers.IO) {
        RootShell.run("cat ${RootShell.quote(path)}")?.output?.trim()
    }

    private suspend fun write(path: String, value: String): Boolean = withContext(Dispatchers.IO) {
        val p = RootShell.quote(path)
        val r = RootShell.run("chmod u+w $p 2>/dev/null; echo ${RootShell.quote(value)} > $p && echo OK")
        r?.output?.contains("OK") == true
    }
}
