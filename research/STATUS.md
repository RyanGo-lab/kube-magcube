# STATUS — 磁方 KUBE 专项研究 R1 & P0 内测版（`dev/p0-preview`）

> **最后更新**：2027-01-02  
> **研究分支**：`research/color-robustness`（R1 隔离研究基线，零改正式源码，提交 `a6a30f7`）  
> **P0 内测分支**：`dev/p0-preview`（基于 `research/color-robustness` 建立，含 Step 1.1 / 1.2 / 1.3 / 1.5 最小增量修复与 `.p0test` 独立共存打包）  
> **原正式基线**：`main @ 5150b96`（v1.5.1，未合并，原正式签名未触碰，未公开发布）

---

## 1. P0 内测版（`dev/p0-preview`）交付摘要

### 1.1 已落实修复（对应 [`PORTING_PLAN_ZH.md`](./docs/PORTING_PLAN_ZH.md) 阶段一）
- [x] **Step 1.1 检测锁定状态机守卫**（`app/src/main/java/com/kube/magcube/camera/CubeDetector.kt`）
  - 新增 `NormRect.iouWith` 及 `DetectionLockSnapshot` 的 `boxFresh`、`continueAllowed`、`coasting` 字段；
  - 锁定态 IoU 门控（`reacquireIou = 0.30`）：远离旧框时高置信（`>= 0.50`）瞬时重捕（snap），低置信视作丢失进入滑行，终结跨空白 EMA 拖拽；
  - 速度自适应平滑 `α ∈ [0.35, 0.85]`；滑行上限由 `650ms` 缩至 `280ms`；入锁需相邻帧 `IoU >= 0.50`；
  - `continueAllowed` 要求 `boxFresh == true` 且连续 `2` 帧静止（`IoU >= 0.65`），拦截晃动/模糊帧；
  - 内置时间回拨保护（含 `resetToSearching`）。
- [x] **Step 1.2 单调时钟、过期帧闸门与异常自愈**（`CameraScanPane.kt`、`ColorConfigDialog.kt`）
  - 扫描全链路与 6 面校准全部从 `System.currentTimeMillis()` 迁移至 `SystemClock.elapsedRealtime()`；
  - 仅在 `LOCKED && boxFresh` 时采色、调曝、推进 `RollingModeColorFilter` 与更新 `visibleScan`；滑行/过期帧严禁采色并禁用「继续」按钮（取景框轻度淡化，保持原 UI 风格）；
  - `onAnalyzeFrame` 增加 `try/catch/finally` 隔离 + 单线程 `UncaughtExceptionHandler`；连续 5 次异常自动重建 `CubeDetector`（最多 2 次，失败则提示红色横幅支持**点击重试**）；
  - 新增 3.5s 无帧到达心跳看门狗（自动软重绑 CameraX 最多 2 次）；`onDispose` 改为 `shutdown() + awaitTermination(300ms)` 后再释放 TFLite；`ON_RESUME` 重同步 AE/AWB 锁定与曝光补偿。
- [x] **Step 1.3 CameraX 视口与比例对齐**（`CameraXCompatPreview`）
  - 为 `Preview` 与 `ImageAnalysis` 统一配置 `AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY`，并在 `previewView.post` 后通过 `UseCaseGroup + previewView.viewPort` 联合绑定，消除 16:9 与 4:3 视野错配风险。
- [x] **Step 1.5 轻量现场诊断环形日志**（`ScanTelemetryRingBuffer`）
  - 仅在非 `release` 构建（`p0test` / `debug`）启用 120 帧纯数值环形缓冲区（`< 24 KB`，零图像/隐私）；
  - 看门狗重绑或连续异常恢复时自动输出最近 30 帧 JSON 至 `Logcat`（tag：`KubeP0Diag`）；
  - **内测现场取证用法**：在相机取景窗**长按左上角进度胶囊（如 `0/6 · 顶面`）**即可复制最近 60 帧诊断 JSON 到剪贴板（零新增 UI 元素）。

### 1.2 边界与未改动项确认
- **未改动**：P1 颜色算法（`LabColorResolver.kt`、`ColorScience.kt`）、正式版 UI 布局与视觉、TFLite 模型（`cube_detector.tflite`）、全部求解器（`core/solver/*`）、原 `release` / `debug` 构建配置与原签名。

### 1.3 独立共存打包验证（可与正式版 `com.kube.magcube` 同时安装）
- **构建类型**：新增隔离 `p0test` buildType（`app/build.gradle.kts` + `app/src/p0test/res/values/strings.xml`）。
- **包名**：`com.kube.magcube.p0test`（`applicationIdSuffix = ".p0test"`），版本 `1.5.1-p0test`（`versionCode = 3`）。
- **应用名称**：`磁方·测试版`（仅覆写 `p0test` 变体，正式 `main` 仍为 `磁方`）。
- **独立测试签名**：本地生成独立 `app/p0test.keystore`（已被 `.gitignore` 忽略不入库；`CN=Kube MagCube P0 Test, OU=P0 Preview, O=Kube, C=CN`，SHA-256 `b0:8a:c5:6e:25:35:b5:4d:af:97:14:b6:1e:be:56:7d:3f:d1:61:01:8b:88:51:21:49:f9:64:ef:18:c6:8b:47`）。
- **Manifest / Provider / 数据隔离核查**：
  - 合并后 `InitializationProvider` 权限已隔离为 `android:authorities="com.kube.magcube.p0test.androidx-startup"`；
  - `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` 已隔离为 `com.kube.magcube.p0test.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`；
  - 仍仅申请 `android.permission.CAMERA`（严格零网络权限）；
  - `SharedPreferences` 与 `filesDir` 均位于应用私有沙盒，与正式版数据 100% 隔离互不影响。
- **正式发版提醒**：测试满意后，务必切回正式分支使用原签名与原包名 `com.kube.magcube` 编译正式更新（不同签名无法直接覆盖正式版）。

---

## 2. 复现与构建命令

```bash
# 运行全部回归单测（含新增 P0 状态机与环形日志单测）
bash ./gradlew -I research/gradle/maven-mirror.init.gradle --no-daemon :app:testDebugUnitTest

# 构建独立可安装 P0 测试版 APK（需本地存在 app/p0test.keystore，否则回退 debug 签名）
bash ./gradlew -I research/gradle/maven-mirror.init.gradle --no-daemon :app:assembleP0test
# 产物：app/build/outputs/apk/p0test/app-p0test.apk

# （可选）若在本地新建独立测试签名
keytool -genkeypair -keystore app/p0test.keystore -storetype PKCS12 -alias p0test \
  -keyalg RSA -keysize 2048 -validity 3650 -storepass p0test_preview_only -keypass p0test_preview_only \
  -dname "CN=Kube MagCube P0 Test, OU=P0 Preview, O=Kube, C=CN"
```

---

## 3. R1 研究资产索引（保留自 `research/color-robustness`）

- 附件与样本缺口：`ALGORITHM_PORTING_GUIDE.md` 与原始 MP4 未到达远端工作区；P1 实拍红橙样本 = 0（合成数据与实拍入口已分离）。
- 中文报告：
  - [`P0_ROOT_CAUSE_ZH.md`](./docs/P0_ROOT_CAUSE_ZH.md) ｜ [`P0_RECOVERY_STRATEGY_ZH.md`](./docs/P0_RECOVERY_STRATEGY_ZH.md)
  - [`P1_SURVEY_AND_AB_ZH.md`](./docs/P1_SURVEY_AND_AB_ZH.md) ｜ [`BENCHMARKS_ZH.md`](./docs/BENCHMARKS_ZH.md)
  - [`TEST_CHECKLIST_ZH.md`](./docs/TEST_CHECKLIST_ZH.md) ｜ [`PORTING_PLAN_ZH.md`](./docs/PORTING_PLAN_ZH.md)
