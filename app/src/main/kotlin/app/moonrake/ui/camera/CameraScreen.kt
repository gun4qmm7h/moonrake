package app.moonrake.ui.camera

import android.graphics.Bitmap
import android.view.OrientationEventListener
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.moonrake.core.camera.Webcam
import app.moonrake.core.camera.Webcams
import app.moonrake.core.reading
import app.moonrake.core.rpc.RpcException
import app.moonrake.core.session.SessionEvent
import app.moonrake.data.CameraTint
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Choice
import app.moonrake.ui.parts.LinkNotice
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.TextTap
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** The cameras that Moonraker lists, or null until it has answered. */
@Composable
fun cameras(ui: Ui): List<Webcam>? {
    val state by ui.state()
    var cams by remember { mutableStateOf<List<Webcam>?>(null) }
    LaunchedEffect(state.online) {
        if (!state.online) return@LaunchedEffect
        suspend fun load() {
            val at = ui.model.session.endpoint ?: return
            cams = try { ui.model.session.faults.reading("read the list of cameras") { Webcams.read(ui.model.session.call("server.webcams.list"), at) } } catch (_: RpcException) { cams ?: emptyList() }
        }
        load()
        ui.model.session.events.collect { if (it is SessionEvent.WebcamsChanged) load() }
    }
    return cams
}

/** Nothing but the picture, without Android's bars. A tap or back closes it, and "Hue" changes its colors. */
@Composable
fun CameraFull(ui: Ui) {
    val state by ui.state()
    val settings by ui.settings()
    val list = cameras(ui).orEmpty()
    var tuning by remember { mutableStateOf(false) }
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        val bars = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { bars?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    Box(Modifier.fillMaxSize().background(Color.Black).clickable(onClickLabel = "Close") { if (tuning) tuning = false else ui.nav.back() }, contentAlignment = Alignment.Center) {
        val cam = list.getOrNull(ui.camera) ?: list.firstOrNull()
        if (!state.online) Column(Modifier.padding(24.dp)) { LinkNotice(ui, state) } else if (cam != null) CameraView(ui, cam, full = true)
        Column(Modifier.align(Alignment.BottomCenter).padding(16.dp).widthIn(max = 420.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (list.size > 1) Choice(list.indices.toList(), ui.camera.coerceIn(list.indices), { ui.camera = it }, { list[it].name })
            if (tuning) {
                fun tint(to: CameraTint?) = ui.model.store.update { it.copy(cameraTint = to) }
                // The empty tap keeps a near miss from closing the panel.
                Column(Modifier.clip(RoundedCornerShape(20.dp)).background(Ink.Surface.copy(alpha = 0.85f)).pointerInput(Unit) { detectTapGestures { } }.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Choice(CameraTint.entries, settings.cameraTint, ::tint, { it?.label.orEmpty() })
                    TextTap("Original colors", { tint(null) }, enabled = settings.cameraTint != null)
                }
            } else TextTap("Hue", { tuning = true }, Modifier.background(Ink.Surface.copy(alpha = 0.7f), RoundedCornerShape(24.dp)))
        }
    }
}

internal fun matrix(t: CameraTint) = ColorMatrix().apply {
    listOf(t.red, t.green, t.blue).forEachIndexed { row, share ->
        for (column in 0..2) this[row, column] = if (t.mono) share / 3 else if (row == column) share else 0f
    }
}

/** How far a wide picture is turned to be upright for someone who holds the phone at [degrees], or null to leave it. */
internal fun sideways(degrees: Int): Float? = when (degrees) {
    in 60..120 -> -90f
    in 240..300 -> 90f
    else -> null
}

/** Follows the phone from one side to the other. The app itself stays upright. */
@Composable
private fun heldSideways(): Float {
    val context = LocalContext.current
    var turn by rememberSaveable { mutableFloatStateOf(90f) }
    DisposableEffect(context) {
        val sensor = object : OrientationEventListener(context) {
            override fun onOrientationChanged(degrees: Int) { sideways(degrees)?.let { turn = it } }
        }
        sensor.enable()
        onDispose { sensor.disable() }
    }
    return turn
}

@Composable
fun CameraView(ui: Ui, cam: Webcam, modifier: Modifier = Modifier, full: Boolean = false) {
    val owner = LocalLifecycleOwner.current
    val feed = remember { CameraFeed(ui.model.graph.client) }
    var attempt by remember(cam) { mutableIntStateOf(0) }
    var picture by remember(cam, attempt) { mutableStateOf<Bitmap?>(null) }
    var problem by remember(cam, attempt) { mutableStateOf<String?>(null) }
    LaunchedEffect(cam, attempt) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                feed.follow(cam) { picture = it }
            } catch (e: NoPicture) {
                picture = null // A frozen picture would pass for a live one.
                problem = e.message
            }
        }
    }
    val now = picture
    val settings by ui.settings()
    val tint = remember(settings.cameraTint) { settings.cameraTint?.let { t -> ColorFilter.colorMatrix(matrix(t)) } }
    val turned = cam.rotation == 90 || cam.rotation == 270
    Box(
        if (full) modifier.fillMaxSize() else modifier.fillMaxWidth().aspectRatio(if (now != null) now.width.toFloat() / now.height else if (turned) 1 / cam.aspect else cam.aspect).clip(RoundedCornerShape(20.dp)).background(Ink.Surface),
        contentAlignment = Alignment.Center,
    ) {
        if (now != null && full) BoxWithConstraints(contentAlignment = Alignment.Center) {
            // A wide picture on an upright phone is laid on its side, or it would be no larger than in the status.
            val turn = maxHeight > maxWidth && now.width > now.height
            val side = heldSideways()
            Image(
                now.asImageBitmap(), "Live picture from ${cam.name}, full screen",
                Modifier.requiredSize(if (turn) maxHeight else maxWidth, if (turn) maxWidth else maxHeight).rotate(if (turn) side else 0f), contentScale = ContentScale.Fit, colorFilter = tint,
            )
        } else if (now != null) {
            Image(now.asImageBitmap(), "Live picture from ${cam.name}", Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth, colorFilter = tint)
        } else {
            Column(Modifier.padding(24.dp).widthIn(max = 280.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Glyphs.Camera, null, Modifier.size(32.dp), tint = Ink.Dim)
                Text(problem ?: "Waiting for the picture", style = Type.Label, textAlign = TextAlign.Center)
                if (problem != null) PillButton("Try again", { attempt++ }, icon = Glyphs.Refresh, height = 48.dp)
            }
        }
    }
}
