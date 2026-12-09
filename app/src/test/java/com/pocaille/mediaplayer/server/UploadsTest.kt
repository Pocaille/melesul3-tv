package com.pocaille.mediaplayer.server

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.file.Files
import java.util.Collections

class UploadsTest {
    @get:Rule val temp = TemporaryFolder()
    private fun expect(status: Int, code: () -> Unit) {
        try { code(); fail("Expected HTTP $status") } catch (e: HttpError) { assertEquals(e.message, status, e.status) }
    }
    private fun body(name: String = "test.txt", content: ByteArray = "hello".toByteArray(), boundary: String = "split-point"): ByteArray =
        "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$name\"\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray() + content + "\r\n--$boundary--\r\n".toByteArray()
    private fun request(bytes: ByteArray, chunk: Int = 65536): Request {
        val source = object : ByteArrayInputStream(bytes) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, chunk))
        }
        return Request("POST", "/api/upload/texts", emptyMap(), mapOf("content-type" to "multipart/form-data; boundary=split-point"), bytes.size.toLong(), source)
    }

    @Test fun cleansBasenameAndOnlyKeepsAllowedAsciiNames() {
        assertEquals("clip.mp4", Uploads.cleanName("C:\\fakepath\\clip.mp4"))
        assertEquals("logo.png", Uploads.cleanName("/home/me/logo.png"))
        assertEquals("_t_.txt", Uploads.cleanName("été.txt").removePrefix("file-"))
        assertEquals("file-.hidden.txt", Uploads.cleanName(".hidden.txt"))
        assertEquals("My-Shader.frag", Uploads.cleanName("My-Shader.FRAG"))
    }
    @Test fun rejectsTraversalControlCharactersAndOverlongNames() {
        for (s in listOf("../bad.frag", "some..file.txt", "test\u0000.txt", "bad\r\nname.txt", "a".repeat(129) + ".txt")) expect(400) { Uploads.cleanName(s) }
    }
    @Test fun allKindExtensionAllowlistsAreEnforced() {
        for ((kind, spec) in Uploads.kinds) for (ext in spec.extensions) Uploads.validateExtension(kind, "file.${ext.uppercase()}")
        for ((kind, ext) in listOf("shaders" to "txt", "images" to "jpg", "videos" to "exe", "texts" to "json", "fonts" to "woff"))
            expect(415) { Uploads.validateExtension(kind, "file.$ext") }
        expect(404) { Uploads.kind("apk") }
    }
    @Test fun delimitersAndUtf8MaySplitAcrossEveryReadBoundary() {
        val content = ("Été à Montréal\r\n".repeat(1000) + "\r\n--split-point-not-a-boundary\r\n").toByteArray()
        for (chunk in listOf(1, 2, 3, 7, 17, 31, 4093, 65536)) {
            val root = temp.newFolder("chunk-$chunk")
            val upload = Uploads(root) { Long.MAX_VALUE }.receive("texts", request(body(content = content), chunk))
            assertEquals(content.size.toLong(), upload.size)
            assertArrayEquals(content, File(root, "texts/test.txt").readBytes())
        }
    }
    @Test fun binaryBoundaryPrefixesArePreservedIncludingAtBlockEdge() {
        val payload = ByteArray(170_000) { (it * 17).toByte() }
        val prefix = "\r\n--split-pointXY".toByteArray()
        prefix.copyInto(payload, 65_530)
        val root = temp.newFolder()
        val bytes = body("clip.mp4", payload)
        Uploads(root) { Long.MAX_VALUE }.receive("videos", request(bytes, 4096))
        assertArrayEquals(payload, File(root, "videos/clip.mp4").readBytes())
    }
    @Test fun quotedBoundaryAndOptionalFinalCrLfAreAccepted() {
        assertEquals("hello-123", Multipart.boundary("multipart/form-data; boundary=\"hello-123\""))
        val bytes = body().dropLast(2).toByteArray()
        val root = temp.newFolder()
        Uploads(root) { Long.MAX_VALUE }.receive("texts", request(bytes))
        assertEquals("hello", File(root, "texts/test.txt").readText())
    }
    @Test fun wrongTypeMissingOrBadBoundaryAndFieldAreRejected() {
        expect(415) { Multipart.boundary("video/mp4") }
        expect(400) { Multipart.boundary("multipart/form-data") }
        expect(400) { Multipart.boundary("multipart/form-data; boundary=" + "a".repeat(71)) }
        expect(400) { Multipart.filename("form-data; name=\"something\"; filename=\"x.txt\"") }
    }
    @Test fun truncatedMultipartNeverPublishesFileAndRetainsPartialInTrash() {
        val root = temp.newFolder()
        val bytes = body(content = ByteArray(150_000) { 97 }).dropLast(30).toByteArray()
        try { Uploads(root) { Long.MAX_VALUE }.receive("texts", request(bytes)); fail("Expected truncation") }
        catch (_: java.io.EOFException) { }
        assertFalse(File(root, "texts/test.txt").exists())
        assertTrue(File(root, "_to_delete/incomplete").listFiles().orEmpty().any { it.length() > 0 })
    }
    @Test fun multipleFilePartsAndTrailingGarbageDoNotPublish() {
        val first = body().toString(Charsets.UTF_8).replace("--split-point--\r\n", "--split-point\r\n")
        val second = body("other.txt").toString(Charsets.UTF_8).substringAfter("--split-point\r\n")
        for (bytes in listOf((first + second).toByteArray(), body() + "garbage".toByteArray())) {
            val root = temp.newFolder()
            expect(400) { Uploads(root) { Long.MAX_VALUE }.receive("texts", request(bytes)) }
            assertFalse(File(root, "texts/test.txt").exists())
        }
    }
    @Test fun extensionAndFreeSpaceAreCheckedBeforePublication() {
        val root = temp.newFolder()
        expect(415) { Uploads(root) { Long.MAX_VALUE }.receive("texts", request(body("bad.exe"))) }
        expect(507) { Uploads(root) { 1L }.receive("texts", request(body())) }
        assertTrue(File(root, "texts").listFiles().orEmpty().isEmpty())
    }
    @Test fun declaredAndActualSizeLimitsAndEmptyFilesAreEnforced() {
        val root = temp.newFolder()
        val uploads = Uploads(root) { Long.MAX_VALUE }
        expect(413) { uploads.receive("shaders", request(body("big.frag", ByteArray(65_537)))) }
        val tooBig = request(body()).copy(length = 2_000_000)
        expect(413) { uploads.receive("texts", tooBig) }
        expect(400) { uploads.receive("texts", request(body(content = ByteArray(0)))) }
        assertFalse(File(root, "shaders/big.frag").exists())
        assertFalse(File(root, "texts/test.txt").exists())
    }
    @Test fun existingFileIsNeverOverwrittenAndTrashKeepsExactBytes() {
        val root = temp.newFolder()
        val uploads = Uploads(root) { Long.MAX_VALUE }
        uploads.receive("texts", request(body()))
        expect(409) { uploads.receive("texts", request(body(content = "different".toByteArray()))) }
        assertEquals("hello", File(root, "texts/test.txt").readText())
        val moved = uploads.trash("texts", "test.txt")
        assertTrue(moved.startsWith("_to_delete/texts/")); assertEquals("hello", File(root, moved).readText())
        expect(404) { uploads.trash("texts", "test.txt") }
    }
    @Test fun canonicalPathRefusesSymlinkEscapeForReadsAndDeletes() {
        val root = temp.newFolder()
        val outside = temp.newFile("outside.txt").apply { writeText("preserve") }
        val uploads = Uploads(root) { Long.MAX_VALUE }
        Files.createSymbolicLink(File(uploads.directory("texts"), "escape.txt").toPath(), outside.toPath())
        expect(403) { uploads.file("texts", "escape.txt") }
        expect(403) { uploads.trash("texts", "escape.txt") }
        assertEquals("preserve", outside.readText())
    }
    @Test fun multiMegabyteUploadUsesBoundedReadsAndPublishesOnlyAfterBoundary() {
        val root = temp.newFolder()
        val uploads = Uploads(root) { Long.MAX_VALUE }
        val size = 5 * 1024 * 1024
        var left = size
        var largestRead = 0
        val generated = object : InputStream() {
            override fun read(): Int { if (left == 0) return -1; left--; return 37 }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                assertFalse(File(root, "videos/stream.mp4").exists())
                largestRead = maxOf(largestRead, len)
                if (left == 0) return -1
                val count = minOf(len, left); b.fill(37, off, off + count); left -= count; return count
            }
        }
        val opening = "--split-point\r\nContent-Disposition: form-data; name=\"file\"; filename=\"stream.mp4\"\r\n\r\n".byteInputStream()
        val closing = "\r\n--split-point--\r\n".byteInputStream()
        val length = opening.available().toLong() + size + closing.available()
        val source = SequenceInputStream(Collections.enumeration(listOf(opening, generated, closing)))
        val upload = uploads.receive("videos", request(body()).copy(length = length, body = source))
        assertEquals(size.toLong(), upload.size); assertTrue(largestRead <= 66_000)
        val file = File(root, "videos/stream.mp4")
        file.inputStream().use { s ->
            val buffer = ByteArray(4096)
            while (true) { val n = s.read(buffer); if (n < 0) break; assertTrue(buffer.take(n).all { it == 37.toByte() }) }
        }
    }
}
