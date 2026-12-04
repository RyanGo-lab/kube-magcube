package com.kube.magcube.ui.input

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import com.kube.magcube.camera.CellKey
import com.kube.magcube.camera.ColorScience
import com.kube.magcube.camera.LabColorResolver
import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.StickerColor
import com.kube.magcube.ui.theme.KiriColors
import kotlin.math.min

private data class NetCellRect(
    val cell: CellKey,
    val rect: Rect,
    val isVoidHole: Boolean
)

/**
 * 真比例 2D 折纸展开图（标准十字布局 U / L F R B / D）：
 * - 严格按 6 款魔方真实行列格数等比例绘制（3×2×1、2×2×3、3×3×2 真实长宽比无缝拼接）
 * - Void 正中心第 5 格物理挖空打斜线禁用，不可点击
 * - 支持脉冲高亮低置信度可疑格与快速点选填色
 */
@Composable
fun InputNet2DCanvas(
    puzzleId: PuzzleId,
    faces: Map<Face, List<StickerColor?>>,
    customHexColors: Map<StickerColor, String>,
    selectedCell: CellKey?,
    highlightCells: List<CellKey>,
    onCellClick: (CellKey) -> Unit,
    onCellDragPaint: ((CellKey) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current.density.coerceAtLeast(1f)
    val textMeasurer = rememberTextMeasurer()
    val hitRects = remember { ArrayList<NetCellRect>(64) }
    val highlightSet = remember(highlightCells) { highlightCells.toSet() }
    val latestClick by rememberUpdatedState(onCellClick)
    val latestDragPaint by rememberUpdatedState(onCellDragPaint)

    val infiniteTransition = rememberInfiniteTransition(label = "pulse2d")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 680, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse2dAlpha"
    )

    fun hitCellAt(pos: Offset): CellKey? {
        for (item in hitRects) {
            if (item.isVoidHole) continue
            if (item.rect.contains(pos)) return item.cell
        }
        return null
    }

    Canvas(
        modifier = modifier
            .pointerInput(puzzleId) {
                detectTapGestures { pos ->
                    hitCellAt(pos)?.let { latestClick(it) }
                }
            }
            .pointerInput(puzzleId) {
                var lastPainted: CellKey? = null
                detectDragGestures(
                    onDragStart = { startPos ->
                        lastPainted = null
                        val painter = latestDragPaint ?: return@detectDragGestures
                        hitCellAt(startPos)?.let { cell ->
                            lastPainted = cell
                            painter(cell)
                        }
                    },
                    onDragEnd = { lastPainted = null },
                    onDragCancel = { lastPainted = null },
                    onDrag = { change, _ ->
                        val painter = latestDragPaint ?: return@detectDragGestures
                        change.consume()
                        val cell = hitCellAt(change.position)
                        if (cell != null && cell != lastPainted) {
                            lastPainted = cell
                            painter(cell)
                        }
                    }
                )
            }
    ) {
        val w = size.width
        val h = size.height
        if (w < 32f || h < 32f) return@Canvas

        val (rU, cU) = puzzleId.faceDims(Face.U)
        val (rL, cL) = puzzleId.faceDims(Face.L)
        val (rF, cF) = puzzleId.faceDims(Face.F)
        val (rR, cR) = puzzleId.faceDims(Face.R)
        val (rB, cB) = puzzleId.faceDims(Face.B)
        val (rD, cD) = puzzleId.faceDims(Face.D)

        val totalCols = cL + cF + cR + cB
        val totalRows = rU + rF + rD

        val pad = 12f * density
        val faceGap = 8f * density
        val availW = (w - pad * 2f - faceGap * 3f).coerceAtLeast(40f)
        val availH = (h - pad * 2f - faceGap * 2f).coerceAtLeast(40f)
        val cellPx = min(availW / totalCols, availH / totalRows)

        val netW = totalCols * cellPx + faceGap * 3f
        val netH = totalRows * cellPx + faceGap * 2f
        val originX = (w - netW) * 0.5f
        val originY = (h - netH) * 0.5f

        val lX = originX
        val fX = lX + cL * cellPx + faceGap
        val rX = fX + cF * cellPx + faceGap
        val bX = rX + cR * cellPx + faceGap

        val uY = originY
        val midY = uY + rU * cellPx + faceGap
        val dY = midY + rF * cellPx + faceGap

        val faceOrigins = mapOf(
            Face.U to Offset(fX, uY),
            Face.L to Offset(lX, midY),
            Face.F to Offset(fX, midY),
            Face.R to Offset(rX, midY),
            Face.B to Offset(bX, midY),
            Face.D to Offset(fX, dY)
        )

        hitRects.clear()
        val cellGap = maxOf(1.6f * density, cellPx * 0.07f)
        val cornerRad = CornerRadius(cellPx * 0.12f, cellPx * 0.12f)

        for (face in Face.STANDARD_ORDER) {
            val topLeft = faceOrigins[face] ?: continue
            val (rows, cols) = puzzleId.faceDims(face)
            val faceW = cols * cellPx
            val faceH = rows * cellPx

            // 黑色底板外框
            drawRoundRect(
                color = KiriColors.Ink,
                topLeft = Offset(topLeft.x - 2f * density, topLeft.y - 2f * density),
                size = Size(faceW + 4f * density, faceH + 4f * density),
                cornerRadius = CornerRadius(4f * density, 4f * density)
            )

            val faceList = faces[face]
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    val left = topLeft.x + c * cellPx + cellGap * 0.5f
                    val top = topLeft.y + r * cellPx + cellGap * 0.5f
                    val sz = (cellPx - cellGap).coerceAtLeast(4f)
                    val rect = Rect(left, top, left + sz, top + sz)
                    val cellKey = CellKey(face, r, c)
                    val isVoid = LabColorResolver.isVoidCenter(puzzleId, r, c)
                    hitRects.add(NetCellRect(cellKey, rect, isVoid))

                    if (isVoid) {
                        // Void 正中心物理挖空 + 斜线禁用
                        drawRoundRect(
                            color = Color(0xFF282B33),
                            topLeft = rect.topLeft,
                            size = rect.size,
                            cornerRadius = cornerRad
                        )
                        drawLine(
                            color = Color(0xFF7D8291),
                            start = Offset(rect.left + 3f, rect.top + 3f),
                            end = Offset(rect.right - 3f, rect.bottom - 3f),
                            strokeWidth = 1.6f * density
                        )
                        drawLine(
                            color = Color(0xFF7D8291),
                            start = Offset(rect.right - 3f, rect.top + 3f),
                            end = Offset(rect.left + 3f, rect.bottom - 3f),
                            strokeWidth = 1.6f * density
                        )
                        continue
                    }

                    val col = faceList?.getOrNull(r * cols + c)
                    val fillColor = if (col != null) {
                        Color(ColorScience.hexToRgbInt(customHexColors[col] ?: col.defaultHex))
                    } else {
                        Color(0xFFECECE6)
                    }
                    drawRoundRect(
                        color = fillColor,
                        topLeft = rect.topLeft,
                        size = rect.size,
                        cornerRadius = cornerRad
                    )

                    if (col == null) {
                        drawRoundRect(
                            color = Color(0xFFBDBEB6),
                            topLeft = rect.topLeft,
                            size = rect.size,
                            cornerRadius = cornerRad,
                            style = Stroke(width = 1.0f * density)
                        )
                    }

                    // 低置信度/异常格绯红脉冲高亮
                    if (cellKey in highlightSet) {
                        drawRoundRect(
                            color = KiriColors.Crimson.copy(alpha = 0.25f * pulse),
                            topLeft = rect.topLeft,
                            size = rect.size,
                            cornerRadius = cornerRad
                        )
                        drawRoundRect(
                            color = KiriColors.Crimson.copy(alpha = 0.55f + 0.45f * pulse),
                            topLeft = rect.topLeft,
                            size = rect.size,
                            cornerRadius = cornerRad,
                            style = Stroke(width = 3.0f * density)
                        )
                        drawCircle(
                            color = KiriColors.Crimson,
                            radius = min(sz * 0.22f, 5.5f * density),
                            center = rect.center
                        )
                    }

                    // 当前选中格
                    if (cellKey == selectedCell) {
                        drawRoundRect(
                            color = KiriColors.Ink,
                            topLeft = rect.topLeft,
                            size = rect.size,
                            cornerRadius = cornerRad,
                            style = Stroke(width = 3.2f * density)
                        )
                        drawRoundRect(
                            color = KiriColors.Crimson,
                            topLeft = Offset(rect.left + 1.5f * density, rect.top + 1.5f * density),
                            size = Size((rect.width - 3f * density).coerceAtLeast(2f), (rect.height - 3f * density).coerceAtLeast(2f)),
                            cornerRadius = cornerRad,
                            style = Stroke(width = 1.8f * density)
                        )
                    }
                }
            }

            // 面符号微标签（画在面的左上角外缘或底部，清爽不遮挡格子）
            val labelLayout = textMeasurer.measure(
                text = face.symbol.toString(),
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Black,
                    color = KiriColors.Ink
                )
            )
            val labelPos = when (face) {
                Face.U -> Offset(topLeft.x + (faceW - labelLayout.size.width) * 0.5f, topLeft.y - labelLayout.size.height - 4f * density)
                Face.D -> Offset(topLeft.x + (faceW - labelLayout.size.width) * 0.5f, topLeft.y + faceH + 4f * density)
                else -> Offset(topLeft.x + 2f * density, topLeft.y - labelLayout.size.height - 3f * density)
            }
            if (labelPos.y >= 0f && labelPos.y + labelLayout.size.height <= h) {
                drawText(labelLayout, topLeft = labelPos)
            }
        }
    }
}
