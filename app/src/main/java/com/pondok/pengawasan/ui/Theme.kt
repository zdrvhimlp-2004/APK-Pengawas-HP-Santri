package com.pondok.pengawasan.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pondok.pengawasan.R

/** Warna gaya neo-brutalism kartun, sama dengan panel web. */
object Neo {
    val Ink = Color(0xFF141414)
    val Paper = Color(0xFFFFF6E0)
    val Yellow = Color(0xFFFFD93D)
    val Pink = Color(0xFFFF8FB1)
    val Blue = Color(0xFF7CC6FE)
    val Green = Color(0xFF7EE081)
    val Orange = Color(0xFFFFA552)
    val Red = Color(0xFFFF6B6B)
    val White = Color.White // hanya untuk tab dan kolom isian
    val Purple = Color(0xFFC9A7FF)
    val Link = Color(0xFF0B3D91)
    val Cream = Color(0xFFFFEFB0)
}

private val Poppins = FontFamily(
    Font(R.font.poppins_regular, FontWeight.Normal),
    Font(R.font.poppins_semibold, FontWeight.Medium),
    Font(R.font.poppins_semibold, FontWeight.SemiBold),
    Font(R.font.poppins_semibold, FontWeight.Bold),
)
private val Lilita = FontFamily(Font(R.font.lilita_one))

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val base = Typography()
    fun TextStyle.body() = copy(fontFamily = Poppins)
    fun TextStyle.display() = copy(fontFamily = Lilita)
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Neo.Ink,
            onPrimary = Neo.White,
            secondaryContainer = Neo.Yellow,
            onSecondaryContainer = Neo.Ink,
            background = Neo.Paper,
            onBackground = Neo.Ink,
            surface = Neo.Paper,
            onSurface = Neo.Ink,
            surfaceVariant = Neo.White,
            onSurfaceVariant = Neo.Ink,
            outline = Neo.Ink,
            error = Color(0xFFC62828),
        ),
        typography = base.copy(
            headlineMedium = base.headlineMedium.display(),
            titleLarge = base.titleLarge.display(),
            titleMedium = base.titleLarge.display(),
            bodyLarge = base.bodyLarge.body(),
            bodyMedium = base.bodyMedium.body(),
            bodySmall = base.bodySmall.body(),
            labelLarge = base.labelLarge.body().copy(fontWeight = FontWeight.SemiBold),
            labelSmall = base.labelSmall.body(),
        ),
        shapes = Shapes(extraSmall = RoundedCornerShape(12.dp), small = RoundedCornerShape(12.dp)),
        content = content,
    )
}

/** Bayangan keras tanpa blur, ciri khas neo-brutalism. */
private fun Modifier.hardShadow(offset: Dp, radius: Dp, color: Color = Neo.Ink) = drawBehind {
    drawRoundRect(
        color,
        topLeft = Offset(offset.toPx(), offset.toPx()),
        size = size,
        cornerRadius = CornerRadius(radius.toPx()),
    )
}

@Composable
fun NeoButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = Neo.Yellow,
    /** Ukuran kecil, untuk tombol di atas peta. */
    compact: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shift = if (pressed) 4.dp else 0.dp // ditekan: tombol "masuk" ke bayangannya
    val shape = RoundedCornerShape(14.dp)
    Box(modifier.padding(end = 4.dp, bottom = 4.dp).hardShadow(4.dp, 14.dp, if (color == Neo.Ink) Neo.Orange else Neo.Ink), propagateMinConstraints = true) {
        Row(
            Modifier
                .offset(shift, shift)
                .clip(shape)
                .background(if (enabled) color else Color(0xFFD9D4C5))
                .border(3.dp, Neo.Ink, shape)
                .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
                .defaultMinSize(minHeight = if (compact) 40.dp else 48.dp)
                .padding(horizontal = if (compact) 10.dp else 18.dp, vertical = if (compact) 4.dp else 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompositionLocalProvider(LocalContentColor provides if (color == Neo.Ink) Neo.White else Neo.Ink) {
                ProvideTextStyle(MaterialTheme.typography.labelLarge) { content() }
            }
        }
    }
}

@Composable
fun NeoCard(modifier: Modifier = Modifier, color: Color = Neo.Cream, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier
            .padding(end = 5.dp, bottom = 5.dp)
            .hardShadow(5.dp, 18.dp)
            .clip(shape)
            .background(color)
            .border(3.dp, Neo.Ink, shape),
    ) {
        CompositionLocalProvider(LocalContentColor provides Neo.Ink) { content() }
    }
}

/** Simbol SVG (vector drawable), dipakai menggantikan karakter seperti + atau tanda centang. */
@Composable
fun Symbol(id: Int, modifier: Modifier = Modifier.padding(end = 6.dp)) {
    Icon(painterResource(id), contentDescription = null, modifier = modifier.size(20.dp), tint = Neo.Ink)
}

/** Link ke luar aplikasi: biru tua, bergaris bawah, dengan simbol rantai. boxed = berlatar, untuk di atas peta. */
@Composable
fun NeoLink(text: String, modifier: Modifier = Modifier, boxed: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    val base = modifier.clip(shape).clickable(role = Role.Button, onClick = onClick)
    Row(
        (if (boxed) base.background(Neo.Cream).border(2.dp, Neo.Ink, shape) else base).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_link), null, Modifier.padding(end = 6.dp).size(18.dp), tint = Neo.Link)
        Text(text, color = Neo.Link, style = MaterialTheme.typography.labelLarge, textDecoration = TextDecoration.Underline)
    }
}

/** Logo: perisai bercentang (tanpa gambar makhluk hidup). */
@Composable
fun Mascot(size: Dp = 96.dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val u = this.size.width / 100f
        fun at(x: Float, y: Float) = Offset(x * u, y * u)
        val shield = Path().apply {
            moveTo(50 * u, 8 * u)
            lineTo(88 * u, 22 * u)
            lineTo(88 * u, 48 * u)
            cubicTo(88 * u, 72 * u, 72 * u, 86 * u, 50 * u, 94 * u)
            cubicTo(28 * u, 86 * u, 12 * u, 72 * u, 12 * u, 48 * u)
            lineTo(12 * u, 22 * u)
            close()
        }
        drawPath(shield, Neo.Yellow)
        drawPath(shield, Neo.Ink, style = Stroke(6 * u, join = StrokeJoin.Round))
        val check = Path().apply {
            moveTo(31 * u, 50 * u)
            lineTo(44 * u, 63 * u)
            lineTo(70 * u, 35 * u)
        }
        drawPath(check, Neo.Ink, style = Stroke(17 * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(check, Neo.Green, style = Stroke(8 * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(Neo.Pink, 4 * u, at(72f, 66f))
    }
}
