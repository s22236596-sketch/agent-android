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

    @Test fun smartProjectZip() {
        val project = zip(
            "node_modules/pkg/index.js" to "noise",
            "build/out.txt" to "noise2",
            "src/AuthService.kt" to "class AuthService { fun login() = true }",
            "src/Other.kt" to "class Other {}",
            "README.md" to "# My Project",
        )
        val preview = Text.zip(project, 2000, "check AuthService login")
        assertTrue(preview.contains("AuthService.kt"))
        assertFalse(preview.contains("node_modules/pkg/index.js"))
        assertFalse(preview.contains("build/out.txt"))
        assertTrue(preview.contains("skipped"))
        assertTrue(Text.zipList(project).contains("src/AuthService.kt"))
        assertTrue(Text.zipSearch(project, "login").contains("src/AuthService.kt:1:"))
        assertTrue(Text.zipRead(project, "AuthService.kt").contains("class AuthService"))
    }

    @Test fun sourceShortNames() {
        assertEquals("Wiki", SourceMeta.shortName("https://en.wikipedia.org/wiki/Taj_Mahal"))
        assertEquals("GitHub", SourceMeta.shortName("https://github.com/google/guava"))
        assertEquals("Reddit", SourceMeta.shortName("https://www.reddit.com/r/androiddev/"))
        assertEquals("Stack", SourceMeta.shortName("https://stackoverflow.com/questions/123"))
        assertEquals("Example", SourceMeta.shortName("https://blog.example.com/very/long/path?x=1"))
        assertFalse(SourceMeta.shortName("https://blog.example.com/very/long/path").contains("/"))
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
        assertEquals(1, run.cite("u", "a", "snippet text"))
        assertEquals(1, run.cite("u", "b"))
        assertEquals("snippet text", JSONObject(run.json()).getJSONArray("sources").getJSONObject(0).getString("snippet"))
    }

    @Test fun mcpSseAndOAuthPkce() {
        val body = ": keepalive\n\nevent: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"x\"}\n\ndata: [DONE]\n\nevent: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{}}\n\n"
        assertEquals(2, McpClient.parse("text/event-stream", body, 2).getInt("id"))
        assertEquals(5, McpClient.parse("application/json", "{\"jsonrpc\":\"2.0\",\"id\":5,\"result\":{}}", 5).getInt("id"))
        assertFalse(runCatching {
            McpClient.parse("application/json", "{\"jsonrpc\":\"2.0\",\"id\":4,\"result\":{}}", 5)
        }.isSuccess)
        val ch = McpOAuth.pkceChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", ch)
    }

    @Test fun validatesMcpAndOAuthEndpoints() {
        assertEquals("https://example.com/mcp", McpClient.validateServerUrl("https://example.com/mcp"))
        assertEquals("http://localhost:8765/mcp", McpClient.validateServerUrl("http://localhost:8765/mcp"))
        assertTrue(McpClient.isSecureForToken("https://example.com/mcp"))
        assertTrue(McpClient.isSecureForToken("http://127.0.0.1:8765/mcp"))
        assertTrue(McpClient.isLoopbackUrl("http://localhost:8765/mcp"))
        assertFalse(McpClient.isLoopbackUrl("https://example.com/mcp"))
        assertFalse(McpClient.isSecureForToken("http://localhost.evil.example/mcp"))
        assertFalse(McpClient.isSecureForToken("http://127.0.0.1.evil.example/mcp"))
        assertFalse(runCatching { McpClient.validateServerUrl("http://example.com/mcp") }.isSuccess)
        assertFalse(runCatching { McpClient.validateServerUrl("https://user:pass@example.com/mcp") }.isSuccess)
        assertFalse(runCatching { McpClient.validateServerUrl("https://example.com/mcp#fragment") }.isSuccess)

        assertTrue(McpOAuth.isMatchingIssuer("https://login.example.com", "https://login.example.com/"))
        assertFalse(McpOAuth.isMatchingIssuer("https://login.example.com", "https://attacker.example"))
        assertTrue(McpOAuth.isSafeOAuthEndpoint("https://login.example.com/oauth/token"))
        assertFalse(McpOAuth.isSafeOAuthEndpoint("http://login.example.com/oauth/token"))
        assertFalse(McpOAuth.isSafeOAuthEndpoint("http://127.0.0.1/oauth/token"))
        assertFalse(McpOAuth.isSafeOAuthEndpoint("https://user:pass@login.example.com/token"))
        assertFalse(McpOAuth.isSafeOAuthEndpoint("https://login.example.com/token#fragment"))
    }

    @Test fun rankingDropsDuplicates() {
        val hits = listOf(Hit("x", "https://a.com/p", ""), Hit("y", "https://www.a.com/p/", ""), Hit("kotlin guide", "https://b.com", ""))
        val ranked = Web().rank("kotlin guide", hits)
        assertEquals(2, ranked.size)
        assertEquals("https://b.com", ranked[0].url)
    }

    @Test fun redactsSecrets() {
        assertFalse(Diag.redact("Authorization: Bearer abc.def ghp_0123456789abcdef sk-abcdefghijklmnop").let {
            "abc.def" in it || "ghp_0" in it || "sk-abcd" in it
        })
        assertFalse(Diag.redact("https://x?access_token=secret123&code=xyz").let {
            "secret123" in it || "xyz" in it
        })
    }

    @Test(expected = IllegalArgumentException::class) fun blocksLocalAddresses() = Net.requirePublic("127.0.0.1")

    @Test(expected = IllegalArgumentException::class) fun blocksIpv6UniqueLocal() = Net.requirePublic("fd00::1")

    @Test(expected = IllegalArgumentException::class) fun blocksCgnat() = Net.requirePublic("100.64.0.1")

    @Test fun blocksReservedIPv4Ranges() {
        listOf("192.0.0.1", "192.0.2.1", "192.88.99.1", "198.18.0.1", "198.51.100.1", "203.0.113.1", "240.0.0.1")
            .forEach { address ->
                assertFalse("$address should not be treated as public", runCatching { Net.requirePublic(address) }.isSuccess)
            }
    }

    /** Real network check; skipped unless LIVE=1 so normal builds never depend on third parties. */
    @Test fun liveWeb() {
        org.junit.Assume.assumeTrue(System.getenv("LIVE") == "1")
        val web = Web()
        val search = web.search("Taj Mahal")
        assertTrue("Live web search returned no results", search.isNotEmpty())
        println("LIVE search: " + search.map { it.url })
        val images = web.images("Taj Mahal")
        assertTrue("Live image search returned no images", images.length() > 0)
        println("LIVE images: " + images.length())
        val page = web.page("https://en.wikipedia.org/wiki/Taj_Mahal", "built by")
        assertTrue("Live page fetch returned no useful text", page.contains("Taj Mahal", ignoreCase = true))
        println("LIVE page: " + page.take(200))
        val download = web.checkDownload("https://github.com/gradle/gradle/archive/refs/tags/v8.0.0.zip")
        assertTrue("Live download check did not identify a direct file", download.getBoolean("is_direct_file"))
        println("LIVE download: " + download)
    }
}
