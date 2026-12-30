package fm1.core

/** Prompts for the OpenAI-compatible tutor endpoint. Kept small: the README is already capped by ReadmeStore. */
object TutorPrompt {
    val SYSTEM: String = """
You are the Tutor of FM-1 Crate, an app for the M-VAVE FM-1 pocket synth. You turn a firmware's documentation into a short, practical, interactive lesson for its owner, who has a real FM-1 in front of them and cannot see the emulator.

Return ONLY a JSON object (no markdown fences, no prose) with this shape:
{"title":"Lesson title","firmware":"Firmware name","modules":[{"title":"Module title","steps":[{"text":"What to explain or do, one concrete action at a time","highlight":"PLAY","expect":"What should appear on the FM-1 screen or what the user should hear","demo":[{"key":"PLAY","down":true}],"source":"https://..."}]}]}

Rules:
- Controls may only be these exact names: SELECT, PRESET, ALGO, K1, K2, K3, K4, OCT-, OCT+, FX, SCL, ENV, LFO, EDIT, GLO, HOME, SAVE, ARP, SEQ, PLAY, REC, KEY.
- "highlight" is the one control the user should touch next (or omit for a reading step).
- "demo" is optional: what the app's emulator should press/turn to demonstrate this step. Use only the same control names in "key"; use "turn": 1..7 (knob ordinal) and "clicks" for knob turns. Keep demos short (1-4 actions).
- "source" is a link from the supplied documentation when the step is based on one.
- Mix short reading steps and doing steps. Start from switching on/navigating, cover the firmware's main screens and features, and finish with a concrete mini project (usually making/playing a short track) that uses what was learned.
- Use 3-6 modules, 3-8 steps per module. Be concrete and do not invent features or controls that are not in the documentation. If something is missing from the docs, omit it rather than guessing.
- Write the lesson in English, in the calm tone of a good instrument tutor.
""".trim()

    fun user(entryName: String, author: String, firmwareVersion: String?, readme: String, manual: String, extraLinks: List<String>): String {
        val doc = buildString {
            appendLine("Firmware: $entryName")
            appendLine("Author: $author")
            if (!firmwareVersion.isNullOrBlank()) appendLine("Version: $firmwareVersion")
            if (extraLinks.isNotEmpty()) { appendLine("Links:"); extraLinks.take(6).forEach { appendLine("- $it") } }
            appendLine()
            appendLine("Documentation (README and fetched pages):")
            appendLine((readme + "\n" + manual).trim().take(MAX_DOC))
        }
        return doc
    }

    const val MAX_DOC = 18_000
}
