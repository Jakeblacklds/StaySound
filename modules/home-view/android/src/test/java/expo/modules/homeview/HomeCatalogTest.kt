package expo.modules.homeview

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HomeCatalogTest {
    private fun song(id: String, added: Long = 0, downloaded: Long? = null) = JSONObject()
        .put("id", id).put("title", "Song $id").put("dateAdded", added)
        .apply { downloaded?.let { put("downloadedAt", it) } }

    private fun catalog(songs: List<JSONObject>, albums: List<JSONObject> = emptyList(), seed: Long = 42L) = HomeCatalog(
        JSONObject().put("songs", JSONArray(songs)).put("albums", JSONArray(albums)).toString(),
        seed,
    )

    @Test fun emptyLibraryKeepsHeroHistoryAndScanAction() {
        val rows = catalog(emptyList()).rows(listOf(HomeItem("stream", "Stream")), lightweight = false)
        assertEquals(listOf("hero", "recentlyPlayed", "empty"), rows.map { it.key })
        assertTrue(rows[0].items.isEmpty())
        assertEquals("stream", rows[1].items.single().id)
    }

    @Test fun rowsRespectSectionLimitsAndLightweightHeroCount() {
        val songs = (1..30).map { song("$it", added = it.toLong(), downloaded = if (it % 2 == 0) it.toLong() else null) }
        val albums = (1..12).map { JSONObject().put("id", "al$it").put("title", "Album $it").put("trackIds", JSONArray(listOf("$it"))) }
        val recent = (1..20).map { HomeItem("r$it", "Recent $it") }

        val standard = catalog(songs, albums).rows(recent, lightweight = false)
        assertEquals(listOf("hero", "picks", "recentlyPlayed", "recentDownloads", "recentlyAdded", "albumsSection"), standard.map { it.key })
        assertEquals(5, standard.first { it.key == "hero" }.items.size)
        assertEquals(10, standard.first { it.key == "picks" }.items.size)
        assertEquals(10, standard.first { it.key == "recentlyPlayed" }.items.size)
        assertEquals(12, standard.first { it.key == "recentDownloads" }.items.size)
        assertEquals(15, standard.first { it.key == "recentlyAdded" }.items.size)
        assertEquals(8, standard.first { it.key == "albumsSection" }.items.size)

        val light = catalog(songs, albums).rows(recent, lightweight = true)
        assertEquals(8, light.first { it.key == "hero" }.items.size)
    }

    @Test fun albumRecencyUsesLatestMemberTrack() {
        val older = JSONObject().put("id", "old").put("title", "Old").put("trackIds", JSONArray(listOf("a", "missing")))
        val newest = JSONObject().put("id", "new").put("title", "New").put("trackIds", JSONArray(listOf("b")))
        val empty = JSONObject().put("id", "empty").put("trackIds", JSONArray())
        val rows = catalog(listOf(song("a", 10), song("b", 100)), listOf(older, empty, newest)).rows(emptyList(), lightweight = false)
        assertEquals(listOf("new", "old", "empty"), rows.first { it.key == "albumsSection" }.items.map { it.id })
    }

    @Test fun duplicateIdsAreRemovedAndHistoryUsesCurrentMetadata() {
        val rows = catalog(listOf(song("a"), song("a"), song("b")))
            .rows(listOf(HomeItem("a", "Stale title"), HomeItem("remote", "Remote")), lightweight = false)
        assertEquals(2, rows.first { it.key == "recentlyAdded" }.items.size)
        assertEquals(listOf("Song a", "Remote"), rows.first { it.key == "recentlyPlayed" }.items.map { it.title })
    }

    @Test fun playlistsSortByUpdateTimeAndMalformedCatalogSurfacesFailure() {
        val json = """{"playlists":[{"id":"a","name":"A","updatedAt":1},{"id":"b","name":"B","updatedAt":2}]}"""
        assertEquals(listOf("b", "a"), HomeCatalog(json, 1L).playlists.map { it.id })
        assertTrue(runCatching { HomeCatalog("invalid json", 1L) }.isFailure)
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
