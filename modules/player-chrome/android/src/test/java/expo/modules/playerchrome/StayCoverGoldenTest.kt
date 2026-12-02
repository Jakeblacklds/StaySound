package expo.modules.playerchrome

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Golden values from the JS reference in docs/previews/staysound-style.html
 * (FNV-1a + mulberry32). If these drift, Android covers stop matching the preview.
 */
class StayCoverGoldenTest {
    private data class Golden(val seed: String, val hash: Int, val palette: Int, val flip: Boolean, val layout: Int, val firstDraw: Float)

    private val goldens = listOf(
        Golden("Lady GagaPeso Pluma", 143172715, 4, false, 4, 0.457355f),
        Golden("Mezcla 1Tus mezclas", 1059246967, 3, true, 0, 0.240949f),
        Golden("Track 07Sin datos", -283759238, 2, false, 4, 0.203132f),
        Golden("Domingo lento", -175123848, 5, true, 0, 0.084839f),
        Golden("ñandú 🎵", -669863490, 3, true, 4, 0.723586f),
    )

    // Background of each palette when flipped (index 0) or not (index 3), per the reference.
    private val paletteBg = mapOf(
        2 to (0xFF2F4A3A.toInt() to 0xFF141A16.toInt()),
        3 to (0xFF6B2D5C.toInt() to 0xFF1E0F1B.toInt()),
        4 to (0xFFE9E4D8.toInt() to 0xFFB9B2A2.toInt()),
        5 to (0xFF3C5BD8.toInt() to 0xFF101A3D.toInt()),
    )

    @Test fun matchesTheJavascriptReference() {
        for (g in goldens) {
            assertEquals(g.seed, g.hash, StayCover.hash(g.seed))
            val spec = StayCover.spec(g.seed)
            assertEquals(g.seed, g.layout, spec.layout)
            val (flipped, plain) = paletteBg.getValue(g.palette)
            assertEquals(g.seed, if (g.flip) flipped else plain, spec.bg)
            assertEquals(g.seed, g.firstDraw, spec.r[0], 1e-5f)
        }
    }

    @Test fun sameNameSameCover() {
        val a = StayCover.spec("Mi playlist de domingo"); val b = StayCover.spec("Mi playlist de domingo")
        assertEquals(a.bg, b.bg); assertEquals(a.layout, b.layout); assertEquals(a.r.toList(), b.r.toList())
    }
}
