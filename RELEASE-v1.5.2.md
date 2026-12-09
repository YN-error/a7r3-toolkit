# A7R3Probe v1.5.2 — 只支持 A7R3A + SO/KO 三种来源

## 机型：只剩 A7R3A

- 注入页「机型」不再有「自动 / A7R3 / A7R3A」三档，固定为 **ILCE-7RM3A**；
- 包内 A7R3 资产全部移除：`demo_native_tab7_ram.so`、`a7r3_fl4.ko`、
  `a7r3_lut_probe.ko`、`prebuilt/lut/`（18 条 R3 风格包）与 `prebuilt/archive/`；
- Python 侧同一道门：`m2_deploy.py` 收到非 `A7R3A` 的 `--model` 直接退出（rc=2），
  未指定时也按 A7R3A 走。

## SO / KO 三种来源

注入页新增「SO / KO 来源」，三选一：

| 来源 | 做法 |
|---|---|
| **内置**（默认） | APK 自带当前版本：`addon_lut.so`（V1.40，535,568 B）+ `a7r3_fl4_r3a.ko`（15,992 B）+ 探针 + 6 个 LUT 包 |
| **GitHub** | 「GitHub 同步」拉取本仓库最新 Release 的 zip，解压出 `dist/addon_lut.so`、`prebuilt/*.ko`、`lut/*.bin`；Release 没有资产时回退 `raw/main` 下载 SO/KO/探针 |
| **本地** | 「选 SO / 选 KO」打开系统文件选择器，导入前校验 ELF 魔数，KO 还要求 `vermagic=3.0.27`；不合格直接拒绝 |

- 覆盖文件放在 App 私有目录 `files/overrides/r3a/`，每次注入前由
  `PythonRuntime.ensure()` 复制到运行时脚本树，**不改 APK、不写卡**；
- 「恢复内置」一键清掉覆盖目录，回到随包版本；
- 状态行实时显示当前来源与文件大小，导入/同步日志带 SHA-256 前 12 位。

## 其它

- 新增网络权限 `INTERNET`（仅用于 GitHub 同步）；
- APK 体积 13.10 MB → **12.72 MB**（去掉 R3 资产）；
- versionCode 30 / versionName 1.5.2（同 debug 签名，可直接覆盖 v1.5.1）。

## 资产

| 文件 | 说明 |
|---|---|
| `A7R3Probe-v1.5.2.apk` | 单 APK，内置 CPython 运行时，覆盖安装即可 |

## 来源与许可

| 上游 | 用途 | 许可 |
|---|---|---|
| YN-error/a7r3-toolkit | 单 APK 框架（CPython 运行时、UsbBridge、pmca 驱动） | GPL-3.0 |
| 1219864497a-tech/A7R3A-expanded-menu | A7R3A 的 SO / KO / 探针 / LUT | 代码 MIT |
| dino2048/ZV-E10-Custom-LUT | LUT 素材（经 YN-error 移植） | GPL-3.0 |

只改内存、不写 Flash；非官方修改，不提供担保，仅面向个人自用。

## 校验

- `A7R3Probe-v1.5.2.apk` sha256：`3c966c48d9e610a6a09281e9a9552f76027729ce74b2ebbf1f35760935094eda`
- 内置 `addon_lut.so`（V1.40）：`7d8695c7d40dcfc91fe14a415064e7f0592a704f0c26d03c6423d9ccb1896e48`
- 内置 `a7r3_fl4_r3a.ko`：`b8712325bd89ac7fbeac6c883b4c67f0f95152ff9f17b644a0dc33524ee13088`
