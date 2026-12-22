package app.familychat.android

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.familychat.android.data.AutoDownloadSetting
import app.familychat.android.ui.chat.Document
import app.familychat.android.ui.chat.LocalTransferProgress
import app.familychat.android.ui.settings.AutoDownloadDialog
import app.familychat.android.ui.settings.autoDownloadSummary
import app.familychat.android.ui.theme.FamilyChatTheme
import app.familychat.core.media.AutoDownloadRules
import app.familychat.core.media.MediaClass
import app.familychat.core.media.NetworkKind
import app.familychat.core.msg.MessageAttachment
import app.familychat.core.msg.TransferState
import app.familychat.protocol.AttachmentKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Which files load by themselves is the person's choice per kind of connection; and a long transfer says how far it is. */
@RunWith(AndroidJUnit4::class)
class AutoDownloadUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("auto-download-test", Context.MODE_PRIVATE)

    @Before fun clean() { prefs.edit().clear().commit() }

    @Test fun nothingChosenMeansPhotosOnMobileDataAndEverythingOnWifi() {
        assertEquals(AutoDownloadRules(), AutoDownloadSetting(prefs).rules.value)
    }

    @Test fun theChoiceIsKept() {
        AutoDownloadSetting(prefs).set(NetworkKind.MOBILE, setOf(MediaClass.PHOTOS, MediaClass.AUDIO))
        AutoDownloadSetting(prefs).set(NetworkKind.ROAMING, setOf(MediaClass.PHOTOS))
        val read = AutoDownloadSetting(prefs).rules.value
        assertEquals(setOf(MediaClass.PHOTOS, MediaClass.AUDIO), read.mobile)
        assertEquals(setOf(MediaClass.PHOTOS), read.roaming)
        assertEquals(MediaClass.entries.toSet(), read.wifi)
    }

    @Test fun theDialogShowsTheChoiceAndHandsBackTheNewOne() {
        var result: Set<MediaClass>? = null
        compose.setContent { FamilyChatTheme { AutoDownloadDialog("When using mobile data", setOf(MediaClass.PHOTOS), onDone = { result = it }, onDismiss = {}) } }
        compose.onNodeWithText("When using mobile data").assertIsDisplayed()
        compose.onNodeWithText("Photos").assertIsOn()
        compose.onNodeWithText("Audio").assertIsOff()
        compose.onNodeWithText("Videos").assertIsOff()
        compose.onNodeWithText("Documents").assertIsOff()
        compose.onNodeWithText("Videos").performClick()
        compose.onNodeWithText("Photos").performClick()
        compose.onNodeWithText("Videos").assertIsOn()
        assertNull("nothing is taken before OK", result)
        compose.onNodeWithText("OK").performClick()
        assertEquals(setOf(MediaClass.VIDEOS), result)
    }

    @Test fun cancelChangesNothing() {
        var result: Set<MediaClass>? = null
        var closed = false
        compose.setContent { FamilyChatTheme { AutoDownloadDialog("When roaming", emptySet(), onDone = { result = it }, onDismiss = { closed = true }) } }
        compose.onNodeWithText("Documents").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertNull(result)
        assertEquals(true, closed)
    }

    @Test fun theSettingsLineSaysWhatLoads() {
        assertEquals("No media", autoDownloadSummary(context.resources, emptySet()))
        assertEquals("All media", autoDownloadSummary(context.resources, MediaClass.entries.toSet()))
        assertEquals("Photos, Videos", autoDownloadSummary(context.resources, setOf(MediaClass.VIDEOS, MediaClass.PHOTOS)))
    }

    @Test fun aRunningTransferSaysHowFarItIs() {
        val file = msg("m5", outgoing = false, body = "").copy(attachment = MessageAttachment(AttachmentKind.FILE, "application/zip", "holiday.zip",
            size = 900L * 1024 * 1024, mediaId = "x", key = "k", digest = "d", transfer = TransferState.IN_PROGRESS))
        compose.setContent {
            FamilyChatTheme { CompositionLocalProvider(LocalTransferProgress provides mapOf("im5" to 0.42f)) { Document(file, file.attachment!!, Color.Black) } }
        }
        compose.onNodeWithText("Loading… 42 %").assertIsDisplayed()
    }

    @Test fun aTransferWhoseProgressIsNotKnownJustSaysLoading() {
        val file = msg("m6", outgoing = false, body = "").copy(attachment = MessageAttachment(AttachmentKind.FILE, "application/zip", "holiday.zip",
            size = 900L * 1024 * 1024, mediaId = "x", key = "k", digest = "d", transfer = TransferState.IN_PROGRESS))
        compose.setContent { FamilyChatTheme { Document(file, file.attachment!!, Color.Black) } }
        compose.onNodeWithText("Loading…").assertIsDisplayed()
    }
}
