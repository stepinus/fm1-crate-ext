package fm1.core

import kotlinx.serialization.json.*

/** One published build of m-bootloader (MIT, https://github.com/jvitkauskas/m-bootloader): its FM-1 installer package. */
data class BootloaderRelease(
    val tag: String, val prerelease: Boolean, val published: String?,
    val url: String, val sha256: String, val size: Long?,
) {
    val version: String get() = tag.removePrefix("v")
}

/** Finding m-bootloader releases. Only packages with a GitHub-computed SHA-256 are offered, so every download is verified. */
object Bootloader {
    const val REPO = "jvitkauskas/m-bootloader"
    const val ASSET = "fm1-uboot.fwsc"
    const val PAGE = "https://github.com/$REPO"
    const val RELEASES_URL = "https://api.github.com/repos/$REPO/releases?per_page=20"

    /** Release asset URLs redirect from the old owner to the current one; accept both, nothing else. */
    private fun isReleaseUrl(url: String): Boolean =
        url.startsWith("https://github.com/$REPO/releases/download/") ||
            url.startsWith("https://github.com/tidelands/m-bootloader/releases/download/")

    /** The FM-1 installer asset of each non-draft release, newest first. Releases without it or without a digest are left out. */
    fun parse(text: String): List<BootloaderRelease> {
        val arr = Json.parseToJsonElement(text) as? JsonArray ?: return emptyList()
        return arr.mapNotNull { r ->
            val o = r as? JsonObject ?: return@mapNotNull null
            if ((o["draft"] as? JsonPrimitive)?.booleanOrNull == true) return@mapNotNull null
            val tag = (o["tag_name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val pre = (o["prerelease"] as? JsonPrimitive)?.booleanOrNull ?: false
            val a = (o["assets"] as? JsonArray).orEmpty().firstNotNullOfOrNull { x ->
                (x as? JsonObject)?.takeIf { (it["name"] as? JsonPrimitive)?.contentOrNull == ASSET }
            } ?: return@mapNotNull null
            val url = (a["browser_download_url"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val sha = (a["digest"] as? JsonPrimitive)?.contentOrNull?.removePrefix("sha256:")?.lowercase()
                ?.takeIf { Regex("[0-9a-f]{64}").matches(it) } ?: return@mapNotNull null
            if (!isReleaseUrl(url)) return@mapNotNull null
            BootloaderRelease(tag, pre, (o["published_at"] as? JsonPrimitive)?.contentOrNull, url, sha, (a["size"] as? JsonPrimitive)?.longOrNull)
        }
    }

    /** The newest stable (not pre-release) build: what is offered first. */
    fun latestStable(list: List<BootloaderRelease>): BootloaderRelease? = list.firstOrNull { !it.prerelease }

    const val BOOT_ASSET = "fm1-uboot.boot"

    /** The flashable `fm1-uboot.boot` artifact of a release (for USB ROM installation), with its GitHub digest. */
    data class BootArtifact(
        val tag: String, val prerelease: Boolean, val published: String?,
        val url: String, val sha256: String, val size: Long?,
    ) {
        val version: String get() = tag.removePrefix("v")
    }

    /** The FM-1 boot area artifacts of each non-draft release, newest first. Same digest/URL checks as [parse]. */
    fun parseBootArtifacts(text: String): List<BootArtifact> {
        val arr = Json.parseToJsonElement(text) as? JsonArray ?: return emptyList()
        return arr.mapNotNull { r ->
            val o = r as? JsonObject ?: return@mapNotNull null
            if ((o["draft"] as? JsonPrimitive)?.booleanOrNull == true) return@mapNotNull null
            val tag = (o["tag_name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val pre = (o["prerelease"] as? JsonPrimitive)?.booleanOrNull ?: false
            val a = (o["assets"] as? JsonArray).orEmpty().firstNotNullOfOrNull { x ->
                (x as? JsonObject)?.takeIf { (it["name"] as? JsonPrimitive)?.contentOrNull == BOOT_ASSET }
            } ?: return@mapNotNull null
            val url = (a["browser_download_url"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val sha = (a["digest"] as? JsonPrimitive)?.contentOrNull?.removePrefix("sha256:")?.lowercase()
                ?.takeIf { Regex("[0-9a-f]{64}").matches(it) } ?: return@mapNotNull null
            if (!isReleaseUrl(url)) return@mapNotNull null
            BootArtifact(tag, pre, (o["published_at"] as? JsonPrimitive)?.contentOrNull, url, sha, (a["size"] as? JsonPrimitive)?.longOrNull)
        }
    }

    /** Highest stable boot artifact by semantic version, regardless of array order. */
    fun latestStableArtifact(list: List<BootArtifact>): BootArtifact? =
        list.filter { !it.prerelease }.reduceOrNull { best, next ->
            if (compareVersions(next.version, best.version) >= 0) next else best
        }

    /** Numeric parts of a version, ignoring any `-hash`/prerelease suffix: "3.1-f71b87f" -> [3, 1]. */
    fun versionParts(version: String): List<Int> =
        version.removePrefix("v").substringBefore('-').split('.').map { p -> p.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }

    /** Semantic compare of numeric versions: negative when [a] is older, zero when equal, positive when newer. */
    fun compareVersions(a: String, b: String): Int {
        val x = versionParts(a); val y = versionParts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
    }

    const val AFTER_NOTE = "Official M-VAVE updates, and Return to stock V15, put M-VAVE's own bootloader back. Install m-bootloader again afterwards."
}
