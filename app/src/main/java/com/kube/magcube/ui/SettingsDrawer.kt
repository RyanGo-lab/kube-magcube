package com.kube.magcube.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kube.magcube.core.audio.AudioMode
import com.kube.magcube.render.FinishMode
import com.kube.magcube.render.FoldLayoutMode
import com.kube.magcube.render.RenderQuality
import com.kube.magcube.ui.components.CloseGlyph
import com.kube.magcube.ui.components.KiriIconChamferButton
import com.kube.magcube.ui.theme.KiriColors

/**
 * 右侧滑出设置抽屉（1:1 复刻 kiri_real_2.html 核心配置项）。
 */
@Composable
fun SettingsDrawer(
    state: MagCubeUiState,
    onSelectFinish: (FinishMode) -> Unit,
    onSelectQuality: (RenderQuality) -> Unit,
    onSelectFoldLayout: (FoldLayoutMode) -> Unit,
    onSelectAudio: (AudioMode) -> Unit,
    onSelectSpeed: (PlaySpeed) -> Unit,
    onToggleBeginnerMode: () -> Unit,
    onSelectBeginnerSpeed: (BeginnerSpeed) -> Unit,
    onToggleLayerSwipe: () -> Unit,
    onToggleAutoCam: () -> Unit,
    onOpenColorConfig: () -> Unit,
    onDismiss: () -> Unit
) {
    Box(modifier = Modifier.fillMaxSize()) {
        // 遮罩层
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(KiriColors.BackdropScrim)
                .clickable(onClick = onDismiss)
        )

        // 右侧抽屉本体
        Row(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(336.dp)
                .background(KiriColors.Canvas)
        ) {
            Box(modifier = Modifier.fillMaxHeight().width(2.dp).background(KiriColors.Ink))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .safeDrawingPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp)
                        .padding(start = 18.dp, end = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "设置 · CONFIG",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 2.sp,
                        color = KiriColors.Ink
                    )
                    KiriIconChamferButton(contentDesc = "关闭设置", onClick = onDismiss) {
                        CloseGlyph()
                    }
                }
                Box(modifier = Modifier.fillMaxWidth().height(2.dp).background(KiriColors.Ink))

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    SettingSection("外观涂装 · FINISH") {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FinishMode.entries.forEach { mode ->
                                ConfigOptionButton(
                                    label = mode.label,
                                    active = state.finishMode == mode,
                                    onClick = { onSelectFinish(mode) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    SettingSection("渲染画质 · RESOLUTION") {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            RenderQuality.entries.forEach { q ->
                                ConfigOptionButton(
                                    label = q.label,
                                    active = state.renderQuality == q,
                                    onClick = { onSelectQuality(q) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    SettingSection("折叠屏展开布局 · FOLD LAYOUT") {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FoldLayoutMode.entries.forEach { fl ->
                                ConfigOptionButton(
                                    label = fl.label,
                                    active = state.foldLayoutMode == fl,
                                    onClick = { onSelectFoldLayout(fl) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    SettingSection("潮玩打击声学 · AUDIO") {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AudioMode.entries.forEach { am ->
                                ConfigOptionButton(
                                    label = am.label,
                                    active = state.audioMode == am,
                                    onClick = { onSelectAudio(am) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    SettingSection("演播节奏 · SPEED") {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PlaySpeed.entries.forEach { sp ->
                                ConfigOptionButton(
                                    label = sp.label,
                                    active = !state.beginnerMode && state.playSpeed == sp,
                                    onClick = { onSelectSpeed(sp) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    // 新手模式（高 / 中 / 低三档速，拧动与镜头/翻面旋转 100% 同步放慢）
                    SettingSection("新手模式 · BEGINNER PACE") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(2.dp, KiriColors.Ink)
                                    .background(KiriColors.White)
                                    .clickable(role = Role.Switch, onClick = onToggleBeginnerMode)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                    Text(
                                        text = "新手模式",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Black,
                                        color = KiriColors.Ink
                                    )
                                    Text(
                                        text = if (state.beginnerMode) "拧动与镜头/翻面旋转同步放慢" else "开启后默认低速，看清每一步去向",
                                        fontSize = 10.sp,
                                        color = KiriColors.InkSub,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .width(46.dp)
                                        .height(26.dp)
                                        .border(2.dp, KiriColors.Ink)
                                        .background(if (state.beginnerMode) KiriColors.Crimson else KiriColors.SwitchOffBg)
                                        .padding(2.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .offset(x = if (state.beginnerMode) 20.dp else 0.dp)
                                            .size(18.dp)
                                            .background(KiriColors.White)
                                            .border(2.dp, KiriColors.Ink)
                                    )
                                }
                            }

                            if (state.beginnerMode) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    BeginnerSpeed.entries.forEach { bs ->
                                        ConfigOptionButton(
                                            label = bs.label,
                                            active = state.beginnerSpeed == bs,
                                            onClick = { onSelectBeginnerSpeed(bs) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                                val curBs = state.beginnerSpeed
                                Text(
                                    text = "90° ${curBs.turn90Ms.toInt()}ms · 180° ${curBs.turn180Ms.toInt()}ms · 镜头/翻面 ${curBs.cameraRotMs.toInt()}ms",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = KiriColors.InkSub
                                )
                            }
                        }
                    }

                    // 主舞台手指搓层物理硬隔离开关（紧贴新手模式设置卡片正下方）
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(2.dp, KiriColors.Ink)
                            .background(KiriColors.White)
                            .clickable(role = Role.Switch, onClick = onToggleLayerSwipe)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                text = "主舞台手指搓层",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Black,
                                color = KiriColors.Ink
                            )
                            Text(
                                text = "自由态直划拧动正方体各层（关闭后仅转视角）",
                                fontSize = 10.sp,
                                color = KiriColors.InkSub,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Box(
                            modifier = Modifier
                                .width(46.dp)
                                .height(26.dp)
                                .border(2.dp, KiriColors.Ink)
                                .background(if (state.layerSwipeEnabled) KiriColors.Crimson else KiriColors.SwitchOffBg)
                                .padding(2.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Box(
                                modifier = Modifier
                                    .offset(x = if (state.layerSwipeEnabled) 20.dp else 0.dp)
                                    .size(18.dp)
                                    .background(KiriColors.White)
                                    .border(2.dp, KiriColors.Ink)
                            )
                        }
                    }

                    // 镜头自动跟转开关
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(2.dp, KiriColors.Ink)
                            .background(KiriColors.White)
                            .clickable(role = Role.Switch, onClick = onToggleAutoCam)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                text = "镜头自动跟转",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Black,
                                color = KiriColors.Ink
                            )
                            Text(
                                text = "旋转背面层时自动切至最佳视角",
                                fontSize = 10.sp,
                                color = KiriColors.InkSub,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Box(
                            modifier = Modifier
                                .width(46.dp)
                                .height(26.dp)
                                .border(2.dp, KiriColors.Ink)
                                .background(if (state.autoCam) KiriColors.Crimson else KiriColors.SwitchOffBg)
                                .padding(2.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Box(
                                modifier = Modifier
                                    .offset(x = if (state.autoCam) 20.dp else 0.dp)
                                    .size(18.dp)
                                    .background(KiriColors.White)
                                    .border(2.dp, KiriColors.Ink)
                            )
                        }
                    }

                    // 配置颜色与相机实拍吸色校准入口（收纳于设置抽屉，不污染主页面）
                    SettingSection("配色与吸色校准 · COLOR PALETTE") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(2.dp, KiriColors.Ink)
                                .background(KiriColors.White)
                                .clickable(role = Role.Button, onClick = onOpenColorConfig)
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "配置颜色 / 实拍 6 面吸色校准",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Black,
                                    color = KiriColors.Ink
                                )
                                Text(
                                    text = if (state.colorConfig.isCameraCalibrated) "已启用实拍环境光 CIE Lab 校准" else "标准赛级 6 色 · 点击可相机实拍校准",
                                    fontSize = 10.sp,
                                    color = KiriColors.InkSub,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = "配置",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Black,
                                color = KiriColors.Crimson
                            )
                        }
                    }

                    // 离线求解引擎状态标识
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.5.dp, KiriColors.DividerLine)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "OFFLINE SOLVER · MIN2PHASE",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Black,
                            color = KiriColors.InkSub
                        )
                        Text(
                            text = if (state.solverTablesReady) "READY" else "INIT...",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Black,
                            color = if (state.solverTablesReady) KiriColors.Ink else KiriColors.Crimson
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 1.sp,
            color = KiriColors.InkSub
        )
        content()
    }
}

@Composable
private fun ConfigOptionButton(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(44.dp)
            .border(2.dp, KiriColors.Ink)
            .background(if (active) KiriColors.Ink else KiriColors.White)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.ExtraBold,
            color = if (active) KiriColors.White else KiriColors.Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
