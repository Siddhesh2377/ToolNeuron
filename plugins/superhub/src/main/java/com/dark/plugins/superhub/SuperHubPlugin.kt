package com.dark.plugins.superhub

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dark.plugin_api.Plugin
import com.dark.plugin_api.PluginContext
import com.dark.plugin_api.api.NetworkMethod
import com.dark.plugin_api.api.NetworkRequest
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URLEncoder
import kotlin.math.max

class SuperHubPlugin : Plugin {

    private lateinit var ctx: PluginContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val json = Json { ignoreUnknownKeys = true }

    private val memories = mutableStateListOf<MemoryChunk>()
    private val loreEntries = mutableStateListOf<LoreEntry>()
    private var autoIndexClipboard by mutableStateOf(true)
    private var lastClipboardHash by mutableStateOf("")
    private var statusBanner by mutableStateOf("Ready")

    override fun onLoad(context: PluginContext) {
        ctx = context
        scope.launch {
            loadAllFromHxs()
            checkAndAutoIndexClipboard()
        }
    }

    override fun onStart() {
        if (::ctx.isInitialized && autoIndexClipboard) {
            scope.launch { checkAndAutoIndexClipboard() }
        }
    }

    override fun onPause() {}

    override fun onUnload() {
        scope.cancel()
    }

    private suspend fun loadAllFromHxs() = withContext(Dispatchers.IO) {
        val memKeys = runCatching { ctx.hxs.list(prefix = "mem:") }.getOrDefault(emptyList())
        val loadedMem = memKeys.mapNotNull { key ->
            runCatching {
                ctx.hxs.get(key)?.decodeToString()?.let {
                    json.decodeFromString(MemoryChunk.serializer(), it)
                }
            }.getOrNull()
        }.sortedByDescending { it.timestamp }

        val loreKeys = runCatching { ctx.hxs.list(prefix = "lore:") }.getOrDefault(emptyList())
        val loadedLore = loreKeys.mapNotNull { key ->
            runCatching {
                ctx.hxs.get(key)?.decodeToString()?.let {
                    json.decodeFromString(LoreEntry.serializer(), it)
                }
            }.getOrNull()
        }.sortedByDescending { it.timestamp }

        withContext(Dispatchers.Main) {
            memories.clear()
            memories.addAll(loadedMem)
            loreEntries.clear()
            loreEntries.addAll(loadedLore)
        }
    }

    private fun checkAndAutoIndexClipboard() {
        if (!autoIndexClipboard) return
        val text = readClipboard().trim()
        if (text.length < 25) return
        val hash = text.hashCode().toString()
        if (hash == lastClipboardHash) return
        if (memories.any { it.content == text }) {
            lastClipboardHash = hash
            return
        }
        lastClipboardHash = hash
        indexText(source = "Auto-Clipboard", content = text)
        statusBanner = "Auto-indexed clipboard (${text.length} chars)"
    }

    private fun indexText(source: String, content: String) {
        val clean = content.trim()
        if (clean.isEmpty()) return
        val tokens = tokenize(clean)
        val chunk = MemoryChunk(
            id = "m${System.currentTimeMillis()}",
            source = source,
            content = clean,
            tokens = tokens,
            timestamp = System.currentTimeMillis(),
        )
        memories.add(0, chunk)
        scope.launch(Dispatchers.IO) {
            val bytes = json.encodeToString(MemoryChunk.serializer(), chunk).encodeToByteArray()
            ctx.hxs.put("mem:${chunk.id}", bytes)
        }
    }

    private fun deleteMemory(id: String) {
        memories.removeAll { it.id == id }
        scope.launch(Dispatchers.IO) { ctx.hxs.delete("mem:$id") }
    }

    private fun addLore(category: String, name: String, details: String) {
        if (name.isBlank()) return
        val entry = LoreEntry(
            id = "l${System.currentTimeMillis()}",
            category = category.trim().ifEmpty { "Note" },
            name = name.trim(),
            details = details.trim(),
            timestamp = System.currentTimeMillis(),
        )
        loreEntries.add(0, entry)
        scope.launch(Dispatchers.IO) {
            val bytes = json.encodeToString(LoreEntry.serializer(), entry).encodeToByteArray()
            ctx.hxs.put("lore:${entry.id}", bytes)
        }
    }

    private fun deleteLore(id: String) {
        loreEntries.removeAll { it.id == id }
        scope.launch(Dispatchers.IO) { ctx.hxs.delete("lore:$id") }
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = ctx.appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        lastClipboardHash = text.trim().hashCode().toString()
        Toast.makeText(ctx.appContext, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun readClipboard(): String {
        val cm = ctx.appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        return cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx.appContext)?.toString().orEmpty()
    }

    private suspend fun searchWeb(query: String): List<WebResult> = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val req = NetworkRequest(
            url = "https://duckduckgo.com",
            method = NetworkMethod.GET,
            headers = mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 14)"),
        )
        val resp = ctx.network.fetch(req)
        val html = resp.body.decodeToString()
        val linkRegex = Regex("""<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
        val snippetRegex = Regex("""<a[^>]*class="result__snippet"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)

        val links = linkRegex.findAll(html).toList()
        val snippets = snippetRegex.findAll(html).toList()

        links.take(10).mapIndexed { idx, match ->
            val rawHref = match.groupValues[1]
            val cleanUrl = if (rawHref.contains("uddg=")) {
                java.net.URLDecoder.decode(rawHref.substringAfter("uddg=").substringBefore("&"), "UTF-8")
            } else rawHref
            val title = stripHtml(match.groupValues[2])
            val snippet = snippets.getOrNull(idx)?.groupValues?.get(1)?.let { stripHtml(it) }.orEmpty()
            WebResult(title = title, url = cleanUrl, snippet = snippet)
        }
    }

    private suspend fun fetchCleanPage(url: String): String = withContext(Dispatchers.IO) {
        val req = NetworkRequest(
            url = url,
            method = NetworkMethod.GET,
            headers = mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 14)"),
        )
        val html = ctx.network.fetch(req).body.decodeToString()
        val noScripts = html
            .replace(Regex("<script[^>]*>.*?</script>", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("<style[^>]*>.*?</style>", RegexOption.DOT_MATCHES_ALL), " ")
        stripHtml(noScripts).take(8000)
    }

    private suspend fun fetchVideoTranscript(videoUrl: String): String = withContext(Dispatchers.IO) {
        val req = NetworkRequest(
            url = videoUrl.trim(),
            method = NetworkMethod.GET,
            headers = mapOf(
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64)",
                "Accept-Language" to "en-US,en;q=0.9",
            ),
        )
        val html = ctx.network.fetch(req).body.decodeToString()
        val title = Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1)?.let { stripHtml(it) } ?: "Video"

        val captionUrlMatch = Regex(""""baseUrl":"(https://www\.youtube\.com/api/timedtext[^"]+)"""").find(html)
        if (captionUrlMatch != null) {
            val captionUrl = captionUrlMatch.groupValues[1].replace("\\u0026", "&")
            val xml = ctx.network.fetch(NetworkRequest(url = captionUrl)).body.decodeToString()
            val lines = Regex("<text[^>]*>(.*?)</text>", RegexOption.DOT_MATCHES_ALL)
                .findAll(xml)
                .map { stripHtml(it.groupValues[1]) }
                .filter { it.isNotBlank() }
                .toList()
            if (lines.isNotEmpty()) {
                return@withContext "VIDEO: $title\n\nTRANSCRIPT:\n${lines.joinToString(" ")}"
            }
        }

        val desc = Regex(""""shortDescription":"(.*?)"""", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1)
            ?.replace("\\n", "\n")
            ?.replace("\\\"", "\"")
            ?: "No public captions found on page. Metadata extracted."
        "VIDEO: $title\n\nDESCRIPTION / METADATA:\n$desc"
    }

    private fun stripHtml(raw: String): String {
        return raw
            .replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace(Regex("\s+"), " ")
.trim()
}
private fun tokenize(text: String): List {
return text.lowercase()
.replace(Regex("[^a-z0-9\s]"), " ")
.split(Regex("\s+"))
.filter { it.length >= 2 }
.distinct()
}
// ColBERT-inspired token-level MaxSim scoring across stored tokens
private fun colbertMaxSimScore(queryTokens: List, docTokens: List): Float {
if (queryTokens.isEmpty() || docTokens.isEmpty()) return 0f
var totalMaxSim = 0f
for (q in queryTokens) {
var bestTokenSim = 0f
for (d in docTokens) {
val sim = when {
q == d -> 1.0f
d.startsWith(q) || q.startsWith(d) -> 0.75f
d.contains(q) || q.contains(d) -> 0.5f
else -> 0f
}
bestTokenSim = max(bestTokenSim, sim)
if (bestTokenSim == 1.0f) break
}
totalMaxSim += bestTokenSim
}
return totalMaxSim / queryTokens.size
}
@Composable
override fun Content() {
val scheme = darkColorScheme(
primary = Color(0xFF64DFDF),
onPrimary = Color(0xFF002020),
primaryContainer = Color(0xFF004F4F),
onPrimaryContainer = Color(0xFF9EF2F2),
background = Color(0xFF101415),
surface = Color(0xFF101415),
surfaceContainer = Color(0xFF191F21),
surfaceContainerHigh = Color(0xFF232B2D),
onSurface = Color(0xFFE0E6E7),
onSurfaceVariant = Color(0xFFA3B0B2),
)
MaterialTheme(colorScheme = scheme) {
var tab by remember { mutableIntStateOf(0) }
val tabs = listOf("Memory", "Search", "Video", "Lore")
Scaffold(
topBar = {
Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
Row(
modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
horizontalArrangement = Arrangement.SpaceBetween,
verticalAlignment = Alignment.CenterVertically,
) {
Column {
Text("SuperHub", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
Text(statusBanner, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
}
Row(verticalAlignment = Alignment.CenterVertically) {
Text("Auto-Copy", style = MaterialTheme.typography.labelSmall)
Spacer(Modifier.width(6.dp))
Switch(
checked = autoIndexClipboard,
onCheckedChange = {
autoIndexClipboard = it
if (it) checkAndAutoIndexClipboard()
}
)
}
}
TabRow(selectedTabIndex = tab) {
tabs.forEachIndexed { i, title ->
Tab(
selected = tab == i,
onClick = { tab = i },
text = { Text(title, maxLines = 1, fontSize = 12.sp) }
)
}
}
}
},
containerColor = MaterialTheme.colorScheme.background,
) { inner ->
Box(Modifier.fillMaxSize().padding(inner)) {
when (tab) {
0 -> MemoryTab()
1 -> WebSearchTab()
2 -> VideoTab()
3 -> LoreTab()
}
}
}
}
}
@Composable
private fun MemoryTab() {
var query by remember { mutableStateOf("") }
var manualInput by remember { mutableStateOf("") }
val qTokens = remember(query) { tokenize(query) }
val ranked = remember(query, memories.size) {
if (qTokens.isEmpty()) memories.map { it to 1f }
else memories.map { it to colbertMaxSimScore(qTokens, it.tokens) }
.filter { it.second > 0.15f }
.sortedByDescending { it.second }
}
LazyColumn(
contentPadding = PaddingValues(14.dp),
verticalArrangement = Arrangement.spacedBy(10.dp),
) {
item {
InputBox(value = query, onValueChange = { query = it }, placeholder = "ColBERT token search across ${memories.size} memories...")
}
item {
Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
Button(
onClick = {
val clip = readClipboard()
if (clip.isNotBlank()) {
indexText("Clipboard", clip)
statusBanner = "Indexed clipboard"
}
},
modifier = Modifier.weight(1f),
) { Text("Index Clipboard", fontSize = 12.sp) }
OutlinedButton(
onClick = {
val topContext = ranked.take(3).joinToString("\n---\n") { it.first.content }
if (topContext.isNotBlank()) copyToClipboard("Memory Context", topContext)
},
modifier = Modifier.weight(1f),
) { Text("Copy Top 3", fontSize = 12.sp) }
}
}
item {
Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
Box(Modifier.weight(1f)) {
InputBox(value = manualInput, onValueChange = { manualInput = it }, placeholder = "Or paste text to index...")
}
Button(onClick = {
if (manualInput.isNotBlank()) {
indexText("Manual", manualInput)
manualInput = ""
}
}) { Text("Save") }
}
}
items(ranked, key = { it.first.id }) { (item, score) ->
Surface(
shape = RoundedCornerShape(14.dp),
color = MaterialTheme.colorScheme.surfaceContainer,
modifier = Modifier.fillMaxWidth().clickable { copyToClipboard("Memory", item.content) },
) {
Column(Modifier.padding(12.dp)) {
Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
Text(
"${item.source} • Score ${(score * 100).toInt()}%",
style = MaterialTheme.typography.labelSmall,
color = MaterialTheme.colorScheme.primary,
)
Text(
"✕",
color = MaterialTheme.colorScheme.error,
modifier = Modifier.clickable { deleteMemory(item.id) }.padding(horizontal = 6.dp),
)
}
Spacer(Modifier.height(4.dp))
Text(item.content, style = MaterialTheme.typography.bodySmall, maxLines = 5, overflow = TextOverflow.Ellipsis)
}
}
}
}
}
@Composable
private fun WebSearchTab() {
var searchQuery by remember { mutableStateOf("") }
var results by remember { mutableStateOf<List>(emptyList()) }
var extractedPage by remember { mutableStateOf("") }
var loading by remember { mutableStateOf(false) }
LazyColumn(
contentPadding = PaddingValues(14.dp),
verticalArrangement = Arrangement.spacedBy(10.dp),
) {
item {
Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
Box(Modifier.weight(1f)) {
InputBox(value = searchQuery, onValueChange = { searchQuery = it }, placeholder = "Search the internet...")
}
Button(
enabled = !loading && searchQuery.isNotBlank(),
onClick = {
loading = true
extractedPage = ""
scope.launch {
results = runCatching { searchWeb(searchQuery) }.getOrDefault(emptyList())
loading = false
}
}
) { Text(if (loading) "..." else "Go") }
}
}
if (extractedPage.isNotBlank()) {
item {
Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
Button(onClick = { copyToClipboard("Web Article", extractedPage) }) { Text("Copy Text", fontSize = 12.sp) }
OutlinedButton(onClick = {
indexText("Web: $searchQuery", extractedPage)
statusBanner = "Saved article to memory"
}) { Text("Index to Memory", fontSize = 12.sp) }
}
Text(extractedPage, style = MaterialTheme.typography.bodySmall, maxLines = 14, overflow = TextOverflow.Ellipsis)
}
}
}
}
items(results) { res ->
Surface(
shape = RoundedCornerShape(14.dp),
color = MaterialTheme.colorScheme.surfaceContainer,
modifier = Modifier.fillMaxWidth().clickable {
loading = true
scope.launch {
extractedPage = runCatching { fetchCleanPage(res.url) }.getOrElse { "Failed to load page: ${it.message}" }
loading = false
}
},
) {
Column(Modifier.padding(12.dp)) {
Text(res.title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
Text(res.url, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
if (res.snippet.isNotBlank()) {
Spacer(Modifier.height(4.dp))
Text(res.snippet, style = MaterialTheme.typography.bodySmall, maxLines = 3)
}
}
}
}
}
}
@Composable
private fun VideoTab() {
var url by remember { mutableStateOf("") }
var transcript by remember { mutableStateOf("") }
var loading by remember { mutableStateOf(false) }
LazyColumn(
contentPadding = PaddingValues(14.dp),
verticalArrangement = Arrangement.spacedBy(10.dp),
) {
item {
InputBox(value = url, onValueChange = { url = it }, placeholder = "Paste YouTube or video URL...")
}
item {
Button(
enabled = !loading && url.isNotBlank(),
onClick = {
loading = true
scope.launch {
transcript = runCatching { fetchVideoTranscript(url) }
.getOrElse { "Could not read video page: ${it.message}" }
loading = false
}
},
modifier = Modifier.fillMaxWidth(),
) { Text(if (loading) "Reading video captions..." else "Extract Video Transcript & Info") }
}
if (transcript.isNotBlank()) {
item {
Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
Button(onClick = { copyToClipboard("Video Transcript", transcript) }, modifier = Modifier.weight(1f)) {
Text("Copy for AI", fontSize = 12.sp)
}
OutlinedButton(
onClick = {
indexText("Video: $url", transcript)
statusBanner = "Video indexed to memory"
},
modifier = Modifier.weight(1f),
) { Text("Index Video", fontSize = 12.sp) }
}
}
item {
Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
Text(transcript, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
}
}
}
}
}
@Composable
private fun LoreTab() {
var category by remember { mutableStateOf("Character") }
var name by remember { mutableStateOf("") }
var details by remember { mutableStateOf("") }
LazyColumn(
contentPadding = PaddingValues(14.dp),
verticalArrangement = Arrangement.spacedBy(10.dp),
) {
item {
Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
InputBox(value = category, onValueChange = { category = it }, placeholder = "Tag (Character, Room, Event...)")
InputBox(value = name, onValueChange = { name = it }, placeholder = "Name")
InputBox(value = details, onValueChange = { details = it }, placeholder = "Traits, rules, or backstory...")
Button(
onClick = {
addLore(category, name, details)
indexText("Lore [$category]: $name", details)
name = ""
details = ""
},
modifier = Modifier.fillMaxWidth(),
) { Text("Save Lore & Index") }
}
}
items(loreEntries, key = { it.id }) { entry ->
Surface(
shape = RoundedCornerShape(14.dp),
color = MaterialTheme.colorScheme.surfaceContainer,
modifier = Modifier.fillMaxWidth().clickable { copyToClipboard(entry.name, "${entry.name} (${entry.category}): ${entry.details}") },
) {
Column(Modifier.padding(12.dp)) {
Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
Text("[${entry.category}] ${entry.name}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
Text("✕", color = MaterialTheme.colorScheme.error, modifier = Modifier.clickable { deleteLore(entry.id) })
}
Spacer(Modifier.height(4.dp))
Text(entry.details, style = MaterialTheme.typography.bodySmall)
}
}
}
}
}
@Composable
private fun InputBox(value: String, onValueChange: (String) -> Unit, placeholder: String) {
Surface(
shape = RoundedCornerShape(12.dp),
color = MaterialTheme.colorScheme.surfaceContainerHigh,
modifier = Modifier.fillMaxWidth(),
) {
BasicTextField(
value = value,
onValueChange = onValueChange,
modifier = Modifier.fillMaxWidth().padding(12.dp),
textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp),
decorationBox = { inner ->
if (value.isEmpty()) Text(placeholder, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
inner()
}
)
}
}
@Serializable
data class MemoryChunk(
val id: String,
val source: String,
val content: String,
val tokens: List,
val timestamp: Long,
)
@Serializable
data class LoreEntry(
val id: String,
val category: String,
val name: String,
val details: String,
val timestamp: Long,
)
data class WebResult(val title: String, val url: String, val snippet: String)
                         }
.find(html)?.groupValues?.get(1)?.let { stripHtml(it) } ?: "Video"
val captionUrlMatch = Regex(""""baseUrl":"(youtube.com[^"]+)"""").find(html)
if (captionUrlMatch != null) {
val captionUrl = captionUrlMatch.groupValues[1].replace("\u0026", "&")
val xml = ctx.network.fetch(NetworkRequest(url = captionUrl)).body.decodeToString()
val lines = Regex("<text[^>]>(.?)", RegexOption.DOT_MATCHES_ALL)
.findAll(xml)
.map { stripHtml(it.groupValues[1]) }
.filter { it.isNotBlank() }
.toList()
if (lines.isNotEmpty()) {
return@withContext "VIDEO: $title\n\nTRANSCRIPT:\n${lines.joinToString(" ")}"
}
}
val desc = Regex(""""shortDescription":"(.*?)"""", RegexOption.DOT_MATCHES_ALL)
.find(html)?.groupValues?.get(1)
?.replace("\n", "\n")
?.replace("\"", """)
?: "No public captions found on page. Metadata extracted."
"VIDEO: $title\n\nDESCRIPTION / METADATA:\n$desc"
}
private fun stripHtml(raw: String): String {
return raw
.replace(Regex("<[^>]+>"), " ")
.replace("&", "&")
.replace(""", """)
.replace("'", "'")
.replace("<", "<")
.replace(">", ">")
.replace(Regex("\s+"), " ")
.trim()
}
private fun tokenize(text: String): List {
return text.lowercase()
.replace(Regex("[^a-z0-9\s]"), " ")
.split(Regex("\s+"))
.filter { it.length >= 2 }
.distinct()
}
private fun colbertMaxSimScore(queryTokens: List, docTokens: List): Float {
if (queryTokens.isEmpty() || docTokens.isEmpty()) return 0f
var totalMaxSim = 0f
for (q in queryTokens) {
var bestTokenSim = 0f
for (d in docTokens) {
val sim = when {
q == d -> 1.0f
d.startsWith(q) || q.startsWith(d) -> 0.75f
d.contains(q) || q.contains(d) -> 0.5f
else -> 0f
}
bestTokenSim = max(bestTokenSim, sim)
if (bestTokenSim == 1.0f) break
}
totalMaxSim += bestTokenSim
}
return totalMaxSim / queryTokens.size
}
@Composable
override fun Content() {
val scheme = darkColorScheme(
primary = Color(0xFF64DFDF),
onPrimary = Color(0xFF002020),
primaryContainer = Color(0xFF004F4F),
onPrimaryContainer = Color(0xFF9EF2F2),
background = Color(0xFF101415),
surface = Color(0xFF101415),
surfaceContainer = Color(0xFF191F21),
surfaceContainerHigh = Color(0xFF232B2D),
onSurface = Color(0xFFE0E6E7),
onSurfaceVariant = Color(0xFFA3B0B2),
)
MaterialTheme(colorScheme = scheme) {
var tab by remember { mutableIntStateOf(0) }
val tabs = listOf("Memory", "Search", "Video", "Lore")
Scaffold(
topBar = {
Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
Row(
modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
horizontalArrangement = Arrangement.SpaceBetween,
verticalAlignment = Alignment.CenterVertically,
) {
Column {
Text("SuperHub", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
Text(statusBanner, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
}
Row(verticalAlignment = Alignment.CenterVertically) {
Text("Auto-Copy", style = MaterialTheme.typography.labelSmall)
Spacer(Modifier.width(6.dp))
Switch(
checked = autoIndexClipboard,
onCheckedChange = {
autoIndexClipboard = it
if (it) checkAndAutoIndexClipboard()
}
)
}
}
TabRow(selectedTabIndex = tab) {
tabs.forEachIndexed { i, title ->
Tab(
selected = tab == i,
onClick = { tab = i },
text = { Text(title, maxLines = 1, fontSize = 12.sp) }
)
}
}
}
},
containerColor = MaterialTheme.colorScheme.background,
) { inner ->
Box(Modifier.fillMaxSize().padding(inner)) {
when (tab) {
0 -> MemoryTab()
1 -> WebSearchTab()
2 -> VideoTab()
3 -> LoreTab()
}
}
}
}
}
@Composable
private fun MemoryTab() {
var query by remember { mutableStateOf("") }
var manualInput by remember { mutableStateOf("") }
val qTokens = remember(query) { tokenize(query) }
val ranked = remember(query, memories.size) {
if (qTokens.isEmpty()) {
memories.map { it to 1f }
} else {
memories.map { it to colbertMaxSimScore(qTokens, it.tokens) }
.filter { it.second > 0.15f }
.sortedByDescending { it.second }
}
}
LazyColumn(
contentPadding = PaddingValues(14.dp),
verticalArrangement = Arrangement.spacedBy(10.dp),
) {
item {
InputBox(value = query, onValueChange = { query = it }, placeholder = "ColBERT token search across ${memories.size} memories...")
}
item {
Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
Button(
onClick = {
val clip = readClipboard()
if (clip.isNotBlank()) {
indexText("Clipboard", clip)
statusBanner = "Indexed clipboard"
}
},
modifier = Modifier.weight(1f),
) { Text("Index Clipboard", fontSize = 12.sp) }
OutlinedButton(
onClick = {
val topContext = ranked.take(3).joinToString("\n---\n") { it.first.content }
if (topContext.isNotBlank()) copyToClipboard("Memory Context", topContext)
},
modifier = Modifier.weight(1f),
) { Text("Copy Top 3", fontSize = 12.sp) }
}
}
item {
Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
Box(Modifier.weight(1f)) {
InputBox(value = manualInput, onValueChange = { manualInput = it }, placeholder = "Or paste text to index...")
}
Button(onClick = {
if (manualInput.isNotBlank()) {
indexText("Manual", manualInput)
manualInput = ""
}
}) { Text("Save") }
}
}
items(ranked, key = { it.first.id }) { (item, score) ->
Surface(
shape = RoundedCornerShape(14.dp),
color = MaterialTheme.colorScheme.surfaceContainer,
modifier = Modifier.fillMaxWidth().clickable { copyToClipboard("Memory", item.content) },
) {
Column(Modifier.padding(12.dp)) {
Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
Text(
"${item.source} • Score ${(score * 100).toInt()}%",
style = MaterialTheme.typography.labelSmall,
color = MaterialTheme.colorScheme.primary,
)
Text(
"✕",
color = MaterialTheme.colorScheme.error,
modifier = Modifier.clickable { deleteMemory(item.id) }.padding(horizontal = 6.dp),
)
}
Spacer(Modifier.height(4.dp))
Text(item.content, style = MaterialTheme.typography.bodySmall, maxLines = 5, overflow = TextOverflow.Ellipsis)
}
}
}
}
}
@Composable
private fun WebSearchTab() {
var searchQuery by remember { mutableStateOf("") }
var results by remember { mutableStateOf<List>(emptyList()) }
var extractedPage by remember { mutableStateOf("") }
var loading by remember { mutableStateOf(false) }
LazyColumn(
contentPadding = PaddingValues(14.dp),
verticalArrangement = Arrangement.spacedBy(10.dp),
) {
item {
Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
Box(Modifier.weight(1f)) {
InputBox(value = searchQuery, onValueChange = { searchQuery = it }, placeholder = "Search the internet...")
}
Button(
enabled = !loading && searchQuery.isNotBlank(),
onClick = {
loading = true
extractedPage = ""
scope.launch {
results = runCatching { searchWeb(searchQuery) }.getOrDefault(emptyList())
loading = false
}
}
) { Text(if (loading) "..." else "Go") }
}
}
if (extractedPage.isNotBlank()) {
item {
Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
Button(onClick = { copyToClipboard("Web Article", extractedPage) }) { Text("Copy Text", fontSize = 12.sp) }
OutlinedButton(onClick = {
indexText("Web: $searchQuery", extractedPage)
statusBanner = "Saved article to memory"
}) { Text("Index to Memory", fontSize = 12.sp) }
}
Text(extractedPage, style = MaterialTheme.typography.bodySmall, maxLines = 14, overflow = TextOverflow.Ellipsis)
}
}
}
}
items(results) { res ->
Surface(
shape = RoundedCornerShape(14.dp),
color = MaterialTheme.colorScheme.surfaceContainer,
modifier = Modifier.fillMaxWidth().clickable {
loading = true
scope.launch {
extractedPage = runCatching { fetchCleanPage(res.url) }.getOrElse { "Failed to load page: ${it.message}" }
loading = false
}
},
) {
Column(Modifier.padding(12.dp)) {
Text(res.title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
Text(res.url, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
if (res.snippet.isNotBlank()) {
Spacer(Modifier.height(4.dp))
Text(res.snippet, style = MaterialTheme.typography.bodySmall, maxLines = 3)
}
}
}
}
}
}
@Composable
private fun VideoTab() {
var url by remember { mutableStateOf("") }
var transcript by remember { mutableStateOf("") }
var loading by remember { mutableStateOf(false) }
LazyColumn(
contentPadding = PaddingValues(14.dp),
verticalArrangement = Arrangement.spacedBy(10.dp),
) {
item {
InputBox(value = url, onValueChange = { url = it }, placeholder = "Paste YouTube or video URL...")
}
item {
Button(
enabled = !loading && url.isNotBlank(),
onClick = {
loading = true
scope.launch {
transcript = runCatching { fetchVideoTranscript(url) }
.getOrElse { "Could not read video page: ${it.message}" }
loading = false
}
},
modifier = Modifier.fillMaxWidth(),
) { Text(if (loading) "Reading video captions..." else "Extract Video Transcript & Info") }
}
if (transcript.isNotBlank()) {
item {
Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
Button(onClick = { copyToClipboard("Video Transcript", transcript) }, modifier = Modifier.weight(1f)) {
Text("Copy for AI", fontSize = 12.sp)
}
OutlinedButton(
onClick = {
indexText("Video: $url", transcript)
statusBanner = "Video indexed to memory"
},
modifier = Modifier.weight(1f),
) { Text("Index Video", fontSize = 12.sp) }
}
}
item {
Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
Text(transcript, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
}
}
}
}
}
@Composable
private fun LoreTab() {
var category by remember { mutableStateOf("Character") }
var name by remember { mutableStateOf("") }
var details by remember { mutableStateOf("") }
LazyColumn(
contentPadding = PaddingValues(14.dp),
verticalArrangement = Arrangement.spacedBy(10.dp),
) {
item {
Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
InputBox(value = category, onValueChange = { category = it }, placeholder = "Tag (Character, Room, Event...)")
InputBox(value = name, onValueChange = { name = it }, placeholder = "Name")
InputBox(value = details, onValueChange = { details = it }, placeholder = "Traits, rules, or backstory...")
Button(
onClick = {
addLore(category, name, details)
indexText("Lore [$category]: $name", details)
name = ""
details = ""
},
modifier = Modifier.fillMaxWidth(),
) { Text("Save Lore & Index") }
}
}
items(loreEntries, key = { it.id }) { entry ->
Surface(
shape = RoundedCornerShape(14.dp),
color = MaterialTheme.colorScheme.surfaceContainer,
modifier = Modifier.fillMaxWidth().clickable {
copyToClipboard(entry.name, "${entry.name} (${entry.category}): ${entry.details}")
},
) {
Column(Modifier.padding(12.dp)) {
Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
Text("[${entry.category}] ${entry.name}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
Text("✕", color = MaterialTheme.colorScheme.error, modifier = Modifier.clickable { deleteLore(entry.id) })
}
Spacer(Modifier.height(4.dp))
Text(entry.details, style = MaterialTheme.typography.bodySmall)
}
}
}
}
}
@Composable
private fun InputBox(value: String, onValueChange: (String) -> Unit, placeholder: String) {
Surface(
shape = RoundedCornerShape(12.dp),
color = MaterialTheme.colorScheme.surfaceContainerHigh,
modifier = Modifier.fillMaxWidth(),
) {
BasicTextField(
value = value,
onValueChange = onValueChange,
modifier = Modifier.fillMaxWidth().padding(12.dp),
textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp),
decorationBox = { inner ->
if (value.isEmpty()) Text(placeholder, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
inner()
}
)
}
}
@Serializable
data class MemoryChunk(
val id: String,
val source: String,
val content: String,
val tokens: List,
val timestamp: Long,
)
@Serializable
data class LoreEntry(
val id: String,
val category: String,
val name: String,
val details: String,
val timestamp: Long,
)
data class WebResult(val title: String, val url: String, val snippet: String)
}
