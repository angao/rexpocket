package me.leaver.rexpocket.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class FontFilesTest {
    @get:Rule val temp = TemporaryFolder()
    private val contents = mapOf("regular.ttf" to "regular font", "bold.ttf" to "bold font")
    private val assets = contents.map { (name, body) ->
        FontAsset(
            name,
            MessageDigest.getInstance("SHA-256").digest(body.toByteArray()).joinToString("") {
                "%02x".format(it)
            },
        )
    }
    private val font get() = FontCatalog.fonts.first().copy(assets = assets)
    private fun store() = FontFiles(temp.root, font)
    private fun fetch(asset: FontAsset, file: File) {
        file.writeText(contents.getValue(asset.name))
    }

    @Test fun completeFamilyIsVerifiedAndReusedOffline(): Unit = runBlocking {
        val files = store()
        val progress = mutableListOf<Float>()
        val directory = files.install(progress = { progress += it }, fetch = ::fetch)
        assertTrue(files.available())
        assertEquals(listOf(0.5f, 1f), progress)
        assertEquals(directory, store().install(fetch = { _, _ -> error("Must not download saved fonts") }))
    }

    @Test fun checksumFailureDoesNotInstallAnyFont(): Unit = runBlocking {
        val files = store()
        assertThrows(IllegalStateException::class.java) {
            runBlocking { files.install(fetch = { _, file -> file.writeText("corrupt") }) }
        }
        assertFalse(files.available())
        assertFalse(files.directory.exists())
        assertFalse(File(temp.root, "${font.cacheKey}.partial").exists())
    }

    @Test fun interruptedDownloadCanBeRetried(): Unit = runBlocking {
        val files = store()
        assertThrows(IOException::class.java) {
            runBlocking {
                files.install(fetch = { asset, file ->
                    if (asset.name == "bold.ttf") throw IOException("Offline")
                    fetch(asset, file)
                })
            }
        }
        assertFalse(files.available())
        files.install(fetch = ::fetch)
        assertTrue(files.available())
    }

    @Test fun unfinishedPreviousProcessIsDiscarded(): Unit = runBlocking {
        val partial = File(temp.root, "${font.cacheKey}.partial").apply { mkdirs() }
        File(partial, "unverified.ttf").writeText("partial")
        val files = store()
        assertFalse(files.available())
        files.install(fetch = ::fetch)
        assertTrue(files.available())
        assertFalse(partial.exists())
        assertFalse(File(files.directory, "unverified.ttf").exists())
    }

    @Test fun missingFamilyMemberIsUnavailable(): Unit = runBlocking {
        val files = store()
        files.install(fetch = ::fetch)
        File(files.directory, "regular.ttf").delete()
        assertFalse(files.available())
    }

    @Test fun differentFamiliesHaveIndependentCaches(): Unit = runBlocking {
        val first = store()
        val second = FontFiles(temp.root, font.copy(id = "other-font"))
        first.install(fetch = ::fetch)
        assertFalse(second.available())
        second.install(fetch = ::fetch)
        assertNotEquals(first.directory, second.directory)
        File(second.directory, "regular.ttf").delete()
        assertTrue(first.available())
        assertFalse(second.available())
    }

    @Test fun removingOneFamilyClearsItsFilesAndAllowsRedownload(): Unit = runBlocking {
        val first = store()
        val second = FontFiles(temp.root, font.copy(id = "other-font"))
        first.install(fetch = ::fetch)
        second.install(fetch = ::fetch)
        val partial = File(temp.root, "${font.cacheKey}.partial").apply { mkdirs() }
        File(partial, "interrupted.ttf").writeText("partial")

        first.remove()

        assertFalse(first.directory.exists())
        assertFalse(partial.exists())
        assertTrue(second.available())
        first.install(fetch = ::fetch)
        assertTrue(first.available())
    }

    @Test fun nerdFontLargerThanOneMegabyteIsAccepted(): Unit = runBlocking {
        val body = ByteArray(3_000_000) { 42 }
        val hash = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
        val files = FontFiles(temp.root, font.copy(assets = listOf(FontAsset("regular.ttf", hash))))
        files.install(fetch = { _, file -> file.writeBytes(body) })
        assertTrue(files.available())
    }

    @Test fun oversizedFileIsRejectedWithoutReplacingPreviousFamily(): Unit = runBlocking {
        val files = store()
        files.install(fetch = ::fetch)
        val oversized = File(temp.root, "oversized.ttf")
        java.io.RandomAccessFile(oversized, "rw").use { it.setLength(16_777_217L) }
        val replacement = FontFiles(
            temp.root,
            font.copy(
                assets = listOf(FontAsset("regular.ttf", "0".repeat(64)), FontAsset("italic.ttf", "0".repeat(64))),
            ),
        )
        assertThrows(IllegalStateException::class.java) {
            runBlocking { replacement.install(fetch = { _, file -> oversized.copyTo(file) }) }
        }
        assertTrue(files.available())
        assertEquals(contents.getValue("regular.ttf"), File(files.directory, "regular.ttf").readText())
    }

    @Test fun cancelledInstallStopsAndCleansStaging() {
        val files = store()
        var fetched = 0
        assertThrows(CancellationException::class.java) {
            runBlocking {
                files.install(fetch = { asset, file ->
                    fetched += 1
                    fetch(asset, file)
                    cancel("stop")
                })
            }
        }
        assertEquals(1, fetched)
        assertFalse(files.available())
        assertFalse(File(temp.root, "${font.cacheKey}.partial").exists())
    }

    @Test fun cancelledHttpDownloadThrowsCancellationAndCleansStaging() {
        val body = ByteArray(64 * 1024) { 7 }
        val hash = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
        val chunkSent = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newSingleThreadExecutor()
        executor.execute {
            runCatching {
                server.accept().use { socket ->
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                    while (!reader.readLine().isNullOrEmpty()) {}
                    val out = socket.getOutputStream()
                    out.write(
                        "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray(),
                    )
                    out.write(body, 0, 1024)
                    out.flush()
                    chunkSent.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            }
        }
        try {
            val httpFont = font.copy(
                source = "http://127.0.0.1:${server.localPort}",
                assets = listOf(FontAsset("regular.ttf", hash)),
            )
            val files = FontFiles(temp.root, httpFont)
            var failure: Throwable? = null
            runBlocking {
                val job = launch(Dispatchers.IO) {
                    try {
                        files.install()
                    } catch (t: Throwable) {
                        failure = t
                        throw t
                    }
                }
                assertTrue("server should have started sending font", chunkSent.await(5, TimeUnit.SECONDS))
                Thread.sleep(50)
                job.cancel()
                withTimeout(5_000) { job.join() }
                assertTrue(job.isCancelled)
            }
            assertTrue("expected CancellationException, got $failure", failure is CancellationException)
            assertFalse(files.available())
            assertFalse(files.directory.exists())
            assertFalse(File(temp.root, "${httpFont.cacheKey}.partial").exists())
        } finally {
            release.countDown()
            server.close()
            executor.shutdownNow()
        }
    }

    @Test fun truncatedCachedFontIsNotAvailableAndForceReinstallRepairsDamagedCache() = runBlocking {
        val files = store()
        files.install(fetch = ::fetch)
        assertTrue(files.available())

        // Truncating a cached font file to 0 bytes must mark it unavailable.
        val firstAsset = File(files.directory, font.assets.first().name)
        firstAsset.writeBytes(ByteArray(0))
        assertFalse(files.available())

        // Corrupting a file with non-empty garbage keeps available() true (size > 0), but force=true repairs it.
        firstAsset.writeBytes(byteArrayOf(1, 2, 3, 4))
        assertTrue(files.available())
        files.install(force = true, fetch = ::fetch)
        assertEquals(contents.getValue(font.assets.first().name), firstAsset.readText())
    }
}
