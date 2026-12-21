package app.familychat.core.util

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Runs [block] in [scope] and waits for it. If the caller goes away (a screen is rotated or closed), the work still finishes:
 * for steps that must not stop half-way, like registering an account.
 */
suspend fun <T> runIn(scope: CoroutineScope, context: CoroutineContext = EmptyCoroutineContext, block: suspend CoroutineScope.() -> T): T =
    scope.async(context, block = block).await()
