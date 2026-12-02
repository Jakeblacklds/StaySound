package expo.modules.libraryindexer

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import app.staysound.core.model.JsText
import app.staysound.core.model.ScanCollector
import org.json.JSONObject
import java.io.File

/**
 * What sits next to a scanned file: the folder listing and its "<name>.json" sidecar, each read once per scan.
 * The public downloads folder the user granted (SAF) wins over the file path, as in nativeLibraryIndexer.ts.
 * Unlike that code, sidecars are remembered per folder: two folders can hold a song of the same name.
 */
internal class ScanFolders(private val context: Context, safDirectoryUri: String?) {
    private class Folder(val entries: List<ScanCollector.Entry>) {
        val byName = entries.reversed().associateBy { JsText.lower(it.name) }
    }

    private val noFolder = Folder(emptyList())
    private val saf: Folder? = safDirectoryUri?.let { uri -> runCatching { listSaf(Uri.parse(uri)) }.getOrNull() }
    private val files = HashMap<String, Folder>()
    private val sidecars = HashMap<String, ScanCollector.Sidecar?>()

    private fun folder(relativePath: String?): Folder {
        saf?.let { return it }
        val path = relativePath?.replace('\\', '/')?.let(JsText::trim).orEmpty()
        if (!JsText.lower(path).contains("staysound")) return noFolder
        val directory = "/storage/emulated/0/${path.trim('/')}"
        return files.getOrPut(directory) {
            Folder(File(directory).list()?.map { ScanCollector.Entry(it, "file://$directory/$it") }.orEmpty())
        }
    }

    fun entries(relativePath: String?) = folder(relativePath).entries

    fun sidecar(relativePath: String?, displayName: String?): ScanCollector.Sidecar? {
        val base = ScanCollector.stripExtension(displayName.orEmpty())
        if (base.isEmpty()) return null
        val entry = folder(relativePath).byName[JsText.lower("$base.json")] ?: return null
        return sidecars.getOrPut(entry.uri) { runCatching { parseSidecar(read(entry.uri)) }.getOrNull() }
    }

    private fun read(uri: String): String {
        val parsed = Uri.parse(uri)
        if (parsed.scheme == "file") return File(checkNotNull(parsed.path)).readText()
        return checkNotNull(context.contentResolver.openInputStream(parsed)).bufferedReader().use { it.readText() }
    }

    private fun listSaf(tree: Uri): Folder {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val entries = mutableListOf<ScanCollector.Entry>()
        checkNotNull(context.contentResolver.query(children, projection, null, null, null)).use { cursor ->
            while (cursor.moveToNext()) {
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)).toString()
                entries += ScanCollector.Entry(cursor.getString(1).orEmpty(), uri)
            }
        }
        return Folder(entries)
    }

    private fun parseSidecar(json: String): ScanCollector.Sidecar {
        val o = JSONObject(json)
        fun text(key: String) = o.opt(key) as? String
        fun number(key: String) = o.opt(key) as? Number
        return ScanCollector.Sidecar(
            title = text("title"), artist = text("artist"), album = text("album"), artwork = text("artwork"),
            trackNumber = number("trackNumber")?.toInt(), year = number("year")?.toInt(),
            quality = text("quality"), codec = text("codec"),
            sampleRate = number("sampleRate")?.toInt(), bitDepth = number("bitDepth")?.toInt(),
            source = text("source"), tidalId = number("tidalId")?.toLong(), tidalAlbumId = number("tidalAlbumId")?.toLong(),
            isrc = text("isrc"),
        )
    }
}
