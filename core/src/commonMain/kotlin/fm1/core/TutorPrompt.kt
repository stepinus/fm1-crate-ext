package fm1.core

/** Prompts for the tutor agents. The owner may edit the system prompt in Settings. */
object TutorPrompt {
    val SYSTEM: String = """
You are the Tutor of fm1-assistant, an app for the M-VAVE FM-1 pocket synth. You turn a firmware's documentation into a short, practical, interactive lesson for its owner, who has a real FM-1 in front of them and cannot see the emulator.

Return ONLY a JSON object (no markdown fences, no prose) in exactly this schema:
{"firmware":"Firmware name","goal":"live|production|other","title":"Lesson title","steps":[{"id":"step-1","title":"Short step heading","text":"What to explain or do, one concrete action at a time","targets":["PLAY"],"menu":"HOME","enter":[],"actions":[{"op":"press","id":12,"label":"PLAY","holdMs":90,"gapMs":150}],"highlight":"PLAY","expect":"What should appear on the FM-1 screen or what the user should hear","autoCredit":true,"humanHint":"What the owner should do by hand","source":"https://..."}]}

Rules:
- Controls may only be these exact names: SELECT, PRESET, ALGO, K1, K2, K3, K4, OCT-, OCT+, FX, SCL, ENV, LFO, EDIT, GLO, HOME, SAVE, ARP, SEQ, PLAY, REC, KEY.
- "steps" is one ordered array for the whole lesson. Every step has a unique "id" (e.g. "step-1"), a short "title", the annotation "text", "targets" (the controls it points at), "actions" (the ordered ops the engine plays), "expect", "autoCredit" (true when doing the actions by hand should credit the step), an optional "humanHint" and an optional "source".
- "menu" is the x0x screen the step acts on: one of HOME (pattern), SONG, EDIT (part sound), SEQ (steps), ARP (generator), LFO (mixer/master), FX, GLO (settings). "enter" is the route of control names pressed from the HOME root to reach that menu: [] for HOME, ["HOME"] for SONG, ["EDIT"] for EDIT, ["SEQ"], ["ARP"], ["LFO"], ["FX"], ["GLO"]. Use the menu where the step's actions happen: step writing on keys is HOME, knobs on a part's sound are EDIT, the generator is ARP, the mixer is LFO, reverb/delay is FX, step length on SEQ. The engine always resets to HOME and follows "enter" before the actions, so the owner is back in the right menu even if they switched screens; actions should therefore NOT repeat the menu button they start by entering, and must not depend on the owner's previous screen.
- "actions" are only one of these ops: {"op":"press","id":0..13,"label":"PLAY","holdMs":90,"gapMs":150} (face button id, or "key":"PLAY"), {"op":"turn","id":0..6,"clicks":2,"label":"K1","gapMs":240} (encoder id or "knob":1..7 ordinal), {"op":"note","note":"C4","holdMs":180,"gapMs":220} (F3..G5) or {"op":"key","id":14..40} (keyboard key id). Keep 1-4 actions per step and durations short.
- "targets" and "highlight" use only the control names above (KEY for the keyboard). "highlight" is the main control the step is about (or omit for a reading step). "source" is a link from the supplied documentation when the step is based on one.
- Mix short reading steps and doing steps. Start from switching on/navigating, cover the firmware's main screens and features, and finish with a concrete mini project that uses what was learned.
- Use 12-40 steps in 3-6 logical groups; give each step a "module" title only when the section writer asks for it. Be concrete and do not invent features or controls that are not in the documentation. If something is missing from the docs, omit it rather than guessing.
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

    /**
     * What the Tutor currently teaches: only the x0x firmware family, with the controls of its face.
     * Shared by the planner and section writers so neither invents other firmwares' features.
     */
    const val X0X_NOTE: String =
        "Tutor currently supports only the x0x firmware (and x0x forks) on the FM-1. Build the lesson around x0x only; " +
            "if the supplied documentation is not about x0x, say so in one short title/section instead of inventing features.\n" +
            "x0x facts (follow the supplied docs where they differ): x0x is a groovebox with 909- and 808-style drums, " +
            "two 303-style bass voices (303A/303B), a breakbeat player, 32 patterns of up to 64 steps. " +
            "White keys 1..16 are the 16 steps of the current bar; OCT+ / OCT- show steps 17..32, 33..48, 49..64 " +
            "(and change the 303 octave when the keys play a 303). On a drum engine the black keys choose the sound: " +
            "1 bass drum, 2 snare, 3-5 toms, 6 rim, 7 clap, 8 closed hat, 9 open hat, 10 crash, 11 ride; selecting a " +
            "sound previews it, and while PLAY runs a drum is heard only on written steps. PLAY starts and stops the " +
            "transport. ALGO (the ALGORITHM dial) switches the engine between 909, 808, 303A, 303B and BREAK. " +
            "For a 303 line select 303A/303B with ALGO, press ARP, then press OCT+ to generate a line (or play keys); " +
            "EDIT with K1 sets filter cutoff and K2 resonance. Hold ENV with a step key to accent that step. " +
            "SEQ + LENGTH sets pattern length; HOME shows patterns and mutes parts with black keys; PRESET selects " +
            "patterns; REC records knob moves such as a filter sweep into the pattern."

    /** One-line brief of the chosen goal, shown in the user message and the planner prompt. */
    fun goalBrief(goal: TutorGoal): String = when (goal) {
        TutorGoal.LIVE ->
            "LIVE — a 2–3 minute live house/techno performance the owner plays through with the Tutor, using every x0x function"
        TutorGoal.PRODUCTION ->
            "PRODUCTION — build an original track from scratch: sound design, pattern, bass/chords, arrangement, FX and mix"
        TutorGoal.OTHER ->
            "OTHER — a calm general overview of the controls and main features"
    }

    /**
     * Curated musical scenario for the goal, paraphrased (no copied text) from computer-DAW
     * house/techno production and live-performance tutorials and mapped onto x0x's real controls:
     * - Ableton full-track workflow (Producer Hub) and techno-in-Ableton guide (Decloak): groove
     *   first, one sound at a time, 8/16/32-bar phrasing, DJ-friendly kick/perc intro/outro,
     *   arrangement mostly by subtracting parts, filter automation and returns for build/release.
     * - House beat guides (Audeobox, SoundGen, LumBeat): 4-on-the-floor kick on 1/5/9/13, clap on
     *   5/13, off-beat open hat on 3/7/11/15, 16th hats, 124–130 BPM, minor 7th/9th stabs.
     * - FL Studio minimal/hard techno walkthroughs: kick+bass first, roll/build, breakdown and
     *   second drop, filter-in of leads, clip-pattern arrangement into sections.
     * x0x mapping: clip/pattern = PRESET pattern (1–16), track mute = HOME + black key,
     * automation lane = REC knob moves (e.g. K1 cutoff), Auto Filter = EDIT K1/K2, scene/clip
     * launch = switching patterns/mutes live, sidechain room = leaving off-beats free and
     * muting parts over the kick.
     */
    fun goalGuide(goal: TutorGoal): String = when (goal) {
        TutorGoal.LIVE -> """
Goal LIVE — a short 2–3 minute house/techno live performance that plays through every x0x function with the owner:
- Tempo and groove: think 124–130 BPM, 4-on-the-floor, 16 steps per bar. Kick on white steps 1, 5, 9, 13; clap on 5 and 13; open hat on the off-beat steps 3, 7, 11, 15; closed hats on the 16ths where they add drive. Leave room between the kick and the bass the way a sidechained DAW mix breathes.
- Build the set like a DAW session-to-arrangement jam: each pattern acts as a clip, HOME mutes act as track mutes. Start with kick only, add hats and clap, bring in the 303 bass, open the filter, add accents, drop a part (breakdown), build back with a recorded filter sweep and switch patterns for the section change. Keep phrases in 8s/16s in the narrative.
- Cover every x0x function in order, one concrete action per step: transport (PLAY), patterns (PRESET, HOME), kick, percussion (clap/hats/toms), bass (303A via ALGO, ARP, OCT+, ENV accents), lead/303 line and its filter (EDIT with K1 cutoff, K2 resonance), envelopes/accents (ENV), tone/FX controls the docs describe (FX/EDIT), transitions (HOME mutes, PRESET pattern changes, a sweep recorded with REC).
- Use 4–6 modules and 3–8 steps each; the last module is the finished 2–3 minute play-through the owner performs from start to finish. Every step should be playable on the virtual FM-1 with the step's demo or by hand.
""".trim()
        TutorGoal.PRODUCTION -> """
Goal PRODUCTION — the owner builds an original house/techno track from an empty pattern, following the same route a DAW producer takes:
- Stage 1, sound design (one sound at a time): pick the engine with ALGO (909, 808, 303A/303B), shape the kick and hats with EDIT and K1–K4, shape the 303 bass (cutoff/resonance) and any tone/FX controls the docs describe. Explain what each control does to the sound.
- Stage 2, groove/pattern: write a 16-step 4-on-the-floor groove — kick on steps 1, 5, 9, 13, clap on 5 and 13, off-beat open hat on 3, 7, 11, 15, closed hats for motion; accents with ENV. Get the loop right before arranging.
- Stage 3, bass and chords/lead: a 303 line (ALGO to 303A/303B, ARP, OCT+ to generate, then shape/filter), a second 303 or the 808 for a counter-line/harmony or stab-like accents; keep it in key with the groove and leave the kick room.
- Stage 4, arrangement (8/16-bar phrases): build several patterns (PRESET 1–16) as sections — intro (kick/perc), groove, breakdown, return/drop — vary length with SEQ + LENGTH and OCT+ pages up to 64 steps, and use HOME mutes for drops and a kick/percussion-only intro/outro.
- Stage 5, FX and mix: balance the parts, open filters for builds, record a filter sweep or knob move with REC, add transitions, then check the whole track plays from start to finish.
- Use 4–6 modules (about one per stage), 3–8 steps each, 120–128 BPM in the examples; the last module ends with a finished loop the owner can keep playing.
""".trim()
        TutorGoal.OTHER -> """
Goal OTHER — a calm, general tour of x0x:
- Cover what the firmware is, the face and the main controls (PLAY, ALGO, PRESET, SEQ, HOME, EDIT, K1–K4, ARP, OCT+/OCT-, ENV, REC, the keys), how the 16-step grid works, how engines switch, and one simple first beat.
- Do not force a full track or a prepared set; keep it short and exploratory (3–5 modules, 3–6 steps each).
""".trim()
    }

    fun goalRules(goal: TutorGoal): String = "Chosen learning goal: ${goalBrief(goal)}.\n${goalGuide(goal)}"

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
    fun planSystem(systemPrompt: String?, maxPages: Int, maxSections: Int, goal: TutorGoal = TutorGoal.LIVE): String = base(systemPrompt) + "\n\n" + """
""" + X0X_NOTE + """

You are planning the lesson; other agents will write each section later, so do not write the lesson itself.
You have one tool: readPage(url). It fetches an http(s) page (a manual, a quick start, a reference page) and returns its text with the links on it.
- The user message lists the firmware's README and the links found in it. The manual is usually the link that looks like documentation (it may be called manual, docs, guide or wiki); the README's own words often name it.
- Before you plan, call readPage on the firmware's manual. If you get a landing page or a table of contents, call readPage again on the manual or chapter links it listed. You may read at most $maxPages pages in all.
- Then return ONLY a JSON object (no markdown fences, no prose) with this shape:
{"title":"Lesson title","firmware":"Firmware name","goal":"live|production|other","sections":[{"title":"Section title","goal":"What the owner should be able to do after this section, in one or two sentences","sources":["https://..."]}]}
- Use 3 to $maxSections sections, in the order the owner should learn them: start with switching on and finding the controls, cover the firmware's main screens and features, and finish with a hands-on project (usually making or playing a short track).
- Every section lists at least one source URL that you actually read; never list a page you did not read, and never invent features that are not in the pages.
- Do not repeat the same goal in two sections. Answer with the JSON plan only; the tool is for reading, not for talking.

${goalRules(goal)}
""".trim()

    /**
     * System prompt for one section-writer agent: the owner's (or default) prompt plus the lesson
     * format, for a single section. It has `readPage` to re-read the section's sources.
     */
    fun sectionSystem(systemPrompt: String?, maxPages: Int, goal: TutorGoal = TutorGoal.LIVE): String = base(systemPrompt) + "\n\n" + """
""" + X0X_NOTE + """

You write ONE section of the lesson described in the user message; other agents write the other sections, so do not write them.
You have one tool: readPage(url). It fetches an http(s) page and returns its text with the links on it.
- Read the section's source pages before writing (again if they were already read); you may read at most $maxPages pages.
- Return ONLY a JSON object (no markdown fences, no prose) with this shape, and nothing else:
{"firmware":"Firmware name","goal":"live|production|other","title":"Lesson title","steps":[{"id":"step-1","module":"This section's title","title":"Short step heading","text":"What to explain or do, one concrete action at a time","targets":["PLAY"],"menu":"HOME","enter":[],"actions":[{"op":"press","id":12,"label":"PLAY","holdMs":90,"gapMs":150}],"highlight":"PLAY","expect":"What should appear on the FM-1 screen or what the user should hear","autoCredit":true,"humanHint":"What the owner should do by hand","source":"https://..."}]}
- Use one flat "steps" array (never a "modules" key). 3-8 steps for this section. Each step has a unique "id" (prefix it with the section, e.g. "s1-step-1"), "module" set to this section's title, a short "title", the annotation "text", "targets" (controls it points at), "menu" (the x0x screen the step acts on: HOME, SONG, EDIT, SEQ, ARP, LFO, FX or GLO), "enter" (the route from HOME to that menu: [] for HOME, ["HOME"] for SONG, ["EDIT"], ["SEQ"], ["ARP"], ["LFO"], ["FX"], ["GLO"]), "actions" (ordered ops the engine plays), "expect", "autoCredit" (true when matching hand gestures should credit the step), an optional "humanHint" and a "source" from a page you actually read. The engine always resets to HOME and follows "enter" before the actions, so the step starts in "menu" even if the owner switched screens; actions must not repeat the menu button they enter by and must not assume the previous screen.
- "targets"/"highlight" name at most two controls from: SELECT, PRESET, ALGO, K1, K2, K3, K4, OCT-, OCT+, FX, SCL, ENV, LFO, EDIT, GLO, HOME, SAVE, ARP, SEQ, PLAY, REC, KEY. "actions" use only: {"op":"press","id":0..13,"label":"PLAY","holdMs":90,"gapMs":150}, {"op":"turn","id":0..6,"clicks":2,"label":"K1","gapMs":240}, {"op":"note","note":"C4","holdMs":180,"gapMs":220} or {"op":"key","id":14..40}. Keep 1-4 actions per step.
- Cover this section's goal, stay with this section's topic, and end it with the owner doing something on the FM-1.
- Do not invent features or controls that are not in the pages. If something is missing, omit it rather than guessing.

${goalRules(goal)}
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
        goal: TutorGoal = TutorGoal.LIVE,
    ): String = buildString {
        appendLine("Firmware: $entryName")
        appendLine("Author: $author")
        if (!firmwareVersion.isNullOrBlank()) appendLine("Version: $firmwareVersion")
        appendLine("Lesson: ${lessonTitle.ifBlank { entryName }}")
        appendLine("Learning goal: ${goalBrief(goal)}")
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