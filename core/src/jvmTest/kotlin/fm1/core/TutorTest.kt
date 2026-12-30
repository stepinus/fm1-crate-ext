package fm1.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TutorTest {
    @Test fun normalizesControlSpellings() {
        assertEquals("PLAY", Tutor.normalizeControl("button:PLAY"))
        assertEquals("PLAY", Tutor.normalizeControl(" play "))
        assertEquals("K3", Tutor.normalizeControl("knob 3"))
        assertEquals("K3", Tutor.normalizeControl("K3"))
        assertEquals("OCT-", Tutor.normalizeControl("OCT−"))
        assertEquals("KEY", Tutor.normalizeControl("keys"))
        assertEquals(null, Tutor.normalizeControl("NOPE"))
        assertEquals(null, Tutor.normalizeControl(null))
    }

    @Test fun parsesFencedJsonAndDropsUnknownControls() {
        val raw = """
            ```json
            {"title":"First steps","firmware":"Demo","modules":[{"title":"Start","steps":[
              {"text":"Press play","highlight":"button:PLAY","demo":[{"key":"PLAY","down":true},{"key":"ALIEN"}],"expect":"A note"},
              {"text":"  ","highlight":"PLAY"},
              {"text":"Turn the knob","highlight":"knob 3","demo":[{"turn":3,"clicks":99},{"turn":9}]}
            ]}]}
            ```
        """.trimIndent()
        val c = Tutor.sanitize(Tutor.parse(raw), now = 42)
        assertEquals("First steps", c.title)
        assertEquals(42, c.generatedAt)
        assertEquals(2, c.stepCount)
        assertEquals("PLAY", c.modules[0].steps[0].highlight)
        assertEquals(1, c.modules[0].steps[0].demo.size)
        assertEquals("K3", c.modules[0].steps[1].highlight)
        // click count is clamped and an out-of-range knob is dropped
        assertEquals(8, c.modules[0].steps[1].demo.single().clicks)
    }

    @Test fun rejectsProseWithoutJson() {
        assertFailsWith<IllegalArgumentException> { Tutor.parse("I cannot make a lesson") }
    }

    @Test fun promptKeepsDocumentationAndLinks() {
        val p = TutorPrompt.user("Demo", "Maker", "1.0", "README body", "Manual body", listOf("https://example.com/a"))
        assertTrue("README body" in p)
        assertTrue("Manual body" in p)
        assertTrue("https://example.com/a" in p)
        assertTrue("Demo" in p)
    }

    @Test fun manualLinksSkipSocialAndOwnRepo() {
        val links = TutorManual.links("see [docs](https://example.com/docs) and [yt](https://youtube.com/watch?v=1) and [own](https://github.com/me/repo/blob/main/x.md)", "me/repo")
        assertEquals(listOf("https://example.com/docs"), links)
    }

    @Test fun chatUrlAppendsOnlyOnce() {
        assertEquals("https://api.openai.com/v1/chat/completions", TutorApi.chatUrl("https://api.openai.com/v1/"))
        assertEquals("https://api.openai.com/v1/chat/completions", TutorApi.chatUrl("https://api.openai.com/v1/chat/completions"))
    }
}
