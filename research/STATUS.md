# STATUS — 磁方 KUBE 专项研究 R1 接力状态

> **最后更新**：2027-01-02｜**当前阶段**：R1 专项研究全部完成（已止步，未合并 `main`，未发布 APK）  
> **基线提交**：`main @ 5150b96`（v1.5.1）｜**研究分支**：`research/color-robustness`（已推送至 `origin/research/color-robustness`）  
> **边界自检**：正式源码（`app/src/main`）、模型、UI、签名、正式构建文件 **零改动**；所有研究代码与结果均隔离于 `research/`。

---

## 1. 附件与样本缺口（请务必留意）

1. **附件未到达工作区**：`ALGORITHM_PORTING_GUIDE.md`（约 39 kB）与实拍视频 `SVID_20270102_175*.mp4`（约 6.3 MB）在远端上传失败（报错截图显示 `MP4 file uploads are not currently supported in remote mode`），工作区仅收到 3 张私有图片（1 张报错截图 + 2 张共 6 帧的录屏拼图：`10.2s / 10.6s / 12.0s / 14.6s / 19.2s / 20.0s`）。均未提交入库。
2. **严重卡死现场缺失**：6 帧拼图未捕获“严重时必须退出重开”的现场，因此报告中仅列出 5 项代码级高危候选机制（`F1~F5`）与取证方案，**未提前定性根因**。
3. **P1 实拍红橙样本 = 0**：本轮 P1 全部 A/B 指标均为物理前向合成数据（明确标注 `SYNTHETIC_ONLY`），实拍评测入口已留好并在缺样时显式跳过（`Assume`），合入正式版前必须按协议补采 ≥24 盘实拍 CSV。

---

## 2. R1 完成清单

- [x] **建分支与环境**：基于 `main @ 5150b96` 创建并推送 `research/color-robustness`；解决云端 Maven Central 429 限流（新增可选 `research/gradle/maven-mirror.init.gradle`）；确认正式基线 `:app:testDebugUnitTest` 全部通过。
- [x] **P0 逐帧分析 + 模型探针**：完成 6 帧像素几何测量（[`frame_geometry_R1.json`](./results/frame_geometry_R1.json)）与 `cube_detector.tflite` 12 组空墙探针（[`yolo_probe_R1.json`](./results/yolo_probe_R1.json)，全部 `max_conf=0.0`）。
- [x] **P0 隔离诊断单测与恢复原型（11/11 PASS）**：
  - [`P0GeometryConsistencyTest.kt`](./src/test/kotlin/research/p0/P0GeometryConsistencyTest.kt) → [`P0_aspect_mismatch_R1.csv`](./results/P0_aspect_mismatch_R1.csv)
  - [`GuardedLockStateMachine.kt`](./src/test/kotlin/research/p0/GuardedLockStateMachine.kt) + [`P0LockReplayTest.kt`](./src/test/kotlin/research/p0/P0LockReplayTest.kt) → [`P0_lock_replay_R1.csv`](./results/P0_lock_replay_R1.csv)
  - [`P0SamplingRegionReproTest.kt`](./src/test/kotlin/research/p0/P0SamplingRegionReproTest.kt) → [`P0_sampling_repro_R1.csv`](./results/P0_sampling_repro_R1.csv)、[`P0_lattice_snap_R1.csv`](./results/P0_lattice_snap_R1.csv)
- [x] **P1 开源方案许可调研 + 独立 A/B 实验（2,200 盘合成 + 110/110 基线一致校验 + 实拍跳过入口）**：
  - [`SyntheticScanSimulator.kt`](./src/test/kotlin/research/p1/SyntheticScanSimulator.kt)、[`P1Candidates.kt`](./src/test/kotlin/research/p1/P1Candidates.kt)、[`P1BenchmarkTest.kt`](./src/test/kotlin/research/p1/P1BenchmarkTest.kt)
  - [`P1_synthetic_R1.csv`](./results/P1_synthetic_R1.csv)、[`P1_synthetic_R1.json`](./results/P1_synthetic_R1.json)
- [x] **中文全套交付报告**：
  - [`research/docs/P0_ROOT_CAUSE_ZH.md`](./docs/P0_ROOT_CAUSE_ZH.md)（P0 根因分析）
  - [`research/docs/P0_RECOVERY_STRATEGY_ZH.md`](./docs/P0_RECOVERY_STRATEGY_ZH.md)（P0 五层恢复策略）
  - [`research/docs/P1_SURVEY_AND_AB_ZH.md`](./docs/P1_SURVEY_AND_AB_ZH.md)（P1 开源调研、A/B 结果与实拍补采协议）
  - [`research/docs/BENCHMARKS_ZH.md`](./docs/BENCHMARKS_ZH.md)（基准结果总览）
  - [`research/docs/TEST_CHECKLIST_ZH.md`](./docs/TEST_CHECKLIST_ZH.md)（自动化 + 真机测试清单）
  - [`research/docs/PORTING_PLAN_ZH.md`](./docs/PORTING_PLAN_ZH.md)（最小增量可移植方案与许可核验）

---

## 3. 一键复现命令

```bash
# 运行全部 R1 研究单测（P0 11 项 + P1 2 项通过 + 1 项实拍缺样跳过）
RESEARCH_USE_MIRROR=1 bash research/run_research.sh 'research.*'

# 缓存就绪后秒级离线复跑
RESEARCH_USE_MIRROR=1 RESEARCH_OFFLINE=1 bash research/run_research.sh 'research.*'

# 运行正式基线单测（确认零改动、零回退）
bash ./gradlew -I research/gradle/maven-mirror.init.gradle --no-daemon :app:testDebugUnitTest
```

---

## 4. 下轮（R2 / 移植前）接力入口

1. **补齐缺失资料**：如需把析境第三轮移植指南条款纳入对照，请直接贴文本或上传 `.md`（避开 MP4 打包）；如需对卡死现场定性，请提供录屏关键帧或接入 P0-5 诊断环形日志采集真机现场日志。
2. **P0 可直接进入小步移植**：按 [`PORTING_PLAN_ZH.md`](./docs/PORTING_PLAN_ZH.md) 阶段一依次合入 `GuardedLockStateMachine`、单调时钟与异常自愈、`UseCaseGroup + ViewPort`，并过 [`TEST_CHECKLIST_ZH.md`](./docs/TEST_CHECKLIST_ZH.md) T-P0-01~09。
3. **P1 必须先补采实拍**：按 [`P1_SURVEY_AND_AB_ZH.md`](./docs/P1_SURVEY_AND_AB_ZH.md) 第 5 节采集 `research/private/real_ro_samples.csv`（≥24 盘），复跑 `P1BenchmarkTest.realCaptureDatasetBenchmarkIfPresent` 验收 `CandD_CornerChirality`（及可选 `CandC_VonKries`）后再合入 `LabColorResolver.kt`。
