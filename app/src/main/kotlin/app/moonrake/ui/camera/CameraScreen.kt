package app.moonrake.ui.camera

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.moonrake.core.camera.Webcam
import app.moonrake.core.camera.Webcams
import app.moonrake.core.reading
import app.moonrake.core.rpc.RpcException
import app.moonrake.core.session.SessionEvent
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Choice
import app.moonrake.ui.parts.LinkNotice
import app.moonrake.ui.parts.Notice
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Screen
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** Live picture. Only fetched while this screen is showing. */
@Composable
fun CameraScreen(ui: Ui) {
    val state by ui.state()
    var cams by remember { mutableStateOf<List<Webcam>?>(null) }
    var picked by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.online) {
        if (!state.online) return@LaunchedEffect
        suspend fun load() {
            val at = ui.model.session.endpoint ?: return
            cams = try { ui.model.session.faults.reading("read the list of cameras") { Webcams.read(ui.model.session.call("server.webcams.list"), at) } } catch (_: RpcException) { cams ?: emptyList() }
        }
        load()
        ui.model.session.events.collect { if (it is SessionEvent.WebcamsChanged) load() }
    }
    Screen(ui, "Camera", page = true) {
        val list = cams
        when {
            !state.online -> LinkNotice(ui, state)
            list == null -> Notice("Looking for cameras", null, Glyphs.Camera)
            list.isEmpty() -> Notice("No camera", "Moonraker does not list one. Set it up in Mainsail or Fluidd and it shows up here.", Glyphs.Camera)
            else -> {
                val cam = list[picked.coerceIn(list.indices)]
                if (list.size > 1) Choice(list.indices.toList(), picked.coerceIn(list.indices), { picked = it }, { list[it].name }, Modifier.padding(vertical = 8.dp))
                CameraView(ui, cam, Modifier.padding(top = 12.dp))
            }
        }
    }
}

@Composable
fun CameraView(ui: Ui, cam: Webcam, modifier: Modifier = Modifier) {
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
    val turned = cam.rotation == 90 || cam.rotation == 270
    Box(
        modifier.fillMaxWidth().aspectRatio(if (now != null) now.width.toFloat() / now.height else if (turned) 1 / cam.aspect else cam.aspect).clip(RoundedCornerShape(20.dp)).background(Ink.Surface),
        contentAlignment = Alignment.Center,
    ) {
        if (now != null) {
            Image(now.asImageBitmap(), "Live picture from ${cam.name}", Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
        } else {
            Column(Modifier.padding(24.dp).widthIn(max = 280.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Glyphs.Camera, null, Modifier.size(32.dp), tint = Ink.Dim)
                Text(problem ?: "Waiting for the picture", style = Type.Label, textAlign = TextAlign.Center)
                if (problem != null) PillButton("Try again", { attempt++ }, icon = Glyphs.Refresh, height = 48.dp)
            }
        }
    }
}
