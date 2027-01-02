# 测试与真机验证清单（R1）

> 用于指导研发复现本轮自动化诊断，并在后续进入真机移植阶段前逐项验收 P0 稳定性与 P1 红橙鲁棒性。

---

## 一、离线自动化诊断单测（已在研究分支全部跑通）

运行命令（在仓库根目录，零改动正式构建文件）：
```bash
# 仅跑研究测试（首次可加 RESEARCH_USE_MIRROR=1，缓存就绪后加 RESEARCH_OFFLINE=1 秒级完成）
RESEARCH_USE_MIRROR=1 RESEARCH_OFFLINE=1 bash research/run_research.sh 'research.*'

# 仅跑正式基线单测回归
bash ./gradlew -I research/gradle/maven-mirror.init.gradle --no-daemon :app:testDebugUnitTest
```

| 类别 | 测试类 / 用例 | 验证目标 | 当前状态 |
| :--- | :--- | :--- | :---: |
| **正式回归** | `:app:testDebugUnitTest` 全部 6 个正式测试类 | 确认基线 `5150b96` 零回退 | ✅ PASS |
| **P0 几何** | `P0GeometryConsistencyTest` (`G1`~`G5`) | letterbox/旋转/视图映射往返 ≤1px；量化 16:9 vs 4:3 视野差 | ✅ PASS (5/5) |
| **P0 状态机** | `P0LockReplayTest` (`replayAllScenarios` / `emaLag` / `farDrag` / `wallClockJump`) | 复现幽灵锁、6 帧拖拽、墙钟回拨卡死，验证 `GuardedLockStateMachine` 收益 | ✅ PASS (4/4) |
| **P0 采色** | `P0SamplingRegionReproTest` (`reproduceRecordedMisclassificationShapes` / `latticeSnap`) | 复现 `10.2s` 右列变白、`14.6s` 倾斜底行蓝白红、`19.2s` 右列变白与格线吸附 | ✅ PASS (2/2) |
| **P0 模型探针** | `python3 research/tools/yolo_probe.py` | 验证 `cube_detector.tflite` 对纯墙面 `max_conf = 0.0` | ✅ PASS |
| **P1 一致性** | `P1BenchmarkTest.parityWithFormalAuditScannedCube` | 验证研究管线基线复刻与正式 `auditScannedCube` 110/110 一致 | ✅ PASS |
| **P1 合成 A/B** | `P1BenchmarkTest.syntheticRedOrangeAbBenchmark` | 11 工况 × 200 盘（2,200 盘）独立对比 B / C / D / C+D | ✅ PASS |
| **P1 实拍 A/B** | `P1BenchmarkTest.realCaptureDatasetBenchmarkIfPresent` | 读取 `research/private/real_ro_samples.csv` 跑真机实拍 A/B | ⏭️ SKIP（缺样=0） |

---

## 二、P0 真机手工验证清单（移植前后必测）

> 特别针对录屏未完整捕获的“严重时必须退出重开”问题，需结合 P0-5 诊断环形日志定位。

- [ ] **T-P0-01 快速移出与空墙驻留**：锁定绿面后迅速将魔方移出画面左/右缘，观察橙框是否在 `≤ 300ms` 内进入淡化滑行态并释放回 `SEARCHING`；确认滑行期间 3D 预览不再涂白、「继续」按钮立即变灰不可点。
- [ ] **T-P0-02 换手瞬移重锁**：在画面左上锁定后，瞬间移到右下（IoU=0），验证框是否直接跳到新位置而非跨越空白区域缓慢拖拽半秒。
- [ ] **T-P0-03 手持晃动防误拍**：持续左右晃动魔方（模拟 `sweep`），验证「继续」/自动连拍不会在运动模糊帧触发写入。
- [ ] **T-P0-04 大仰角/俯角倾斜扫描（14.6s 复现）**：将黄面后仰 30°~45° 使下方露出蓝/白/红侧面，观察是否触发倾斜提醒或抑制自动连拍，不把底行侧面直接当正面写入。
- [ ] **T-P0-05 系统墙钟回拨压力（F1 验证）**：进入扫描页锁定一次后触发冷却，通过 `adb shell su 0 date ...` 或手工关闭自动时间并将系统时间回调 5 分钟，切回 App 验证能否在 1 秒内继续正常锁定（验证单调时钟替换生效）。
- [ ] **T-P0-06 切后台 / 锁屏 / 分屏 / 折叠屏切换（F4 验证）**：在锁定白平衡（`wbLocked=true`）并扫完 3 面后切到微信/锁屏 30 秒再切回，确认相机预览、检测框、曝光补偿与 AE/AWB 锁定状态均自动恢复，无需杀进程。
- [ ] **T-P0-07 异常注入与恢复按钮（F2 / F3 验证）**：低内存或模拟 `CubeDetector` 构造失败/单帧异常抛出，确认分析线程不崩溃、UI 展示清晰提示及「重试恢复」入口，点击后恢复扫描。
- [ ] **T-P0-08 多比例机型预览对齐（H5 验证）**：在 4:3 与 16:9 / 20:9 不同屏幕比例的真机上，分别将魔方放在取景区最上沿、中央、最下沿，确认静止时检测框中心偏差均 `< 0.15` 格。
- [ ] **T-P0-09 长时间连续扫描（30 分钟 / 20 盘）**：监测内存、帧率、推理耗时与分析心跳看门狗，确认无内存泄漏、无队列卡死、无渐进变慢。

---

## 三、P1 红橙真机验证清单（合入前必过门禁）

- [ ] **T-P1-01 补采最小实拍数据集**：按 [`P1_SURVEY_AND_AB_ZH.md`](./P1_SURVEY_AND_AB_ZH.md) 第 5 节采集 ≥2 款魔方 × 4 光照 × 3 打乱 = ≥24 盘完整实拍 CSV（`research/private/real_ro_samples.csv`）。
- [ ] **T-P1-02 跑通实拍 A/B 基准**：执行 `P1BenchmarkTest.realCaptureDatasetBenchmarkIfPresent` 生成 `P1_real_R1.csv`，核对 `CandD_CornerChirality`（及可选 `CandC_VonKries`）在真机实拍上 R/O 误判率严格下降且日光无回退。
- [ ] **T-P1-03 暗光/强黄光白黄易混边界测试**：专门测试白与黄高度接近的极端暖黄光场景，验证 `CandD` 的 `minNonWarmMargin` 闸门不会在 W↔Y 混淆时错误反转角块 R/O（验证 `false_valid` 不高于基线）。
- [ ] **T-P1-04 多魔方型号回归**：确认 3×3 启用 `CandD` 时，2×2、Void、3×3×2、2×2×3、3×2×1 五款魔方原有逻辑与单测 100% 不受影响。
- [ ] **T-P1-05 端到端求解闭环**：在真机暖光下连续扫描 10 盘困难红橙魔方，记录首扫一次通过 `StateValidator` 且求解步骤与实物 100% 吻合的比例。
