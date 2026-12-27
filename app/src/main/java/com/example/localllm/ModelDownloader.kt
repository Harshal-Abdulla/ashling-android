package com.example.localllm

import kotlinx.coroutines.CancellationException
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipInputStream

/**
 * Fetches a model file.
 *
 * Everything is written to a .tmp file and only renamed once it is complete and
 * checked, so a download that dies half way never looks like a working model.
 * That .tmp file is kept, and the next attempt carries on from where it stopped.
 * Losing a gigabyte because the wifi blinked is not nice on a paid connection.
 *
 * [stillWanted] is asked between reads, because cancelling a coroutine does not
 * interrupt a blocking read by itself.
 */
class ModelDownloader(
    private val onProgress: (done: Long, total: Long) -> Unit,
    private val stillWanted: () -> Boolean
) {
    companion object {
        const val PARTIAL = ".download.tmp"
        const val HASH = ".sha256"
        private const val BUFFER = 64 * 1024
        private val SHA256 = Regex("[0-9a-f]{64}")
    }

    /** An HTTP response after following redirects, plus the hash the first server gave us. */
    private class Response(val connection: HttpURLConnection, val sha256: String?)

    /**
     * Follows redirects by hand, for two reasons.
     *
     * The login must only go to the site it belongs to. Kaggle redirects to
     * Google's storage, and the old code sent the Kaggle key along to it.
     *
     * And Hugging Face puts the file's checksum on its first reply, before the
     * redirect, where the automatic version would never show it to us.
     */
    private fun open(url: String, authorization: String?, resumeFrom: Long): Response {
        var current = URL(url)
        val home = current.host
        var sha256: String? = null
        repeat(6) {
            val c = current.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 30_000
            c.readTimeout = 60_000
            // Without this Android may quietly gzip the reply, and then the
            // length no longer matches.
            c.setRequestProperty("Accept-Encoding", "identity")
            if (authorization != null && current.host == home) {
                c.setRequestProperty("Authorization", authorization)
            }
            if (resumeFrom > 0) c.setRequestProperty("Range", "bytes=$resumeFrom-")

            val code = c.responseCode
            if (sha256 == null) {
                sha256 = c.getHeaderField("X-Linked-Etag")?.trim('"')?.takeIf { SHA256.matches(it) }
            }
            if (code !in 300..399) return Response(c, sha256)
            val next = c.getHeaderField("Location") ?: throw IOException("The server sent a redirect to nowhere.")
            c.disconnect()
            current = URL(current, next)
        }
        throw IOException("Too many redirects.")
    }

    /** Downloads [url] to [target], continuing a previous attempt if there is one. */
    fun direct(url: String, target: File) {
        val part = File(target.path + PARTIAL)
        val hashFile = File(part.path + HASH)

        var have = if (part.exists()) part.length() else 0L
        var response = open(url, null, have)

        // Only carry on if the server agrees, and if the file is still the same
        // one we started on. Otherwise start again from the beginning.
        val sameFile = hashFile.exists() && hashFile.readText() == response.sha256
        if (have > 0 && !(response.connection.responseCode == 206 && sameFile)) {
            response.connection.disconnect()
            part.delete()
            have = 0
            response = open(url, null, 0)
        }

        val c = response.connection
        try {
            if (c.responseCode !in 200..299) throw IOException("The server answered HTTP ${c.responseCode}.")
            response.sha256?.let { hashFile.writeText(it) }

            val total = if (c.contentLengthLong > 0) have + c.contentLengthLong else -1L
            checkSpace(target, total - have + total)

            c.inputStream.use { input ->
                FileOutputStream(part, true).use { output -> copy(input, output, have, total) }
            }
            if (total > 0 && part.length() != total) throw IOException("The connection dropped before the end.")
        } finally {
            c.disconnect()
        }

        val expected = response.sha256
        if (expected != null && sha256(part) != expected) {
            // Nothing to salvage: we cannot tell which part is wrong.
            part.delete()
            hashFile.delete()
            throw IOException("The file arrived damaged. Please download it again.")
        }
        finish(part, target)
        hashFile.delete()
    }

    /**
     * Downloads a Gemma model from Kaggle, which wraps it in an archive.
     *
     * It is unpacked while it arrives. Saving the archive first and unpacking
     * afterwards needed twice the storage. The cost is that this one cannot be
     * resumed.
     */
    fun kaggle(path: String, user: String, key: String, target: File, base: String = "https://www.kaggle.com") {
        val login = "Basic " + Base64.getEncoder().encodeToString("$user:$key".toByteArray())
        val c = open("$base/api/v1/models/$path/download", login, 0).connection
        val part = File(target.path + PARTIAL)
        try {
            when (c.responseCode) {
                in 200..299 -> Unit
                401 -> throw IOException("Kaggle did not accept that username and key.")
                403 -> throw IOException("Kaggle refused. Check the username and key, and that you accepted the Gemma licence on the model page.")
                404 -> throw IOException("Kaggle no longer has this model at the address the app knows.")
                else -> throw IOException("Kaggle answered HTTP ${c.responseCode}.")
            }
            val total = c.contentLengthLong
            checkSpace(target, total * 2)
            c.inputStream.use { raw ->
                val counted = Counting(raw) { onProgress(it, total) }
                FileOutputStream(part).use { output -> unpack(BufferedInputStream(counted, BUFFER), output) }
            }
            finish(part, target)
        } catch (e: Exception) {
            part.delete()
            throw e
        } finally {
            c.disconnect()
        }
    }

    /** Works out the archive type from its first bytes and copies the model out of it. */
    private fun unpack(input: BufferedInputStream, output: FileOutputStream) {
        input.mark(8)
        val head = ByteArray(4)
        var n = 0
        while (n < 4) {
            val r = input.read(head, n, 4 - n)
            if (r == -1) break
            n += r
        }
        input.reset()

        fun isModel(name: String) = name.endsWith(".bin") || name.endsWith(".task")

        if (head[0] == 0x50.toByte() && head[1] == 0x4B.toByte()) {
            val zip = ZipInputStream(input)
            while (true) {
                val entry = zip.nextEntry ?: break
                // A .task file is itself a zip, and it holds no .bin or .task.
                if (!entry.isDirectory && isModel(entry.name)) return copy(zip, output, 0, -1)
            }
        } else {
            val gzip = head[0] == 0x1F.toByte() && head[1] == 0x8B.toByte()
            val tar = TarArchiveInputStream(if (gzip) GzipCompressorInputStream(input) else input)
            while (true) {
                val entry = tar.nextEntry ?: break
                if (!entry.isDirectory && isModel(entry.name)) return copy(tar, output, 0, -1)
            }
        }
        throw IOException("There was no model inside the download.")
    }

    private fun copy(input: InputStream, output: FileOutputStream, startAt: Long, total: Long) {
        val buffer = ByteArray(BUFFER)
        var done = startAt
        while (true) {
            if (!stillWanted()) throw CancellationException("Download cancelled")
            val read = input.read(buffer)
            if (read == -1) break
            output.write(buffer, 0, read)
            done += read
            if (total > 0) onProgress(done, total)
        }
        output.fd.sync()
    }

    // Callers ask for the model twice over, because the engine makes its own copy
    // of it on first load. No use fetching a gigabyte that can never be opened.
    private fun checkSpace(target: File, needed: Long) {
        val free = target.absoluteFile.parentFile?.usableSpace ?: return
        // Leave some room. A completely full phone misbehaves in other ways.
        val margin = 200_000_000L
        if (needed > 0 && free < needed + margin) {
            val short = (needed + margin - free) / 1_000_000
            throw IOException("Not enough storage. Free up about $short MB and try again.")
        }
    }

    private fun finish(part: File, target: File) {
        target.delete()
        if (!part.renameTo(target)) throw IOException("Could not save the finished file.")
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                if (!stillWanted()) throw CancellationException("Download cancelled")
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Counts bytes as they pass, so progress works while unpacking. */
    private class Counting(input: InputStream, private val report: (Long) -> Unit) : FilterInputStream(input) {
        private var count = 0L
        override fun read(): Int = super.read().also { if (it != -1) report(++count) }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) { count += it; report(count) } }
    }
}
