package dev.stillday.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.stillday.app.R
import dev.stillday.domain.DayBlockKind

private val art = mapOf(
    DayBlockKind.CLASS to R.drawable.scene_class, DayBlockKind.LAB to R.drawable.scene_lab,
    DayBlockKind.ASSESSMENT to R.drawable.scene_assessment, DayBlockKind.MEAL to R.drawable.scene_meal,
    DayBlockKind.PRAYER to R.drawable.scene_prayer, DayBlockKind.SLEEP to R.drawable.scene_sleep,
    DayBlockKind.REST to R.drawable.scene_rest, DayBlockKind.PREPARATION to R.drawable.scene_preparation,
    DayBlockKind.STUDY to R.drawable.scene_study, DayBlockKind.PROJECT to R.drawable.scene_project,
    DayBlockKind.ROUTINE to R.drawable.scene_routine, DayBlockKind.TRAVEL to R.drawable.scene_travel)

/** Alpha cutout of the lid in the original 362px-square meal illustration. */
private fun Modifier.mealLayer(lid: Boolean) = drawWithContent {
    val x = size.width / 362f
    val y = size.height / 362f
    val path = Path().apply {
        moveTo(38*x, 167*y); cubicTo(36*x, 112*y, 61*x, 86*y, 83*x, 74*y)
        lineTo(83*x, 46*y); lineTo(126*x, 41*y); lineTo(131*x, 56*y)
        cubicTo(171*x, 46*y, 207*x, 64*y, 228*x, 99*y)
        cubicTo(207*x, 132*y, 81*x, 172*y, 38*x, 169*y); close()
    }
    clipPath(path, if (lid) ClipOp.Intersect else ClipOp.Difference) { this@drawWithContent.drawContent() }
}

@Composable internal fun SceneArt(kind: DayBlockKind, modifier: Modifier = Modifier, animate: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    val accent = activityPalette(kind.category(), colors).accent
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp)), contentAlignment = Alignment.Center) {
        Box(Modifier.matchParentSize().drawWithCache {
            val w = size.width
            val h = size.height
            val base = if (dark) Color(0xff212722) else Color(0xffeeeae2)
            val wall = Brush.linearGradient(listOf(lerp(base, accent, .10f), base,
                lerp(base, if (dark) Color.Black else Color.White, .42f)), Offset.Zero, Offset(w,h))
            val radius = h * .61f
            val sun = Offset(w * .53f, h * .50f)
            val ink = colors.onSurface.copy(alpha=.19f)
            val shadow = Brush.radialGradient(listOf(Color.Black.copy(alpha=.25f),Color.Transparent),
                Offset(w*.5f,h*.84f),h*.52f)
            onDrawBehind {
                drawRect(wall)
                drawCircle(accent.copy(alpha = if (dark) .26f else .22f), radius, sun)
                drawCircle(accent.copy(alpha = .28f), radius + 6.dp.toPx(), sun, style = Stroke(.6.dp.toPx()))
                drawLine(ink, Offset(0f,h*.80f), Offset(w,h*.80f), .6.dp.toPx())
                // Contact shadow anchors each miniature to the same stage.
                drawOval(shadow, Offset(w*.5f-h*.56f,h*.77f), androidx.compose.ui.geometry.Size(h*1.12f,h*.17f))
                for (edge in listOf(.055f,.945f)) {
                    val x = w*edge
                    for (line in 0..4) {
                        val y = h*.42f + line*4.dp.toPx()
                        drawLine(ink, Offset(x,y), Offset(x+(if (line==2) 9 else 4).dp.toPx(),y), 1.dp.toPx())
                    }
                }
            }
        })
        AnimatedContent(kind, transitionSpec = {
            if (!animate) EnterTransition.None togetherWith ExitTransition.None
            else (fadeIn(tween(180)) + slideInHorizontally(tween(310)) { it / 4 } +
                scaleIn(tween(310), initialScale=.91f)) togetherWith
                (fadeOut(tween(120)) + slideOutHorizontally(tween(160)) { -it / 5 })
        }, label = "Activity scenery") { scene ->
            Box(Modifier.fillMaxHeight().aspectRatio(1f), contentAlignment = Alignment.Center) {
                val painter = painterResource(art.getValue(scene))
                if (scene == DayBlockKind.MEAL && animate) {
                    val lift = remember { Animatable(0f) }
                    LaunchedEffect(Unit) { lift.animateTo(1f, tween(420, easing = FastOutSlowInEasing)) }
                    Image(painter, null, Modifier.fillMaxSize().mealLayer(false))
                    Image(painter, null, Modifier.fillMaxSize().graphicsLayer {
                        translationY = size.height * .13f * (1f - lift.value)
                    }.mealLayer(true))
                } else {
                    Image(painter, null, Modifier.fillMaxSize())
                    if (scene == DayBlockKind.STUDY && animate) NotebookPage()
                }
            }
        }
    }
}

@Composable private fun BoxScope.NotebookPage() {
    val turn = remember { Animatable(0f) }
    LaunchedEffect(Unit) { turn.animateTo(1f, tween(430, easing = FastOutSlowInEasing)) }
    Canvas(Modifier.matchParentSize()) {
        val progress = turn.value
        if (progress >= 1f) return@Canvas
        val w = size.width
        val h = size.height
        val angle = Math.PI * progress
        val spread = kotlin.math.cos(angle).toFloat() * .35f
        val lift = kotlin.math.sin(angle).toFloat() * .19f
        val leaf = Path().apply {
            moveTo(.48f*w, .29f*h)
            lineTo((.48f+spread)*w, (.32f-lift)*h)
            lineTo((.39f+spread)*w, (.79f-lift)*h)
            lineTo(.39f*w, .76f*h)
            close()
        }
        drawPath(leaf, Color(0xfff3e5ca).copy(alpha = ((1f-progress)*5f).coerceAtMost(1f)))
    }
}
