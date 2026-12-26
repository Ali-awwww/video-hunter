package com.abumuadh.videohunter

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.content.pm.ActivityInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.widget.VideoView
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Slider
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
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
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.net.HttpURLConnection
import java.net.IDN
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Emerald = Color(0xFF00C896)
private val Background = Color(0xFF0E1116)
private val Muted = Color(0xFF9AA4B2)

enum class Phase { IDLE, PREPARING, FETCHING_INFO, CHOOSING_QUALITY, DOWNLOADING, SAVING, DONE, FAILED, CANCELLED }

/** Which part of a (possibly two-file) download is running right now. */
enum class DownloadStage { DOWNLOADING, VIDEO, AUDIO, MERGING }

data class DownloadUiState(
    val phase: Phase = Phase.IDLE,
    val title: String? = null,
    val platform: String? = null,
    val durationSec: Int = 0,
    val progress: Float = 0f,
    val stage: DownloadStage? = null,
    val etaSec: Long = -1,
    val speed: String? = null,
    val message: String? = null,
    val savedTo: String? = null,
    val savedUri: String? = null,
    val qualityOptions: List<QualityOption> = emptyList(),
    /**
     * Transient side message (e.g. empty clipboard) shown alongside the
     * card, never instead of it: replacing the whole state for it wiped
     * a DONE card's savedUri/savedTo/title and its «شغّل الآن» button
     * (كونان 3017).
     */
    val notice: String? = null,
) {
    val busy: Boolean get() = phase in setOf(Phase.PREPARING, Phase.FETCHING_INFO, Phase.CHOOSING_QUALITY, Phase.DOWNLOADING, Phase.SAVING)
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
        // ViewModel even if the field already holds an older link. On a
        // restore (rotation, process death) the link comes back from the
        // ViewModel's SavedStateHandle instead, so re-applying the intent
        // would refill a field the user cleared or overwrite a newer link.
        viewModel.onCreateSharedUrl(sharedUrl, restored = savedInstanceState != null)
        setContent { VideoHunterApp(viewModel) }
        thread(name = "engine-init") { initEngine(applicationContext) }
        // A process killed mid-download never runs the finally that
        // deletes its cache work dir, so orphans would eat storage
        // until the system purges the cache. Sweep them at startup;
        // the running operation's dir (if any) is kept.
        thread(name = "cache-sweep") {
            DownloadController.sweepOrphanWorkDirs(
                File(applicationContext.cacheDir, "downloads"),
            )
        }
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
        return sharedUrlFromText(text)
    }
}

/** آخر سبب مفهوم لفشل تجهيز المحرك، لعرضه على المستخدم بدل رسالة عامة. */
@Volatile
var lastEngineInitError: String? = null
    private set

/**
 * قصّ عند [limit] وحدة UTF-16 دون ترك نصف إيموجي وحيدًا: take العادية
 * قد تقسم زوج surrogate عند الحد فيظهر حرف تالف، فإذا انتهى القصّ
 * بنصف أول وحيد حُذف أيضًا.
 */
internal fun String.takeSafe(limit: Int): String {
    if (length <= limit) return this
    var end = limit
    if (end > 0 && this[end - 1].isHighSurrogate()) end--
    return substring(0, end)
}

/**
 * يصنّف فشل تهيئة المحرك إلى سبب واضح للمستخدم، مع سطر تشخيصي صغير
 * (نوع الاستثناء ورسالته) حتى يظهر السبب الحقيقي من لقطة واحدة.
 */
fun classifyEngineInitError(error: Throwable): String {
    val chain = generateSequence(error) { it.cause }.take(5).toList()
    val main = when {
        chain.any { it is UnsatisfiedLinkError } ->
            "تعذّر تحميل مكتبات محرك التنزيل الأصلية على هذا الهاتف. أعد تثبيت التطبيق من المعرض ثم حاول مجددًا."
        chain.any { it is java.io.IOException } ->
            "تعذّر تجهيز محرك التنزيل، وقد تكون مساحة التخزين غير كافية. حرّر مساحة على الهاتف ثم حاول مجددًا."
        else ->
            "تعذّر تجهيز محرك التنزيل على هذا الهاتف. أعد تشغيل التطبيق وحاول مجددًا."
    }
    val detail = chain.joinToString(" ← ") {
        val msg = it.message?.takeSafe(120)?.replace('\n', ' ')
        if (msg.isNullOrBlank()) it.javaClass.simpleName else "${it.javaClass.simpleName}: $msg"
    }
    return "$main\nتفصيل تقني: $detail"
}

/** Idempotent: YoutubeDL.init is synchronized; safe to call before every download. */
fun initEngine(context: Context): Boolean = runCatching {
    YoutubeDL.getInstance().init(context)
    FFmpeg.getInstance().init(context)
    val v = YoutubeDL.getInstance().version(context)
    android.util.Log.i("VideoHunter", "yt-dlp version: $v")
    lastEngineInitError = null
    true
}.onFailure {
    // السبب الحقيقي كاملًا في السجل الداخلي، وسبب مصنّف واضح للمستخدم.
    android.util.Log.e("VideoHunter", "init failed", it)
    lastEngineInitError = classifyEngineInitError(it)
}.getOrDefault(false)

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
class DownloadViewModel(
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {
    // url and pendingSharedUrl live in the SavedStateHandle, not only in
    // memory: after process death the Activity is recreated with the
    // original ACTION_SEND/ACTION_VIEW intent and a non-null saved state,
    // and a plain in-memory field came back empty, losing the shared
    // link. Every write is mirrored into the handle, so a restore brings
    // back exactly what the field held (including a deliberate clear).
    private val urlState = mutableStateOf(savedStateHandle.get<String>(KEY_URL) ?: "")
    var url: String
        get() = urlState.value
        set(value) {
            urlState.value = value
            savedStateHandle[KEY_URL] = value
        }
    var state by mutableStateOf(DownloadUiState())
        // internal set: test seam, like attachEngine, so a test can put
        // the screen in DONE and then exercise paste over it.
        internal set
    /** Link shared while busy; promoted to [url] when the operation ends. */
    private val pendingState =
        mutableStateOf(savedStateHandle.get<String>(KEY_PENDING_URL))
    var pendingSharedUrl: String?
        get() = pendingState.value
        private set(value) {
            pendingState.value = value
            savedStateHandle[KEY_PENDING_URL] = value
        }
    private var controller: DownloadController? = null

    init {
        // A pending link restored after process death has no running
        // operation to wait for (state starts IDLE), so promote it now
        // instead of leaving it waiting forever.
        pendingSharedUrl?.let {
            url = it
            pendingSharedUrl = null
        }
    }

    /**
     * The shared link of the creating intent. Applied only on a fresh
     * create: on a restore the SavedStateHandle already holds the field
     * as the user left it, and re-applying the (possibly older) intent
     * link would refill a cleared field or overwrite a newer link.
     */
    fun onCreateSharedUrl(shared: String, restored: Boolean) {
        if (!restored) onSharedUrl(shared)
    }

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

    /** Test seam: same wiring as attach(), with a fake engine, no network. */
    internal fun attachEngine(engine: DownloadEngine) {
        controller = DownloadController(null, engine, redirectChecker = { _, _ -> null }) { onState(it) }
    }

    fun start() {
        if (state.busy) return
        // Manual paste (keyboard) can carry text around the link, e.g.
        // «شاهد هذا https://…»; extract the link the same way share and
        // the clipboard button already do. No link at all keeps the
        // empty-field message; a non-http(s) scheme still reaches
        // validateUrl so its specific message is preserved.
        val raw = url.trim()
        val extracted = extractUrlFromText(raw)
        // http links are upgraded to https before validation, probing and
        // download (see upgradeToHttps); the field shows the upgraded link.
        // A non-http(s) scheme surrounded by text («شاهد هذا ftp://…») must
        // reach validateUrl as the link alone: passing the whole text made
        // URI throw on the spaces and showed «هذا الرابط غير صالح» instead
        // of the https-only message.
        val clean = upgradeToHttps(extracted ?: extractAnySchemeUrl(raw) ?: "")
        if (extracted != null && clean != url) url = clean
        // A filled field with no extractable link (scheme-less host like
        // www.youtube.com/…, or plain text) is an invalid link, not an
        // empty field: «الصق رابط الفيديو أولًا» while text sits in the
        // field reads as the app ignoring what the user typed.
        val error = if (clean.isBlank() && raw.isNotBlank()) INVALID_URL_ERROR
            else validateUrl(clean)
        if (error != null) {
            state = DownloadUiState(phase = Phase.FAILED, message = error)
        } else if (controller?.start(clean) == false) {
            // A previous operation (e.g. cancelled by leaving the app) is
            // still winding down in this process; the shared guard refused
            // a parallel start instead of silently doing nothing.
            state = DownloadUiState(
                phase = Phase.CANCELLED,
                message = "تنزيل سابق ما زال قيد الإلغاء. انتظر لحظة وحاول مجددًا.",
            )
        }
    }

    /**
     * Leaving the app for good (back from home) clears this ViewModel.
     * Cancel the operation instead of orphaning it: the worker thread
     * would otherwise wait forever on the quality latch with no UI to
     * choose or cancel, or keep downloading with no progress or cancel,
     * and a reopened screen could start a parallel download over it.
     * Rotation does not clear the ViewModel, so in-flight downloads
     * still survive recreation untouched.
     */
    public override fun onCleared() {
        controller?.cancel()
        controller = null
        super.onCleared()
    }

    /** User drops the waiting shared link; the running operation is untouched. */
    fun dismissPendingSharedUrl() { pendingSharedUrl = null }

    /**
     * «لصق من الحافظة» tapped. An empty or non-text clipboard used to do
     * nothing at all, so the button looked broken (كونان 3015): show a
     * clear Arabic message and leave the field exactly as it was. The
     * message rides in [DownloadUiState.notice] beside the current card
     * instead of replacing the whole state, which after a successful
     * download wiped the DONE card and its «شغّل الآن» button
     * (كونان 3017). Text (a link, or text around it already extracted)
     * fills the field as before and clears any stale notice.
     */
    fun onPasteFromClipboard(text: String?) {
        if (state.busy) return
        if (text.isNullOrBlank()) {
            state = state.copy(notice = EMPTY_CLIPBOARD_MESSAGE)
        } else {
            url = text
            if (state.notice != null) state = state.copy(notice = null)
        }
    }

    /**
     * A library row was deleted. When it is the very file the DONE card
     * points at, the card must stop offering «شغّل الآن» and «حُفظ في…»
     * for a file that no longer exists; deleting any other row, or a
     * failed delete, leaves the card exactly as it was.
     */
    fun onLibraryDeleted(uri: String, deleted: Boolean) {
        state = stateAfterLibraryDelete(state, uri, deleted)
    }

    fun cancel() = controller?.cancel() ?: Unit

    fun chooseQuality(option: QualityOption) = controller?.chooseQuality(option) ?: Unit

    private companion object {
        const val KEY_URL = "url"
        const val KEY_PENDING_URL = "pendingSharedUrl"
    }
}

@Composable
private fun HomeScreen(viewModel: DownloadViewModel) {
    val context = LocalContext.current
    val url = viewModel.url
    val state = viewModel.state
    // Saveable: an activity recreation (rotation not covered by
    // configChanges, process death) must return to the player, not home.
    var playing by rememberSaveable(stateSaver = DownloadedVideoSaver) {
        mutableStateOf<DownloadedVideo?>(null)
    }
    var downloads by remember { mutableStateOf<List<DownloadedVideo>>(emptyList()) }
    // Starts loading: the entry refresh below always runs, so the first
    // frame must say «جارٍ التحميل» not «لا فيديوهات» for a full library.
    var libraryLoading by remember { mutableStateOf(true) }
    var libraryFailed by remember { mutableStateOf(false) }
    val libraryGate = remember { LibraryRefreshGate() }
    // Row awaiting delete confirmation, and the last delete failure to show.
    var pendingDelete by remember { mutableStateOf<DownloadedVideo?>(null) }
    var deleteError by remember { mutableStateOf<String?>(null) }
    // Uris whose delete is in flight: their rows show «جارٍ الحذف…» with
    // play/delete disabled, and a second confirm for the same row is
    // refused instead of deleting an already-gone file and showing a
    // false «تعذّر حذف» after the first delete succeeded.
    var deletingUris by remember { mutableStateOf<Set<String>>(emptySet()) }
    val scope = rememberCoroutineScope()
    // The MediaStore query and fallback listFiles run on IO so entering
    // the screen or tapping refresh never freezes the UI, however many
    // downloads exist. One refresh at a time; the button shows it.
    fun refreshLibrary(manual: Boolean = false) {
        // A manual refresh is the user following the delete-failure
        // message's own instruction («حدّث القائمة وحاول مجددًا»), so
        // starting one clears that message instead of leaving it under
        // the refreshed list asking for another refresh. Automatic
        // refreshes (entry, DONE, post-delete) keep it: the post-delete
        // refresh runs right after a failed delete sets the message and
        // must not erase it before the user ever sees it.
        deleteError = deleteErrorAfterLibraryRefresh(deleteError, manual)
        // A request during a running query (download DONE, post-delete)
        // must not be dropped: the gate marks it pending and the running
        // refresh re-queries once after finishing, so a just-saved video
        // appears and a just-deleted row is not resurrected by the stale
        // in-flight query. A result a newer pending request has already
        // superseded is never assigned at all: assigning it first and
        // re-querying after would briefly resurrect the deleted row
        // with its play/delete buttons enabled again.
        if (!libraryGate.request()) return
        libraryLoading = true
        scope.launch {
            try {
                var rerun = true
                while (rerun) {
                    try {
                        val result = loadLibrary { queryDownloads(context) }
                        freshLibraryResult(result, libraryGate)?.let { fresh ->
                            downloads = fresh.items
                            libraryFailed = fresh.failed
                        }
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        // A failed query is an error state with retry,
                        // never a silently empty library. A superseded
                        // failure is not shown either: the pending
                        // re-query decides the state.
                        if (!libraryGate.hasPendingRefresh()) libraryFailed = true
                    }
                    rerun = libraryGate.finish()
                }
            } finally {
                libraryGate.reset()
                libraryLoading = false
            }
        }
    }
    // Refresh the library on first mount whatever the download phase:
    // downloads/libraryLoading are plain remember, so an activity
    // recreation (language/theme/font-size change) restarts them
    // empty/loading while the surviving ViewModel may still hold
    // FAILED or CANCELLED — gating the entry refresh on the phase
    // would then never query and «جارٍ تحميل…» would stick with the
    // refresh button disabled. A completed download refreshes again.
    LaunchedEffect(Unit) {
        refreshLibrary()
    }
    LaunchedEffect(state.phase) {
        if (state.phase == Phase.DONE) {
            refreshLibrary()
        }
    }
    // Playing from the library while info is fetched used to hide the
    // quality rows and the cancel button when CHOOSING_QUALITY arrived:
    // the download thread waited on the quality latch with no UI in the
    // player to choose or cancel. Return home the moment the choice is
    // needed (also covers tapping play during CHOOSING_QUALITY itself,
    // since this effect re-runs when playing changes). Watching during
    // the other busy phases stays allowed: nothing waits on the user.
    LaunchedEffect(state.phase, playing) {
        if (playerMustReturnHome(playing != null, state.phase)) {
            playing = null
        }
    }
    playing?.let { video ->
        // Keyed by uri: a different video gets a fresh player (fresh
        // VideoView and non-saveable state too), never the previous
        // video's position, paused state or fullscreen.
        key(video.uri) {
            PlayerScreen(video) { playing = null }
        }
        return
    }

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
                onClick = { viewModel.onPasteFromClipboard(pasteFromClipboard(context)) },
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
        if (state.phase != Phase.IDLE || state.notice != null) {
            Spacer(Modifier.height(20.dp))
            StatusCard(
                state,
                onChooseQuality = { viewModel.chooseQuality(it) },
                onPlayNow = {
                    state.savedUri?.let { uri ->
                        playing = DownloadedVideo(state.title ?: "الفيديو المنزّل", 1, 0, uri)
                    }
                },
            )
        }
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("فيديوهاتي المنزّلة", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            OutlinedButton(
                onClick = { refreshLibrary(manual = true) },
                enabled = !libraryLoading,
                shape = RoundedCornerShape(12.dp),
            ) { Text(if (libraryLoading) "جارٍ التحديث…" else "تحديث") }
        }
        Spacer(Modifier.height(8.dp))
        // Three distinct list states: still loading, query failed (with
        // retry), and truly empty after a successful query. A full
        // library must never read «لا فيديوهات» while it loads, and a
        // failed query must never masquerade as an empty library.
        when (libraryListState(libraryLoading, libraryFailed, downloads.size)) {
            LibraryListState.LOADING ->
                Text("جارٍ تحميل فيديوهاتك المنزّلة…", color = Muted, fontSize = 13.sp)
            LibraryListState.ERROR -> {
                Text(
                    "تعذّر تحميل قائمة الفيديوهات المنزّلة. تحقق ثم أعد المحاولة.",
                    color = Color(0xFFFF8A80), fontSize = 13.sp,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { refreshLibrary(manual = true) },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.semantics { contentDescription = "إعادة محاولة تحميل المكتبة" },
                ) { Text("إعادة المحاولة") }
            }
            LibraryListState.EMPTY ->
                Text("لا فيديوهات منزّلة بعد. نزّل أول فيديو وسيظهر هنا للتشغيل.", color = Muted, fontSize = 13.sp)
            LibraryListState.CONTENT -> {
            if (libraryFailed) {
                // Partial failure: show what loaded, but say so honestly.
                Text(
                    "تعذّر تحميل جزء من القائمة؛ قد تكون فيديوهات أخرى غير ظاهرة.",
                    color = Color(0xFFFF8A80), fontSize = 13.sp,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { refreshLibrary(manual = true) },
                    enabled = !libraryLoading,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.semantics { contentDescription = "إعادة محاولة تحميل المكتبة" },
                ) { Text("إعادة المحاولة") }
                Spacer(Modifier.height(8.dp))
            }
            downloads.forEach { video ->
                Card(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF161C24)),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(video.name, color = Color.White, fontSize = 14.sp, maxLines = 2)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            listOfNotNull(formatSize(video.sizeBytes), "اضغط تشغيل للمشاهدة داخل التطبيق")
                                .joinToString(" • "),
                            color = Muted, fontSize = 12.sp,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            val deleting = video.uri in deletingUris
                            Button(
                                onClick = { playing = video },
                                enabled = !deleting,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Emerald, contentColor = Color(0xFF04241B)),
                                modifier = Modifier.semantics { contentDescription = "تشغيل ${video.name}" },
                            ) { Text("▶ تشغيل", fontWeight = FontWeight.Bold) }
                            // Player errors tell the user to delete a corrupt
                            // file from here, so every row must offer it.
                            OutlinedButton(
                                onClick = { pendingDelete = video },
                                enabled = !deleting,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.semantics { contentDescription = "حذف ${video.name}" },
                            ) {
                                Text(
                                    if (deleting) "جارٍ الحذف…" else "حذف",
                                    color = Color(0xFFFF8A80), fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
            }
            }
        }
        deleteError?.let { error ->
            Spacer(Modifier.height(8.dp))
            Text(error, color = Color(0xFFFF8A80), fontSize = 13.sp)
        }
        Spacer(Modifier.height(20.dp))
        Text("يُحفظ التنزيل في مجلد التنزيلات/صائد الفيديو على هاتفك.", color = Muted, fontSize = 13.sp)
    }

    pendingDelete?.let { video ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("حذف هذا الفيديو؟") },
            text = { Text("سيُحذف «${video.name}» من هاتفك نهائيًا. لا يمكن التراجع عن الحذف.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        // A second confirm for a row already being deleted
                        // must not run: the file is (being) gone, so it
                        // would only report a false failure. The row's
                        // buttons are disabled too; this guards the dialog.
                        val started = beginLibraryDelete(deletingUris, video.uri)
                        if (started != null) {
                            deletingUris = started
                            deleteError = null
                            scope.launch {
                                try {
                                    val deleted = loadLibrary { deleteDownloadFile(context, video) }
                                    // Apply the outcome to the list as it is
                                    // now, not the list captured at confirm
                                    // time: two concurrent deletes each
                                    // filtering a stale snapshot would let
                                    // the later assignment resurrect the
                                    // row the earlier one removed.
                                    downloads = applyDeleteOutcome(downloads, video, deleted)
                                    // The DONE card may point at this very
                                    // file: clear its play button and
                                    // «حُفظ في…» line with the row.
                                    viewModel.onLibraryDeleted(video.uri, deleted)
                                    if (!deleted) {
                                        deleteError = "تعذّر حذف «${video.name}». حدّث القائمة وحاول مجددًا."
                                    }
                                } finally {
                                    deletingUris = finishLibraryDelete(deletingUris, video.uri)
                                }
                                refreshLibrary()
                            }
                        }
                    },
                    modifier = Modifier.semantics { contentDescription = "تأكيد حذف ${video.name}" },
                ) { Text("حذف نهائيًا", color = Color(0xFFFF8A80), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDelete = null },
                    modifier = Modifier.semantics { contentDescription = "إلغاء الحذف" },
                ) { Text("إلغاء") }
            },
        )
    }
}

/** منطقة حية مهذبة: قارئ الشاشة يعلن تغيّر النص دون مقاطعة. */
private fun Modifier.liveRegionPolite(): Modifier =
    semantics { liveRegion = LiveRegionMode.Polite }

// عيب كونان 2557: نصوص المراحل والنتيجة مناطق حية مهذبة
// (liveRegion=Polite) فيسمع TalkBack اختيار الجودة والنجاح
// والفشل والإلغاء دون المرور على البطاقة، ودون إعلان كل نسبة.
@Composable
private fun StatusCard(
    state: DownloadUiState,
    onChooseQuality: (QualityOption) -> Unit = {},
    onPlayNow: () -> Unit = {},
) {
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
                Phase.CHOOSING_QUALITY -> {
                    Text("اختر جودة التنزيل:", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.liveRegionPolite())
                    Spacer(Modifier.height(10.dp))
                    state.qualityOptions.forEach { option ->
                        OutlinedButton(
                            onClick = { onChooseQuality(option) },
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                                .semantics { contentDescription = "جودة ${option.label}" },
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Text(option.label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                Text(option.detail, color = Muted, fontSize = 12.sp)
                            }
                        }
                    }
                    Text("زر الإلغاء في الأعلى يعود دون تنزيل.", color = Muted, fontSize = 12.sp)
                }
                Phase.PREPARING -> Text("جارٍ تجهيز محرك التنزيل…", color = Color.White, modifier = Modifier.liveRegionPolite())
                Phase.FETCHING_INFO -> Text("جارٍ جلب معلومات الفيديو…", color = Color.White, modifier = Modifier.liveRegionPolite())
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
                    val stageText = when (state.stage) {
                        DownloadStage.VIDEO -> "جارٍ تنزيل الفيديو…"
                        DownloadStage.AUDIO -> "جارٍ تنزيل الصوت…"
                        DownloadStage.MERGING -> "جارٍ الدمج…"
                        else -> "جارٍ التنزيل…"
                    }
                    // المرحلة وحدها منطقة حية؛ النسبة والسرعة تتغيران كل
                    // تحديث فلا تُعلنان حتى لا يثرثر قارئ الشاشة.
                    Text(stageText, color = Color.White, modifier = Modifier.liveRegionPolite())
                    Text(parts, color = Color.White)
                }
                Phase.SAVING -> Text("اكتمل التنزيل، جارٍ الحفظ في التنزيلات…", color = Color.White, modifier = Modifier.liveRegionPolite())
                Phase.DONE -> Text(state.message ?: "تم التنزيل بنجاح ✅", color = Emerald, fontWeight = FontWeight.Bold, modifier = Modifier.liveRegionPolite())
                Phase.FAILED -> Text(state.message ?: "فشل التنزيل.", color = Color(0xFFFF7A7A), modifier = Modifier.liveRegionPolite())
                Phase.CANCELLED -> Text(state.message ?: "أُلغي التنزيل.", color = Color(0xFFFFC46B), modifier = Modifier.liveRegionPolite())
                Phase.IDLE -> Unit
            }
            state.notice?.let {
                if (state.phase != Phase.IDLE) Spacer(Modifier.height(6.dp))
                Text(it, color = Color(0xFFFFC46B), modifier = Modifier.liveRegionPolite())
            }
            state.savedTo?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, color = Muted, fontSize = 13.sp)
            }
            if (state.phase == Phase.DONE && state.savedUri != null) {
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onPlayNow,
                    modifier = Modifier.fillMaxWidth().height(50.dp)
                        .semantics { contentDescription = "شغّل الفيديو الآن" },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Emerald, contentColor = Color(0xFF04241B)),
                ) { Text("▶ شغّل الآن", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
            }
        }
    }
}


/**
 * Self-rescheduling poll loop with a clean stop: [start] is idempotent
 * (re-entry never creates a second loop) and [stop] removes the pending
 * tick so nothing runs after the owner is gone.
 */
internal class PlayerPollLoop(
    private val post: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit,
    private val intervalMs: Long = 500,
    private val onTick: () -> Unit,
) {
    private var running = false
    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            onTick()
            if (running) post(this, intervalMs)
        }
    }

    fun start() {
        if (running) return
        running = true
        remove(tick)
        post(tick, 0)
    }

    fun stop() {
        running = false
        remove(tick)
    }
}

/**
 * Whether a poll tick may write the player's real position into the
 * slider state. While the user drags the seek slider the preview
 * position is theirs: a tick writing currentPosition mid-drag snapped
 * the thumb back to the pre-seek spot and fought the drag. Pure for
 * tests.
 */
internal fun playerPollWritesPosition(
    prepared: Boolean,
    completed: Boolean,
    dragging: Boolean,
): Boolean = prepared && !completed && !dragging

/** Light in-app player: play/pause, seek slider, fullscreen toggle, back. */
@Composable
private fun PlayerScreen(video: DownloadedVideo, onBack: () -> Unit) {
    val context = LocalContext.current
    var videoView by remember { mutableStateOf<VideoView?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    // Saveable player state, keyed by this video's uri: recreation
    // (fullscreen rotation on a build without configChanges, process
    // death, theme change) restores the same video at the same position,
    // still fullscreen, still playing if it was playing. A different
    // video has different keys, so it starts fresh (position 0, playing,
    // windowed) instead of inheriting the previous video's state and
    // jumping to its end. resumePlaying starts true: first entry autoplays.
    var positionMs by rememberSaveable(key = playerSaveableKey(video.uri, "position")) {
        mutableStateOf(0)
    }
    var resumePlaying by rememberSaveable(key = playerSaveableKey(video.uri, "resumePlaying")) {
        mutableStateOf(true)
    }
    var durationMs by remember { mutableStateOf(0) }
    var fullscreen by rememberSaveable(key = playerSaveableKey(video.uri, "fullscreen")) {
        mutableStateOf(false)
    }
    // Guards the poll loop: before onPrepared the fresh VideoView reports
    // position 0, which must not overwrite the restored position.
    var prepared by remember { mutableStateOf(false) }
    // True after natural completion until the user plays or seeks again.
    // Guards the poll loop: a completed VideoView keeps reporting its
    // end position and isPlaying=false, which would overwrite the
    // reset-to-start saved state within one tick and reopen the video
    // paused at the end instead of replaying it from the beginning.
    var completed by remember { mutableStateOf(false) }
    // True while the user drags the seek slider: the poll loop must not
    // overwrite the drag preview with the real position (thumb snap-back),
    // and the seek itself happens once, on release.
    var dragging by remember { mutableStateOf(false) }
    // Arabic playback-error message; non-null stops the controls below
    // from pretending the file can still play.
    var errorMessage by remember { mutableStateOf<String?>(null) }
    // Why playback is paused (background / audio-focus loss), so it
    // resumes only when it was playing before the interruption and
    // never after a manual pause. See PlayerPauseState.
    var pauseState by remember { mutableStateOf(PlayerPauseState()) }
    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    val audioManager = remember {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    // The request object is built below (its listener needs the state
    // above); these helpers read it through the holder at call time.
    val focusRequestHolder = remember { arrayOfNulls<AudioFocusRequest>(1) }

    fun requestPlayerAudioFocus(): Boolean {
        val manager = audioManager ?: return true
        val request = focusRequestHolder[0] ?: return true
        return manager.requestAudioFocus(request) ==
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    fun abandonPlayerAudioFocus() {
        val manager = audioManager ?: return
        focusRequestHolder[0]?.let { manager.abandonAudioFocusRequest(it) }
    }

    fun applyPauseTransition(transition: PlayerPauseTransition) {
        pauseState = transition.state
        transition.actions.forEach { action ->
            when (action) {
                PlayerPlaybackAction.PAUSE -> {
                    videoView?.pause()
                    isPlaying = false
                }
                PlayerPlaybackAction.RESUME -> {
                    // Re-request focus first; if another app still owns
                    // audio, stay paused instead of fighting it.
                    if (requestPlayerAudioFocus()) {
                        videoView?.start()
                        isPlaying = true
                        resumePlaying = true
                        completed = false
                    } else {
                        isPlaying = false
                        resumePlaying = false
                    }
                }
                PlayerPlaybackAction.DUCK -> mediaPlayer?.setVolume(0.2f, 0.2f)
                PlayerPlaybackAction.UNDUCK -> mediaPlayer?.setVolume(1f, 1f)
            }
        }
    }

    // Built once; the listener reads current state through the captured
    // state holders, so it never acts on a stale composition.
    val audioFocusRequest = remember {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            .setOnAudioFocusChangeListener(
                { focusChange ->
                    val focus = when (focusChange) {
                        AudioManager.AUDIOFOCUS_GAIN -> PlayerAudioFocus.GAIN
                        AudioManager.AUDIOFOCUS_LOSS -> PlayerAudioFocus.LOSS
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ->
                            PlayerAudioFocus.LOSS_TRANSIENT
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK ->
                            PlayerAudioFocus.LOSS_TRANSIENT_CAN_DUCK
                        else -> null
                    }
                    if (focus != null) {
                        val transition = playerAudioFocusChanged(
                            pauseState, focus, videoView?.isPlaying == true,
                        )
                        // A permanent loss also cancels recreation resume.
                        if (focus == PlayerAudioFocus.LOSS) resumePlaying = false
                        applyPauseTransition(transition)
                    }
                },
                android.os.Handler(android.os.Looper.getMainLooper()),
            )
            .build()
    }
    focusRequestHolder[0] = audioFocusRequest

    // Leaving to the background (Home, recents, another app) must stop
    // the sound: there is no background-playback notification or
    // controls, so playing on would be unstoppable except by returning.
    // Returning resumes only if it was playing before leaving.
    DisposableEffect(Unit) {
        val owner = context as? LifecycleOwner
        // if/else, not when(event): a when over Lifecycle.Event puts it
        // in MainActivityKt$WhenMappings, whose host-test classpath has
        // no lifecycle jar, breaking every pure-function test that
        // touches a when in this file.
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                applyPauseTransition(
                    playerWentBackground(pauseState, videoView?.isPlaying == true),
                )
            } else if (event == Lifecycle.Event.ON_RESUME) {
                applyPauseTransition(playerCameForeground(pauseState))
            }
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer) }
    }

    // Re-apply the restored fullscreen orientation after recreation; the
    // previous instance's onDispose reset it to UNSPECIFIED.
    LaunchedEffect(fullscreen) {
        (context as? android.app.Activity)?.requestedOrientation =
            if (fullscreen) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    // System back must never finish the activity from inside the player:
    // in fullscreen it only exits fullscreen (LaunchedEffect above then
    // restores the orientation), otherwise it returns home like «عودة».
    BackHandler {
        when (playerBackAction(fullscreen)) {
            PlayerBackAction.ExitFullscreen -> fullscreen = false
            PlayerBackAction.GoHome -> onBack()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            abandonPlayerAudioFocus()
            videoView?.stopPlayback()
            (context as? android.app.Activity)?.requestedOrientation =
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    // Poll position while the player is open. DisposableEffect removes the
    // callbacks when the screen leaves composition (or the VideoView is
    // replaced), so the loop never outlives the player or doubles on
    // re-entry: PlayerPollLoop.start is idempotent and stop removes the
    // pending tick.
    DisposableEffect(videoView) {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val loop = PlayerPollLoop(
            post = { runnable, delayMs -> handler.postDelayed(runnable, delayMs) },
            remove = { runnable -> handler.removeCallbacks(runnable) },
            intervalMs = 500,
        ) {
            if (playerPollWritesPosition(prepared, completed, dragging)) videoView?.let {
                positionMs = it.currentPosition
                if (it.duration > 0) durationMs = it.duration
                isPlaying = it.isPlaying
                // While paused by background/focus loss the poll must
                // not overwrite resumePlaying with false, or returning
                // (or recreation) would lose the owed resume.
                if (!pauseState.backgrounded && !pauseState.resumeOnFocusGain) {
                    resumePlaying = it.isPlaying
                }
            }
        }
        if (videoView != null) loop.start()
        onDispose { loop.stop() }
    }

    // Windowed landscape (e.g. after leaving fullscreen, which restores
    // UNSPECIFIED orientation) is only ~360-412dp tall: a fixed 240dp
    // video pushed the play/fullscreen/back buttons off the bottom.
    // The windowed video height now shrinks to fit the screen, and the
    // column scrolls as a fallback (error message, large fonts).
    // Fullscreen keeps weight(1f) and no scroll.
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().background(Color.Black),
    ) {
        val windowedVideoHeight = windowedPlayerVideoHeightDp(maxHeight.value.toInt()).dp
        Column(
            modifier = Modifier.fillMaxSize()
                .then(if (fullscreen) Modifier else Modifier.verticalScroll(rememberScrollState()))
                .padding(if (fullscreen) 0.dp else 16.dp),
        ) {
            if (!fullscreen) {
                Text(video.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 2)
                Spacer(Modifier.height(12.dp))
            }
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        setVideoURI(Uri.parse(video.uri))
                        setOnPreparedListener { mp ->
                            mediaPlayer = mp
                            durationMs = mp.duration
                            // Resume where recreation interrupted us: same
                            // position, playing only if it was playing.
                            val resume = playerResume(positionMs, resumePlaying, mp.duration)
                            if (resume.seekToMs > 0) seekTo(resume.seekToMs)
                            positionMs = resume.seekToMs
                            // Play only with audio focus, so the video never
                            // fights another app or a call for sound. If
                            // focus is refused, stay paused for manual play.
                            val play = resume.shouldPlay && requestPlayerAudioFocus()
                            if (play) start()
                            isPlaying = play
                            if (resume.shouldPlay && !play) resumePlaying = false
                            prepared = true
                            errorMessage = null
                        }
                        // Finished: rewind the saved state so leaving and
                        // reopening this video replays it from the start,
                        // playing, instead of reopening paused at the end.
                        // The slider shows 0:00 with «تشغيل» ready meanwhile.
                        setOnCompletionListener {
                            completed = true
                            isPlaying = false
                            positionMs = 0
                            resumePlaying = true
                            applyPauseTransition(playerManualControl(pauseState))
                            abandonPlayerAudioFocus()
                        }
                        // Without this, an unsupported codec (some webm/opus)
                        // or a deleted/corrupt file left prepared=false with
                        // dead controls and only VideoView's default English
                        // dialog. Returning true suppresses that dialog; the
                        // Arabic message and «عودة» below replace it.
                        setOnErrorListener { _, what, extra ->
                            val error = playerErrorState(what, extra)
                            errorMessage = error.message
                            isPlaying = error.isPlaying
                            resumePlaying = error.resumePlaying
                            prepared = error.prepared
                            applyPauseTransition(playerManualControl(pauseState))
                            abandonPlayerAudioFocus()
                            stopPlayback()
                            true
                        }
                        videoView = this
                    }
                },
                // Fullscreen: the video takes whatever height remains after
                // the slider, time and buttons. Windowed: 240dp on tall
            // screens, shrinking on short landscape screens so every
            // control stays visible (see windowedPlayerVideoHeightDp).
            modifier = Modifier.fillMaxWidth()
                .then(if (fullscreen) Modifier.weight(1f) else Modifier.height(windowedVideoHeight))
                    .semantics { contentDescription = "مشغل الفيديو" },
            )
            Spacer(Modifier.height(12.dp))
            errorMessage?.let { message ->
                // عيب كونان 2604: سبب فشل التشغيل منطقة حية مهذبة
                // فيُعلنه TalkBack فور ظهوره دون المرور على النص.
                Text(message, color = Color(0xFFFFB4AB), fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.liveRegionPolite())
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = onBack,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Emerald, contentColor = Color(0xFF04241B)),
                    modifier = Modifier.semantics { contentDescription = "عودة من خطأ التشغيل" },
                ) { Text("عودة", fontWeight = FontWeight.Bold) }
                Spacer(Modifier.height(12.dp))
            }
            Slider(
                enabled = errorMessage == null,
                value = if (durationMs > 0) positionMs.toFloat() / durationMs else 0f,
                onValueChange = { fraction ->
                    // Preview only while dragging: no seekTo per movement
                    // (a stream of seeks), and dragging stops the poll loop
                    // from snapping the thumb back mid-drag.
                    dragging = true
                    if (durationMs > 0) {
                        positionMs = (fraction * durationMs).toInt()
                        completed = false
                    }
                },
                onValueChangeFinished = {
                    if (dragging) {
                        dragging = false
                        if (durationMs > 0) videoView?.seekTo(positionMs)
                    }
                },
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "شريط تقدم الفيديو" },
            )
            Text(
                "${formatDuration((positionMs / 1000).toLong())} / ${formatDuration((durationMs / 1000).toLong())}",
                color = Muted, fontSize = 13.sp,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    enabled = errorMessage == null,
                    onClick = {
                        videoView?.let {
                            // Manual control cancels any owed auto-resume:
                            // pausing by hand then leaving must not restart
                            // playback on return.
                            applyPauseTransition(playerManualControl(pauseState))
                            if (it.isPlaying) {
                                it.pause(); isPlaying = false; resumePlaying = false
                                abandonPlayerAudioFocus()
                            } else if (requestPlayerAudioFocus()) {
                                // A fresh manual play always starts at full
                                // volume: a duck from an earlier focus
                                // request (since abandoned, so no GAIN is
                                // coming) must not carry into this play.
                                mediaPlayer?.setVolume(1f, 1f)
                                it.start(); isPlaying = true; resumePlaying = true; completed = false
                            }
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Emerald, contentColor = Color(0xFF04241B)),
                    modifier = Modifier.semantics { contentDescription = "تشغيل أو إيقاف" },
                ) { Text(if (isPlaying) "⏸ إيقاف" else "▶ تشغيل", fontWeight = FontWeight.Bold) }
                OutlinedButton(
                    onClick = {
                        fullscreen = !fullscreen
                        (context as? android.app.Activity)?.requestedOrientation =
                            if (fullscreen) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                            else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    },
                    shape = RoundedCornerShape(14.dp),
                ) { Text(if (fullscreen) "تصغير" else "ملء الشاشة") }
                OutlinedButton(onClick = onBack, shape = RoundedCornerShape(14.dp)) { Text("عودة") }
            }
        }
    }
}

internal const val EMPTY_CLIPBOARD_MESSAGE = "الحافظة فارغة، انسخ رابط الفيديو أولاً"

private fun pasteFromClipboard(context: Context): String? {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip: ClipData = cm.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    val item = clip.getItemAt(0)
    // A non-text clip (image, intent, uri) has no text/htmlText; its
    // coerced uri string is not a video link, so treat it as empty.
    if (item.text == null && item.htmlText == null) return null
    val text = item.coerceToText(context)?.toString()?.trim() ?: return null
    return extractUrlFromText(text) ?: text.ifBlank { null }
}

/**
 * Extracts the first http(s) URL from surrounding text (a shared message or
 * a clipboard paste), stripping trailing punctuation that belongs to the
 * sentence, not the link: Arabic and Latin sentence punctuation, quotes,
 * and closing brackets that have no matching opening bracket inside the
 * URL. A balanced closing bracket is part of the real link (e.g. a
 * Wikipedia title ending in "(bar)") and is kept.
 */
fun extractUrlFromText(text: String): String? {
    // Scheme case varies in shared/pasted text (HTTPS://, Http://); validateUrl
    // already accepts any case, so extraction must not be case-sensitive.
    val match = Regex("""https?://\S+""", RegexOption.IGNORE_CASE).find(text) ?: return null
    var url = match.value
    val sentencePunctuation = setOf(
        '.', ',', ';', ':', '!', '?', '…',
        '،', '؛', '؟', '۔',
        '"', '\'', '`', '«', '»', '‹', '›', '“', '”', '‘', '’',
    )
    // Markdown emphasis wrappers (**bold**, *italic*, _italic_, ~~strike~~)
    // shared around a link: only as many trailing marks come off as a
    // matching wrapper immediately before the scheme in the original text
    // allows. A bare link may legitimately end in '*', '_' or '~' (a
    // YouTube id, an Instagram name), so those marks are never stripped
    // on their own; and **...abc_** keeps its legitimate '_' — the
    // wrapper accounts for the two '*' only. A single '*' is the standard
    // italic wrapper just like '_', so it earns the same allowance.
    val markdownAllowance = mutableMapOf<Char, Int>()
    var prefixEnd = match.range.first
    while (prefixEnd > 0) {
        val mark = text[prefixEnd - 1]
        if (mark !in setOf('*', '_', '~')) break
        var runStart = prefixEnd
        while (runStart > 0 && text[runStart - 1] == mark) runStart--
        val run = prefixEnd - runStart
        val allowance = when (mark) {
            '*', '_' -> run
            else -> if (run >= 2) run else 0
        }
        if (allowance == 0) break
        markdownAllowance[mark] = (markdownAllowance[mark] ?: 0) + allowance
        prefixEnd = runStart
    }
    val bracketPairs = mapOf(')' to '(', ']' to '[', '}' to '{', '>' to '<')
    while (url.isNotEmpty()) {
        val last = url.last()
        val opening = bracketPairs[last]
        val strip = when {
            last in sentencePunctuation -> true
            (markdownAllowance[last] ?: 0) > 0 -> {
                markdownAllowance[last] = markdownAllowance.getValue(last) - 1
                true
            }
            opening != null -> url.count { it == last } > url.count { it == opening }
            else -> false
        }
        if (!strip) break
        url = url.dropLast(1)
    }
    return url.ifBlank { null }
}

/**
 * Extracts the first scheme://… token of any scheme from surrounding
 * text, trimming trailing sentence punctuation. Used only when no
 * http(s) link was found, so [validateUrl] can refuse a non-http(s)
 * scheme with its specific message instead of choking on the spaces
 * of the surrounding text.
 */
internal fun extractAnySchemeUrl(text: String): String? {
    val match = Regex("""[A-Za-z][A-Za-z0-9+.\-]*://\S+""").find(text) ?: return null
    return match.value.trimEnd(
        '.', ',', ';', ':', '!', '?', '…',
        '،', '؛', '؟', '۔',
        '"', '\'', '`', '«', '»', '‹', '›', '“', '”', '‘', '’',
        ')', ']', '}', '>',
    ).ifBlank { null }
}

/**
 * What a share/view intent puts in the field. An http(s) link wins as
 * before; with none, a link of any other scheme is passed through so
 * [validateUrl] shows its specific https-only message instead of the
 * share being swallowed silently. Text with no link at all stays empty.
 */
internal fun sharedUrlFromText(text: String): String =
    extractUrlFromText(text) ?: extractAnySchemeUrl(text) ?: ""

private const val LOCAL_URL_ERROR = "روابط الشبكة المحلية غير مدعومة."
private const val REDIRECT_TIMEOUT_ERROR = "تعذّر التحقق من الرابط، حاول مجددًا."
private const val INVALID_URL_ERROR = "هذا الرابط غير صالح، تأكد منه وحاول مجددًا."
private const val HTTP_URL_ERROR = "يقبل التطبيق روابط https فقط."

/**
 * Upgrades an http link to https, preserving host, path, query and any
 * non-default port (an explicit :80 is dropped: it is http's default and
 * would point https at the plain port). Anything else is returned as-is
 * so [validateUrl] gives its specific message.
 *
 * Why upgrade instead of probing http: cleartext is blocked by default
 * (no usesCleartextTraffic, targetSdk 35), so the redirect probe of an
 * http URL threw UnknownServiceException before any request and the
 * chain check treated that as no error — a public http link could
 * redirect into the LAN and yt-dlp, whose own sockets ignore the
 * cleartext policy, followed it unchecked. Upgrading before the probe
 * and the download means every hop the probe sees is https; a redirect
 * back down to http is then refused by [validateUrl] instead of being
 * followed unprobed.
 */
internal fun upgradeToHttps(url: String): String {
    val schemeEnd = url.indexOf("://")
    if (schemeEnd <= 0 || !url.substring(0, schemeEnd).equals("http", ignoreCase = true)) {
        return url
    }
    val rest = url.substring(schemeEnd + 3)
    val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
        .let { if (it < 0) rest.length else it }
    val authority = rest.substring(0, authorityEnd)
    val hostPortStart = authority.lastIndexOf('@') + 1
    val hostPort = authority.substring(hostPortStart)
    // Drop an explicit default http port (:80, :080, …) from the host
    // part only, never from userinfo.
    val stripped = hostPort.replace(Regex(""":0*80$"""), "")
    return "https://" + authority.substring(0, hostPortStart) + stripped +
        rest.substring(authorityEnd)
}

/** Returns an Arabic error message, or null when the URL is acceptable. */
fun validateUrl(url: String): String? {
    if (url.isBlank()) return "الصق رابط الفيديو أولًا."
    val uri = runCatching { URI(url) }.getOrNull() ?: return INVALID_URL_ERROR
    val scheme = uri.scheme?.lowercase()
    if (scheme !in listOf("http", "https")) {
        return HTTP_URL_ERROR
    }
    val host = extractHost(uri) ?: return INVALID_URL_ERROR
    if (!hasValidPort(uri)) return INVALID_URL_ERROR
    if (isLocalHost(host)) return LOCAL_URL_ERROR
    // http itself is refused here: entry points upgrade it to https
    // first (upgradeToHttps), so an http URL reaching validation is a
    // redirect downgrade the probe cannot check under the cleartext
    // policy — refuse it rather than let yt-dlp follow it unchecked.
    if (scheme == "http") return HTTP_URL_ERROR
    return null
}

/**
 * True when [uri] carries no port, or a port in 1..65535. The raw
 * authority is inspected because Java leaves a non-numeric or
 * out-of-range port unparsed (uri.port == -1, host == null) and the
 * host fallback used to cut at the first ':' and ignore the rest, so
 * https://example.com:99999/x, :0 and :abc all passed validation and
 * only failed later in the probe/yt-dlp with a generic message.
 */
internal fun hasValidPort(uri: URI): Boolean {
    val authority = uri.rawAuthority ?: return false
    val hostPort = authority.substringAfterLast('@')
    val port = if (hostPort.startsWith("[")) {
        val afterBracket = hostPort.substringAfter(']', missingDelimiterValue = "")
        if (afterBracket.isEmpty()) return true
        if (!afterBracket.startsWith(":")) return false
        afterBracket.drop(1)
    } else {
        if (':' !in hostPort) return true
        hostPort.substringAfter(':')
    }
    // Present but empty, non-numeric (including a second ':'), or out of
    // range: refuse now with the invalid-link message.
    return port.isNotEmpty() && port.all { it.isDigit() } &&
        (port.toIntOrNull() ?: 0) in 1..65535
}

/**
 * Host of [uri], including registry-based authorities Java leaves unparsed:
 * international (IDN) names and underscores are legitimate public hosts
 * yt-dlp accepts, so they must not be rejected as malformed. Userinfo and
 * port are stripped; percent-encoded hosts are refused (only an IPv6 zone
 * id may carry '%').
 */
internal fun extractHost(uri: URI): String? {
    uri.host?.let { return it.lowercase() }
    val authority = uri.rawAuthority ?: return null
    val hostPort = authority.substringAfterLast('@')
    val host = if (hostPort.startsWith("[")) {
        hostPort.substringBefore(']').removePrefix("[")
    } else {
        hostPort.substringBefore(':')
    }
    if (host.isEmpty() || ('%' in host && ':' !in host)) return null
    return runCatching { IDN.toASCII(host) }.getOrNull()?.lowercase()
        ?.takeIf { it.isNotEmpty() }
}

/**
 * True when [hostRaw] names this device or a non-public network, in any
 * spelling yt-dlp's resolver would understand: dotted quad, single decimal
 * (2130706433 = 127.0.0.1), hex (0x7f000001), octal (0177.0.0.1), shortened
 * forms (127.1), IPv6 loopback/link-local/unique-local, and IPv4-mapped
 * IPv6. A prefix check on the dotted form alone is bypassable, so the host
 * is parsed as an address first and classified by range.
 */
internal fun isLocalHost(hostRaw: String): Boolean {
    val host = hostRaw.lowercase().removeSurrounding("[", "]").trimEnd('.')
    if (host.isEmpty()) return true
    // Empty labels (127..0.1, .example.com) are malformed; some resolvers
    // still interpret them, so refuse rather than pass through.
    if (':' !in host && host.split('.').any { it.isEmpty() }) return true
    if (host == "localhost" || host.endsWith(".localhost") ||
        host.endsWith(".local") || host.endsWith(".internal") ||
        host.endsWith(".home.arpa")
    ) return true
    if (':' in host) return isNonPublicIpv6(host)
    parseIpv4Literal(host)?.let { return isNonPublicIpv4(it) }
    // Numeric-looking but unparseable (e.g. 999.1.1.1, 08.0.0.1): some
    // resolvers still interpret these, so refuse rather than pass through.
    if (host.split('.').all { it.matches(Regex("""0[xX][0-9a-fA-F]+|[0-9]+""")) }) return true
    // A single-label name (http://router/) only resolves on the LAN.
    if ('.' !in host) return true
    return false
}

/** Parses inet_aton-style IPv4 literals; null when [host] is not one. */
internal fun parseIpv4Literal(host: String): Long? {
    val parts = host.split('.')
    if (parts.size !in 1..4 || parts.any { it.isEmpty() }) return null
    val values = parts.map { part ->
        when {
            part.startsWith("0x") || part.startsWith("0X") ->
                part.drop(2).toLongOrNull(16)
            part.length > 1 && part.startsWith("0") ->
                if (part.all { it in '0'..'7' }) part.toLongOrNull(8) else null
            part.all { it.isDigit() } -> part.toLongOrNull(10)
            else -> null
        } ?: return null
    }
    // inet_aton packing: the last part fills the remaining bytes.
    return when (values.size) {
        1 -> values[0].takeIf { it <= 0xFFFF_FFFFL }
        2 -> if (values[0] <= 255 && values[1] <= 0xFF_FFFFL) {
            (values[0] shl 24) or values[1]
        } else null
        3 -> if (values[0] <= 255 && values[1] <= 255 && values[2] <= 0xFFFFL) {
            (values[0] shl 24) or (values[1] shl 16) or values[2]
        } else null
        else -> if (values.all { it <= 255 }) {
            (values[0] shl 24) or (values[1] shl 16) or (values[2] shl 8) or values[3]
        } else null
    }
}

/** True for every IPv4 range that is not a public unicast address. */
internal fun isNonPublicIpv4(ip: Long): Boolean {
    // (network address, prefix length): this-network, private, CGNAT,
    // loopback, link-local, protocol assignments, documentation,
    // benchmarking, multicast and reserved space.
    val ranges = listOf(
        0x0000_0000L to 8, 0x0A00_0000L to 8, 0x6440_0000L to 10,
        0x7F00_0000L to 8, 0xA9FE_0000L to 16, 0xAC10_0000L to 12,
        0xC000_0000L to 24, 0xC000_0200L to 24, 0xC058_6300L to 24,
        0xC0A8_0000L to 16, 0xC612_0000L to 15, 0xC633_6400L to 24,
        0xCB00_7100L to 24, 0xE000_0000L to 4, 0xF000_0000L to 4,
    )
    return ranges.any { (base, prefix) ->
        val mask = if (prefix == 0) 0L else (0xFFFF_FFFFL shl (32 - prefix)) and 0xFFFF_FFFFL
        ip and mask == base and mask
    }
}

/** True for IPv6 loopback, link-local, unique-local, mapped-private, etc. */
internal fun isNonPublicIpv6(host: String): Boolean {
    // A colon means an address literal, so getByName never does DNS here.
    val addr = runCatching { InetAddress.getByName(host.substringBefore('%')) }
        .getOrNull() ?: return true
    if (addr.isAnyLocalAddress || addr.isLoopbackAddress ||
        addr.isLinkLocalAddress || addr.isSiteLocalAddress || addr.isMulticastAddress
    ) return true
    val b = addr.address
    // ::ffff:a.b.c.d may come back already converted to an IPv4 address.
    if (b.size == 4) {
        return isNonPublicIpv4(b.fold(0L) { acc, byte -> (acc shl 8) or (byte.toLong() and 0xFF) })
    }
    if (b.size != 16) return true
    fun byte(i: Int) = b[i].toInt() and 0xFF
    // fc00::/7 unique-local.
    if (byte(0) and 0xFE == 0xFC) return true
    // 2001:db8::/32 documentation, 100::/64 discard-only.
    if (byte(0) == 0x20 && byte(1) == 0x01 && byte(2) == 0x0D && byte(3) == 0xB8) return true
    if (byte(0) == 0x01 && (1..7).all { byte(it) == 0 }) return true
    // Non-global special ranges: 2001:2::/48 benchmarking,
    // 2001:20::/28 ORCHIDv2 (second group 0020..002f) and
    // 3fff::/20 documentation (second group 0000..0fff).
    if (byte(0) == 0x20 && byte(1) == 0x01 && byte(2) == 0 && byte(3) == 0x02 &&
        byte(4) == 0 && byte(5) == 0
    ) return true
    if (byte(0) == 0x20 && byte(1) == 0x01 && byte(2) == 0 && byte(3) and 0xF0 == 0x20) return true
    if (byte(0) == 0x3F && byte(1) == 0xFF && byte(2) and 0xF0 == 0) return true
    // Local-use NAT64 64:ff9b:1::/48 reaches whatever the local translator
    // maps it to, including the LAN: refuse the whole prefix.
    if (byte(0) == 0x00 && byte(1) == 0x64 && byte(2) == 0xFF && byte(3) == 0x9B &&
        byte(4) == 0x00 && byte(5) == 0x01
    ) return true
    // 6to4 2002:WWXX:YYZZ:: embeds its IPv4 in bytes 2..5.
    if (byte(0) == 0x20 && byte(1) == 0x02) {
        val v4 = (2..5).fold(0L) { acc, i -> (acc shl 8) or byte(i).toLong() }
        return isNonPublicIpv4(v4)
    }
    // Teredo 2001:0000::/32 embeds the client IPv4 XORed in the last 32 bits.
    if (byte(0) == 0x20 && byte(1) == 0x01 && byte(2) == 0 && byte(3) == 0) {
        val v4 = (12..15).fold(0L) { acc, i -> (acc shl 8) or byte(i).toLong() }
        return isNonPublicIpv4(v4 xor 0xFFFF_FFFFL)
    }
    // Embedded IPv4: ::ffff:a.b.c.d, the translated ::ffff:0:0/96 form
    // (::ffff:0:7f00:1 embeds 127.0.0.1), ::a.b.c.d and NAT64
    // 64:ff9b::a.b.c.d are only as public as the address they embed.
    val embedded = when {
        (0..9).all { byte(it) == 0 } && byte(10) == 0xFF && byte(11) == 0xFF -> true
        (0..7).all { byte(it) == 0 } && byte(8) == 0xFF && byte(9) == 0xFF &&
            byte(10) == 0 && byte(11) == 0 -> true
        (0..11).all { byte(it) == 0 } -> true
        byte(0) == 0x00 && byte(1) == 0x64 && byte(2) == 0xFF && byte(3) == 0x9B &&
            (4..11).all { byte(it) == 0 } -> true
        else -> false
    }
    if (embedded) {
        val v4 = (12..15).fold(0L) { acc, i -> (acc shl 8) or byte(i).toLong() }
        return isNonPublicIpv4(v4)
    }
    return false
}

/**
 * Follows the redirect chain of [url] (without handing it to yt-dlp, which
 * would follow redirects into the LAN unchecked) and returns an Arabic
 * error when any hop lands on, or resolves to, a non-public address.
 * Best effort: a hop that cannot be probed at all (offline, probe
 * refused) does not block the download, it just leaves that hop to
 * yt-dlp as before. The caller hands in an https URL (http is upgraded
 * first, see [upgradeToHttps]) and every redirect hop is re-validated,
 * so a downgrade back to http — which the probe could not check at all
 * under the cleartext policy — is refused instead of passed through.
 * The overall deadline is different: a chain too slow
 * to verify within it is refused (fail-closed), because letting yt-dlp
 * follow the unverified remainder is exactly the local-network hole
 * this check exists to close.
 */
internal fun checkRedirectChain(
    url: String,
    maxHops: Int = 10,
    resolve: (String) -> List<ByteArray> = ::resolveHostAddresses,
    isCancelled: () -> Boolean = { false },
    deadlineMs: Long = 20_000,
    nowMs: () -> Long = System::currentTimeMillis,
    open: (String) -> Pair<Int, String?> = ::probeRedirect,
): String? {
    // Cancel and an overall deadline bound the whole chain: each probe
    // alone may take ~10s (5s connect + 5s read) over up to 10 hops, so
    // a slow or hung server used to keep the app busy ~100s after the
    // user pressed cancel. The two stops are not the same, though:
    // cancel returns null and the caller re-checks its cancelled flag
    // and ends CANCELLED, while a deadline that expires with hops still
    // unverified returns an error (fail-closed) — a slow chain used to
    // exhaust the deadline before its later hops were checked and then
    // be followed by yt-dlp unchecked, into the local network included.
    val startedAt = nowMs()
    fun deadlineExceeded() = nowMs() - startedAt >= deadlineMs
    var current = url
    repeat(maxHops) {
        if (isCancelled()) return null
        if (deadlineExceeded()) return REDIRECT_TIMEOUT_ERROR
        // A public name can still resolve into the LAN (split DNS, DNS
        // rebinding): classify every resolved address before probing, so
        // the probe itself never touches a local target either.
        val host = runCatching { extractHost(URI(current)) }.getOrNull()
        if (host != null && parseIpv4Literal(host.trimEnd('.')) == null && ':' !in host) {
            val resolved = runCatching { resolve(host) }.getOrDefault(emptyList())
            if (resolved.any { isNonPublicResolved(it) }) return LOCAL_URL_ERROR
        }
        if (isCancelled()) return null
        if (deadlineExceeded()) return REDIRECT_TIMEOUT_ERROR
        val (code, location) = runCatching { open(current) }.getOrNull()
            ?: return if (!isCancelled() && deadlineExceeded()) {
                REDIRECT_TIMEOUT_ERROR
            } else {
                null
            }
        if (isCancelled()) return null
        // A verified end of chain (no redirect) is safe however long the
        // probe took; only unverified remaining hops fail closed.
        if (code !in 300..399 || location.isNullOrBlank()) return null
        val next = runCatching { URI(current).resolve(location).toString() }
            .getOrNull() ?: return null
        validateUrl(next)?.let { return it }
        if (deadlineExceeded()) return REDIRECT_TIMEOUT_ERROR
        current = next
    }
    return "هذا الرابط يعيد التوجيه مرات كثيرة جدًا، تأكد منه وحاول مجددًا."
}

/** All A/AAAA addresses [host] resolves to; empty when it does not. */
internal fun resolveHostAddresses(host: String): List<ByteArray> =
    runCatching { InetAddress.getAllByName(host).map { it.address } }
        .getOrDefault(emptyList())

/**
 * Classification for DNS answers. Same ranges as literals, except the
 * 198.18.0.0/15 benchmarking block: VPN/proxy fake-IP DNS answers public
 * names from that block and routes them onward, so rejecting it would
 * break every download behind such a VPN without protecting the LAN.
 */
internal fun isNonPublicResolved(bytes: ByteArray): Boolean = when (bytes.size) {
    4 -> {
        val v4 = bytes.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
        val fakeIp = v4 and 0xFFFE_0000L == 0xC612_0000L
        !fakeIp && isNonPublicIpv4(v4)
    }
    16 -> InetAddress.getByAddress(bytes).hostAddress?.let { isNonPublicIpv6(it) } ?: true
    else -> true
}

/**
 * One redirect probe: status code and Location header, body never read.
 * The probe must look like the request yt-dlp will make, or a hostile
 * server can tell them apart: answer the probe 200 with no redirect and
 * redirect yt-dlp into the LAN. So it is a plain GET from the start,
 * never HEAD and with no Range header (yt-dlp's first request carries
 * none; responseCode reads only the headers and disconnect() cuts the
 * connection, so no body is downloaded), with a generic browser
 * User-Agent that does not name this app.
 */
internal fun probeRedirect(
    url: String,
    openConnection: (URL) -> HttpURLConnection =
        { it.openConnection() as HttpURLConnection },
): Pair<Int, String?> {
    val conn = openConnection(URL(url))
    try {
        conn.instanceFollowRedirects = false
        conn.requestMethod = "GET"
        conn.connectTimeout = 5_000
        conn.readTimeout = 5_000
        conn.setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36",
        )
        return conn.responseCode to conn.getHeaderField("Location")
    } finally {
        conn.disconnect()
    }
}

fun formatDuration(totalSec: Long): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

data class FormatInfo(
    val height: Int = 0,
    val width: Int = 0,
    val fps: Double = 0.0,
    val sizeBytes: Long = 0,
    val hasVideo: Boolean = false,
    val hasAudio: Boolean = false,
    // A codec field absent (or blank/null) in the JSON is UNKNOWN, not
    // the explicit "none": hasVideo/hasAudio stay false, but the
    // known-flags stay false too, so quality rows never claim
    // audio-only or «بلا صوت» from missing data. Defaults are known,
    // matching hand-built fixtures where false means really absent.
    val videoKnown: Boolean = true,
    val audioKnown: Boolean = true,
    val ext: String? = null,
)

data class VideoMeta(
    val title: String?,
    val platform: String?,
    val durationSec: Int,
    val formats: List<FormatInfo> = emptyList(),
)

/** Parses yt-dlp --dump-single-json output. Pure JVM so it is unit-testable. */
fun parseInfoJson(json: String): VideoMeta? = runCatching {
    val mapper = ObjectMapper()
    val node = runCatching { mapper.readTree(json) }.getOrNull()
        ?.takeIf { it.isObject }
        ?: mapper.readTree(json.lineSequence().last { it.isNotBlank() })
    val formats = node.path("formats").mapNotNull { f ->
        val vcodec = f.path("vcodec").textValue()
        val acodec = f.path("acodec").textValue()
        FormatInfo(
            height = f.path("height").asInt(0),
            width = f.path("width").asInt(0),
            // Platform data can carry fps=1e999 (Infinity) or absurd
            // magnitudes; roundToInt() on those threw before the quality
            // chooser. Only a finite, plausible frame rate survives.
            fps = f.path("fps").asDouble(0.0)
                .takeIf { it.isFinite() && it in 0.0..1000.0 } ?: 0.0,
            sizeBytes = f.path("filesize").asLong(0).takeIf { it > 0 }
                ?: f.path("filesize_approx").asLong(0),
            hasVideo = !vcodec.isNullOrBlank() && vcodec != "none",
            hasAudio = !acodec.isNullOrBlank() && acodec != "none",
            videoKnown = !vcodec.isNullOrBlank(),
            audioKnown = !acodec.isNullOrBlank(),
            ext = f.path("ext").textValue(),
        )
    }
    // First non-blank of primary then fallback: textValue() is null
    // when the field is absent or JSON null, so `?.ifBlank { fallback }`
    // never ran the fallback in exactly those cases.
    fun firstText(primary: String, fallback: String): String? =
        listOf(node.path(primary).textValue(), node.path(fallback).textValue())
            .firstOrNull { !it.isNullOrBlank() }
    VideoMeta(
        title = firstText("title", "fulltitle"),
        platform = firstText("extractor_key", "extractor"),
        durationSec = node.path("duration").asInt(0),
        formats = formats,
    )
}.getOrNull()

/**
 * One row in the quality chooser; [selector] is the yt-dlp -f value.
 * [expectedFiles] is how many files progress accounting should assume,
 * derived from the actual formats — not from a '+' in the selector: a
 * `bv*+ba/b` selector falls back to one merged file when no separate
 * audio format exists, and assuming two then held progress at ~90.9%
 * (or 50% without sizes) with a «جارٍ تنزيل الفيديو» stage until saving.
 * [secondFilePossible] marks that fallback uncertainty: assume one file
 * (no reserve, generic stage) until a second file actually appears.
 */
data class QualityOption(
    val label: String,
    val detail: String,
    val selector: String,
    val audioOnly: Boolean = false,
    val expectedFiles: Int = 1,
    val secondFilePossible: Boolean = false,
)

fun formatSize(bytes: Long): String? = when {
    bytes <= 0 -> null
    // Thresholds sit at the rounding boundary, not the raw unit boundary:
    // 999500..999999 bytes would round to "1000 كيلوبايت", so they promote
    // to "1.0 ميغابايت" (likewise megabytes promote to gigabytes).
    bytes >= 999_500_000 -> "%.1f غيغابايت".format(bytes / 1e9)
    bytes >= 1_000_000 -> "%.0f ميغابايت".format(bytes / 1e6)
    bytes >= 999_500 -> "%.1f ميغابايت".format(bytes / 1e6)
    bytes >= 1_000 -> "%.0f كيلوبايت".format(bytes / 1e3)
    else -> "$bytes بايت"
}

/**
 * Quality rows from the real formats: best-automatic first, then one row
 * per distinct height sorted by short side descending — the same side the
 * p-label names, so mixed orientations stay in label order — with size
 * estimated including the audio track when the video format carries
 * none, then audio-only. Rows sharing a p-label (e.g. portrait and
 * landscape 1080p) carry their orientation in the label.
 * Audio-only appears only when a separate audio format exists, or when
 * formats are unknown (some platforms) — and always selects `ba` alone,
 * never `ba/b`, so it can never fall back to a full video file. Height
 * rows likewise cap every fallback at the chosen dimensions (height and,
 * when known, width), never a bare `/b`, so a pick can never download
 * above it or in the other orientation; with no matching format the
 * download fails clearly instead.
 */
fun buildQualityOptions(meta: VideoMeta?): List<QualityOption> {
    val formats = meta?.formats.orEmpty()
    // Separate audio means KNOWN audio with KNOWN absence of video
    // (vcodec "none"): a format whose vcodec is merely missing may be
    // merged, so it must not count as the separate track `+ba` picks,
    // nor inflate sizes/expected-file counts.
    val bestAudioSize = formats.filter { it.videoKnown && !it.hasVideo && it.hasAudio }
        .maxOfOrNull { it.sizeBytes } ?: 0
    val hasSeparateAudio = formats.any { it.videoKnown && !it.hasVideo && it.hasAudio }
    // Audio-only source: every format is audio, so the automatic-best
    // row (bv*+ba/b) and the audio-only row (ba) would both download
    // the same best audio — two identical choices, and the best row
    // even claimed a second file was possible. Offer the single honest
    // audio row instead. Unknown formats (empty) keep best+audio,
    // since the source may still turn out to have video.
    // Only with known audio AND known absence of video in every
    // format: a format missing both codec fields is unknown, and
    // collapsing it to a sole «صوت فقط» (ba) hid the best-quality row
    // and failed when no audio format existed at all.
    if (formats.isNotEmpty() && formats.any { it.hasAudio } &&
        formats.all { it.videoKnown && !it.hasVideo }
    ) {
        return listOf(
            QualityOption(
                label = "صوت فقط",
                detail = formatSize(bestAudioSize)?.let { "نحو $it" } ?: "ملف صوتي خفيف",
                selector = "ba",
                audioOnly = true,
            ),
        )
    }
    // Two files are certain only when a separate audio format really
    // exists for `+ba` to pick; otherwise the selector may fall back to
    // a single merged file, so progress must assume one file and only
    // switch to two-file accounting if a second file actually appears.
    val bestIsTwoFiles = hasSeparateAudio &&
        formats.any { it.hasVideo || !it.videoKnown }
    // Silent source: video formats exist but no format carries audio at
    // all, so bv*+ba/b and bv*[caps]+ba/b[caps] can never succeed (no
    // separate or merged audio to pick) and every row failed with
    // «الجودة غير متاحة» although bv* alone downloads the silent video.
    // Select video only and say «بلا صوت» in the detail. Unknown formats
    // (empty) are not silent: the source may still turn out to have audio.
    // «بلا صوت» only when acodec is explicitly "none" in EVERY
    // format: a merged format merely missing acodec may well carry
    // audio, and labelling it silent (with bv*-only selectors) was
    // wrong. Unknown audio keeps the previous bv*+ba/b behaviour.
    val silentSource = formats.isNotEmpty() &&
        formats.any { it.hasVideo } &&
        formats.all { it.audioKnown && !it.hasAudio }
    val options = mutableListOf(
        QualityOption(
            "أفضل جودة تلقائيًا",
            if (silentSource) "أعلى جودة متاحة، بلا صوت" else "أعلى جودة متاحة، ملف أكبر",
            if (silentSource) "bv*" else "bv*+ba/b",
            expectedFiles = if (bestIsTwoFiles) 2 else 1,
            secondFilePossible = !silentSource && !bestIsTwoFiles,
        ),
    )
    // One representative format per distinct width×height (grouping by
    // height alone collapsed e.g. 1920×1080 and 1080×1080 into one row,
    // hiding the narrower/smaller option), then rows sorted by
    // SHORT side descending: sorting by height put a portrait 1080×1920
    // row (labelled 1080p) above landscape 2560×1440 (1440p) and 720×1280
    // (720p) above 1920×1080 (1080p), so labels ran out of order whenever
    // orientations mixed. Ties break by long side, then width, so the
    // order is deterministic.
    fun shortSideOf(f: FormatInfo) = if (f.width > 0) minOf(f.width, f.height) else f.height
    fun orientationOf(f: FormatInfo): String? = when {
        f.width <= 0 -> null
        f.width < f.height -> "عمودي"
        f.width > f.height -> "أفقي"
        else -> "مربع"
    }
    // A format with unknown vcodec but a real height is offered as a
    // height row too: height implies video, and hiding the row left
    // only the automatic-best choice for such sources.
    val representatives = formats.filter {
        (it.hasVideo || !it.videoKnown) && it.height > 0
    }
        .groupBy { it.width to it.height }
        .values
        .mapNotNull { group -> group.maxWithOrNull(compareBy({ it.fps }, { it.sizeBytes })) }
    val labelCounts = representatives.groupingBy { shortSideOf(it) }.eachCount()
    // Rows can share short side AND orientation (1920×1080 vs 2048×1080,
    // both «1080p أفقي»): orientation alone cannot tell those apart, in
    // the visible label or in the «جودة ${'$'}{option.label}» accessibility
    // description derived from it.
    val orientationCounts = representatives
        .groupingBy { shortSideOf(it) to orientationOf(it) }.eachCount()
    representatives
        .sortedWith(
            compareByDescending<FormatInfo> { shortSideOf(it) }
                .thenByDescending { maxOf(it.width, it.height) }
                .thenByDescending { it.width },
        )
        .forEach { best ->
            val height = best.height
            // A total-size estimate only when every part of it is known:
            // with the video size unknown (sizeBytes 0) the sum was the
            // audio track alone, shown as «نحو» the whole download — a
            // 1080p row reading a few megabytes. Unknown video size, or
            // a needed separate audio track of unknown size, hides the
            // size from the detail instead of understating it.
            // Unknown acodec: with no separate audio the format's own
            // size is the whole (merged or silent) file; with separate
            // audio it might be merged or video-only, so hide rather
            // than guess either way.
            // A merged representative (hasAudio) with a separate audio
            // track still downloads TWO files: the selector is
            // bv*[caps]+ba and expectedFiles=2, and bv* may pick the
            // merged format itself before +ba adds the separate track.
            // Its size must therefore include bestAudioSize too (and
            // hide when that is unknown), not the merged file alone.
            val size = when {
                best.sizeBytes <= 0 -> 0
                !best.audioKnown ->
                    if (hasSeparateAudio) 0 else best.sizeBytes
                hasSeparateAudio ->
                    if (bestAudioSize > 0) best.sizeBytes + bestAudioSize else 0
                else -> best.sizeBytes
            }
            // The p-label is the short side by convention: a portrait
            // 1080×1920 reel is 1080p, not 1920p. Full dimensions stay in
            // the detail line, and the selector caps BOTH dimensions of
            // the chosen format: a height-only cap (<=1920) also admits a
            // wider landscape format such as 2560×1440, so bv* could
            // download a different orientation than the row promised.
            val shortSide = if (best.width > 0) minOf(best.width, height) else height
            val caps = if (best.width > 0) "[width<=${best.width}][height<=$height]"
                else "[height<=$height]"
            val detail = listOfNotNull(
                if (best.width > 0) "${best.width}×$height" else null,
                // Round, never truncate: yt-dlp's common 59.94/119.88
                // must read 60/120 إطار/ثانية, not 59/119.
                if (best.fps in 50.0..1000.0) "${best.fps.roundToInt()} إطار/ثانية" else null,
                if (silentSource) "بلا صوت" else null,
                formatSize(size)?.let { "نحو $it" },
            ).joinToString(" • ").ifBlank { "جودة ${shortSide}p" }
            // When another row shares this p-label, name the orientation
            // in the label itself so the two rows are told apart at a
            // glance, not only by the dimensions in the detail line.
            // When another row shares short side AND orientation too,
            // add the full dimensions so every row's label (and thus its
            // accessibility description) is distinct.
            val orientation = orientationOf(best)
            options += QualityOption(
                label = when {
                    orientation != null &&
                        (orientationCounts[shortSide to orientation] ?: 0) > 1 ->
                        "${shortSide}p $orientation ${best.width}×$height"
                    (labelCounts[shortSide] ?: 0) > 1 && orientation != null ->
                        "${shortSide}p $orientation"
                    else -> "${shortSide}p"
                },
                detail = detail,
                // Every fallback stays capped at the chosen dimensions:
                // an unbounded trailing /b would silently download the
                // best merged file (e.g. 1080p for a 720p pick) when no
                // separate audio and no merged file exist at that size.
                selector = if (silentSource) "bv*$caps" else "bv*$caps+ba/b$caps",
                // The representative video format exists by construction,
                // so a separate audio format makes this two files for
                // certain; without one it falls back to a merged file.
                expectedFiles = if (hasSeparateAudio) 2 else 1,
                secondFilePossible = !silentSource && !hasSeparateAudio,
            )
        }
    if (formats.isEmpty() || hasSeparateAudio) {
        options += QualityOption(
            label = "صوت فقط",
            detail = formatSize(bestAudioSize)?.let { "نحو $it" } ?: "ملف صوتي خفيف",
            selector = "ba",
            audioOnly = true,
        )
    }
    return options
}

/** A downloaded file shown in the library list. */
data class DownloadedVideo(
    val name: String,
    val sizeBytes: Long,
    val modifiedSec: Long,
    val uri: String,
)

/** Bundle-safe encoding of the playing video. Pure for tests. */
fun encodeDownloadedVideo(video: DownloadedVideo?): List<Any> =
    if (video == null) emptyList()
    else listOf(video.name, video.sizeBytes, video.modifiedSec, video.uri)

fun decodeDownloadedVideo(saved: List<Any>): DownloadedVideo? =
    if (saved.size != 4) null
    else DownloadedVideo(
        name = saved[0] as String,
        sizeBytes = (saved[1] as Number).toLong(),
        modifiedSec = (saved[2] as Number).toLong(),
        uri = saved[3] as String,
    )

/** rememberSaveable saver so recreation returns to the player, not home. */
val DownloadedVideoSaver = listSaver<DownloadedVideo?, Any>(
    save = { encodeDownloadedVideo(it) },
    restore = { decodeDownloadedVideo(it) },
)

/** What system back does inside the player. Pure for tests. */
enum class PlayerBackAction { ExitFullscreen, GoHome }

/**
 * Back in fullscreen only leaves fullscreen; back windowed returns home.
 * It never finishes the activity. Pure for tests.
 */
fun playerBackAction(fullscreen: Boolean): PlayerBackAction =
    if (fullscreen) PlayerBackAction.ExitFullscreen else PlayerBackAction.GoHome

/**
 * Height reserved below/above the video in the windowed player: vertical
 * padding (32) + two-line title (48) + spacers (36) + seek slider (48) +
 * time text (18) + buttons row (40), plus slack for font scaling.
 */
const val WINDOWED_PLAYER_CONTROLS_RESERVE_DP = 240

/** Windowed video height on a tall (portrait) screen. */
const val WINDOWED_PLAYER_VIDEO_MAX_DP = 240

/**
 * Windowed video height for a screen of [screenHeightDp]: the usual
 * 240dp on tall screens, shrinking on short (landscape) screens so the
 * title, slider, time and the play/fullscreen/back buttons all stay on
 * screen instead of sliding off the bottom. Pure for tests.
 */
fun windowedPlayerVideoHeightDp(screenHeightDp: Int): Int =
    minOf(
        WINDOWED_PLAYER_VIDEO_MAX_DP,
        (screenHeightDp - WINDOWED_PLAYER_CONTROLS_RESERVE_DP).coerceAtLeast(0),
    )

/** Total windowed player content height; must not exceed the screen. */
fun windowedPlayerContentHeightDp(screenHeightDp: Int): Int =
    WINDOWED_PLAYER_CONTROLS_RESERVE_DP + windowedPlayerVideoHeightDp(screenHeightDp)

/**
 * Whether an open player must close back to home: only when the
 * download thread is waiting for the quality choice, whose rows and
 * cancel button live on the home screen. Pure for tests.
 */
internal fun playerMustReturnHome(playing: Boolean, phase: Phase): Boolean =
    playing && phase == Phase.CHOOSING_QUALITY

/**
 * Saveable-state key for one player field of one video. Binding the key
 * to the uri is what keeps a second video from restoring the first
 * video's position/paused/fullscreen, while recreation of the same
 * video still restores its own. Pure for tests.
 */
fun playerSaveableKey(uri: String, field: String): String = "player:$field:$uri"

/** Where a recreated player resumes. Pure for tests. */
data class PlayerResume(val seekToMs: Int, val shouldPlay: Boolean)

fun playerResume(savedPositionMs: Int, wasPlaying: Boolean, durationMs: Int): PlayerResume {
    // A finished video reopens from the beginning, playing: the saved
    // end position (completion leaves positionMs at duration with
    // resumePlaying=false) must not reopen paused on the last frame.
    // Mid-video recreation is untouched: same position, playing only
    // if it was playing.
    if (durationMs > 0 && savedPositionMs >= durationMs) {
        return PlayerResume(seekToMs = 0, shouldPlay = true)
    }
    val seek = if (savedPositionMs <= 0) 0 else savedPositionMs
    return PlayerResume(seekToMs = seek, shouldPlay = wasPlaying)
}

/** Audio-focus changes the player reacts to, mapped from AudioManager. */
enum class PlayerAudioFocus { GAIN, LOSS, LOSS_TRANSIENT, LOSS_TRANSIENT_CAN_DUCK }

/** What the player must do after a lifecycle/audio-focus transition. */
enum class PlayerPlaybackAction { PAUSE, RESUME, DUCK, UNDUCK }

/**
 * Why playback is paused, so it resumes only when it should: going to
 * the background (Home) pauses and returning resumes only if it was
 * playing before; a manual pause before leaving must never auto-resume.
 * A transient audio-focus loss (call, another app's short sound)
 * pauses and resumes on gain; a permanent loss pauses for good; a
 * duckable loss only lowers the volume. Pure for tests.
 */
data class PlayerPauseState(
    val backgrounded: Boolean = false,
    val resumeOnForeground: Boolean = false,
    val resumeOnFocusGain: Boolean = false,
    val ducked: Boolean = false,
)

data class PlayerPauseTransition(
    val state: PlayerPauseState,
    val actions: Set<PlayerPlaybackAction>,
)

/** ON_PAUSE: pause if playing, remember to resume on return. Pure. */
fun playerWentBackground(state: PlayerPauseState, isPlaying: Boolean): PlayerPauseTransition =
    PlayerPauseTransition(
        state = state.copy(
            backgrounded = true,
            resumeOnForeground = state.resumeOnForeground || isPlaying,
        ),
        actions = if (isPlaying) setOf(PlayerPlaybackAction.PAUSE) else emptySet(),
    )

/**
 * ON_RESUME: resume only if playback was interrupted by the background
 * (or by a focus loss that regained focus while backgrounded). A video
 * the user paused manually before leaving stays paused. Pure.
 */
fun playerCameForeground(state: PlayerPauseState): PlayerPauseTransition {
    val resume = state.resumeOnForeground || state.resumeOnFocusGain
    return PlayerPauseTransition(
        state = state.copy(
            backgrounded = false,
            resumeOnForeground = false,
            resumeOnFocusGain = false,
        ),
        actions = if (resume) setOf(PlayerPlaybackAction.RESUME) else emptySet(),
    )
}

/** Audio-focus change: pause/duck/resume as the loss kind demands. Pure. */
fun playerAudioFocusChanged(
    state: PlayerPauseState,
    focus: PlayerAudioFocus,
    isPlaying: Boolean,
): PlayerPauseTransition = when (focus) {
    PlayerAudioFocus.LOSS -> PlayerPauseTransition(
        // Another app owns audio now: pause and never auto-resume.
        state = state.copy(resumeOnForeground = false, resumeOnFocusGain = false),
        actions = if (isPlaying) setOf(PlayerPlaybackAction.PAUSE) else emptySet(),
    )
    PlayerAudioFocus.LOSS_TRANSIENT -> PlayerPauseTransition(
        state = state.copy(resumeOnFocusGain = state.resumeOnFocusGain || isPlaying),
        actions = if (isPlaying) setOf(PlayerPlaybackAction.PAUSE) else emptySet(),
    )
    PlayerAudioFocus.LOSS_TRANSIENT_CAN_DUCK -> PlayerPauseTransition(
        state = state.copy(ducked = true),
        actions = if (isPlaying) setOf(PlayerPlaybackAction.DUCK) else emptySet(),
    )
    PlayerAudioFocus.GAIN -> {
        val actions = mutableSetOf<PlayerPlaybackAction>()
        if (state.ducked) actions += PlayerPlaybackAction.UNDUCK
        // Never start sound while backgrounded; the foreground
        // transition resumes instead if a resume is still owed.
        val resume = state.resumeOnFocusGain && !state.backgrounded
        if (resume) actions += PlayerPlaybackAction.RESUME
        PlayerPauseTransition(
            state = state.copy(
                ducked = false,
                resumeOnFocusGain = if (resume) false else state.resumeOnFocusGain,
            ),
            actions = actions,
        )
    }
}

/**
 * Manual pause/play (and completion/error, which reuse this) cancels
 * any owed auto-resume. It also restores full volume: those paths
 * abandon audio focus right after, so no GAIN event will ever arrive
 * for this focus request to unduck a ducked player — without this the
 * next manual play would stay at 20% for the whole player session.
 * Pure.
 */
fun playerManualControl(state: PlayerPauseState): PlayerPauseTransition =
    PlayerPauseTransition(
        state = state.copy(
            resumeOnForeground = false,
            resumeOnFocusGain = false,
            ducked = false,
        ),
        actions = if (state.ducked) {
            setOf(PlayerPlaybackAction.UNDUCK)
        } else {
            emptySet()
        },
    )

/** Player state after a playback error. Pure for tests. */
data class PlayerErrorState(
    val message: String,
    val isPlaying: Boolean,
    val resumePlaying: Boolean,
    val prepared: Boolean,
)

/**
 * Maps a MediaPlayer error to the Arabic message shown instead of
 * VideoView's default English dialog. Every error stops playback state:
 * nothing is playing, nothing auto-resumes after recreation, and the
 * poll loop must not revive position/controls for a dead file.
 */
fun playerErrorState(what: Int, extra: Int): PlayerErrorState {
    val message = when {
        extra == MediaPlayer.MEDIA_ERROR_UNSUPPORTED ||
            extra == MediaPlayer.MEDIA_ERROR_MALFORMED ->
            "تعذّر تشغيل هذا الملف: صيغته غير مدعومة في مشغّل الجهاز. جرّب تنزيله بجودة أو صيغة أخرى، أو احذفه من «فيديوهاتي المنزّلة»."
        extra == MediaPlayer.MEDIA_ERROR_IO ->
            "تعذّر تشغيل هذا الملف: يبدو أنه محذوف أو تالف أو لا يمكن الوصول إليه. احذفه من «فيديوهاتي المنزّلة» ونزّله مجددًا إن احتجته."
        extra == MediaPlayer.MEDIA_ERROR_TIMED_OUT ->
            "تعذّر تشغيل هذا الملف: انتهت مهلة القراءة. حاول مجددًا، وإن تكرر الخطأ فاحذف الملف ونزّله من جديد."
        what == MediaPlayer.MEDIA_ERROR_SERVER_DIED ->
            "توقف مشغّل الجهاز فجأة أثناء التشغيل. عودة ثم افتح الملف مجددًا."
        else ->
            "تعذّر تشغيل هذا الملف لسبب غير معروف. عودة وجرّب ملفًا آخر، أو احذفه ونزّله مجددًا."
    }
    return PlayerErrorState(
        message = message,
        isPlaying = false,
        resumePlaying = false,
        prepared = false,
    )
}

/**
 * Newest first, videos and audio only, no empty rows. Pure for tests.
 * modifiedSec has one-second resolution and neither the MediaStore query
 * nor the fallback folder listing guarantees an input order, so ties break
 * by name then uri: two downloads finished in the same second keep the
 * same relative order across refreshes instead of swapping places.
 */
fun sortDownloads(items: List<DownloadedVideo>): List<DownloadedVideo> =
    items.filter { it.name.isNotBlank() && it.sizeBytes > 0 }
        .sortedWith(
            compareByDescending<DownloadedVideo> { it.modifiedSec }
                .thenBy { it.name }
                .thenBy { it.uri },
        )

/**
 * Downloads saved by the fallback path (app-specific folder) as library
 * rows. Temp copies from an interrupted fallback save (.name.<rand>.part)
 * are not finished downloads and stay hidden; the .part suffix alone marks
 * them, since a finished download whose title starts with a dot (".hack")
 * is a real file that must appear. Pure for tests; the caller supplies how
 * a file becomes a playable uri.
 */
fun fallbackDownloads(files: List<File>, uriOf: (File) -> String): List<DownloadedVideo> =
    files.filter { it.isFile && !it.name.endsWith(".part") }
        .map {
            DownloadedVideo(
                name = it.name,
                sizeBytes = it.length(),
                modifiedSec = it.lastModified() / 1000,
                uri = uriOf(it),
            )
        }

/**
 * Library = MediaStore rows plus fallback-folder files. A fallback file
 * identical in name and size to a MediaStore row is the same download
 * seen twice, so the MediaStore row wins. Pure for tests.
 */
fun mergeDownloads(
    mediaStore: List<DownloadedVideo>,
    fallback: List<DownloadedVideo>,
): List<DownloadedVideo> = sortDownloads(
    mediaStore + fallback.filter { f ->
        mediaStore.none { it.name == f.name && it.sizeBytes == f.sizeBytes }
    },
)

/**
 * Own downloads for the library: MediaStore (no storage permission for
 * own files) plus the fallback folder saveToDownloads uses when
 * MediaStore fails, so a fallback-saved download does not vanish from
 * «فيديوهاتي المنزّلة» after a refresh.
 */
/** Exact MediaStore relative path saveToDownloads writes our downloads to. */
const val LIBRARY_RELATIVE_PATH = "Download/صائد الفيديو"

/**
 * True only for our own folder's exact relative path (MediaStore may or
 * may not keep the trailing slash). A folder merely containing our name,
 * like «Download/صائد الفيديو القديم/», is not ours and must not appear
 * in «فيديوهاتي المنزّلة».
 */
fun isLibraryPath(path: String): Boolean =
    path == LIBRARY_RELATIVE_PATH || path == "$LIBRARY_RELATIVE_PATH/"

/**
 * Selection restricting the library query to our folder in MediaStore
 * itself, instead of fetching every download and filtering in Kotlin.
 * Exact-path equality, not LIKE containment, so look-alike folders whose
 * name contains ours are excluded by the query itself. IS_PENDING must
 * be 0: saveToDownloads inserts the row pending and clears it only after
 * the copy completes, so a pending row is a partial file (still being
 * written, or left behind if the app was killed mid-copy) and must
 * never appear in «فيديوهاتي المنزّلة» as playable.
 */
fun librarySelection(): Pair<String, Array<String>> =
    "(${MediaStore.Downloads.RELATIVE_PATH} = ? OR " +
        "${MediaStore.Downloads.RELATIVE_PATH} = ?) AND " +
        "${MediaStore.Downloads.IS_PENDING} = 0" to
        arrayOf(LIBRARY_RELATIVE_PATH, "$LIBRARY_RELATIVE_PATH/")

/**
 * Runs the library query on Dispatchers.IO so refreshing «فيديوهاتي
 * المنزّلة» never blocks the UI thread, however many downloads exist.
 */
suspend fun <T> loadLibrary(query: () -> T): T = withContext(Dispatchers.IO) { query() }

/**
 * One library query at a time, without dropping refresh requests that
 * arrive while a query is running. [request] returns true when the
 * caller should start querying; during a running query it records a
 * pending refresh instead. [finish] is called after each query and
 * returns true exactly once when a pending request arrived, so the
 * caller re-queries with post-change state (a completed download is
 * not missed, a deleted row is not restored by the stale query).
 * Main-thread confined by the UI. Pure for tests.
 */
class LibraryRefreshGate {
    private var loading = false
    private var pending = false

    fun request(): Boolean {
        if (loading) {
            pending = true
            return false
        }
        loading = true
        return true
    }

    fun finish(): Boolean {
        if (pending) {
            pending = false
            return true
        }
        loading = false
        return false
    }

    /**
     * True while a newer refresh request is waiting behind the running
     * query. Checked on the main thread between the query returning and
     * [finish] with no suspension point in between, so no request can
     * slip in after the check and before the re-query is decided.
     */
    fun hasPendingRefresh(): Boolean = pending

    fun reset() {
        loading = false
        pending = false
    }
}

/**
 * The query result to display, or null when a newer refresh request
 * arrived while this query ran and superseded it. A superseded result
 * must never be assigned, not even until the pending re-query lands:
 * a query that started before a delete and completes after it still
 * contains the deleted row, and assigning it would resurrect that row
 * (play/delete enabled, the in-flight delete mark already cleared)
 * until the re-query finishes. Pure for tests.
 */
fun freshLibraryResult(
    result: LibraryQueryResult,
    gate: LibraryRefreshGate,
): LibraryQueryResult? = if (gate.hasPendingRefresh()) null else result

/** What the library list area shows. Pure for tests. */
enum class LibraryListState { LOADING, ERROR, EMPTY, CONTENT }

/**
 * Loading and failure outrank emptiness: an empty list while the query
 * runs is «جارٍ التحميل», after a failed query it is an error with
 * retry, and only a successful query may call the library empty.
 * Rows already on screen stay visible during a refresh or a partial
 * failure instead of flashing away. Pure for tests.
 */
fun libraryListState(loading: Boolean, failed: Boolean, itemCount: Int): LibraryListState = when {
    itemCount > 0 -> LibraryListState.CONTENT
    loading -> LibraryListState.LOADING
    failed -> LibraryListState.ERROR
    else -> LibraryListState.EMPTY
}

/**
 * Library query outcome: the rows found plus whether any source
 * (MediaStore or the fallback folder) failed, so a failure is shown
 * as an error instead of being swallowed into an empty list.
 */
data class LibraryQueryResult(val items: List<DownloadedVideo>, val failed: Boolean)

/** Merges both library sources, keeping failure visible. Pure for tests. */
fun combineLibraryResults(
    mediaStore: Result<List<DownloadedVideo>>,
    fallback: Result<List<DownloadedVideo>>,
): LibraryQueryResult = LibraryQueryResult(
    items = mergeDownloads(
        mediaStore.getOrDefault(emptyList()),
        fallback.getOrDefault(emptyList()),
    ),
    failed = mediaStore.isFailure || fallback.isFailure,
)

fun queryDownloads(context: Context): LibraryQueryResult {
    val mediaStore = runCatching {
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Downloads._ID,
            MediaStore.Downloads.DISPLAY_NAME,
            MediaStore.Downloads.SIZE,
            MediaStore.Downloads.DATE_MODIFIED,
            MediaStore.Downloads.RELATIVE_PATH,
        )
        val items = mutableListOf<DownloadedVideo>()
        // Restrict in the selection itself so MediaStore returns only our
        // folder's rows instead of every download on the device.
        val (selection, selectionArgs) = librarySelection()
        // A null cursor is a failed query, not an empty library.
        val cursor = context.contentResolver.query(collection, projection, selection, selectionArgs, null)
            ?: error("MediaStore query returned no cursor")
        cursor.use { c ->
            val idI = c.getColumnIndexOrThrow(MediaStore.Downloads._ID)
            val nameI = c.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
            val sizeI = c.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
            val modI = c.getColumnIndexOrThrow(MediaStore.Downloads.DATE_MODIFIED)
            val pathI = c.getColumnIndex(MediaStore.Downloads.RELATIVE_PATH)
            while (c.moveToNext()) {
                val path = if (pathI >= 0) c.getString(pathI) ?: "" else ""
                if (!isLibraryPath(path)) continue
                val uri = Uri.withAppendedPath(collection, c.getLong(idI).toString())
                items += DownloadedVideo(
                    name = c.getString(nameI) ?: continue,
                    sizeBytes = c.getLong(sizeI),
                    modifiedSec = c.getLong(modI),
                    uri = uri.toString(),
                )
            }
        }
        items.toList()
    }

    val fallback = runCatching {
        // Same two roots saveToDownloads falls back to, in the same order.
        val roots = listOfNotNull(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            context.filesDir,
        ).distinctBy { it.absolutePath }
        val files = roots.flatMap { root ->
            val dir = File(root, "صائد الفيديو")
            // Absent folder = no fallback downloads; an existing but
            // unreadable folder is a failed query, not an empty one.
            dir.listFiles()?.toList() ?: if (dir.exists()) error("fallback folder unreadable") else emptyList()
        }
        fallbackDownloads(files) { Uri.fromFile(it).toString() }
    }

    return combineLibraryResults(mediaStore, fallback)
}

/**
 * Library list after a delete request. Cancelling the confirmation keeps
 * every row and never calls [deleter]; confirming removes the row only
 * when the file was actually deleted, so a failed delete keeps the row
 * visible instead of pretending it is gone. Pure for tests.
 */
fun applyLibraryDelete(
    downloads: List<DownloadedVideo>,
    video: DownloadedVideo,
    confirmed: Boolean,
    deleter: (DownloadedVideo) -> Boolean,
): List<DownloadedVideo> = when {
    !confirmed -> downloads
    deleter(video) -> downloads.filter { it.uri != video.uri }
    else -> downloads
}

/**
 * In-flight delete state, one entry per uri being deleted. Beginning a
 * delete for a uri already in flight returns null: the caller must not
 * delete again (the file is already going away, so a second attempt
 * would fail on a missing file and show a false error after the first
 * delete succeeded) and must not touch the row. Pure for tests.
 */
fun beginLibraryDelete(deleting: Set<String>, uri: String): Set<String>? =
    if (uri in deleting) null else deleting + uri

/** Clears the in-flight mark when a delete finishes, win or lose. Pure. */
fun finishLibraryDelete(deleting: Set<String>, uri: String): Set<String> = deleting - uri

/**
 * Library list after one delete completes, applied to the list as it is
 * at completion time. Concurrent deletes of different rows each filter
 * the current list, so neither assignment can resurrect the row the
 * other removed (filtering the snapshot captured at confirm time did).
 * A failed delete keeps every row. Pure for tests.
 */
fun applyDeleteOutcome(
    downloads: List<DownloadedVideo>,
    video: DownloadedVideo,
    deleted: Boolean,
): List<DownloadedVideo> =
    if (deleted) downloads.filter { it.uri != video.uri } else downloads

/**
 * Delete-failure message after a library refresh starts. A manual
 * refresh (the «تحديث» / «إعادة المحاولة» buttons) clears it: the
 * message itself told the user to refresh and retry, so keeping it
 * under the refreshed list — even when the row is gone — would ask
 * for the refresh they just did. Automatic refreshes (first mount,
 * download DONE, and the one right after a delete completes) keep
 * it, or a failed delete's message would vanish in the same breath
 * it was set. Before any refresh the message stays. Pure for tests.
 */
fun deleteErrorAfterLibraryRefresh(current: String?, manual: Boolean): String? =
    if (manual) null else current

/**
 * Download state after a library delete completes. Only a successful
 * delete of the exact uri the DONE card saved clears [DownloadUiState.savedUri]
 * (which hides «شغّل الآن», shown only while DONE with a savedUri) and
 * [DownloadUiState.savedTo] (the «حُفظ في…» line): the download did
 * succeed, so the DONE message stays, but nothing may point at the
 * deleted file. Deleting another video, a failed delete, or any state
 * other than DONE is returned untouched. Pure for tests.
 */
fun stateAfterLibraryDelete(
    state: DownloadUiState,
    deletedUri: String,
    deleted: Boolean,
): DownloadUiState =
    if (deleted && state.phase == Phase.DONE && state.savedUri == deletedUri) {
        state.copy(savedUri = null, savedTo = null)
    } else {
        state
    }

/**
 * Removes the fallback twin of a deleted MediaStore row from each root:
 * only a file matching name AND size, the same identity mergeDownloads
 * hides. A same-name file of a different size is a different, visible
 * download and must survive. Pure file work for tests.
 */
fun deleteFallbackTwins(roots: List<File>, video: DownloadedVideo) {
    roots.forEach { root ->
        runCatching {
            val twin = File(File(root, "صائد الفيديو"), video.name)
            if (twin.isFile && twin.length() == video.sizeBytes) twin.delete()
        }
    }
}

/**
 * Deletes a library file for real: a MediaStore row (content uri) through
 * the content resolver, a fallback-folder file (file uri) from disk. A
 * same-name, same-size fallback twin of a MediaStore row (hidden by
 * mergeDownloads) is removed too, or it would resurface as the same row
 * after refresh. True only when the row's own file is gone.
 */
fun deleteDownloadFile(context: Context, video: DownloadedVideo): Boolean {
    val uri = Uri.parse(video.uri)
    val deleted = runCatching {
        when (uri.scheme) {
            "content" -> context.contentResolver.delete(uri, null, null) > 0
            "file" -> uri.path?.let { File(it).delete() } ?: false
            else -> false
        }
    }.getOrDefault(false)
    if (deleted && uri.scheme == "content") {
        val roots = listOfNotNull(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            context.filesDir,
        ).distinctBy { it.absolutePath }
        deleteFallbackTwins(roots, video)
    }
    return deleted
}

/**
 * Turns yt-dlp's per-file progress callbacks into one total, monotonic
 * progress for the whole download.
 *
 * A `bv*+ba` selector downloads two files back to back, and each callback
 * reports only the current file's percentage: written to the UI as-is, the
 * bar reached ~100% at the end of the video file, dropped near zero when
 * the audio file started, then sat at "جارٍ التنزيل ٪100" through the
 * FFmpeg merge with no label. This aggregator instead:
 * - aggregates downloaded bytes across files (total sizes parsed from the
 *   yt-dlp line), reserving an estimate for a not-yet-seen audio file so
 *   the video file alone cannot claim the whole bar — but only when a
 *   second file is certain ([QualityOption.expectedFiles] derived from
 *   the actual formats); a merely possible one (the selector may fall
 *   back to a single merged file) reserves nothing and keeps the
 *   generic stage until a second file actually appears, so a lone
 *   merged file still reaches 99%;
 * - falls back to equal weight per file when no sizes are reported;
 * - never lets the displayed value drop (peak clamp), whatever the
 *   estimates do;
 * - names the stage (video file, audio file, or the merge), detected
 *   from `Destination:` lines and the `[Merger]` line.
 * Progress is capped at 99% while downloading/merging; 100% belongs to
 * the saving phase that follows.
 */
internal class DownloadProgressAggregator(
    private val expectedFiles: Int,
    private val audioOnly: Boolean = false,
    private val secondFilePossible: Boolean = false,
) {
    data class Update(val progress: Float, val stage: DownloadStage, val etaSec: Long = -1)

    /** Files that may still appear, including a merely possible second. */
    private val maxFiles = if (secondFilePossible) maxOf(expectedFiles, 2) else expectedFiles

    private var fileIndex = 0
    private var lastDestination: String? = null
    private var lastRaw = 0f
    private val fileTotals = mutableMapOf<Int, Double>()
    private val fileDownloaded = mutableMapOf<Int, Double>()
    private var peak = 0f
    private var merging = false
    private var lastEtaSec = -1L
    private var lastSpeedBytes: Double? = null

    fun initialStage(): DownloadStage = stage()

    fun onCallback(rawProgress: Float, line: String, etaSeconds: Long = -1): Update {
        if (line.contains("[Merger]") || line.contains("Merging formats")) {
            merging = true
            peak = maxOf(peak, 0.99f)
            lastEtaSec = -1
            return Update(peak, DownloadStage.MERGING)
        }
        if (merging) return Update(peak, DownloadStage.MERGING)

        val destination = DESTINATION_REGEX.find(line)?.groupValues?.get(1)?.trim()
        if (destination != null) {
            // A different destination after the first is the next file
            // (the audio track); the same name again is a retry/resume of
            // the current file and must not advance the stage.
            if (lastDestination != null && destination != lastDestination &&
                fileIndex < maxFiles - 1
            ) {
                completeCurrentFile()
                fileIndex++
            }
            lastDestination = destination
            lastRaw = 0f
            // No speed/ETA on a Destination line: keep the last total
            // estimate instead of flickering «المتبقي» off at the seam.
            return Update(peak, stage(), lastEtaSec)
        }

        val raw = rawProgress.coerceIn(0f, 1f)
        // No Destination line seen (some extractors): a sharp drop after a
        // near-complete file is the next file starting.
        if (fileIndex < maxFiles - 1 && lastRaw > 0.9f && raw < lastRaw - 0.5f) {
            completeCurrentFile()
            fileIndex++
        }
        lastRaw = raw
        parseTotalBytes(line)?.let { total ->
            fileTotals[fileIndex] = total
            fileDownloaded[fileIndex] = total * raw
        }
        peak = maxOf(peak, compute()).coerceAtMost(0.99f)
        lastEtaSec = totalEtaSec(line, etaSeconds)
        return Update(peak, stage(), lastEtaSec)
    }

    /**
     * «المتبقي» for the whole download, not the current file alone
     * (عيب كونان 2851): yt-dlp's etaSeconds covers only the file being
     * fetched, so a video at 50% with ETA 00:10 displayed «المتبقي
     * ٠:١٠» while half the video, the whole audio file and the merge
     * were still ahead. Measure instead on the total remaining bytes
     * of every file (same reserve model as [compute]) at the current
     * speed parsed from the line; without a speed, derive it from the
     * raw ETA and the current file's remaining bytes. When the total
     * cannot be measured (no sizes reported) and another file may
     * still come, hide the estimate (-1) rather than pass the current
     * file's ETA off as the whole download's; on the last possible
     * file the raw ETA already is the remaining download.
     */
    private fun totalEtaSec(line: String, etaSeconds: Long): Long {
        val totals = byteTotals(reservePossibleSecond = true)
        if (totals != null) {
            val (total, downloaded) = totals
            val remaining = (total - downloaded).coerceAtLeast(0.0)
            // Lines without a speed (a file's 100% line) reuse the last
            // measured speed, so the estimate survives the file seam
            // instead of flickering off until the next file reports.
            val speed = parseSpeedBytes(line)?.also { lastSpeedBytes = it }
                ?: lastSpeedBytes ?: run {
                val currentTotal = fileTotals[fileIndex]
                val currentRemaining =
                    if (currentTotal != null) currentTotal - (fileDownloaded[fileIndex] ?: 0.0) else 0.0
                if (etaSeconds > 0 && currentRemaining > 0) currentRemaining / etaSeconds else null
            }
            if (speed != null && speed > 0) {
                return kotlin.math.ceil(remaining / speed).toLong()
            }
            // Sizes known but no speed and no usable raw ETA: only the
            // last file's raw ETA (if any) can be shown as-is below.
            if (fileIndex < maxFiles - 1) return -1
        } else if (fileIndex < maxFiles - 1) {
            return -1
        }
        return etaSeconds
    }

    private fun completeCurrentFile() {
        fileTotals[fileIndex]?.let { fileDownloaded[fileIndex] = it }
    }

    private fun stage(): DownloadStage = when {
        merging -> DownloadStage.MERGING
        audioOnly -> DownloadStage.AUDIO
        fileIndex > 0 -> DownloadStage.AUDIO
        // A merely possible second file may never come (single merged
        // fallback, expectedFiles == 1), so the first file is not
        // named «video» yet.
        expectedFiles > 1 -> DownloadStage.VIDEO
        else -> DownloadStage.DOWNLOADING
    }

    private fun compute(): Float {
        val totals = byteTotals(reservePossibleSecond = false)
        if (totals != null) {
            return (totals.second / totals.first).toFloat().coerceIn(0f, 0.99f)
        }
        if (secondFilePossible && fileIndex == 0) {
            // No reservation for a second file that may not exist: this
            // file alone can reach the 99% cap. If a second file does
            // appear, the peak clamp keeps progress monotonic from here.
            return lastRaw.coerceIn(0f, 0.99f)
        }
        // No sizes reported: equal weight per file.
        return ((fileIndex + lastRaw) / maxFiles).coerceIn(0f, 0.99f)
    }

    /**
     * (total bytes, downloaded bytes) across every file, or null when
     * no size has been reported. The progress bar reserves nothing
     * for a merely possible second file, but the ETA must: showing
     * the current file's remaining time as the whole download's is
     * exactly the defect being fixed, so [reservePossibleSecond]
     * adds the same ~tenth estimate a certain unseen file gets.
     */
    private fun byteTotals(reservePossibleSecond: Boolean): Pair<Double, Double>? {
        val knownTotal = fileTotals.values.sum()
        if (knownTotal <= 0) return null
        if (secondFilePossible && fileIndex == 0) {
            val total = if (reservePossibleSecond) knownTotal * 1.10 else knownTotal
            return total to fileDownloaded.values.sum()
        }
        var total = knownTotal
        // Reserve an estimate for file(s) not seen yet (the audio
        // track is roughly a tenth of the video) so the first file
        // finishing does not read as the whole download finishing.
        // "Seen" is by destination/file index, not by reported total:
        // a first file that never reported its total has still been
        // seen, so once the second file reports a total there is no
        // unseen file left to reserve for (counting fileTotals.size
        // held the bar at ~91% until the merge in that case).
        val unseen = maxFiles - (fileIndex + 1)
        if (unseen > 0) total += knownTotal * 0.10 * unseen
        var downloaded = fileDownloaded.values.sum()
        // A completed file that never reported its total (e.g. the
        // video, when only the audio reports a size) must still be
        // credited: without an estimate the denominator is the
        // current file alone, compute() reads just its raw progress,
        // and the peak clamp froze the bar at the first file's
        // equal-weight peak (50%) through the whole first half of
        // the second file. Estimate each such file at the average
        // known file size and credit it in full, so the bar keeps
        // moving through the second file instead.
        val completedUnsized = (0 until fileIndex).count { it !in fileTotals }
        if (completedUnsized > 0) {
            val estimate = knownTotal / fileTotals.size * completedUnsized
            total += estimate
            downloaded += estimate
        }
        if (fileIndex !in fileTotals) {
            // The current file has been seen (its Destination line
            // arrived) but never reported its total — e.g. the audio
            // track after a video file that did report. Without a
            // reserve the denominator is the finished video alone and
            // the numerator already complete, so the first audio line
            // read 99% and the peak clamp held it there for the whole
            // audio download. Reserve the same ~tenth estimate an
            // unseen file gets, credited by this file's own raw
            // progress, so the bar moves through the audio instead.
            val estimate = knownTotal * 0.10
            total += estimate
            downloaded += estimate * lastRaw
        }
        return total to downloaded
    }

    companion object {
        private val DESTINATION_REGEX = Regex("""Destination:\s*(.+)$""")
        private val TOTAL_REGEX = Regex("""of\s+~?\s*([\d.]+)\s*([KMGT]?i?B)\b""")

        private val SPEED_REGEX = Regex("""at\s+([\d.]+)\s*([KMGT]?i?B)/s\b""")

        private fun unitMultiplier(unit: String): Double? = when (unit) {
            "B" -> 1.0
            "KiB" -> 1024.0
            "MiB" -> 1024.0 * 1024
            "GiB" -> 1024.0 * 1024 * 1024
            "TiB" -> 1024.0 * 1024 * 1024 * 1024
            "KB" -> 1e3
            "MB" -> 1e6
            "GB" -> 1e9
            "TB" -> 1e12
            else -> null
        }

        /** Total size from a yt-dlp progress line, e.g. "45.0% of 10.00MiB". */
        internal fun parseTotalBytes(line: String): Double? {
            val match = TOTAL_REGEX.find(line) ?: return null
            val value = match.groupValues[1].toDoubleOrNull() ?: return null
            val multiplier = unitMultiplier(match.groupValues[2]) ?: return null
            return value * multiplier
        }

        /** Speed in bytes/sec from a yt-dlp line, e.g. "at 5.00MiB/s". */
        internal fun parseSpeedBytes(line: String): Double? {
            val match = SPEED_REGEX.find(line) ?: return null
            val value = match.groupValues[1].toDoubleOrNull() ?: return null
            val multiplier = unitMultiplier(match.groupValues[2]) ?: return null
            return (value * multiplier).takeIf { it > 0 }
        }
    }
}

/**
 * Engine seam: every operation takes the process id so it can be killed.
 * getInfo() in youtubedl-android has no process-id overload, so info is
 * fetched through execute(--dump-single-json) with the same id and a
 * socket timeout, making cancel work while fetching info too.
 */
interface DownloadEngine {
    fun init(): Boolean
    fun fetchInfo(url: String, processId: String): VideoMeta?
    fun download(url: String, processId: String, workDir: File, formatSelector: String, onProgress: (Float, Long, String?, String) -> Unit)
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

    override fun download(url: String, processId: String, workDir: File, formatSelector: String, onProgress: (Float, Long, String?, String) -> Unit) {
        val request = YoutubeDLRequest(url)
            .addOption("--no-playlist")
            .addOption("-f", formatSelector)
            .addOption("--merge-output-format", "mp4")
            .addOption("--socket-timeout", "30")
            .addOption("--retries", "3")
            .addOption("-o", File(workDir, "%(title).120B [%(id)s].%(ext)s").absolutePath)
        YoutubeDL.getInstance().execute(request, processId) { progress, etaSeconds, line ->
            val speed = Regex("""at\s+(\S+/s)""").find(line)?.groupValues?.get(1)
            onProgress((progress / 100f).coerceIn(0f, 1f), etaSeconds, speed, line)
        }
    }

    override fun cancel(processId: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
    }
}

/** Thrown when the user cancels while the downloaded file is being saved. */
class SaveCancelledException : Exception("save cancelled")

/** A file published to Downloads; [delete] removes the published copy. */
class SavedDownload(val location: String, val uri: String? = null, private val deleter: () -> Unit) {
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

/**
 * Fallback save into [dir] without ever destroying a previous download of
 * the same name: copy to a unique temp file in the same directory first,
 * then move it atomically to a free destination — on a name clash the new
 * file gets a unique «name (1).ext» name, exactly like MediaStore, so
 * both downloads survive. On cancel/failure only the temp file is
 * deleted, so the previous file survives untouched.
 */
internal fun saveFallbackCopy(
    source: File,
    dir: File,
    isCancelled: () -> Boolean,
): File {
    dir.mkdirs()
    val temp = File.createTempFile(".${source.name}.", ".part", dir)
    try {
        temp.outputStream().use { out ->
            source.inputStream().use { copyWithCancel(it, out, isCancelled) }
        }
        if (isCancelled()) throw SaveCancelledException()
        var suffix = 0
        while (true) {
            val dest = uniqueFallbackDest(dir, source.name, suffix)
            if (dest.exists()) {
                suffix++
                continue
            }
            try {
                // No REPLACE_EXISTING: if the destination appeared after
                // the check above, the move fails and the next free
                // «name (n)» is tried instead of overwriting it.
                Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE)
                return dest
            } catch (e: java.nio.file.FileAlreadyExistsException) {
                suffix++
            } catch (e: AtomicMoveNotSupportedException) {
                // renameTo overwrites silently on POSIX, so only use it
                // while the destination is still free.
                if (dest.exists()) {
                    suffix++
                    continue
                }
                if (temp.renameTo(dest)) return dest
                if (dest.exists()) {
                    suffix++
                    continue
                }
                throw IOException("تعذّر نقل الملف المحفوظ إلى ${dest.name}")
            }
        }
    } catch (e: Exception) {
        runCatching { temp.delete() }
        throw e
    }
}

/** Destination for fallback save: [name] itself, or «base (n).ext» for n≥1. */
internal fun uniqueFallbackDest(dir: File, name: String, suffix: Int): File {
    if (suffix == 0) return File(dir, name)
    val base = name.substringBeforeLast('.', name)
    val ext = name.substringAfterLast('.', "")
    return if (base.isEmpty() || ext.isEmpty()) {
        File(dir, "$name ($suffix)")
    } else {
        File(dir, "$base ($suffix).$ext")
    }
}

/**
 * MIME type for a downloaded file's [extension] (with or without the
 * dot, any case), for the MediaStore row saveToDownloads inserts.
 * The explicit map comes first so the types already shipped
 * (mp4/mp3/mkv/…) never change; anything else (opus/ogg/flac/wav/
 * mov/avi/…) is derived from the extension via [lookup] — Android's
 * MimeTypeMap by default — instead of landing in Downloads as a
 * generic application/octet-stream other apps cannot open by type.
 * Only an extension neither knows stays octet-stream. [lookup] is a
 * seam because MimeTypeMap in the unit-test android.jar is a stub
 * that returns null, so tests inject a lookup mimicking Android.
 */
internal fun mimeForExtension(
    extension: String,
    lookup: (String) -> String? = {
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(it)
    },
): String {
    val ext = extension.trim().trimStart('.').lowercase()
    return when (ext) {
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        else -> lookup(ext)?.takeIf { it.isNotBlank() }
            ?: "application/octet-stream"
    }
}

/**
 * Publishes a pending MediaStore row by clearing IS_PENDING via
 * [clearPending], which returns how many rows the update affected.
 * Zero means the row is gone or the provider refused it, so the file
 * would stay IS_PENDING=1: invisible to the library query (which
 * requires IS_PENDING=0) and to other apps, while the user would
 * still hear «تم التنزيل بنجاح». That is a save failure, not success:
 * delete the row and throw so the caller falls back to the app folder.
 */
/**
 * Success message for a MediaStore save. [actualName] reads the row's
 * DISPLAY_NAME back after publishing: when a same-name file already
 * exists in التنزيلات/صائد الفيديو, MediaProvider silently renames the
 * new row (e.g. `name (1).mp4`), and announcing the requested name
 * would point the user at the older file. A failed/blank read-back
 * falls back to the requested name — the save already succeeded, so
 * the message must never turn it into a failure.
 */
internal fun savedLocationMessage(requestedName: String, actualName: () -> String?): String {
    val name = runCatching { actualName() }.getOrNull()
        ?.takeIf { it.isNotBlank() } ?: requestedName
    return "حُفظ في: التنزيلات/صائد الفيديو/$name"
}

internal fun publishPendingRow(clearPending: () -> Int, deleteRow: () -> Unit) {
    val updated = try {
        clearPending()
    } catch (e: Exception) {
        runCatching { deleteRow() }
        throw e
    }
    if (updated == 0) {
        runCatching { deleteRow() }
        error("MediaStore IS_PENDING update affected 0 rows")
    }
}

class DownloadController(
    private val context: Context?,
    private val engine: DownloadEngine = RealDownloadEngine(context!!),
    // Test seams: publish step and work dir, so SAVING-phase cancel is testable.
    private val saver: ((File, () -> Boolean) -> SavedDownload)? = null,
    private val workDirProvider: ((String) -> File)? = null,
    // Test seam: redirect probing does real network I/O by default.
    private val redirectChecker: (String, () -> Boolean) -> String? =
        { url, isCancelled -> checkRedirectChain(url, isCancelled = isCancelled) },
    // Test seam: pick a quality without UI; null waits for chooseQuality().
    private val qualityChooser: ((List<QualityOption>) -> QualityOption?)? = null,
    private val onState: (DownloadUiState) -> Unit,
) {
    /**
     * Id of the operation this controller started, for [cancel] to reach
     * exactly its own engine process even after a newer controller exists.
     */
    @Volatile private var ownProcessId: String? = null
    @Volatile private var cancelled = false
    // Atomic so the first quality tap wins: rows stay enabled while the
    // phase is CHOOSING_QUALITY, and a fast accidental second tap on
    // another row used to overwrite the first choice before the
    // download thread woke and read it, downloading the wrong quality.
    private val chosenQuality = AtomicReference<QualityOption?>(null)
    @Volatile private var qualityLatch: java.util.concurrent.CountDownLatch? = null

    fun cancel() {
        cancelled = true
        qualityLatch?.countDown()
        ownProcessId?.let { engine.cancel(it) }
    }

    /** User picked a quality row; releases the waiting download thread.
     * Only the first pick counts: a second tap before the phase moves
     * on must not replace it. */
    fun chooseQuality(option: QualityOption) {
        if (chosenQuality.compareAndSet(null, option)) {
            qualityLatch?.countDown()
        }
    }

    /** False when another operation already owns the process-wide guard. */
    fun start(url: String): Boolean {
        val id = UUID.randomUUID().toString()
        if (!activeProcessId.compareAndSet(null, id)) return false
        ownProcessId = id
        cancelled = false
        // Busy state synchronously, before the worker thread exists, so
        // the UI disables download at once and a fast second tap already
        // sees busy instead of racing the thread's first state update.
        onState(DownloadUiState(phase = Phase.PREPARING))
        thread(name = "download") {
            try {
                runDownload(url, id)
            } finally {
                // Release only our own claim: a terminal state already
                // released it (see emit in runDownload) and a new
                // operation may own the guard by now.
                activeProcessId.compareAndSet(id, null)
                if (ownProcessId == id) ownProcessId = null
            }
        }
        return true
    }

    private fun runDownload(url: String, id: String) {
        var state = DownloadUiState(phase = Phase.PREPARING)
        fun emit(newState: DownloadUiState) {
            if (!newState.busy) activeProcessId.compareAndSet(id, null)
            onState(newState)
        }
        if (!engine.init()) {
            emit(state.copy(phase = Phase.FAILED, message = lastEngineInitError ?: "تعذّر تجهيز محرك التنزيل على هذا الهاتف. أعد تشغيل التطبيق وحاول مجددًا."))
            return
        }
        if (cancelled) {
            emit(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
            return
        }
        // 0) Upgrade http to https here too (not only in the UI), so the
        //    probe and yt-dlp only ever see https; then re-validate and
        //    check where the URL redirects before yt-dlp follows it into
        //    the local network.
        val effectiveUrl = upgradeToHttps(url)
        val urlError = validateUrl(effectiveUrl)
            ?: runCatching { redirectChecker(effectiveUrl) { cancelled } }.getOrNull()
        if (cancelled) {
            emit(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
            return
        }
        if (urlError != null) {
            emit(state.copy(phase = Phase.FAILED, message = urlError))
            return
        }
        // 1) Info (best effort: some sites fail info but still download).
        //    Cancellable: same process id + socket timeout as the download.
        state = state.copy(phase = Phase.FETCHING_INFO)
        emit(state)
        // Check immediately before fetchInfo, not only earlier: cancel()
        // destroys the engine process at press time, but the process is
        // registered inside YoutubeDL.execute when fetchInfo/download
        // actually starts. A cancel landing in between destroyed
        // nothing, so the flag must be re-read at the last moment
        // before starting engine work (and again in progress callbacks).
        if (cancelled) {
            emit(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
            return
        }
        var meta: VideoMeta? = null
        runCatching { engine.fetchInfo(effectiveUrl, id) }
            .onSuccess {
                meta = it
                if (it != null) {
                    state = state.copy(title = it.title, platform = it.platform, durationSec = it.durationSec)
                    emit(state)
                }
            }
            .onFailure { android.util.Log.w("VideoHunter", "fetchInfo failed, continuing", it) }
        if (cancelled) {
            emit(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
            return
        }

        // 1.5) Ask the user for quality before downloading (his choice).
        // The thread waits on a latch; cancel releases it as CANCELLED.
        val options = buildQualityOptions(meta)
        val chosen: QualityOption?
        if (qualityChooser != null) {
            chosen = qualityChooser.invoke(options)
        } else {
            chosenQuality.set(null)
            val latch = java.util.concurrent.CountDownLatch(1)
            qualityLatch = latch
            state = state.copy(phase = Phase.CHOOSING_QUALITY, qualityOptions = options)
            emit(state)
            // Timed wait, not a bare await: a cancel landing between the
            // cancelled check above and the latch assignment would count
            // down a latch that did not exist yet and hang this thread
            // forever with no UI left to release it.
            while (!cancelled && chosenQuality.get() == null) {
                if (latch.await(250, java.util.concurrent.TimeUnit.MILLISECONDS)) break
            }
            qualityLatch = null
            chosen = chosenQuality.get()
        }
        if (cancelled || chosen == null) {
            emit(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل.", qualityOptions = emptyList()))
            return
        }
        state = state.copy(qualityOptions = emptyList())

        // 2) Download into a private temp dir, then publish to Downloads via MediaStore.
        val workDir = (workDirProvider?.invoke(id)
            ?: File(context!!.cacheDir, "downloads/$id")).apply { mkdirs() }
        try {
            // A `bv*+ba` selector is two files then a merge when the
            // formats really split that way, but one merged file when
            // they do not; the chosen option carries the count derived
            // from the actual formats, and the per-file callbacks are
            // aggregated into one monotonic total with a named stage
            // instead of showing each file's percentage as the whole
            // download's (bar near 100%, drop to near zero for the
            // audio file, then unlabeled merging at 100%).
            val progressAggregator = DownloadProgressAggregator(
                expectedFiles = chosen.expectedFiles,
                audioOnly = chosen.audioOnly,
                secondFilePossible = chosen.secondFilePossible,
            )
            state = state.copy(
                phase = Phase.DOWNLOADING,
                progress = 0f,
                stage = progressAggregator.initialStage(),
            )
            emit(state)
            // Same last-moment check before download (see fetchInfo).
            if (cancelled) {
                emit(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
                return
            }
            engine.download(effectiveUrl, id, workDir, chosen.selector) { progress, etaSeconds, speed, line ->
                if (cancelled) {
                    // The cancel arrived before the engine registered
                    // its process, so the destroy at press time hit
                    // nothing. Now the process exists (it is reporting
                    // progress): destroy it again and emit no
                    // DOWNLOADING state, instead of downloading to the
                    // end only to throw the result away.
                    engine.cancel(id)
                    return@download
                }
                val update = progressAggregator.onCallback(progress, line, etaSeconds)
                state = state.copy(
                    phase = Phase.DOWNLOADING,
                    progress = update.progress,
                    stage = update.stage,
                    // Total remaining time from the aggregator (all
                    // files' remaining bytes at the current speed),
                    // never yt-dlp's current-file ETA shown as the
                    // whole download's «المتبقي» (عيب كونان 2851).
                    etaSec = if (update.stage == DownloadStage.MERGING) -1 else update.etaSec,
                    speed = if (update.stage == DownloadStage.MERGING) null else speed ?: state.speed,
                )
                emit(state)
            }
            if (cancelled) {
                emit(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
                return
            }
            val file = workDir.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
                ?.maxByOrNull { it.length() }
            if (file == null || file.length() == 0L) {
                emit(state.copy(phase = Phase.FAILED, message = "انتهى التنزيل دون ملف. قد يكون الرابط غير مدعوم أو المحتوى محميًا."))
                return
            }
            state = state.copy(phase = Phase.SAVING, progress = 1f, stage = null)
            emit(state)
            // Cancel stays live during SAVING: the copy checks it per chunk,
            // and a cancel landing after publishing deletes the published
            // copy instead of reporting success.
            val saved = saver?.invoke(file) { cancelled } ?: saveToDownloads(file)
            if (cancelled) {
                saved.delete()
                emit(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
                return
            }
            emit(
                state.copy(
                    phase = Phase.DONE,
                    message = "تم التنزيل بنجاح ✅",
                    savedTo = saved.location,
                    savedUri = saved.uri,
                ),
            )
        } catch (e: SaveCancelledException) {
            emit(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
        } catch (e: YoutubeDL.CanceledException) {
            emit(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
        } catch (e: Exception) {
            android.util.Log.e("VideoHunter", "download failed", e)
            if (cancelled) {
                emit(state.copy(phase = Phase.CANCELLED, message = "أُلغي التنزيل."))
            } else {
                emit(state.copy(phase = Phase.FAILED, message = friendlyError(e)))
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    /**
     * Publishes [file] to Downloads/صائد الفيديو via MediaStore (Android 10+, no storage
     * permission needed). Falls back to the app-specific external Downloads folder.
     * Returns a human-readable Arabic location.
     */
    private fun saveToDownloads(file: File): SavedDownload {
        val mime = mimeForExtension(file.extension)
        runCatching {
            val resolver = context!!.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(
                    MediaStore.Downloads.RELATIVE_PATH,
                    LIBRARY_RELATIVE_PATH,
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
                // update==0 leaves the row pending and invisible; that
                // must fail into the delete/fallback path below instead
                // of announcing a successful save.
                publishPendingRow(
                    clearPending = { resolver.update(uri, values, null, null) },
                    deleteRow = { resolver.delete(uri, null, null) },
                )
            } catch (e: Exception) {
                // Includes cancel mid-copy: the pending row must not survive.
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            // Read DISPLAY_NAME back from the published row: on a name
            // clash MediaProvider renamed it (name (1).mp4), and the
            // success message must name the new file, not the older one.
            val location = savedLocationMessage(file.name) {
                resolver.query(
                    uri,
                    arrayOf(MediaStore.Downloads.DISPLAY_NAME),
                    null, null, null,
                )?.use { c ->
                    if (c.moveToFirst()) {
                        c.getString(
                            c.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME),
                        )
                    } else null
                }
            }
            return SavedDownload(location, uri.toString()) {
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
        // Temp file + atomic move to a free name: a same-name previous
        // download is never overwritten — the new copy lands as
        // «name (1).ext» like MediaStore, and cancel/failure deletes
        // only the temp file.
        val dest = saveFallbackCopy(file, dir) { cancelled }
        return SavedDownload("حُفظ في مجلد التطبيق: ${dest.absolutePath}", Uri.fromFile(dest).toString()) { dest.delete() }
    }

    companion object {
        /**
         * Id of the operation currently running in this process, null when
         * idle. Process-wide, not per controller: leaving the app clears
         * the ViewModel and cancels, but the worker thread needs a moment
         * to die, and reopening at once creates a fresh controller whose
         * own guard would happily start a parallel download (and a
         * duplicate save) over the dying one. [start] claims this with
         * compareAndSet before doing anything else, so any second start
         * while an operation runs is rejected outright instead of
         * replacing the process id and resetting [cancelled] under the
         * first operation, which used to leave it running and saving
         * after cancel killed only the second process.
         */
        private val activeProcessId = AtomicReference<String?>(null)

        /**
         * Deletes every child of [downloadsDir] except the running
         * operation's work dir. Children are listed before the active
         * id is read: a download starting mid-sweep either has its
         * dir listed and its id then read as active (kept), or creates
         * its dir after the listing (never listed, never touched).
         */
        internal fun sweepOrphanWorkDirs(downloadsDir: File) {
            sweepOrphanDownloadDirs(downloadsDir) { activeProcessId.get() }
        }
    }
}

/** See [DownloadController.sweepOrphanWorkDirs]; [activeId] is read after listing. */
internal fun sweepOrphanDownloadDirs(downloadsDir: File, activeId: () -> String?) {
    val children = downloadsDir.listFiles() ?: return
    val keep = activeId()
    for (child in children) {
        if (child.name != keep) child.deleteRecursively()
    }
}

/**
 * Arabic classification of a download failure. Age restriction must match a
 * whole age phrase only: the bare substring "age" also occurs inside
 * "webpage", "message" and "storage", which used to mislabel ordinary
 * extraction errors as age-restricted.
 */
internal fun friendlyError(e: Exception): String {
    val raw = (e.message ?: "").lowercase()
    // Classification wording counts only as error text, never inside a
    // URL: a network failure on https://example.com/private/clip.mp4,
    // /unavailable/clip.mp4 or /age-restricted/... is a connection error,
    // not private, unavailable or age-restricted content. Every branch
    // below therefore searches noUrls, not the raw message.
    val noUrls = raw.replace(Regex("""https?://\S+"""), " ")
    return when {
        "unsupported url" in noUrls ->
            "هذه المنصة أو هذا الرابط غير مدعوم بعد. جرّب رابطًا مباشرًا للفيديو."
        // Before the sign-in branch: yt-dlp's age wording is
        // "Sign in to confirm your age", which is an age restriction.
        "confirm your age" in noUrls || "age-restricted" in noUrls || "age restricted" in noUrls ||
            "age gate" in noUrls || "age-gate" in noUrls ->
            "هذا المحتوى مقيد بالعمر ويتطلب حسابًا مسجلًا."
        "private" in noUrls || "login" in noUrls || "sign in" in noUrls || "cookies" in noUrls ->
            "هذا المحتوى خاص أو يتطلب تسجيل دخول، ولا يمكن تنزيله حاليًا."
        // Before the unavailable branch: yt-dlp's "Requested format is not
        // available" means the chosen quality has no matching format, not
        // that the video itself is gone.
        "requested format" in noUrls ->
            "الجودة المختارة غير متاحة لهذا الفيديو. جرّب جودة أخرى أو «أفضل جودة تلقائيًا»."
        // 404 counts only as an HTTP status ("HTTP Error 404"), never as
        // part of a video id or URL: an id like x404abc1234 or a /v/4040
        // path in a network error must stay a connection error.
        "unavailable" in noUrls || "not available" in noUrls || "removed" in noUrls ||
            Regex("""http error 404(?![0-9a-z])""").containsMatchIn(noUrls) ->
            "الفيديو غير متاح: قد يكون محذوفًا أو مقيدًا في بلدك."
        // Before the network branch: yt-dlp prefixes these with the generic
        // "Unable to download", but HTTP 403/429 mean the connection worked
        // and the platform refused or rate-limited the request. Like 404,
        // the codes count only as an HTTP status, never inside an id/URL.
        Regex("""http error (403|429)(?![0-9a-z])""").containsMatchIn(noUrls) ||
            "too many requests" in noUrls ->
            "رفضت المنصة الطلب أو حدّت عدد الطلبات مؤقتًا. انتظر قليلًا ثم حاول مجددًا لاحقًا."
        // Before the network branch: yt-dlp wraps a full disk in
        // "Unable to download … [Errno 28] No space left on device",
        // and the save path throws the same IOException wording. The
        // user must be told to free space, not to check the connection.
        // Errno 28 counts only as an errno, never a bare 28 in an id.
        "no space left" in noUrls || "enospc" in noUrls ||
            Regex("""errno[^0-9a-z]{0,3}28(?![0-9])""").containsMatchIn(noUrls) ->
            "التخزين ممتلئ، حرّر مساحة ثم حاول مجددًا."
        "unable to download" in noUrls || "network" in noUrls || "timed out" in noUrls ||
            "connection" in noUrls || "name resolution" in noUrls ->
            "تعذّر الاتصال بالمنصة. تحقق من الإنترنت وحاول مجددًا."
        else -> {
            val detail = e.message?.lineSequence()?.lastOrNull { it.isNotBlank() }?.takeSafe(180)
            "فشل التنزيل." + (detail?.let { "\nتفاصيل: $it" } ?: "")
        }
    }
}
