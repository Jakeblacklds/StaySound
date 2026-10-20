package expo.modules.playlistview

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlaylistAddModelTest {
    private val detail = Selection("detail", "p")
    private fun song(id: String, artist: String = "Artist", date: Long = 0, tidalId: String = "", remote: Boolean = false) = JSONObject()
        .put("id", id).put("title", "Title $id").put("artist", artist).put("album", "Album").put("tidalId", tidalId)
        .put("dateAdded", date).put("duration", 61000).put("remote", remote).put("playable", true)
    private fun entry(id: String, song: JSONObject = song(id)) = JSONObject().put("memberId", id).put("song", song)
    private fun catalog(entries: List<JSONObject>, library: List<JSONObject>, readonly: Boolean = false) = PlaylistCatalog(JSONObject()
        .put("playlists", JSONArray(listOf(JSONObject().put("id", "p").put("name", "P").put("readonly", readonly).put("entries", JSONArray(entries)))))
        .put("library", JSONArray(library)).toString())
    private fun remote(id: String) = CatalogSong(id, "Remote $id", "Someone", "Album", "", 200000)
    private fun rows(c: PlaylistCatalog, query: String = "", filter: String = "all", results: List<CatalogSong> = emptyList(),
        searching: Boolean = false, error: String = "", offer: List<CatalogSong> = emptyList(), offering: Boolean = false) =
        AddSheet.rows(c, "p", query, filter, results, searching, error, offer, offering)

    @Test fun suggestionsShareAnArtistWithThePlaylistAndSkipItsSongs() {
        val c = catalog(listOf(entry("a", song("a", "  Rosalía "))), listOf(
            song("a", "Rosalía", 9), song("b", "rosalía", 5), song("c", "Rosalía", 7), song("d", "Other", 8)))
        assertEquals(listOf("c", "b"), c.suggestions("p").map { it.id })
        assertEquals(listOf("c"), c.suggestions("p", 1).map { it.id })
        assertTrue(c.suggestions("missing").isEmpty())
    }
    @Test fun openingViewOffersSuggestionsThenTheRestOfTheLibraryThenTheCatalogue() {
        val c = catalog(listOf(entry("a", song("a", "X"))), listOf(song("a", "X", 9), song("b", "X", 5), song("c", "Y", 7)))
        val all = rows(c, offer = listOf(remote("1")))
        assertEquals(listOf("h:offer", "lib:b", "h:catalog", "cat:1", "h:library", "lib:a", "lib:c"), all.map { it.key })
        // The opening view previews the catalogue; its own tab lists everything.
        val many = (1..8).map { remote("$it") }
        assertEquals(5, rows(c, offer = many).count { it.remote != null })
        assertEquals("catalog", rows(c, offer = many).first { it.key == "h:catalog" }.action)
        assertEquals(8, rows(c, filter = "catalog", offer = many).count { it.remote != null })
        assertEquals(listOf("h:library", "lib:a", "lib:c", "lib:b"), rows(c, filter = "library").map { it.key })
        assertEquals(listOf("h:catalog", "cat:1"), rows(c, filter = "catalog", offer = listOf(remote("1"))).map { it.key })
    }
    @Test fun suggestionsLoadBehindSkeletonsAndAnEmptyCatalogueTabExplainsItself() {
        val c = catalog(emptyList(), emptyList())
        assertEquals(listOf(AddRow.HEADING, AddRow.SKELETON, AddRow.SKELETON, AddRow.SKELETON, AddRow.SKELETON),
            rows(c, filter = "catalog", offering = true).map { it.kind })
        assertEquals(listOf("welcome"), rows(c, filter = "catalog").map { it.key })
        assertEquals(listOf("welcome"), rows(c).map { it.key })
        assertEquals("catalog", rows(c, filter = "library").single().action)
    }
    @Test fun searchPreviewsTheLibraryAndListsTheCatalogueBelow() {
        val library = (1..7).map { song("l$it", date = it.toLong()) }
        val c = catalog(emptyList(), library)
        val found = rows(c, "title", results = listOf(remote("1"), remote("2")))
        assertEquals(listOf("h:library", "lib:l7", "lib:l6", "lib:l5", "lib:l4", "lib:l3", "h:catalog", "cat:1", "cat:2"), found.map { it.key })
        assertEquals("library", found.first().action)
        assertEquals(8, rows(c, "title", "library").size)
        assertEquals(listOf("h:catalog", "cat:1", "cat:2"), rows(c, "title", "catalog", listOf(remote("1"), remote("2"))).map { it.key })
    }
    @Test fun aCatalogueHitTheListenerOwnsIsOfferedAsTheirFile() {
        val c = catalog(emptyList(), listOf(song("tidal_5", tidalId = "5"), song("zz")))
        // Not matched by the library filter: shown once, in the catalogue section, as the local song.
        assertEquals(listOf("h:catalog", "lib:tidal_5", "cat:6"), rows(c, "remote", results = listOf(remote("5"), remote("6"))).map { it.key })
        // Already listed above: the catalogue section does not repeat it, and loses its heading if empty.
        assertEquals(listOf("h:library", "lib:tidal_5"), rows(c, "Title tidal", results = listOf(remote("5"))).map { it.key })
    }
    @Test fun loadingErrorAndEmptySearchesAreDistinct() {
        val c = catalog(emptyList(), listOf(song("a")))
        assertEquals(listOf(AddRow.HEADING) + List(6) { AddRow.SKELETON }, rows(c, "zzz", searching = true).map { it.kind })
        assertEquals(3, rows(c, "title", searching = true).count { it.kind == AddRow.SKELETON })
        assertEquals("retry", rows(c, "zzz", error = "offline").single().action)
        assertEquals("none", rows(c, "zzz").single().key)
        assertEquals("catalog", rows(c, "zzz", "library").single().action)
        // Previous results stay while the next request is in flight.
        assertEquals(listOf("h:catalog", "cat:1"), rows(c, "zzz", results = listOf(remote("1")), searching = true).map { it.key })
    }
    @Test fun membershipCoversLocalCloudAndResolvedCatalogueSongs() {
        val c = catalog(listOf(entry("tidal_7", song("tidal_7", tidalId = "7", remote = true)), entry("spotify_1", song("local", tidalId = "9"))),
            listOf(song("local", tidalId = "9"), song("free")))
        assertTrue(c.contains("p", remote("7"))); assertTrue(c.contains("p", remote("9"))); assertFalse(c.contains("p", remote("8")))
        assertTrue(c.contains("p", c.library.first { it.id == "local" })); assertFalse(c.contains("p", c.library.first { it.id == "free" }))
        assertEquals("local", c.owned(remote("9"))?.id); assertNull(c.owned(remote("7")))
    }
    @Test fun searchIdentityRejectsStaleAndRepeatedAnswers() {
        val s = AddSearch()
        s.edit(" a "); assertTrue(s.dispatch()); assertFalse(s.dispatch())
        val first = Discover(s.revision, "a", "ready")
        s.edit("ab"); s.edit("a")
        assertFalse(s.accepts(first)); assertTrue(s.accepts(Discover(s.revision, "a", "ready")))
        s.edit(""); assertFalse(s.accepts(Discover(s.revision, "", "ready")))
        s.retry(); assertTrue(s.dispatch())
    }
    @Test fun catalogueCommandsNeedAWritablePlaylistAndDownloadsNeedSomethingRemote() {
        val open = catalog(listOf(entry("a"), entry("r", song("r", remote = true))), listOf(song("a")))
        assertEquals("77", open.action(detail, "toggleRemote", "77")?.id)
        assertNull(open.action(detail, "toggleRemote", " "))
        assertEquals("3", open.action(detail, "catalogSearch", name = " daft punk ", requestId = "3")?.requestId)
        assertEquals("daft punk", open.action(detail, "catalogSearch", name = " daft punk ")?.name)
        assertNotNull(open.action(detail, "discover")); assertNotNull(open.action(detail, "downloadAll")); assertNotNull(open.action(detail, "cancelAll"))
        val locked = catalog(listOf(entry("r", song("r", remote = true))), emptyList(), readonly = true)
        for (action in listOf("toggleRemote", "catalogSearch", "discover")) assertNull(action, locked.action(detail, action, "77"))
        assertNotNull(locked.action(detail, "downloadAll")) // imported playlists download too
        assertNull(catalog(listOf(entry("a")), listOf(song("a"))).action(detail, "downloadAll"))
    }
    @Test fun discoverAndTransfersParseDefensively() {
        val d = Discover.parse("""{"search":{"requestId":4,"query":"x","status":"ready","tracks":[{"id":"1","title":"T","artist":"A","duration":61000},{"id":"1"},{"title":"no id"}]},"suggestions":{"loading":true}}""")
        assertEquals(4, d.requestId); assertEquals(listOf("1"), d.results.map { it.id }); assertTrue(d.suggesting)
        assertEquals("A · 1:01", d.results.single().subtitle); assertEquals("tidal_1", d.results.single().memberId)
        assertEquals(Discover(), Discover.parse("{}"))
        val t = Transfers("""{"items":{"m":{"status":"downloading","progress":140},"q":{"status":"queued"}},"batch":{"active":true,"done":1,"total":4,"fraction":0.3}}""")
        assertEquals(Transfer("downloading", 100), t["m"]); assertEquals("queued", t["q"].status); assertEquals(Transfer(), t["absent"])
        assertEquals(Batch(true, 1, 4, .3f), t.batch); assertEquals(Batch(), Transfers("not json").batch)
    }
    @Test fun springStartsAndEndsAtRestAndOvershootsOnlyWhenLoose() {
        assertEquals(0f, Motion.spring(0f), 0f); assertEquals(1f, Motion.spring(1f), 0f)
        val loose = (1..99).maxOf { Motion.spring(it / 100f, .5f) }
        val tight = (1..99).maxOf { Motion.spring(it / 100f, .9f) }
        assertTrue("loose $loose", loose in 1.1f..1.25f); assertTrue("tight $tight", tight < 1.01f)
        assertTrue(kotlin.math.abs(Motion.spring(.99f, .5f) - 1f) < .01f) // no jump into the final frame
    }
    @Test fun throwArcStartsAtTheRowEndsAtTheTrayAndRisesBetween() {
        assertEquals(10f, Motion.arc(0f, 10f, 90f, 40f), 0f); assertEquals(90f, Motion.arc(1f, 10f, 90f, 40f), 1e-4f)
        assertEquals(50f, Motion.arc(.5f, 10f, 90f), 1e-4f)
        assertTrue(Motion.arc(.3f, 100f, 400f, 120f) < 100f) // above the row before it falls
        assertEquals(.5f, Motion.ramp(.5f, .25f, .75f), 1e-6f); assertEquals(1f, Motion.ramp(2f, 0f, 1f), 0f)
    }
}
