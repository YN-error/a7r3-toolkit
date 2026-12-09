#!/usr/bin/env python3
"""Build A7R3A-INJECTOR.apk without PowerShell 7.

Same pipeline as build.ps1 (aapt2 -> javac -> d8 -> zip -> zipalign -> apksigner)
so the app can be rebuilt on machines that only have Windows PowerShell 5.1.
"""
import os
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

SRC = Path(__file__).resolve().parent
REPO = SRC.parent.parent
JDK = Path(os.environ.get("A7R3_JDK", r"C:\Program Files\Eclipse Adoptium\jdk-17.0.21.10002-hotspot"))
SDK = Path(os.environ.get("A7R3_SDK", r"D:\android-sdk"))
BT = SDK / "build-tools" / "34.0.0"
ANDROID_JAR = SDK / "platforms" / "android-34" / "android.jar"
# build-tools 34 ships R8 8.2, which crashes on the anonymous classes javac 21
# emits; a current R8 from Google Maven handles them.
R8_JAR = Path(os.environ.get("A7R3_R8_JAR", ""))
ASSETS_SRC = REPO / "build-assets"
OUT = SRC / "out"

env = dict(os.environ)
env["JAVA_HOME"] = str(JDK)
env["PATH"] = str(JDK / "bin") + os.pathsep + env.get("PATH", "")


def run(cmd, **kw):
    printable = " ".join(str(c) for c in cmd)
    print("  $", printable)
    r = subprocess.run([str(c) for c in cmd], env=env, **kw)
    if r.returncode != 0:
        sys.exit(f"failed ({r.returncode}): {printable}")


def stage_assets():
    assets = SRC / "assets"
    if assets.exists():
        shutil.rmtree(assets)
    home = assets / "home"
    (home / "mobile" / "termux").mkdir(parents=True)
    shutil.copytree(REPO / "tools", home / "tools")
    shutil.copytree(REPO / "prebuilt", home / "prebuilt")
    for py in (REPO / "mobile" / "termux").glob("*.py"):
        shutil.copy2(py, home / "mobile" / "termux" / py.name)
    shutil.copy2(ASSETS_SRC / "scripts" / "keystone.py", home / "mobile" / "termux" / "keystone.py")
    for cache in home.rglob("__pycache__"):
        shutil.rmtree(cache, ignore_errors=True)

    shutil.copy2(ASSETS_SRC / "py-runtime.tar.gz", assets / "py-runtime.tar.gz")

    extra = assets / "extra"
    sp = extra / "lib" / "python3.14" / "site-packages"
    sp.mkdir(parents=True)
    for name in ("libkeystone.so", "libusb-1.0.so"):
        shutil.copy2(ASSETS_SRC / "libs" / "arm64-v8a" / name, extra / "lib" / name)
    shutil.copytree(ASSETS_SRC / "usb1-pkg" / "usb1", sp / "usb1")
    for cache in sp.rglob("__pycache__"):
        shutil.rmtree(cache, ignore_errors=True)


def main():
    for p in (ANDROID_JAR, BT / "aapt2.exe"):
        if not p.exists():
            sys.exit(f"missing tool: {p}")

    print("[0/7] stage assets + libs")
    stage_assets()
    total = sum(f.stat().st_size for f in (SRC / "assets").rglob("*") if f.is_file())
    print(f"      assets: {total / 1e6:.1f} MB")

    OUT.mkdir(exist_ok=True)
    for sub in ("classes", "dex", "gen", "lib"):
        (OUT / sub).mkdir(exist_ok=True)
    gen = OUT / "gen"
    if gen.exists():
        shutil.rmtree(gen)
    gen.mkdir()

    print("[1/7] aapt2 compile")
    run([BT / "aapt2.exe", "compile", "--dir", SRC / "res", "-o", OUT / "compiled.zip"])

    print("[2/7] aapt2 link")
    run([BT / "aapt2.exe", "link", "-o", OUT / "base.apk", "-I", ANDROID_JAR,
         "--manifest", SRC / "AndroidManifest.xml", "-R", OUT / "compiled.zip",
         "--java", gen, "--auto-add-overlay"])

    print("[3/7] javac")
    srcs = [str(p) for p in (SRC / "java").rglob("*.java")]
    srcs += [str(p) for p in gen.rglob("*.java")]
    run([JDK / "bin" / "javac.exe", "--release", "8", "-encoding", "UTF-8",
         "-nowarn", "-classpath", ANDROID_JAR, "-d", OUT / "classes", *srcs])

    print("[4/7] d8")
    classes = [str(p) for p in (OUT / "classes").rglob("*.class")]
    # Invoke the jar directly: a .bat under a path with spaces splits arguments.
    # build-tools 34 ships R8 8.2, which NPEs on the anonymous classes javac 21
    # emits, so prefer a current R8 from Google Maven when it is present.
    r8 = R8_JAR if str(R8_JAR) and R8_JAR.exists() else BT / "lib" / "d8.jar"
    print("      dexer:", r8)
    run([JDK / "bin" / "java.exe", "-cp", r8,
         "com.android.tools.r8.D8", "--lib", ANDROID_JAR, "--min-api", "23",
         "--output", OUT / "dex", *classes])

    print("[5/7] pack classes.dex + assets")
    shutil.copy2(OUT / "base.apk", OUT / "unaligned.apk")
    # Rebuild the archive so stale assets/classes entries cannot survive.

    src_apk = OUT / "base.apk"
    assets_root = SRC / "assets"
    with zipfile.ZipFile(src_apk) as zin, zipfile.ZipFile(OUT / "unaligned.apk", "w") as zout:
        for item in zin.infolist():
            if item.filename.startswith("assets/") or item.filename == "classes.dex":
                continue
            zout.writestr(item, zin.read(item.filename))
        for f in sorted(assets_root.rglob("*")):
            if not f.is_file():
                continue
            rel = f.relative_to(assets_root).as_posix()
            stored = rel.endswith(".tar.gz")
            zout.write(f, "assets/" + rel,
                       compress_type=zipfile.ZIP_STORED if stored else zipfile.ZIP_DEFLATED)
        zout.write(OUT / "dex" / "classes.dex", "classes.dex", compress_type=zipfile.ZIP_DEFLATED)

    print("[6/7] zipalign")
    run([BT / "zipalign.exe", "-f", "4", OUT / "unaligned.apk", OUT / "aligned.apk"])

    print("[7/7] sign")
    ks = SRC / "debug.keystore"
    if not ks.exists():
        run([JDK / "bin" / "keytool.exe", "-genkeypair", "-keystore", ks, "-alias", "a7r3",
             "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
             "-storepass", "android", "-keypass", "android",
             "-dname", "CN=A7R3A INJECTOR, O=DIY, C=CN"])
    run([BT / "apksigner.bat", "sign", "--ks", ks, "--ks-pass", "pass:android",
         "--key-pass", "pass:android", "--out", OUT / "A7R3A-INJECTOR.apk", OUT / "aligned.apk"])
    run([BT / "apksigner.bat", "verify", OUT / "A7R3A-INJECTOR.apk"])

    apk = OUT / "A7R3A-INJECTOR.apk"
    print(f"\nOK  {apk}  {apk.stat().st_size / 1e6:.2f} MB")


if __name__ == "__main__":
    main()
