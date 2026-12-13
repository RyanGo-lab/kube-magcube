package com.kube.magcube.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kube.magcube.core.model.Mat4
import com.kube.magcube.core.model.Move
import com.kube.magcube.render.ArrowProjectionSnapshot
import com.kube.magcube.ui.theme.ChamferShape
import com.kube.magcube.ui.theme.KiriColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 标志性倾斜 -6° 切角实体键（1:1 复刻 kiri_real_2.html 的 .kiri-key）。
 * 内部元素水平垂直严格居中并回正角度，触控热区 ≥ 44×44dp。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun KiriChamferKey(
    modifier: Modifier = Modifier,
    dark: Boolean = false,
    showCrimsonTriangle: Boolean = false,
    enabled: Boolean = true,
    height: Dp = 50.dp,
    contentDesc: String? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    // 禁用态直接复用按压态的沉底位置：本体向右下位移 3dp 贴住底面，不再浮在上面
    val sunk = pressed || !enabled
    val shiftDp = if (sunk) 3.dp else 0.dp
    val shadowDp = if (pressed) 1.dp else 4.dp
    // 禁用态改用直接指定的实色灰，避免外层整体低 alpha 造成边框发虚与底层阴影串色
    val bgColor = when {
        !enabled -> if (dark) Color(0xFF8F8D87) else Color(0xFFEDECE7)
        dark -> KiriColors.Ink
        else -> KiriColors.White
    }
    val borderColor = when {
        !enabled -> if (dark) Color(0xFF6F6D68) else Color(0xFFB5B3AC)
        else -> KiriColors.Ink
    }

    val pressModifier = if (onLongClick != null) {
        Modifier.combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = Role.Button,
            onClick = onClick,
            onLongClick = onLongClick
        )
    } else {
        Modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = Role.Button,
            onClick = onClick
        )
    }

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
            .height(height)
            .semantics { if (contentDesc != null) contentDescription = contentDesc }
            .then(pressModifier)
            .drawBehind {
                val skewX = -0.1051f // tan(-6 deg)
                val c = 10.dp.toPx().coerceAtMost(min(size.width, size.height) * 0.42f)
                val off = shiftDp.toPx()
                val sh = shadowDp.toPx()
                val bw = 2.dp.toPx()
                val cy = size.height * 0.5f

                // 纯 2D 顶点斜切辅助函数，零矩阵兼容风险，100% 精准绘制 -6° 切角多边形
                fun sx(x: Float, y: Float): Float = x + (y - cy) * skewX

                fun skewedChamferPath(
                    left: Float,
                    top: Float,
                    right: Float,
                    bottom: Float,
                    cut: Float,
                    dx: Float,
                    dy: Float
                ): Path = Path().apply {
                    moveTo(sx(left + cut, top) + dx, top + dy)
                    lineTo(sx(right, top) + dx, top + dy)
                    lineTo(sx(right, bottom - cut) + dx, bottom - cut + dy)
                    lineTo(sx(right - cut, bottom) + dx, bottom + dy)
                    lineTo(sx(left, bottom) + dx, bottom + dy)
                    lineTo(sx(left, top + cut) + dx, top + cut + dy)
                    close()
                }

                // 1) 偏移 (4dp, 4dp) 墨黑硬投影（按压态缩至 1dp）；禁用态完全不绘制，彻底消除外露立体阴影
                if (enabled) {
                    drawPath(
                        skewedChamferPath(0f, 0f, size.width, size.height, c, off + sh, off + sh),
                        KiriColors.Ink
                    )
                }

                // 2) 切角外框（禁用态为实色灰框）
                drawPath(
                    skewedChamferPath(0f, 0f, size.width, size.height, c, off, off),
                    borderColor
                )

                // 3) 内缩 2dp 白色或墨黑内底
                drawPath(
                    skewedChamferPath(
                        bw, bw,
                        (size.width - bw).coerceAtLeast(bw + 1f),
                        (size.height - bw).coerceAtLeast(bw + 1f),
                        (c - 1.2f).coerceAtLeast(2f),
                        off, off
                    ),
                    bgColor
                )

                // 4) 暗色主按钮右上角绯红直角小三角（禁用态不绘制）
                if (showCrimsonTriangle && enabled) {
                    val triSize = 9.dp.toPx()
                    val rEdge = size.width - 5.dp.toPx()
                    val tEdge = 5.dp.toPx()
                    val tri = Path().apply {
                        moveTo(sx(rEdge - triSize, tEdge) + off, tEdge + off)
                        lineTo(sx(rEdge, tEdge) + off, tEdge + off)
                        lineTo(sx(rEdge, tEdge + triSize) + off, tEdge + triSize + off)
                        close()
                    }
                    drawPath(tri, KiriColors.Crimson)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .offset(x = shiftDp, y = shiftDp)
                // 仅对文字/图标降灰，边框与底色保持实色，边缘干净不发虚
                .alpha(if (enabled) 1f else if (dark) 0.85f else 0.45f)
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            content()
        }
    }
}

/**
 * 顶栏 44×44dp 切角方形图标按钮（1:1 复刻 .icon-chamfer）。
 */
@Composable
fun KiriIconChamferButton(
    contentDesc: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val shape = remember { ChamferShape(7.dp) }
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(shape)
            .background(KiriColors.Ink)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = contentDesc }
            .padding(2.dp)
            .clip(remember { ChamferShape(5.5.dp) })
            .background(KiriColors.White),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/**
 * 左上角 KIRI 潮玩等轴立方体形态切换图标（顶面绯红 + 锋利墨黑轮廓）。
 */
@Composable
fun KiriCubeGlyph(modifier: Modifier = Modifier.size(20.dp)) {
    Canvas(modifier = modifier) {
        val sx = size.width / 20f
        val sy = size.height / 20f
        val topFace = Path().apply {
            moveTo(10f * sx, 2f * sy)
            lineTo(17.5f * sx, 6.2f * sy)
            lineTo(10f * sx, 10.4f * sy)
            lineTo(2.5f * sx, 6.2f * sy)
            close()
        }
        drawPath(topFace, KiriColors.Crimson)

        // 顶面白色细十字线
        drawLine(Color.White.copy(alpha = 0.72f), Offset(6.25f * sx, 4.1f * sy), Offset(13.75f * sx, 8.3f * sy), strokeWidth = 1f * sx)
        drawLine(Color.White.copy(alpha = 0.72f), Offset(13.75f * sx, 4.1f * sy), Offset(6.25f * sx, 8.3f * sy), strokeWidth = 1f * sx)

        val outline = Path().apply {
            moveTo(10f * sx, 2f * sy)
            lineTo(17.5f * sx, 6.2f * sy)
            lineTo(17.5f * sx, 13.8f * sy)
            lineTo(10f * sx, 18f * sy)
            lineTo(2.5f * sx, 13.8f * sy)
            lineTo(2.5f * sx, 6.2f * sy)
            close()
        }
        drawPath(outline, KiriColors.Ink, style = Stroke(width = 1.8f * sx, join = StrokeJoin.Miter))
        drawLine(KiriColors.Ink, Offset(2.5f * sx, 6.2f * sy), Offset(10f * sx, 10.4f * sy), strokeWidth = 1.6f * sx)
        drawLine(KiriColors.Ink, Offset(17.5f * sx, 6.2f * sy), Offset(10f * sx, 10.4f * sy), strokeWidth = 1.6f * sx)
        drawLine(KiriColors.Ink, Offset(10f * sx, 10.4f * sy), Offset(10f * sx, 18f * sy), strokeWidth = 1.6f * sx)
    }
}

/**
 * 右上角调音滑轨设置图标。
 */
@Composable
fun KiriSettingsGlyph(modifier: Modifier = Modifier.size(19.dp)) {
    Canvas(modifier = modifier) {
        val sx = size.width / 24f
        val sy = size.height / 24f
        val sw = 2.4f * sx
        drawLine(KiriColors.Ink, Offset(4f * sx, 7f * sy), Offset(20f * sx, 7f * sy), strokeWidth = sw, cap = StrokeCap.Square)
        drawRect(KiriColors.Canvas, Offset(7f * sx, 5f * sy), Size(4f * sx, 4f * sy))
        drawRect(KiriColors.Ink, Offset(7f * sx, 5f * sy), Size(4f * sx, 4f * sy), style = Stroke(width = sw))

        drawLine(KiriColors.Ink, Offset(4f * sx, 17f * sy), Offset(20f * sx, 17f * sy), strokeWidth = sw, cap = StrokeCap.Square)
        drawRect(KiriColors.Canvas, Offset(13f * sx, 15f * sy), Size(4f * sx, 4f * sy))
        drawRect(KiriColors.Ink, Offset(13f * sx, 15f * sy), Size(4f * sx, 4f * sy), style = Stroke(width = sw))
    }
}

@Composable
fun CloseGlyph(modifier: Modifier = Modifier.size(17.dp), color: Color = KiriColors.Ink) {
    Canvas(modifier = modifier) {
        val sw = size.width * 0.12f
        val p = size.width * 0.22f
        drawLine(color, Offset(size.width - p, p), Offset(p, size.height - p), strokeWidth = sw, cap = StrokeCap.Square)
        drawLine(color, Offset(p, p), Offset(size.width - p, size.height - p), strokeWidth = sw, cap = StrokeCap.Square)
    }
}

@Composable
fun ChevronGlyph(left: Boolean, modifier: Modifier = Modifier.size(18.dp), color: Color = KiriColors.Ink) {
    Canvas(modifier = modifier) {
        val sw = size.width * 0.13f
        val path = Path().apply {
            if (left) {
                moveTo(size.width * 0.64f, size.height * 0.24f)
                lineTo(size.width * 0.36f, size.height * 0.50f)
                lineTo(size.width * 0.64f, size.height * 0.76f)
            } else {
                moveTo(size.width * 0.36f, size.height * 0.24f)
                lineTo(size.width * 0.64f, size.height * 0.50f)
                lineTo(size.width * 0.36f, size.height * 0.76f)
            }
        }
        drawPath(path, color, style = Stroke(width = sw, cap = StrokeCap.Square, join = StrokeJoin.Miter))
    }
}

@Composable
fun PlayPauseGlyph(playing: Boolean, modifier: Modifier = Modifier.size(14.dp), color: Color = KiriColors.White) {
    Canvas(modifier = modifier) {
        if (playing) {
            drawRect(color, Offset(size.width * 0.22f, size.height * 0.16f), Size(size.width * 0.20f, size.height * 0.68f))
            drawRect(color, Offset(size.width * 0.58f, size.height * 0.16f), Size(size.width * 0.20f, size.height * 0.68f))
        } else {
            val p = Path().apply {
                moveTo(size.width * 0.22f, size.height * 0.15f)
                lineTo(size.width * 0.84f, size.height * 0.50f)
                lineTo(size.width * 0.22f, size.height * 0.85f)
                close()
            }
            drawPath(p, color)
        }
    }
}

/**
 * 杂志动态大字标牌（1:1 复刻 .mag-plaque + magSlash 弹入动画）。
 */
@Composable
fun MagMovePlaque(
    move: Move?,
    stepIndex: Int,
    totalSteps: Int,
    popNonce: Int,
    modifier: Modifier = Modifier
) {
    val popAnim = remember { Animatable(1f) }
    LaunchedEffect(popNonce) {
        popAnim.snapTo(0f)
        popAnim.animateTo(1f, animationSpec = tween(durationMillis = 230, easing = FastOutSlowInEasing))
    }
    val t = popAnim.value
    val tx = (-26f) * (1f - t)
    val scale = 0.92f + 0.08f * t

    Column(
        modifier = modifier
            .graphicsLayer {
                translationX = tx
                scaleX = scale
                scaleY = scale
                alpha = 0.25f + 0.75f * t
            },
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val moveText = move?.format() ?: "OK"
            Box {
                // 绯红偏移投影
                Text(
                    text = moveText,
                    fontSize = 60.sp,
                    lineHeight = 54.sp,
                    fontWeight = FontWeight.Black,
                    fontStyle = FontStyle.Italic,
                    letterSpacing = (-2.5).sp,
                    color = KiriColors.Crimson.copy(alpha = 0.24f),
                    modifier = Modifier.offset(x = 3.dp, y = 3.dp)
                )
                Text(
                    text = moveText,
                    fontSize = 60.sp,
                    lineHeight = 54.sp,
                    fontWeight = FontWeight.Black,
                    fontStyle = FontStyle.Italic,
                    letterSpacing = (-2.5).sp,
                    color = KiriColors.Ink
                )
            }
            if (move != null) {
                MagDirectionArc(turns = move.turns, modifier = Modifier.padding(bottom = 4.dp).size(42.dp))
            }
        }
        Box(modifier = Modifier.width(52.dp).height(3.dp).background(KiriColors.Crimson))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .background(KiriColors.Ink)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "%02d / %02d".format(stepIndex.coerceAtLeast(0), totalSteps.coerceAtLeast(0)),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = KiriColors.White
                )
            }
            Text(
                text = move?.zhLabel() ?: "已全部还原",
                fontSize = 12.sp,
                fontWeight = FontWeight.ExtraBold,
                color = KiriColors.InkSub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MagDirectionArc(turns: Int, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val isCcw = turns == 3
        val is180 = turns == 2
        val w = size.width
        val h = size.height
        withTransform({
            if (isCcw) scale(-1f, 1f, pivot = Offset(w * 0.5f, h * 0.5f))
        }) {
            val rect = Rect(w * 0.18f, h * 0.18f, w * 0.82f, h * 0.82f)
            val startDeg = 155f
            val sweepDeg = if (is180) 215f else 118f
            drawArc(
                color = KiriColors.Ink,
                startAngle = startDeg,
                sweepAngle = sweepDeg,
                useCenter = false,
                topLeft = rect.topLeft,
                size = rect.size,
                style = Stroke(
                    width = 2.3.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()), 0f)
                )
            )
            // 绯红箭尖
            val endRad = ((startDeg + sweepDeg) * PI / 180.0)
            val cx = rect.center.x + (rect.width * 0.5f) * cos(endRad).toFloat()
            val cy = rect.center.y + (rect.height * 0.5f) * sin(endRad).toFloat()
            val tangent = endRad + PI * 0.5
            val hl = 7.5.dp.toPx()
            val tip = Offset(cx + cos(tangent).toFloat() * 3.dp.toPx(), cy + sin(tangent).toFloat() * 3.dp.toPx())
            val p1 = Offset(cx - hl * cos(tangent - 0.55).toFloat(), cy - hl * sin(tangent - 0.55).toFloat())
            val p2 = Offset(cx - hl * cos(tangent + 0.55).toFloat(), cy - hl * sin(tangent + 0.55).toFloat())
            val tri = Path().apply {
                moveTo(tip.x, tip.y); lineTo(p1.x, p1.y); lineTo(p2.x, p2.y); close()
            }
            drawPath(tri, KiriColors.Crimson)
        }
    }
}

/**
 * 杂志风纯黑锋利轨道 + 45° 旋转绯红菱形切角滑块。
 */
@Composable
fun DiamondScrubTrack(
    currentStep: Int,
    totalSteps: Int,
    onJumpStep: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    var trackWidthPx by remember { mutableFloatStateOf(1f) }
    val fraction = if (totalSteps <= 0) 1f else (currentStep.toFloat() / totalSteps).coerceIn(0f, 1f)

    fun handleX(x: Float) {
        if (totalSteps <= 0) return
        val ratio = (x / trackWidthPx).coerceIn(0f, 1f)
        onJumpStep((ratio * totalSteps).roundToInt())
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp)
            .onSizeChanged { trackWidthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(totalSteps) {
                detectTapGestures { offset -> handleX(offset.x) }
            }
            .pointerInput(totalSteps) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    handleX(change.position.x)
                }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val midY = size.height * 0.5f
            val h = 3.dp.toPx()
            // 底轨
            drawRect(KiriColors.TrackBg, Offset(0f, midY - h * 0.5f), Size(size.width, h))
            // 墨黑实轨
            val fillW = size.width * fraction
            drawRect(KiriColors.Ink, Offset(0f, midY - h * 0.5f), Size(fillW, h))
            // 绯红菱形滑块 (45° 旋转)
            val dHalf = 8.dp.toPx()
            val cx = fillW.coerceIn(dHalf, (size.width - dHalf).coerceAtLeast(dHalf))
            val diamond = Path().apply {
                moveTo(cx, midY - dHalf)
                lineTo(cx + dHalf, midY)
                lineTo(cx, midY + dHalf)
                lineTo(cx - dHalf, midY)
                close()
            }
            drawPath(diamond, KiriColors.Crimson)
            drawPath(diamond, KiriColors.Ink, style = Stroke(width = 2.dp.toPx(), join = StrokeJoin.Miter))
        }
    }
}

/**
 * Compose Canvas 3D 空间投影弧形引导箭头层（1:1 复刻 kiri_real_2.html 第 1589-1631 行）。
 * 动画期间自动隐藏，仅在静止引导时呈现精准空间弧线箭头（白描边 + 墨黑主线 + 绯红实心黑边箭尖）。
 */
@Composable
fun GuideArrow3DOverlay(
    snapshot: ArrowProjectionSnapshot?,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.fillMaxSize()) {
        val snap = snapshot ?: return@Canvas
        val mv = snap.activeMove ?: return@Canvas
        if (snap.isAnimating) return@Canvas
        if (size.width < 10f || size.height < 10f) return@Canvas

        val u = mv.face.axisFloat
        val ref = if (abs(u[1]) < 0.8f) floatArrayOf(0f, 1f, 0f) else floatArrayOf(1f, 0f, 0f)
        val v1 = floatArrayOf(
            u[1] * ref[2] - u[2] * ref[1],
            u[2] * ref[0] - u[0] * ref[2],
            u[0] * ref[1] - u[1] * ref[0]
        )
        val lv1 = sqrt(v1[0] * v1[0] + v1[1] * v1[1] + v1[2] * v1[2]).coerceAtLeast(1e-5f)
        val baseV = floatArrayOf(v1[0] / lv1, v1[1] / lv1, v1[2] / lv1)

        val rad = 2.22f
        val off = 1.02f
        val moveRad = mv.radAngle()
        val span = sign(moveRad) * min(abs(moveRad) * 0.82f, (PI * 0.76).toFloat())

        // 选取最靠近摄像机的象限方位角，避免弧线被魔方本体遮挡
        var bestA = 0f
        var bestZ = 999f
        for (k in 0 until 4) {
            val a0 = (k * PI * 0.5).toFloat()
            val rv = Mat4.rotVec(baseV, u, a0)
            val p = Mat4.project(
                snap.mvp,
                floatArrayOf(u[0] * off + rv[0] * rad, u[1] * off + rv[1] * rad, u[2] * off + rv[2] * rad),
                size.width,
                size.height
            )
            if (p[2] < bestZ) {
                bestZ = p[2]
                bestA = a0
            }
        }

        val pts = Array(19) { i ->
            val a = bestA - span * 0.5f + span * (i / 18f)
            val rv = Mat4.rotVec(baseV, u, a)
            Mat4.project(
                snap.mvp,
                floatArrayOf(u[0] * off + rv[0] * rad, u[1] * off + rv[1] * rad, u[2] * off + rv[2] * rad),
                size.width,
                size.height
            )
        }

        val arcPath = Path().apply {
            moveTo(pts[0][0], pts[0][1])
            for (i in 1 until pts.size) {
                lineTo(pts[i][0], pts[i][1])
            }
        }

        // 先绘制亮瓷白描边防贴色粘连，再绘制墨黑主弧线
        drawPath(arcPath, KiriColors.Canvas, style = Stroke(width = 8.dp.toPx(), cap = StrokeCap.Butt))
        drawPath(arcPath, KiriColors.Ink, style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Butt))

        val tip = pts[pts.lastIndex]
        val pre = pts[pts.lastIndex - 2]
        val ang = atan2((tip[1] - pre[1]).toDouble(), (tip[0] - pre[0]).toDouble())
        val hl = 15.dp.toPx()
        val ext = 5.dp.toPx()
        val hx = tip[0] + (cos(ang) * ext).toFloat()
        val hy = tip[1] + (sin(ang) * ext).toFloat()
        val h1x = tip[0] - (hl * cos(ang - 0.5)).toFloat()
        val h1y = tip[1] - (hl * sin(ang - 0.5)).toFloat()
        val h2x = tip[0] - (hl * cos(ang + 0.5)).toFloat()
        val h2y = tip[1] - (hl * sin(ang + 0.5)).toFloat()

        val tri = Path().apply {
            moveTo(hx, hy)
            lineTo(h1x, h1y)
            lineTo(h2x, h2y)
            close()
        }
        drawPath(tri, KiriColors.Crimson)
        drawPath(tri, KiriColors.Ink, style = Stroke(width = 1.8.dp.toPx(), join = StrokeJoin.Miter))
    }
}

/**
 * 切角高定底部 Toast 提示条（墨黑底 + 绯红硬投影）。
 */
@Composable
fun KiriToastBanner(
    message: String,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .drawBehind {
                val sh = 4.dp.toPx()
                drawRect(KiriColors.Crimson, Offset(sh, sh), size)
            }
            .background(KiriColors.Ink)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Text(
            text = message,
            color = KiriColors.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
