package app.moonrake.ui.files

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.moonrake.core.files.FileMeta
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import kotlinx.coroutines.delay

/** The slicer's picture of a file, or a plain icon until it is here and when there is none. */
@Composable
fun Preview(model: FilesModel, file: FileMeta, size: Dp, modifier: Modifier = Modifier, label: String? = null) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    var picture by remember(file, px) { mutableStateOf(model.pictureNow(file, px)) }
    LaunchedEffect(file, px) {
        if (picture != null || file.thumbnails.isEmpty()) return@LaunchedEffect
        delay(80) // Rows that only fly past are not worth a request.
        picture = model.picture(file, px)
    }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        val p = picture
        if (p != null) Image(p, label, Modifier.fillMaxSize()) else Icon(Glyphs.File, null, Modifier.size(24.dp), tint = Ink.Dim)
    }
}
