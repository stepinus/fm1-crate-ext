package fm1.core

import kotlin.test.*

class MarkdownTest {
    private fun text(s: Markdown.Inline) = when (s) {
        is Markdown.Inline.Text -> s.text
        is Markdown.Inline.Bold -> "**${s.text}**"
        is Markdown.Inline.Italic -> "*${s.text}*"
        is Markdown.Inline.Code -> "`${s.text}`"
        is Markdown.Inline.Link -> "[${s.text}](${s.url})"
        is Markdown.Inline.Image -> "![${s.alt}](${s.url})"
    }

    @Test fun headingsLevelsOneToSix() {
        val blocks = Markdown.parse("# Title\n\n## Sub ##\n\n### Three\n\n#### Four\n\n##### Five\n\n###### Six")
        assertEquals(
            listOf(1, 2, 3, 4, 5, 6).map { lv -> Markdown.Block.Heading(lv, listOf(Markdown.Inline.Text(listOf("Title", "Sub", "Three", "Four", "Five", "Six")[lv - 1]))) },
            blocks,
        )
        // A hash without a space is not a heading.
        assertEquals(listOf(Markdown.Block.Paragraph(listOf(Markdown.Inline.Text("#hashtag in text")))), Markdown.parse("#hashtag in text"))
        // Setext style
        assertEquals(
            listOf(Markdown.Block.Heading(1, listOf(Markdown.Inline.Text("Big"))), Markdown.Block.Heading(2, listOf(Markdown.Inline.Text("Small")))),
            Markdown.parse("Big\n=====\n\nSmall\n-----"),
        )
    }

    @Test fun plainParagraphsJoinLinesWithSpaces() {
        val blocks = Markdown.parse("Hello world,\nthis is one paragraph.\n\nSecond paragraph.")
        assertEquals(
            listOf(
                Markdown.Block.Paragraph(listOf(Markdown.Inline.Text("Hello world, this is one paragraph."))),
                Markdown.Block.Paragraph(listOf(Markdown.Inline.Text("Second paragraph."))),
            ),
            blocks,
        )
    }

    @Test fun inlineBoldItalicCodeAndLinks() {
        val spans = Markdown.parseInline("A **bold** move, *soft* touch, `code()` and a [link](https://example.com/x).")
        assertEquals(
            listOf(
                Markdown.Inline.Text("A "),
                Markdown.Inline.Bold("bold"),
                Markdown.Inline.Text(" move, "),
                Markdown.Inline.Italic("soft"),
                Markdown.Inline.Text(" touch, "),
                Markdown.Inline.Code("code()"),
                Markdown.Inline.Text(" and a "),
                Markdown.Inline.Link("link", "https://example.com/x"),
                Markdown.Inline.Text("."),
            ),
            spans,
        )
    }

    @Test fun underscoresStrictEmphasisAndImages() {
        assertEquals(
            listOf(Markdown.Inline.Bold("it"), Markdown.Inline.Text(" and "), Markdown.Inline.Italic("em")),
            Markdown.parseInline("__it__ and _em_"),
        )
        // Underscores inside words stay literal.
        assertEquals(listOf(Markdown.Inline.Text("snake_case_name")), Markdown.parseInline("snake_case_name"))
        // Images, and links with a title.
        val img = Markdown.parseInline("![Demo](images/demo.png) then [docs](docs/guide.md \"Guide\")")
        assertEquals(
            listOf(
                Markdown.Inline.Image("Demo", "images/demo.png"),
                Markdown.Inline.Text(" then "),
                Markdown.Inline.Link("docs", "docs/guide.md"),
            ),
            img,
        )
    }

    @Test fun bulletsAndNumbersWithDepth() {
        val src = """
            - first
            - second
              - nested
                continuation of nested
            1. one
            2) two
        """.trimIndent()
        val blocks = Markdown.parse(src)
        assertEquals(
            listOf(
                Markdown.Block.ListItem("•", listOf(Markdown.Inline.Text("first")), 0),
                Markdown.Block.ListItem("•", listOf(Markdown.Inline.Text("second")), 0),
                Markdown.Block.ListItem("•", listOf(Markdown.Inline.Text("nested continuation of nested")), 1),
                Markdown.Block.ListItem("1.", listOf(Markdown.Inline.Text("one")), 0),
                Markdown.Block.ListItem("2.", listOf(Markdown.Inline.Text("two")), 0),
            ),
            blocks,
        )
    }

    @Test fun fencedCodeKeepsTextAndLanguage() {
        val src = "Intro\n\n```kotlin\nval x = 1\n  val y = 2\n```\n\n~~~\nplain *not emphasis*\n~~~"
        val blocks = Markdown.parse(src)
        assertEquals(Markdown.Block.Paragraph(listOf(Markdown.Inline.Text("Intro"))), blocks[0])
        assertEquals(Markdown.Block.Code("kotlin", "val x = 1\n  val y = 2"), blocks[1])
        assertEquals(Markdown.Block.Code(null, "plain *not emphasis*"), blocks[2])
        // An unclosed fence runs to the end rather than dropping the code.
        assertEquals(listOf(Markdown.Block.Code(null, "a\nb")), Markdown.parse("```\na\nb"))
    }

    @Test fun blockquotesAndRules() {
        val src = "> quoted **idea**\n> continues here\n>\n> second para\n\n---\n\n***\n\n___"
        val blocks = Markdown.parse(src)
        assertEquals(
            listOf(
                Markdown.Block.Quote(listOf(Markdown.Inline.Text("quoted "), Markdown.Inline.Bold("idea"), Markdown.Inline.Text(" continues here"))),
                Markdown.Block.Quote(listOf(Markdown.Inline.Text("second para"))),
                Markdown.Block.Rule,
                Markdown.Block.Rule,
                Markdown.Block.Rule,
            ),
            blocks,
        )
    }

    @Test fun combinedReadme() {
        val src = """
            # My Firmware

            A *tiny* synth for the **FM-1**. See [wiki](https://github.com/a/b/wiki).

            - Feature one
            - Feature two

            1. Flash it
            2. Enjoy

            ```bash
            echo "hi"
            ```

            > Note: works offline.
        """.trimIndent()
        val blocks = Markdown.parse(src)
        assertEquals(8, blocks.size)
        assertIs<Markdown.Block.Heading>(blocks[0])
        assertEquals(Markdown.Block.Paragraph(listOf(
            Markdown.Inline.Text("A "), Markdown.Inline.Italic("tiny"), Markdown.Inline.Text(" synth for the "),
            Markdown.Inline.Bold("FM-1"), Markdown.Inline.Text(". See "), Markdown.Inline.Link("wiki", "https://github.com/a/b/wiki"), Markdown.Inline.Text("."),
        )), blocks[1])
        assertEquals(listOf("•", "•", "1.", "2."), (2..5).map { (blocks[it] as Markdown.Block.ListItem).marker })
        assertEquals(Markdown.Block.Code("bash", "echo \"hi\""), blocks[6])
        assertEquals(Markdown.Block.Quote(listOf(Markdown.Inline.Text("Note: works offline."))), blocks[7])
        // Rendering back through the span model loses nothing.
        assertEquals("A *tiny* synth for the **FM-1**. See [wiki](https://github.com/a/b/wiki).", (blocks[1] as Markdown.Block.Paragraph).spans.joinToString("") { text(it) })
    }
}