package com.pocaille.mediaplayer.server

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.EOFException

class HttpTest {
    private fun exchange(request: String): String {
        val out = ByteArrayOutputStream()
        Http.exchange(request.byteInputStream(), out, { null }) { Response.json(200, mapOf("path" to it.path, "query" to it.query)) }
        return out.toString()
    }
    private fun status(expected: Int, request: String) { assertTrue(exchange(request), exchange(request).startsWith("HTTP/1.1 $expected ")) }
    @Test fun decodesPathAndQueryWithoutConvertingPathPlusToSpace() {
        val r = Http.parse("GET /api/files/texts/a+b%20c.txt?tail=2&name=a+b HTTP/1.1\r\n\r\n".byteInputStream())
        assertEquals("/api/files/texts/a+b c.txt", r.path); assertEquals("a b", r.query["name"])
    }
    @Test fun rejectsAmbiguousFramingAndChunkedBodies() {
        status(400, "POST / HTTP/1.1\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\nx")
        status(501, "POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n")
        status(411, "POST / HTTP/1.1\r\n\r\n")
        status(400, "POST / HTTP/1.1\r\nContent-Length: -1\r\n\r\n")
        status(413, "POST / HTTP/1.1\r\nContent-Length: 999999999999999999999999\r\n\r\n")
    }
    @Test fun rejectsTraversalBadEncodingAndHugeHeaders() {
        status(400, "GET /%2e%2e/private HTTP/1.1\r\n\r\n")
        status(400, "GET /bad%xy HTTP/1.1\r\n\r\n")
        status(431, "GET / HTTP/1.1\r\nX-Long: " + "x".repeat(17_000) + "\r\n\r\n")
        status(400, "GET / HTTP/1.1\n\n")
    }
    @Test fun limitedInputStopsExactlyAtContentLengthAndRejectsTruncation() {
        val source = "abcNEXT".byteInputStream()
        assertEquals("abc", LimitedInput(source, 3).readBytes().toString(Charsets.UTF_8))
        assertEquals("NEXT", source.readBytes().toString(Charsets.UTF_8))
        try { LimitedInput("ab".byteInputStream(), 3).readBytes(); fail("Expected truncation") } catch (_: EOFException) { }
    }
    @Test fun responseContentLengthIsUtf8BytesNotCharactersAndFilesStream() {
        val out = ByteArrayOutputStream()
        Response.bytes(200, "text/plain", "Été".toByteArray()).write(out)
        assertTrue(out.toString().contains("Content-Length: 5\r\n"))
        assertTrue(out.toString().endsWith("Été"))
    }
    @Test fun unexpectedBackendFailureReturnsJsonWithoutLeakingDetails() {
        val out = ByteArrayOutputStream()
        Http.exchange("GET /api/state HTTP/1.1\r\n\r\n".byteInputStream(), out, { null }) {
            throw IllegalStateException("private credential")
        }
        assertTrue(out.toString().startsWith("HTTP/1.1 500 "))
        assertTrue(out.toString().contains("application/json"))
        assertFalse(out.toString().contains("private credential"))
    }

}
