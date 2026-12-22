package app.familychat.android.data

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Whether others may see when this person is online and was last seen. It goes both ways: who switches it off does
 * not see it for others either. On unless switched off.
 */
class PresenceSetting(private val prefs: SharedPreferences) {
    private val state = MutableStateFlow(prefs.getBoolean(KEY, true))
    val on: StateFlow<Boolean> = state

    fun set(on: Boolean) {
        prefs.edit().putBoolean(KEY, on).apply()
        state.value = on
    }

    private companion object { const val KEY = "share_last_seen" }
}
