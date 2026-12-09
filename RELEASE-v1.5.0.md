# A7R3Probe v1.5.0 — 增加 ILCE-7RM3A（A7R3A）支持

单 APK，内置 CPython 运行时，不依赖 Termux / 电脑：切换 USB 模式 → 0336 认证 →
按机型加载内核模块与菜单 `.so` → 注入 LUT。

> 这是 A7R3A 支持的**首个正式版本**。1.4.x 是调试期的构建，已全部作废（release 已删除）。

## 机型差异（实机实测）

| 项 | ILCE-7RM3 | **ILCE-7RM3A** |
|---|---|---|
| 大容量存储 PID | `0x0BFF` | **`0x0D99`** |
| 服务模式 PID | `0x0336` | `0x0336` |
| libdl `dlopen` / `dlerror` | `0xBC9` / `0xE05` | **`0xBB1` / `0xDED`** |
| libc `svc` | `0x24F78` | `0x24F78` |
| 随包菜单 SO | `demo_native_tab7_ram.so` | `addon_lut.so`（A7R3A-expanded-menu V1.32 构建） |
| 随包内核模块 | `a7r3_fl4.ko` | `a7r3_fl4_r3a.ko` |
| RAM LUT 上限 | 18 | **64**（随包 6 包 60 look） |

**A7R3A 必须在注入页手选机型**：机身 USB 型号串不区分 R3A，自动识别会落到 A7R3 档，
装错内核模块会得到 `patch or rollback failed: -22`。

## 本次功能

- 注入页新增「机型」三档：自动 / A7R3 / A7R3A（选择会记住）
- LUT 多包：逐包上传 + `/tmp_bt/a7r3_packs.txt` 索引，菜单里**保留包名分类**
- 加载顺序：**SD 卡 → RAM 多包 → RAM 单包**（卡里那份是权威集合）
- USB：MSC 认 `0x0BFF/0x0D99` 并按接口类兜底；服务模式只认 `0x0336`；授权最多重试 3 次
- 诊断日志：`SDK_LUT_SRC`（1=RAM 多包 / 2=SD / 3=RAM 单包）、`[usb]` 授权与打开过程

## 实测记录（2026-12-07，ILCE-7RM3A fw 1.00）

```
[*] 机型（手动选择）: A7R3A -> dlopen=0xbb1 dlerror=0xded
SDK_LUT_TRY=0x42004c          ← 读卡 B:\LUT
SDK_LUT_PACK=0xf0f … ×6       ← 6 个包
SDK_LUT_RC_BEGIN=0x3c0000     ← 60
SDK_LUT_PACKNUM=0x6
SDK_LUT_SRC=0x20006           ← 来源 = SD 卡
SDK_LUT_READY=0x1003c
内核：gen=3 sel=0 mask=f cat=60 en=11111
```

卡不在/未就绪时同一份日志会显示 `SRC=0x1`（RAM 多包），仍是 6 包 60 条。

## 已知限制

- 手机在服务模式下**写不了内存卡**：相机 shell 的 `/proc/mounts` 里没有 SD 挂载点
  （只有 `nflasha*` 与 `/tmp_bt`），卡只有相机自己的文件 API 看得见。
  要让 LUT 重启后还在，只能用电脑把 `lut/*.bin` 拷到卡 `LUT\`。
- 勾选 LUT 会 `insmod` 内核模块，**进程内无法卸载**，恢复原厂需拔电池。
- 部分 ROM 不允许 `detachKernelDriver`（报 `BUSY`），只能换机或 root。
- 每次开机都要重新注入（纯内存，不写 Flash）。

## 来源与许可

| 上游 | 用途 | 许可 |
|---|---|---|
| [YN-error/a7r3-toolkit](https://github.com/YN-error/a7r3-toolkit) | 单 APK 框架（CPython 运行时、UsbBridge、Termux 脚本、pmca 驱动） | **GPL-3.0** |
| [1219864497a-tech/A7R3A-expanded-menu](https://github.com/1219864497a-tech/A7R3A-expanded-menu) | A7R3A 的菜单 `.so`、FL4 内核模块、站点探针 | 代码 MIT |
| [dino2048/ZV-E10-Custom-LUT](https://github.com/dino2048/ZV-E10-Custom-LUT) | LUT 素材（经 YN-error `prebuilt/lut/` 移植） | **GPL-3.0** |
| [Kevin2651486613/a7r3-ram-extension-menu](https://github.com/Kevin2651486613/a7r3-ram-extension-menu) | 菜单与注入链的原始实现 | 见其仓库 |

本仓库按上游 **GPL-3.0** 分发，源码随 APK 提供；非官方修改，不提供担保，仅面向个人自用。

## 安装

1. 下载 `A7R3Probe-v1.5.0.apk`，覆盖安装（同 debug 签名）；
2. 相机 `MENU → 设置 → USB连接 → 大容量存储`，OTG 连接；
3. 注入页「机型」选 **A7R3A**，按需勾选「启用 LUT」；
4. 点「一键注入」，两次授权弹窗都点允许；
5. 相机第 7 大类 → 第 2 页 → 「刷新 SD 卡 LUT 包」→ 应显示 6 个包 / 60 个 LUT。

## 校验

```
A7R3Probe-v1.5.0.apk
sha256 = ec9c2eb616c96de414e7c77ad014c9d4b9d53cda9df251fecf8f1099ef01c5f1
```
