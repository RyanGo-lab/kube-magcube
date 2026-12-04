# 磁方 · KUBE

《磁方 · KUBE》是一款 **100% 离线、零网络权限** 的 Android 魔方视觉识别与 3D 还原工具。应用不申请 `INTERNET` 权限，识别、采色、求解与渲染全部在设备端完成，不上传任何数据。支持 3×3、2×2、2×2×3、3×2×1、3×3×2 与空心魔方 Hollow 3x3 (Void style) 六款方块系谜题。

KUBE is a **100% offline, zero-network-permission** Android speedcube visual recognition and 3D solving tool. It requests no `INTERNET` permission — detection, color sampling, solving and rendering all run entirely on-device, with no data leaving your phone. It supports six twisty puzzles: 3x3 Cube, 2x2, 2x2x3, 3x2x1, 3x3x2 and Hollow 3x3 (Void style).

## 核心特性 / Core Features

- **6 款离线求解器** — 3x3 Cube（Kociemba 二阶段）、Hollow 3x3 (Void style)（6 向消奇偶）、2×2、2×2×3、3×2×1、3×3×2；附物理异常诊断器，支持最短步求解与新手三档慢速跟转（shortest-path solving with 3-tier beginner speed modes）。
  **6 offline solvers** — 3x3 Cube (two-phase Kociemba), Hollow 3x3 (six-direction parity removal), 2x2, 2x2x3, 3x2x1 and 3x3x2, with state validation, shortest-path solving with 3-tier beginner speed modes.
- **OpenGL ES 3.0 Florian Cut 3D 渲染** — 4× MSAA 降级、离轴居中投影、离屏 FBO 展厅快照。
  **OpenGL ES 3.0 Florian Cut 3D rendering** — 4× MSAA fallback, off-axis centered projection and off-screen FBO gallery snapshots.
- **端侧 TFLite 检测 + CIE Lab 采色** — CameraX 扫色、Logo 避让环带、L1→L4 终审与低置信度双色快修。
  **On-device TFLite detection + CIE Lab color sampling** — CameraX scanning, logo-avoidance ring, L1→L4 final review and low-confidence two-color quick fixes.
- **花式图案图鉴与直达求解** — 6 款花式（棋盘格、六面中心点、六面回字、东京十字、蟒蛇纹、20 步超级翻转），支持从当前打乱态一步直达目标图案。
  **Pattern gallery with direct solve** — six patterns (checker, spots, cube-in-cube, Tokyo cross, anaconda, 20-move superflip), solvable directly from the current scrambled state.
- **自由态 3D 手指搓层** — 射线拾取 + 90° 吸附，跟手把玩单层转动。
  **Free-form 3D finger layer swiping** — ray picking with 90° snapping for natural single-layer manipulation.
- **直板与折叠屏 50:50 双态适配** — 开合切换布局不丢失状态。
  **50:50 dual-state layout for phones and foldables** — state survives hinge transitions.

## 本地编译 / Build Locally

需要 JDK 17 与 Android SDK。在项目根目录执行：

Requires JDK 17 and the Android SDK. From the project root:

```bash
./gradlew assembleDebug
```

产物位于 `app/build/outputs/apk/debug/`。构建过程完全本地，无需配置 API Key 或网络服务。
Output is written to `app/build/outputs/apk/debug/`. No API keys or network services are required.

## 开源协议与致谢 / Third-Party Licenses & Credits

本项目整体采用 **GNU Affero General Public License v3.0 (AGPL-3.0)**，完整正文见 [LICENSE](LICENSE)。
This project is licensed under the **GNU Affero General Public License v3.0 (AGPL-3.0)**; see [LICENSE](LICENSE) for the full text.

- 端侧检测模型 `app/src/main/assets/cube_detector.tflite` 基于 **Ultralytics YOLOv8** 训练，遵循 **AGPL-3.0**。
  The on-device detector `app/src/main/assets/cube_detector.tflite` was trained with **Ultralytics YOLOv8** and is licensed under **AGPL-3.0**.
- `3×3` 求解器基于 [cs0x7f/min2phase](https://github.com/cs0x7f/min2phase)，遵循 **GPL-3.0**。
  The `3×3` solver is based on [cs0x7f/min2phase](https://github.com/cs0x7f/min2phase), licensed under **GPL-3.0**.
- 应用代码使用 **Android Jetpack Compose / CameraX / TensorFlow Lite**（均为 **Apache-2.0**）。
  Application code uses **Android Jetpack Compose / CameraX / TensorFlow Lite** (all **Apache-2.0**).
- **Roboflow 数据集署名 / Roboflow dataset attribution:** 端侧检测模型训练使用了 Roboflow Universe 公开魔方检测数据集及自采测试画面。
  Trained with public speedcube detection datasets from Roboflow Universe and custom test footage.

## 商标免责声明 / Disclaimer

This project is an independent open-source puzzle utility and is not affiliated with, sponsored by, or endorsed by Spin Master or the Rubik's brand.
