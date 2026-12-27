package com.example.windbro.ui

/*
 * Port of captcha.py: Windscribe's slider puzzle. The user drags the piece into the gap.
 * It is never solved automatically. The trail (x/y of each move) is sent with the
 * session request, the same as the Windows app.
 */

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.windbro.api.Captcha
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Same logical width as captcha.py (DISPLAY_WIDTH), so the trail units match what Windscribe expects. */
private const val DISPLAY_WIDTH = 221f

/** dp per logical unit. Only changes how big the board looks, not the numbers sent. */
private const val UNIT_DP = 1.3f

data class CaptchaSolution(val solution: Int, val xs: List<Int>, val ys: List<Int>)

private fun decode(b64: String): Bitmap {
    val bytes = Base64.decode(b64, Base64.DEFAULT)
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        ?: throw IllegalStateException("Could not read the captcha image.")
}

@Composable
fun CaptchaDialog(
    captcha: Captcha,
    onDone: (CaptchaSolution) -> Unit,
    onCancel: () -> Unit,
) {
    val density = LocalDensity.current.density
    val bg = remember(captcha) { decode(captcha.backgroundB64) }
    val pc = remember(captcha) { decode(captcha.sliderB64) }

    // Same geometry as captcha.py
    val scale = DISPLAY_WIDTH / bg.width
    val w = DISPLAY_WIDTH
    val h = (bg.height * scale).roundToInt().toFloat()
    val pw = (pc.width * scale).roundToInt().toFloat()
    val ph = (pc.height * scale).roundToInt().toFloat()
    val pieceTop = (captcha.top * scale).roundToInt().toFloat()
    val ty = h + 10f // track row

    var x by remember { mutableFloatStateOf(0f) }
    var grab by remember { mutableStateOf<Float?>(null) }
    val xs = remember { mutableListOf<Int>() }
    val ys = remember { mutableListOf<Int>() }

    fun toUnits(p: Offset): Pair<Float, Float> =
        Pair(p.x / density / UNIT_DP, p.y / density / UNIT_DP)

    fun px(units: Float): Int = (units * UNIT_DP * density).roundToInt()
    fun u(units: Float): Dp = (units * UNIT_DP).dp

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Slide the piece into place") },
        text = {
            Box(
                Modifier
                    .size(u(w), u(h + 44f))
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { start ->
                                val (sx, sy) = toUnits(start)
                                val onKnob = sy >= ty - 3f && sx >= x - 8f && sx <= x + 40f
                                val onPiece = sy >= pieceTop && sy <= pieceTop + ph &&
                                    sx >= x && sx <= x + pw
                                grab = if (onKnob || onPiece) sx - x else null
                                xs.clear()
                                ys.clear()
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val g = grab
                                if (g != null) {
                                    val (mx, my) = toUnits(change.position)
                                    x = min(max(mx - g, 0f), w - pw)
                                    xs.add(x.roundToInt())
                                    ys.add(my.roundToInt())
                                    if (xs.size > 50) xs.removeAt(0)
                                    if (ys.size > 50) ys.removeAt(0)
                                }
                            },
                            onDragEnd = {
                                if (grab != null) {
                                    grab = null
                                    onDone(
                                        CaptchaSolution(
                                            solution = (x / scale).roundToInt(),
                                            xs = xs.toList(),
                                            ys = ys.toList(),
                                        )
                                    )
                                }
                            },
                            onDragCancel = { grab = null },
                        )
                    }
            ) {
                Image(
                    bitmap = bg.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.size(u(w), u(h)),
                )
                Box(
                    Modifier
                        .offset { IntOffset(0, px(ty)) }
                        .size(u(w), u(26f))
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                )
                Image(
                    bitmap = pc.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier
                        .offset { IntOffset(px(x), px(pieceTop)) }
                        .size(u(pw), u(ph)),
                )
                Box(
                    Modifier
                        .offset { IntOffset(px(x), px(ty - 3f)) }
                        .size(u(32f))
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onCancel) { Text("Cancel") }
        },
    )
}
