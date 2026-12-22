package app.familychat.android.data

import android.content.SharedPreferences
import app.familychat.core.media.AutoDownloadRules
import app.familychat.core.media.MediaClass
import app.familychat.core.media.NetworkKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Which received files load without a tap, per kind of connection. Photos on mobile data and everything on Wi-Fi unless changed. */
class AutoDownloadSetting(private val prefs: SharedPreferences) {
    private val state = MutableStateFlow(AutoDownloadRules.parse(prefs.getString(KEY, null)))
    val rules: StateFlow<AutoDownloadRules> = state

    fun set(network: NetworkKind, classes: Set<MediaClass>) {
        val next = state.value.with(network, classes)
        prefs.edit().putString(KEY, next.written()).apply()
        state.value = next
    }

    private companion object { const val KEY = "auto_download" }
}
