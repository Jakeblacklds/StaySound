package expo.modules.libraryview

import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class LibraryCatalogTest {
    private val json = """{
      "songs": [
        {"id":"2","title":"Zénit","subtitle":"Björk - Debut","duration":123000},
        {"id":"1","title":"Ángel","subtitle":"Zoé - Reptilectric","artwork":"file:///thumb.jpg","fallbackArtwork":"content://art/1","favorite":true},
        {"id":"1","title":"Duplicate"}
      ],
      "albums": [{"id":"1","title":"Reptilectric","subtitle":"Zoé"}],
      "artists": [{"id":"1","title":"Björk","count":12}],
      "playlists": [{"id":"p1","name":"Favoritas"}]
    }"""
    private fun catalog() = LibraryCatalog.parse(json, Locale.forLanguageTag("es-MX"))

    @Test fun searchIsAccentAndCaseInsensitiveAcrossMetadata() {
        val catalog = catalog()
        assertEquals(listOf("1"), catalog.search("songs", "  ZOE ").map { it.id })
        assertEquals(listOf("2"), catalog.search("songs", "bjork").map { it.id })
        assertEquals(listOf("1"), catalog.search("songs", "reptilectric").map { it.id })
        assertTrue(catalog.search("songs", "missing").isEmpty())
        assertEquals(2, catalog.search("songs", " ").size)
    }

    @Test fun idsAreScopedByTabAndDuplicateRowsAreRemoved() {
        val catalog = catalog()
        assertEquals(listOf("1", "2"), catalog.songs.map { it.id })
        assertEquals("albums", catalog.search("albums", "zoe").single().kind)
        assertEquals("artists", catalog.search("artists", "BJÖRK").single().kind)
        assertTrue(catalog.search("artists", "zoe").isEmpty())
    }

    @Test fun snapshotPreservesArtworkAndActionsMetadata() {
        val catalog = catalog()
        assertEquals("file:///thumb.jpg", catalog.songs.first().artwork)
        assertEquals("content://art/1", catalog.songs.first().fallbackArtwork)
        assertTrue(catalog.songs.first().favorite)
        assertEquals(123000L, catalog.songs.last().duration)
        assertEquals(12, catalog.artists.single().count)
        assertEquals("p1", catalog.playlists.single().id)
    }

    @Test fun emptyCatalogIsValidAndSearchDoesNotMutateSource() {
        assertTrue(LibraryCatalog.parse("{}", Locale.US).songs.isEmpty())
        val catalog = catalog()
        catalog.search("songs", "angel")
        assertEquals(2, catalog.songs.size)
    }

    @Test fun artworkUsesOriginalWithThumbnailAsFallback() {
        val full = catalog().songs.first()
        assertEquals("content://art/1", full.displayArtwork)
        assertEquals("file:///thumb.jpg", full.fallbackThumbnail)
        val thumbnailOnly = LibraryEntry("1", "songs", "Song", "Artist", "file:///thumb.jpg", "",
            0, false, 0, "song artist")
        assertEquals("file:///thumb.jpg", thumbnailOnly.displayArtwork)
        assertEquals("", thumbnailOnly.fallbackThumbnail)
        val originalOnly = LibraryEntry("1", "artists", "Artist", "", "https://portrait", "",
            0, false, 0, "artist")
        assertEquals("https://portrait", originalOnly.displayArtwork)
        assertEquals("", originalOnly.fallbackThumbnail)
    }

    private fun entry(id: Int, title: String, count: Int = 0) = LibraryEntry("$id", "songs", title, "", "", "", 0, false, count, title)

    @Test fun lettersAppearOnceAndOnlyInLongLists() {
        val few = (1..39).map { entry(it, "A$it") }
        assertTrue(LibraryCatalog.rows("songs", few, true).none { it.type == LibraryRow.LETTER })
        val many = (1..20).map { entry(it, "Árbol $it") } + (21..30).map { entry(it, "99 $it") } + (31..50).map { entry(it, "abeja $it") }
        val rows = LibraryCatalog.rows("songs", many, true)
        assertEquals(listOf("A", "#"), rows.filter { it.type == LibraryRow.LETTER }.map { it.letter })
        assertEquals(50, rows.count { it.type == LibraryRow.SONG })
        // A search shows its matches and nothing else.
        assertTrue(LibraryCatalog.rows("songs", many, false).all { it.type == LibraryRow.SONG })
    }

    @Test fun theCrateNeedsEnoughAlbumsAndNoSearch() {
        val albums = (1..4).map { entry(it, "B$it") }
        assertEquals(LibraryRow.CRATE, LibraryCatalog.rows("albums", albums, true).first().type)
        assertTrue(LibraryCatalog.rows("albums", albums.take(3), true).none { it.type == LibraryRow.CRATE })
        assertTrue(LibraryCatalog.rows("albums", albums, false).none { it.type == LibraryRow.CRATE })
    }

    @Test fun artistPairsAlwaysFillTheRowAndFavorWhoHasMoreAlbums() {
        val artists = listOf(1, 9, 3, 3, 3, 5, 2).mapIndexed { i, count -> entry(i, "C$i", count) }
        assertEquals(listOf(2, 4, 2, 2, 2, 4, 2), artists.indices.map { LibraryCatalog.artistSpan(artists, it) })
    }
}
