@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.toonvank.crate

import androidx.activity.compose.BackHandler
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistAddCheck
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fm1.core.CatalogEntry
import fm1.core.HUB_SOURCE_ID
import fm1.core.Readme
import fm1.core.ReadmeHtml
import fm1.core.Tutor
import fm1.core.sortDate

@Composable
private fun Label(icon: ImageVector, text: String) { Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text(text) }

@Composable
fun DetailScreen(vm: CrateViewModel, id: String) {
    val opened = vm.entry(id)
    val c = LocalContext.current
    if (opened == null) {
        Column(Modifier.systemBarsPadding()) {
            IconButton(vm::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Empty(Icons.Rounded.Inventory2, "No longer on the hub", "This firmware was taken off the list.")
        }
        return
    }
    // Every version/source of this firmware; the hub's record (when there is one) owns notes and favourites.
    val offers = vm.offers(id).ifEmpty { listOf(opened) }
    val canon: CatalogEntry = offers.firstOrNull { it.sourceId == HUB_SOURCE_ID } ?: offers.first()
    var chosenId by remember(id, offers) { mutableStateOf(id.takeIf { o -> offers.any { it.id == o } } ?: opened.id) }
    val e = offers.firstOrNull { it.id == chosenId } ?: opened
    val versions = remember(offers) {
        offers.sortedWith(compareByDescending<CatalogEntry> { it.sortDate }.thenBy { if (it.sourceId == HUB_SOURCE_ID) 0 else 1 })
    }
    val m = vm.lib.mark(canon.id)
    // Any version of this firmware may carry the repository; prefer the one on screen.
    val readmeSource = e.takeIf { it.repo != null } ?: offers.firstOrNull { it.repo != null } ?: e
    // Fill the README cache from disk so the modal can open it even offline; the modal state lives in the view model.
    LaunchedEffect(e.id, readmeSource.repo) { vm.prepareReadme(e); if (readmeSource.id != e.id) vm.prepareReadme(readmeSource) }
    LaunchedEffect(e.id) { vm.loadHubReviews(e.id); vm.loadPublicRatings() }
    DisposableEffect(Unit) { onDispose { vm.closeReadme() } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
        Box {
            Cover(e, Modifier.fillMaxWidth().height(380.dp).clip(RoundedCornerShape(bottomStart = 40.dp, bottomEnd = 40.dp)))
            FilledTonalIconButton(vm::back, Modifier.statusBarsPadding().padding(12.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            FilledTonalIconToggleButton(m.fav, { vm.toggleFav(canon.id) }, Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp)) {
                Icon(if (m.fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "Favourite")
            }
        }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), Arrangement.spacedBy(14.dp)) {
            Column {
                Text(e.name, style = MaterialTheme.typography.headlineLarge)
                Text("by ${e.author} · ${kindName(e)}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            vm.badge(e)?.let { b ->
                Text("Version ${version(e.version) ?: "?"} from ${vm.sourceName(e.sourceId)}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.tertiary)
            }
            if (e.installable) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val on = vm.onUnit
                val sameFirmware = on != null && (on.entryId == canon.id || offers.any { it.id == on.entryId })
                Button({ vm.install(e) }, Modifier.weight(1f).height(56.dp)) {
                    Label(Icons.Rounded.Usb, if (sameFirmware && on?.sha256?.isNotEmpty() == true && on.sha256 != e.sha256) "Update" else "Install")
                }
                if (Emulator.available) FilledTonalButton({ vm.preview(e) }, Modifier.weight(1f).height(56.dp)) {
                    val p = vm.downloads[e.id]
                    if (p != null) { CircularWavyProgressIndicator({ p }, Modifier.size(24.dp)); Spacer(Modifier.width(8.dp)); Text("Try it") } else Label(Icons.Rounded.PlayArrow, "Try it")
                }
            } else Button({ c.web(e.makerPage) }, Modifier.fillMaxWidth().height(56.dp)) { Label(Icons.AutoMirrored.Rounded.OpenInNew, "Install from the maker's page") }
            LocalFileSection(vm, e)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToggleButton(m.wish, { vm.toggleWish(canon.id) }, Modifier.weight(1f)) { Label(if (m.wish) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder, "Wishlist") }
                if (e.installable) ToggleButton(m.queue != null, { vm.toggleQueue(e) }, Modifier.weight(1f)) { Label(if (m.queue != null) Icons.AutoMirrored.Rounded.PlaylistAddCheck else Icons.AutoMirrored.Rounded.PlaylistAdd, "Download") }
            }
            if (TUTOR_ENABLED) {
                if (Tutor.supports(canon)) {
                    OutlinedButton({ vm.openTutor(canon) }, Modifier.fillMaxWidth().height(52.dp)) {
                        Icon(Icons.Rounded.School, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(Tutor.tutorLabel(canon))
                    }
                } else {
                    Text(Tutor.X0X_ONLY, Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            val readmeOffline = vm.readmeFor(e) != null || vm.readmeFor(readmeSource) != null
            if (readmeSource.repo != null || readmeOffline) {
                FilledTonalButton({ vm.openReadme(readmeSource) }, Modifier.fillMaxWidth().height(52.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.MenuBook, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (readmeOffline) "README · saved offline" else "README")
                }
            }
            if (versions.size > 1) {
                Section("Versions", "${versions.size} versions from ${versions.map { it.sourceId }.distinct().size} sources")
                for (o in versions) {
                    val on = o.id == e.id
                    Surface(
                        { chosenId = o.id }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                        color = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(if (on) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked, null)
                            Column(Modifier.weight(1f)) {
                                val label = listOfNotNull(version(o.version) ?: "unknown version", vm.badge(o) ?: "Hub").joinToString(" · ")
                                Text(label, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    listOfNotNull(vm.sourceName(o.sourceId), o.sortDate.takeIf { it.isNotEmpty() }?.let { "dated $it" }, o.sha256?.take(8)?.let { "#$it" }).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (o.id == canon.id) Tag("on the hub")
                        }
                    }
                }
            }
            if (e.chip == "old") Panel(color = MaterialTheme.colorScheme.errorContainer) {
                Text("Does not save on newer FM-1s: it only knows the flash chip of units sold before autumn 2026." +                if (vm.newChip == null) " Tell Crate which one you have in Settings → Устройство." else "")
            }
            Text(e.what, style = MaterialTheme.typography.bodyLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                version(e.version)?.let { Tag(it) }
                vm.badge(e)?.let { Tag(it) }
                if (e.beta) Tag("beta")
                ago(e.published ?: e.date)?.let { Tag("updated $it") }
                Tag("${short(e.installs)} installs")
                if (e.installs7 > 0) Tag("↑ ${short(e.installs7)} this week")
                e.stars?.let { Tag("★ ${short(it)}") }
                e.license?.let { Tag(it) }
                if (e.builtFromSource) Tag("built from source")
                if (e.usbKeyboard) Tag("can act as a USB keyboard")
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val links = listOf("Editor" to e.editor, "Video" to e.video, "Cheat sheet" to e.cheat, "Website" to e.site, "Source" to e.repo?.let { "https://github.com/$it" }, "Release" to e.release, "Report a bug" to e.talk)
                for ((n, u) in links) if (u != null) AssistChip({ c.web(u) }, { Text(n) })
            }
            HubPublicRating(vm, e, altId = canon.id)
            Panel {
                Text("Your verdict", style = MaterialTheme.typography.titleMedium)
                Stars(m.rating) { vm.rate(canon.id, it) }
                HubRating(vm, e)
                if (m.queue != null) {
                    val canonTags = vm.lib.mark(canon.id).tags
                    var editTags by remember(canon.id) { mutableStateOf(false) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (t in canonTags) Tag(t)
                        AssistChip({ editTags = true }, { Text(if (canonTags.isEmpty()) "Add tags" else "Edit tags") }, leadingIcon = { Icon(Icons.Rounded.Label, null, Modifier.size(18.dp)) })
                    }
                    if (editTags) TagEditorDialog(vm, vm.entry(canon.id) ?: canon, { editTags = false })
                }
                var note by remember(canon.id, m.note) { mutableStateOf(m.note) }
                OutlinedTextField(
                    note, { note = it.take(2000) }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), placeholder = { Text("Notes, favourite patches, what to try next") },
                    trailingIcon = { if (note.trim() != m.note) IconButton({ vm.note(canon.id, note) }) { Icon(Icons.Rounded.Check, "Save note") } },
                )
                val runs = vm.lib.history.filter { it.entryId == canon.id || it.entryId == e.id }
                if (runs.isEmpty()) FilterChip(m.tried, { vm.toggleTried(canon.id) }, { Text(if (m.tried) "Tried" else "Mark as tried") }, leadingIcon = { if (m.tried) Icon(Icons.Rounded.Check, null) })
                else Text("Installed ${runs.size}×, last ${date(runs.last().at)}${version(runs.last().version)?.let { " ($it)" } ?: ""}", style = MaterialTheme.typography.bodySmall)
            }
            val more = remember(canon.id, vm.catalog) { vm.catalog?.fm1?.filter { it.author == canon.author && it.id != canon.id } ?: emptyList() }
            if (more.isNotEmpty()) {
                Section("More by ${canon.author}")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) { items(more, { it.id }) { FirmwareCard(vm, it, Modifier.width(150.dp)) } }
            }
        }
    }
    val readmeEntry = vm.readmeEntry
    if (readmeEntry != null) ReadmeDialog(vm, readmeEntry)
}

/** Full-screen README viewer: cached text opens at once (offline too), else fetched from GitHub. */
@Composable
private fun ReadmeDialog(vm: CrateViewModel, entry: CatalogEntry) {
    val uri = LocalUriHandler.current
    val page = Readme.pageUrl(entry.repo)
    BackHandler { vm.closeReadme() }
    Dialog(
        onDismissRequest = { vm.closeReadme() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton({ vm.closeReadme() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Close README") }
                    Text(
                        "README · ${entry.name}", Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (page != null) TextButton({ runCatching { uri.openUri(page) } }) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("GitHub")
                    }
                }
                HorizontalDivider()
                val text = vm.readmeText
                when {
                    text != null -> ReadmeBody(text, entry.repo, entry.name)
                    vm.readmeLoading -> Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(36.dp))
                        Spacer(Modifier.height(12.dp))
                        Text("Loading README…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else -> ReadmeFailure(vm, entry, page)
                }
            }
        }
    }
}

@Composable
private fun ReadmeFailure(vm: CrateViewModel, entry: CatalogEntry, page: String?) {
    val uri = LocalUriHandler.current
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Icon(Icons.AutoMirrored.Rounded.MenuBook, null, Modifier.size(48.dp), MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Text(
            vm.readmeError ?: "No README is available for this firmware.",
            style = MaterialTheme.typography.bodyLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (entry.repo != null) Button({ vm.retryReadme() }) { Text("Try again") }
            if (page != null) OutlinedButton({ runCatching { uri.openUri(page) } }) { Text("Open on GitHub") }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ReadmeBody(text: String, repo: String?, title: String) {
    val ctx = LocalContext.current
    val uri = LocalUriHandler.current
    val base = remember(repo) { ReadmeHtml.baseUrl(repo) }
    val html = remember(text, repo, title) {
        val asset = { name: String -> runCatching { ctx.assets.open(name).bufferedReader().use { it.readText() } }.getOrDefault("") }
        ReadmeHtml.buildReadmeHtml(
            markdown = text,
            repo = repo,
            title = title,
            markedJs = asset("readme/marked.min.js"),
            purifyJs = asset("readme/purify.min.js"),
            renderJs = asset("readme/render.js"),
        )
    }
    val activity = remember(ctx) { ctx.findActivity() }
    val fullscreen = remember(activity) { FullscreenVideo(activity) }
    DisposableEffect(fullscreen) { onDispose { fullscreen.hide() } }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { c ->
            WebView(c).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                settings.mediaPlaybackRequiresUserGesture = true
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                setBackgroundColor(Color.parseColor("#141218"))
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val url = request.url.toString()
                        // Same-document anchors scroll inside the README.
                        if (url == base || url.startsWith("$base#")) return false
                        // Everything else opens in the browser; other schemes are dropped.
                        if (url.startsWith("http://") || url.startsWith("https://")) runCatching { uri.openUri(url) }
                        return true
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                        Log.d("ReadmeWeb", "${m.message()} (${m.sourceId()}:${m.lineNumber()})")
                        return true
                    }
                    override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                        fullscreen.show(view, callback)
                    }
                    override fun onHideCustomView() { fullscreen.hide() }
                }
                loadDataWithBaseURL(base, html, "text/html", "UTF-8", null)
            }
        },
        update = { view ->
            if (view.tag != html) {
                view.tag = html
                view.loadDataWithBaseURL(base, html, "text/html", "UTF-8", null)
            }
        },
        onRelease = { it.destroy() },
    )
}

/** Unwraps the Activity behind a Compose [Context] (it is usually a ContextThemeWrapper). */
private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Puts a fullscreen video element (from YouTube/video fullscreen) over the Activity and takes it down again. */
private class FullscreenVideo(private val activity: Activity?) {
    private var view: View? = null
    private var callback: WebChromeClient.CustomViewCallback? = null
    private var host: FrameLayout? = null

    fun show(v: View, cb: WebChromeClient.CustomViewCallback) {
        val root = activity?.findViewById<FrameLayout>(android.R.id.content) ?: return
        hide()
        view = v
        callback = cb
        host = root
        root.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    fun hide() {
        val v = view
        val root = host
        if (v != null && root != null) root.removeView(v)
        val cb = callback
        view = null
        callback = null
        host = null
        cb?.onCustomViewHidden()
    }
}
