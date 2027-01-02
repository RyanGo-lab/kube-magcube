# P0 扫描稳定性恢复策略与最小增量改造方案（R1）

> 对应根因分析见 [`P0_ROOT_CAUSE_ZH.md`](./P0_ROOT_CAUSE_ZH.md)；研究原型见 [`GuardedLockStateMachine.kt`](../src/test/kotlin/research/p0/GuardedLockStateMachine.kt) 与 [`P0SamplingRegionReproTest.kt`](../src/test/kotlin/research/p0/P0SamplingRegionReproTest.kt)。  
> **原则**：保留现有 YOLO 模型、CameraX 主架构与 UI 视觉语言，优先用零外部依赖的最小增量改造堵住全部高危缺口。

---

## 1. 策略总览（按优先级分层）

| 优先级 | 策略模块 | 解决的根因 | 预期收益（已验证 / 待实机） |
| :--- | :--- | :--- | :--- |
| **P0-1** | **守卫式锁定状态机（`GuardedLockStateMachine`）** | H1（幽灵锁/EMA 拖尾/无 IoU 门控）、H3（陈旧框采色与误「继续」）、F1（墙钟回拨） | 合成回放：移出幽灵帧 -50%、晃动误「继续」-91%、换位重锁 6 帧→1 帧、墙钟回拨 0 卡死 |
| **P0-2** | **单调时钟 + 分析线程异常隔离 + 检测器可重试恢复** | F1 / F2 / F3 / F5（潜在卡死需重开） | 彻底消除单次异常/墙钟跳变/初始化失败导致的永久失效，提供“一键重启扫描器”兜底 |
| **P0-3** | **倾斜/轮廓框防护（比例告警 + 格线合理性闸门）** | H2（14.6s 倾斜侧面污染）、H3（空墙/非魔方内容误采） | 合成验证：空墙得分 `0.00` vs 实魔方 `1.00`，5/5 偏移/轮廓框吸附恢复 IoU `0.89~0.92`（**需实拍标定阈值**） |
| **P0-4** | **CameraX `UseCaseGroup + ViewPort` 视野统一 + 生命周期重同步** | H5（机型差异 16:9 vs 4:3 偏移）、F4（切后台恢复脱节） | 根除不同比例机型上 `±22~30px` 的系统性叠加偏移；恢复后同步重绑 AE/AWB 与曝光 |
| **P0-5** | **轻量环形诊断日志（Field Telemetry Ring Buffer）** | 严重卡死现场取证缺失 | 若真机再现“锁不住/卡死”，一键导出最近 120 帧状态机与耗时轨迹（无图像隐私泄露） |

---

## 2. 核心设计细则

### 2.1 P0-1：守卫式锁定状态机（对现有 `CubeDetectionLockStateMachine` 的 6 处最小增量）

研究原型 [`GuardedLockStateMachine.kt`](../src/test/kotlin/research/p0/GuardedLockStateMachine.kt) 保持纯 Kotlin、零 Android 依赖：

1. **全链路单调时钟 + 倒拨保护**：
   - 调用方统一传 `SystemClock.elapsedRealtime()`（不再传 `System.currentTimeMillis()`）。
   - 状态机内部记录 `lastNowMs`（含 `resetToSearching`），若 `nowMs < lastNowMs` 立即清空冷却与历史，杜绝 F1 死锁。
2. **锁定态按 IoU 门控（终结 EMA 跨越空白拖行）**：
   - 当 `iou(rawDet.uprightBox, smoothedUp) < reacquireIou (0.30)`：
     - 若 `rawDet.confidence >= enterConf (0.50)` → **直接瞬时重捕获（snap）** 并清零 `stableStreak`，不再用 EMA 慢拖 6 帧；
     - 否则 → 视为丢失进入滑行（coasting），**绝不把低置信残边混进 EMA**（消除 `10.6s` 向左缓慢拖漂现象）。
3. **速度自适应平滑（降低跟手滞后）**：
   - 按框中心相对对角线的归一化位移 `disp` 动态调整 `α ∈ [0.35, 0.85]`：静止时 `α≈0.35` 保持稳定防抖，移动时快速升至 `α≈0.85` 将 EMA 理论滞后从 `1.86 帧` 压至 `~0.18 帧`。
4. **显式滑行态（COASTING）与新鲜度标记 `boxFresh`**：
   - 检测丢失后最多滑行 `coastMs = 280ms`（原 `650ms` 过长）；滑行期间 UI 可淡化显示旧框避免闪烁，但 **`boxFresh = false`**：
     - **严禁据此采色**；
     - **严禁推送至 `RollingModeColorFilter`**；
     - **严禁点亮「继续」按钮**。
   - 超过 `280ms` 直接释放回 `SEARCHING` 并清空框。
5. **「继续」闸门 `continueAllowed`**：
   - 仅当 `boxFresh == true` 且最近 `minStableHits = 2` 帧原始检测两两 `IoU >= 0.65` 且未超时（`<= 220ms`）时才允许自动连拍/确认，直接拦截快速晃动与运动模糊帧（合成 `sweep` 场景误继续 `68 → 6`）。
6. **入锁一致性校验**：
   - `SEARCHING → LOCKED` 不仅要求连续 `3` 帧 `conf >= 0.50`，还要求相邻两帧检测框 `IoU >= 0.50`，防止随机跳框误入锁。

> **诚实局限**：在 `sweep` 高频快速晃动下，状态机本身无法消除 TFLite 推理与 CameraX 管线固有的 `1~2 帧` 物理延迟（`ghostFrames` 仍为 `51` vs `52`），必须配合 `continueAllowed` 静止闸门保证运动期间不写入污染色。

### 2.2 P0-2：线程、时钟、检测器与生命周期自愈

1. **分析器异常兜底与看门狗**：
   - `onAnalyzeFrame` 的 `try` 块必须加 `catch (t: Throwable)`，记录最近异常并释放 `imageProxy`，**严禁让单线程 Executor 因未捕获异常静默死亡**。
   - 增设连续异常计数器（如连续 `5` 次推理异常触发一次重建 `CubeDetector`）与「超过 3 秒无新分析帧到达」心跳看门狗，触发自动软重置相机绑定（最多退避重试 2 次，失败则弹出“重启相机/检测器”按钮，无需杀 App 重开）。
2. **检测器延迟重建 & 安全释放**：
   - `detectorError != null` 时在扫描区提供“重试加载模型”按钮（调用重建函数而非只能靠 `DisposableEffect(context)`）。
   - `onDispose` 释放顺序改为：`pausedFlag.set(true)` → `cameraProvider.unbindAll()` → `analysisExecutor.shutdown()` + `awaitTermination(300ms)` → `detector.close()`，避免 native 推理未结束即释放 Interpreter。
3. **单调时钟全替换**：
   - `lastAnalyzeMs`、`lastEvAdjustMsRef`、`stateMachine`、`cooldownUntilMs` 全部统一为 `SystemClock.elapsedRealtime()`。

### 2.3 P0-3：倾斜透视压缩与侧面污染防护（针对 14.6s）

由于 YOLO 仅输出整颗魔方的轴对齐外接框（AABB），无法直接区分“正对正方形”与“倾斜压扁正面 + 侧面条凑成的正方形”，建议采用**两级轻量防线**：

1. **第一级（零算力、立即生效）：边缘行/列色域与暗缝一致性检查 + 倾斜提示**
   - 结合 `ViewToImageMapper` 的 9 格采样结果与外圈暗缝对比：当最外圈某一行/列与内圈的局部缝隙梯度显著不对齐，或外接框宽高比偏离 `[0.85, 1.18]` 且伴随底部/侧边高梯度双边界时，给出轻提示“请正对魔方”并暂缓自动连拍。
2. **第二级（可选研究候选 · 需实拍验证）：局部 3×3 格线吸附（`LatticeRefiner`）**
   - 原型见 [`P0SamplingRegionReproTest.kt`](../src/test/kotlin/research/p0/P0SamplingRegionReproTest.kt) L190–246：在 YOLO 框附近搜索平移/缩放，使 4×4 格线尽量落在低亮度低饱和的魔方黑色/深色缝隙上、同时惩罚格心深色。
   - **合成测试结果**（[`P0_lattice_snap_R1.csv`](../results/P0_lattice_snap_R1.csv)）：空墙得分 `0.000` vs 实魔方 `1.000`；5/5 偏移与轮廓框恢复至 IoU `0.89~0.92`。
   - **重要风险提示（移植前必测）**：无贴纸魔方（如白色/浅色内芯）或强光下缝隙未必是纯黑，不能照搬“暗像素阈值 < 55”，真机上应改为**基于 Sobel 梯度幅值 / 颜色跳变边缘（而非纯黑亮度）**并在实拍帧上校准阈值与耗时（控制在 `< 3ms/帧`）。

### 2.4 P0-4：CameraX 预览与分析帧坐标绝对对齐

- 参照 Android 官方 CameraX Transform 最佳实践：
  - 将 `Preview` 与 `ImageAnalysis` 打包进同一个 `UseCaseGroup`，挂载 `previewView.viewPort`（`UseCaseGroup.Builder().addUseCase(preview).addUseCase(analysis).setViewPort(viewPort).build()`），确保两端在任意机型上**共享同一裁切视野（FOV）**；
  - 可进一步使用 `CoordinateTransform`（`ImageProxyTransformFactory` → `previewView.outputTransform`）替代手工 `FILL_CENTER` 换算，彻底消除设备比例差异。
- `ON_RESUME` 时若 `cameraRef != null`，重新同步 `evStabilizedRef` / `applyInitialNegativeExposure` 以及 `draft.wbLocked` 对应的 Camera2Interop AE/AWB 锁定状态。

### 2.5 P0-5：现场诊断环形日志（用于捕获“必须重开”的真机证据）

在研究/内测构建中维护一个仅占内存 `< 32 KB` 的 120 帧环形缓冲区，仅记录纯数值（不含任何图像或个人数据）：
`elapsedMs, frameSeq, rawConf, rawBox, iouToPrev, lockState, boxFresh, continueAllowed, inferMs, rotationDeg, previewWH, analysisWH, evIdx, wbLocked, lastError`。  
一旦用户再现“锁不住或卡死”，通过隐藏调试入口复制 JSON 摘要，即可在 1 分钟内定位是 F1/F2/F3/F4 还是其他机型驱动问题。
