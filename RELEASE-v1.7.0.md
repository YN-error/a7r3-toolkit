# A7R3A INJECTOR v1.7.0 — 同步桌面 V1.70（一键注入稳定化）

同步自 [A7R3A-expanded-menu](https://github.com/1219864497a-tech/A7R3A-expanded-menu) 的 **V1.70** 构建。

## 变更

- 随包资产更新（**SO / KO 与桌面 V1.70 完全一致**）：
  | 文件 | 大小 | SHA-256 |
  | --- | ---: | --- |
  | `addon_lut.so` | 626,076 B | `36179fef54e621c64a43af9476cfebb577b82b4051d00dce4cf63b7185c314b5` |
  | `a7r3_fl4_r3a.ko` | 18,808 B | `0de2dd46d839d8b204e7094e76825e1dff1c641d044f4e3b119a121527d7f9ff` |
  | `a7r3_fl4_r3a_probe.ko` | 16,904 B | 见 `SHA256SUMS` |
- 桌面 V1.70 的注入链修复（手机端不涉及，但 SO/KO 是同一批）：批处理自提权 + 单进程绑/还驱动 +
  `on_wait_senser` 补绑 Service Mode。
- **4:3 实验下线**：桌面已回滚，SO 回到 14bit 基线（无 4:3 尺寸页/内核比例补丁）。
- 版本号：`versionName 1.7.0` / `versionCode 32`；界面副标题 v1.7.0。

## 资产

| 文件 | 说明 |
| --- | --- |
| `A7R3A-INJECTOR-v1.7.0.apk` | 单 APK，内置 CPython 3.14 运行时，覆盖安装即可 |
| apk sha256 | `f8c838a076489b3df957a6faa809c47a2d1ab82e4ef3d2709abce48dbef8ac46` |

## 上游 LUT 风格包（.zplook）

[`zvp_default.zplook`](https://raw.githubusercontent.com/nolan2628/ZVE10-Plugin/main/assets/lut/zvp_default.zplook)（145,852 B）·
[`zvp_fuji12.zplook`](https://raw.githubusercontent.com/nolan2628/ZVE10-Plugin/main/assets/lut/zvp_fuji12.zplook)（31,276 B）·
[`zvp_arri10.zplook`](https://raw.githubusercontent.com/nolan2628/ZVE10-Plugin/main/assets/lut/zvp_arri10.zplook)（26,068 B）
—— 放 SD 卡 `LUT/` 或 `ZVC/`，在「SD 卡 LUT 包」里选择。

## 说明

- 只支持 **ILCE-7RM3A**；SO/KO 固定内置，不做联网同步。
- 使用前请阅读仓库 `DISCLAIMER.md`。