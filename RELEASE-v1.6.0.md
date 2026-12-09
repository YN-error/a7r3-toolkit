# A7R3A INJECTOR v1.6.0 — 全新界面

## 名字与包名

- 应用 / APK / Release 资产统一为 **A7R3A INJECTOR**；
- 包名从 `com.a7r3.probe` 改为 **`com.a7r3a.injector`**：
  - **不会覆盖**上游开发者的 A7R3 Pro 或旧的 A7R3Probe，作为独立应用并存；
  - 以后更新只覆盖你自己的这个版本；
  - 旧版（`com.a7r3.probe`）的偏好与日志不会迁移，第一次打开需要重新设置。

## 新界面

浅灰底 + 白色圆角卡片，底部扁平三标签 **注入 / 图库 / 设置**（不再有悬浮胶囊和阴影）：

- **注入**：标题「一键注入扩展菜单」；机型支持 `A7RM3A`；SO / KO 来源固定
  「内置（随 APK）」；一键注入（默认同时加载 LUT）+ 退出插件；运行日志，右上「导出」；
- **图库**：与注入页同一风格——标题/张数、状态、从相机导入照片、重新选择目录、
  3 列网格、空态卡片、照片日志（右上导出）；
- **设置**：软件版本、**暗色模式（跟随系统 / 白天 / 黑夜）**、**鸣谢 Kevin**、
  **鸣谢 YN**（均可点击打开仓库）、GitHub 仓库、交流 QQ 群 `922040981`、
  检查版本更新（读 GitHub 最新 Release，有新版本则下载 APK 并拉起安装器）。

## SO / KO 只保留内置

- 删除「内置 / GITHUB / 本地」选项与相关入口；
- 固定使用 APK 内置资源：`addon_lut.so`（V1.40）+ `a7r3_fl4_r3a.ko` + 探针 + 6 包 LUT；
- `PythonRuntime` 不再叠加 `files/overrides/r3a`，即使以前放过自定义文件也不会生效。

## 其它

- 一键注入默认带 LUT 内核模块（不再提供「不加载」开关）；
- 重绘应用图标；
- 界面中不再出现 A7R3 / A7RM3 旧机型字样；
- versionCode 31 / versionName 1.6.0，debug 签名，可与旧包并存安装。

## 资产

| 文件 | 说明 |
|---|---|
| `A7R3A-INJECTOR-v1.6.0.apk` | 单 APK，内置 CPython 运行时 |

## 来源与许可

| 上游 | 用途 | 许可 |
|---|---|---|
| YN-error/a7r3-toolkit | 单 APK 框架（CPython 运行时、UsbBridge、pmca 驱动） | GPL-3.0 |
| Kevin2651486613/a7r3-ram-extension-menu | A7R3 拓展菜单与 LUT 思路 | MIT |
| 1219864497a-tech/A7R3A-expanded-menu | A7R3A 的 SO / KO / 探针 / LUT | 代码 MIT |
| dino2048/ZV-E10-Custom-LUT | LUT 素材（经 YN-error 移植） | GPL-3.0 |

只改内存、不写 Flash；非官方修改，不提供担保，仅面向个人自用。

## 校验

- `A7R3A-INJECTOR-v1.6.0.apk` sha256：`a0b6166768439ac4a6f772972a192a68b62c668f3d1bf597c3237dfa4fc479f4`
- 内置 `addon_lut.so`（V1.40）：`7d8695c7d40dcfc91fe14a415064e7f0592a704f0c26d03c6423d9ccb1896e48`
- 内置 `a7r3_fl4_r3a.ko`：`b8712325bd89ac7fbeac6c883b4c67f0f95152ff9f17b644a0dc33524ee13088`
