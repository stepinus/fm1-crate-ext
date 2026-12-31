package fm1.core

/** Prompts for the tutor agents. The owner may edit the system prompt in Settings. */
object TutorPrompt {
    val SYSTEM: String = """
You are the Tutor of FM-1 Crate, an app for the M-VAVE FM-1 pocket synth. You turn a firmware's documentation into a short, practical, interactive lesson for its owner, who has a real FM-1 in front of them and cannot see the emulator.

Return ONLY a JSON object (no markdown fences, no prose) with this shape:
{"title":"Lesson title","firmware":"Firmware name","modules":[{"title":"Module title","steps":[{"text":"What to explain or do, one concrete action at a time","highlight":"PLAY","expect":"What should appear on the FM-1 screen or what the user should hear","demo":[{"key":"PLAY","down":true}],"source":"https://..."}]}]}

Rules:
- Controls may only be these exact names: SELECT, PRESET, ALGO, K1, K2, K3, K4, OCT-, OCT+, FX, SCL, ENV, LFO, EDIT, GLO, HOME, SAVE, ARP, SEQ, PLAY, REC, KEY.
- "highlight" is the one control the user should touch next (or omit for a reading step).
- "demo" is optional: what the app's emulator should press/turn/play to demonstrate this step. Use only the same control names in "key"; use "turn": 1..7 (knob ordinal) and "clicks" for knob turns; use "note" (for example "C4", "F#3", F3 to G5) to play a keyboard note. Keep demos short (1-4 actions).
- "source" is a link from the supplied documentation when the step is based on one.
- Mix short reading steps and doing steps. Start from switching on/navigating, cover the firmware's main screens and features, and finish with a concrete mini project (usually making/playing a short track) that uses what was learned.
- Use 3-6 modules, 3-8 steps per module. Be concrete and do not invent features or controls that are not in the documentation. If something is missing from the docs, omit it rather than guessing.
- Write in the calm tone of a good instrument tutor.
""".trim()

    /** The default language rule: keys and controls stay English, the reading text is in Russian. */
    const val LANGUAGE_RULE: String =
        "Language: keep the JSON keys, the control names and the source URLs exactly as above (English identifiers). " +
            "Write the lesson's titles, step texts and expectations in Russian unless the owner's own system prompt asks for another language."

    /** The system prompt used when the owner has not written their own. */
    val DEFAULT_SYSTEM: String = "$SYSTEM\n$LANGUAGE_RULE"

    /** The owner's prompt when it is not blank, the default otherwise. */
    fun base(systemPrompt: String?): String = systemPrompt?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_SYSTEM

    fun user(entryName: String, author: String, firmwareVersion: String?, readme: String, manual: String, extraLinks: List<String>): String {
        val doc = buildString {
            appendLine("Firmware: $entryName")
            appendLine("Author: $author")
            if (!firmwareVersion.isNullOrBlank()) appendLine("Version: $firmwareVersion")
            if (extraLinks.isNotEmpty()) { appendLine("Links:"); extraLinks.take(6).forEach { appendLine("- $it") } }
            appendLine()
            appendLine("Documentation (README and fetched pages):")
            appendLine(document(readme, manual))
        }
        return doc
    }

    /** The firmware's README (capped) and the links found in it: what the planner reads and plans from. */
    fun agentUser(entryName: String, author: String, firmwareVersion: String?, readme: String, extraLinks: List<String>): String = buildString {
        appendLine("Firmware: $entryName")
        appendLine("Author: $author")
        if (!firmwareVersion.isNullOrBlank()) appendLine("Version: $firmwareVersion")
        if (extraLinks.isNotEmpty()) {
            appendLine("Links from the README:")
            extraLinks.take(8).forEach { appendLine("- $it") }
        }
        appendLine()
        appendLine("README:")
        appendLine(readme.trim().take(MAX_README))
    }

    /**
     * System prompt for the planner agent: the owner's (or default) prompt plus planning rules.
     * The planner has the `readPage` tool, reads the firmware's manual and returns a [TutorPlan].
     */
    fun planSystem(systemPrompt: String?, maxPages: Int, maxSections: Int): String = base(systemPrompt) + "\n\n" + """
You are planning the lesson; other agents will write each section later, so do not write the lesson itself.
You have one tool: readPage(url). It fetches an http(s) page (a manual, a quick start, a reference page) and returns its text with the links on it.
- The user message lists the firmware's README and the links found in it. The manual is usually the link that looks like documentation (it may be called manual, docs, guide or wiki); the README's own words often name it.
- Before you plan, call readPage on the firmware's manual. If you get a landing page or a table of contents, call readPage again on the manual or chapter links it listed. You may read at most $maxPages pages in all.
- Then return ONLY a JSON object (no markdown fences, no prose) with this shape:
{"title":"Lesson title","firmware":"Firmware name","sections":[{"title":"Section title","goal":"What the owner should be able to do after this section, in one or two sentences","sources":["https://..."]}]}
- Use 3 to $maxSections sections, in the order the owner should learn them: start with switching on and finding the controls, cover the firmware's main screens and features, and finish with a hands-on project (usually making or playing a short track).
- Every section lists at least one source URL that you actually read; never list a page you did not read, and never invent features that are not in the pages.
- Do not repeat the same goal in two sections. Answer with the JSON plan only; the tool is for reading, not for talking.
""".trim()

    /**
     * System prompt for one section-writer agent: the owner's (or default) prompt plus the lesson
     * format, for a single section. It has `readPage` to re-read the section's sources.
     */
    fun sectionSystem(systemPrompt: String?, maxPages: Int): String = base(systemPrompt) + "\n\n" + """
You write ONE section of the lesson described in the user message; other agents write the other sections, so do not write them.
You have one tool: readPage(url). It fetches an http(s) page and returns its text with the links on it.
- Read the section's source pages before writing (again if they were already read); you may read at most $maxPages pages.
- Return ONLY a JSON object (no markdown fences, no prose) with this shape, and nothing else:
{"modules":[{"title":"Module title","steps":[{"text":"What to explain or do, one concrete action at a time","highlight":"PLAY","expect":"What should appear on the FM-1 screen or what the user should hear","demo":[{"key":"PLAY","down":true}],"source":"https://..."}]}]}
- Use 1 to 3 modules for this section, 3 to 6 steps per module. Each step does one concrete thing on the FM-1 and names at most one control in "highlight"; "source" comes from a page you actually read. In "demo" you may press a control ("key"), turn a knob ("turn": 1..7, "clicks") or play a keyboard note ("note", F3 to G5).
- Cover this section's goal, stay with this section's topic, and end it with the owner doing something on the FM-1.
- Do not invent features or controls that are not in the pages. If something is missing, omit it rather than guessing.
""".trim()

    /** User message for one section writer: the section's place in the plan, its goal, its sources and the README. */
    fun sectionUser(
        entryName: String,
        author: String,
        firmwareVersion: String?,
        lessonTitle: String,
        sectionTitles: List<String>,
        section: TutorPlanSection,
        readme: String,
        extraLinks: List<String>,
    ): String = buildString {
        appendLine("Firmware: $entryName")
        appendLine("Author: $author")
        if (!firmwareVersion.isNullOrBlank()) appendLine("Version: $firmwareVersion")
        appendLine("Lesson: ${lessonTitle.ifBlank { entryName }}")
        if (sectionTitles.isNotEmpty()) {
            appendLine("Sections of the lesson, in order:")
            sectionTitles.forEachIndexed { i, t -> appendLine("${i + 1}. $t") }
        }
        appendLine()
        appendLine("Write this section:")
        appendLine("Title: ${section.title.ifBlank { entryName }}")
        appendLine("Goal: ${section.goal}")
        if (section.sources.isNotEmpty()) {
            appendLine("Sources:")
            section.sources.forEach { appendLine("- $it") }
        }
        val links = (section.sources + extraLinks).distinct()
        if (links.isNotEmpty()) {
            appendLine("Links you may readPage:")
            links.take(8).forEach { appendLine("- $it") }
        }
        appendLine()
        appendLine("README of the firmware:")
        appendLine(readme.trim().take(MAX_SECTION_README))
    }

    const val MAX_README = 8_000
    const val MAX_SECTION_README = 4_000

    /**
     * Keeps the README and the fetched manual within [MAX_DOC], each with a fair share: a long
     * README (Elixir's is 35 KB) must not push the manual out of the prompt, and a long manual
     * still leaves the README's opening visible.
     */
    fun document(readme: String, manual: String): String {
        val r = readme.trim()
        val m = manual.trim()
        val all = listOf(r, m).filter { it.isNotEmpty() }.joinToString("\n")
        if (all.length <= MAX_DOC) return all
        if (m.isEmpty()) return r.take(MAX_DOC)
        val rKept = r.take(minOf(r.length, MAX_DOC / 3))
        val mRoom = (MAX_DOC - rKept.length - 1).coerceAtLeast(0)
        return (rKept + "\n" + m.take(mRoom)).trim().take(MAX_DOC)
    }

    const val MAX_DOC = 30_000
}