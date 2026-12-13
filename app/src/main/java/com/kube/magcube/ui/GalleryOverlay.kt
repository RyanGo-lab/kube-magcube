package com.kube.magcube.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kube.magcube.core.model.PatternCatalog
import com.kube.magcube.core.model.PatternEntry
import com.kube.magcube.core.model.PuzzleId
import com.kube.magcube.core.model.StickerColor
import com.kube.magcube.render.GalleryThumbBundle
import com.kube.magcube.ui.components.CloseGlyph
import com.kube.magcube.ui.components.KiriChamferKey
import com.kube.magcube.ui.components.KiriIconChamferButton
import com.kube.magcube.ui.theme.KiriColors
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 同源离屏 FBO 3D 单页一体无框展厅（严格保持视觉基准，增量升级 36 款花式懒加载网格与短/长按双通道）：
 * - 单页滚动一体结构：顶栏「展厅 · PUZZLE GALLERY」+ 右侧切角关闭键
 * - 上半区：6 款魔方同源离屏 3D 无框陈列（顶排 3 列长方体 + 中排非对称 C 位 3×3 / Void / 2×2）
 * - 中间：极细浅灰分隔标尺（左 PATTERNS / 右 当前正方体型号花式图鉴，长方体默认展示 3×3 花式图鉴）
 * - 下半区：LazyVerticalGrid 懒加载渲染永久本地 PNG 缓存（直板 3 列 / 折叠屏展开态 4 列或 6 列），零全局弹簧动画
 * - 静谧交互：未选中时不显示底部操作栏；点击任意 3D 花式后浮出居中限宽双动作条（试看效果 / 扫描实物直达，长按直达当前态）
 */
@Composable
fun GalleryOverlay(
    selectedPuzzle: PuzzleId,
    thumbs: GalleryThumbBundle?,
    @Suppress("UNUSED_PARAMETER") customHexColors: Map<StickerColor, String>,
    isFoldExpanded: Boolean,
    isSolving: Boolean,
    onSelectPuzzle: (PuzzleId) -> Unit,
    @Suppress("UNUSED_PARAMETER") onSwitchPuzzleKeepGallery: (PuzzleId) -> Unit,
    onPreviewPattern: (PatternEntry) -> Unit,
    onScanDirectPattern: (PatternEntry) -> Unit,
    onSolveDirectPattern: (PatternEntry) -> Unit,
    onVisiblePatternsChanged: (List<String>) -> Unit,
    onClose: () -> Unit
) {
    val haptic = LocalHapticFeedback.current

    // 当前为长方体时默认展示 3×3 花式图鉴；正方体则对应展示自身型号花式图鉴
    val displayPatternPuzzle = if (selectedPuzzle.isCuboid) PuzzleId.CUBE_3X3 else selectedPuzzle
    val patterns = remember(displayPatternPuzzle) { PatternCatalog.forPuzzle(displayPatternPuzzle) }
    val patternSectionLabel = when (displayPatternPuzzle) {
        PuzzleId.CUBE_2X2 -> "2×2 花式图鉴"
        PuzzleId.VOID_3X3 -> "Void 花式图鉴"
        else -> "3×3 花式图鉴"
    }

    // 默认不选中任何花式，保持展厅静谧无底部栏
    var selectedPatternId by rememberSaveable(displayPatternPuzzle.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(displayPatternPuzzle) {
        if (patterns.none { it.id == selectedPatternId }) {
            selectedPatternId = null
        }
    }
    val selectedPattern = remember(patterns, selectedPatternId) {
        selectedPatternId?.let { id -> patterns.firstOrNull { it.id == id } }
    }

    // 系统返回键优先取消花式选中并收起底栏，再次按返回键才关闭展厅
    BackHandler(enabled = selectedPattern != null) {
        selectedPatternId = null
    }

    val clearSelectionInteraction = remember { MutableInteractionSource() }
    val gridState = rememberLazyGridState()
    val patternIdSet = remember(patterns) { patterns.map { it.id }.toHashSet() }

    // 实时同步当前屏幕可见的花式 ID 给永久缓存渲染队列，确保首次打开可见项最先出图
    LaunchedEffect(gridState, patternIdSet) {
        snapshotFlow {
            gridState.layoutInfo.visibleItemsInfo
                .mapNotNull { info -> info.key as? String }
                .filter { it in patternIdSet }
        }
            .distinctUntilChanged()
            .collect { visibleIds ->
                onVisiblePatternsChanged(visibleIds)
            }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KiriColors.Canvas)
            .safeDrawingPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 原版顶栏：左「展厅 · PUZZLE GALLERY」+ 右切角关闭键
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .padding(start = 18.dp, end = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "展厅 · PUZZLE GALLERY",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 2.sp,
                    color = KiriColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                KiriIconChamferButton(contentDesc = "关闭展厅", onClick = onClose) {
                    CloseGlyph()
                }
            }
            Box(modifier = Modifier.fillMaxWidth().height(2.dp).background(KiriColors.Ink))

            // 单页一体懒加载网格区（直板 3 列 12 整行；折叠屏展开态 4 列 9 整行或 6 列 6 整行）
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = clearSelectionInteraction,
                        indication = null,
                        enabled = selectedPattern != null
                    ) { selectedPatternId = null },
                contentAlignment = Alignment.TopCenter
            ) {
                val gridCols = when {
                    maxWidth >= 820.dp -> 6
                    isFoldExpanded || maxWidth >= 580.dp -> 4
                    else -> 3
                }
                val contentMaxWidth = when (gridCols) {
                    6 -> 980.dp
                    4 -> 760.dp
                    else -> 560.dp
                }

                LazyVerticalGrid(
                    columns = GridCells.Fixed(gridCols),
                    state = gridState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = contentMaxWidth),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // 上半区：6 款魔方无框陈列（折叠大屏下居中限宽 560dp 保持黄金比例不拉扁）
                    item(key = "header_puzzles", span = { GridItemSpan(maxLineSpan) }) {
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = 560.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                // 顶排 3 列长方体：2×2×3 / 3×2×1 / 3×3×2
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    listOf(PuzzleId.CUBOID_2X2X3, PuzzleId.CUBOID_3X2X1, PuzzleId.CUBOID_3X3X2).forEach { pid ->
                                        Frameless3DPuzzleItem(
                                            puzzleId = pid,
                                            selected = selectedPuzzle == pid,
                                            thumbs = thumbs,
                                            onClick = {
                                                selectedPatternId = null
                                                onSelectPuzzle(pid)
                                            },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }

                                // 中排非对称 C 位：左超大 3×3 + 右上下堆叠 Void & 2×2
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Frameless3DPuzzleItem(
                                        puzzleId = PuzzleId.CUBE_3X3,
                                        selected = selectedPuzzle == PuzzleId.CUBE_3X3,
                                        thumbs = thumbs,
                                        onClick = {
                                            selectedPatternId = null
                                            onSelectPuzzle(PuzzleId.CUBE_3X3)
                                        },
                                        modifier = Modifier.weight(1.58f)
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Frameless3DPuzzleItem(
                                            puzzleId = PuzzleId.VOID_3X3,
                                            selected = selectedPuzzle == PuzzleId.VOID_3X3,
                                            thumbs = thumbs,
                                            onClick = {
                                                selectedPatternId = null
                                                onSelectPuzzle(PuzzleId.VOID_3X3)
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Frameless3DPuzzleItem(
                                            puzzleId = PuzzleId.CUBE_2X2,
                                            selected = selectedPuzzle == PuzzleId.CUBE_2X2,
                                            thumbs = thumbs,
                                            onClick = {
                                                selectedPatternId = null
                                                onSelectPuzzle(PuzzleId.CUBE_2X2)
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 原版极简杂志分隔标尺（严禁增删多余分类条）
                    item(key = "header_patterns_divider", span = { GridItemSpan(maxLineSpan) }) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "PATTERNS",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Black,
                                letterSpacing = 1.6.sp,
                                color = KiriColors.Ink
                            )
                            Box(modifier = Modifier.weight(1f).height(1.dp).background(KiriColors.DividerLine))
                            Text(
                                text = patternSectionLabel,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = KiriColors.InkSub
                            )
                        }
                    }

                    // 对称呼吸感真 3D 悬浮花式懒加载网格（无全局位移弹簧动画，稳跑 120fps）
                    items(
                        items = patterns,
                        key = { it.id },
                        contentType = { "pattern_thumb_card" }
                    ) { pattern ->
                        Frameless3DPatternItem(
                            pattern = pattern,
                            selected = selectedPattern?.id == pattern.id,
                            thumbs = thumbs,
                            onClick = {
                                selectedPatternId = if (selectedPatternId == pattern.id) null else pattern.id
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // 当底栏浮出时预留底部滚动呼吸空间，防止末行花式被遮挡
                    item(key = "footer_spacer", span = { GridItemSpan(maxLineSpan) }) {
                        Spacer(modifier = Modifier.height(if (selectedPattern != null) 128.dp else 24.dp))
                    }
                }
            }
        }

        // 静谧浮出双动作条：仅选中花式时从底部平滑浮现，宽屏/折叠屏居中限宽不拉扁
        AnimatedVisibility(
            visible = selectedPattern != null,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            val active = selectedPattern
            if (active != null) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 420.dp)
                            .drawBehind {
                                val sh = 4.dp.toPx()
                                drawRect(KiriColors.Ink, Offset(sh, sh), size)
                            }
                            .background(KiriColors.Canvas)
                            .border(2.dp, KiriColors.Ink)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = active.num,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Black,
                                    color = KiriColors.Crimson
                                )
                                Text(
                                    text = active.name,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Black,
                                    color = KiriColors.Ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = "取消",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = KiriColors.InkSub,
                                modifier = Modifier
                                    .clickable(role = Role.Button) { selectedPatternId = null }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            KiriChamferKey(
                                modifier = Modifier.weight(1f),
                                dark = false,
                                enabled = !isSolving,
                                height = 48.dp,
                                contentDesc = "无损试看「${active.name}」效果",
                                onClick = {
                                    selectedPatternId = null
                                    onPreviewPattern(active)
                                }
                            ) {
                                Text(
                                    text = "试看效果",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Black,
                                    letterSpacing = 1.sp,
                                    color = KiriColors.Ink,
                                    maxLines = 1
                                )
                            }
                            KiriChamferKey(
                                modifier = Modifier.weight(1.25f),
                                dark = true,
                                showCrimsonTriangle = true,
                                enabled = !isSolving,
                                height = 48.dp,
                                contentDesc = "扫描实物直达「${active.name}」，长按从当前态直达",
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    selectedPatternId = null
                                    onSolveDirectPattern(active)
                                },
                                onClick = {
                                    selectedPatternId = null
                                    onScanDirectPattern(active)
                                }
                            ) {
                                Text(
                                    text = if (isSolving) "计算中…" else "扫描实物直达",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Black,
                                    letterSpacing = 1.sp,
                                    color = KiriColors.White,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Frameless3DPuzzleItem(
    puzzleId: PuzzleId,
    selected: Boolean,
    thumbs: GalleryThumbBundle?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bmp = thumbs?.puzzles?.get(puzzleId)
    val imgBmp = remember(bmp) { bmp?.asImageBitmap() }

    Column(
        modifier = modifier
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = puzzleId.displayName }
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            contentAlignment = Alignment.Center
        ) {
            if (imgBmp != null) {
                Image(
                    bitmap = imgBmp,
                    contentDescription = puzzleId.displayName,
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.High,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        // 选中态：仅一道利落的 26dp×3dp 绯红短杠（无边框、无名称文字）
        Box(
            modifier = Modifier
                .width(26.dp)
                .height(3.dp)
                .background(if (selected) KiriColors.Crimson else Color.Transparent)
        )
    }
}

@Composable
private fun Frameless3DPatternItem(
    pattern: PatternEntry,
    selected: Boolean,
    thumbs: GalleryThumbBundle?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bmp = thumbs?.patterns?.get(pattern.id)
    val imgBmp = remember(bmp) { bmp?.asImageBitmap() }

    Column(
        modifier = modifier
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "${pattern.num} ${pattern.name}" }
            .padding(vertical = 4.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.90f)
                .aspectRatio(1f),
            contentAlignment = Alignment.Center
        ) {
            if (imgBmp != null) {
                Image(
                    bitmap = imgBmp,
                    contentDescription = pattern.name,
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.High,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = pattern.num,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                fontWeight = FontWeight.Black,
                color = KiriColors.Crimson
            )
            Text(
                text = pattern.name,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.ExtraBold,
                color = KiriColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        // 极简选中高亮：与上半区魔方同源的 26dp×3dp 绯红细短杠
        Box(
            modifier = Modifier
                .width(26.dp)
                .height(3.dp)
                .background(if (selected) KiriColors.Crimson else Color.Transparent)
        )
    }
}
