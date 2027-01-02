# P0 扫描稳定性根因分析（R1 接力）

> **基线**：`main @ 5150b96`（v1.5.1）｜**研究分支**：`research/color-robustness`  
> **数据边界声明（重要）**：本轮附件 `ALGORITHM_PORTING_GUIDE.md` 与原始 MP4 录屏均未能到达远端工作区（截图提示 `MP4 file uploads are not currently supported in remote mode`），工作区仅收到 2 张录屏抽帧拼图（共 6 帧：`10.2s / 10.6s / 12.0s / 14.6s / 19.2s / 20.0s`）及 1 张报错截图。**严重卡死（需退出重开）场景未被这 6 帧捕获，因此本文对严重卡死仅列出代码级候选根因与验证方法，不提前下定论。** 所有私有图片均未提交至仓库。

---

## 1. 录屏逐帧取证（基于 6 帧拼图，取景区尺寸 ≈ 341×300 px）

数据来源：人工逐像素复核 + [`frame_geometry_R1.json`](../results/frame_geometry_R1.json)（注：`frame_geometry.py` 自动黄面掩膜在 `19.2s / 20.0s` 受橙色网格叠加干扰，该两帧以人工标定值为准）。

| 时间戳 | 画面现象 | 橙色框(px) | 可见魔方面(px) | 中心偏差 / IoU | 3D 预览误判 | 关键证据解读 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **10.2s** | 绿面快速移向左侧（伴随运动模糊），橙色 LOCKED 框滞留在白墙上 | `56..172, 86..202` (`116×116`) | `27..91, 117..195` (`64×78`) | 偏右 `+55px` (`+1.42` 格宽) / IoU=`0.174` / 框内魔方面仅 `16.2%` | 右列及多格变白 | 典型“幽灵锁/拖尾锁”：框尺寸(`116px`)仍保留先前近距大小且滞留在白墙，采色直接落白墙 |
| **10.6s** | 魔方几乎移出画面左缘，框仍处于 LOCKED 停在空墙 | `42..148, 96..202` (`106×106`) | `5..56, 160..242` (`51×82`) | 偏右 `+64.5px` (`+1.83` 格宽) / IoU=`0.040` / 框内面仅 `3.8%` | 大面积白 + 1 格红（手/红侧面） | 相比 10.2s，框缓慢向左微移(`56→42`)且略缩(`116→106`)，高度吻合 **EMA(α=0.35) 被低置信残边/滞留 650ms 机制拖住** |
| **12.0s** | 绿面静止正对镜头 | `16..101, 94..179` (`85×85`) | `8..97, 97..175` (`89×78`) | 偏 `+6.0px, +0.5px` / IoU=`0.805` | 正常 | **静止时框与魔方高度对齐 → 排除本机静态坐标映射错误为主因** |
| **14.6s** | 黄面明显后仰倾斜，下方露出蓝/白/红侧面条 | `17..100, 42..118` (`83×76`) | `24..97, 42..88` (`73×46`, 纵横比 `0.63`) | 偏下 `+15.0px` / IoU=`0.532` | 底行误判为蓝/白/红 | **透视压缩 + 轮廓框陷阱**：正面被压扁至 `46px` 高，加上下方侧面条后整体轮廓恰近 `1:1` 正方形(`83×76`)，`cropToAspect(1f)` 不裁切，底行采色直落侧面 |
| **19.2s** | 黄面移动中，框滞后偏右约 `28%` 框宽、偏下约 `15px` | `94..187, 46..107` | 人工标定左偏约 `26px` | 右移约 `0.84` 格宽 | 右列/右上误判白 | 尺寸正确但位置滞后，右列越过 `12%` 内缩保护边界落到白墙 |
| **20.0s** | 黄面静止对正 | `69..160, 42..109` | 人工标定与框基本对齐 | 对齐 | 全黄正确 | 再次印证“静态对齐正常、动态滞后与倾斜轮廓才是偏移来源” |

---

## 2. 假设分级与证据闭环（H1 ~ H5）

### H1（强证据 · 主因）：锁定态粘性过大 + EMA 慢速拖尾 + 无 IoU 门控 + 滑行态仍开放采色与「继续」
- **代码位置**：
  - `CubeDetectionLockStateMachine`（`app/src/main/java/com/kube/magcube/camera/CubeDetector.kt`）：实参 `enterConf=0.50f, exitConf=0.25f, requiredHits=3, exitHoldMs=650L, emaAlpha=0.35f`（注：代码注释写的是 `0.35 / 300ms`，与实际参数 `0.25 / 650ms` 不一致）。
  - `CameraScanPane.kt` L484–595：只要 `snap.state == LOCKED`，无论本帧 `rawDet` 是否为空、是否低置信、是否与旧框大幅脱节，都**继续使用陈旧的 `smoothedUprightBox` 采色并更新 3D 实时预览**；同时 `canContinue = isLocked`（L370），允许在幽灵锁状态下直接写入污染颜色。
- **数学与实验复现**：
  1. **EMA 稳态滞后**：`P0LockReplayTest.emaSteadyStateLagMatchesTheory` 验证当目标以速度 `v` 移动时，α=0.35 的指数平滑必然产生 `v(1−α)/α ≈ 1.86 帧` 的纯算法滞后（`20 px/帧` 下滞后 `37.14 px`），再叠加推理与流水线延迟（1~2 帧），总滞后可达 3~4 帧，直接解释 `10.2s` 与 `19.2s`。
  2. **无 IoU 门控的拖拽重捕获**：`P0LockReplayTest.baselineDragTimeToReacquireFarDetection` 验证当魔方换手/跳变到 IoU=0 的新位置时，即使新检测置信度 `0.90`，基线仍用 EMA 把旧框在空白区域缓慢拖行 **6 帧（~498 ms @12fps）**，中间产生 5 帧高污染幽灵框。
  3. **采色复现**：`P0SamplingRegionReproTest`（[`P0_sampling_repro_R1.csv`](../results/P0_sampling_repro_R1.csv)）调用**正式** `ViewToImageMapper.buildCellBasesFromUprightBox` + `CellPixelSampler` + `LabColorResolver.classifyFaceWithLiveCenter` 验证：`12%` 内缩的几何容错边界约 `0.74` 格宽；偏移 `+0.75` 格或实测 `+1.40` 格(`10.2s`)、`+0.28w`(`19.2s`) 时，右列 `[2, 5, 8]` 精确变成 **`W`（白）**（`GGWGGWGGW` / `YYWYYWYYW`）。

### H2（强证据 · 主因）：YOLO 魔方轮廓框 + 倾斜透视压缩 → 1:1 裁剪失效并把侧面采进正面
- **代码位置**：`ViewToImageMapper.buildCellBasesFromUprightBox`（`CameraScanEngine.kt`）假设输入 `uprightBox` 紧贴正面，执行 `cropToAspect(1.0f)` + `insetByFraction(0.12f)` 均匀 3×3 网格划分。
- **关键机制发现（实验修正）**：
  - 本轮实验发现，若正面未透视压缩（`150×150` + 下方 `44px` 侧面 → 竖长框 `150×194`），`cropToAspect(1.0f)` 的上下对称裁切反而能保住全黄（`YYYYYYYYY`）。
  - **真正触发 `14.6s` 故障的条件是倾斜带来的透视压缩**：按 `14.6s` 实测纵横比 `46/73 = 0.63` 构造 `150×95` 压缩黄面 + `55px` 蓝/白/红侧面条时，YOLO 检测到的魔方总轮廓恰为 `150×150` 正方形，`cropToAspect(1.0f)` **完全不裁切**，底行采色中心落入侧面条内 `18px`，正式采色代码精确复现 **`YYYYYYBWR`（底行蓝/白/红）**！

### H3（中强证据 · 放大器）：缺乏「框新鲜度 + 内容合理性 + 静止度」三道闸门
- `CameraScanPane.kt` 未区分“本帧有高置信一致检测”与“丢失后 650ms 滑行保持”，也未校验框内像素是否真的像魔方（如格缝结构/色块方差），导致幽灵框直接污染 `RollingModeColorFilter` 与 `visibleScan`，并允许用户点「继续」。

### H4（已排除 / 极低概率）：空墙面触发 YOLO 假阳性检测
- **离线模型探针证据**（[`yolo_probe_R1.json`](../results/yolo_probe_R1.json)）：直接用正式 `app/src/main/assets/models/cube_detector.tflite`（输入 `[1,320,320,3] float32`，输出 `[1,2100,5]` 归一化 `0..1`）测试 6 种合成白/暖灰/暗墙（含纹理线）及 6 张实拍无叠加框墙面裁片，全部得到 **`max_conf = 0.000`（`n>=0.25 = 0`）**。
- *方法学附注*：若把带烧录橙色 3×3 叠加网格的整张截屏送入模型，会出现 `conf≈0.59` 的检出，但这仅是截屏 UI 网格污染探针的伪影，不代表真实相机输入（相机帧不含 UI 叠加层）。

### H5（已降级为“设备相关风险”，非本机录屏主因）：CameraX 静态几何映射 & Preview/Analysis 视野差异
- **静态映射自洽性已证清**：`P0GeometryConsistencyTest` 的 `G1 / G2 / G3 / G5` 跨 4 种旋转（`0/90/180/270°`）、4 种原始分辨率、4 种视图尺寸做 12,800 次往返检验，最大误差 **`≤ 0.0002 px`**；结合 `12.0s` 静止对齐 IoU=`0.805`，确认现有数学公式本身无 Bug。
- **潜在设备风险（`G4` 量化）**：`CameraScanPane.kt` 分别用默认 `Preview.Builder()` 与 `ImageAnalysis.Builder()` 绑定，**未使用 `UseCaseGroup + ViewPort` 或 `CoordinateTransform`**。[`P0_aspect_mismatch_R1.csv`](../results/P0_aspect_mismatch_R1.csv) 量化显示：若某机型 Preview 选到 `16:9` 而 Analysis 选到 `4:3`，魔方位于距画面中心 `±0.3 viewH` 时，叠加框会出现 **`±22.5 ~ ±30.0 px`（0.26~0.35 格）** 的系统性偏差。

---

## 3. “严重时必须退出软件重开”的候选卡死根因（未实证，需真机日志定性）

因 6 帧素材未覆盖严重卡死现场，以下仅列代码审计发现的 **5 个高危候选机制**，需通过埋点/真机复现确认具体触发项：

| 编号 | 位置 | 机制描述 | 是否已有单测复现 | 严重度 |
| :--- | :--- | :--- | :--- | :--- |
| **F1** | `CameraScanPane.kt` L447, L305, `CubeDetector.kt` `cooldownUntilMs` | 全链路节流阀（`now - lastAnalyzeMs < 45`）与状态机冷却期（`cooldownUntilMs`）均使用 **墙钟 `System.currentTimeMillis()`** 而非单调时钟 `SystemClock.elapsedRealtime()`。若系统 NTP/自动时区校时导致墙钟回拨 Δt，分析帧将被整段丢弃或状态机死锁在 `SEARCHING` 达 Δt 之久，表现与“彻底锁不住、必须重开”完全一致。 | **已单测复现**（`P0LockReplayTest.wallClockBackwardJumpStallsBaselineCooldownButGuardedRecovers`） | 高 |
| **F2** | `CameraScanPane.kt` L262–268, L460 | `CubeDetector(context)` 仅在 `DisposableEffect(context)` 初始化一次；若因低内存/NNAPI/TFLite 偶发失败，`detectorRef` 永远为 `null` 且无重试按钮，分析回调 L460 永久提前 `return`，用户只能杀进程重开。 | 代码静态确认 | 高 |
| **F3** | `CameraScanPane.kt` L455–612 | `onAnalyzeFrame` 的 `try { ... } finally { imageProxy.close() }` **缺少 `catch`**，且 `analysisExecutor` 单线程未设 `UncaughtExceptionHandler`。一旦 TFLite/采样/缓冲区步幅异常抛出，分析线程静默终止或进程崩溃，表现为预览还在动但检测框彻底死掉。 | 代码静态确认 | 高 |
| **F4** | `CameraScanPane.kt` L277–301, L442–445 | `ON_PAUSE → ON_RESUME` 恢复时仅把 `pausedFlag` 置 `false`，未校验 CameraX 绑定是否仍活跃、未重设 `draft.wbLocked` 对应的 Camera2Interop AE/AWB 锁定与曝光补偿，可能导致切后台回来后锁定态/曝光状态与 UI 脱节。 | 代码静态确认（待真机实测） | 中 |
| **F5** | `CameraScanPane.kt` L269–274 | `onDispose` 调用 `analysisExecutor.shutdownNow()` 后立刻 `detectorRef.getAndSet(null)?.close()`；若最后一帧仍在 TFLite native 推理中，存在 native 并发释放竞态风险（低概率闪退/卡死）。 | 代码静态确认（待真机压测） | 中 |

*已排查并降级为低风险*：`pressedScan` 均有 `finally`/取消清理路径；`imageProxy` 在正常路径和 `finally` 均有 `close()`，不易出现常规队列耗尽。
