#!/usr/bin/env python3
"""Pure-RAM deployer for A7R3 extension menu shared libraries (/tmp_bt only, zero flash writes)."""
import argparse
import hashlib
import io
import os
import re
import struct
import sys
import time
import zlib
from pathlib import Path

TOOLS_DIR = Path(__file__).resolve().parent
SDK_DIR = TOOLS_DIR.parent

if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))
from env_config import load_local_env  # noqa: E402

load_local_env(SDK_DIR)

HUD_DIR_ENV = os.environ.get("A7R3_HUD_DIR", "").strip()
PMCA_DIR_ENV = os.environ.get("A7R3_PMCA_DIR", "").strip()
HUD_DIR = Path(HUD_DIR_ENV) if HUD_DIR_ENV else None

for _extra in reversed(
    (
        TOOLS_DIR,
        Path(PMCA_DIR_ENV) if PMCA_DIR_ENV else None,
        TOOLS_DIR / "vendor",
        SDK_DIR / "vendor" / "Sony-PMCA-RE",
        SDK_DIR / "Sony-PMCA-RE",
        SDK_DIR.parent / "Sony-PMCA-RE",
        (HUD_DIR / "vendor").resolve() if HUD_DIR else None,
    )
):
    if _extra is not None and _extra.exists() and str(_extra) not in sys.path:
        sys.path.insert(0, str(_extra))

_HELPER_IMPORT_ERR: Exception | None = None
try:
    from ram_loader.build_mem_writer import build_mem_writer_elf
    from ram_loader.build_show_hex import build_show_hex_elf
    from ram_loader.terminal_shell import shell_command
except Exception as exc:  # pragma: no cover
    _HELPER_IMPORT_ERR = exc
    build_mem_writer_elf = None  # type: ignore[assignment]
    build_show_hex_elf = None  # type: ignore[assignment]
    shell_command = None  # type: ignore[assignment]

_USB_IMPORT_ERR: Exception | None = None
try:
    from pmca.commands.usb import UsbDriverList, getDevice, importDriver, listDevices
    from pmca.platform.backend.senser import SenserPlatformBackend
    from pmca.usb.driver.generic import libusb as _pmca_libusb
    from pmca.usb.sony import (
        SONY_ID_PRODUCT_SENSER,
        SONY_ID_VENDOR,
        SonyMscExtCmdDevice,
        SonyMtpExtCmdDevice,
        SonySenserAuthDevice,
        SonySenserCamera,
        SonySenserDevice,
    )

    # Never drop USB controller on exit.
    SonySenserAuthDevice.stop = lambda self: None
except Exception as exc:  # pragma: no cover - deferred until USB actions run
    _USB_IMPORT_ERR = exc
    UsbDriverList = None  # type: ignore[assignment]
    getDevice = None  # type: ignore[assignment]
    importDriver = None  # type: ignore[assignment]
    listDevices = None  # type: ignore[assignment]
    _pmca_libusb = None  # type: ignore[assignment]
    SONY_ID_PRODUCT_SENSER = (0x02A9, 0x0336)
    SONY_ID_VENDOR = 0x054C
    SenserPlatformBackend = None  # type: ignore[assignment]
    SonyMscExtCmdDevice = None  # type: ignore[assignment]
    SonyMtpExtCmdDevice = None  # type: ignore[assignment]
    SonySenserAuthDevice = None  # type: ignore[assignment]
    SonySenserCamera = None  # type: ignore[assignment]
    SonySenserDevice = None  # type: ignore[assignment]

# ---------------------------------------------------------------- model profiles
# Two bodies, one deployer.  libc keeps the same svc gadget offset; only libdl
# moved: A7R3A (fw 1.00) sits 0x18 lower than A7R3 (v3.10), which is why the
# old hard-coded values drove the R3A into a bad call before.
MODEL_PROFILES = {
    "A7R3": {
        "svc": 0x00024F78, "dlopen": 0x00000BC9, "dlerror": 0x00000E05,
        "max_ram_looks": 18,
        "so": "prebuilt/demo_native_tab7_ram.so",
        "ko": "prebuilt/a7r3_fl4.ko",
        "probe": "prebuilt/a7r3_lut_probe.ko",
        "probe_module": "a7r3_lut_probe",
        "lut_dir": "prebuilt/lut",
    },
    "A7R3A": {
        "svc": 0x00024F78, "dlopen": 0x00000BB1, "dlerror": 0x00000DED,
        "max_ram_looks": 64,
        "so": "prebuilt/r3a/addon_lut.so",
        "ko": "prebuilt/r3a/a7r3_fl4_r3a.ko",
        "probe": "prebuilt/r3a/a7r3_fl4_r3a_probe.ko",
        "probe_module": "a7r3_fl4_prb",
        "lut_dir": "prebuilt/r3a/lut",
    },
}

ACTIVE_MODEL = "A7R3"

LIBC_SVC_OFF = MODEL_PROFILES[ACTIVE_MODEL]["svc"]
LIBDL_DLOPEN_OFF = MODEL_PROFILES[ACTIVE_MODEL]["dlopen"]
LIBDL_DLERROR_OFF = MODEL_PROFILES[ACTIVE_MODEL]["dlerror"]

MAX_SO_BYTES = 4 * 1024 * 1024
MIN_SO_BYTES = 4096
MAX_TMPBT_UPLOAD_BYTES = 8 * 1024 * 1024
TMPBT_PATH_RE = re.compile(r"^/tmp_bt/[A-Za-z0-9._-]+$")
REQUIRED_IM_LIBS = (
    "/libc-2.11.2.so",
    "/libdl-2.11.2.so",
    "/libObj.so",
    "/viewUnified2.so",
    "/libBizFw.so",
    "/libInfraFsys.so",
)


def require_usb_runtime() -> None:
    if _HELPER_IMPORT_ERR is not None:
        raise RuntimeError(
            f"内置纯 RAM 注入助手加载失败 ({_HELPER_IMPORT_ERR})。"
            "请确认已安装依赖: `pip install -r requirements.txt`。"
        )
    if _USB_IMPORT_ERR is not None:
        raise RuntimeError(
            f"USB 运行时依赖加载失败 ({_USB_IMPORT_ERR})。"
            "请先安装 `pip install -r requirements.txt`（已内置精简版 tools/vendor/pmca，无需单独克隆 Sony-PMCA-RE）。"
        )


def validate_tmpbt_path(remote_path: str) -> None:
    if not TMPBT_PATH_RE.fullmatch(remote_path):
        raise ValueError(
            f"拒绝不安全的远程路径: {remote_path!r} (仅允许 /tmp_bt/<文件名>，禁止路径穿越或特殊字符)"
        )
    if ".." in remote_path:
        raise ValueError(f"拒绝包含 '..' 的远程路径: {remote_path!r}")


def validate_tmpbt_data(data: bytes) -> None:
    if not data:
        raise ValueError("拒绝向 /tmp_bt 上传空数据 (0 bytes)")
    if len(data) > MAX_TMPBT_UPLOAD_BYTES:
        raise ValueError(
            f"上传文件过大 ({len(data)} bytes > {MAX_TMPBT_UPLOAD_BYTES} bytes)，拒绝写入 /tmp_bt"
        )


def validate_arm32_shared_elf(so_path: Path) -> bytes:
    if not so_path.exists():
        raise FileNotFoundError(f"找不到插件文件: {so_path}")
    if not so_path.is_file():
        raise ValueError(f"目标路径不是普通文件: {so_path}")

    size = so_path.stat().st_size
    if size < MIN_SO_BYTES or size > MAX_SO_BYTES:
        raise ValueError(
            f"插件大小越界 ({size} bytes)，允许范围为 {MIN_SO_BYTES} ~ {MAX_SO_BYTES} bytes"
        )

    data = so_path.read_bytes()
    if len(data) < 52 or data[:4] != b"\x7fELF":
        raise ValueError(f"文件头不是有效的 ELF 格式: {so_path}")

    ei_class = data[4]
    ei_data = data[5]
    if ei_class != 1 or ei_data != 1:
        raise ValueError(
            f"非 ELF32 小端格式 (class={ei_class}, data={ei_data})，目标设备要求 ARM32 LE"
        )

    e_type, e_machine = struct.unpack_from("<HH", data, 16)
    if e_type != 3:
        raise ValueError(f"ELF 类型不是共享库 ET_DYN (e_type={e_type})")
    if e_machine != 40:
        raise ValueError(f"ELF 架构不是 ARM (e_machine={e_machine}, 期望 40)")
    return data


def validate_arm32_kmod_elf(ko_path: Path) -> bytes:
    if not ko_path.is_file():
        raise FileNotFoundError(f"找不到内核模块: {ko_path}")
    data = ko_path.read_bytes()
    if len(data) < 52 or data[:4] != b"\x7fELF":
        raise ValueError(f"内核模块不是有效 ELF: {ko_path}")
    if data[4] != 1 or data[5] != 1:
        raise ValueError(f"非 ELF32 LE 内核模块: {ko_path}")
    e_type, e_machine = struct.unpack_from("<HH", data, 16)
    if e_type != 1 or e_machine != 40:
        raise ValueError(f"期望 ARM32 ET_REL (.ko)，实际 e_type={e_type}, e_machine={e_machine}")
    return data


def apply_model_profile(name: str) -> None:
    """Point the deployer at one body: patch offsets + remember the choice."""
    global LIBC_SVC_OFF, LIBDL_DLOPEN_OFF, LIBDL_DLERROR_OFF, ACTIVE_MODEL
    prof = MODEL_PROFILES[name]
    LIBC_SVC_OFF = prof["svc"]
    LIBDL_DLOPEN_OFF = prof["dlopen"]
    LIBDL_DLERROR_OFF = prof["dlerror"]
    ACTIVE_MODEL = name


def model_paths(name: str) -> dict[str, Path]:
    """Default artifact paths for a body (all relative to the repo root)."""
    prof = MODEL_PROFILES[name]
    return {key: SDK_DIR / prof[key] for key in ("so", "ko", "probe", "lut_dir")}


def _pick_model(model_str: str) -> str:
    up = (model_str or "").upper()
    # A7R3A must be tested first: "ILCE-7RM3A" contains "ILCE-7RM3".
    if "ILCE-7RM3A" in up or "7RM3A" in up:
        return "A7R3A"
    if "ILCE-7RM3" in up or "7RM3" in up:
        return "A7R3"
    return ""


def detect_camera_model(dev, force: bool = False) -> str:
    """Identify the body, select its offsets and return the profile name.

    Fails closed on an unknown body unless --force is given; the caller may
    treat the returned name as authoritative.
    """
    require_usb_runtime()
    cam = SonySenserCamera(dev)
    get_model = getattr(cam, "getModel", None)
    if not callable(get_model):
        apply_model_profile("A7R3")
        return ACTIVE_MODEL

    try:
        model_info = get_model()
    except Exception as exc:
        if force:
            print(f"[!] 无法读取机身型号 ({exc})，已按 --force 使用 A7R3 偏移")
            apply_model_profile("A7R3")
            return ACTIVE_MODEL
        raise RuntimeError(
            f"无法读取机身型号，无法确认机型 ({exc})。"
            "当前偏移仅针对 ILCE-7RM3 v3.10 / ILCE-7RM3A fw1.00；如确需强制实验，请传 --force。"
        ) from exc

    model_str = str(model_info or "").strip()
    if not model_str:
        if force:
            print("[!] 机身型号为空，已按 --force 使用 A7R3 偏移")
            apply_model_profile("A7R3")
            return ACTIVE_MODEL
        raise RuntimeError(
            "机身型号为空，无法确认机型。"
            "当前偏移仅针对 ILCE-7RM3 v3.10 / ILCE-7RM3A fw1.00；如确需强制实验，请传 --force。"
        )

    print(f"[*] 检测到机身型号信息: {model_str}")
    name = _pick_model(model_str)
    if not name:
        if force:
            print("[!] 未知机型，已按 --force 使用 A7R3 偏移")
            name = "A7R3"
        else:
            raise RuntimeError(
                f"机身型号校验未通过: {model_str!r}（仅支持 ILCE-7RM3 / ILCE-7RM3A）。"
                "如确需强制实验，请传 --force。"
            )
    apply_model_profile(name)
    prof = MODEL_PROFILES[name]
    print(f"[*] 使用 {name} 偏移: dlopen={prof['dlopen']:#010x} "
          f"dlerror={prof['dlerror']:#010x} svc={prof['svc']:#010x}")
    return name


def check_camera_model(dev, force: bool = False) -> str:
    """Backward-compatible alias (older callers ignore the return value)."""
    return detect_camera_model(dev, force=force)


def open_usb_drivers():
    """Open PMCA USB drivers safely across Windows, macOS, and Linux."""
    require_usb_runtime()
    if sys.platform == "win32":
        contexts = []
        try:
            from pmca.usb.driver.windows.msc import MscContext as WinMscContext

            contexts.append(WinMscContext())
        except Exception:
            pass
        contexts.extend(
            [
                _pmca_libusb.MscContext(),
                _pmca_libusb.MtpContext(),
                _pmca_libusb.VendorSpecificContext(),
            ]
        )
        print("Using drivers " + ", ".join(c.name for c in contexts))
        return UsbDriverList(*contexts)
    return importDriver(None)


def diagnose_sony_usb_state() -> str:
    """Inspect raw USB devices (VID 0x054c) to pinpoint driver/mode issues."""
    try:
        import usb.core

        devs = list(usb.core.find(find_all=True, idVendor=SONY_ID_VENDOR) or ())
    except Exception as exc:
        return (
            f"无法扫描 libusb 设备 ({exc})。"
            + (
                "Windows 请用 Zadig 安装 libusb-win32/libusbK。"
                if sys.platform == "win32"
                else ("macOS 请确认已执行 `brew install libusb`。" if sys.platform == "darwin" else "请安装 libusb-1.0-0 并检查权限。")
            )
        )

    if not devs:
        if sys.platform == "win32":
            try:
                from win_usb_driver import SENSER_PIDS, list_sony_pnp_devices

                pnp_present = [d for d in list_sony_pnp_devices(present_only=True) if d["present"]]
                if pnp_present:
                    pnp_desc = ", ".join(
                        f"0x054C:0x{d['pid']:04x} (Status={d['status']}, Service={d['service'] or '无驱动'})"
                        for d in pnp_present
                    )
                    if any(d["pid"] in SENSER_PIDS for d in pnp_present):
                        return (
                            f"Windows PnP 检测到相机已进入 Service Mode ({pnp_desc})，但尚未绑定 libusb0 驱动。\n"
                            "请右键以管理员运行 `一键注入拓展菜单.bat` 自动装配驱动（或确认安全软件未拦截驱动安装），若相机屏幕无响应请重开电源后重试。"
                        )
                    return (
                        f"Windows PnP 检测到 Sony 设备 ({pnp_desc})，但 libusb 尚未接管该接口。"
                        "请运行 `一键注入拓展菜单.bat` 自动切换临时 libusb-win32 驱动。"
                    )
            except Exception:
                pass
        return (
            "USB 总线上未发现 Sony (0x054c) 设备：请确认相机已开机、使用带数据传输能力的 USB 线直连电脑，"
            "且相机 MENU -> 设置 -> USB连接 设为「大容量存储 (Mass Storage)」。"
        )

    lines = []
    saw_senser = False
    saw_mtp = False
    saw_msc = False
    for d in devs:
        pid = int(getattr(d, "idProduct", 0))
        classes = []
        try:
            for cfg in d:
                for intf in cfg:
                    classes.append(intf.bInterfaceClass)
        except Exception:
            pass
        if pid in SONY_ID_PRODUCT_SENSER or 0xFF in classes:
            saw_senser = True
        if 0x06 in classes:
            saw_mtp = True
        if 0x08 in classes:
            saw_msc = True
        cls_str = ",".join(f"0x{c:02x}" for c in sorted(set(classes))) or "unknown"
        lines.append(f"0x{SONY_ID_VENDOR:04x}:0x{pid:04x} (class={cls_str})")

    hints = []
    if saw_senser:
        if sys.platform == "win32":
            hints.append(
                "相机已处于 Service Mode，但 Windows 未能在该 PID 上打开 libusb！"
                "请保持相机连接，打开 Zadig -> Options -> List All Devices -> "
                "找到新出现的 Sony 设备（PID 0336/02A9），安装 `libusb-win32` 驱动后重试。"
            )
        elif sys.platform == "darwin":
            hints.append(
                "相机已处于 Service Mode，但 macOS 无法打开该接口（请确认 `brew install libusb` 且无权限/驱动占用问题）。"
            )
        else:
            hints.append(
                "相机已处于 Service Mode，但 Linux 无权限或被占用（请配置 054c udev 规则或用 sudo 重试）。"
            )
    elif saw_mtp:
        hints.append(
            "相机当前处于 MTP / PTP 模式（class=0x06）：请在相机 MENU -> 设置 -> USB连接 中改为「大容量存储 (Mass Storage)」。"
        )
    elif saw_msc:
        if sys.platform == "win32":
            hints.append(
                "相机处于 MSC 模式但切换失败：请尝试用 Zadig 为 Sony Mass Storage 绑定 `libusb-win32`，并确认相机未处于回放/菜单忙碌状态或更换 USB 直连口。"
            )
        elif sys.platform == "darwin":
            hints.append(
                "相机处于 MSC 模式但 macOS 系统驱动正占用磁盘（macOS 下 libusb 通常无法直接抢占已挂载的 MSC）："
                "请尝试先弹出/卸载相机磁盘卷 (`diskutil unmountDisk ...`)、安装 Sony 官方 PMCA DriverLoader kext，或避免使用转接 Hub。"
            )
        else:
            hints.append(
                "相机处于 MSC 模式但切换失败：请确认未被系统挂载占用（可先 umount），并检查 udev 规则或使用 sudo。"
            )
    return f"USB 总线检测到: {', '.join(lines)}。" + (" ".join(hints) if hints else "")


def ensure_service_terminal(driver, force: bool = False, on_wait_senser=None):
    require_usb_runtime()
    try:
        dev = getDevice(driver)
    except Exception as exc:
        raise RuntimeError(f"枚举 Sony 设备失败 ({exc})\nUSB 诊断: {diagnose_sony_usb_state()}") from exc
    if not dev:
        raise RuntimeError(f"No Sony device found\nUSB 诊断: {diagnose_sony_usb_state()}")

    if isinstance(dev, SonyMtpExtCmdDevice):
        raise RuntimeError(
            "检测到相机当前处于 MTP 模式，无法直接进入 Service Mode。\n"
            "请在相机 MENU -> 设置(黄箱子) -> USB连接 设为「大容量存储 (Mass Storage)」后重试。"
        )

    if isinstance(dev, SonySenserDevice):
        # Only the terminal liveness probe is allowed to trigger re-authentication.
        # The model check runs afterwards so a wrong-model error is not swallowed.
        try:
            for _ in range(5):
                dev.readTerminal()
                time.sleep(0.05)
            shell_command(dev, "echo PING", timeout=2)
            terminal_ready = True
        except Exception:
            terminal_ready = False

        if terminal_ready:
            print("[+] Service terminal already active.")
        else:
            auth = SonySenserAuthDevice(dev.driver)
            auth.start()
            auth.authenticate()
            SonySenserCamera(dev).setTerminalEnable(True)
            time.sleep(0.5)
            for _ in range(5):
                dev.readTerminal()
                time.sleep(0.05)
        check_camera_model(dev, force=force)
        return dev

    if isinstance(dev, SonyMscExtCmdDevice):
        if not hasattr(dev.driver, "vendorRequestOut"):
            raise RuntimeError(
                "当前相机 Mass Storage 接口仍使用 Windows 原生存储驱动，无法直接发送 Service Mode 控制指令。\n"
                "请改用根目录的 `一键注入拓展菜单.bat`（或执行 `python tools/a7r3_addon_console.py one-click`）自动完成临时驱动切换与还原。"
            )
        try:
            auth = SonySenserAuthDevice(dev.driver)
            auth.start()
            auth.authenticate()
        except Exception as exc:
            raise RuntimeError(
                f"向相机发送 Service Mode 认证握手失败 ({exc})\nUSB 诊断: {diagnose_sony_usb_state()}"
            ) from exc

        senser_dev = None
        deadline = time.monotonic() + 25.0
        attempt = 0
        while time.monotonic() < deadline:
            time.sleep(0.5)
            attempt += 1
            if callable(on_wait_senser) and attempt >= 2:
                try:
                    if on_wait_senser():
                        deadline = max(deadline, time.monotonic() + 15.0)
                except Exception as cb_exc:
                    raise RuntimeError(f"自动切换 Service Mode 驱动失败: {cb_exc}") from cb_exc
            try:
                devices = [d for d in listDevices(driver, True) if isinstance(d, SonySenserDevice)]
                if len(devices) == 1:
                    senser_dev = devices[0]
                    break
            except Exception:
                pass
        if not senser_dev:
            raise RuntimeError(
                "Timed out waiting for Service Mode (25s)\n"
                f"USB 诊断: {diagnose_sony_usb_state()}"
            )
        senser_auth = SonySenserAuthDevice(senser_dev.driver)
        senser_auth.start()
        senser_auth.authenticate()
        SonySenserCamera(senser_dev).setTerminalEnable(True)
        time.sleep(0.5)
        for _ in range(5):
            senser_dev.readTerminal()
            time.sleep(0.05)
        check_camera_model(senser_dev, force=force)
        return senser_dev

    raise RuntimeError(f"Unsupported Sony device state: {type(dev).__name__}\nUSB 诊断: {diagnose_sony_usb_state()}")


def upload_tmpbt(backend, sh, remote_path: str, data: bytes, executable: bool = False) -> None:
    validate_tmpbt_path(remote_path)
    validate_tmpbt_data(data)

    want_md5 = hashlib.md5(data).hexdigest()
    cur = sh(f"if [ -f {remote_path} ]; then /bin/busybox md5sum {remote_path}; fi")
    if not re.fullmatch(want_md5 + r"\s+" + re.escape(remote_path), cur.strip()):
        backend.writeFile(remote_path, io.BytesIO(data))
        got = sh(f"/bin/busybox md5sum {remote_path}")
        if not re.fullmatch(want_md5 + r"\s+" + re.escape(remote_path), got.strip()):
            raise RuntimeError(f"MD5 mismatch for {remote_path}")
    if executable:
        rc = sh(f"/bin/busybox chmod 700 {remote_path}; echo RC_$?")
        if "RC_0" not in rc:
            raise RuntimeError(f"chmod 700 failed: {rc!r}")


def read_camera_file_verified(backend, sh, remote_path: str) -> bytes:
    """Read a firmware/system file read-only via Senser USB and verify MD5."""
    md5_out = sh(f"/bin/busybox md5sum {remote_path}")
    m = re.search(rf"([0-9a-f]{{32}})\s+{re.escape(remote_path)}", md5_out)
    if not m:
        raise RuntimeError(f"无法获取相机文件 {remote_path} 的 MD5: {md5_out!r}")
    want_md5 = m.group(1)

    buf = io.BytesIO()
    backend.readFile(remote_path, buf)
    data = buf.getvalue()
    if not data:
        raise RuntimeError(f"从相机读取 {remote_path} 返回空数据")

    got_md5 = hashlib.md5(data).hexdigest()
    if got_md5 != want_md5:
        raise RuntimeError(
            f"读取 {remote_path} MD5 校验失败: 期望 {want_md5}, 实际 {got_md5}"
        )
    return data


def parse_map_rx_base(maps_text: str, suffix: str) -> int | None:
    for line in maps_text.splitlines():
        parts = line.split()
        if len(parts) >= 6 and parts[-1].endswith(suffix) and parts[1] == "r-xp":
            return int(parts[0].split("-")[0], 16)
    return None


def get_verified_im_pid(sh, force: bool = False) -> int:
    raw = sh("/bin/busybox pidof im.elf").strip()
    tokens = [tok for tok in raw.split() if tok.isdigit()]
    if len(tokens) != 1:
        raise RuntimeError(f"异常的 im.elf PID 数量: {raw!r}")
    pid = int(tokens[0])
    if pid <= 0:
        raise RuntimeError(f"非法 PID: {pid}")
    comm = sh(f"/bin/busybox cat /proc/{pid}/comm 2>/dev/null || true").strip()
    if comm != "im.elf":
        raise RuntimeError(f"/proc/{pid}/comm 校验失败: 期望 'im.elf'，实际 {comm!r}")
    if not (10 <= pid <= 2000) and not force:
        raise RuntimeError(f"非预期的 im.elf PID={pid}，如需跳过请传 --force")
    exe = sh(f"/bin/busybox readlink /proc/{pid}/exe 2>/dev/null || true").strip()
    if exe and not exe.endswith("/im.elf") and not force:
        raise RuntimeError(f"/proc/{pid}/exe 校验失败: {exe!r}，如需跳过请传 --force")
    if pid != 158:
        print(
            f"[*] 检测到 im.elf PID={pid}（常规启动通常为 158，关闭蓝牙/飞行模式等会导致 PID 偏移，已通过 comm/exe 校验）"
        )
    return pid


def check_tmpbt_space(sh, need_bytes: int) -> None:
    mounts = sh("/bin/busybox grep ' /tmp_bt ' /proc/mounts").strip()
    is_tmpfs = bool(re.search(r"^\S+\s+/tmp_bt\s+tmpfs\s", mounts, re.M))
    if is_tmpfs:
        sh("mount -o remount,size=16M /tmp_bt")
    elif not mounts:
        # Sony's BTUtils only mounts /tmp_bt tmpfs when Bluetooth is enabled.
        # If Bluetooth is OFF or Airplane Mode is ON, mount a pure-RAM 16M tmpfs ourselves.
        if "DIR_OK" not in sh("if [ -d /tmp_bt ]; then echo DIR_OK; fi"):
            raise RuntimeError("/tmp_bt 目录不存在，拒绝继续以保护 Flash")
        print("[*] 检测到相机未挂载 /tmp_bt（可能关闭了蓝牙或开启了飞行模式），正在挂载 16M 纯内存 tmpfs（零 Flash 写入）...")
        sh("mount -t tmpfs -o size=16M none /tmp_bt")
        mounts = sh("/bin/busybox grep ' /tmp_bt ' /proc/mounts").strip()
        if not re.search(r"^\S+\s+/tmp_bt\s+tmpfs\s", mounts, re.M):
            raise RuntimeError(f"挂载 /tmp_bt tmpfs 失败，拒绝继续以保护 Flash: {mounts!r}")
    else:
        raise RuntimeError(f"/tmp_bt 不是 tmpfs 分区，拒绝继续以保护 Flash: {mounts!r}")
    df_out = sh("/bin/busybox df -k /tmp_bt 2>/dev/null || true")
    avail_kb = None
    for line in df_out.splitlines()[1:]:
        cols = line.split()
        if len(cols) >= 4 and cols[3].isdigit():
            avail_kb = int(cols[3])
            break
    need_kb = (need_bytes // 1024) + 1024
    if avail_kb is not None and avail_kb < need_kb:
        raise RuntimeError(
            f"/tmp_bt 可用内存空间不足: 剩余 {avail_kb} KB < 至少需要 {need_kb} KB"
        )


def parse_syscall_result(text: str) -> int:
    rc = re.search(r"(?:^|\s)SVC_RC_(\d+)\s*$", text)
    scalar = re.search(r"(?:^|\s)([a-f0-9]{8})\s+SVC_RC_0\s*$", text)
    if not rc or int(rc[1]) != 0 or not scalar:
        raise RuntimeError(f"Remote syscall failed: {text!r}")
    val = int(scalar[1], 16)
    if val >= 0xFFFFF001:
        raise OSError((1 << 32) - val, f"errno {(1 << 32) - val}")
    return val


def read_mem_bytes(sh, reader: str, addr: int, length: int) -> bytes:
    hex_str = sh(f"{reader} 0x{addr:x} {length}").strip().replace(" ", "").replace("\n", "")
    data = bytes.fromhex(hex_str)
    if len(data) != length:
        raise RuntimeError(f"Short read at {addr:#x}: {len(data)}/{length}")
    return data


def _ensure_dual_hud_runtime_bin(backend, sh) -> None:
    """Prepare & upload /tmp_bt/dual_hud_payload.bin from local cache, local uxc, or camera read-only."""
    from gen_dual_hud_payload import (
        CAMERA_BIN_PATH,
        CAMERA_UXC_PATH,
        DEFAULT_BIN_OUT,
        find_local_uxc,
        generate_runtime_bin,
        validate_runtime_bin,
    )

    bin_bytes: bytes | None = None
    if DEFAULT_BIN_OUT.is_file():
        try:
            bin_bytes = validate_runtime_bin(DEFAULT_BIN_OUT)
        except Exception:
            bin_bytes = None

    if bin_bytes is None:
        uxc_path = find_local_uxc()
        if uxc_path is not None:
            try:
                generate_runtime_bin(uxc_path.read_bytes(), DEFAULT_BIN_OUT)
                bin_bytes = validate_runtime_bin(DEFAULT_BIN_OUT)
                print(f"[+] 已从本地 {uxc_path.name} 生成运行时双显载荷: {DEFAULT_BIN_OUT.name}")
            except Exception as exc:
                print(f"[!] 警告: 本地 viewStlrec.uxc 未通过双显指纹校验 ({exc})")

    if bin_bytes is None:
        try:
            print(f"[*] 正在从相机只读获取 {CAMERA_UXC_PATH} 以生成运行时双显载荷...")
            uxc_bytes = read_camera_file_verified(backend, sh, CAMERA_UXC_PATH)
            generate_runtime_bin(uxc_bytes, DEFAULT_BIN_OUT)
            bin_bytes = validate_runtime_bin(DEFAULT_BIN_OUT)
            print(f"[+] 已缓存运行时双显载荷: {DEFAULT_BIN_OUT.name} ({len(bin_bytes)} bytes)")
        except Exception as exc:
            print(f"[!] 警告: 未能准备运行时双显载荷 ({exc})；水平仪与直方图同显将保持置灰透传。")
            sh(f"rm -f {CAMERA_BIN_PATH}")
            return

    upload_tmpbt(backend, sh, CAMERA_BIN_PATH, bin_bytes)


def _run_insmod(sh, remote_ko: str, mod_name: str) -> str:
    cmd = (
        "INSMOD=/sbin/insmod; [ -x \"$INSMOD\" ] || INSMOD=insmod; "
        f"$INSMOD {remote_ko} 2>&1; echo INSMOD_RC_$?; "
        f"/bin/busybox grep -q '^{mod_name} ' /proc/modules && echo MOD_OK || echo MOD_NO"
    )
    out = sh(cmd, timeout=20)
    if "INSMOD_RC_0" not in out or "MOD_OK" not in out:
        raise RuntimeError(f"insmod {remote_ko} 失败:\n{out}")
    return out


def cmd_probe_lut(backend, sh, probe_ko: Path, module: str = "a7r3_lut_probe") -> int:
    """Load the read-only site probe, print dmesg, then unload it.

    A7R3 uses a7r3_lut_probe; A7R3A ships a7r3_fl4_prb (same DRYRUN build).
    """
    ko_bytes = validate_arm32_kmod_elf(probe_ko)
    sh("echo -n 'keepalive' > /sys/power/wake_lock 2>/dev/null || true")
    check_tmpbt_space(sh, len(ko_bytes) + 4096)
    mods = sh("/bin/busybox cat /proc/modules 2>/dev/null || true")
    if f"{module} " in mods:
        sh(f"/sbin/rmmod {module} 2>/dev/null || rmmod {module} 2>/dev/null || true")
    remote_ko = f"/tmp_bt/{module}.ko"
    upload_tmpbt(backend, sh, remote_ko, ko_bytes)
    _run_insmod(sh, remote_ko, module)
    print(sh(f"/bin/busybox dmesg | /bin/busybox grep {module} | /bin/busybox tail -n 20 || true"))

    rc = 0
    try:
        rm_out = sh(
            f"/sbin/rmmod {module} 2>&1 || rmmod {module} 2>&1; "
            f"rm -f {remote_ko}; echo RMMOD_RC_$?",
            timeout=30,
        )
        print(rm_out)
    except Exception as exc:  # noqa: BLE001 - terminal may go silent right after rmmod
        print(f"[!] rmmod 未在 30s 内返回: {exc}")

    try:
        left = sh(f"/bin/busybox cat /proc/modules 2>/dev/null | /bin/busybox grep {module} || true", timeout=8)
    except Exception:
        left = "(终端无响应)"
    if module in left:
        print("[!] 探针模块仍在 /proc/modules 中。不要继续部署；请关机拔电池冷启动后再试。")
        rc = 2
    elif left == "(终端无响应)":
        print("[!] 无法确认探针是否卸载（Service 终端已无响应）。请关机拔电池冷启动后再试。")
        rc = 3
    else:
        print("[+] 探针已卸载，相机可继续使用。")
    return rc


CARD_FILESYSTEMS = ("vfat", "exfat", "msdos", "ntfs", "fuseblk")


def merge_lut_packs(packs, max_looks: int = 64) -> bytes:
    """Concatenate several ZVLOOK01 packs into the single-bundle form the menu
    loader reads from /tmp_bt (the phone cannot always write the SD card)."""
    header, entry = 20, 2156
    body = bytearray()
    n = 0
    for name, data in packs:
        if len(data) < header + 4 or data[:8] != b"ZVLOOK01":
            raise ValueError(f"无效的 ZVLOOK01 LUT 包: {name}")
        ver, cnt, esz = struct.unpack_from("<III", data, 8)
        if ver != 1 or esz != entry or len(data) != header + cnt * entry + 4:
            raise ValueError(f"LUT 包头/长度不符: {name}")
        take = min(cnt, max_looks - n)
        if take <= 0:
            break
        body += data[header:header + take * entry]
        n += take
        if n >= max_looks:
            break
    if not n:
        raise ValueError("没有可合并的 LUT look")
    out = bytearray(b"ZVLOOK01") + struct.pack("<III", 1, n, entry) + bytes(body)
    out += struct.pack("<I", zlib.crc32(bytes(out)) & 0xFFFFFFFF)
    return bytes(out)


CARD_SKIP_PREFIXES = ("/etc", "/system", "/setting", "/lens", "/cert", "/log",
                       "/tmp", "/proc", "/sys", "/dev", "/var", "/usr", "/bin")


def find_card_mounts(sh) -> list[str]:
    """只挑真正挂载了内存卡的目录。

    机身固件把 /etc /setting /cert /lens 这些分区也挂成 vfat，按 fstype 收集会
    把 LUT 拷到一堆系统分区里（实测出现过 /etc/LUT、/setting/LUT）。卡片上一定
    有 DCIM（拍照目录），用它做判据，并排除系统路径。
    """
    try:
        out = sh("/bin/busybox cat /proc/mounts 2>/dev/null || true")
    except Exception:
        return []
    cands = []
    for line in out.splitlines():
        f = line.split()
        if len(f) < 3 or f[2].lower() not in CARD_FILESYSTEMS:
            continue
        mnt = f[1].replace("\\040", " ")
        if mnt.startswith(CARD_SKIP_PREFIXES):
            continue
        if mnt not in cands:
            cands.append(mnt)
    cards = []
    for mnt in cands:
        probe = sh(f"/bin/busybox ls {mnt}/DCIM >/dev/null 2>&1; echo D_$?")
        if "D_0" in probe:
            cards.append(mnt)
    if not cards:
        print("[!] 没找到带 DCIM 的卡挂载点，跳过拷卡（LUT 仍在 /tmp_bt，本次生效）")
    return cards


def push_lut_to_card(sh, names, quiet: bool = False) -> bool:
    """Copy /tmp_bt/<name> into <mount>/LUT so the card copy is up to date."""
    mounts = find_card_mounts(sh)
    if not mounts:
        if not quiet:
            print("[!] 相机 shell 看不到内存卡挂载点，跳过拷贝到卡"
                  "（LUT 已放进 /tmp_bt，本次仍会生效）")
        return False
    copied = False
    for mnt in mounts:
        target = mnt.rstrip("/") + "/LUT"
        made = sh(f"/bin/busybox mkdir -p {target} 2>/dev/null; echo MK_$?")
        if "MK_0" not in made:
            if not quiet:
                print(f"[!] 无法创建 {target}，跳过 {mnt}")
            continue
        for name in names:
            res = sh(f"/bin/busybox cp /tmp_bt/{name} {target}/{name} 2>&1; echo CP_$?")
            if "CP_0" not in res:
                if not quiet:
                    print(f"[!] 拷贝 {name} -> {target} 失败: {res.strip()}")
                continue
            copied = True
        if copied:
            print(f"[+] LUT 已复制到 {target}（相机里点一次「刷新 SD 卡 LUT 包」即可读到）")
    return copied


def ensure_fl4_kmod_loaded(backend, sh, lut_ko: Path, bundle_path: Path | None,
                           pack_dir: Path | None = None) -> None:
    packs = []
    if pack_dir is not None and pack_dir.is_dir():
        for p in sorted(pack_dir.glob("*.bin")):
            data = p.read_bytes()
            if len(data) < 24 or len(data) > 40960 or data[:8] != b"ZVLOOK01":
                raise ValueError(f"无效的 ZVLOOK01 LUT 包: {p}")
            packs.append((p.name, data))
    elif bundle_path is not None:
        if not bundle_path.is_file():
            raise FileNotFoundError(f"找不到 LUT 包文件: {bundle_path}")
        data = bundle_path.read_bytes()
        if len(data) < 24 or len(data) > 40960 or data[:8] != b"ZVLOOK01":
            raise ValueError(f"无效的 ZVLOOK01 LUT 包: {bundle_path}")
        packs.append(("a7r3_looks.bin", data))
    if packs:
        check_tmpbt_space(sh, sum(len(d) for _, d in packs) + 4096)
        for name, data in packs:
            remote = "/tmp_bt/" + name
            upload_tmpbt(backend, sh, remote, data)
            print(f"[+] 已上传 {remote} ({len(data)} bytes)")
        # 逐包上传 + 写索引：菜单 .so 按索引把每个包当独立 pack 读，
        # 于是「SD 卡 LUT 包」里仍有包名（单一合并包只会显示「全部」）。
        index = "\n".join(name for name, _ in packs) + "\n"
        upload_tmpbt(backend, sh, "/tmp_bt/a7r3_packs.txt", index.encode("utf-8"))
        print(f"[+] 已写包索引 /tmp_bt/a7r3_packs.txt ({len(packs)} 个包)")
        # 仍上传合并包：旧版 .so 只认这一个文件，作为兼容兜底。
        max_looks = MODEL_PROFILES[ACTIVE_MODEL]["max_ram_looks"]
        merged = merge_lut_packs(packs, max_looks=max_looks)
        if len(merged) <= MAX_TMPBT_UPLOAD_BYTES:
            upload_tmpbt(backend, sh, "/tmp_bt/a7r3_looks.bin", merged)
            looks = struct.unpack_from("<I", merged, 12)[0]
            print(f"[+] 已上传合并包 /tmp_bt/a7r3_looks.bin "
                  f"({len(merged)} bytes, {looks} looks, 上限 {max_looks})")
        else:
            print(f"[!] 合并包 {len(merged)} bytes 超过 /tmp_bt 上传上限，跳过 RAM 路径")
        # Best effort: also drop them on the card so the camera reloads them
        # from SD after a reboot (the RAM copy is gone then).
        push_lut_to_card(sh, [name for name, _ in packs], quiet=True)

    mods = sh("/bin/busybox cat /proc/modules 2>/dev/null || true")
    if "a7r3_fl4 " in mods:
        print("[*] a7r3_fl4 已在内核中加载，跳过重复 insmod")
    else:
        ko_bytes = validate_arm32_kmod_elf(lut_ko)
        check_tmpbt_space(sh, len(ko_bytes) + 4096)
        upload_tmpbt(backend, sh, "/tmp_bt/a7r3_fl4.ko", ko_bytes)
        _run_insmod(sh, "/tmp_bt/a7r3_fl4.ko", "a7r3_fl4")
        print(f"[+] insmod {ACTIVE_MODEL} 内核模块成功 ({len(ko_bytes)} bytes)")
        print(f"[*] 机型档 {ACTIVE_MODEL}: {lut_ko.name}, RAM LUT 上限 "
              f"{MODEL_PROFILES[ACTIVE_MODEL]['max_ram_looks']} looks")
    print(sh("/bin/busybox dmesg | /bin/busybox grep a7r3_fl4 | /bin/busybox tail -n 10 || true"))


def cmd_lut_stat(backend, sh) -> int:
    mods = sh("/bin/busybox grep a7r3_ /proc/modules 2>/dev/null || echo '(no a7r3_* module loaded)'")
    print(mods)
    if "a7r3_fl4 " in mods:
        from ram_loader import wrap_arm_elf

        ping_code = struct.pack(
            "<9I",
            0xE3A00C7E,  # mov r0, #0x7e00
            0xE3800059,  # orr r0, r0, #0x59  (A7R3_LUT_FD_STAT = 0x7E59)
            0xE3A01000,  # mov r1, #0
            0xE3A02000,  # mov r2, #0
            0xE3A07004,  # mov r7, #4 (__NR_write)
            0xEF000000,  # svc #0
            0xE3A00000,  # mov r0, #0
            0xE3A07001,  # mov r7, #1 (__NR_exit)
            0xEF000000,  # svc #0
        )
        ping_elf = wrap_arm_elf(ping_code)
        upload_tmpbt(backend, sh, "/tmp_bt/lut_stat_ping", ping_elf, executable=True)
        sh("/tmp_bt/lut_stat_ping; /bin/busybox rm -f /tmp_bt/lut_stat_ping")
    print(
        sh(
            "/bin/busybox dmesg | /bin/busybox grep -E 'a7r3_fl4|a7r3_lut' | "
            "/bin/busybox tail -n 30 || true"
        )
    )
    print(sh("/bin/busybox grep SDK_LUT /tmp_bt/addon.log 2>/dev/null | /bin/busybox tail -n 15 || true"))
    return 0



R3A_PROBE_RE = re.compile(
    r"a7r3_fl4: probe (\w+) @([0-9a-fA-F]{8}) (MATCH|MISMATCH)"
)
R3A_PROBE_SUM = re.compile(r"a7r3_fl4: probe done (\d+)/(\d+) matched")


def probe_sites_r3a(backend, sh, probe_ko: Path) -> int:
    """Load the A7R3A DRYRUN probe, print the five site verdicts, clean up.

    The probe always unloads itself (init returns -22), so a non-zero insmod
    exit code is expected and must not be treated as a hard failure.
    """
    ko_bytes = validate_arm32_kmod_elf(probe_ko)
    check_tmpbt_space(sh, len(ko_bytes) + 4096)
    remote = "/tmp_bt/a7r3_fl4_prb.ko"
    upload_tmpbt(backend, sh, remote, ko_bytes)
    sh(
        'INSMOD=/sbin/insmod; [ -x "$INSMOD" ] || INSMOD=insmod; '
        f"$INSMOD {remote} 2>&1; echo INSMOD_RC_$?"
    )
    out = sh("/bin/busybox dmesg | /bin/busybox tail -n 40 || true")
    sh(f"/bin/busybox rm -f {remote} 2>/dev/null || true")

    hits = R3A_PROBE_RE.findall(out)
    if not hits:
        print("[!] 站点探测没有输出（旧固件可能已加载过模块），跳过预检")
        return 0
    bad = []
    for name, addr, verdict in hits:
        print(f"    probe {name:<10} @{addr} {verdict}")
        if verdict != "MATCH":
            bad.append(name)
    summary = R3A_PROBE_SUM.search(out)
    if summary:
        print(f"[*] 站点匹配 {summary.group(1)}/{summary.group(2)}")
    if bad:
        print(f"[!] 站点不匹配: {', '.join(bad)}")
        return 5
    print("[+] 5 个站点全部匹配")
    return 0

def cmd_deploy(
    backend,
    sh,
    so_path: Path,
    open_now: bool,
    force: bool = False,
    with_lut: bool = False,
    lut_ko: Path | None = None,
    lut_bundle: Path | None = None,
    lut_pack_dir: Path | None = None,
) -> int:
    require_usb_runtime()
    from ram_loader.build_ram_tools import (
        build_dlopen_stub_bytes,
        build_remote_dlopen_elf,
        build_remote_svc_elf,
    )

    so_bytes = validate_arm32_shared_elf(so_path)

    sh("echo -n 'keepalive' > /sys/power/wake_lock 2>/dev/null || true")
    if with_lut:
        if lut_ko is None:
            lut_ko = SDK_DIR / "build" / "a7r3_fl4.ko"
        ensure_fl4_kmod_loaded(backend, sh, lut_ko, lut_bundle, lut_pack_dir)
    check_tmpbt_space(sh, len(so_bytes) + 4096)

    pid = get_verified_im_pid(sh, force=force)
    maps = sh(f"cat /proc/{pid}/maps")

    missing_libs = [lib for lib in REQUIRED_IM_LIBS if parse_map_rx_base(maps, lib) is None]
    if missing_libs and not force:
        raise RuntimeError(
            f"目标进程 im.elf (PID={pid}) 缺少预期固件映射库: {missing_libs}，请确认是否为 A7R3 v3.10"
        )

    libc_base = parse_map_rx_base(maps, "/libc-2.11.2.so")
    libdl_base = parse_map_rx_base(maps, "/libdl-2.11.2.so")
    if not libc_base or not libdl_base:
        raise RuntimeError("Missing libc-2.11.2.so or libdl-2.11.2.so in /proc/pid/maps")

    reader = "/tmp_bt/sdk_show_hex"
    writer = "/tmp_bt/sdk_mem_writer"
    upload_tmpbt(
        backend,
        sh,
        reader,
        build_show_hex_elf(source_path=f"/proc/{pid}/mem", max_bytes=256),
        executable=True,
    )
    upload_tmpbt(backend, sh, writer, build_mem_writer_elf(pid=pid), executable=True)
    svc_addr = libc_base + LIBC_SVC_OFF

    sh("rm -f /tmp_bt/addon_quit /tmp_bt/addon_off; : > /tmp_bt/addon_arm")
    if open_now:
        sh(": > /tmp_bt/addon_open")
    else:
        sh("rm -f /tmp_bt/addon_open")

    target_so = None
    for idx in range(1, 32):
        cand = "/tmp_bt/addon_ram.so" if idx == 1 else f"/tmp_bt/addon_ram_{idx}.so"
        if cand not in maps:
            target_so = cand
            break
    if target_so is None:
        raise RuntimeError(
            "本轮开机热加载槽位已耗尽 (addon_ram.so ~ addon_ram_31.so 均已在内存中映射)，"
            "为防止覆盖正在运行的代码页导致崩溃，请先重启相机再部署。"
        )

    _ensure_dual_hud_runtime_bin(backend, sh)
    upload_tmpbt(backend, sh, target_so, so_bytes, executable=True)
    mmap_elf = build_remote_svc_elf(pid, svc_addr, 192, (0, 0x10000, 7, 0x22, 0xFFFFFFFF, 0))
    upload_tmpbt(backend, sh, "/tmp_bt/sdk_mmap", mmap_elf, executable=True)
    alloc_base = parse_syscall_result(sh("/tmp_bt/sdk_mmap; echo SVC_RC_$?"))
    if alloc_base == 0 or (alloc_base & 0xFFF) != 0 or alloc_base >= 0xBF000000:
        raise RuntimeError(f"远程 mmap2 返回异常地址: {alloc_base:#010x}")

    try:
        stub_blob, _, res_addr, trap_addr = build_dlopen_stub_bytes(
            alloc_base, libdl_base + LIBDL_DLOPEN_OFF, libdl_base + LIBDL_DLERROR_OFF, target_so
        )
        upload_tmpbt(backend, sh, "/tmp_bt/sdk_stub.bin", stub_blob)
        if "WR_0" not in sh(f"{writer} 0x{alloc_base:x} /tmp_bt/sdk_stub.bin; echo WR_$?"):
            raise RuntimeError("mem_writer failed")
        cflush_elf = build_remote_svc_elf(pid, svc_addr, 0xF0002, (alloc_base, alloc_base + 0x1000, 0))
        upload_tmpbt(backend, sh, "/tmp_bt/sdk_cflush", cflush_elf, executable=True)
        parse_syscall_result(sh("/tmp_bt/sdk_cflush; echo SVC_RC_$?"))

        dl_elf = build_remote_dlopen_elf(pid, alloc_base, alloc_base + 0xF800, trap_addr)
        upload_tmpbt(backend, sh, "/tmp_bt/sdk_dlopen", dl_elf, executable=True)
        dl_out = sh("/tmp_bt/sdk_dlopen; echo DL_RC_$?", timeout=20)
        if "DL_RC_0" not in dl_out:
            raise RuntimeError(f"remote_dlopen failed: {dl_out!r}")
        handle, _ = struct.unpack("<II", read_mem_bytes(sh, reader, res_addr, 8))
        print(f"[+] dlopen({target_so}) -> handle={handle:#08x}")
        if handle == 0:
            raise RuntimeError("dlopen returned NULL")
    finally:
        try:
            munmap_elf = build_remote_svc_elf(pid, svc_addr, 91, (alloc_base, 0x10000))
            upload_tmpbt(backend, sh, "/tmp_bt/sdk_munmap", munmap_elf, executable=True)
            parse_syscall_result(sh("/tmp_bt/sdk_munmap; echo SVC_RC_$?"))
        except Exception as cleanup_exc:
            print(f"[!] 清理远程临时页 munmap 时警告 (可忽略): {cleanup_exc}", file=sys.stderr)

    time.sleep(0.8)
    print(sh("/bin/busybox tail -n 30 /tmp_bt/addon.log 2>/dev/null || echo '(no log)'"))
    return 0


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("action", nargs="?", default="deploy", choices=("deploy", "open", "status", "quit", "probe-lut", "lut-stat"))
    ap.add_argument("--so", type=Path, default=SDK_DIR / "build" / "demo_native_tab7_ram.so")
    ap.add_argument("--open", action="store_true", help="Open add-on card immediately after deploy")
    ap.add_argument("--force", action="store_true", help="Bypass PID/model/module safety checks")
    ap.add_argument("--with-lut", action="store_true", help="insmod a7r3_fl4.ko in /tmp_bt before deploying .so")
    ap.add_argument("--lut-ko", type=Path, default=SDK_DIR / "build" / "a7r3_fl4.ko")
    ap.add_argument("--lut-bundle", type=Path, default=None, help="Optional single ZVLOOK01 .bin bundle to upload as /tmp_bt/a7r3_looks.bin")
    ap.add_argument("--lut-pack-dir", type=Path, default=None, help="Directory of per-brand ZVLOOK01 .bin packs, uploaded under their own names (default: prebuilt/lut)")
    ap.add_argument("--probe-ko", type=Path, default=SDK_DIR / "build" / "a7r3_lut_probe.ko")
    args = ap.parse_args()

    require_usb_runtime()
    if args.action == "deploy":
        default_build_so = SDK_DIR / "build" / "demo_native_tab7_ram.so"
        prebuilt_so = SDK_DIR / "prebuilt" / "demo_native_tab7_ram.so"
        if not args.so.is_file() and args.so == default_build_so and prebuilt_so.is_file():
            args.so = prebuilt_so
        validate_arm32_shared_elf(args.so)
        if args.with_lut:
            default_lut_ko = SDK_DIR / "build" / "a7r3_fl4.ko"
            prebuilt_lut_ko = SDK_DIR / "prebuilt" / "a7r3_fl4.ko"
            if not args.lut_ko.is_file() and args.lut_ko == default_lut_ko and prebuilt_lut_ko.is_file():
                args.lut_ko = prebuilt_lut_ko
            validate_arm32_kmod_elf(args.lut_ko)
            prebuilt_pack_dir = SDK_DIR / "prebuilt" / "lut"
            if args.lut_pack_dir is None and prebuilt_pack_dir.is_dir():
                args.lut_pack_dir = prebuilt_pack_dir
            prebuilt_bundle = SDK_DIR / "prebuilt" / "lut" / "default-18-film.bin"
            if args.lut_pack_dir is None and args.lut_bundle is None and prebuilt_bundle.is_file():
                args.lut_bundle = prebuilt_bundle
    elif args.action == "probe-lut":
        default_probe_ko = SDK_DIR / "build" / "a7r3_lut_probe.ko"
        prebuilt_probe_ko = SDK_DIR / "prebuilt" / "a7r3_lut_probe.ko"
        if not args.probe_ko.is_file() and args.probe_ko == default_probe_ko and prebuilt_probe_ko.is_file():
            args.probe_ko = prebuilt_probe_ko
        validate_arm32_kmod_elf(args.probe_ko)

    with open_usb_drivers() as driver:
        dev = ensure_service_terminal(driver, force=args.force)
        backend = SenserPlatformBackend(SonySenserCamera(dev))
        sh = lambda cmd, timeout=15: shell_command(dev, cmd, timeout=timeout)

        if args.action == "deploy":
            return cmd_deploy(
                backend,
                sh,
                args.so,
                args.open,
                force=args.force,
                with_lut=args.with_lut,
                lut_ko=args.lut_ko,
                lut_bundle=args.lut_bundle,
                lut_pack_dir=args.lut_pack_dir,
            )
        if args.action == "probe-lut":
            return cmd_probe_lut(backend, sh, args.probe_ko)
        if args.action == "lut-stat":
            return cmd_lut_stat(backend, sh)
        if args.action == "open":
            sh(": > /tmp_bt/addon_open")
            time.sleep(0.3)
            print(sh("/bin/busybox tail -n 20 /tmp_bt/addon.log 2>/dev/null || true"))
            return 0
        if args.action == "status":
            print(sh("/bin/busybox pidof im.elf"))
            print(sh("/bin/busybox tail -n 30 /tmp_bt/addon.log 2>/dev/null || echo '(no log)'"))
            return 0
        if args.action == "quit":
            sh(": > /tmp_bt/addon_quit")
            time.sleep(0.5)
            print(sh("/bin/busybox tail -n 20 /tmp_bt/addon.log 2>/dev/null || true"))
            return 0
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
