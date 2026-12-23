package app.familychat.android.ui.common

import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.reflect.KProperty

/**
 * A way of writing times or dates that is kept for as long as the app speaks one language, and made anew when it
 * speaks another: `private val timeFmt by inLanguage { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT) }`.
 * (A formatter remembers the language it was made in. Kept as a plain value it would go on writing "Dec 24" after
 * the language was changed, until the app is started again.)
 */
class InLanguage(private val make: () -> DateTimeFormatter, private val spoken: () -> Locale = { Locale.getDefault(Locale.Category.FORMAT) }) {
    @Volatile private var made: Pair<Locale, DateTimeFormatter>? = null

    operator fun getValue(thisRef: Any?, property: KProperty<*>): DateTimeFormatter {
        val now = spoken()
        made?.let { if (it.first == now) return it.second }
        return make().withLocale(now).also { made = now to it }
    }
}

fun inLanguage(make: () -> DateTimeFormatter) = InLanguage(make)
