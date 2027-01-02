# 可移植最小增量实施方案（PORTING PLAN · R1）

> **当前边界**：本轮仅完成隔离研究与验证，**不动正式源码、不合并 `main`、不发 APK**。本方案作为下一轮正式合入的逐文件施工图，每一步都可独立评审、独立单测、独立回滚。

---

## 阶段一：P0 扫描稳定性最小增量移植（可立即可进入研发排期）

| 步骤 | 目标正式文件 | 改动摘要 | 风险 / 回滚 | 依赖许可 |
| :--- | :--- | :--- | :--- | :--- |
| **Step 1.1** | `app/src/main/java/com/kube/magcube/camera/CubeDetector.kt` | 将研究原型 [`GuardedLockStateMachine.kt`](../src/test/kotlin/research/p0/GuardedLockStateMachine.kt) 的 6 处增量逻辑合入 `CubeDetectionLockStateMachine`（或新增字段 `boxFresh`、`continueAllowed`、`coasting` 到 `DetectionLockSnapshot`）：<br>1. 倒拨时间保护（含 `resetToSearching`）；<br>2. 锁定态 `IoU < 0.30` 门控（高置信瞬时重捕，低置信进入 coasting）；<br>3. 速度自适应 `α ∈ [0.35, 0.85]`；<br>4. 滑行上限 `280ms`；<br>5. 入锁连续帧 `IoU ≥ 0.50` 一致性；<br>6. `continueAllowed` 需新鲜 + 连续 2 帧静止 `IoU ≥ 0.65`。 | 低风险；同步更新 `CubeDetectorAndRound2Test` 既有滞后用例参数（原 `650ms` 需对齐新契约） | 自研，零外部依赖 |
| **Step 1.2** | `app/src/main/java/com/kube/magcube/ui/input/CameraScanPane.kt` | 1. 全文件时间源从 `System.currentTimeMillis()` 替换为 `SystemClock.elapsedRealtime()`（L305, L447, L530, L559 等）；<br>2. 采色与 `modeFilter.pushFrame` 仅在 `snap.boxFresh == true` 时执行；滑行态 `coasting == true` 时淡化虚线框、不更新 `visibleScan`、禁用 `canContinue`；<br>3. `onAnalyzeFrame` 加 `catch (t: Throwable)` 兜底、连续错误计数触发检测器重建，以及 3s 无帧到达心跳自愈；<br>4. `detectorError != null` 展示“重试初始化”按钮；<br>5. `onDispose` 严格按 `unbindAll → shutdown + awaitTermination(300ms) → detector.close()` 顺序释放；<br>6. `ON_RESUME` 重同步曝光与 `draft.wbLocked` 对应的 Camera2Interop AE/AWB 状态。 | 中低风险；不改动现有 UI 视觉样式，仅在滑行/出错时调整交互可用性 | AndroidX / 标准 SDK |
| **Step 1.3** | `app/src/main/java/com/kube/magcube/ui/input/CameraScanPane.kt`（`CameraXCompatPreview`） | 使用 `UseCaseGroup.Builder().addUseCase(preview).addUseCase(analysis).setViewPort(previewView.viewPort).build()` 绑定相机，确保所有机型上 Preview 与 Analysis FOV 一致；必要时用 `CoordinateTransform` 校验/替代手工换算。 | 低风险；需在 4:3 与 16:9/20:9 机型真机回归 T-P0-08 | AndroidX CameraX（项目已内置） |
| **Step 1.4** | `app/src/main/java/com/kube/magcube/camera/CameraScanEngine.kt`（可选增强） | 针对 14.6s 倾斜轮廓框：先落地轻量级外圈异常/宽高比提示（“请正对魔方”）；`LatticeRefiner` 格线吸附**暂不直接合入正式版**，需先改用梯度边缘（兼容白/无贴纸内芯）并在实拍视频帧上测速与校准后再决定是否启用。 | 可独立开关（Feature Flag），默认先仅启用轻提示 | 自研 |
| **Step 1.5** | 调试埋点（仅 Debug / 内测构建） | 接入 120 帧纯数值环形日志缓冲区（`< 32KB`），用于在用户侧若再现“锁不住/卡死”时秒级取证，无图像隐私风险。 | 零影响正式包性能 | 自研 |

---

## 阶段二：P1 红橙鲁棒性移植（**门禁：必须先完成 ≥24 盘实拍补采验证**）

> **移植前前置条件**：
> 1. 若用户后续补传了附件 `ALGORITHM_PORTING_GUIDE.md`，先对照该指南核对是否已有冲突约定或待合并条款；
> 2. 必须补采真实红橙扫描 CSV 并通过 [`P1BenchmarkTest.realCaptureDatasetBenchmarkIfPresent`](../src/test/kotlin/research/p1/P1BenchmarkTest.kt) 验收，严禁仅凭合成指标直接发版。

| 步骤 | 目标正式文件 | 改动摘要 | 风险 / 边界 | 许可合规 |
| :--- | :--- | :--- | :--- | :--- |
| **Step 2.1（推荐主方案）** | `app/src/main/java/com/kube/magcube/camera/LabColorResolver.kt` | 在 `auditScannedCube` 的 L2 分配之后、L3 之前（仅限 `puzzleId == PuzzleId.CUBE_3X3`，且可扩展至 `CUBE_2X2` / `VOID_3X3`），合入 [`P1Candidates.kt`](../src/test/kotlin/research/p1/P1Candidates.kt) 的 **角块右手手性 R/O 锚定 + 多锚点原型精修（`CandD_CornerChirality`）**：<br>1. 从初版 L2 中筛出 `{W,Y}` 与 `{G,B}` 裕度均 `≥ minNonWarmMargin (3.5)` 的角块；<br>2. 用外法线叉积确定该角块 R/O 真值（上限 4R + 4O）；<br>3. 对违背手性的暖色加软惩罚 `+38.0`；<br>4. 合并「中心(1.5) + 手性锚定角块(1.0)」重算 $\mu_R, \mu_O$，65/35 混合更新自由暖色棱块代价，重跑一次 `solveQuantityConservedAssignment`（增量耗时 `< 0.2ms`）。 | 边界清晰：仅在 3×3 标准右手配色生效；低裕度时自动退回原 L2，不破坏现有 L1/L2/L3/L4 架构与已有 100% 正常场景。 | 独立数学实现（受 MIT `rubiks-color-resolver` 块拓扑思想启发，零复制代码） |
| **Step 2.2（待实拍定夺）** | `app/src/main/java/com/kube/magcube/camera/ColorScience.kt` / `LabColorResolver.kt` | 仅当实拍基准证明强暖光下 `Combo_C_plus_D` 明显优于单 `CandD` 且无反光面纱回退时，再合入纯全局线性 Von Kries 色适应（白中心 + Shades-of-Gray $p=6$）。**严禁**加入按硬编码参考色板逐面硬拉亮度。 | 中风险（C9 加性面纱略有波动）；作为次级可选 | 独立数学实现（参考 BSD-3 `colour-science` 公开公式） |
| **Step 2.3（不移植）** | — | **不移植 `CandB_OKLCh`**：合成压测未超过现有 CIE Lab `weightedColorCost`，无需替换代价函数。 | — | — |

---

## 许可与合规清单

- 本轮所有研究代码均为本仓库内从零独立编写的纯 Kotlin / Python 代码，**未复制任何第三方源码文件**。
- 调研参考的开源项目许可核验：
  - `dwalton76/rubiks-color-resolver`：MIT（合规）
  - `dwalton76/rubiks-cube-tracker`：MIT（合规）
  - `thx2an/rubik-tutor`：MIT（合规）
  - `kkoomen/qbr`：MIT（合规）
  - `Björn Ottosson OKLab`：MIT / Public Domain（合规）
  - `colour-science/colour`：BSD-3-Clause（合规）
  - `CubeLabsNZ/CubeCV`：无许可证（**已排除，未使用**）
- 私有素材保护：`research/.gitignore` 已阻断 `private/`、`*.mp4`、`*.jpg`、`*.png`、`ALGORITHM_PORTING_GUIDE*`、`SVID_*` 入库。
