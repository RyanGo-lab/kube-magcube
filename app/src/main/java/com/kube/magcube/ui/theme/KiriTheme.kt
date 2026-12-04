package com.kube.magcube.ui.theme

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * 1:1 复刻 kiri_real_2.html 的亮白极简高定配色体系（无深浅主题切换）。
 */
object KiriColors {
    val Canvas = Color(0xFFF9F9F6)
    val Ink = Color(0xFF0C0D10)
    val InkSub = Color(0xFF666870)
    val Crimson = Color(0xFFF22638)
    val White = Color(0xFFFFFFFF)
    val SurfaceHover = Color(0xFFF0F0EA)
    val ChipDoneBg = Color(0xFFEAEAE2)
    val SwitchOffBg = Color(0xFFE5E5DF)
    val TrackBg = Color(0x2E0C0D10)
    val DividerLine = Color(0x260C0D10)
    val BackdropScrim = Color(0x570C0D10)
}

/**
 * 对角双切角多边形（左上 + 右下切角），严格复刻 CSS polygon(c 0, 100% 0, 100% calc(100%-c), calc(100%-c) 100%, 0 100%, 0 c)。
 */
class ChamferShape(private val cut: Dp = 10.dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val c = with(density) { cut.toPx() }.coerceAtMost(minOf(size.width, size.height) * 0.45f)
        val path = Path().apply {
            moveTo(c, 0f)
            lineTo(size.width, 0f)
            lineTo(size.width, size.height - c)
            lineTo(size.width - c, size.height)
            lineTo(0f, size.height)
            lineTo(0f, c)
            close()
        }
        return Outline.Generic(path)
    }
}
