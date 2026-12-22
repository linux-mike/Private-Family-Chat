package app.familychat.android

import app.familychat.android.ui.common.avatarVersionFor
import org.junit.Test
import kotlin.test.assertEquals

/** Whose picture is shown. */
class AvatarTest {
    @Test fun theOwnersOwnPictureIsShownWhereverTheyAppearThemselves() {
        // a group's member list, the people who reacted: they know nothing about the phone's owner
        assertEquals(7, avatarVersionFor("me", given = 0, selfId = "me", ownVersion = 7))
        // the profile screen knows it already
        assertEquals(7, avatarVersionFor("me", given = 7, selfId = "me", ownVersion = 0))
        assertEquals(8, avatarVersionFor("me", given = 7, selfId = "me", ownVersion = 8))
    }

    @Test fun everyoneElseIsShownAsTheContactsHaveThem() {
        assertEquals(3, avatarVersionFor("bob", given = 3, selfId = "me", ownVersion = 7))
        assertEquals(0, avatarVersionFor("bob", given = 0, selfId = "me", ownVersion = 7), "someone without a picture does not get the owner's")
        assertEquals(3, avatarVersionFor("bob", given = 3, selfId = null, ownVersion = 0))
    }
}
