#!/usr/bin/env python3
"""A7R3 mobile injector - one-command entry point.

Scans USB devices, puts the camera into Service Mode if needed, waits for the
054C:0336 re-enumeration and then deploys the plugin into im.elf.

Usage:  inject [--with-lut] [--model A7R3|A7R3A]
"""
import re
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
M1 = HERE / "m1_switch.py"
M2 = HERE / "m2_deploy.py"


def devices():
    try:
        proc = subprocess.run(["termux-usb", "-l"], capture_output=True,
                              text=True, timeout=20)
    except Exception:
        return []
    return re.findall(r"/dev/bus/usb/\d+/\d+", proc.stdout or "")


def run(device, script, timeout=900, extra=()):
    print("\n>>> %s @ %s" % (script.name, device), flush=True)
    cmd = "python3 -u " + str(script)
    if extra:
        cmd += " " + " ".join(extra)
    try:
        return subprocess.run(["termux-usb", "-r", "-e", cmd, device],
                              timeout=timeout).returncode
    except Exception as exc:
        print("launch failed:", exc)
        return -1


def deploy_any(found, extra=()):
    """Try the deploy step on each candidate; stop at the first success."""
    for dev in found:
        if run(dev, M2, extra=extra) == 0:
            return True
    return False


def main():
    print("=== A7R3 / A7R3A pure-RAM injector (Termux, no root) ===")
    # Menu-only by default. --with-lut loads a7r3_fl4.ko, which cannot be
    # unloaded in-place - only a power cycle clears it.
    extra = []
    if "--with-lut" in sys.argv:
        extra.append("--with-lut")
    if "--model" in sys.argv:
        i = sys.argv.index("--model")
        if i + 1 < len(sys.argv):
            extra += ["--model", sys.argv[i + 1]]
    extra = tuple(extra)
    print("mode:", "menu + LUT（含自动合并/拷贝 LUT；内核模块需拔电池才能清除）" if extra else "仅菜单（可机内退出）")
    # termux-usb splits the -e command on whitespace, so quoting cannot save us.
    for script in (M1, M2):
        if " " in str(script):
            print("repository path must not contain spaces:", script)
            return 2

    found = devices()
    if not found:
        print("no USB device: check camera is on, USB connection = Mass Storage,")
        print("and that the OTG cable is plugged in.")
        return 1
    print("devices:", " ".join(found))

    # Fast path: the camera may already be in Service Mode (e.g. after a retry).
    if deploy_any(found, extra):
        print("\n[OK] press MENU on the camera -> 7th tab")
        return 0

    # Otherwise drive each candidate through Mass Storage -> Service Mode.
    before = set(found)
    switched = False
    for dev in found:
        rc = run(dev, M1)
        if rc == 0:
            switched = True
        else:
            print("switch step returned", rc, "for", dev)
    if not switched:
        print("\n[FAILED] no device accepted the Service Mode switch")
        return 1

    print("\nwaiting for 054C:0336 ...", flush=True)
    targets = []
    for _ in range(25):
        time.sleep(1)
        new = [d for d in devices() if d not in before]
        if new:
            targets = new
            break
    if not targets:
        targets = devices()

    if deploy_any(targets, extra):
        print("\n[OK] press MENU on the camera -> 7th tab")
        return 0
    print("\n[FAILED] power-cycle the camera and try again")
    return 1


if __name__ == "__main__":
    sys.exit(main())
