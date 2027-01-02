# R1 基准测试结果总览（中文）

> **基线**：`main @ 5150b96`（v1.5.1）｜**分支**：`research/color-robustness`  
> **数据区分铁律**：下文严格将「正式基线单测」、「录屏 6 帧实测 / 离线模型探针」、「P0 合成回放诊断」、「P1 合成 A/B 基准」与「P1 实拍基准（当前缺样=0）」分列，绝不混用。

---

## 1. 正式基线回归（未改动任何正式源码）

- 命令：`bash ./gradlew -I research/gradle/maven-mirror.init.gradle --no-daemon :app:testDebugUnitTest`
- 结果：**BUILD SUCCESSFUL**（全部 6 个正式单测类通过：`PatternCatalogVerificationTest`、`Round3FeaturesTest`、`CameraAndLabAuditTest`、`Coexist15RegressionTest`、`CubeDetectorAndRound2Test`、`SolverVerificationTest`）。

---

## 2. P0 基准结果

### 2.1 几何一致性与视野错配（`P0GeometryConsistencyTest`）

| 测试项 | 覆盖规模 | 结果 | 产物 |
| :--- | :--- | :--- | :--- |
| `G1` upright→view→raw 往返 | 4 旋转 × 4 分辨率 × 4 视图 = 12,800 点 | 最大误差 **`0.000 px`**（PASSED） | 日志 |
| `G2` image↔view 互逆 | 6,400 点 | 最大误差 **`0.0002 px`**（PASSED） | 日志 |
| `G3` YOLO letterbox 逆变换 | 3,200 框 | 最大误差 **`0.0002 px`**（PASSED） | 日志 |
| `G4` Preview vs Analysis 宽高比错配 | 4:3 vs 16:9（距中心 `±0.3 viewH`） | 系统性叠加偏差 **`±22.5 ~ ±30.0 px`**（0.26~0.35 格） | [`P0_aspect_mismatch_R1.csv`](../results/P0_aspect_mismatch_R1.csv) |
| `G5` YOLO 归一化输出假设校验 | 0..1 vs 0..320 像素尺度 | 归一化正常检出，像素尺度返回 `null`（PASSED） | 日志 |

### 2.2 离线 TFLite 墙面假阳性探针（`yolo_probe.py`）

- 产物：[`yolo_probe_R1.json`](../results/yolo_probe_R1.json)
- 覆盖：6 种合成墙面（纯白/暖灰/暗墙，各含/不含纹理线）+ 6 张实拍无叠加框墙面裁片
- 结果：全部 12 组 **`max_conf = 0.000`**（`n>=0.25 = 0`）→ 排除纯白墙误检假阳性。

### 2.3 锁定状态机逐帧回放（`P0LockReplayTest` · 合成世界模型）

产物：[`P0_lock_replay_R1.csv`](../results/P0_lock_replay_R1.csv)（延迟=2 帧，抖动=3px）：

| 场景 | FPS | 指标 | `baseline (v1.5.1)` | `guarded (proto)` | 变化说明 |
| :--- | :---: | :--- | :---: | :---: | :--- |
| **exit（快速移出画面）** | 12 | ghostFrames / badContinue / meanIoU | 16 / 17 / 0.518 | **8 / 3 / 0.717** | 幽灵帧 -50%，误继续 -82%，IoU +0.199 |
| **enter（快速移入画面）** | 12 | ghostFrames / badContinue / meanIoU | 5 / 5 / 0.813 | **3 / 0 / 0.891** | 误继续清零，IoU +0.078 |
| **sweep（手持高频晃动）** | 12 | ghostFrames / badContinue / meanIoU | 52 / 68 / 0.361 | **51 / 6 / 0.387** | 误继续 **-91%**；幽灵帧仅降 1（受 2 帧物理延迟限制） |
| **relock（换位置 IoU=0）** | 12 | ghostFrames / badContinue / meanIoU | 7 / 7 / 0.858 | **2 / 2 / 0.948** | 告别 6 帧(~498ms)拖拽，瞬时重捕获 |
| **exit（慢机场景）** | 6 | ghostFrames / badContinue / meanIoU | 12 / 13 / 0.590 | **8 / 3 / 0.717** | 慢机下同样显著收敛 |
| **墙钟回拨 `-60s`** | 12 | 冷却后 10 帧内能否重锁 | **false（永久卡死）** | **true（立即恢复）** | 单调时钟 + 倒拨清冷却生效 |

- 理论对照：`emaSteadyStateLagMatchesTheory` 实测滞后 `37.14 px` = 理论 `v(1−α)/α = 1.86 帧`（α=0.35）；远距离重锁拖拽基线耗时 `6 帧 (~498ms)`。

### 2.4 局部采色误判复现与格线吸附原型（`P0SamplingRegionReproTest` · 合成渲染）

- [`P0_sampling_repro_R1.csv`](../results/P0_sampling_repro_R1.csv)：
  - 绿面右偏 `+0.50 cell` 仍在 `12%` 内缩保护内（`GGGGGGGGG`）；偏移 `+0.75 cell` 与 `+1.40 cell (10.2s)` 精确复现 **`GGWGGWGGW`**；
  - 黄面右偏 `+0.28w (19.2s)` 精确复现 **`YYWYYWYYW`**；
  - 黄面按 `14.6s` 实测倾斜透视比例（正面 `150×95` + 下方侧面 `55px` = `150×150` 轮廓框）精确复现底行 **`YYYYYYBWR`**（蓝/白/红）。
- [`P0_lattice_snap_R1.csv`](../results/P0_lattice_snap_R1.csv)（**仅合成验证，未在实拍帧验证**）：
  - 空墙得分 `0.000` vs 实魔方 `1.000`；5/5 偏移与轮廓起始框恢复至 IoU `0.89~0.92`。

---

## 3. P1 红橙 A/B 基准结果

### 3.1 合成数据基准（`SYNTHETIC_ONLY`｜[`P1_synthetic_R1.csv`](../results/P1_synthetic_R1.csv)）

- 基线一致性校验：`parityWithFormalAuditScannedCube` = **110 / 110（100%）**与正式 `LabColorResolver.auditScannedCube` 完全一致。
- 总规模：11 种工况 × 200 次随机合法打乱 = **2,200 盘（118,800 格，含 35,200 颗非中心 R/O 格）**。

| 工况分组 | 指标（整盘全对率 / R-O 终审误判率 / 假合法率） | `Baseline_Formal` | `CandB_OKLCh` | `CandC_VonKries` | `CandD_CornerChirality` | `Combo_C_plus_D` |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: |
| **C1~C6 常规至困难魔方** | 整盘全对率（最低工况） | **100.0%** | 99.5% | **100.0%** | **100.0%** | **100.0%** |
| **C7~C8 随机压力/AWB漂移** | 整盘全对率（L2 R-O 误判率） | **100.0%** (0.19~0.38%) | 98.0~99.5% (1.25~1.38%) | **100.0%** (0.06~0.13%) | **100.0%** (**0.00%**) | **100.0%** (0.00%) |
| **C9 整格漫反射面纱** | 全对 / R-O 误判 / 假合法 | 83.0% / 5.25% / 7.0% | 77.5% / 5.69% / 4.5% | 81.5% / 6.31% / 6.5% | **98.0% / 0.50% / 2.0%** | 97.5% / 0.63% / 2.5% |
| **C10 红橙中心单点偏置** | 全对 / R-O 误判 / 假合法 | 67.0% / 10.38% / 9.0% | 46.0% / 15.88% / 10.0% | 88.5% / 3.13% / 2.5% | **100.0% / 0.00% / 0.0%** | **100.0% / 0.00% / 0.0%** |
| **C11 复合极限工况** | 全对 / R-O 误判 / 假合法 | 48.0% / 21.44% / 12.0% | 44.0% / 20.13% / 12.0% | 63.5% / 11.50% / 13.0% | **97.0% / 0.75% / 3.0%** | **98.5% / 0.38% / 1.5%** |

### 3.2 实拍数据基准（`REAL_CAPTURE`）

- **当前状态：SKIPPED（实拍红橙样本 = 0）**。
- 测试入口：`P1BenchmarkTest.realCaptureDatasetBenchmarkIfPresent`（通过 `Assume.assumeTrue` 显式跳过）。
- 补样到位后复跑命令：
  ```bash
  RESEARCH_USE_MIRROR=1 RESEARCH_OFFLINE=1 bash research/run_research.sh 'research.p1.P1BenchmarkTest'
  ```
