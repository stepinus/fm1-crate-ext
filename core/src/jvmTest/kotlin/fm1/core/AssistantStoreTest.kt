package fm1.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Sessions are plain JSON files under `assistant/sessions`: roundtrip, atomic save, damaged files never crash. */
class AssistantStoreTest {
    private fun scratchDir(name: String): File = File("build/tmp/assistant-test-$name-${System.nanoTime()}").apply { mkdirs() }

    private fun ChatMessage.toTrace() = ToolTrace("fm1_status", "{}", "ok")

    @Test fun sessionRoundtripKeepsMessagesTracesAndSummary() {
        val dir = scratchDir("store")
        try {
            val store = AssistantSessionStore(dir)
            val now = 1_700_000_000_000L
            val s = store.newSession(now)
            assertTrue(s.id.startsWith("session_${now}_"), s.id)
            assertTrue(Regex("session_\\d+_[0-9a-f]{8}").matches(s.id), s.id)
            assertEquals("New chat", s.title)

            val full = s.copy(
                title = "Что на экране?",
                updatedAt = now + 5,
                summary = "Пользователь интересовался экраном LOOM-8.",
                summarizedUpTo = 3,
                summaryUpdatedAt = now + 6,
                messages = listOf(
                    ChatMessage("user", "Что на экране?", now + 1),
                    ChatMessage("assistant", "Сейчас открыт Steps", now + 2, listOf(ChatMessage("x", "y", 0).toTrace())),
                ),
            )
            store.save(full)
            // Atomic write: no .tmp left behind.
            assertTrue(dir.listFiles()!!.none { it.extension == "tmp" }, "tmp file must be renamed away")

            val loaded = store.load(full.id)
            assertEquals(full, loaded)

            val meta = store.list().single()
            assertEquals(full.id, meta.id)
            assertEquals("Что на экране?", meta.title)
            assertEquals(full.updatedAt, meta.updatedAt)
            assertEquals(2, meta.messageCount)
            assertTrue(meta.summaryPreview.startsWith("Пользователь интересовался"))

            store.delete(full.id)
            assertNull(store.load(full.id))
            assertTrue(store.list().isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun listIsNewestFirstAndDamagedFilesAreSkipped() {
        val dir = scratchDir("list")
        try {
            val store = AssistantSessionStore(dir)
            store.save(ChatSession(id = "session_1_aaaa", title = "old", createdAt = 1, updatedAt = 100, messages = listOf(ChatMessage("user", "hi", 1))))
            store.save(ChatSession(id = "session_2_bbbb", title = "new", createdAt = 2, updatedAt = 200, messages = listOf(ChatMessage("user", "yo", 2), ChatMessage("assistant", "ok", 3))))
            File(dir, "session_bad_cccc.json").writeText("{ this is not json")
            File(dir, "notes.txt").writeText("ignored")

            val ids = store.list().map { it.id }
            assertEquals(listOf("session_2_bbbb", "session_1_aaaa"), ids)
            assertNull(store.load("session_bad_cccc"), "a damaged file reads as a missing session")
            assertNull(store.load("session_a_bbbb"), "unknown session")
            assertNull(store.load("../../etc/passwd"), "ids outside the directory are refused")
        } finally { dir.deleteRecursively() }
    }

    @Test fun titleIsTheFirstFortyEightCharactersOfTheFirstUserMessage() {
        val long = "Покажи, что сейчас на экране FM-1, и объясни, что означают ручки K1, K2, K3 и K4"
        val title = AssistantSession.titleFor(long)
        assertEquals(48, title.length)
        assertTrue(long.startsWith(title))
        assertEquals("New chat", AssistantSession.titleFor("   "))
        assertEquals("коротко", AssistantSession.titleFor("  коротко  "))
        assertEquals(
            "первый вопрос",
            AssistantSession.titleOf(listOf(ChatMessage("assistant", "hi"), ChatMessage("user", "первый вопрос"), ChatMessage("user", "второй"))),
        )
        assertEquals("New chat", AssistantSession.titleOf(emptyList()))
    }

    @Test fun settingsResolveBlanksToRouterAiDefaults() {
        val s = AssistantSettings().resolved()
        assertEquals("https://routerai.ru/api/v1", s.endpoint)
        assertEquals("~deepseek/deepseek-v4-flash-latest", s.model)
        assertEquals("", s.apiKey)
        val custom = AssistantSettings(endpoint = " ", apiKey = " k ", model = "", systemPrompt = " p ").resolved()
        assertEquals(Tutor.DEFAULT_ENDPOINT, custom.endpoint)
        assertEquals(Tutor.DEFAULT_MODEL, custom.model)
        assertEquals("k", custom.apiKey)
        assertEquals("p", custom.systemPrompt)
        // Audio model: trimmed, never falls back to the chat/Tutor default; blank stays blank.
        assertEquals("", s.audioModel)
        assertEquals("google/gemini-2.5-flash", AssistantSettings(audioModel = "  google/gemini-2.5-flash  ").resolved().audioModel)
        assertEquals("", AssistantSettings(audioModel = "   ").resolved().audioModel)
        assertNotNull(AssistantSession.titleOf(listOf(ChatMessage("user", "x", 0))))
    }

    @Test fun sessionsCreatedInTheSameMillisecondGetUniqueRandomIds() {
        val dir = scratchDir("ids")
        try {
            val store = AssistantSessionStore(dir)
            val now = 1_700_000_000_000L
            val ids = (0 until 500).map { store.newSession(now).id }
            assertEquals(500, ids.toSet().size, "no collisions in the same millisecond")
            assertTrue(ids.all { Regex("session_${now}_[0-9a-f]{8}").matches(it) }, ids.take(3).toString())
            // An existing file with the generated id would be skipped; create a couple and check they differ.
            val a = store.newSession(now)
            store.save(a)
            val b = store.newSession(now)
            assertTrue(a.id != b.id, "must not reuse an id that is already stored")
        } finally { dir.deleteRecursively() }
    }

    @Test fun summaryMergeKeepsMessagesAppendedWhileSummarizing() {
        val old = ChatSession(
            id = "session_1_aaaa",
            title = "first question",
            createdAt = 1,
            updatedAt = 10,
            summary = "old",
            summarizedUpTo = 2,
            summaryUpdatedAt = 1,
            messages = (0 until 14).map { i -> ChatMessage("user", "m$i", i.toLong()) },
        )
        val summarized = old.copy(summary = "new summary", summarizedUpTo = 6, summaryUpdatedAt = 100)
        // A new turn arrived while the summary call was in flight.
        val latest = old.copy(
            updatedAt = 200,
            summary = "old",
            summaryUpdatedAt = 1,
            messages = old.messages + listOf(ChatMessage("user", "new question", 150), ChatMessage("assistant", "new answer", 160)),
        )
        val merged = mergeSummaryInto(latest, summarized)
        assertNotNull(merged)
        assertEquals(16, merged!!.messages.size, "messages appended meanwhile are kept")
        assertEquals(latest.messages, merged.messages)
        assertEquals("new summary", merged.summary)
        assertEquals(6, merged.summarizedUpTo)
        assertEquals(100, merged.summaryUpdatedAt)
        assertEquals(latest.title, merged.title)
        assertEquals(200, merged.updatedAt)

        // A newer summary already stored is not replaced by an older snapshot.
        val newerLatest = latest.copy(summary = "newer", summaryUpdatedAt = 200)
        assertNull(mergeSummaryInto(newerLatest, summarized))
        // Mismatched ids or non-prefix messages are refused.
        assertNull(mergeSummaryInto(latest.copy(id = "session_2_bbbb"), summarized))
        assertNull(mergeSummaryInto(latest.copy(messages = latest.messages.drop(1)), summarized))
    }
}