package com.example.localllm

import kotlinx.coroutines.CancellationException
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.random.Random

/**
 * Runs the downloader against two small servers on this computer. "front" plays
 * Hugging Face or Kaggle, "storage" plays the place they redirect to.
 */
class ModelDownloaderTest {

    @get:Rule val folder = TemporaryFolder()

    private val front = MockWebServer()
    private val storage = MockWebServer()
    private var content = Random(1).nextBytes(1_000_000)
    private var hash = sha(content)
    private val requests = mutableListOf<RecordedRequest>()

    private fun sha(b: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Before fun start() {
        storage.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(requests) { requests += request }
                val from = request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                val body = Buffer().write(content, from, content.size - from)
                return MockResponse().setResponseCode(if (from > 0) 206 else 200).setBody(body)
            }
        }
        storage.start()
        front.start()
        front.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(302)
                .setHeader("X-Linked-Etag", "\"$hash\"")
                // A different host name, as it is in real life.
                .setHeader("Location", "http://127.0.0.1:${storage.port}/file")
        }
    }

    @After fun stop() {
        front.shutdown()
        storage.shutdown()
    }

    private val target get() = File(folder.root, "model.task")
    private val part get() = File(folder.root, "model.task" + ModelDownloader.PARTIAL)
    private val url get() = "http://localhost:${front.port}/model"

    private fun downloader(stopAfter: Long = Long.MAX_VALUE): ModelDownloader {
        var seen = 0L
        return ModelDownloader({ done, _ -> seen = done }, { seen < stopAfter })
    }

    @Test fun downloadsAndCleansUp() {
        var last = 0L to 0L
        ModelDownloader({ d, t -> last = d to t }, { true }).direct(url, target)
        assertArrayEquals(content, target.readBytes())
        assertEquals(1_000_000L to 1_000_000L, last)
        assertEquals(listOf("model.task"), folder.root.list()!!.toList())
    }

    @Test fun carriesOnFromWhereItStopped() {
        assertThrows(CancellationException::class.java) { downloader(stopAfter = 300_000).direct(url, target) }
        val had = part.length()
        assertTrue(had in 300_000..999_999)
        assertFalse(target.exists())

        downloader().direct(url, target)
        assertArrayEquals(content, target.readBytes())
        assertEquals("bytes=$had-", requests.last().getHeader("Range"))
    }

    @Test fun startsAgainIfTheFileChangedMeanwhile() {
        assertThrows(CancellationException::class.java) { downloader(stopAfter = 300_000).direct(url, target) }
        content = Random(2).nextBytes(1_000_000)
        hash = sha(content)
        downloader().direct(url, target)
        assertArrayEquals(content, target.readBytes())
    }

    @Test fun aDamagedFileIsNeverUsed() {
        hash = sha(byteArrayOf(1))
        val e = assertThrows(IOException::class.java) { downloader().direct(url, target) }
        assertTrue(e.message!!.contains("damaged"))
        assertFalse(target.exists() || part.exists())
    }

    @Test fun aMissingFileIsReported() {
        front.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(404)
        }
        val e = assertThrows(IOException::class.java) { downloader().direct(url, target) }
        assertTrue(e.message!!.contains("404"))
        assertFalse(target.exists())
    }

    private fun tarGz(name: String, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        TarArchiveOutputStream(GzipCompressorOutputStream(out)).use { tar ->
            for ((n, b) in listOf("README.md" to byteArrayOf(1, 2), name to body)) {
                tar.putArchiveEntry(TarArchiveEntry(n).apply { size = b.size.toLong() })
                tar.write(b)
                tar.closeArchiveEntry()
            }
        }
        return out.toByteArray()
    }

    @Test fun kaggleUnpacksAndKeepsTheLoginToItself() {
        val model = content
        content = tarGz("gemma.task", model)
        val seen = mutableListOf<RecordedRequest>()
        val redirect = front.dispatcher
        front.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(seen) { seen += request }
                return redirect.dispatch(request)
            }
        }
        downloader().kaggle("a/b/c/d/1", "me", "secret", target, "http://localhost:${front.port}")

        assertArrayEquals(model, target.readBytes())
        assertEquals("/api/v1/models/a/b/c/d/1/download", seen.single().path)
        assertNotNull(seen.single().getHeader("Authorization"))
        assertNull("the key was sent to another site", requests.single().getHeader("Authorization"))
    }

    @Test fun kaggleExplainsARefusal() {
        front.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(403)
        }
        val e = assertThrows(IOException::class.java) {
            downloader().kaggle("a/b/c/d/1", "me", "bad", target, "http://localhost:${front.port}")
        }
        assertTrue(e.message!!.contains("licence"))
        assertFalse(part.exists())
    }
}
