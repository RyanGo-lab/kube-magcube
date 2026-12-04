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
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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

/**
 * 同源离屏 FBO 3D 单页一体无框展厅（严格对照 v0.2-round2-locked 视觉基准）：
 * - 单页滚动一体结构：顶栏「展厅 · PUZZLE GALLERY」+ 右侧切角关闭键
 * - 上半区：6 款魔方同源离屏 3D 无框陈列（顶排 3 列长方体 + 中排非对称 C 位 3×3 / Void / 2×2）
 * - 中间：极细浅灰分隔标尺（左 PATTERNS / 右 当前正方体型号花式图鉴，长方体默认展示 3×3 花式图鉴）
 * - 下半区：全部复用同源 OpenGL ES 3.0 2× SSAA 离屏透明底 Florian Cut 3D 魔方图，3 列对称悬浮排布，仅下方显示绯红编号 + 墨黑名称
 * - 静谧交互：未选中时不显示底部操作栏；点击任意 3D 花式后轻聚焦并平滑浮出居中限宽双动作条（试看效果 / 从当前态直达）；点空白处或返回键收起
 */
@Composable
fun GalleryOverlay(
    selectedPuzzle: PuzzleId,
    thumbs: GalleryThumbBundle?,
    @Suppress("UNUSED_PARAMETER") customHexColors: Map<StickerColor, String>,
    @Suppress("UNUSED_PARAMETER") isFoldExpanded: Boolean,
    isSolving: Boolean,
    onSelectPuzzle: (PuzzleId) -> Unit,
    @Suppress("UNUSED_PARAMETER") onSwitchPuzzleKeepGallery: (PuzzleId) -> Unit,
    onPreviewPattern: (PatternEntry) -> Unit,
    onSolveDirectPattern: (PatternEntry) -> Unit,
    onClose: () -> Unit
) {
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

            // 单页一体滚动内容区（点击空白处取消当前花式选中并收起底栏）
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = clearSelectionInteraction,
                        indication = null,
                        enabled = selectedPattern != null
                    ) { selectedPatternId = null }
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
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

                    // 原版极简杂志分隔标尺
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

                    // 3 列对称呼吸感真 3D 悬浮花式陈列阵（零外框、零步数黑标）
                    val rows = remember(patterns) { patterns.chunked(3) }
                    rows.forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            rowItems.forEach { pattern ->
                                Frameless3DPatternItem(
                                    pattern = pattern,
                                    selected = selectedPattern?.id == pattern.id,
                                    thumbs = thumbs,
                                    onClick = {
                                        selectedPatternId = if (selectedPatternId == pattern.id) null else pattern.id
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            repeat(3 - rowItems.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }

                    // 当底栏浮出时预留底部滚动呼吸空间，防止末行花式被遮挡
                    Spacer(modifier = Modifier.height(if (selectedPattern != null) 128.dp else 24.dp))
                }
            }
        }

        // 静谧浮出双动作条：仅选中花式时从底部平滑浮现，宽屏/折叠屏居中限宽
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
                                contentDesc = "从当前态求解直达「${active.name}」",
                                onClick = {
                                    selectedPatternId = null
                                    onSolveDirectPattern(active)
                                }
                            ) {
                                Text(
                                    text = if (isSolving) "计算中…" else "从当前态直达",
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
