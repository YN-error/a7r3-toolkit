# A7R3 Toolkit · 纯 RAM 拓展菜单

尝试在 **Sony α7R III（ILCE-7RM3）** 上叠加一层运行时扩展：第 7 类「拓展菜单」+ 自定义 LUT。这是非官方手段，能做什么、不能做什么，下面尽量写清楚。

不写 Flash、不改固件文件。所有改动只存在于运行内存，**关机或拔电池即完全恢复原厂**。

需要先说明：**菜单主体可以在机内退出，但 LUT 内核模块无法卸载，只能靠断电清除**。这张表建议在动手前看完。

---

## 装之前：哪些能退，哪些只能拔电池

| 组件 | 能否机内退出 | 退出方式 | 断电后 |
|---|---|---|---|
| 拓展菜单（两页） | **能** | `quit.py` 或 App「退出插件」，写 `/tmp_bt/addon_quit`，逐项还原 GOT / vptr | 消失 |
| 快门音效 / 残影守卫 | **能**，随菜单主体一并 disable | 同上 | 消失 |
| LUT 四管线 `a7r3_fl4.ko` | **不能**。`exit` 指针为 0，`rmmod` 静默失败 | **仅断电** | 消失 |
| 全部 | — | — | **回原厂** |

用一句话概括：**只想试菜单，随时可以退；一旦加载了 LUT，本轮就只能靠拔电池收场。**

---

## 前置条件：不满足会发生什么

| 条件 | 不满足时 |
|---|---|
| 固件 v3.10（`CX62001_CN2`） | 型号 / 版本校验拒绝，**不写入任何东西**（安全失败） |
| 相机蓝牙开启 | `/tmp_bt` 未被 BTUtils 挂载，`im.elf` 文件服务句柄失效，**写入必然超时** |
| 电量 ≥ 40% | 中途掉回充电模式，USB 断开，可能需要断电重启 |
| 未重复注入 | `SDK_TAB7_BAD_ROOT` + 一堆 `*_MISMATCH`，必须拔电池冷启动 |

---

## 这套东西由什么组成

| 组件 | 作用 | 落点 |
|---|---|---|
| `demo_native_tab7_ram.so` | 第 7 类拓展菜单宿主：两页菜单、触摸手势、HUD、快门音效、LUT 控制界面 | 相机运行内存 |
| `a7r3_fl4.ko` | LUT 内核模块：挂载 BIONZ X 的 4 个色彩管线（色彩矩阵 / 系数 / 3D 网格 / Gamma） | 相机内核 |
| `lut/` | 6 包 60 条 `ZVLOOK01` 风格包 | 相机 `/tmp_bt/a7r3_looks_*.bin` |
| 注入器 | 把上面三样送进去 | 电脑或手机 |

注入器负责的事情很窄：让相机进 USB Service Mode、把文件写进相机内存、触发加载。从实测看，电脑与手机两条路送入相机的是同一份产物。

---

## LUT 作用范围（实测）

四管线挂在 ISP 上，不同输出走不走得到这里并不一样。下表只写**实际拍过并确认**的项，没测的一律写「未测」，不做推测。

| 输出 | LUT 生效 | 依据 |
|---|---|---|
| 实时取景 / EVF | ✔ | 目视确认 |
| 直出 JPEG | ✔ | 同场景开关对比 |
| RAW（.ARW） | **未测** | — |
| 视频（XAVC S） | **未测** | — |
| HDMI 外录 | **未测** | — |
| S-Log / HLG 下 | **未测** | — |

样张（同场景、同参数、同白平衡，LUT 关 / 开各一份 JPEG + RAW，保留 EXIF）目前还没有整理，也还没有放进 Releases。这一项是空缺，后续补上。

---

## 基于什么项目

| 来源 | 说明 |
|---|---|
| [Kevin2651486613/a7r3-ram-extension-menu](https://github.com/Kevin2651486613/a7r3-ram-extension-menu) | 上游主项目（GPL-3.0）。拓展菜单 SDK、Tab7 原生菜单宿主、LUT 内核模块、`ZVLOOK01` 加载链路、桌面端 `deploy_ram.py` 全部来自这里 |
| [ma1co/Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE) | Sony USB Service Mode / Senser 协议的先行研究（MIT） |
| [dino2048/ZV-E10-Custom-LUT](https://github.com/dino2048/ZV-E10-Custom-LUT) | BIONZ X 4 管线自定义 LUT 架构、`ZVLOOK01` 包格式参考（MIT） |

上游的 `mobile/` 安卓链路由协作者 **xyd779110951** 通过 [PR #1](https://github.com/Kevin2651486613/a7r3-ram-extension-menu/pull/1) 贡献，本仓库的手机注入是在这套地基上改的。

---

## 相对上游改了什么

**产物换代**

| 文件 | 上游 | 本仓库 |
|---|---:|---:|
| `demo_native_tab7_ram.so` | 160,180 B | **377,820 B**（两页拓展菜单、6 包 LUT 扫描表、4 个快门音效、回放残影守卫） |
| `a7r3_fl4.ko` | 17,408 B | **17,284 B**（双缓冲热加载，取消原先 8 次刷新上限） |
| `a7r3_lut_probe.ko` | 3,856 B | 3,856 B（未改） |
| `prebuilt/lut/` | 1 包 18 组 | **6 包 60 条**（Sony / Fuji / Kodak / Leica / Ricoh / Lumix） |

另有一个 **141,096 B 的中间过渡版**（v1.0 时期基于上游基础版构建、还没有 LUT 页），保留在 `prebuilt/archive/` 作回退件，与上面的换代不是同一条线。

**代码**

- `m2_deploy.py`（7,962 → 13,119 B）：stdout / stderr 日志镜像、pyusb 缺失导致的符号丢失修复、LUT 自动加载与风格包上传、`looks.bin` 覆盖、标记文件开关、异常栈捕获、`os._exit` 跳过 libusb finalizer
- 新增 `quit.py`：上游没有「退出插件」入口
- `deploy_ram.py`：`cmd_probe_lut` 增加 `rmmod` 超时保护与 `/proc/modules` 卸载复核；LUT 改为目录上传（`--lut-pack-dir`，默认 `prebuilt/lut`）
- 自带 `android/A7R3Probe/`：一套安卓前端，与上游社区的 A7R3 Pro 方案（[PR #3](https://github.com/Kevin2651486613/a7r3-ram-extension-menu/pull/3)，未合并）互相独立。
  **v1.6.0 起改名 `A7R3A INJECTOR`（包名 `com.a7r3a.injector`，与旧版/上游并存），
  只支持 ILCE-7RM3A，SO / KO 固定使用内置资源**

逐个文件的差异与行数见 [CHANGELOG.md](CHANGELOG.md#相对上游的完整差异)。

---

## 功能

| 位置 | 功能 |
|---|---|
| 第 7 类 第 1 页 | 曝补波轮屏蔽、菜单触摸、原生 4:3、B 门 14-bit RAW、5GHz WiFi、相册焦点显示 |
| 第 7 类 第 2 页 | 水平仪 + 直方图同显、遮罩、快门音效、LUT 调整 / LUT 管理、恢复全部默认设置 |
| 全局 | 4 个快门音效、回放残影守卫 |

---

## 部署

**默认只注入菜单**。LUT 需要显式开启，因为开了就不能机内卸载。

### A. 电脑注入（Windows）

需要：Python 3.10+、USB 线、Zadig（装 libusb 驱动）。

```powershell
pip install -r requirements.txt

# 只注菜单（推荐先试这个）
python tools/deploy_ram.py deploy

# 加 LUT（开了要拔电池才能清）
python tools/deploy_ram.py deploy --with-lut
```

完整步骤见 **[docs/INSTALL_PC.md](docs/INSTALL_PC.md)**。

### B. 手机注入（安卓，免 root）

需要：安卓 8.0+、支持 OTG、OTG 转接线。

1. 安装 `A7R3A INJECTOR` 单个 APK（原 A7R3Probe；内部已带 CPython，不需要 Termux）
2. 相机开蓝牙 → 拔电池冷启动 → USB 设为「大容量存储」
3. OTG 接手机，打开 CinePivot → 注入 → 一键注入

App 里的「启用 LUT」是独立开关，默认关。打开后界面会提示需要拔电池才能清除。

完整步骤见 **[docs/INSTALL_ANDROID.md](docs/INSTALL_ANDROID.md)**。

---

## 注意事项

1. **固件必须是 v3.10**。校验不通过会直接拒绝，不会写入任何东西。
2. **相机蓝牙必须打开**。这是最容易踩的坑——BTUtils 只在蓝牙启用时才挂 `/tmp_bt` tmpfs，注入引擎写文件依赖这个挂载点。蓝牙关着时脚本会自己挂一个，但 `im.elf` 的文件服务句柄对不上，写入会超时。
3. **每次关机 / 拔电池后，拓展菜单就没了**。它只存在于内存里，想用就重新注入一次。
4. **LUT 内核模块无法机内卸载**。`exit` 指针为 0，`rmmod` 不生效，那部分钩子要拔电池才能清掉。
5. **不要重复注入**。相机里已有实例时再注一次会报 `SDK_TAB7_BAD_ROOT`，拔电池冷启动再跑。
6. **电量保持在 40% 以上**。
7. **不要在注入过程中拔线**。写内存时中断，轻则本次失败，重则相机需要断电重启。

---

## 免责声明

**使用本工具即表示你已阅读并接受 [DISCLAIMER.md](DISCLAIMER.md) 的全部内容。**

要点：

- 通过 USB Service Mode 操作相机**运行内存**，属于**非官方手段**，Sony 不支持、不认可
- 全程不写 Flash、不改固件，但**操作失误、意外断电、USB 中断仍有风险**，可能导致相机死机或需要拔电池
- **一切后果由使用者自行承担**
- 请勿用于商业用途或批量改装

---

## 致谢

- **Kevin2651486613** — 上游主项目作者。拓展菜单 SDK、Tab7 原生菜单宿主、LUT 内核模块、`ZVLOOK01` 加载链路、桌面端注入工具都是他的工作
- **xyd779110951（rochelimit）** — 上游 PR #1 作者，`mobile/termux/` 整套安卓链路由他贡献：`keystone.py`（用 `llvm-mc` + `ld.lld` + `llvm-objcopy` 替代 Termux 缺失的 keystone，输出与真 keystone 逐字节一致，`selftest.py` 内置三组基准）、`inject.py`、`m1_switch.py`、`m2_deploy.py`、`selftest.py`
- **玖熙（1445916）** — 上游 PR #2 / #4 作者，研究出 A7R3 的 BCM4339 打通三层区域限制后可以跑 5GHz 热点（2.4G 72 Mbps → 5G 433 Mbps）；PR #3 还附了 A7R3 Pro（Android OTG 注入器）的方案说明
- **ma1co** — Sony-PMCA-RE，USB Service Mode / Senser 协议研究的开路者
- **dino2048** — ZV-E10-Custom-LUT，BIONZ X 4 管线 LUT 架构参考
- **Bigrabbit057** — A7R3 双显 HUD 布局与显存结构研究
- **Derek2011cc / chocotan / robinshie / DavidBuchanan314** 等 Sony 逆向社区研究者
- **Termux / termux-api** 项目组

完整名单见 [CREDITS.md](CREDITS.md)。

---

## 许可

本项目遵循上游 **GPL-3.0**，见 [LICENSE](LICENSE)。

`A7R3 Probe` APK 为独立实现，不含上游代码。

Sony、α、ILCE-7RM3 等为 Sony Group Corporation 商标，本项目与其无任何隶属或授权关系。

---

## 仓库结构

```
a7r3-toolkit/
├── prebuilt/               固件侧产物（.so 菜单宿主 / .ko LUT 模块 / LUT 风格包）
├── src/                    上游 C 源码（菜单宿主、LUT 模块）
├── tools/                  注入工具链（deploy_ram.py、LUT 内核模块构建等）
├── mobile/termux/          手机注入链路（inject.py / m2_deploy.py / quit.py）
├── android/A7R3Probe/      手机注入用的安卓前端（Java + 资源 + build.ps1）
├── docs/                   安装、架构、排错文档
├── SHA256SUMS              产物哈希清单
├── README.md
├── CREDITS.md
├── DISCLAIMER.md
├── CHANGELOG.md
└── LICENSE
```
