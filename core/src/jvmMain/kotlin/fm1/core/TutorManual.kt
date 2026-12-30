package fm1.core

/** Collects a little extra documentation from links in a README (bounded, best effort). */
object TutorManual {
    private val link = Regex("\\[[^\\]]*\\]\\((https?://[^)\\s]+)\\)")
    private val skip = listOf("youtube.com", "youtu.be", "twitter.com", "x.com", "instagram.com", "discord.gg", "patreon.com", "ko-fi.com", "buymeacoffee.com", "github.com/sponsors")

    fun links(readme: String, repo: String?, limit: Int = 6): List<String> {
        val own = repo?.lowercase()
        return link.findAll(readme).map { it.groupValues[1].trimEnd('.', ',', ';', ')') }
            .filter { u -> u.startsWith("https://") }
            .filter { u -> skip.none { it in u.lowercase() } }
            .filter { u -> own == null || !u.lowercase().contains("github.com/$own") }
            .distinct().take(limit).toList()
    }

    /** Fetches linked pages as plain-ish text; failures are skipped. Blocking: call off the UI thread. */
    fun fetch(readme: String, repo: String?, maxLinks: Int = 4, perPage: Int = 6000): String {
        val parts = ArrayList<String>()
        for (u in links(readme, repo, maxLinks)) {
            val text = runCatching { Http.getText(u, 200_000) }.getOrNull()?.takeIf { it.isNotBlank() } ?: continue
            parts += "### $u\n" + text.take(perPage)
            if (parts.sumOf { it.length } > perPage * 2) break
        }
        return parts.joinToString("\n\n")
    }
}
