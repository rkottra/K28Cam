package io.github.rkottra.k28cam.ui

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.rkottra.k28cam.R

/** Rövid nyitókép: egy objektív rajzolódik ki, majd megjelenik a név. Érintésre azonnal továbblép. */
@Composable
fun OpeningScreen(onEnd: () -> Unit) {
    val context = LocalContext.current
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        // Ha a telefonon ki vannak kapcsolva az animációk, nincs mire várni.
        val scale = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        if (scale > 0f) progress.animateTo(1f, tween(DURATION_MS, easing = FastOutSlowInEasing))
        onEnd()
    }
    Column(
        Modifier.fillMaxSize().background(colorResource(R.color.icon_background))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onEnd),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
    ) {
        Canvas(Modifier.size(132.dp)) {
            fun part(from: Float, to: Float) = ((progress.value - from) / (to - from)).coerceIn(0f, 1f)
            val edge = 7.dp.toPx()
            drawArc(
                LENS, -90f, 360f * part(0f, 0.6f), useCenter = false,
                topLeft = Offset(edge / 2, edge / 2), size = Size(size.width - edge, size.height - edge),
                style = Stroke(edge, cap = StrokeCap.Round),
            )
            drawCircle(LENS, size.width * 0.27f * part(0.3f, 0.7f))
            drawCircle(GLINT, size.width * 0.07f * part(0.6f, 0.85f), Offset(size.width * 0.6f, size.height * 0.4f))
        }
        Text(
            stringResource(R.string.app_name),
            Modifier.alpha(((progress.value - 0.5f) * 3f).coerceIn(0f, 1f)),
            color = LENS,
            style = MaterialTheme.typography.headlineMedium,
        )
    }
}

private const val DURATION_MS = 1_100
private val LENS = Color(0xFFF5F7F6)
private val GLINT = Color(0xFFF2BE5C)
