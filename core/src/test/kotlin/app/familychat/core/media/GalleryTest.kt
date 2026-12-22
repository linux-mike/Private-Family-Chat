package app.familychat.core.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Leafing through the photos and videos of a chat. */
class GalleryTest {
    @Test fun `the viewer stays on the picture it shows when others come or go`() {
        assertEquals(2, pageAfterChange(listOf("a", "new", "b", "c"), shownKey = "b", shownIndex = 1), "one arrived before it")
        assertEquals(0, pageAfterChange(listOf("b", "c"), shownKey = "b", shownIndex = 1), "the one before it was deleted")
    }

    @Test fun `when the picture shown is deleted, its neighbour takes its place`() {
        assertEquals(1, pageAfterChange(listOf("a", "c"), shownKey = "b", shownIndex = 1))
        assertEquals(1, pageAfterChange(listOf("a", "b"), shownKey = "c", shownIndex = 2), "it was the last: the one before it")
        assertEquals(0, pageAfterChange(emptyList(), shownKey = "a", shownIndex = 0))
    }

    @Test fun `one finger on a picture at its normal size leafs on, zoomed in or with two fingers it moves the picture`() {
        assertFalse(pictureTakesTouch(scale = 1f, fingers = 1))
        assertTrue(pictureTakesTouch(scale = 1f, fingers = 2))
        assertTrue(pictureTakesTouch(scale = 2.5f, fingers = 1))
    }

    @Test fun `what saving several came to`() {
        assertEquals(SaveOutcome.ALL, SaveCount(saved = 5, failed = 0, notHere = 0).outcome)
        assertEquals(SaveOutcome.SOME, SaveCount(saved = 3, failed = 1, notHere = 1).outcome)
        assertEquals(SaveOutcome.NONE, SaveCount(saved = 0, failed = 2, notHere = 0).outcome)
        assertEquals(5, SaveCount(3, 1, 1).asked)
    }
}
