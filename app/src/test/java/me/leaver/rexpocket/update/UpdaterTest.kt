package me.leaver.rexpocket.update

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.leaver.rexpocket.BuildConfig
import me.leaver.rexpocket.core.UpdateChannel
import me.leaver.rexpocket.data.FakeSharedPreferences
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class UpdaterTest {
    @get:Rule val temp = TemporaryFolder()

    private fun testContext(prefs: SharedPreferences): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
        override fun getCacheDir(): File = temp.root
    }

    private fun newUpdater(prefs: SharedPreferences, baseUrl: String): Updater = Updater(
        context = testContext(prefs),
        baseHttp = {
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                    chain.proceed(chain.request().newBuilder().url("$baseUrl/releases").build())
                }
                .build()
        },
    )

    @Test
    fun cancellingCheckBeforeSetChannelDropsStaleResult() {
        assumeTrue(BuildConfig.SELF_UPDATE)
        val requestStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newSingleThreadExecutor()
        executor.execute {
            runCatching {
                server.accept().use { socket ->
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                    while (!reader.readLine().isNullOrEmpty()) {}
                    requestStarted.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    val payload =
                        """[{"tag_name":"v99.0.0","prerelease":false,"draft":false,""" +
                            """"assets":[{"name":"app.apk","browser_download_url":""" +
                            """"https://127.0.0.1/app.apk","size":10}]}]"""
                    val payloadBytes = payload.toByteArray()
                    val out = socket.getOutputStream()
                    val headers = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${payloadBytes.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(headers.toByteArray())
                    out.write(payloadBytes)
                    out.flush()
                }
            }
        }
        try {
            val prefs = FakeSharedPreferences(mutableMapOf("update.checkedAt" to 123L))
            val updater = newUpdater(prefs, "http://127.0.0.1:${server.localPort}")
            val next = if (updater.channel.value == UpdateChannel.Stable) {
                UpdateChannel.Preview
            } else {
                UpdateChannel.Stable
            }

            runBlocking {
                val job = launch(Dispatchers.Default) { updater.check(force = true) }
                assertTrue("feed request should start", requestStarted.await(5, TimeUnit.SECONDS))
                job.cancel()
                updater.setChannel(next)
                withTimeout(5_000) { job.join() }
                assertTrue(job.isCancelled)
            }

            assertEquals(next, updater.channel.value)
            assertEquals(UpdateState.Idle, updater.state.value)
            assertFalse(prefs.contains("update.checkedAt"))
        } finally {
            release.countDown()
            server.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun checkCancellationAbortsInFlightRequest() {
        assumeTrue(BuildConfig.SELF_UPDATE)
        val requestStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newSingleThreadExecutor()
        executor.execute {
            runCatching {
                server.accept().use { socket ->
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                    while (!reader.readLine().isNullOrEmpty()) {}
                    requestStarted.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            }
        }
        try {
            val prefs = FakeSharedPreferences()
            val updater = newUpdater(prefs, "http://127.0.0.1:${server.localPort}")

            runBlocking {
                val job = launch(Dispatchers.Default) { updater.check(force = true) }
                assertTrue("feed request should start", requestStarted.await(5, TimeUnit.SECONDS))
                job.cancel()
                withTimeout(5_000) { job.join() }
                assertTrue(job.isCancelled)
            }

            assertEquals(UpdateState.Idle, updater.state.value)
        } finally {
            release.countDown()
            server.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun cancellingCheckDuringErrorResponseResetsStateToIdle() {
        assumeTrue(BuildConfig.SELF_UPDATE)
        val requestStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newSingleThreadExecutor()
        executor.execute {
            runCatching {
                server.accept().use { socket ->
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                    while (!reader.readLine().isNullOrEmpty()) {}
                    requestStarted.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    val out = socket.getOutputStream()
                    val headers = "HTTP/1.1 500 Internal Server Error\r\n" +
                        "Content-Length: 0\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(headers.toByteArray())
                    out.flush()
                }
            }
        }
        try {
            val prefs = FakeSharedPreferences()
            val updater = newUpdater(prefs, "http://127.0.0.1:${server.localPort}")
            runBlocking {
                val job = launch(Dispatchers.Default) { updater.check(force = true) }
                assertTrue("feed request should start", requestStarted.await(5, TimeUnit.SECONDS))
                release.countDown()
                job.cancel()
                withTimeout(5_000) { job.join() }
            }
            // Must never remain wedged in UpdateState.Checking after cancellation.
            assertFalse(updater.state.value is UpdateState.Checking)
        } finally {
            release.countDown()
            server.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun downloadRejectsOversizedApkBeforeTransfer() {
        assumeTrue(BuildConfig.SELF_UPDATE)
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newSingleThreadExecutor()
        val oversized = 256L * 1024L * 1024L + 1L
        executor.execute {
            runCatching {
                server.accept().use { socket ->
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                    while (!reader.readLine().isNullOrEmpty()) {}
                    val payload =
                        """[{"tag_name":"v99.0.0","prerelease":false,"draft":false,""" +
                            """"assets":[{"name":"app.apk","browser_download_url":""" +
                            """"https://example.test/app.apk","size":$oversized}]}]"""
                    val payloadBytes = payload.toByteArray()
                    val out = socket.getOutputStream()
                    val headers = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${payloadBytes.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    out.write(headers.toByteArray())
                    out.write(payloadBytes)
                    out.flush()
                }
            }
        }
        try {
            val prefs = FakeSharedPreferences()
            val updater = newUpdater(prefs, "http://127.0.0.1:${server.localPort}")
            runBlocking {
                updater.check(force = true)
                assertTrue(updater.state.value is UpdateState.Available)
                updater.download()
            }
            assertEquals(UpdateState.Failed, updater.state.value)
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }
}
