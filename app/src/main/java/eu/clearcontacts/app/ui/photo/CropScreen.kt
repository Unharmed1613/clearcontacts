package eu.clearcontacts.app.ui.photo

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import eu.clearcontacts.app.R
import eu.clearcontacts.app.ui.BackButton
import eu.clearcontacts.app.ui.ClearTopBar
import eu.clearcontacts.app.ui.theme.clearColors

private val ZoomSaver = listSaver<Zoom, Float>(save = { listOf(it.scale, it.x, it.y) }, restore = { Zoom(it[0], it[1], it[2]) })

/** Lies over what the round photo in the app will not show; other apps may show the whole square. */
private val Shade = Color.Black.copy(alpha = 0.45f)

/** Chooses the square of [image] that becomes the photo; untouched it is the middle. */
@Composable
fun CropScreen(image: Bitmap, enabled: Boolean, onCancel: () -> Unit, onCrop: (Rect4) -> Unit) {
    val c = clearColors
    var zoom by rememberSaveable(stateSaver = ZoomSaver) { mutableStateOf(Zoom()) }
    fun rect(view: Int) = cropRect(image.width, image.height, view, zoom.scale, zoom.x * view, zoom.y * view)
    BackHandler(onBack = onCancel)

    Scaffold(
        containerColor = c.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            ClearTopBar(
                stringResource(R.string.crop_title),
                navigationIcon = { BackButton(onCancel) },
                actions = {
                    // The offsets are shares of the view, so any size gives the same section.
                    TextButton(onClick = { onCrop(rect(view = 1000)) }, enabled = enabled) { Text(stringResource(R.string.crop_apply), color = c.mark) }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.crop_hint), color = c.body, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                val description = stringResource(R.string.crop_image)
                val drawn = remember(image) { image.asImageBitmap() }
                Canvas(
                    Modifier
                        .aspectRatio(1f)
                        .fillMaxSize()
                        .semantics {
                            contentDescription = description
                            role = Role.Image
                        }
                        .pointerInput(image) {
                            detectTransformGestures { center, pan, factor, _ ->
                                val side = size.width.toFloat()
                                zoom = zoom.moved(image.width, image.height, pan.x / side, pan.y / side, factor, center.x / side - 0.5f, center.y / side - 0.5f)
                            }
                        },
                ) {
                    val part = rect(size.width.toInt())
                    drawImage(
                        drawn,
                        srcOffset = IntOffset(part.left, part.top),
                        srcSize = IntSize(part.right - part.left, part.bottom - part.top),
                        dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                        filterQuality = FilterQuality.Medium,
                    )
                    val corners = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(0f, 0f, size.width, size.height))
                        addRoundRect(RoundRect(Rect(0f, 0f, size.width, size.height), CornerRadius(size.width / 2)))
                    }
                    drawPath(corners, Shade)
                }
            }
        }
    }
}
