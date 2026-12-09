package de.olidoh.akkuextend.sync

import java.io.IOException

/** Inhalt der Sync-Datei und ihr Stand ([tag], ändert sich bei jeder Änderung). */
class RemoteData(val bytes: ByteArray, val tag: String?)

/** Die Datei wurde seit dem Lesen von einem anderen Gerät geändert. */
class CloudConflictException : IOException("Die Datei wurde gerade geändert")

/** Fehler eines Cloud-Speichers mit verständlicher Meldung. */
class CloudException(val code: Int, message: String) : IOException(message)

class NotSignedInException(provider: String) : IOException("Nicht bei $provider angemeldet")

/**
 * Eine einzelne Datei `steckdosen.json` im App-Ordner `Apps/AkkuExtend` eines Cloud-Speichers
 * (bei Dropbox im App-Ordner der App). Alle Geräte lesen und schreiben dieselbe Datei.
 */
interface CloudStore {
    /** Inhalt und Stand, oder null, wenn es die Datei noch nicht gibt. */
    suspend fun read(): RemoteData?

    /**
     * Schreibt die Datei, aber nur wenn sie noch den Stand [expectedTag] hat (null = darf noch nicht existieren).
     * Sonst [CloudConflictException].
     */
    suspend fun write(bytes: ByteArray, expectedTag: String?)

    companion object {
        const val FILE_NAME = "steckdosen.json"
        const val FOLDER = "AkkuExtend"
    }
}
