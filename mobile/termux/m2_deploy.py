#!/usr/bin/env python3
"""A7R3 mobile injector - Step 2: pure-RAM deploy into im.elf.

Runs inside ``termux-usb`` against the Service Mode device (054C:0336) and
receives the USB file descriptor as argv[1].

Only two things are adapted for Android:
  * a pyusb-compatible backend implemented on python-libusb1,
  * a Cryptodome.Hash.SHA256 stub backed by hashlib.
Everything else - /tmp_bt mounting, PID check, mmap2, cacheflush, dlopen,
hook verification - is the untouched desktop code from tools/deploy_ram.py.
"""
import hashlib
import io
import os
import sys
import time
import types
from pathlib import Path

import usb1

ROOT = Path(__file__).resolve().parents[2]
M2_DIR = Path(__file__).resolve().parent

# termux-usb hands our stdout to a socket; without this every print is buffered
# and lost when the process dies mid-deploy.
try:
    sys.stdout.reconfigure(line_buffering=True)
except Exception:
    pass

sys.path.insert(0, str(M2_DIR))          # LLVM-backed keystone shim
sys.path.insert(0, str(ROOT / "tools"))
sys.path.insert(0, str(ROOT / "tools" / "vendor"))


def _install_sha256_stub():
    """deploy path only needs SHA256.new(data).digest(); hashlib is enough."""
    pkg = types.ModuleType("Cryptodome")
    hashpkg = types.ModuleType("Cryptodome.Hash")
    sha = types.ModuleType("Cryptodome.Hash.SHA256")

    class _Digest:
        def __init__(self, data=b""):
            self._h = hashlib.sha256(data)

        def update(self, data):
            self._h.update(data)
            return self

        def digest(self):
            return self._h.digest()

        def hexdigest(self):
            return self._h.hexdigest()

    sha.new = lambda data=b"": _Digest(data)
    hashpkg.SHA256 = sha
    pkg.Hash = hashpkg
    sys.modules["Cryptodome"] = pkg
    sys.modules["Cryptodome.Hash"] = hashpkg
    sys.modules["Cryptodome.Hash.SHA256"] = sha


_install_sha256_stub()

import deploy_ram  # noqa: E402
from pmca.platform.backend.senser import SenserPlatformBackend  # noqa: E402
from pmca.usb.driver.generic import GenericUsbDriver, GenericUsbException  # noqa: E402
from pmca.usb.sony import SonySenserAuthDevice, SonySenserCamera, SonySenserDevice  # noqa: E402
from ram_loader.terminal_shell import shell_command  # noqa: E402

# termux-usb already handed us a wrapped fd, so desktop libusb discovery does not
# apply. Clear only the USB half: require_usb_runtime() must still reject a failed
# helper import (build_mem_writer / build_show_hex) before anything is deployed.
deploy_ram._USB_IMPORT_ERR = None

# deploy_ram wraps the whole pmca import block in one try/except, so a single
# missing dependency (pyusb, pulled in by pmca.usb.driver.generic.libusb) leaves
# SonySenserCamera and friends as None. Termux has no pyusb and does not need it:
# m2 supplies its own libusb1 backend. Restore the symbols deploy_ram still uses.
deploy_ram.SonySenserCamera = SonySenserCamera
deploy_ram.SonySenserDevice = SonySenserDevice
deploy_ram.SonySenserAuthDevice = SonySenserAuthDevice
deploy_ram.SenserPlatformBackend = SenserPlatformBackend
from pmca.usb.sony import SONY_ID_PRODUCT_SENSER, SONY_ID_VENDOR  # noqa: E402

deploy_ram.SONY_ID_VENDOR = SONY_ID_VENDOR
deploy_ram.SONY_ID_PRODUCT_SENSER = SONY_ID_PRODUCT_SENSER

SENSER_PIDS = (0x02A9, 0x0336)   # Service Mode（实测 A7R3A 也是 0x0336）


class _TeeOut:
    """termux-usb swallows our stdout, so mirror everything to ~/m2.log."""

    def __init__(self, stream, path):
        self.stream = stream
        self.file = open(path, "a", buffering=1, encoding="utf-8", errors="replace")
        self.file.write("\n===== m2 start =====\n")

    def write(self, text):
        try:
            self.stream.write(text)
            self.stream.flush()
        except Exception:
            pass
        try:
            self.file.write(text)
        except Exception:
            pass

    def flush(self):
        try:
            self.stream.flush()
        except Exception:
            pass
        try:
            self.file.flush()
        except Exception:
            pass


class _Endpoint:
    """Mimic pyusb endpoint objects expected by pmca's GenericUsbDriver."""

    def __init__(self, address):
        self.bEndpointAddress = address
        self.bmAttributes = 2  # bulk


class LibusbFdBackend:
    """pmca USB backend on top of a termux-usb file descriptor."""

    def __init__(self, handle, endpoints, vid, pid):
        self.h = handle
        self.endpoints = endpoints
        self.vid = vid
        self.pid = pid

    def getEndpoints(self):
        return self.endpoints

    def reset(self):
        pass

    def getId(self):
        return self.vid, self.pid

    def read(self, ep, length, timeout=None):
        return _transfer(lambda: bytes(self.h.bulkRead(ep, length, timeout or 5000)), self.h, ep)

    def write(self, ep, data):
        _transfer(lambda: self.h.bulkWrite(ep, data, timeout=5000), self.h, ep)

    def classInterfaceRequestOut(self, request, value, index, data=b""):
        try:
            self.h.controlWrite(0x21, request, value, index, data)
        except Exception:
            raise GenericUsbException()

    def vendorRequestOut(self, request, value, index, data=b""):
        try:
            self.h.controlWrite(0x43, request, value, index, data)
        except Exception:
            raise GenericUsbException()


def _transfer(fn, handle, ep, attempts=3):
    """Retry once the endpoint has been cleared - a STALL otherwise sticks."""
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
    raise GenericUsbException(str(last))


def _interface0_setting0(dev, handle):
    """Return interface 0 / alt setting 0 of the active configuration."""
    configs = list(dev.iterConfigurations())
    if not configs:
        return None
    try:
        current = handle.getConfiguration()
    except Exception:
        current = None
    cfg = next((c for c in configs if c.getConfigurationValue() == current), configs[0])
    itf = next(iter(cfg.iterInterfaces()), None)
    if itf is None:
        return None
    return next(iter(itf.iterSettings()), None)


def main(fd, with_lut=False, force_model=None):
    log_path = os.path.join(os.path.expanduser("~"), "m2.log")
    try:
        sys.stdout = _TeeOut(sys.stdout, log_path)
    except Exception:
        pass
    try:
        sys.stderr = _TeeOut(sys.stderr, log_path)
    except Exception:
        pass

    ctx = usb1.USBContext(with_device_discovery=False)
    handle = ctx.wrapSysDevice(fd)
    dev = handle.getDevice()
    pid = dev.getProductID()
    print("STG1 pid 0x%04x" % pid)
    if pid not in SENSER_PIDS:
        print("WRONG_DEVICE: 0x%04x 不是服务模式（应为 0x0336）" % pid)
        print("  -> 先跑一次切换步骤（或重新插拔后再点注入）")
        return 9

    try:
        handle.detachKernelDriver(0)
    except Exception as exc:
        print("  detach", exc)
    try:
        cfg = handle.getConfiguration()
    except Exception:
        cfg = 0
    print("  cfg", cfg)
    if cfg != 1:
        try:
            handle.setConfiguration(1)
        except Exception as exc:
            print("  setcfg", exc)
    try:
        handle.claimInterface(0)
    except Exception as exc:
        print("  claim_err", exc)
        return 1

    # Mirror the desktop UsbBackend.getEndpoints(): active configuration ->
    # interface 0 -> alternate setting 0 only. pmca's readTerminal/writeTerminal
    # index into this list (ep=1 means the second IN/OUT), so extra endpoints from
    # other interfaces or alt settings would silently redirect the terminal I/O.
    endpoints = []
    setting = _interface0_setting0(dev, handle)
    if setting is not None:
        for ep in setting.iterEndpoints():
            if (ep.getAttributes() & 3) == 2:
                endpoints.append(_Endpoint(ep.getAddress()))
    print("STG2 eps", [e.bEndpointAddress for e in endpoints])

    backend = LibusbFdBackend(handle, endpoints, dev.getVendorID(), pid)
    driver = GenericUsbDriver(backend)
    device = SonySenserDevice(driver)
    print("STG3 device ok")

    ready = False
    try:
        for _ in range(2):
            try:
                device.readTerminal()
            except Exception as exc:
                print("  probe_read", type(exc).__name__)
            time.sleep(0.05)
        out = shell_command(device, "echo PING", timeout=4)
        print("  probe_out", repr(out[:40]))
        ready = True
    except Exception as exc:
        print("  probe_fail", type(exc).__name__, exc)

    if not ready:
        print("STG4 auth")
        auth = SonySenserAuthDevice(driver)
        try:
            auth.start()
        except Exception as exc:
            print("  start", exc)
        auth.authenticate()
        print("  auth_ok")
        SonySenserCamera(device).setTerminalEnable(True)
        print("  term_enabled")
        time.sleep(0.5)
        try:
            for _ in range(2):
                device.readTerminal()
        except Exception as exc:
            print("  drain", type(exc).__name__)

    print("STG5 TERMINAL_READY")
    print("  pid_im", repr(shell_command(device, "/bin/busybox pidof im.elf", timeout=5)))

    def sh(cmd, timeout=15):
        return shell_command(device, cmd, timeout=timeout)

    # Pre-flight: refuse to deploy on top of a live instance. Re-injecting over
    # an existing addon yields SDK_TAB7_BAD_ROOT plus a wall of *_MISMATCH, and
    # the only recovery is a battery pull - so fail early and say exactly that.
    try:
        pid_words = sh("/bin/busybox pidof im.elf", timeout=5).split()
    except Exception:
        pid_words = []
    if pid_words:
        try:
            hits = sh(
                "/bin/busybox cat /proc/%s/maps 2>/dev/null | /bin/busybox grep -c addon_ram || true" % pid_words[0],
                timeout=8,
            )
            mapped = int(hits.strip().splitlines()[-1]) if hits.strip() else 0
        except Exception:
            mapped = 0
        if mapped > 0:
            print("ALREADY_INJECTED: im.elf 里已有 addon_ram* 映射（%d 段）。" % mapped)
            print("插件仍驻留内存，不能重复注入。请重启相机（关机再开）后重试。")
            return 8

    camera_backend = SenserPlatformBackend(SonySenserCamera(device))
    # 手机端只支持 ILCE-7RM3A（A7R3 支持已从本 APK 移除）。
    if force_model not in (None, "", "A7R3A"):
        print("!! 本 APK 只支持 A7R3A，收到 --model %r" % (force_model,))
        return 2
    deploy_ram.apply_model_profile("A7R3A")
    model = "A7R3A"
    print("[*] 机型: %s -> dlopen=%#x dlerror=%#x"
          % (model, deploy_ram.LIBDL_DLOPEN_OFF, deploy_ram.LIBDL_DLERROR_OFF))

    # Optional pre-flight diagnostics: only runs when ~/a7r3/.diag exists.
    # Terminal traffic rides ep=1; file control defaults to ep=0, so the probe
    # below also tells us whether the two bulk OUT pipes are interchangeable.
    if (ROOT / ".diag").exists():
        print("DIAG_MOUNTS", repr(sh("grep ' /tmp_bt ' /proc/mounts")))
        print("DIAG_BT", repr(sh("ls /sys/class/bluetooth 2>/dev/null; /bin/busybox cat /sys/class/bluetooth/hci0/name 2>/dev/null")))
        print("DIAG_WRITE", repr(sh("echo hi > /tmp_bt/diag.txt; echo W_$?; /bin/busybox cat /tmp_bt/diag.txt")))
        try:
            camera_backend.writeFile("/tmp_bt/scsi_diag.txt", io.BytesIO(b"hello-scsi\n"))
            print("DIAG_SCSI_EP0 OK", repr(sh("/bin/busybox cat /tmp_bt/scsi_diag.txt")))
        except Exception as exc:
            print("DIAG_SCSI_EP0 FAIL", type(exc).__name__, exc)
        try:
            # Alias on purpose: importing the bare name here would shadow the
            # module-level GenericUsbDriver for the whole of main().
            from pmca.usb.driver.generic import GenericUsbDriver as _GUDriver

            orig_write = _GUDriver.write

            def _write_ep1(self, data, ep=0):
                return orig_write(self, data, 1)

            _GUDriver.write = _write_ep1
            try:
                camera_backend.writeFile("/tmp_bt/scsi_diag2.txt", io.BytesIO(b"hello-ep1\n"))
                print("DIAG_SCSI_EP1 OK", repr(sh("/bin/busybox cat /tmp_bt/scsi_diag2.txt")))
            finally:
                _GUDriver.write = orig_write
        except Exception as exc:
            print("DIAG_SCSI_EP1 FAIL", type(exc).__name__, exc)

    # Per-body artifacts: A7R3 uses the upstream menu .so + a7r3_fl4.ko,
    # A7R3A uses this project's addon_lut.so + a7r3_fl4_r3a.ko.
    paths = deploy_ram.model_paths(model)
    so_path = paths["so"]
    lut_ko = paths["ko"]
    lut_dir = paths["lut_dir"]
    probe_ko = paths["probe"]
    probe_module = deploy_ram.MODEL_PROFILES[model]["probe_module"]
    lut_bundle = None
    # Drop your own ZVLOOK01 pack at ~/a7r3/looks.bin to override the bundled set.
    _override = ROOT / "looks.bin"
    if _override.is_file():
        lut_bundle = _override
        lut_dir = None
    # Default is menu-only. LUT needs an explicit opt-in because the kernel
    # module cannot be unloaded in-place - only a power cycle clears it.
    # termux-usb spawns us through Termux:API, so shell env vars do not survive;
    # the hard switch-off is a marker file, not A7R3_NO_LUT.
    use_lut = with_lut and lut_ko.is_file() and not (ROOT / ".no_lut").exists()
    if use_lut and lut_bundle is None and not (lut_dir is not None and lut_dir.is_dir()):
        lut_dir = None
        print("[!] 未找到 LUT 包目录 (%s)，本轮只加载内核模块，不会上传任何 LUT" % lut_dir)
    n_packs = 0
    lut_bytes = 0
    if use_lut and lut_dir is not None:
        for _p in sorted(lut_dir.glob("*.bin")):
            n_packs += 1
            lut_bytes += _p.stat().st_size
    print("STG6 model", model, "so", so_path.stat().st_size,
          "lut_ko", lut_ko.stat().st_size if use_lut else 0,
          "lut_packs", n_packs if use_lut else 0,
          "lut_bytes", lut_bytes if use_lut else 0)
    # Stage 1 probe before the 4-pipeline module goes in: it reads the pristine
    # kernel to confirm all four hooks are writable, then unloads itself. Running
    # it after a7r3_fl4 is loaded would match against already-patched addresses
    # and report a false negative, so order matters.
    if use_lut:
        if not probe_ko.is_file():
            pass
        elif model == "A7R3A":
            # R3A probe is a DRYRUN build that always unloads itself; mismatches
            # are a warning (the module refuses those sites on its own).
            print("STG6b SITE_PROBE", probe_module)
            probe_rc = deploy_ram.probe_sites_r3a(camera_backend, sh, probe_ko)
            if probe_rc != 0:
                print("[!] 站点探测有未匹配项（rc=%d）：可能不是 fw 1.00。" % probe_rc)
                print("    继续注入，但未匹配的站点不会被挂钩。")
        else:
            print("STG6b LUT_PROBE", probe_module)
            probe_rc = deploy_ram.cmd_probe_lut(camera_backend, sh, probe_ko, module=probe_module)
            if probe_rc != 0:
                print("[!] 四管线可写性检查未通过（rc=%d）。" % probe_rc)
                print("    钩子可能未挂全，建议关机拔电池后再试。本次不加载 LUT。")
                return probe_rc

    try:
        rc = deploy_ram.cmd_deploy(
            camera_backend,
            sh,
            so_path,
            False,
            with_lut=use_lut,
            lut_ko=lut_ko if use_lut else None,
            lut_bundle=lut_bundle if use_lut else None,
            lut_pack_dir=lut_dir if use_lut else None,
        )
    except Exception:
        import traceback
        traceback.print_exc()
        print("DEPLOY_EXC", flush=True)
        raise
    print("DEPLOY_RC", rc)
    return rc


if __name__ == "__main__":
    # termux-usb appends the fd as the final argv; flags may sit before it.
    # 单 APK 版走 /proc/<ppid>/fd/<n> 重开，见 usbfd.resolve_fd。
    from usbfd import resolve_fd

    _argv = sys.argv[1:]
    _with_lut = "--with-lut" in _argv
    _force_model = None
    if "--model" in _argv:
        _i = _argv.index("--model")
        if _i + 1 < len(_argv):
            _force_model = _argv[_i + 1]
    _skip = {"--model", _force_model} if _force_model else {"--model"}
    _plain = [a for a in _argv if not a.startswith("--") and a not in _skip]
    _raw = int(_plain[-1]) if _plain else None
    try:
        _fd, _how = resolve_fd(_raw)
    except RuntimeError as _exc:
        print("usbfd: %s" % _exc, flush=True)
        os._exit(11)
    if _how != "inherited":
        print("usbfd: %s" % _how, flush=True)

    # Hard exit on purpose: libusb1 3.x finalizers assert on Python 3.14 during
    # interpreter shutdown and spray a scary (harmless) traceback after a
    # perfectly successful deploy. Skipping atexit keeps the log clean.
    try:
        _rc = main(_fd, with_lut=_with_lut, force_model=_force_model)
    except SystemExit as _e:
        _rc = int(_e.code or 0)
    except BaseException:
        import traceback
        traceback.print_exc()
        _rc = 1
    try:
        sys.stdout.flush()
        sys.stderr.flush()
    except Exception:
        pass
    os._exit(_rc)
