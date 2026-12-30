package com.kube.magcube.ui.input

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kube.magcube.camera.CellKey
import com.kube.magcube.camera.CellSampleResult
import com.kube.magcube.camera.ColorScience
import com.kube.magcube.camera.HumanDiagnosis
import com.kube.magcube.camera.LabColorResolver
import com.kube.magcube.camera.ScanRouteGuide
import com.kube.magcube.core.model.Face
import com.kube.magcube.core.model.PatternEntry
import com.kube.magcube.core.model.StickerColor
import com.kube.magcube.render.FinishMode
import com.kube.magcube.ui.components.ChevronGlyph
import com.kube.magcube.ui.components.KiriChamferKey
import com.kube.magcube.ui.theme.ChamferShape
import com.kube.magcube.ui.theme.KiriColors

/**
 * 《磁方 · KUBE》Round 2 三模统一录入工作台：
 * - 100% 坚守亮瓷白 #F9F9F6 画布 + 墨黑 #0C0D10 硬框 + 绯红 #F22638 强调
 * - 顶部紧凑单行工具栏：`← 返回` | 分段切换 `照相机 / 型号 / 折纸` | 右上 `重新启动`
 * - 三模共享同一份录入草稿状态，扫完几面切去手动微调零丢失
 * - 终审失败绝不清空数据，弹出人话诊断卡片并脉冲高亮 Top 2~4 可疑格
 */
@Composable
fun InputOverlayScreen(
    draft: InputDraftState,
    colorConfig: ColorPaletteConfig,
    finishMode: FinishMode,
    cameraRotateDurationMs: Float,
    sessionNonce: Int,
    colorConfigDialogOpen: Boolean,
    isWideLayout: Boolean,
    targetPattern: PatternEntry? = null,
    onSetMode: (InputMode) -> Unit,
    onSelectCell: (CellKey) -> Unit,
    onSetActivePaintColor: (StickerColor) -> Unit,
    onPaintSelected: (StickerColor) -> Unit,
    onPaintCellDirect: (CellKey, StickerColor) -> Unit,
    onSelectScanFace: (Face) -> Unit,
    onCameraFaceCaptured: (Face, List<CellSampleResult?>, Map<Int, StickerColor>, List<StickerColor?>) -> Unit,
    onQuickFixColor: (CellKey, StickerColor) -> Unit,
    onDismissDiagnosis: () -> Unit,
    onUndo: () -> Unit,
    onReset: () -> Unit,
    onSubmitSolve: () -> Unit,
    onFallbackDirectPattern: () -> Unit = {},
    onOpenColorConfig: () -> Unit,
    onCloseColorConfig: () -> Unit,
    onUpdateSingleHex: (StickerColor, String) -> Unit,
    onApplyCameraCalibration: (Map<StickerColor, CellSampleResult>) -> Unit,
    onResetColorDefault: () -> Unit,
    onClose: () -> Unit
) {
    val puzzleId = draft.puzzleId
    val diagnosis = draft.auditResult?.diagnosis
    val highlightCells = remember(diagnosis) {
        diagnosis?.suspiciousCells?.map { it.cell }.orEmpty()
    }
    val expectedCounts = remember(puzzleId) { LabColorResolver.expectedColorCounts(puzzleId) }
    val actualCounts = remember(draft.faces, puzzleId) { draft.colorCounts() }

    // 重置脉冲计数（结合外部进出页 sessionNonce，保证每次重进识别页或点重新启动 100% 全新归零）
    var localResetNonce by remember(sessionNonce) { mutableIntStateOf(0) }
    val effectiveResetNonce = sessionNonce * 1000 + localResetNonce

    // 「型号」3D 视图跟随面聚焦控制
    var modelFocusFace by remember(puzzleId) { mutableStateOf<Face?>(draft.selectedCell.face) }
    var modelFocusNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(draft.selectedCell.face) {
        if (modelFocusFace != draft.selectedCell.face) {
            modelFocusFace = draft.selectedCell.face
            modelFocusNonce++
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KiriColors.Canvas)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(KiriColors.Canvas)
        ) {
            // 1. 焊死常驻亮瓷白顶栏（statusBarsPadding + zIndex(10f)，与下方相机容器完全独立不重叠）
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .zIndex(10f)
                    .background(KiriColors.Canvas)
                    .statusBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (targetPattern != null) 56.dp else 54.dp)
                        .padding(horizontal = 10.dp, vertical = if (targetPattern != null) 4.dp else 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (targetPattern != null && !isWideLayout) 6.dp else 8.dp)
                ) {
                    // ← 返回
                    Row(
                        modifier = Modifier
                            .height(38.dp)
                            .border(1.8.dp, KiriColors.Ink)
                            .background(KiriColors.White)
                            .clickable(role = Role.Button, onClick = onClose)
                            .padding(horizontal = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        ChevronGlyph(left = true, modifier = Modifier.size(14.dp), color = KiriColors.Ink)
                        Text(
                            text = "返回",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Black,
                            color = KiriColors.Ink
                        )
                    }

                    // 中央分段切换：照相机 / 型号 / 折纸
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                            .border(2.dp, KiriColors.Ink)
                            .background(KiriColors.White)
                    ) {
                        InputMode.entries.forEach { mode ->
                            val active = draft.activeMode == mode
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .background(if (active) KiriColors.Ink else KiriColors.White)
                                    .clickable(role = Role.Tab) { onSetMode(mode) },
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (active) {
                                        Box(modifier = Modifier.size(5.dp).background(KiriColors.Crimson))
                                    }
                                    Text(
                                        text = mode.label,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Black,
                                        color = if (active) KiriColors.White else KiriColors.Ink,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    // 普通扫码或折叠屏宽屏保留右上「重新启动」重置键；直板机携花式扫码时重置移至紧凑控件位，顶栏右侧留给「当前态直达」
                    if (targetPattern == null || isWideLayout) {
                        Box(
                            modifier = Modifier
                                .height(38.dp)
                                .border(1.8.dp, KiriColors.Ink)
                                .background(KiriColors.White)
                                .clickable(role = Role.Button) {
                                    localResetNonce++
                                    onReset()
                                }
                                .padding(horizontal = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "重新启动",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Black,
                                color = KiriColors.Crimson,
                                maxLines = 1
                            )
                        }
                    }

                    // 仅从展厅携带目标花式进入相机扫码时显示：包豪斯切角墨黑兜底键「当前态直达」（热区 >= 44×44dp，直板/折叠双端对齐顶栏右侧）
                    if (targetPattern != null) {
                        val fallbackShape = remember { ChamferShape(6.dp) }
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                                .height(44.dp)
                                .clickable(role = Role.Button, onClick = onFallbackDirectPattern)
                                .semantics {
                                    contentDescription = "停止扫码并从当前态直达「${targetPattern.name}」"
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Row(
                                modifier = Modifier
                                    .height(38.dp)
                                    .clip(fallbackShape)
                                    .background(KiriColors.Ink)
                                    .padding(horizontal = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Box(modifier = Modifier.size(5.dp).background(KiriColors.Crimson))
                                Text(
                                    text = "当前态直达",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Black,
                                    letterSpacing = 0.4.sp,
                                    color = KiriColors.White,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                Box(modifier = Modifier.fillMaxWidth().height(1.5.dp).background(KiriColors.Ink))
            }

            // 2. 三模核心内容区（clipToBounds + navigationBarsPadding，严格限制在顶栏下方，永不覆盖顶栏）
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds()
                    .navigationBarsPadding()
            ) {
                when (draft.activeMode) {
                    InputMode.CAMERA -> {
                        if (colorConfigDialogOpen) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "正在使用 6 面实拍吸色校准相机…",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = KiriColors.InkSub
                                )
                            }
                        } else {
                            CameraScanPane(
                                draft = draft,
                                colorConfig = colorConfig,
                                finishMode = finishMode,
                                cameraRotateDurationMs = cameraRotateDurationMs,
                                isWideLayout = isWideLayout,
                                sessionResetNonce = effectiveResetNonce,
                                showCompactResetAction = targetPattern != null && !isWideLayout,
                                onUndoLastFace = onUndo,
                                onResetScan = {
                                    localResetNonce++
                                    onReset()
                                },
                                onFaceConfirmed = onCameraFaceCaptured,
                                onSwitchToManual = { onSetMode(InputMode.MODEL_3D) },
                                onOpenColorConfig = onOpenColorConfig,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }

                    InputMode.MODEL_3D -> {
                        Model3DInputPane(
                            draft = draft,
                            colorConfig = colorConfig,
                            finishMode = finishMode,
                            expectedCounts = expectedCounts,
                            actualCounts = actualCounts,
                            highlightCells = highlightCells,
                            focusFace = modelFocusFace,
                            focusNonce = modelFocusNonce,
                            isWideLayout = isWideLayout,
                            onSelectFaceView = { f ->
                                modelFocusFace = f
                                modelFocusNonce++
                                onSelectCell(CellKey(f, 0, 0))
                            },
                            onSelectCell = onSelectCell,
                            onPaintColor = onPaintSelected,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    InputMode.NET_2D -> {
                        Net2DInputPane(
                            draft = draft,
                            colorConfig = colorConfig,
                            expectedCounts = expectedCounts,
                            actualCounts = actualCounts,
                            highlightCells = highlightCells,
                            isWideLayout = isWideLayout,
                            onSelectCell = onSelectCell,
                            onSetActivePaintColor = onSetActivePaintColor,
                            onPaintColor = onPaintSelected,
                            onPaintDirect = onPaintCellDirect,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            // 3. CIE Lab L1→L4 终审失败人话诊断卡片（绝不清空现场，脉冲高亮可疑格 + 快捷替色 + 切折纸/型号微调）
            if (diagnosis != null) {
                HumanDiagnosisQuickFixCard(
                    diagnosis = diagnosis,
                    activeMode = draft.activeMode,
                    customHexColors = colorConfig.customHexColors,
                    onFocusCell = { cell ->
                        onSelectCell(cell)
                        modelFocusFace = cell.face
                        modelFocusNonce++
                    },
                    onQuickFix = onQuickFixColor,
                    onSwitchMode = onSetMode,
                    onDismiss = onDismissDiagnosis
                )
            }

            // 4. 「型号」与「折纸」底部校验求解条（相机模式为严格 50:50 饱满布局，第 6 面点「完成求解 ↻」自动终审，除非有诊断时提供重验键）
            if (draft.activeMode != InputMode.CAMERA || diagnosis != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(KiriColors.Canvas)
                        .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (draft.activeMode != InputMode.CAMERA) {
                        Box(
                            modifier = Modifier
                                .height(42.dp)
                                .border(1.8.dp, KiriColors.Ink)
                                .background(if (draft.undoStack.isNotEmpty()) KiriColors.White else KiriColors.SwitchOffBg)
                                .clickable(enabled = draft.undoStack.isNotEmpty(), role = Role.Button, onClick = onUndo)
                                .padding(horizontal = 11.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "撤销",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Black,
                                color = if (draft.undoStack.isNotEmpty()) KiriColors.Ink else KiriColors.InkSub
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        val statusHint = when {
                            draft.isAuditing -> "正在执行 L1→L4 全局终审…"
                            diagnosis != null -> "修通高亮格后点右侧重验即解"
                            draft.isAllFilled -> "${puzzleId.badge} 已填满 · 点击校验并求解"
                            else -> "${puzzleId.badge} 已填 ${draft.filledCellCount}/${draft.totalEditableCells} 格"
                        }
                        Text(
                            text = statusHint,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (diagnosis != null) KiriColors.Crimson else KiriColors.Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "三模数据同源 · 随时互切零丢失",
                            fontSize = 10.sp,
                            color = KiriColors.InkSub,
                            maxLines = 1
                        )
                    }

                    KiriChamferKey(
                        modifier = Modifier.width(142.dp),
                        dark = true,
                        showCrimsonTriangle = true,
                        enabled = !draft.isAuditing && draft.filledCellCount > 0,
                        height = 44.dp,
                        contentDesc = "校验色态并进入离线求解",
                        onClick = onSubmitSolve
                    ) {
                        Text(
                            text = when {
                                draft.isAuditing -> "校验中…"
                                diagnosis != null -> "重新校验"
                                else -> "校验并求解"
                            },
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Black,
                            color = KiriColors.White
                        )
                    }
                }
            }
        }

        // 6 面实拍吸色校准 & 色卡弹窗
        if (colorConfigDialogOpen) {
            ColorConfigDialog(
                colorConfig = colorConfig,
                onUpdateSingleHex = onUpdateSingleHex,
                onApplyCameraCalibration = onApplyCameraCalibration,
                onResetDefault = onResetColorDefault,
                onDismiss = onCloseColorConfig
            )
        }
    }
}

@Composable
private fun Model3DInputPane(
    draft: InputDraftState,
    colorConfig: ColorPaletteConfig,
    finishMode: FinishMode,
    expectedCounts: Map<StickerColor, Int>,
    actualCounts: Map<StickerColor, Int>,
    highlightCells: List<CellKey>,
    focusFace: Face?,
    focusNonce: Int,
    isWideLayout: Boolean,
    onSelectFaceView: (Face) -> Unit,
    onSelectCell: (CellKey) -> Unit,
    onPaintColor: (StickerColor) -> Unit,
    modifier: Modifier = Modifier
) {
    val cubeStage: @Composable (Modifier) -> Unit = { mod ->
        Column(modifier = mod.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ScanRouteGuide.ROUTE_ORDER.forEach { face ->
                    val active = draft.selectedCell.face == face
                    val done = draft.isFaceComplete(face)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(34.dp)
                            .border(if (active) 2.dp else 1.5.dp, if (active) KiriColors.Crimson else KiriColors.Ink)
                            .background(if (active) KiriColors.Ink else KiriColors.White)
                            .clickable(role = Role.Button) { onSelectFaceView(face) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (done) "${face.symbol}✓" else face.symbol.toString(),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Black,
                            color = if (active) KiriColors.White else KiriColors.Ink
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(KiriColors.Canvas)
                    .border(2.dp, KiriColors.Ink)
            ) {
                InputCube3DCanvas(
                    puzzleId = draft.puzzleId,
                    faces = draft.faces,
                    customHexColors = colorConfig.customHexColors,
                    selectedCell = draft.selectedCell,
                    highlightCells = highlightCells,
                    focusFace = focusFace,
                    focusNonce = focusNonce,
                    finishMode = finishMode,
                    interactive = true,
                    allowCellClick = true,
                    onCellClick = onSelectCell,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .background(KiriColors.Ink)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    val sel = draft.selectedCell
                    Text(
                        text = "360° 拖转 · 当前格 ${sel.face.symbol}(${sel.row + 1},${sel.col + 1})",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = KiriColors.White
                    )
                }
            }
        }
    }

    val paletteStage: @Composable (Modifier) -> Unit = { mod ->
        Large2x3ColorPalette(
            customHexColors = colorConfig.customHexColors,
            expectedCounts = expectedCounts,
            actualCounts = actualCounts,
            activeColor = draft.activePaintColor,
            subtitle = "点击色块填色并自动步进下一格",
            onSelectColor = onPaintColor,
            modifier = mod.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }

    if (isWideLayout) {
        Row(modifier = modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            cubeStage(Modifier.weight(1f).fillMaxHeight())
            paletteStage(Modifier.weight(1f))
        }
    } else {
        Column(modifier = modifier.fillMaxSize()) {
            cubeStage(Modifier.weight(1f).fillMaxWidth())
            paletteStage(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun Net2DInputPane(
    draft: InputDraftState,
    colorConfig: ColorPaletteConfig,
    expectedCounts: Map<StickerColor, Int>,
    actualCounts: Map<StickerColor, Int>,
    highlightCells: List<CellKey>,
    isWideLayout: Boolean,
    onSelectCell: (CellKey) -> Unit,
    onSetActivePaintColor: (StickerColor) -> Unit,
    onPaintColor: (StickerColor) -> Unit,
    onPaintDirect: (CellKey, StickerColor) -> Unit,
    modifier: Modifier = Modifier
) {
    // 默认开启单指点涂 + 滑动涂抹刷色，同时可切换为点选步进模式
    var brushTapMode by remember { mutableStateOf(true) }

    val netStage: @Composable (Modifier) -> Unit = { mod ->
        Column(modifier = mod.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val sel = draft.selectedCell
                Text(
                    text = "${draft.puzzleId.badge} 真比例展开 · 当前 ${sel.face.symbol}(${sel.row + 1},${sel.col + 1})",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Black,
                    color = KiriColors.Ink
                )
                Box(
                    modifier = Modifier
                        .border(1.5.dp, KiriColors.Ink)
                        .background(if (brushTapMode) KiriColors.Crimson else KiriColors.White)
                        .clickable(role = Role.Switch) { brushTapMode = !brushTapMode }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (brushTapMode) "点涂/涂抹刷色" else "点格步进",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Black,
                        color = if (brushTapMode) KiriColors.White else KiriColors.Ink
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(KiriColors.White)
                    .border(2.dp, KiriColors.Ink)
            ) {
                InputNet2DCanvas(
                    puzzleId = draft.puzzleId,
                    faces = draft.faces,
                    customHexColors = colorConfig.customHexColors,
                    selectedCell = draft.selectedCell,
                    highlightCells = highlightCells,
                    onCellClick = { cell ->
                        if (brushTapMode) {
                            onPaintDirect(cell, draft.activePaintColor)
                        } else {
                            onSelectCell(cell)
                        }
                    },
                    onCellDragPaint = { cell ->
                        onPaintDirect(cell, draft.activePaintColor)
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }

    val paletteStage: @Composable (Modifier) -> Unit = { mod ->
        Large2x3ColorPalette(
            customHexColors = colorConfig.customHexColors,
            expectedCounts = expectedCounts,
            actualCounts = actualCounts,
            activeColor = draft.activePaintColor,
            subtitle = if (brushTapMode) "选中画笔颜色后，单指点击或滑动涂抹展开图格子" else "点选格子后点击色块填色并自动步进（手指滑动仍可直接涂抹）",
            onSelectColor = { color ->
                if (brushTapMode) {
                    onSetActivePaintColor(color)
                } else {
                    onPaintColor(color)
                }
            },
            modifier = mod.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }

    if (isWideLayout) {
        Row(modifier = modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            netStage(Modifier.weight(1.25f).fillMaxHeight())
            paletteStage(Modifier.weight(1f))
        }
    } else {
        Column(modifier = modifier.fillMaxSize()) {
            netStage(Modifier.weight(1f).fillMaxWidth())
            paletteStage(Modifier.fillMaxWidth())
        }
    }
}

/**
 * 下方 2×3 超大实色块填色盘（显示每色已填 / 物理守恒总数，超额标红提示）。
 */
@Composable
private fun Large2x3ColorPalette(
    customHexColors: Map<StickerColor, String>,
    expectedCounts: Map<StickerColor, Int>,
    actualCounts: Map<StickerColor, Int>,
    activeColor: StickerColor,
    subtitle: String,
    onSelectColor: (StickerColor) -> Unit,
    modifier: Modifier = Modifier
) {
    val rows = remember { StickerColor.entries.chunked(3) }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = subtitle,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = KiriColors.InkSub
        )
        rows.forEach { rowColors ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                rowColors.forEach { sc ->
                    val hex = customHexColors[sc] ?: sc.defaultHex
                    val bg = Color(ColorScience.hexToRgbInt(hex))
                    val got = actualCounts[sc] ?: 0
                    val exp = expectedCounts[sc] ?: 0
                    val over = got > exp
                    val exact = got == exp
                    val isSelected = sc == activeColor
                    val textCol = if (sc.darkText) KiriColors.Ink else KiriColors.White

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                            .border(
                                width = if (over || isSelected) 2.5.dp else 1.8.dp,
                                color = if (over) KiriColors.Crimson else KiriColors.Ink
                            )
                            .background(bg)
                            .clickable(role = Role.Button) { onSelectColor(sc) }
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = sc.zhName,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Black,
                                color = textCol
                            )
                            Text(
                                text = "$got/$exp" + if (over) " !" else if (exact) " ✓" else "",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (over) KiriColors.Crimson else textCol.copy(alpha = 0.85f)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * CIE Lab L1→L4 终审失败人话诊断 + 低置信度 Top 2~4 格快捷替色 + 一键切折纸/型号微调。
 */
@Composable
private fun HumanDiagnosisQuickFixCard(
    diagnosis: HumanDiagnosis,
    activeMode: InputMode,
    customHexColors: Map<StickerColor, String>,
    onFocusCell: (CellKey) -> Unit,
    onQuickFix: (CellKey, StickerColor) -> Unit,
    onSwitchMode: (InputMode) -> Unit,
    onDismiss: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .background(KiriColors.White)
            .border(2.dp, KiriColors.Crimson)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "诊断：${diagnosis.title}",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Black,
                color = KiriColors.Crimson,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (activeMode != InputMode.NET_2D) {
                Text(
                    text = "切折纸微调",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Black,
                    color = KiriColors.Ink,
                    modifier = Modifier
                        .border(1.2.dp, KiriColors.Ink)
                        .background(KiriColors.Canvas)
                        .clickable(role = Role.Button) { onSwitchMode(InputMode.NET_2D) }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            if (activeMode != InputMode.MODEL_3D) {
                Text(
                    text = "切型号微调",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Black,
                    color = KiriColors.Ink,
                    modifier = Modifier
                        .border(1.2.dp, KiriColors.Ink)
                        .background(KiriColors.Canvas)
                        .clickable(role = Role.Button) { onSwitchMode(InputMode.MODEL_3D) }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Text(
                text = "收起",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = KiriColors.InkSub,
                modifier = Modifier
                    .clickable(role = Role.Button, onClick = onDismiss)
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }

        Text(
            text = diagnosis.summary,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            color = KiriColors.Ink
        )

        if (diagnosis.suspiciousCells.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                diagnosis.suspiciousCells.forEachIndexed { idx, fix ->
                    Column(
                        modifier = Modifier
                            .border(1.5.dp, KiriColors.Ink)
                            .background(KiriColors.Canvas)
                            .clickable(role = Role.Button) { onFocusCell(fix.cell) }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = "#${idx + 1} ${fix.cell.face.symbol}(${fix.cell.row + 1},${fix.cell.col + 1}) · ${fix.reason}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Black,
                            color = KiriColors.Ink
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            fix.candidateColors.forEach { cand ->
                                val hex = customHexColors[cand] ?: cand.defaultHex
                                Box(
                                    modifier = Modifier
                                        .height(30.dp)
                                        .border(1.5.dp, KiriColors.Ink)
                                        .background(Color(ColorScience.hexToRgbInt(hex)))
                                        .clickable(role = Role.Button) {
                                            onFocusCell(fix.cell)
                                            onQuickFix(fix.cell, cand)
                                        }
                                        .padding(horizontal = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "改${cand.zhName}",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Black,
                                        color = if (cand.darkText) KiriColors.Ink else KiriColors.White
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
