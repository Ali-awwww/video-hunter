package com.abumuadh.videohunter

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.fasterxml.jackson.databind.ObjectMapper
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.util.UUID
import kotlin.concurrent.thread

private val Emerald = Color(0xFF00C896)
private val Background = Color(0xFF0E1116)
private val Muted = Color(0xFF9AA4B2)

enum class Phase { IDLE, PREPARING, FETCHING_INFO, DOWNLOADING, SAVING, DONE, FAILED, CANCELLED }

data class DownloadUiState(
    val phase: Phase = Phase.IDLE,
    val title: String? = null,
    val platform: String? = null,
    val durationSec: Int = 0,
    val progress: Float = 0f,
    val etaSec: Long = -1,
    val speed: String? = null,
    val message: String? = null,
    val savedTo: String? = null,
) {
    val busy: Boolean get() = phase in setOf(Phase.PREPARING, Phase.FETCHING_INFO, Phase.DOWNLOADING, Phase.SAVING)
}

class MainActivity : ComponentActivity() {
    private lateinit var viewModel: DownloadViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sharedUrl = extractSharedUrl(intent)
        // ViewModel survives rotation: download state/controller live there, not in remember.
        viewModel = ViewModelProvider(this)[DownloadViewModel::class.java]
        viewModel.attach(applicationContext)
        // Fresh create (not rotation): a shared link must reach the same
        // ViewModel even if the field already holds an older link.
        if (savedInstanceState == null && sharedUrl.isNotBlank()) {
            viewModel.onSharedUrl(sharedUrl)
        }
        setContent { VideoHunterApp(viewModel) }
        thread(name = "engine-init") { initEngine(applicationContext) }
    }

    /**
     * launchMode=singleTask routes a share while this screen exists here
     * instead of creating a second Activity with its own ViewModel and
     * controller. The link goes to the same ViewModel: if a download is
     * busy it is kept pending (never a parallel download), otherwise it
     * replaces the field ready for the next download.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val sharedUrl = extractSharedUrl(intent)
        if (sharedUrl.isNotBlank() && ::viewModel.isInitialized) {
            viewModel.onSharedUrl(sharedUrl)
        }
    }

    private fun extractSharedUrl(intent: Intent?): String {
        val text = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        } ?: return ""
        return Regex("""https?://\S+""").find(text)?.value?.trimEnd('.', ',', ')') ?: ""
    }
}

/** Idempotent: YoutubeDL.init is synchronized; safe to call before every download. */
fun initEngine(context: Context): Boolean = runCatching {
    YoutubeDL.getInstance().init(context)
    FFmpeg.getInstance().init(context)
    val v = YoutubeDL.getInstance().version(context)
    android.util.Log.i("VideoHunter", "yt-dlp version: $v")
    true
}.onFailure { android.util.Log.e("VideoHunter", "init failed", it) }.getOrDefault(false)

@Composable
fun VideoHunterApp(viewModel: DownloadViewModel) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Emerald)) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Surface(modifier = Modifier.fillMaxSize(), color = Background) {
                HomeScreen(viewModel)
            }
        }
    }
}

/**
 * Holds the URL, UI state and the download controller across configuration
 * changes (rotation). Recreating the Activity re-reads this same instance,
 * so an in-flight download keeps its progress and a working cancel button.
 */
class DownloadViewModel : ViewModel() {
    var url by mutableStateOf("")
    var state by mutableStateOf(DownloadUiState())
        private set
    /** Link shared while busy; promoted to [url] when the operation ends. */
    var pendingSharedUrl by mutableStateOf<String?>(null)
        private set
    private var controller: DownloadController? = null

    private fun onState(newState: DownloadUiState) {
        state = newState
        if (!newState.busy) {
            pendingSharedUrl?.let {
                url = it
                pendingSharedUrl = null
            }
        }
    }

    /**
     * A link shared into the existing screen (onNewIntent). While busy it
     * must not start a second operation nor disturb the running one, so it
     * waits as [pendingSharedUrl]; when idle it fills the field at once.
     */
    fun onSharedUrl(shared: String) {
        val clean = shared.trim()
        if (clean.isBlank()) return
        if (state.busy) {
            pendingSharedUrl = clean
        } else {
            url = clean
            pendingSharedUrl = null
        }
    }

    fun attach(context: Context) {
        if (controller == null) {
            controller = DownloadController(context.applicationContext) { onState(it) }
        }
    }

    internal fun attachController(c: DownloadController) { controller = c }

    /** Test seam: same wiring as attach(), with a fake engine. */
    internal fun attachEngine(engine: DownloadEngine) {
        controller = DownloadController(null, engine) { onState(it) }
    }

    fun start() {
        if (state.busy) return
        val clean = url.trim()
        val error = validateUrl(clean)
        if (error != null) {
            state = DownloadUiState(phase = Phase.FAILED, message = error)
        } else {
            controller?.start(clean)
        }
    }

    /** User drops the waiting shared link; the running operation is untouched. */
    fun dismissPendingSharedUrl() { pendingSharedUrl = null }

    fun cancel() = controller?.cancel() ?: Unit
}

@Composable
private fun HomeScreen(viewModel: DownloadViewModel) {
    val context = LocalContext.current
    val url = viewModel.url
    val state = viewModel.state

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
    ) {
        Text("صائد الفيديو", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = Color.White)
        Spacer(Modifier.height(8.dp))
        Text("نزّل من يوتيوب وتيك توك وإنستغرام وكل المنصات", color = Muted)
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            value = url,
            onValueChange = { viewModel.url = it },
            label = { Text("الصق رابط الفيديو") },
            singleLine = false,
            maxLines = 3,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "حقل رابط الفيديو" },
            shape = RoundedCornerShape(16.dp),
        )
        viewModel.pendingSharedUrl?.let { pending ->
            Spacer(Modifier.height(8.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF2A2113)),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        "وصل رابط جديد أثناء العمل؛ لن يقاطع العملية الحالية ولن يبدأ تنزيل ثانٍ بالتوازي. سيُجهَّز في الحقل فور انتهائها:",
                        color = Color(0xFFFFC46B), fontSize = 13.sp,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(pending, color = Color.White, fontSize = 12.sp, maxLines = 2)
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { viewModel.dismissPendingSharedUrl() },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.semantics { contentDescription = "تجاهل الرابط المنتظر" },
                    ) { Text("تجاهل هذا الرابط") }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = { pasteFromClipboard(context)?.let { viewModel.url = it } },
                enabled = !state.busy,
                shape = RoundedCornerShape(16.dp),
            ) { Text("لصق من الحافظة") }
            if (url.isNotBlank() && !state.busy) {
                OutlinedButton(onClick = { viewModel.url = "" }, shape = RoundedCornerShape(16.dp)) { Text("مسح") }
            }
        }
        Spacer(Modifier.height(16.dp))
        if (state.busy) {
            OutlinedButton(
                onClick = { viewModel.cancel() },
                // Cancel works in every busy phase, including fetching info.
                enabled = true,
                modifier = Modifier.fillMaxWidth().height(56.dp)
                    .semantics { contentDescription = "زر إلغاء التنزيل" },
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(
                    "إلغاء",
                    fontSize = 18.sp, fontWeight = FontWeight.Bold,
                )
            }
        } else {
            Button(
                onClick = { viewModel.start() },
                modifier = Modifier.fillMaxWidth().height(56.dp)
                    .background(Emerald, RoundedCornerShape(16.dp))
                    .semantics { contentDescription = "زر التنزيل" },
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Emerald, contentColor = Color(0xFF04241B)),
            ) { Text("تنزيل", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
        }
        if (state.phase != Phase.IDLE) {
            Spacer(Modifier.height(20.dp))
            StatusCard(state)
        }
        Spacer(Modifier.height(20.dp))
        Text("يُحفظ التنزيل في مجلد التنزيلات/صائد الفيديو على هاتفك.", color = Muted, fontSize = 13.sp)
    }
}

@Composable
private fun StatusCard(state: DownloadUiState) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF161C24)),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            state.title?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Spacer(Modifier.height(4.dp))
            }
            val meta = listOfNotNull(
                state.platform?.takeIf { it.isNotBlank() },
                if (state.durationSec > 0) "المدة ${formatDuration(state.durationSec.toLong())}" else null,
            ).joinToString(" • ")
            if (meta.isNotEmpty()) {
                Text(meta, color = Muted, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
            }
            when (state.phase) {
                Phase.PREPARING -> Text("جارٍ تجهيز محرك التنزيل…", color = Color.White)
                Phase.FETCHING_INFO -> Text("جارٍ جلب معلومات الفيديو…", color = Color.White)
                Phase.DOWNLOADING -> {
                    LinearProgressIndicator(
                        progress = { state.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(8.dp),
                        color = Emerald,
                    )
                    Spacer(Modifier.height(8.dp))
                    val parts = listOfNotNull(
                        "٪${(state.progress * 100).toInt()}",
                        state.speed?.let { "السرعة $it" },
                        if (state.etaSec >= 0) "المتبقي ${formatDuration(state.etaSec)}" else null,
                    ).joinToString(" • ")
                    Text("جارٍ التنزيل… $parts", color = Color.White)
                }
                Phase.SAVING -> Text("اكتمل التنزيل، جارٍ الحفظ في التنزيلات…", color = Color.White)
                Phase.DONE -> Text(state.message ?: "تم التنزيل بنجاح ✅", color = Emerald, fontWeight = FontWeight.Bold)
                Phase.FAILED -> Text(state.message ?: "فشل التنزيل.", color = Color(0xFFFF7A7A))
                Phase.CANCELLED -> Text(state.message ?: "أُلغي التنزيل.", color = Color(0xFFFFC46B))
                Phase.IDLE -> Unit
            }
            state.savedTo?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, color = Muted, fontSize = 13.sp)
            }
        }
    }
}

private fun pasteFromClipboard(context: Context): String? {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip: ClipData = cm.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    val text = clip.getItemAt(0).coerceToText(context)?.toString()?.trim() ?: return null
    return Regex("""https?://\S+""").find(text)?.value ?: text.ifBlank { null }
}

/** Returns an Arabic error message, or null when the URL is acceptable. */
fun validateUrl(url: String): String? {
    if (url.isBlank()) return "الصق رابط الفيديو أولًا."
    val uri = runCatching { URI(url) }.getOrNull() ?: return "هذا الرابط غير صالح، تأكد منه وحاول مجددًا."
    if (uri.scheme !in listOf("http", "https")) return "يقبل التطبيق روابط http وhttps فقط."
    val host = uri.host?.lowercase() ?: return "هذا الرابط غير صالح، تأكد منه وحاول مجددًا."
    val local = host == "localhost" || host.endsWith(".local") ||
        host.startsWith("127.") || host.startsWith("10.") || host.startsWith("192.168.") ||
        Regex("""172\.(1[6-9]|2\d|3[01])\.""").containsMatchIn(host) || host == "::1"
    if (local) return "روابط الشبكة المحلية غير مدعومة."
    return null
}

fun formatDuration(totalSec: Long): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

data class VideoMeta(val title: String?, val platform: String?, val durationSec: Int)

/** Parses yt-dlp --dump-single-json output. Pure JVM so it is unit-testable. */
fun parseInfoJson(json: String): VideoMeta? = runCatching {
    val node = ObjectMapper().readTree(json.lineSequence().last { it.isNotBlank() })
    VideoMeta(
        title = node.path("title").textValue()?.ifBlank { node.path("fulltitle").textValue() },
        platform = node.path("extractor_key").textValue()?.ifBlank { node.path("extractor").textValue() },
        durationSec = node.path("duration").asInt(0),
    )
}.getOrNull()

/**
 * Engine seam: every operation takes the process id so it can be killed.
 * getInfo() in youtubedl-android has no process-id overload, so info is
 * fetched through execute(--dump-single-json) with the same id and a
 * socket timeout, making cancel work while fetching info too.
 */
interface DownloadEngine {
    fun init(): Boolean
    fun fetchInfo(url: String, processId: String): VideoMeta?
    fun download(url: String, processId: String, workDir: File, onProgress: (Float, Long, String?) -> Unit)
    fun cancel(processId: String)
}

class RealDownloadEngine(private val context: Context) : DownloadEngine {
    override fun init(): Boolean = initEngine(context)

    override fun fetchInfo(url: String, processId: String): VideoMeta? {
        val request = YoutubeDLRequest(url)
            .addOption("--no-playlist")
            .addOption("--dump-single-json")
            .addOption("--socket-timeout", "30")
            .addOption("--retries", "1")
        val response = YoutubeDL.getInstance().execute(request, processId)
        return parseInfoJson(response.out)
    }

    override fun download(url: String, processId: String, workDir: File, onProgress: (Float, Long, String?) -> Unit) {
        val request = YoutubeDLRequest(url)
            .addOption("--no-playlist")
            .addOption("-f", "bv*+ba/b")
            .addOption("--merge-output-format", "mp4")
            .addOption("--socket-timeout", "30")
            .addOption("--retries", "3")
            .addOption("-o", File(workDir, "%(title).120B [%(id)s].%(ext)s").absolutePath)
        YoutubeDL.getInstance().execute(request, processId) { progress, etaSeconds, line ->
            val speed = Regex("""at\s+(\S+/s)""").find(line)?.groupValues?.get(1)
            onProgress((progress / 100f).coerceIn(0f, 1f), etaSeconds, speed)
        }
    }

    override fun cancel(processId: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
    }
}

/** Thrown when the user cancels while the downloaded file is being saved. */
class SaveCancelledException : Exception("save cancelled")

/** A file published to Downloads; [delete] removes the published copy. */
class SavedDownload(val location: String, private val deleter: () -> Unit) {
    fun delete() = runCatching { deleter() }
}

/**
 * Copies in chunks, checking [isCancelled] between chunks so cancelling
 * during a large save stops promptly instead of publishing anyway.
 */
internal fun copyWithCancel(
    input: InputStream,
    output: OutputStream,
    isCancelled: () -> Boolean,
) {
    val buffer = ByteArray(64 * 1024)
    while (true) {
        if (isCancelled()) throw SaveCancelledException()
        val read = input.read(buffer)
        if (read < 0) break
        output.write(buffer, 0, read)
    }
    if (isCancelled()) throw SaveCancelledException()
}

class DownloadController(
    private val context: Context?,
    private val engine: DownloadEngine = RealDownloadEngine(context!!),
    // Test seams: publish step and work dir, so SAVING-phase cancel is testable.
    private val saver: ((File, () -> Boolean) -> SavedDownload)? = null,
    private val workDirProvider: ((String) -> File)? = null,
    private val onState: (DownloadUiState) -> Unit,
) {
    @Volatile private var processId: String? = null
    @Volatile private var cancelled = false

    fun cancel() {
        cancelled = true
        processId?.let { engine.cancel(it) }
    }

    fun start(url: String) {
        cancelled = false
        val id = UUID.randomUUID().toString()
        processId = id
        thread(name = "download") { runDownload(url, id) }
    }

    private fun runDownload(url: String, id: String) {
        var state = DownloadUiState(phase = Phase.PREPARING)
        onState(state)
        if (!engine.init()) {
            onState(state.copy(phase = Phase.FAILED, message = "تعذّر تجهيز محرك التنزيل على هذا الهاتف. أعد تشغيل التطبيق وحاول مجددًا."))
            return
        }
        if (cancelled) {
            onState(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
            return
        }
        // 1) Info (best effort: some sites fail info but still download).
        //    Cancellable: same process id + socket timeout as the download.
        state = state.copy(phase = Phase.FETCHING_INFO)
        onState(state)
        runCatching { engine.fetchInfo(url, id) }
            .onSuccess { meta ->
                if (meta != null) {
                    state = state.copy(title = meta.title, platform = meta.platform, durationSec = meta.durationSec)
                    onState(state)
                }
            }
            .onFailure { android.util.Log.w("VideoHunter", "fetchInfo failed, continuing", it) }
        if (cancelled) {
            onState(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
            return
        }

        // 2) Download into a private temp dir, then publish to Downloads via MediaStore.
        val workDir = (workDirProvider?.invoke(id)
            ?: File(context!!.cacheDir, "downloads/$id")).apply { mkdirs() }
        try {
            state = state.copy(phase = Phase.DOWNLOADING, progress = 0f)
            onState(state)
            engine.download(url, id, workDir) { progress, etaSeconds, speed ->
                state = state.copy(
                    phase = Phase.DOWNLOADING,
                    progress = progress,
                    etaSec = etaSeconds,
                    speed = speed ?: state.speed,
                )
                onState(state)
            }
            if (cancelled) {
                onState(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
                return
            }
            val file = workDir.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
                ?.maxByOrNull { it.length() }
            if (file == null || file.length() == 0L) {
                onState(state.copy(phase = Phase.FAILED, message = "انتهى التنزيل دون ملف. قد يكون الرابط غير مدعوم أو المحتوى محميًا."))
                return
            }
            state = state.copy(phase = Phase.SAVING, progress = 1f)
            onState(state)
            // Cancel stays live during SAVING: the copy checks it per chunk,
            // and a cancel landing after publishing deletes the published
            // copy instead of reporting success.
            val saved = saver?.invoke(file) { cancelled } ?: saveToDownloads(file)
            if (cancelled) {
                saved.delete()
                onState(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
                return
            }
            onState(
                state.copy(
                    phase = Phase.DONE,
                    message = "تم التنزيل بنجاح ✅",
                    savedTo = saved.location,
                ),
            )
        } catch (e: SaveCancelledException) {
            onState(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
        } catch (e: YoutubeDL.CanceledException) {
            onState(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
        } catch (e: Exception) {
            android.util.Log.e("VideoHunter", "download failed", e)
            if (cancelled) {
                onState(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
            } else {
                onState(state.copy(phase = Phase.FAILED, message = friendlyError(e)))
            }
        } finally {
            workDir.deleteRecursively()
            if (processId == id) processId = null
        }
    }

    /**
     * Publishes [file] to Downloads/صائد الفيديو via MediaStore (Android 10+, no storage
     * permission needed). Falls back to the app-specific external Downloads folder.
     * Returns a human-readable Arabic location.
     */
    private fun saveToDownloads(file: File): SavedDownload {
        val mime = when (file.extension.lowercase()) {
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            else -> "application/octet-stream"
        }
        runCatching {
            val resolver = context!!.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(
                    MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/صائد الفيديو",
                )
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore insert returned null")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    file.inputStream().use { copyWithCancel(it, out) { cancelled } }
                } ?: error("openOutputStream returned null")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                // Includes cancel mid-copy: the pending row must not survive.
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            return SavedDownload("حُفظ في: التنزيلات/صائد الفيديو/${file.name}") {
                resolver.delete(uri, null, null)
            }
        }.onFailure {
            // A user cancel is not a MediaStore failure: never fall back.
            if (it is SaveCancelledException) throw it
            android.util.Log.w("VideoHunter", "MediaStore save failed, falling back", it)
        }

        val dir = File(
            context!!.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context!!.filesDir,
            "صائد الفيديو",
        ).apply { mkdirs() }
        val dest = File(dir, file.name)
        try {
            dest.outputStream().use { out ->
                file.inputStream().use { copyWithCancel(it, out) { cancelled } }
            }
        } catch (e: Exception) {
            runCatching { dest.delete() }
            throw e
        }
        return SavedDownload("حُفظ في مجلد التطبيق: ${dest.absolutePath}") { dest.delete() }
    }

    private fun friendlyError(e: Exception): String {
        val raw = (e.message ?: "").lowercase()
        return when {
            "unsupported url" in raw ->
                "هذه المنصة أو هذا الرابط غير مدعوم بعد. جرّب رابطًا مباشرًا للفيديو."
            "private" in raw || "login" in raw || "sign in" in raw || "cookies" in raw ->
                "هذا المحتوى خاص أو يتطلب تسجيل دخول، ولا يمكن تنزيله حاليًا."
            "unavailable" in raw || "not available" in raw || "removed" in raw || "404" in raw ->
                "الفيديو غير متاح: قد يكون محذوفًا أو مقيدًا في بلدك."
            "unable to download" in raw || "network" in raw || "timed out" in raw ||
                "connection" in raw || "name resolution" in raw ->
                "تعذّر الاتصال بالمنصة. تحقق من الإنترنت وحاول مجددًا."
            "age" in raw || "confirm your age" in raw ->
                "هذا المحتوى مقيد بالعمر ويتطلب حسابًا مسجلًا."
            else -> {
                val detail = e.message?.lineSequence()?.lastOrNull { it.isNotBlank() }?.take(180)
                "فشل التنزيل." + (detail?.let { "\nتفاصيل: $it" } ?: "")
            }
        }
    }
}
