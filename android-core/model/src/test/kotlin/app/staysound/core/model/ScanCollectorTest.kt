package app.staysound.core.model

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every case in scan-collect-golden.json was produced by running src/services/scanCollect.ts; Kotlin must match it. */
class ScanCollectorTest {
    private fun JSONObject.text(key: String) = if (has(key) && !isNull(key)) getString(key) else null
    private fun JSONObject.long(key: String) = if (has(key) && !isNull(key)) getLong(key) else null
    private fun JSONObject.int(key: String) = long(key)?.toInt()

    private fun entries(a: JSONArray?) = a?.let { list -> (0 until list.length()).map { list.getJSONObject(it).let { e -> ScanCollector.Entry(e.getString("name"), e.getString("uri")) } } }.orEmpty()
    private fun row(o: JSONObject) = ScanCollector.Row(
        id = o.getString("id"), uri = o.getString("uri"), title = o.getString("title"), artist = o.getString("artist"), album = o.getString("album"),
        durationMs = o.getLong("durationMs"), dateAddedMs = o.getLong("dateAddedMs"), artwork = o.text("artwork"), albumId = o.text("albumId"),
        relativePath = o.text("relativePath"), displayName = o.text("displayName"), size = o.long("size"), artworkEntries = entries(o.optJSONArray("artworkEntries")),
    )
    private fun sidecar(o: JSONObject) = ScanCollector.Sidecar(
        title = o.text("title"), artist = o.text("artist"), album = o.text("album"), artwork = o.text("artwork"), trackNumber = o.int("trackNumber"),
        year = o.int("year"), quality = o.text("quality"), codec = o.text("codec"), sampleRate = o.int("sampleRate"), bitDepth = o.int("bitDepth"),
        source = o.text("source"), tidalId = o.long("tidalId"), tidalAlbumId = o.long("tidalAlbumId"), isrc = o.text("isrc"),
    )
    private fun expected(o: JSONObject) = ScannedTrack(Track(
        id = o.getString("id"), uri = o.getString("uri"), title = o.getString("title"), artist = o.getString("artist"), album = o.getString("album"),
        duration = o.getLong("duration"), dateAdded = o.getLong("dateAdded"), artwork = o.text("artwork"), albumId = o.text("albumId"),
        trackNumber = o.int("trackNumber"), year = o.int("year"), format = o.text("format"), codec = o.text("codec"), sampleRate = o.int("sampleRate"),
        bitDepth = o.int("bitDepth"), quality = o.text("quality"), source = o.text("source"), tidalId = o.long("tidalId"), tidalAlbumId = o.long("tidalAlbumId"),
        isrc = o.text("isrc"), relativePath = o.text("relativePath"),
    ), o.text("_filename"))

    @Test fun kotlinMatchesTheTypeScriptOnEveryGoldenCase() {
        val golden = JSONObject(checkNotNull(javaClass.getResourceAsStream("/scan-collect-golden.json")).reader().readText())
        val now = golden.getLong("now"); val cases = golden.getJSONArray("cases")
        assertTrue(cases.length() >= 40)
        for (index in 0 until cases.length()) {
            val case = cases.getJSONObject(index); val name = case.getString("name"); val row = row(case.getJSONObject("row"))
            assertEquals(name, case.getBoolean("playable"), ScanCollector.isPlayable(row))
            val side = if (case.isNull("sidecar")) null else sidecar(case.getJSONObject("sidecar"))
            assertEquals(name, expected(case.getJSONObject("expected")), ScanCollector.collect(row, side, entries(case.getJSONArray("entries")), now))
        }
    }
}
