# 预编译产物 (`prebuilt/`)

**本仓库只支持 ILCE-7RM3A**：A7R3 的菜单 `.so`、`a7r3_fl4.ko`、站点探针都在
v1.5.2 起移除，APK 里的 `prebuilt/` 只剩 A7R3A 一套。

| 文件 | 说明 |
|---|---|
| `r3a/addon_lut.so` | A7R3A 第 7 类拓展菜单主插件（V1.40：UI 60fps、LUT 高光/阴影、EV 去重） |
| `r3a/a7r3_fl4_r3a.ko` | A7R3A 4 管线 LUT 内核模块（纯 RAM，断电恢复） |
| `r3a/a7r3_fl4_r3a_probe.ko` | 只读站点探针：核对 5 个挂钩点，不写内存 |
| `r3a/lut/*.bin` | 6 包 60 条 `ZVLOOK01` 风格包 |

`addon_lut.so` / `.ko` 不再只能随包：App 注入页支持三种来源 —— **内置（本目录）**、
**从 GitHub 同步最新版**、**本地选择**（覆盖文件放在 App 私有目录
`files/overrides/r3a/`，不写进 APK）。

安卓端由 `mobile/termux/m2_deploy.py` 固定使用 A7R3A 档，不读 `build/`。
