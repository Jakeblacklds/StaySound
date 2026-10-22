package expo.modules.playerchrome

import org.junit.Assert.*
import org.junit.Test

class FullPlayerMotionTest {
    @Test fun `artwork stays continuous and bounded throughout interrupted morphs`() {
        var previous=0f
        for(i in -10..110) {
            val p=FullPlayerMotion.artworkProgress(i/100f)
            assertTrue(p in 0f..1f)
            assertTrue(p>=previous)
            if(i>0 && i<=100) assertTrue(p-previous<.02f)
            previous=p
        }
        assertEquals(0f,FullPlayerMotion.artworkProgress(0f),0f)
        assertEquals(1f,FullPlayerMotion.artworkProgress(1f),0f)
    }
    @Test fun `compact screens preserve minimum cover and large screens respect width`() {
        assertEquals(218f,FullPlayerMotion.artworkSize(320f,568f,24f,24f),.01f)
        assertEquals(320f,FullPlayerMotion.artworkSize(400f,1000f,24f,24f),.01f)
        val cover=FullPlayerMotion.artworkSize(400f,840f,32f,24f)
        assertTrue(cover+FullPlayerMotion.artworkTop(32f)+414+32<=840)
    }
    @Test fun `unfolded screens put the disc and controls side by side`() {
        assertFalse(FullPlayerMotion.wide(411f,900f))   // cover screen
        assertFalse(FullPlayerMotion.wide(800f,1280f))  // portrait tablet keeps the phone stack
        assertTrue(FullPlayerMotion.wide(840f,900f))    // inner screen, portrait
        assertTrue(FullPlayerMotion.wide(900f,760f))    // inner screen, landscape
        for((w,h) in listOf(840f to 900f, 900f to 760f, 1280f to 800f)) {
            val l=FullPlayerMotion.wideLayout(w,h,32f,24f,270f)
            // Disc and controls stay in the left half, the words in the right half.
            assertTrue(l.artX>=34f && l.artX+l.art<=w/2f)
            assertTrue(l.controlsX>=34f && l.controlsX+l.controlsW<=w/2f)
            assertEquals(l.artY+l.art+28f,l.controlsY,.01f)
            assertTrue(l.controlsY+270f<=h-32f)
            assertTrue(l.stageX+28f>=w/2f && l.stageX+l.stageW<=w)
        }
    }
    @Test fun `small slow gestures cancel but directional flings complete`() {
        assertFalse(FullPlayerMotion.dismiss(80f,500f))
        assertFalse(FullPlayerMotion.expand(-70f,-400f))
        assertTrue(FullPlayerMotion.dismiss(20f,1300f))
        assertTrue(FullPlayerMotion.expand(-20f,-900f))
        assertFalse(FullPlayerMotion.dismiss(-220f,-1300f))
        assertFalse(FullPlayerMotion.expand(200f,1000f))
    }
    @Test fun `unfolded, rightward drags return the player to the strip`() {
        assertFalse(FullPlayerMotion.dismissToStrip(80f,500f))
        assertTrue(FullPlayerMotion.dismissToStrip(20f,1300f))
        assertTrue(FullPlayerMotion.dismissToStrip(160f,0f))
        assertFalse(FullPlayerMotion.dismissToStrip(-220f,-1300f))
    }
}
