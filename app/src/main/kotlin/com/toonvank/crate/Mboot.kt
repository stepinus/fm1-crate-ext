package com.toonvank.crate

import android.content.res.AssetManager
import fm1.core.BootFlash
import fm1.core.Bootloader
import fm1.core.Http
import fm1.core.downloadVerified
import fm1.core.sha256Hex
import java.io.File

/** The m-flasher (m-bootloader) version this app will write, and where its bytes come from. */
data class BootTarget(
    val version: String,
    val sha256: String,
    val size: Long?,
    /** Release download URL when the artifact is not bundled in the app. */
    val url: String?,
    /** Asset name when a bundled, digest-verified artifact matches the release. */
    val bundledAsset: String?,
    val source: String,
    val publishedLatest: String?,
    val offline: Boolean,
    val note: String? = null,
)

/** A checked unit waiting for the user's confirmation. */
data class MbootPending(val installed: BootFlash.BootIdentity?, val target: BootTarget)

fun bootLabel(identity: BootFlash.BootIdentity?): String =
    if (identity == null) "not installed (stock bootloader)" else "m-flasher v${identity.shortVersion}"

/**
 * Resolves the latest stable FM-1 boot area artifact from GitHub releases, with a local cache.
 * When GitHub is unreachable or a release ships only the `.fwsc` installer, falls back to the
 * newest digest-checked artifact bundled in the app and says so honestly.
 */
class BootloaderFeed(
    private val cache: File,
    private val fetch: (String) -> String = { Http.getText(it, 2_000_000) },
    private val now: () -> Long = System::currentTimeMillis,
    private val minAgeMs: Long = 6L * 3600 * 1000,
) {
    private fun parse(text: String): List<Bootloader.BootArtifact> = Bootloader.parseBootArtifacts(text)

    fun cached(): List<Bootloader.BootArtifact>? = runCatching {
        if (!cache.isFile) return null
        parse(cache.readText()).takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun fresh(): List<Bootloader.BootArtifact>? =
        cached()?.takeIf { now() - cache.lastModified() < minAgeMs }

    fun load(): BootTarget {
        val fromNet = runCatching {
            if (fresh() != null) return@runCatching null
            val text = fetch(Bootloader.RELEASES_URL)
            val parsed = parse(text)
            if (parsed.isEmpty()) null else {
                cache.parentFile?.mkdirs()
                val tmp = File(cache.path + ".tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(cache)) { cache.writeText(text); tmp.delete() }
                parsed
            }
        }.getOrNull()
        val releases = fromNet ?: cached()
        if (releases != null) {
            val latest = Bootloader.latestStableArtifact(releases)
            if (latest != null) {
                val bundled = BootFlash.bundledForSha(latest.sha256)
                if (bundled != null) return BootTarget(
                    version = latest.version, sha256 = latest.sha256, size = latest.size,
                    url = latest.url, bundledAsset = bundled.asset,
                    source = "GitHub release ${latest.tag} (bundled artifact, SHA-256 verified)",
                    publishedLatest = latest.version, offline = false,
                )
                return BootTarget(
                    version = latest.version, sha256 = latest.sha256, size = latest.size,
                    url = latest.url, bundledAsset = null,
                    source = "GitHub release ${latest.tag}",
                    publishedLatest = latest.version, offline = false,
                    note = "Downloaded from the release when writing; SHA-256 verified",
                )
            }
        }
        val b = BootFlash.newestBundled()
        val reason = when {
            fromNet == null && cached() == null -> "GitHub releases could not be reached; using the bundled v${b.version}"
            else -> "No stable fm1-uboot.boot release found; using the bundled v${b.version}"
        }
        return BootTarget(
            version = b.version, sha256 = b.sha256, size = null, url = null, bundledAsset = b.asset,
            source = "Bundled artifact v${b.version} (SHA-256 verified)", publishedLatest = null,
            offline = true, note = reason,
        )
    }
}

/** Reads the boot area bytes for [target], downloading (and digest-verifying) when not bundled. */
fun resolveBootBytes(target: BootTarget, assets: AssetManager, cacheDir: File): ByteArray {
    val bytes = if (target.bundledAsset != null) {
        assets.open(target.bundledAsset).use { it.readBytes() }
    } else {
        val url = target.url ?: error("No source for m-flasher v${target.version}")
        val file = downloadVerified(
            url = url, sha256 = target.sha256, size = target.size,
            dest = File(cacheDir, "${target.sha256}.boot"), maxBytes = 64L * 1024,
        )
        file.readBytes()
    }
    check(sha256Hex(bytes) == target.sha256.lowercase()) { "The m-flasher artifact does not match its published SHA-256" }
    val identity = runCatching { BootFlash.bootIdentity(bytes) }.getOrNull()
        ?: error("The m-flasher artifact has no valid BANKCB identity")
    check(identity.tag == "fm1") { "The artifact is for ${identity.tag}, not FM-1" }
    check(Bootloader.compareVersions(identity.version, target.version) == 0) {
        "The artifact reports v${identity.shortVersion}, expected v${target.version}"
    }
    return bytes
}