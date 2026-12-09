# 更新记录 / CHANGELOG

本项目遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

---

## 相对上游的完整差异

基线：[Kevin2651486613/a7r3-ram-extension-menu](https://github.com/Kevin2651486613/a7r3-ram-extension-menu) 的 `main` 分支。

**上游的 `mobile/` 安卓链路来自协作者 xyd779110951 的 [PR #1](https://github.com/Kevin2651486613/a7r3-ram-extension-menu/pull/1)**（`inject.py` / `m1_switch.py` / `m2_deploy.py` / `selftest.py` / `keystone.py`）。本仓库的手机注入是在这套地基上改的，不是从零实现。上游另有一条未合并的 A7R3 Pro 安卓注入器方案（玖熙 [PR #3](https://github.com/Kevin2651486613/a7r3-ram-extension-menu/pull/3)），与本仓库的 `A7R3Probe` 相互独立。

### 产物

| 文件 | 上游 | 本仓库 | 说明 |
|---|---:|---:|---|
| `prebuilt/demo_native_tab7_ram.so` | 160,180 B | **377,820 B** | 换成本地产线完整版：两页拓展菜单、6 包 LUT 扫描表、4 个快门音效、回放残影守卫 |
| `prebuilt/a7r3_fl4.ko` | 17,408 B | **17,284 B** | 双缓冲热加载版，取消原先 8 次刷新上限 |
| `prebuilt/a7r3_lut_probe.ko` | 3,856 B | 3,856 B | 未改动 |
| `prebuilt/lut/` | 1 包 18 组 | → **6 包 60 条** | Sony / Fuji / Kodak / Leica / Ricoh / Lumix；按 `a7r3_looks_<brand>.bin` 整目录上传，主插件内置扫描表逐个识别 |

### 代码

**`mobile/termux/m2_deploy.py`（7,962 → 13,119 B，+139 / −3 行）**

- `_TeeOut`：把 stdout 镜像到 `~/m2.log`。`termux-usb` 会吞掉子进程输出，否则所有 `STG*` 日志丢失
- `sys.stderr` 同样镜像，并在 `cmd_deploy` 外包 `traceback.print_exc()`，失败时日志里有完整调用栈
- `_install_sha256_stub`：用 `hashlib` 顶掉 `Cryptodome.Hash.SHA256`
- **pyusb 缺失修复**：`deploy_ram` 里 `from pmca.usb.driver.generic import libusb` 在 Termux 会失败，导致整块 import 中断、`SonySenserCamera` 等符号全变 `None`，部署时抛 `TypeError: 'NoneType' object is not callable`。改为在 `_USB_IMPORT_ERR` 之后把符号重新注回
- **LUT 自动加载**：默认 `insmod prebuilt/a7r3_fl4.ko`，并上传 `prebuilt/lut/default-18-film.bin` 到 `/tmp_bt/a7r3_looks.bin`
- **`~/a7r3/looks.bin` 覆盖**：放自己的 `ZVLOOK01` 包即可替换默认 18 组
- **标记文件开关**：`.no_lut`（只注菜单）、`.diag`（挂载点 / shell 写 / SCSI `ep0`+`ep1` 自检）。不用环境变量——`termux-usb` 拉起的进程继承不到
- **`os._exit` 硬退出**：libusb1 的 finalizer 在 Python 3.14 解释器退出时会断言失败，成功部署后也喷一段 traceback，改为跳过 atexit

**`mobile/termux/inject.py`（+1 / −1 行）**

- `python3` → `python3 -u`，避免子进程输出被缓冲吞掉

**`mobile/termux/quit.py`（新增）**

- 上游没有「退出插件」入口。用 `termux-usb` 取 fd，写 `/tmp_bt/addon_quit`，由 `.so` 的 worker 逐项 disable hook

**`tools/deploy_ram.py`（+27 / −13 行）**

- `cmd_probe_lut`：`rmmod` 加 30 秒超时捕获，并在之后查 `/proc/modules` 复核探针是否真的卸载；返回码 0 / 2（仍在）/ 3（终端无响应）。上游是直接 `rmmod` 后 `return 0`，终端静默时无法判断
- `main()`：`--lut-bundle` 的默认回退路径改为 `prebuilt/lut/default-18-film.bin`

**`android/A7R3Probe/`（新增）**

- 本仓库自带一套安卓前端：首页 / 注入页 / 照片浏览三块，`MainActivity` 约 1,560 行
- 通过 `com.termux.RUN_COMMAND` 调起 Termux，`build.ps1` 免 Gradle 构建（aapt2 → javac → d8 → zipalign → apksigner）
- 与上游未合并的 A7R3 Pro 方案（PR #3）无代码关系

### 文档（新增）

`README.md`、`DISCLAIMER.md`、`CREDITS.md`、`CHANGELOG.md`、`docs/INSTALL_ANDROID.md`、`docs/INSTALL_PC.md`、`docs/TROUBLESHOOTING.md`。上游的 `docs/ARCHITECTURE.md` 等保留原样。

---

## v1.7.0 — 2026-12-09（UTC+8）

同步桌面 **V1.70**：随包 SO/KO 与桌面完全一致（ddon_lut.so 626,076 B、7r3_fl4_r3a.ko 18,808 B、探针 16,904 B），4:3 实验已从桌面回滚，SO 回到 14bit 基线。

### 变更

- 内置资产更新：prebuilt/r3a/ 三个模块换为 V1.70 构建（6 包 LUT 不变，60 looks）；
- 版本 `versionName 1.7.0` / `versionCode 32`，界面副标题 v1.7.0；
- 桌面侧注入链修复（自提权 / 单进程绑还驱动 / `on_wait_senser`）不改变手机端接口；
- 发布说明附上游 `.zplook` 风格包链接（nolan2628/ZVE10-Plugin）。

## v1.6.0 — 2026-12-09（UTC+8）

改名为 A7R3A INJECTOR，界面重做。

### 变更

- 应用/APK/Release 资产统一为 **A7R3A INJECTOR**，包名改为 **`com.a7r3a.injector`**
  （独立应用，不再覆盖上游或旧版；旧版数据不迁移）；
- 新 UI：浅灰底 + 白卡片 + 底部三标签 **注入 / 图库 / 设置**；
  - 注入页单屏：机型支持 A7RM3A、SO/KO 仅显示内置、一键注入（默认带 LUT）+ 退出、日志导出；
  - 图库页改成同一风格（导入 / 重选目录 / 网格 / 空态 / 照片日志导出）；
  - 设置页：版本、暗色模式（跟随系统 / 白天 / 黑夜）、鸣谢 Kevin 与 YN、GitHub 仓库、
    QQ 群 922040981、检查版本更新；
- SO / KO 固定使用内置资源（V1.40 SO + R3A KO + 6 包 LUT），移除 GitHub 同步与本地覆盖；
- 重绘应用图标；去除 UI 中 A7R3/A7RM3 旧机型字样；
- versionCode 31 / versionName 1.6.0。

### 产物

| 文件 | 说明 |
|---|---|
| `A7R3A-INJECTOR-v1.6.0.apk` | 单 APK，内置 CPython 运行时 |

## v1.5.2 — 2026-12-09（UTC+8）

只保留 A7R3A，并让 SO / KO 可切换来源。

### 变更

- 机型固定 ILCE-7RM3A：UI 去掉「自动 / A7R3」；`m2_deploy.py` 对非 A7R3A 的
  `--model` 直接退出；包内 R3 资产全部移除（菜单 SO、`a7r3_fl4.ko`、
  `a7r3_lut_probe.ko`、`prebuilt/lut/`、`prebuilt/archive/`）
- SO / KO 三来源：内置（APK）、GitHub（最新 Release zip，回退 raw/main）、
  本地（系统文件选择器 + ELF/vermagic 校验）；覆盖文件在 `files/overrides/r3a/`，
  「恢复内置」可清空
- 新增 `INTERNET` 权限，仅用于 GitHub 同步

### 产物

| 文件 | 大小 | sha256 |
|---|---:|---|
| `A7R3Probe-v1.5.2.apk` | 见 Release | 见 Release |

## v1.5.1 — 2026-12-08（UTC+8）

同步 A7R3A 拓展菜单 **V1.40** 的菜单模块。

### 变更

- 随包 `prebuilt/r3a/addon_lut.so` 换成 V1.40（535,568 B）：UI 60fps 加速、
  LUT 高光/阴影 + 13 档细调、单色 look 保护、EV 拨盘去重、恢复全部默认的二次确认、
  「LUT 高光」标题修复
- `a7r3_fl4_r3a.ko` / 站点探针 / 6 个 LUT 包未变（内核 ABI 不变，拔电池即恢复）
- `SHA256SUMS` 补上 `prebuilt/r3a/` 的 SO / KO / 探针 / LUT 哈希

### 产物

| 文件 | 大小 | sha256 |
|---|---:|---|
| `A7R3Probe-v1.5.1.apk` | 13,095,573 B | `7d1b6d60e7361646ebaaae3cb1b46ceb96f95b399999cbf8081774aa9e046334` |

> v1.3.x / v1.4.x / v1.5.0 的逐版记录见 GitHub Releases；本文件从 v1.5.1 起继续维护。
## v1.2.1 — 2026-12-05（UTC+8）

维护版，功能与 v1.2.0 相同。

### 变更

- 发布 APK 关闭 `android:debuggable`，`run-as` 随之失效
- APK 内置 `deploy_ram.py` 更新到带 `--lut-pack-dir` 的版本（v1.2.0 打包时，这个修复还没进仓库）

### 仓库

- `android/A7R3Probe/` 换成本版真实源码（`MainActivity` / `InkUi` / `PythonRuntime` / `UsbBridge`），不再是 v1.1.1 单 Activity 版
- `build.ps1` 改为仓库内自包含，运行时资源放 `build-assets/`，不入库；缺失时先列清单再退出
- 可复现性：同样资源构建出的 APK，88 个包内条目与发布产物逐字节一致，仅 zip 时间戳与签名块不同

### 未验证

- 关闭 debuggable 后的注入流程未接相机复测。Java 层启动、USB 枚举、界面都正常；Python 子进程要等相机 fd 才会启动，这一步没触发

---
## v1.2.0 — 2026-12-05（UTC+8）

**单 APK 全内置，LUT 扩到 6 包 60 条。** 这一版主要改手机端，相机侧只做产物同步。

### 新增

- **单 APK 内置运行时**：`A7R3Probe` v1.2.0（versionCode 16）不再依赖 Termux 与 Termux:API，内置裁剪版 CPython 3.14.10、keystone、libusb 与 usb1，注入逻辑全部在应用内完成
- **LUT 扩到 6 包 60 条**：Sony 10 / Fuji 12 / Kodak 15 / Leica 12 / Ricoh 6 / Lumix 5，整目录上传到 `/tmp_bt/a7r3_looks_*.bin`
- **界面重做**：纸色底、白卡黑边、紫色强调的「黑白漫画 / P5」方向；卡片撕纸边、页眉紫斜块与白描边五角星
- **注入页说明可折叠**：「一键注入扩展菜单」与「启用 LUT」两段长说明默认收起，点箭头展开；LUT 不可卸载的风险常驻在外，不随折叠隐藏

### 变更

- 主插件 `.so` 332,228 → **377,820 B**（两页拓展菜单，6 包扫描表）
- `m2_deploy.py` / `deploy_ram.py`：LUT 由单文件改为目录上传，保留 `a7r3_looks_<brand>.bin` 原名
- `SHA256SUMS` 与 `prebuilt/README.md` 同步 6 包哈希

### 修复

- 旧版单包 `default-18-film.bin` 升级后残留：`PythonRuntime.ensure()` 启动时主动删除
- 说明文字过长挤占按钮空间

### 实测

- 发布后补测：手机 App「一键注入」与电脑端脚本两条链路均通过，相机两页拓展菜单 + 6 包 LUT 正常

### 已知空缺

- LUT 对 RAW / 视频 / HDMI 外录 / S-Log 的作用仍未实测
- APK 构建工程未随仓库同步，Releases 只提供编译产物

---
## v1.1.1 — 2026-12-03（UTC+8）

行为调整：**默认只注入菜单，LUT 改为显式开启**。原因是 LUT 内核模块一旦加载就无法机内卸载，而此前手机端是默认加载、电脑端是默认不加载，两条路的默认值相反，手机反而是最容易误操作的一端。

- **`m2_deploy.py`**：新增 `--with-lut` 参数，默认不再 `insmod a7r3_fl4.ko`
- **`inject.py`**：透传 `--with-lut`，启动时打印 `mode:` 一行说明本次是「仅菜单」还是「菜单 + LUT」
- **注入前自检**：读 `/proc/<im.elf pid>/maps`，若已有 `addon_ram*` 映射直接拒绝并提示拔电池冷启动（返回码 8），不再等到 `SDK_TAB7_BAD_ROOT` 才报错
- **LUT 前置探针**：`--with-lut` 时先跑 `a7r3_lut_probe.ko` 检查四管线可写性，失败则不加载并提示断电；探针在 `a7r3_fl4` 加载**之前**运行，避免对着已打补丁的地址误判
- **APK**：versionCode 15 / versionName 1.1.1，注入页新增「启用 LUT（加载内核模块）」勾选项，默认不勾，旁边标注需拔电池才能清除
- **`mobile/oneclick-inject.sh` / `oneclick-quit.sh` / `setup.sh`** 纳入仓库；`oneclick-inject.sh` 支持参数透传，`setup.sh` 不再内联旧版脚本
- **文档**：新增「装之前：哪些能退，哪些只能拔电池」能力矩阵、「前置条件 → 违反后果」对照表、「LUT 作用范围（实测）」表；`SHA256SUMS` 覆盖四个产物；仓库定位与文风按「固件侧扩展为主、注入方式为辅」重写

---

## v1.1 — 2026-12-03（UTC+8）

**首个完整功能版：LUT 四管线全链路跑通。**

### 新增

- **LUT 四管线内核模块加载**：注入时自动 `insmod a7r3_fl4.ko`，挂载色彩矩阵 / 系数 / 3D 网格 / Gamma 四条管线
- **18 组内置电影风格**：`prebuilt/lut/default-18-film.bin`（38,832 B，`ZVLOOK01` 格式），注入时自动上传到 `/tmp_bt/a7r3_looks.bin`
- 注入引擎升级为 **332,228 B** 完整版 `.so`（含第 7 类第 3 页 LUT 界面、4 个快门音效、回放残影守卫），替代原 141,096 B 基础版
- `A7R3 Probe` v1.1（versionCode 14）

### 修复

- **定位写入超时根因**：`/tmp_bt` 必须由相机自身挂载（蓝牙启用时 BTUtils 挂载 `size=1024k` tmpfs）。若由脚本 `mount -t tmpfs` 新建，`im.elf` 的文件服务句柄指向挂载前路径，`writeFile` 必然超时。已在文档与启动检查中体现
- 环境变量无法穿透 `termux-usb`（脚本运行在 Termux:API 进程），开关一律改为标记文件
- LUT 包上传时 `check_tmpbt_space` 的空间判定在 1 M 挂载下会误报，改为按实际需要计算
- Python 3.14 下 libusb1 finalizer 在解释器退出时抛 `AssertionError`，改为跳过 atexit 硬退出
- `mobile/termux/quit.py` 未被打入发行包，导致「退出插件」失败

### 文档

- `docs/INSTALL_ANDROID.md` / `docs/INSTALL_PC.md` / `docs/TROUBLESHOOTING.md`
- 把「相机蓝牙必须打开」提升为首要前置条件

---

## v1.0 — 2026-12-03（UTC+8）

**安卓首版，菜单主体可用。**

### 新增

- 安卓免 root 注入链路：`termux-usb` 获取 fd → `libusb_wrap_sys_device` → 复用上游 `deploy_ram.py`
- `A7R3 Probe` APK v1.0（versionCode 13）：首页 / 注入页 / 照片浏览 / 一键注入 / 退出插件
- Termux 部署脚本 `setup.sh`、自检 `selftest.py`
- 发行包 `A7R3-Toolkit-v1.0.zip`

### 修复

- Termux 环境无 `pyusb` 时，`deploy_ram.py` 整块 `import` 失败导致 `SonySenserCamera` 等符号被置为 `None`，部署阶段抛 `TypeError: 'NoneType' object is not callable`。改为在 `m2_deploy.py` 中重新注入符号

### 已知问题

- 仅注入 141,096 B 基础版 `.so`，无 LUT 页面
- 注入偶发超时，未定位原因（v1.1 已解决）

---

## 上游基线

本项目基于上游 **v2.2.2-native-tab7**（commit `9a36cae`）。上游自身的历史记录请见 [Kevin2651486613/a7r3-ram-extension-menu](https://github.com/Kevin2651486613/a7r3-ram-extension-menu) 的 releases。
