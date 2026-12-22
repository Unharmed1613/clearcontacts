package eu.clearcontacts.app.ui.list

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import eu.clearcontacts.app.ui.theme.clearColors

/** Smallest area that reacts to the finger; the letters stand in its outer [LETTER_WIDTH]. */
private val TOUCH_SIZE = 48.dp
internal val LETTER_WIDTH = 28.dp
private val LETTER_HEIGHT = 20.dp
private val MIN_LETTER_HEIGHT = 15.dp

/**
 * Letters at the edge of the list; touching or dragging jumps to one. Hidden from TalkBack, which
 * steps through the headings of the list instead.
 */
@Composable
fun LetterBar(jumps: List<Jump>, onJump: (Jump) -> Unit, modifier: Modifier = Modifier) {
    val c = clearColors
    val currentJumps by rememberUpdatedState(jumps)
    val currentOnJump by rememberUpdatedState(onJump)
    BoxWithConstraints(
        modifier.width(TOUCH_SIZE).fillMaxHeight().clearAndSetSemantics { },
        contentAlignment = Alignment.CenterEnd,
    ) {
        val height = minOf(maxHeight, maxOf(TOUCH_SIZE, LETTER_HEIGHT * jumps.size))
        val step = letterStep(height.value, jumps.size, MIN_LETTER_HEIGHT.value)
        val slot = height / jumps.size
        // The letters keep their size: at a large font size they would no longer fit.
        val fontSize = with(LocalDensity.current) { 12.dp.toSp() }
        Box(
            Modifier.fillMaxWidth().height(height).pointerInput(Unit) {
                awaitEachGesture {
                    var last: Jump? = null
                    fun jumpTo(y: Float) {
                        val jump = currentJumps[letterAt(y, size.height.toFloat(), currentJumps.size)]
                        if (jump != last) currentOnJump(jump)
                        last = jump
                    }
                    val down = awaitFirstDown()
                    down.consume()
                    jumpTo(down.position.y)
                    verticalDrag(down.id) { change ->
                        change.consume()
                        jumpTo(change.position.y)
                    }
                }
            },
            contentAlignment = Alignment.TopEnd,
        ) {
            jumps.forEachIndexed { index, jump ->
                if (index % step == 0) {
                    Text(
                        jump.label,
                        color = c.mark,
                        fontSize = fontSize,
                        lineHeight = fontSize,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier.offset(y = slot * index).width(LETTER_WIDTH),
                    )
                }
            }
        }
    }
}
