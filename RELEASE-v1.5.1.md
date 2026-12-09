# A7R3Probe v1.5.1 — 同步 A7R3A 拓展菜单 V1.40

同步自 [A7R3A-expanded-menu](https://github.com/1219864497a-tech/A7R3A-expanded-menu) 的 **V1.40** 构建。

## 变更

- 随包 `addon_lut.so` 换成 **V1.40**：
  - 上游 v3.1 的 **UI 60fps 加速**（第 7 大类第 1 页开关，默认关、可随 `quit` 卸载）；
  - LUT 新增 **高光 / 阴影**，对比度/饱和度/高光/阴影统一 **-6..+6 十三档**，
    并加 **单色 look 保护**（饱和度自动归零）；
  - 上游 #5 **EV 拨盘去重**：屏蔽波轮时一次点击不再走两行/弹回取景页；
  - 「恢复全部默认设置」改为 **二次确认弹窗**（取消 / 确定恢复）；
  - 修「LUT 高光」标题空白（字符串 id 落进 LUT 行块导致被解析成 look 名）。
- `a7r3_fl4_r3a.ko`、站点探针、6 个 LUT 包 **未变**（内核侧 ABI 不变，拔电池即恢复）。
- 机型参数、注入流程、拷卡限制与 v1.5.0 完全一致：注入页「机型」手选 **A7R3A**，
  按需勾选「启用 LUT」，两次 USB 授权都要允许。

## 资产

| 文件 | 说明 |
|---|---|
| `A7R3Probe-v1.5.1.apk` | 单 APK，内置 CPython 运行时，覆盖安装即可 |

## 来源与许可

| 上游 | 用途 | 许可 |
|---|---|---|
| YN-error/a7r3-toolkit | 单 APK 框架（CPython 运行时、UsbBridge、pmca 驱动） | GPL-3.0 |
| 1219864497a-tech/A7R3A-expanded-menu | A7R3A 的 SO / KO / 探针 | 代码 MIT |
| dino2048/ZV-E10-Custom-LUT | LUT 素材（经 YN-error 移植） | GPL-3.0 |

只改内存、不写 Flash；非官方修改，不提供担保，仅面向个人自用。

## 校验

- `A7R3Probe-v1.5.1.apk` sha256：`7d1b6d60e7361646ebaaae3cb1b46ceb96f95b399999cbf8081774aa9e046334`
- 随包 `addon_lut.so`（V1.40）sha256：`7d8695c7d40dcfc91fe14a415064e7f0592a704f0c26d03c6423d9ccb1896e48`
