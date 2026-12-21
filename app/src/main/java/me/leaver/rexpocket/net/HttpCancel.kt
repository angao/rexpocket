package me.leaver.rexpocket.net

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Executes [request] on the caller's IO dispatcher while binding [Call.cancel] to immediate
 * coroutine cancellation across both connection setup and blocking response-body reads.
 */
internal suspend fun <T> OkHttpClient.executeCancellable(
    request: Request,
    block: suspend (Response) -> T,
): T {
    val call = newCall(request)
    val completed = AtomicBoolean(false)
    return try {
        coroutineScope {
            val guard = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    if (!completed.get()) call.cancel()
                }
            }
            try {
                currentCoroutineContext().ensureActive()
                call.execute().use { block(it) }
            } finally {
                completed.set(true)
                guard.cancel()
            }
        }
    } catch (e: IOException) {
        currentCoroutineContext().ensureActive()
        throw e
    }
}
