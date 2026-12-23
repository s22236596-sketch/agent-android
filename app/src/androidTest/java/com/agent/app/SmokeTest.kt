package com.agent.app

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class SmokeTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(GrantPermissionRule.grant(*if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()))
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AgentApp

    private fun open(item: String) {
        // Hide the IME first; it can cover the dropdown after a message has been typed.
        compose.activityRule.scenario.onActivity { activity ->
            val imm = activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Menu").performClick()
        // Advance the popup animation before querying/clicking its semantics node.
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        compose.onNodeWithText(item, substring = false).assertIsDisplayed()
        compose.onNodeWithText(item, substring = false).performClick()
    }

    @Test fun screensOpen() {
        open("New Chat")
        compose.onNodeWithText("Message Agent...").assertIsDisplayed()
        open("Settings")
        compose.onNodeWithText("AI & Models").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        open("Plugins")
        compose.onNodeWithText("MCP").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        open("Chat History")
        compose.onNodeWithText("Search").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Add").performClick()
        compose.onNodeWithText("Camera").assertIsDisplayed()
        compose.onNodeWithText("Available tools").assertExists()
    }

    @Test fun sendWithoutModelFailsVisiblyAndChatsStaySeparate() {
        open("New Chat")
        compose.onNode(hasSetTextAction()).performTextInput("alpha question")
        compose.onNodeWithContentDescription("Send").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty() }
        open("New Chat")
        compose.onNodeWithText("alpha question").assertDoesNotExist()
        val chat = app.db.chats("alpha").single()
        val messages = app.db.messages(chat.id)
        assertEquals(2, messages.size)
        assertEquals(Status.FAILED, messages[1].status)
        assertTrue(messages[1].error!!.contains("model"))
    }

    @Test fun databaseRecoversInterruptedAnswers() {
        val chat = app.db.createChat("recover")
        val id = app.db.add(chat, "model", "half", Status.STREAMING, "gen-${System.nanoTime()}")
        app.db.recover()
        assertEquals(Status.INTERRUPTED, app.db.message(id)!!.status)
        app.db.delete(chat)
        assertNull(app.db.message(id))
    }

    @Test fun extractsRealFilesOnDevice() {
        val context = app
        val zip = File(context.cacheDir, "t.zip")
        ZipOutputStream(zip.outputStream()).use { it.putNextEntry(ZipEntry("note.txt")); it.write("inside zip".toByteArray()) }
        val att = Files.import(context, Uri.fromFile(zip), "t.zip")
        assertEquals(Kind.ZIP, att.kind)
        assertTrue(Files.extract(context, att, 2000).text.contains("inside zip"))

        val pdf = File(context.cacheDir, "t.pdf")
        android.graphics.pdf.PdfDocument().apply {
            val page = startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(300, 300, 1).create())
            page.canvas.drawText("Hello from PDF", 20f, 40f, android.graphics.Paint())
            finishPage(page)
            pdf.outputStream().use { writeTo(it) }
            close()
        }
        val doc = Files.import(context, Uri.fromFile(pdf), "t.pdf")
        val result = Files.extract(context, doc, 2000)
        assertTrue(result.toString(), result.text.contains("Hello") || result.images.isNotEmpty())
        assertEquals(1, Files.pdfPages(File(doc.path), 5, 200).size)
    }

    @Test fun keystoreRoundTrip() {
        app.secrets.put("test", "value-123")
        assertEquals("value-123", app.secrets.get("test"))
        app.secrets.put("test", null)
        assertNull(app.secrets.get("test"))
    }
}
