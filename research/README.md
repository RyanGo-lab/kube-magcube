# 磁方 KUBE 专项研究隔离区（`research/`）

本目录存放 `research/color-robustness` 分支上的全部隔离研究代码、诊断工具、基准结果与中文分析报告。**不改动任何正式源码、模型、UI、签名或正式 Gradle 配置**，通过 Gradle init 脚本按需挂载单测源码集。

## 目录索引

- [`STATUS.md`](./STATUS.md) — 研究进度、附件/样本缺口与接力指南（优先阅读）
- `docs/` — 中文交付文档
  - [`P0_ROOT_CAUSE_ZH.md`](./docs/P0_ROOT_CAUSE_ZH.md) — P0 扫描稳定性逐帧取证与根因分级（含未实证卡死候选）
  - [`P0_RECOVERY_STRATEGY_ZH.md`](./docs/P0_RECOVERY_STRATEGY_ZH.md) — P0 五层恢复策略
  - [`P1_SURVEY_AND_AB_ZH.md`](./docs/P1_SURVEY_AND_AB_ZH.md) — P1 红橙开源调研、独立 A/B 结果与实拍补采协议
  - [`BENCHMARKS_ZH.md`](./docs/BENCHMARKS_ZH.md) — 正式回归、P0 与 P1 基准结果总览
  - [`TEST_CHECKLIST_ZH.md`](./docs/TEST_CHECKLIST_ZH.md) — 自动化单测与真机手工验收清单
  - [`PORTING_PLAN_ZH.md`](./docs/PORTING_PLAN_ZH.md) — 最小增量可移植方案与许可合规表
- `src/test/kotlin/research/` — 隔离 Kotlin 诊断与基准单测（通过 `gradle/research.init.gradle` 挂载）
  - `p0/` — 几何往返校验、守卫式锁定状态机原型、轨迹回放、采色误判复现与格线吸附原型
  - `p1/` — 物理前向合成模拟器、候选 B(OKLCh) / C(Von Kries) / D(角块手性) 与实拍 CSV 评测入口
- `tools/` — Python 离线几何与 TFLite 探针脚本（私有媒体不入库）
- `results/` — 全部可复现 CSV / JSON 数值产出（纯数值，无私有图像）
- `gradle/` — `research.init.gradle`（挂载研究单测）与 `maven-mirror.init.gradle`（可选 Google Maven Central 镜像）

## 快速复跑

```bash
RESEARCH_USE_MIRROR=1 bash research/run_research.sh 'research.*'
```
