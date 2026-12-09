#!/usr/bin/env python3
"""提版本 → 构建 APK → （可选）提交推送并发 GitHub Release。

    # 只提版本 + 构建，产物在 out/A7R3A-INJECTOR.apk
    python android/A7R3Probe/release_a7r3a.py --version 1.4.1

    # 提版本 + 构建 + 提交推送 + 建 release 传 APK
    python android/A7R3Probe/release_a7r3a.py --version 1.4.1 --publish

    # 只看会改什么
    python android/A7R3Probe/release_a7r3a.py --version 1.4.1 --dry

versionCode 默认在当前值上 +1；`--code` 可显式指定。
发布走 GitHub API，token 从 git 已保存的凭据里取（和 `git push` 同一把）。
"""
import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
import urllib.parse
import urllib.request
from pathlib import Path

SRC = Path(__file__).resolve().parent
REPO = SRC.parents[1]
MANIFEST = SRC / "AndroidManifest.xml"
MAIN = SRC / "java" / "com" / "a7r3" / "probe" / "MainActivity.java"
DEFAULT_REPO_SLUG = "1219864497a-tech/a7r3-toolkit"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def write(path: Path, text: str) -> None:
    path.write_text(text, encoding="utf-8", newline="\n")


def credential() -> tuple[str, str]:
    out = subprocess.run(["git", "credential", "fill"],
                         input="protocol=https\nhost=github.com\n\n",
                         capture_output=True, text=True, check=True).stdout
    d = dict(line.split("=", 1) for line in out.strip().splitlines() if "=" in line)
    return d["username"], d["password"]


def api(method: str, url: str, token: str, data=None, ctype=None, timeout=900):
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Authorization", "token " + token)
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("User-Agent", "a7r3a-release")
    if data is not None and ctype:
        req.add_header("Content-Type", ctype)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        raw = resp.read()
        return json.loads(raw.decode("utf-8")) if raw else {}


def bump(version: str, code: int | None, dry: bool) -> int:
    m = read(MANIFEST)
    cur_code = int(re.search(r'android:versionCode="(\d+)"', m).group(1))
    cur_name = re.search(r'android:versionName="([^"]+)"', m).group(1)
    new_code = code if code is not None else cur_code + 1
    print(f"[*] 版本: {cur_name} ({cur_code}) -> {version} ({new_code})")
    if dry:
        return new_code
    m = re.sub(r'android:versionCode="\d+"', f'android:versionCode="{new_code}"', m, count=1)
    m = re.sub(r'android:versionName="[^"]+"', f'android:versionName="{version}"', m, count=1)
    write(MANIFEST, m)

    j = read(MAIN)
    j2 = re.sub(r'subtitle\.setText\("v[0-9.]+"\);', f'subtitle.setText("v{version}");', j, count=1)
    if j2 == j:
        print("[!] MainActivity 里没找到 subtitle 版本串，跳过")
    else:
        write(MAIN, j2)
    return new_code


def build(env_jdk: str | None, env_sdk: str | None, env_r8: str | None) -> Path:
    env = dict(os.environ)
    if env_jdk:
        env["A7R3_JDK"] = env_jdk
    if env_sdk:
        env["A7R3_SDK"] = env_sdk
    if env_r8:
        env["A7R3_R8_JAR"] = env_r8
    print("[*] 构建 APK ...")
    r = subprocess.run([sys.executable, str(SRC / "build_apk.py")], env=env)
    if r.returncode != 0:
        raise SystemExit("构建失败")
    apk = SRC / "out" / "A7R3A-INJECTOR.apk"
    if not apk.is_file():
        raise SystemExit(f"没有产物: {apk}")
    return apk


def notes(version: str, apk: Path, digest: str) -> str:
    rel = REPO / f"RELEASE-v{version}.md"
    if rel.is_file():
        print(f"[*] 复用已有说明: {rel}")
        return rel.read_text(encoding="utf-8")
    text = f"""# A7R3A INJECTOR v{version} — A7R3A 支持

同步自 [A7R3A-expanded-menu](https://github.com/1219864497a-tech/A7R3A-expanded-menu) 的最新构建。

## 变更

- 随包资产更新：`addon_lut.so` / `a7r3_fl4_r3a.ko` / 站点探针 / LUT 包
- 版本 `{version}`

## 资产

| 文件 | 说明 |
|---|---|
| `A7R3A-INJECTOR-v{version}.apk` | 单 APK，内置 CPython，覆盖安装即可 |
| apk sha256 | `{digest}` |

## 来源与许可

| 上游 | 用途 | 许可 |
|---|---|---|
| YN-error/a7r3-toolkit | 单 APK 框架 | GPL-3.0 |
| 1219864497a-tech/A7R3A-expanded-menu | A7R3A 的 SO / KO / 探针 | 代码 MIT |
| dino2048/ZV-E10-Custom-LUT | LUT 素材（经 YN-error 移植） | GPL-3.0 |

只改内存、不写 Flash；非官方修改，仅面向个人自用。
"""
    write(rel, text)
    print(f"[*] 已生成说明: {rel}")
    return text


def publish(version: str, apk: Path, digest: str, body: str, slug: str, branch: str,
            remote: str = "fork") -> None:
    user, token = credential()
    print(f"[*] 以 {user} 发布到 {slug} ...")

    subprocess.run(["git", "-C", str(REPO), "add", "-A"], check=True)
    subprocess.run(["git", "-C", str(REPO), "commit", "-m",
                    f"release: v{version}（同步 A7R3A 最新构建）"], check=False)
    remotes = subprocess.run(["git", "-C", str(REPO), "remote"], capture_output=True,
                             text=True).stdout.split()
    target = remote if remote in remotes else ("fork" if "fork" in remotes else "origin")
    if target != remote:
        print(f"[!] 远端 {remote} 不存在，改用 {target}")
    # 推到 fork 的同一分支即可自动刷新已开的上游 PR，不需要重开 PR。
    subprocess.run(["git", "-C", str(REPO), "push", target, branch], check=False)

    tag = f"v{version}"
    api_url = f"https://api.github.com/repos/{slug}"
    existing = None
    for rel in api("GET", api_url + "/releases?per_page=50", token):
        if rel["tag_name"] == tag:
            existing = rel
            break
    payload = json.dumps({"tag_name": tag, "name": f"A7R3A INJECTOR v{version} — A7R3A 支持",
                          "body": body, "target_commitish": branch,
                          "draft": False, "prerelease": False},
                         ensure_ascii=False).encode("utf-8")
    if existing:
        rel = api("PATCH", f"{api_url}/releases/{existing['id']}", token, payload,
                  "application/json; charset=utf-8")
    else:
        rel = api("POST", api_url + "/releases", token, payload,
                  "application/json; charset=utf-8")
    print(f"[*] release: {rel['html_url']}")

    name = f"A7R3A-INJECTOR-v{version}.apk"
    for asset in rel.get("assets", []):
        if asset["name"] == name:
            api("DELETE", f"{api_url}/releases/assets/{asset['id']}", token)
    up = rel["upload_url"].split("{")[0] + "?name=" + urllib.parse.quote(name)
    asset = api("POST", up, token, apk.read_bytes(), "application/vnd.android.package-archive")
    print(f"[*] 资产: {asset['name']} {asset['size']:,} B {asset.get('digest', '')}")
    print(f"[*] 本地 apk: {apk}  sha256={digest}")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--version", required=True, help="新版本号，如 1.4.1")
    ap.add_argument("--code", type=int, default=None, help="versionCode，默认 +1")
    ap.add_argument("--dry", action="store_true", help="只打印将做哪些改动")
    ap.add_argument("--skip-build", action="store_true")
    ap.add_argument("--publish", action="store_true", help="提交推送并发 GitHub Release")
    ap.add_argument("--repo-slug", default=DEFAULT_REPO_SLUG)
    ap.add_argument("--branch", default="feat/a7r3a")
    ap.add_argument("--remote", default="fork", help="推到哪个远端（默认 fork，更新 PR 用）")
    ap.add_argument("--jdk", default=os.environ.get("A7R3_JDK"))
    ap.add_argument("--sdk", default=os.environ.get("A7R3_SDK"))
    ap.add_argument("--r8", default=os.environ.get("A7R3_R8_JAR"))
    a = ap.parse_args()

    bump(a.version, a.code, a.dry)
    if a.dry:
        print("[*] --dry：不构建、不提交。")
        return 0
    if a.skip_build:
        print("[*] --skip-build：跳过构建。")
        return 0

    apk = build(a.jdk, a.sdk, a.r8)
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    body = notes(a.version, apk, digest)
    print(f"[*] APK: {apk}  {apk.stat().st_size:,} B  sha256={digest}")
    if a.publish:
        publish(a.version, apk, digest, body, a.repo_slug, a.branch, a.remote)
    else:
        print("[*] 未发布。检查无误后加 --publish，或手动提交并建 release。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
