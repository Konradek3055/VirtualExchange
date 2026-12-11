package pl.virtualexchange.local

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** Atomowy zapis snapshotu rynku offline. */
object OfflinePersistence {
    private const val FILE_NAME = "virtualexchange-offline-v1.json"
    const val SLOTS = 5

    /** Slot 1 to dotychczasowy plik (stare zapisy działają dalej), kolejne sloty – osobne pliki. */
    fun fileName(slot: Int) = if (slot <= 1) FILE_NAME else "virtualexchange-offline-v1-slot$slot.json"

    /** Czas ostatniego zapisu slotu (ms) albo null, gdy slot jest pusty. */
    fun savedAt(context: Context, slot: Int): Long? =
        File(context.filesDir, fileName(slot)).takeIf { it.exists() }?.lastModified()

    @Synchronized
    fun load(context: Context, slot: Int = 1): JSONObject? {
        val path = File(context.filesDir, fileName(slot))
        val backupPath = File(context.filesDir, "${fileName(slot)}.bak")
        if (!path.exists() && !backupPath.exists()) return null

        val file = AtomicFile(path)
        return try {
            file.openRead().bufferedReader(Charsets.UTF_8).use { reader ->
                val raw = reader.readText()
                require(raw.isNotBlank()) { "Zapis offline jest pusty" }
                JSONObject(raw)
            }
        } catch (error: Exception) {
            // Nie usuwaj pliku: może zawierać jedyną kopię portfeli i historii użytkownika.
            throw IllegalStateException("Zapis offline istnieje, ale nie można go odczytać. Plik nie został usunięty.", error)
        }
    }

    @Synchronized
    fun save(context: Context, snapshot: JSONObject, slot: Int = 1) {
        val file = AtomicFile(File(context.filesDir, fileName(slot)))
        var stream: java.io.FileOutputStream? = null

        try {
            val output = file.startWrite()
            stream = output
            output.write(snapshot.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Exception) {
            if (stream != null) file.failWrite(stream)
            throw error
        }
    }

    @Synchronized
    fun clear(context: Context, slot: Int = 1) {
        AtomicFile(File(context.filesDir, fileName(slot))).delete()
    }
}
