package app.familychat.core.media

import app.familychat.protocol.AttachmentKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoDownloadTest {
    private val usual = AutoDownloadRules()
    private val mb = 1024L * 1024
    private fun auto(kind: AttachmentKind, net: NetworkKind, rules: AutoDownloadRules = usual, round: Boolean = false, mime: String = "application/octet-stream", size: Long = 2 * mb) =
        downloadsByItself(kind, round, mime, size, net, rules)

    @Test fun `as it comes, photos load on mobile data, everything on wifi, nothing while roaming`() {
        assertTrue(auto(AttachmentKind.IMAGE, NetworkKind.MOBILE))
        assertFalse(auto(AttachmentKind.VIDEO, NetworkKind.MOBILE))
        assertFalse(auto(AttachmentKind.FILE, NetworkKind.MOBILE))
        assertFalse(auto(AttachmentKind.FILE, NetworkKind.MOBILE, mime = "audio/mpeg"))
        for (kind in listOf(AttachmentKind.IMAGE, AttachmentKind.VIDEO, AttachmentKind.FILE)) {
            assertTrue(auto(kind, NetworkKind.WIFI), "$kind on wifi")
            assertFalse(auto(kind, NetworkKind.ROAMING), "$kind while roaming")
        }
        assertTrue(auto(AttachmentKind.FILE, NetworkKind.WIFI, mime = "audio/mpeg"))
    }

    @Test fun `voice messages and video notes always load`() {
        val nothing = AutoDownloadRules(emptySet(), emptySet(), emptySet())
        for (net in listOf(NetworkKind.WIFI, NetworkKind.MOBILE, NetworkKind.ROAMING)) {
            assertTrue(auto(AttachmentKind.VOICE, net, nothing), "voice, $net")
            assertTrue(auto(AttachmentKind.VIDEO, net, nothing, round = true), "video note, $net")
        }
    }

    @Test fun `calling a huge file a voice message does not make it load by itself`() {
        val nothing = AutoDownloadRules(emptySet(), emptySet(), emptySet())
        // No real voice message or video note is anywhere near this size: such a file is treated as what it is.
        assertFalse(auto(AttachmentKind.VOICE, NetworkKind.ROAMING, nothing, size = 60 * mb))
        assertFalse(auto(AttachmentKind.VIDEO, NetworkKind.MOBILE, nothing, round = true, size = 60 * mb))
        assertFalse(auto(AttachmentKind.VOICE, NetworkKind.MOBILE, size = 60 * mb), "audio is not chosen for mobile data")
        assertTrue(auto(AttachmentKind.VOICE, NetworkKind.WIFI, size = 60 * mb), "on Wi-Fi audio is")
        assertTrue(auto(AttachmentKind.VOICE, NetworkKind.ROAMING, nothing, size = 16 * mb), "up to here it is a voice message")
    }

    @Test fun `the choice per connection is what counts`() {
        val rules = AutoDownloadRules(mobile = setOf(MediaClass.VIDEOS), wifi = setOf(MediaClass.AUDIO), roaming = setOf(MediaClass.DOCUMENTS))
        assertTrue(auto(AttachmentKind.VIDEO, NetworkKind.MOBILE, rules)); assertFalse(auto(AttachmentKind.IMAGE, NetworkKind.MOBILE, rules))
        assertTrue(auto(AttachmentKind.FILE, NetworkKind.WIFI, rules, mime = "audio/ogg")); assertFalse(auto(AttachmentKind.FILE, NetworkKind.WIFI, rules))
        assertFalse(auto(AttachmentKind.VIDEO, NetworkKind.WIFI, rules))
        assertTrue(auto(AttachmentKind.FILE, NetworkKind.ROAMING, rules, mime = "application/pdf")); assertFalse(auto(AttachmentKind.FILE, NetworkKind.ROAMING, rules, mime = "audio/ogg"))
    }

    @Test fun `a sound file sent as a document counts as audio, whatever case its type is written in`() {
        assertEquals(MediaClass.AUDIO, mediaClass(AttachmentKind.FILE, false, "Audio/MPEG"))
        assertEquals(MediaClass.DOCUMENTS, mediaClass(AttachmentKind.FILE, false, "application/pdf"))
        assertEquals(MediaClass.PHOTOS, mediaClass(AttachmentKind.IMAGE, false, "image/jpeg"))
        assertEquals(MediaClass.VIDEOS, mediaClass(AttachmentKind.VIDEO, false, "video/mp4"))
    }

    @Test fun `a very large file always waits for a tap`() {
        assertTrue(auto(AttachmentKind.FILE, NetworkKind.WIFI, size = AUTO_DOWNLOAD_MAX_BYTES))
        assertFalse(auto(AttachmentKind.FILE, NetworkKind.WIFI, size = AUTO_DOWNLOAD_MAX_BYTES + 1))
        assertFalse(auto(AttachmentKind.VIDEO, NetworkKind.WIFI, size = 900 * mb))
    }

    @Test fun `without a connection nothing is begun`() {
        assertFalse(auto(AttachmentKind.IMAGE, NetworkKind.NONE))
        assertFalse(auto(AttachmentKind.VOICE, NetworkKind.NONE))
    }

    @Test fun `the rules survive being written down and read again`() {
        val rules = AutoDownloadRules(mobile = emptySet(), wifi = setOf(MediaClass.PHOTOS, MediaClass.DOCUMENTS), roaming = setOf(MediaClass.AUDIO))
        assertEquals(rules, AutoDownloadRules.parse(rules.written()))
        assertEquals(usual, AutoDownloadRules.parse(null))
        assertEquals(usual, AutoDownloadRules.parse("nonsense"))
        assertEquals(AutoDownloadRules(emptySet(), emptySet(), emptySet()), AutoDownloadRules.parse(AutoDownloadRules(emptySet(), emptySet(), emptySet()).written()))
        assertEquals(setOf(MediaClass.PHOTOS), AutoDownloadRules.parse("PHOTOS,HOLOGRAMS||").mobile, "a kind this version does not know is left out")
    }
}
