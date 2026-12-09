#!/usr/bin/env python3
"""把 A7R3A-expanded-menu 的新构建同步进这个 APK 仓库。

    python android/A7R3Probe/sync_r3a.py --repo "C:\\Users\\12198\\Desktop\\A7R3A-拓展菜单"
    python android/A7R3Probe/sync_r3a.py --dry       # 只看差异，不落盘

同步的四个来源：

    <桌面仓库>/dist/addon_lut.so                 -> prebuilt/r3a/addon_lut.so
    <桌面仓库>/prebuilt/a7r3_fl4_r3a.ko          -> prebuilt/r3a/a7r3_fl4_r3a.ko
    <桌面仓库>/prebuilt/a7r3_fl4_r3a_probe.ko    -> prebuilt/r3a/a7r3_fl4_r3a_probe.ko
    <桌面仓库>/lut/*.bin (+NOTICE/README)        -> prebuilt/r3a/lut/

同步后记得 bump 版本再构建：``python android/A7R3Probe/release_a7r3a.py --version X.Y.Z``
"""
import argparse
import hashlib
import os
import struct
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]          # 仓库根
R3A = ROOT / "prebuilt" / "r3a"

DEFAULT_REPO = os.environ.get("A7R3A_REPO", r"C:\Users\12198\Desktop\A7R3A-拓展菜单")


def sha(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def check_so(path: Path) -> str:
    data = path.read_bytes()
    if not data.startswith(b"\x7fELF"):
        raise SystemExit(f"{path} 不是 ELF")
    if len(data) > 4 * 1024 * 1024:
        raise SystemExit(f"{path} 超过 4 MB")
    return f"ELF, {len(data):,} B"


def check_ko(path: Path) -> str:
    data = path.read_bytes()
    if not data.startswith(b"\x7fELF"):
        raise SystemExit(f"{path} 不是 ELF")
    if b"vermagic=" not in data or b"3.0.27" not in data:
        raise SystemExit(f"{path} 的 vermagic 不像 3.0.27 内核模块")
    return f"kmod, {len(data):,} B"


def check_lut(path: Path) -> tuple[int, str]:
    data = path.read_bytes()
    if data[:8] != b"ZVLOOK01":
        raise SystemExit(f"{path} 不是 ZVLOOK01")
    ver, count, entry = struct.unpack_from("<III", data, 8)
    if ver != 1 or entry != 2156 or len(data) != 20 + count * entry + 4:
        raise SystemExit(f"{path} 包头/长度不符")
    return count, f"{count} looks, {len(data):,} B"


def plan(repo: Path) -> list[tuple[Path, Path, str]]:
    jobs = [
        (repo / "dist" / "addon_lut.so", R3A / "addon_lut.so", "so"),
        (repo / "prebuilt" / "a7r3_fl4_r3a.ko", R3A / "a7r3_fl4_r3a.ko", "ko"),
        (repo / "prebuilt" / "a7r3_fl4_r3a_probe.ko", R3A / "a7r3_fl4_r3a_probe.ko", "ko"),
    ]
    for src in sorted((repo / "lut").glob("*.bin")):
        jobs.append((src, R3A / "lut" / src.name, "lut"))
    for extra in ("NOTICE.md", "README.md"):
        p = repo / "lut" / extra
        if p.is_file():
            jobs.append((p, R3A / "lut" / extra, "text"))
    return jobs


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--repo", default=DEFAULT_REPO, help="A7R3A-expanded-menu 仓库路径")
    ap.add_argument("--dry", action="store_true", help="只报告差异，不复制")
    a = ap.parse_args()

    repo = Path(a.repo)
    if not (repo / "dist").is_dir():
        raise SystemExit(f"看起来不是桌面仓库: {repo}")

    changed = []
    looks = 0
    print(f"源仓库: {repo}")
    print(f"目标  : {R3A}\n")
    print(f"{'文件':<44}{'状态':<8}{'大小':>12}  说明")
    print("-" * 96)
    for src, dst, kind in plan(repo):
        if not src.is_file():
            print(f"{src.name:<44}{'缺失':<8}{'':>12}  跳过（源不存在）")
            continue
        detail = ""
        try:
            if kind == "so":
                detail = check_so(src)
            elif kind == "ko":
                detail = check_ko(src)
            elif kind == "lut":
                n, detail = check_lut(src)
                looks += n
            else:
                detail = f"text, {src.stat().st_size:,} B"
        except SystemExit as exc:
            print(f"{src.name:<44}{'非法':<8}{'':>12}  {exc}")
            continue
        state = "新增"
        if dst.is_file():
            state = "未变" if sha(src) == sha(dst) else "更新"
        if state != "未变":
            changed.append((src, dst))
        print(f"{src.name:<44}{state:<8}{src.stat().st_size:>12,}  {detail}")

    print("-" * 96)
    print(f"LUT 合计 {looks} looks（RAM bundle 上限 64）")
    if not changed:
        print("\n没有差异：APK 里已经是桌面仓库的最新产物。")
        return 0
    print(f"\n待更新 {len(changed)} 个文件：")
    for src, dst in changed:
        print(f"  {src.name} -> {dst.relative_to(ROOT)}")
    if a.dry:
        print("\n--dry：没有写盘。")
        return 0
    for src, dst in changed:
        dst.parent.mkdir(parents=True, exist_ok=True)
        dst.write_bytes(src.read_bytes())
    print(f"\n已同步 {len(changed)} 个文件。下一步：")
    print("  python android/A7R3Probe/release_a7r3a.py --version <新版本> --publish")
    return 0


if __name__ == "__main__":
    sys.exit(main())
