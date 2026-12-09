#!/usr/bin/env python3
"""A7R3 mobile injector - Step 1: Mass Storage -> Service Mode.

Runs inside ``termux-usb`` and receives the USB file descriptor as argv[1].

This step performs two USB operations only:
  1. one vendor control request (Sony "StartSenser"),
  2. the 3-round Senser authentication handshake on the bulk endpoints.

Nothing is written to the camera and no flash is touched; the camera
re-enumerates as 054C:0336 (Service Mode) when the handshake succeeds.

Reuses the Sony keys and the deliberately-buggy SHA-1 from the vendored
pmca tree, so the protocol is byte-for-byte identical to the desktop tool.
"""
import hashlib
import importlib.util
import os
import struct
import sys
import time
from pathlib import Path

import usb1

ROOT = Path(__file__).resolve().parents[2]
PMCA_USB = ROOT / "tools" / "vendor" / "pmca" / "usb"

SENSER_PIDS = (0x02A9, 0x0336)      # Service Mode（A7R3A 同为 0x0336）
MSC_PIDS = (0x0BFF, 0x0D99)         # 0BFF = A7R3, 0D99 = A7R3A
AUTH_PACKET = 516  # cmd(2) + salt(2) + data(512)


def _load(name, filename):
    spec = importlib.util.spec_from_file_location(name, str(PMCA_USB / filename))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


# Only the faulty SHA-1 helper is needed here: the Senser key schedule only
# applies to the 0x0336 side of the handshake, which this step never performs.
crypto = _load("pmca_crypto", "crypto.py")


def _has_msc_interface(dev) -> bool:
    """有些机身的大容量存储 PID 不固定，按接口类再兜底判一次。"""
    try:
        for cfg in dev:
            for itf in cfg:
                if itf.getClass() == 0x08:      # USB_CLASS_MASS_STORAGE
                    return True
    except Exception:
        pass
    return False


def main(fd):
    ctx = usb1.USBContext(with_device_discovery=False)
    handle = ctx.wrapSysDevice(fd)
    dev = handle.getDevice()
    pid = dev.getProductID()
    print("M1 pid 0x%04x (MSC=%s)" % (pid, pid in MSC_PIDS))

    if pid in SENSER_PIDS:
        print("ALREADY_SERVICE: camera is already in Service Mode, run m2/inject instead")
        return 0
    if pid not in MSC_PIDS and not _has_msc_interface(dev):
        print("UNEXPECTED_PID: 0x%04x；期望大容量存储（A7R3 0x0bff / A7R3A 0x0d99）" % pid)
        return 1

    try:
        handle.detachKernelDriver(0)
    except Exception as exc:
        print("detach:", exc)

    try:
        if handle.getConfiguration() != 1:
            handle.setConfiguration(1)
    except Exception as exc:
        print("setConfiguration:", exc)

    try:
        handle.claimInterface(0)
    except Exception as exc:
        print("claim_err:", exc)
        return 1

    ep_out, ep_in = _bulk_endpoints(dev)
    print("endpoints", ep_out, ep_in)
    if ep_out is None or ep_in is None:
        print("EP_FAIL")
        return 1

    def write(data):
        _retry(lambda: handle.bulkWrite(ep_out, data, timeout=5000), handle, ep_out)

    def read(size):
        return _retry(lambda: bytes(handle.bulkRead(ep_in, size, timeout=5000)), handle, ep_in)

    def packet(cmd, data=b""):
        write(struct.pack(">HH", (~cmd) & 0xffff, 0) + data.ljust(512, b"\0"))
        resp = read(AUTH_PACKET)
        got, salt = struct.unpack(">HH", resp[:4])
        return ((~got) & 0xffff) - salt, resp[4:]

    try:
        handle.controlWrite(0x43, 1, 0x37ff, 0xd7aa, b"")
    except Exception as exc:
        print("start_err", exc)  # expected STALL, ignored like pmca does

    for i in range(3):
        ret, data = packet(1)
        print("R1", ret)
        if ret not in (2, 8):
            print("AUTH_REJECT", ret)
            return 2
        # pid == SENSER_PID is returned above, so this is always the MSC path:
        # pmca feeds only the first 4 response bytes into the hash for non-0336.
        data = data[:4]
        digest = crypto.sha1_faulty(data) if ret == 2 else hashlib.sha256(data).digest()
        ret, _ = packet(3, b"\1" + digest)
        print("R3", ret)
        if ret != 4:
            print("AUTH_REJECT3", ret)
            return 3

    ret, data = packet(5)
    print("R5", ret, list(data[:2]))
    if ret != 6:
        # pmca raises on anything but 6; without this the handshake can fail
        # silently and the caller waits out the re-enumeration timeout.
        print("AUTH_REJECT5", ret)
        return 4
    print("AUTH_DONE")
    return 0


def _bulk_endpoints(dev):
    ep_out = ep_in = None
    for cfg in dev.iterConfigurations():
        for itf in cfg.iterInterfaces():
            for setting in itf.iterSettings():
                for ep in setting.iterEndpoints():
                    if (ep.getAttributes() & 3) != 2:
                        continue
                    addr = ep.getAddress()
                    if addr & 0x80:
                        ep_in = ep_in if ep_in is not None else addr
                    else:
                        ep_out = ep_out if ep_out is not None else addr
    return ep_out, ep_in


def _retry(fn, handle, ep, attempts=3):
    last = None
    for _ in range(attempts):
        try:
            return fn()
        except Exception as exc:
            last = exc
            try:
                handle.clearHalt(ep)
            except Exception:
                pass
            time.sleep(0.05)
    raise last


if __name__ == "__main__":
    from usbfd import resolve_fd

    _raw = int(sys.argv[1]) if len(sys.argv) > 1 else None
    _fd, _how = resolve_fd(_raw)
    if _how != "inherited":
        print("usbfd: %s" % _how, flush=True)
    _rc = main(_fd)
    try:
        sys.stdout.flush()
        sys.stderr.flush()
    except Exception:
        pass
    os._exit(_rc)
