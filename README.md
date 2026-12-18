<div align="center">

# 磁方 · KUBE

**把手中的魔方，变成可交互的数字世界。**

*An offline cube laboratory for Android.*

**Android · Offline AI · OpenGL ES 3.0 · Foldables**

[English](#english) · [下载 / Releases](https://github.com/RyanGo-lab/kube-magcube/releases) · [AGPL-3.0](LICENSE)

<p align="center">
  <img src="docs/images/kube-showcase/home-phone.webp" width="25%" alt="直板手机主舞台 / Phone home screen" />
  <img src="docs/images/kube-showcase/home-fold.webp" width="49%" alt="折叠屏主舞台 / Foldable home screen" />
</p>

</div>

## 01 / 产品体验

**用手机扫完实体魔方的六面，屏幕上就有一个和它状态相同、可以转动的 3D 魔方。** 确认颜色后，跟着箭头一步步转动实体魔方，不用先背公式。手边没有魔方，也可以直接在手机上打乱、练习，还能挑战展厅里的花式图案。

磁方是一个开源 Android 项目，适配直板机与折叠屏。扫描、采色、状态校验、求解和 3D 渲染都在设备上完成。**全程离线，零广告**，不声明 `INTERNET` 权限，也不依赖服务器或云端 API。

支持六款方块系谜题：**3×3×3、2×2×2、2×2×3、3×2×1、3×3×2、Void 空心三阶**。

### 实体扫描与交互式还原

<p align="center">
  <img src="docs/images/kube-showcase/scan-fold.webp" width="48%" alt="折叠屏摄像头扫描与实时三维同步 / Camera scanning" />
  <img src="docs/images/kube-showcase/solve-fold.webp" width="48%" alt="三维方向箭头、公式矩阵及演播控制 / Guided solution" />
</p>

- **端侧视觉识别：** 摄像头定位魔方区域，实时采色与 3D 状态同步；六面扫描后执行 CIE Lab 色彩校准和偏色纠错。
- **合法性校验：** 将录入状态映射为求解器所需数据，诊断不合法状态，支持低置信度颜色快修。
- **3D 还原演播：** 将求解公式映射为实际转层动作、方向箭头与中文提示；支持单步、连续播放、进度跳转、慢速引导及镜头跟转。
- **虚拟魔方：** 360° 拖拽观察、手指搓层、90° 吸附、随机打乱与还原。

### 三种录入方式，一个共享状态

<p align="center">
  <img src="docs/images/kube-showcase/input-model.webp" width="30%" alt="3D 型号录入 / 3D input" />
  <img src="docs/images/kube-showcase/input-net.webp" width="30%" alt="2D 折纸展开录入 / 2D net input" />
</p>

照相机扫描、3D 型号点选与 2D 折纸展开涂色共享录入数据，用户可以根据需要切换模式，手动修正颜色后再校验与求解。

### 数字展厅

<p align="center">
  <img src="docs/images/kube-showcase/gallery-05-20.webp" width="48%" alt="三阶花式图鉴 05 至 20 / Pattern gallery 05–20" />
  <img src="docs/images/kube-showcase/gallery-21-36.webp" width="48%" alt="三阶花式图鉴 21 至 36 / Pattern gallery 21–36" />
</p>

展厅内置 **36 种三阶花式图案**，另有 2×2 和 Void 各 3 种预设。图案由魔方状态机执行公式生成，复用 3D 渲染层离屏生成缩略图，而非使用手写色块贴图。支持预览、扫描实体魔方直达目标图案，以及从当前虚拟状态求解至目标图案。

<p align="center"><img src="docs/images/kube-showcase/puzzle-types.webp" width="28%" alt="六款方块系谜题选型 / Six puzzle types" /></p>

## 02 / 设计语言

以魔方为视觉主体：亮瓷白舞台、墨黑描边、绯红强调、几何切角、硬阴影与大面积留白，形成偏新粗野主义和工业平面设计的界面。高饱和的魔方色块承担主要视觉表达，主页仅保留必要操作，不堆叠卡片和导航。

直板机采用单栏沉浸交互；折叠屏根据场景调整布局：主舞台提供左右 6:4 与居中上下选项，扫描页采用对称双栏呈现实时 3D 与摄像头。另有雾面/高光材质、画质选项、合成音效与新手演播节奏设置。

## 03 / 技术架构

**CameraX 摄像头采集 → YOLOv8n / TFLite 检测 → 网格采色与 CIE Lab 校准 → 状态映射与合法性验证 → 求解器 → OpenGL ES 3.0 动作映射与交互引导**

手动录入与相机扫描在状态层汇合；图案展厅也复用同一状态模型与渲染层。

| 模块 | 成熟技术底座 | 本项目的工程工作 |
| --- | --- | --- |
| 目标检测 | YOLOv8n、Ultralytics、Roboflow 公开数据集 | 端侧微调、FP16 导出、本地实拍帧诊断、阈值调优与防误检逻辑 |
| 本地推理与采集 | TensorFlow Lite、CameraX | 视觉采集、检测与 3D 状态同步 |
| 色彩与状态 | CIE Lab 色彩空间 | 采色、避开中心 Logo 的环带采样、偏色校准、状态映射及合法性纠错 |
| 三阶求解 | [min2phase](https://github.com/cs0x7f/min2phase)，Kociemba 两阶段算法 | 上游输入处理、下游公式至 3D 动作的转换、慢速与跟转引导 |
| 图形渲染 | Android 原生 OpenGL ES 3.0 | 轻量渲染层、Florian Cut 几何建模、反投影防误转、离屏 FBO、图案渲染与缓存 |
| 用户界面 | Kotlin、Jetpack Compose | 视觉语言、三模录入、直板与折叠屏交互及合成声学体验 |

三阶求解复用 min2phase，通常约 20 步，属于近最优求解，不承诺每次都是理论最短解。其他魔方由对应求解器处理。3D 渲染不依赖 Unity 或 Filament，以 60 FPS 交互为设计目标；实际帧率随设备、画质和场景变化。

### 视觉模型 / Model evaluation

| 指标 | 数值 |
| --- | --- |
| 基础架构 | YOLOv8n |
| 模型文件 | `app/src/main/assets/cube_detector.tflite` |
| 输入尺寸 | 320 × 320 |
| 导出格式 | TensorFlow Lite FP16 |
| 文件体积 | 6.08 MB（约） |
| 训练阶段验证集 mAP50 | **0.9731** |

**评估边界：** mAP50 = 0.9731 来自训练阶段在 Roboflow 公开数据集的验证集（val set，320×320）上进行的目标检测评估。它不是导出模型在手机上的端到端识别准确率，也不代表复杂光照下的采色或还原成功率。`test_video.mp4` 为本地实拍诊断和阈值调优素材，不表述为从零自建训练数据集。

### 可检查的工程实现

- [图案目录](app/src/main/java/com/kube/magcube/core/model/PatternCatalog.kt)：36 种三阶花式及其他预设的公式、目标状态生成与合法性校验。
- [图案专项测试](app/src/test/java/com/kube/magcube/PatternCatalogVerificationTest.kt)：覆盖状态合法性、24 向旋转等价去重、展示视角及直达求解验证。
- [求解器测试](app/src/test/java/com/kube/magcube/core/solver/SolverVerificationTest.kt)：仓库内的求解验证代码。
- [色彩校准](app/src/main/java/com/kube/magcube/camera/LabColorResolver.kt) 与 [Android Manifest](app/src/main/AndroidManifest.xml)：查看采色处理与应用权限声明。

上述链接指向实现和测试源码，不等同于本次文档更新重新运行测试所得的报告。

## 04 / 下载与构建

APK 发布见 [GitHub Releases](https://github.com/RyanGo-lab/kube-magcube/releases)。本地编译需要 JDK 17 与 Android SDK。

Windows PowerShell：

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

Linux / macOS：

```bash
./gradlew testDebugUnitTest assembleDebug
```

Debug APK 位于 `app/build/outputs/apk/debug/`。首次构建可能需要联网下载 Gradle 和依赖；应用运行不需要云服务或 API Key。

## English

**Scan all six faces of a physical cube to recreate its state as an interactive 3D model.** Confirm the colors, then follow the on-screen arrows to turn the physical cube one move at a time. No need to memorize notation first. You can also scramble, practice, and explore patterns without a physical cube.

KUBE is an open-source Android app with layouts for phones and foldables. Scanning, color calibration, state validation, solving, and 3D rendering run on the device. **Fully offline and ad-free**, with no Android `INTERNET` permission or server dependency.

It supports six twisty puzzles: 3×3×3, 2×2×2, 2×2×3, 3×2×1, 3×3×2 and the hollow 3×3 (Void). Three shared-state input modes allow camera scanning, 3D manual entry and 2D net painting. The gallery includes 36 patterns for the 3×3, plus three each for the 2×2 and Void, with target-state solving and previews. The interface adapts to phones and foldables, using a 6:4 or stacked main stage and a dual-pane scanning workspace.

The project combines a lightweight OpenGL ES 3.0 rendering layer with a distinctive white, ink-black and crimson visual language. Its engineering work includes cube geometry, touch unprojection and gesture handling, synchronized scan-to-3D visualization, color calibration and state correction, and conversion of solver moves into interactive visual instructions. The 3×3 solver uses the existing **min2phase** implementation of Kociemba's two-phase algorithm; near-optimal solutions are not guaranteed to be globally shortest. The renderer targets 60 FPS rather than claiming a measured minimum on every device.

The detector is based on **YOLOv8n**, fine-tuned with Ultralytics using a public Roboflow dataset and exported to a roughly 6.08 MB FP16 TensorFlow Lite model (320×320). Local test footage was used for frame-level diagnosis and threshold tuning. The reported **0.9731 mAP50** is the training-stage detection metric on the Roboflow validation split, not a measured end-to-end mobile color-recognition or solve-success rate.

See the sections above for screenshots, architecture, code references, model evaluation and local build commands.

## 开源协议与致谢 / License & Credits

本项目整体采用 **GNU Affero General Public License v3.0 (AGPL-3.0)**，见 [LICENSE](LICENSE)。

- [Ultralytics YOLOv8](https://github.com/ultralytics/ultralytics)：端侧检测模型的训练框架与网络架构，项目模型采用 AGPL-3.0。
- [cs0x7f/min2phase](https://github.com/cs0x7f/min2phase)：三阶求解器底座，原仓库采用 GPL-3.0。
- Android Jetpack Compose、CameraX、TensorFlow Lite：平台、界面、视觉采集和推理底座，Apache-2.0。
- [Roboflow Universe](https://universe.roboflow.com/)：公开魔方检测数据集来源；本地实拍视频用于诊断与阈值调优。具体数据集项目链接与数据许可仍需补充核对。

This project is licensed under AGPL-3.0; third-party components and datasets retain their respective terms. This independent open-source puzzle utility is not affiliated with, sponsored by, or endorsed by Spin Master or the Rubik's brand.
