package app.familychat.android.data

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Whether this phone makes a preview for a web address someone writes. For that it has to fetch the page, and the
 * website learns the phone's internet address — the person's choice. On unless switched off.
 */
class LinkPreviewSetting(private val prefs: SharedPreferences) {
    private val state = MutableStateFlow(prefs.getBoolean(KEY, true))
    val on: StateFlow<Boolean> = state

    fun set(on: Boolean) {
        prefs.edit().putBoolean(KEY, on).apply()
        state.value = on
    }

    private companion object { const val KEY = "link_previews" }
}
