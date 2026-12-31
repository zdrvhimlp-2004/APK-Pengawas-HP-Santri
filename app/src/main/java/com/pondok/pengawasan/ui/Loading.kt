package com.pondok.pengawasan.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val Bone = Color(0xFFE8D48A)

/** Kartu bayangan berkilau, selama data belum ada. Sama dengan "skeleton" di web. */
@Composable
fun SkeletonCards(count: Int = 3) {
    val move = rememberInfiniteTransition(label = "kilau")
    val at by move.animateFloat(-1f, 2f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "kilau")
    Column(Modifier.semantics { contentDescription = "Memuat" }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(count) {
            NeoCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().drawWithContent {
                        drawContent()
                        drawRect(
                            Brush.linearGradient(
                                listOf(Color.Transparent, Color.White.copy(alpha = 0.8f), Color.Transparent),
                                start = Offset(size.width * (at - 0.4f), 0f),
                                end = Offset(size.width * (at + 0.4f), size.height * 0.4f),
                            )
                        )
                    }.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    listOf(0.55f to 18.dp, 0.8f to 12.dp, 0.4f to 12.dp).forEach { (width, height) ->
                        Box(Modifier.fillMaxWidth(width).height(height).background(Bone, RoundedCornerShape(6.dp)))
                    }
                }
            }
        }
    }
}

/** Garis berjalan saat meminta halaman, pencarian, atau filter lain. Tingginya tetap, supaya isi tidak melompat. */
@Composable
fun LoadingBar(active: Boolean) {
    if (!active) {
        Box(Modifier.fillMaxWidth().height(6.dp))
        return
    }
    val move = rememberInfiniteTransition(label = "garis")
    val at by move.animateFloat(-0.4f, 1f, infiniteRepeatable(tween(1000)), label = "garis")
    Box(
        Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Bone)
            .semantics { contentDescription = "Memuat" }
            .drawBehind {
                drawRoundRect(Neo.Ink, Offset(size.width * at, 0f), Size(size.width * 0.4f, size.height), CornerRadius(3.dp.toPx()))
            },
    )
}

/** Tiga titik memantul, untuk tombol dan peta. */
@Composable
fun LoadingDots(modifier: Modifier = Modifier) {
    val move = rememberInfiniteTransition(label = "titik")
    Row(modifier.height(22.dp).padding(top = 7.dp).semantics { contentDescription = "Memuat" },
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(Neo.Yellow, Neo.Pink, Neo.Blue).forEachIndexed { index, color ->
            val lift by move.animateFloat(
                0f, 0f,
                infiniteRepeatable(keyframes { durationMillis = 800; -7f at 240; 0f at 480 }, RepeatMode.Restart, StartOffset(index * 130)),
                label = "titik$index",
            )
            Box(Modifier.graphicsLayer { translationY = lift.dp.toPx() }.size(13.dp).background(color, CircleShape)
                .border(2.dp, Neo.Ink, CircleShape))
        }
    }
}
