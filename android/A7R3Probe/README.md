# A7R3Probe / CinePivot 安卓前端

v1.6.0 源码。应用名 **A7R3A INJECTOR**，包名 `com.a7r3a.injector`；单 APK，内置 CPython，不依赖 Termux。

## 目录

| 路径 | 内容 |
|---|---|
| `java/com/a7r3/probe/MainActivity.java` | 三页界面：主页 / 注入 / 照片 |
| `java/com/a7r3/probe/InkUi.java` | 自绘控件：撕纸卡、五角星、网点、折叠动画 |
| `java/com/a7r3/probe/PythonRuntime.java` | 运行时解压、脚本覆盖、子进程启动 |
| `java/com/a7r3/probe/UsbBridge.java` | USB Host 枚举与文件描述符 |
| `res/` | 图标与主题 |
| `build.ps1` | aapt2 → javac → d8 → zipalign → apksigner |
| `make_icon.py` / `make_icon_board.py` | 图标生成 |

## 构建前提

运行时资源体积大，不进仓库，需要自行放在仓库根的 `build-assets/`：

| 文件 | 说明 |
|---|---|
| `py-runtime.tar.gz` | CPython 3.14.10 aarch64 裁剪运行时，含 `bin/python3.14` 与标准库 |
| `libs/arm64-v8a/libkeystone.so` | keystone 汇编引擎（ARM32） |
| `libs/arm64-v8a/libusb-1.0.so` | libusb 1.0.30 |
| `usb1-pkg/usb1/` | python-libusb1 包 |
| `scripts/keystone.py` | ctypes 版 keystone 封装（替换 Termux 版） |

缺任何一个，`build.ps1` 会直接报缺失清单，不会走到一半才失败。

脚本树不需要单独准备：`build.ps1` 会自动从仓库根拷 `tools/`、`prebuilt/`、`mobile/termux/*.py` 进 APK 的 assets。

## 构建

```powershell
pwsh -File build.ps1
# 产物：out/A7R3Probe.apk
```

依赖：JDK 17、Android SDK build-tools 34.0.0、android-34 platform。路径写在脚本头部，按本机改。

`-SkipStage` 可复用上次的 `assets/` 与 `lib/`，只改 Java 时快一些。

## 可复现性

用 `build-assets/` 下同样资源构建，88 个包内条目与 Release 的 v1.2.1 APK 逐字节一致，条目数、大小、每项 SHA-256 全对得上。

整体 SHA-256 不同，差异只在 zip 条目时间戳与 v2/v3 签名块——这两样每次构建都会变。

## 签名

`debug.keystore` 是公开的调试签名（别名 `a7r3`，密码 `android`），只适合 sideload。自行分发请换自己的签名，否则会与官方包签名冲突。

## 版本

| versionCode | versionName | 变化 |
|---:|---|---|
| 17 | 1.2.1 | `debuggable=false`；同步修好 `--lut-pack-dir` 的 `deploy_ram.py` |
| 16 | 1.2.0 | 单 APK 首版，6 包 60 条 LUT |

## 说明

- `targetSdk=28` 是刻意的：Android 10 起对 `targetSdk>=29` 的应用禁止在私有目录 `execve`，而本工具需要跑自带的 CPython。
- v1.2.1 起 `android:debuggable="false"`，`run-as` 不可用，调试请自行改回。
## 构建（无 PowerShell 7 / 新版 JDK 时）

`build.ps1` 需要 PowerShell 7 与 JDK 17。只有 PowerShell 5.1 + 新 JDK（21）时用同一流程的 Python 版：

```powershell
$env:A7R3_JDK = "C:\tools\jdk21"
$env:A7R3_SDK = "C:\dsh workspace\android-sdk"      # 需含 build-tools/34.0.0 与 platforms/android-34
$env:A7R3_R8_JAR = "C:\dsh workspace\r8\r8-9.5.34.jar"   # 可选，见下
python build_apk.py
# 产物：out/A7R3Probe.apk
```

新 JDK 用 `javac 21 --release 8` 编出来的匿名内部类，会让 build-tools 34 自带的
R8 8.2 在 d8 阶段抛 NPE（`u2.<init>: String.length() ... null`）。用 Google Maven
上的新 R8 即可（`com.android.tools.r8.D8`，jar 直接 `-cp` 调用），不设
`A7R3_R8_JAR` 时回退到 build-tools 自带 d8。

## v1.3 变更（本仓库 fork）

- 机型自动识别：`ILCE-7RM3` / `ILCE-7RM3A`，分别用各自的 libdl 偏移与
  `prebuilt/`、`prebuilt/r3a/` 下的 SO/KO/探针/LUT
- LUT 6 包合并成单一 bundle 走 `/tmp_bt/a7r3_looks.bin`，并尝试复制到卡 `LUT/`
- 版本号 1.3.0 / versionCode 18（同 debug 签名，可直接覆盖 v1.2.1 升级）

## v1.3.6 变更（A7R3A 实机通过）

| 项 | 内容 |
|---|---|
| 机型选择 | 注入页「机型」三档：自动 / A7R3 / A7R3A，记住选择。**A7R3A 必须手选**（机身 USB 型号串不区分 R3A，自动会落到 A7R3 档） |
| USB PID | MSC：A7R3 `0x0BFF`、A7R3A `0x0D99`；服务模式都是 `0x0336` |
| 授权 | 未授权时最多重试 3 次，日志打印 `[usb] 授权回调 granted=` |
| LUT | A7R3A 合并 60 looks（内核上限 64），A7R3 18；合并包走 `/tmp_bt/a7r3_looks.bin` |
| 拷卡 | 只认带 `DCIM` 的挂载点，排除 `/etc /setting /cert /lens /system /log` 等固件 vfat 分区 |

实测（2026-12-07，ILCE-7RM3A fw 1.00）：手机 OTG 注入成功，
相机侧 `cat=60 / en=11111 / mask=f`，第 7 大类菜单可正常使用。

踩过的坑（按发现顺序）：

1. MSC PID 写死 `0x0BFF` → A7R3A 是 `0x0D99`，App 报"找不到相机"；
2. 切换后服务模式 `0x0336`，但需要**第二次 USB 授权**，超时会失败；
3. 自动机型识别把 R3A 认成 A7R3，装了 A7R3 的 `.ko` → 内核 `-22` 拒绝；
4. `find_card_mounts` 把所有 vfat 当卡，LUT 被拷进 `/etc /setting /cert /lens`。
## 桌面项目发新版后，怎么同步这个 APK

两个脚本，四步：

1. 桌面仓库（A7R3A-expanded-menu）发版，确认 dist/addon_lut.so、prebuilt/a7r3_fl4_r3a*.ko、lut/*.bin 已更新；
2. 同步资产（先 --dry 看差异）：

   `powershell
   python android/A7R3Probe/sync_r3a.py --dry
   python android/A7R3Probe/sync_r3a.py
   `

   --repo 可指定桌面仓库路径（默认 %A7R3A_REPO% 或 C:\Users\12198\Desktop\A7R3A-拓展菜单）。
   脚本会校验：.so 是 ELF、.ko 带 3.0.27 vermagic、LUT 是 ZVLOOK01 且合计 ≤ 64 looks。

3. 提版本 + 构建（versionCode 自动 +1，改 UI 版本串，产出 out/A7R3Probe.apk）：

   `powershell
   $env:A7R3_JDK = "C:\tools\jdk21"
   $env:A7R3_SDK = "C:\dsh workspace\android-sdk"
   $env:A7R3_R8_JAR = "C:\dsh workspace\r8\r8-9.5.34.jar"
   python android/A7R3Probe/release_a7r3a.py --version 1.4.1
   `

4. 发布（提交、推送、建 release、传 APK，tag = 1.4.1）：

   `powershell
   python android/A7R3Probe/release_a7r3a.py --version 1.4.1 --publish
   `

   发布用 git 里已保存的 GitHub 凭据；--repo-slug 可换目标仓库，--branch 默认 eat/a7r3a。

只改文档、不动资产时，跳过第 2 步直接第 3、4 步即可。
## 版本策略

调试期的构建**不升版本、不发 release**：

| 概念 | 规则 |
|---|---|
| ersionCode | 每次重打包 +1（Android 覆盖安装要求单调递增），仅内部用 |
| ersionName | 只在里程碑变更，如 1.5.0 |
| GitHub Release | 只在里程碑打 tag + 发布；中间调试产物直接覆盖本地 APK |
| 作废版本 | 发现问题的中间版本（如 1.4.x）直接删除 release 和 tag，不留在列表里 |

当前正式版：**v1.6.0 — A7R3A INJECTOR**。

## v1.6.0 变更（本仓库 fork）

- 改名 **A7R3A INJECTOR**，包名 **`com.a7r3a.injector`**：独立应用，安装不会覆盖
  上游 A7R3 Pro 或旧的 A7R3Probe；旧版数据不会迁移；
- 新界面：浅灰底 + 白卡片 + 底部三标签 **注入 / 图库 / 设置**；
  - 注入页：标题「一键注入扩展菜单」、机型支持 `A7RM3A`、SO / KO 只显示
    「内置（随 APK）」、一键注入（默认带 LUT）+ 退出插件、运行日志（右上导出）；
  - 图库页：同一风格（导入 / 重选目录 / 3 列网格 / 空态卡片 / 照片日志导出）；
  - 设置页：软件版本、**暗色模式（跟随系统 / 白天 / 黑夜）**、
    **鸣谢 Kevin**（a7r3-ram-extension-menu）、**鸣谢 YN**（a7r3-toolkit）、
    GitHub 仓库、交流 QQ 群 `922040981`、检查版本更新并下载安装；
- SO / KO 固定内置：删除 GitHub 同步与本地覆盖入口，`PythonRuntime` 也不再叠加
  `files/overrides/r3a`；
- 重绘图标；versionCode 31 / versionName 1.6.0。

## v1.5.2 变更（本仓库 fork）

- 机型只保留 **ILCE-7RM3A**：注入页去掉「自动 / A7R3」，`m2_deploy.py` 拒绝
  其它 `--model`；包内 R3 资产（`demo_native_tab7_ram.so`、`a7r3_fl4.ko`、
  `a7r3_lut_probe.ko`、`prebuilt/lut/`、`prebuilt/archive/`）全部删除；
- 注入页新增「SO / KO 来源」：**内置**（随 APK）/ **GitHub**（拉最新 Release
  zip，失败回退 raw/main）/ **本地**（文件选择器，导入前校验 ELF 与 vermagic）；
  覆盖文件在 `files/overrides/r3a/`，「恢复内置」一键清掉；
- 新增 `INTERNET` 权限（仅用于 GitHub 同步）；APK 13.10 MB → 12.72 MB；
- versionCode 30 / versionName 1.5.2（同 debug 签名，可覆盖 v1.5.1）。

## v1.5.1 变更（本仓库 fork）

- 随包 `addon_lut.so` 同步桌面 **V1.40**：UI 60fps 加速、LUT 高光/阴影与 13 档细调、
  单色 look 保护、EV 拨盘去重、恢复默认二次确认、高光标题修复；
- `.ko` / 站点探针 / LUT 包未变（内核 ABI 不变）；
- versionCode 29 / versionName 1.5.1（同 debug 签名，可直接覆盖 v1.5.0）。
