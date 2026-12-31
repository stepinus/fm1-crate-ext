package fm1.core

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Auto-summarization: thresholds, the last 8 messages stay verbatim, failures fall back deterministically. */
class AssistantSummaryTest {
    private fun msgs(n: Int, text: String = "x"): List<ChatMessage> = (0 until n).map { i ->
        ChatMessage(if (i % 2 == 0) "user" else "assistant", "$text$i", i.toLong())
    }

    @Test fun triggerIsTwelveUncoveredMessagesOrTwelveThousandCharacters() {
        // messages.size - 1 - summarizedUpTo >= 12
        assertTrue(AssistantSummarizer.due(msgs(13), 0))
        assertTrue(!AssistantSummarizer.due(msgs(12), 0), "12 messages: only 11 uncovered after the newest")
        assertTrue(!AssistantSummarizer.due(msgs(13), 1), "one more covered")
        assertTrue(AssistantSummarizer.due(msgs(20), 7))
        assertTrue(AssistantSummarizer.due(msgs(60), 47))

        // More than 12 000 characters of uncovered messages, even with few messages.
        val big = msgs(3, "a".repeat(4099)) // 3 x 4100 = 12 300 chars
        assertTrue(AssistantSummarizer.due(big, 0))
        val big2 = msgs(3, "a".repeat(3999)) // 3 x 4000 = exactly 12 000: not over the threshold
        assertTrue(!AssistantSummarizer.due(big2, 0))
        // Already summarized characters do not count.
        val mostlyCovered = msgs(3, "a".repeat(3999))
        assertTrue(!AssistantSummarizer.due(mostlyCovered, 3))
    }

    @Test fun summariesEverythingExceptTheNewestEightAndKeepsFullHistory() = runBlocking {
        val messages = (0 until 15).map { i -> ChatMessage(if (i % 2 == 0) "user" else "assistant", "message-$i", i.toLong()) }
        val session = ChatSession(id = "session_1_aaaa", title = "t", createdAt = 1, updatedAt = 2, messages = messages)
        assertEquals(7, AssistantSummarizer.summarizeUntil(messages), "15 - 8 = 7 messages are folded")
        var seenSystem = ""
        var seenUser = ""
        val updated = AssistantSummarizer.maybeSummarize(session, now = 99) { system, user ->
            seenSystem = system; seenUser = user
            "SUMMARY: владелец просил показать экран"
        }
        assertNotNull(updated)
        assertEquals("SUMMARY: владелец просил показать экран", updated!!.summary)
        assertEquals(7, updated.summarizedUpTo)
        assertEquals(99, updated.summaryUpdatedAt)
        assertEquals(messages, updated.messages, "full history is never deleted")
        assertTrue(seenSystem.contains("резюме") || seenSystem.contains("Сожми") || seenSystem.contains("1200"))
        assertTrue(seenUser.contains("message-0") && seenUser.contains("message-6"))
        assertTrue(!seenUser.contains("message-7"), "the newest 8 stay verbatim: ${seenUser.take(200)}")
        assertTrue(!seenUser.contains("message-14"))
        // The next call without 12 more uncovered messages is a no-op.
        assertNull(AssistantSummarizer.maybeSummarize(updated, now = 100) { _, _ -> "x" })
    }

    @Test fun existingSummaryIsPassedAlongAndResultIsCapped() = runBlocking {
        val messages = msgs(14)
        val session = ChatSession(id = "session_1_aaaa", messages = messages, summary = "OLD SUMMARY", summarizedUpTo = 0)
        var seen = ""
        val updated = AssistantSummarizer.maybeSummarize(session, now = 5) { _, user -> seen = user; "y".repeat(5000) }
        assertTrue(seen.contains("OLD SUMMARY"), seen.take(200))
        assertEquals(AssistantSummarizer.MAX_SUMMARY_CHARS, updated!!.summary.length)
        assertEquals(6, updated.summarizedUpTo, "14 - 8 = 6")
    }

    @Test fun failedModelCallUsesDeterministicFallbackAndStillMovesThePointer() = runBlocking {
        val messages = (0 until 14).map { i -> ChatMessage("user", "long message $i " + "z".repeat(300), i.toLong()) }
        val session = ChatSession(id = "session_1_aaaa", messages = messages)

        val nullAnswer = AssistantSummarizer.maybeSummarize(session, now = 7) { _, _ -> null }
        assertNotNull(nullAnswer)
        assertTrue(nullAnswer!!.summary.startsWith(AssistantSummarizer.FALLBACK_MARK))
        assertTrue(nullAnswer.summary.contains("user: long message 0"))
        assertEquals(6, nullAnswer.summarizedUpTo, "the pointer moves even without a model")
        assertEquals(7, nullAnswer.summaryUpdatedAt)
        assertEquals(messages, nullAnswer.messages)

        val thrown = AssistantSummarizer.maybeSummarize(session, now = 8) { _, _ -> error("network down") }
        assertNotNull(thrown)
        assertTrue(thrown!!.summary.startsWith(AssistantSummarizer.FALLBACK_MARK))
        assertEquals(6, thrown.summarizedUpTo)

        // The fallback truncates each message to its first 160 characters and stays bounded.
        assertEquals(AssistantSummarizer.fallback(messages.take(6)), nullAnswer.summary)
        assertTrue(nullAnswer.summary.length <= AssistantSummarizer.FALLBACK_MARK.length + 1 + AssistantSummarizer.MAX_SUMMARY_CHARS)
        assertTrue(!nullAnswer.summary.contains("z".repeat(200)), "only 160 characters per message")
    }
}