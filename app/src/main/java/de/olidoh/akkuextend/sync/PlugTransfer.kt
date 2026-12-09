package de.olidoh.akkuextend.sync

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import de.olidoh.akkuextend.Settings
import de.olidoh.akkuextend.plug.PlugConfig
import java.io.File

/**
 * Export und Import der Steckdosen als Datei `akkuextend-steckdosen.json` (gleiches Format wie beim Abgleich).
 * Exportiert wird über das Android-Teilen-Menü; importiert über „Importieren“ oder indem man die Datei
 * an AkkuExtend teilt bzw. damit öffnet.
 */
object PlugTransfer {
    const val FILE_NAME = "akkuextend-steckdosen.json"

    /** Teilen-Menü mit der Exportdatei. */
    fun shareIntent(context: Context, plugs: List<PlugConfig>): Intent {
        val dir = File(context.cacheDir, "export").apply { mkdirs() }
        val file = File(dir, FILE_NAME)
        file.writeBytes(PlugSet(plugs, emptyMap()).toJson())
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/json")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "AkkuExtend: ${plugs.size} Steckdose(n)")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(FILE_NAME, uri)
        return Intent.createChooser(send, "Steckdosen teilen")
    }

    /** Liest eine Exportdatei und übernimmt die Steckdosen. Liefert eine Meldung für den Nutzer. */
    fun import(context: Context, uri: Uri, settings: Settings): String = runCatching {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: return "Die Datei ließ sich nicht öffnen."
        if (bytes.size > 1_000_000) return "Die Datei ist zu groß für eine Steckdosenliste."
        val plugs = PlugSet.parse(bytes).plugs.filter { it.type != null }
        if (plugs.isEmpty()) return "In der Datei sind keine Steckdosen."
        val (added, updated) = settings.importPlugs(plugs)
        listOfNotNull(
            "$added Steckdose(n) hinzugefügt".takeIf { added > 0 },
            "$updated aktualisiert".takeIf { updated > 0 },
        ).joinToString(", ").ifEmpty { "Nichts geändert" } + "."
    }.getOrElse { "Keine gültige AkkuExtend-Datei (${it.message ?: it.javaClass.simpleName})." }
}
