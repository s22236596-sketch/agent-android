package com.agent.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CoreTest {
    private fun zip(vararg entries: Pair<String, String>): File = File.createTempFile("test", ".zip").apply {
        deleteOnExit()
        ZipOutputStream(outputStream()).use { z ->
            entries.forEach {
                z.putNextEntry(ZipEntry(it.first))
                z.write(it.second.toByteArray())
                z.closeEntry()
            }
        }
    }

    @Test fun markdownBlocks() {
        val blocks = Md.parse("# Title\n\npara\n```kotlin\nval a = 1\n\nval b\n```\n|a|b|\n|---|---|\n|1|2|")
        assertEquals(Block.Code("kotlin", "val a = 1\n\nval b"), blocks[2])
        assertEquals(Block.Table(listOf(listOf("a", "b"), listOf("1", "2"))), blocks[3])
        assertEquals(Block.Code("py", "x"), Md.parse("```py\nx").single())
    }

    @Test fun docxAndZip() {
        val docx = zip("word/document.xml" to "<w:p><w:t>Hello &amp; bye</w:t></w:p><w:p><w:t>two</w:t></w:p>")
        assertEquals("Hello & bye\ntwo", Text.docx(docx, 1000))
        val out = Text.zip(zip("../../evil.txt" to "secret-text", "a.bin" to "xx"), 2000)
        assertTrue(out.contains("secret-text"))
        assertTrue(out.contains("a.bin"))
        assertFalse(out.contains("--- a.bin"))
    }

    @Test fun wavResample() {
        val stereo48k = ByteArray(48000 * 4)
        assertEquals(16000 * 2, Wav.to16kMono(stereo48k, 48000, 2, 30).size)
        assertEquals(44, Wav.header(10).size)
        assertEquals(0, Wav.to16kMono(ByteArray(0), 48000, 2, 30).size)
        assertEquals(0, Wav.to16kMono(stereo48k, 0, 2, 30).size)
        assertEquals(0, Wav.to16kMono(stereo48k, 48000, 0, 30).size)
    }

    @Test fun toolValidatesAndReportsFailure() {
        var notifications = 0
        val run = ToolRun { notifications++ }
        run.setThinking(true)
        run.setThinking(true)
        assertTrue(JSONObject(run.json()).getBoolean("thinking"))
        assertEquals(1, notifications)
        run.setThinking(false, notify = false)
        assertFalse(JSONObject(run.json()).getBoolean("thinking"))
        val tool = AgentTool("t", "d", listOf(Param("q", "q"))) { a, _ -> a.getString("q") }
        assertEquals("hi", tool.execute("""{"q":"hi"}""", run))
        assertTrue(JSONObject(tool.execute("{}", run)).getString("error").contains("q"))
        assertEquals("failed", JSONObject(run.json()).getJSONArray("tools").getJSONObject(1).getString("state"))
        assertEquals(1, run.cite("u", "a"))
        assertEquals(1, run.cite("u", "b"))
    }

    @Test fun mcpSse() {
        val body = "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"x\"}\n\nevent: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{}}\n\n"
        assertEquals(2, McpClient.parse("text/event-stream", body, 2).getInt("id"))
    }

    @Test fun rankingDropsDuplicates() {
        val hits = listOf(Hit("x", "https://a.com/p", ""), Hit("y", "https://www.a.com/p/", ""), Hit("kotlin guide", "https://b.com", ""))
        val ranked = Web().rank("kotlin guide", hits)
        assertEquals(2, ranked.size)
        assertEquals("https://b.com", ranked[0].url)
    }

    @Test fun redactsSecrets() {
        assertFalse(Diag.redact("Authorization: Bearer abc.def ghp_0123456789abcdef").let { "abc.def" in it || "ghp_0" in it })
    }

    @Test(expected = IllegalArgumentException::class) fun blocksLocalAddresses() = Net.requirePublic("127.0.0.1")

    @Test(expected = IllegalArgumentException::class) fun blocksIpv6UniqueLocal() = Net.requirePublic("fd00::1")

    /** Real network check; skipped unless LIVE=1 so normal builds never depend on third parties. */
    @Test fun liveWeb() {
        org.junit.Assume.assumeTrue(System.getenv("LIVE") == "1")
        val web = Web()
        println("LIVE search: " + web.search("Taj Mahal").map { it.url })
        println("LIVE images: " + web.images("Taj Mahal").length())
        println("LIVE page: " + web.page("https://en.wikipedia.org/wiki/Taj_Mahal", "built by").take(200))
        println("LIVE download: " + web.checkDownload("https://github.com/gradle/gradle/archive/refs/tags/v8.0.0.zip"))
    }
}
