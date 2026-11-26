package expo.modules.homeview

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HomeCatalogTest {
    private fun song(id: String, added: Long = 0, downloaded: Long? = null) = JSONObject()
        .put("id", id).put("title", "Song $id").put("dateAdded", added)
        .apply { downloaded?.let { put("downloadedAt", it) } }
    private fun catalog(songs: List<JSONObject>, albums: List<JSONObject> = emptyList()) = HomeCatalog(
        JSONObject().put("songs", JSONArray(songs)).put("albums", JSONArray(albums)).toString())
    /** Every song lands on one fixed day unless it is newer than 1000. */
    private val days: (Long) -> String = { if (it >= 1000) "Hoy" else "Antes" }

    @Test fun emptyLibraryKeepsTopHistoryAndScanAction() {
        val rows = catalog(emptyList()).rows(listOf(HomeItem("stream", "Stream")), days)
        assertEquals(listOf("top", "recentlyPlayed", "empty"), rows.map { it.key })
        assertEquals("stream", rows[1].items.single().id)
    }
    @Test fun addedSongsAreGroupedByDayNewestFirstAndCapped() {
        val songs = (1..30).map { song("$it", if (it > 27) 1000L + it else it.toLong()) }
        val rows = catalog(songs).rows((1..20).map { HomeItem("r$it", "Recent") }, days)
        assertEquals(10, rows.first { it.key == "recentlyPlayed" }.items.size)
        val added = rows.dropWhile { it.key != "section:recentlyAdded" }.drop(1).takeWhile { !it.key.startsWith("section:") && it.key != "empty" }
        assertEquals(listOf("day:Hoy", "track:30", "track:29", "track:28", "day:Antes", "track:27", "track:26", "track:25", "track:24", "track:23"),
            added.map { it.key })
        assertEquals("Hoy", added.first().text)
    }
    @Test fun countsCoverTheWholeLibrary() {
        val songs = listOf(song("a").put("artist", "Rosalía"), song("b").put("artist", "rosalía "), song("c").put("artist", "Karol G"), song("d"))
        val albums = (1..9).map { JSONObject().put("id", "al$it").put("trackIds", JSONArray()) }
        val counts = catalog(songs, albums).counts
        assertEquals(HomeCounts(songs = 4, playlists = 0, albums = 9, artists = 2), counts)
    }
    @Test fun albumRecencyUsesLatestMemberAndPairsTwoPerRow() {
        val older = JSONObject().put("id", "old").put("title", "Old").put("trackIds", JSONArray(listOf("a", "missing")))
        val newest = JSONObject().put("id", "new").put("title", "New").put("trackIds", JSONArray(listOf("b")))
        val empty = JSONObject().put("id", "empty").put("trackIds", JSONArray())
        val rows = catalog(listOf(song("a", 10), song("b", 100)), listOf(older, empty, newest)).rows(emptyList(), days)
        val pairs = rows.filter { it.key.startsWith("albums:") }
        assertEquals(listOf(listOf("new", "old"), listOf("empty")), pairs.map { row -> row.items.map { it.id } })
    }
    @Test fun duplicateIdsAreRemovedAndHistoryUsesCurrentMetadata() {
        val rows = catalog(listOf(song("a"), song("a"), song("b")))
            .rows(listOf(HomeItem("a", "Stale title"), HomeItem("remote", "Remote")), days)
        assertEquals(2, rows.count { it.key.startsWith("track:") })
        assertEquals(listOf("Song a", "Remote"), rows.first { it.key == "recentlyPlayed" }.items.map { it.title })
    }
    @Test fun playlistsSortByUpdateTimeAndMalformedCatalogSurfacesFailure() {
        val json = """{"playlists":[{"id":"a","name":"A","updatedAt":1},{"id":"b","name":"B","updatedAt":2}]}"""
        assertEquals(listOf("b", "a"), HomeCatalog(json).playlists.map { it.id })
        assertTrue(runCatching { HomeCatalog("invalid json") }.isFailure)
    }
    @Test fun qualityBadgeAndDuration() {
        assertEquals("24-BIT", HomeItem("1", "S", codec = "flac", bitDepth = 24).qualityBadge)
        assertEquals("FLAC", HomeItem("1", "S", codec = "flac", bitDepth = 16).qualityBadge)
        assertEquals("", HomeItem("1", "S").qualityBadge)
        assertEquals("4:18", HomeItem("1", "S", duration = 258_000).durationLabel)
        assertEquals("", HomeItem("1", "S").durationLabel)
    }
    @Test fun nowPlayingParsesAndClampsProgress() {
        val parsed = HomeNowPlaying.parse("""{"id":"x","title":"T","artist":"A","playing":true,"loaded":true,"progress":1.7}""")!!
        assertEquals("x", parsed.item.id); assertTrue(parsed.playing); assertEquals(1f, parsed.progress)
        assertNull(HomeNowPlaying.parse(""))
    }
    @Test fun artworkUsesFullResolutionWithThumbnailAsFallback() {
        val full = HomeItem("1", "Song", artwork = "content://full", thumbnail = "file:///thumb.jpg")
        assertEquals("content://full", full.displayArtwork)
        assertEquals("file:///thumb.jpg", full.fallbackThumbnail)
        val thumbnailOnly = HomeItem("1", "Song", thumbnail = "file:///thumb.jpg")
        assertEquals("file:///thumb.jpg", thumbnailOnly.displayArtwork)
        assertEquals("", thumbnailOnly.fallbackThumbnail)
        val duplicate = HomeItem("1", "Song", artwork = "https://cover", thumbnail = "https://cover")
        assertEquals("https://cover", duplicate.displayArtwork)
        assertEquals("", duplicate.fallbackThumbnail)
    }
}
