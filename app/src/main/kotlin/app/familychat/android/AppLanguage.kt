package app.familychat.android

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import app.familychat.android.sync.nameNotificationChannels
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

/**
 * The language the app speaks: the phone's, or one picked in the settings. Since Android 13 the phone itself keeps
 * the choice (it also shows it on its own "App languages" page) and restarts the screens when it changes; on older
 * phones the app keeps it ([Kept]) and puts it in place wherever a screen or the app itself starts ([wrap]).
 */
object AppLanguage {
    /** What can be picked, in the order of the list. "" is the phone's own language. */
    val CHOICES = listOf("", "en", "de", "pt")

    /** Whether the phone keeps an app's language itself (Android 13 and later). */
    private val phoneKeepsIt = Build.VERSION.SDK_INT >= 33

    private val turns = MutableStateFlow(0)
    /**
     * Counts up whenever the language the app speaks may be another one. What stays on show for long — the
     * notification that is always there — is written anew when it does.
     */
    val changes: StateFlow<Int> = turns

    /** The one picked; "" when the app follows the phone. */
    fun current(context: Context): String {
        if (!phoneKeepsIt) return Kept.current(context)
        val tag = context.getSystemService(LocaleManager::class.java)?.applicationLocales?.takeIf { !it.isEmpty }?.get(0)?.language.orEmpty()
        return tag.takeIf { it in CHOICES } ?: ""
    }

    /**
     * Picks [tag] (one of [CHOICES]; anything else is ignored). The screens that are open have to be started anew to
     * speak it: since Android 13 the phone does that, before that whoever calls this does.
     */
    fun set(context: Context, tag: String) {
        if (tag !in CHOICES) return
        if (!phoneKeepsIt) return Kept.set(context, tag)
        context.getSystemService(LocaleManager::class.java)?.applicationLocales = if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
    }

    /** Before Android 13: [base] speaking the language that was picked, for a screen or the app that is starting. */
    fun wrap(base: Context): Context = if (phoneKeepsIt) base else Kept.wrap(base)

    /** The app has started. A choice it kept itself on an older Android goes to the phone, once the phone keeps such things. */
    fun onAppStart(app: Context) { if (phoneKeepsIt) Kept.handOver(app) }

    /** Android has changed something about the app's surroundings — perhaps the language, perhaps only the way the phone is held. */
    fun onPhoneChanged(app: Context) {
        if (!phoneKeepsIt) Kept.restore(app)
        nameNotificationChannels(app)
        turns.update { it + 1 }
    }

    /**
     * [base] speaking [tag] ("de", "pt-BR", …), whatever the phone and the settings say. Only the language is laid
     * over it: in everything else — dark or light, the way the phone is held — it goes on following the phone.
     */
    fun localized(base: Context, tag: String): Context =
        base.createConfigurationContext(Configuration().apply { setLocales(LocaleList(Locale.forLanguageTag(tag))) })

    /**
     * The app keeping the choice itself, for phones before Android 13. There nothing tells Android about the
     * language: the app lays it over itself, and has to do so again whenever Android writes its own settings over
     * the app's (when the phone is turned, goes dark, …).
     */
    internal object Kept {
        private const val PREFS = "language"
        private const val KEY = "tag"

        private fun note(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        fun current(context: Context): String = note(context).getString(KEY, "").orEmpty().takeIf { it in CHOICES } ?: ""

        fun set(context: Context, tag: String) {
            if (tag !in CHOICES) return
            note(context).edit().putString(KEY, tag).apply()
            val app = context.applicationContext
            lay(app, tag)
            nameNotificationChannels(app)
            turns.update { it + 1 }
        }

        /** [base] speaking the language that was picked; [base] itself when none was. */
        fun wrap(base: Context): Context {
            val tag = current(base)
            if (tag.isEmpty()) return base
            LocaleList.setDefault(LocaleList(Locale.forLanguageTag(tag)))
            return localized(base, tag)
        }

        /** Android wrote its own settings over the app's: the language that was picked is laid over them again. */
        fun restore(app: Context) = lay(app, current(app))

        /**
         * What runs without a screen — notifications, the services, the way dates are written — speaks [tag] from
         * now on ("": the phone's own languages).
         */
        private fun lay(app: Context, tag: String) {
            val locales = if (tag.isEmpty()) Resources.getSystem().configuration.locales else LocaleList(Locale.forLanguageTag(tag))
            LocaleList.setDefault(locales)
            @Suppress("DEPRECATION")
            app.resources.updateConfiguration(Configuration(app.resources.configuration).apply { setLocales(locales) }, app.resources.displayMetrics)
        }

        /** On a phone that keeps an app's language itself: what the app kept goes there, once. */
        fun handOver(app: Context) {
            if (Build.VERSION.SDK_INT < 33) return
            val tag = current(app)
            if (note(app).contains(KEY)) note(app).edit().remove(KEY).apply()
            if (tag.isNotEmpty()) app.getSystemService(LocaleManager::class.java)?.applicationLocales = LocaleList.forLanguageTags(tag)
        }
    }
}
