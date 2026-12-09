package com.a7r3a.injector;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;

import java.util.HashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * USB 桥：把 UsbManager 打开的 fd 交给 Python 子进程。
 *
 * 取代 Termux 的 termux-usb：那个方案要先跑 Termux:API 的 RunCommandService，
 * 再由 termux-usb 调 libusb 打开设备。这里直接在应用进程里 openDevice()，
 * 拿到 fd 后清掉 FD_CLOEXEC，让 python 继承。
 */
final class UsbBridge {

    static final int VENDOR_SONY = 0x054C;
    static final int PID_SENSER = 0x0336;   // Service Mode（A7R3 / A7R3A 相同）
    static final int PID_MSC = 0x0BFF;      // Mass Storage (A7R3)
    static final int PID_MSC_A7R3A = 0x0D99; // Mass Storage (A7R3A)

    private static final String ACTION_USB_PERM =
            "com.a7r3a.injector.USB_PERMISSION";

    /** 运行日志回调，由 MainActivity 注入；诊断期用。 */
    static java.util.function.Consumer<String> LOGGER;

    private static void log(String text) {
        java.util.function.Consumer<String> sink = LOGGER;
        if (sink != null) {
            sink.accept(text);
        }
    }

    private final UsbManager mManager;
    private final Context mContext;

    private UsbDeviceConnection mHeld;
    private ParcelFileDescriptor mDup;
    private CountDownLatch mPermLatch;
    private volatile boolean mPermGranted;

    UsbBridge(Context context) {
        mContext = context.getApplicationContext();
        mManager = (UsbManager) mContext.getSystemService(Context.USB_SERVICE);
    }

    boolean available() {
        return mManager != null;
    }

    /** 该 Sony 设备是不是大容量存储（PID 不固定，再按接口类兜底）。 */
    static boolean isMsc(UsbDevice device) {
        if (device == null || device.getVendorId() != VENDOR_SONY) {
            return false;
        }
        int pid = device.getProductId();
        if (pid == PID_MSC || pid == PID_MSC_A7R3A) {
            return true;
        }
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            if (device.getInterface(i).getInterfaceClass()
                    == UsbConstants.USB_CLASS_MASS_STORAGE) {
                return true;
            }
        }
        return false;
    }

    /** 找 Sony 相机：优先 Service Mode，其次 Mass Storage。 */
    UsbDevice findCamera() {
        UsbDevice msc = null;
        for (UsbDevice dev : mManager.getDeviceList().values()) {
            if (dev.getVendorId() != VENDOR_SONY) {
                continue;
            }
            if (dev.getProductId() == PID_SENSER) {
                return dev;
            }
            if (isMsc(dev) && msc == null) {
                msc = dev;
            }
        }
        return msc;
    }

    /** 等 Service Mode 设备出现（m1 切换后相机会重新枚举）。 */
    UsbDevice waitForService(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        String lastSeen = "";
        int polls = 0;
        while (System.currentTimeMillis() < deadline) {
            polls++;
            String now = describe();
            if (!now.equals(lastSeen)) {
                lastSeen = now;
                log("[usb] 等待服务模式 #" + polls + " 可见: "
                        + (now.isEmpty() ? "（无 Sony 设备）" : now));
            }
            for (UsbDevice dev : mManager.getDeviceList().values()) {
                if (dev.getVendorId() != VENDOR_SONY) {
                    continue;
                }
                // Service Mode after the switch is 0x0336; older bodies use 0x02A9.
                if (dev.getProductId() == PID_SENSER
                        || dev.getProductId() == 0x02A9) {
                    log(String.format("[usb] 选中服务模式 %04x:%04x",
                            dev.getVendorId(), dev.getProductId()));
                    return dev;
                }
                if (dev.getProductId() == PID_MSC || dev.getProductId() == PID_MSC_A7R3A) {
                    continue;        // 还是大容量存储，没切过去
                }
            }
            try {
                Thread.sleep(400);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        log("[usb] 等待服务模式超时，最后可见: "
                + (describe().isEmpty() ? "（无 Sony 设备）" : describe()));
        return null;
    }

    /** 已授权的设备直接打开；未授权则弹系统授权框并等待。 */
    int open(UsbDevice device, long timeoutMs) {
        if (device == null) {
            return -1;
        }
        log(String.format("[usb] 打开 %04x:%04x 已授权=%s",
                device.getVendorId(), device.getProductId(), mManager.hasPermission(device)));
        for (int attempt = 1; attempt <= 3 && !mManager.hasPermission(device); attempt++) {
            log("[usb] 第 " + attempt + "/3 次请求授权：请在系统对话框点「允许」");
            if (requestPermission(device, timeoutMs)) {
                log("[usb] 授权已获得");
                break;
            }
            log("[usb] 第 " + attempt + " 次授权未返回"
                    + (attempt < 3 ? "，1.5 秒后重试" : ""));
            try {
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (!mManager.hasPermission(device)) {
            log("[usb] 授权失败：设备仍无权限");
            return -1;
        }
        close();
        UsbDeviceConnection conn = null;
        for (int i = 0; i < 5 && conn == null; i++) {
            conn = mManager.openDevice(device);
            if (conn == null) {
                log("[usb] openDevice 返回 null，重试 " + (i + 1));
                try {
                    Thread.sleep(300);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        if (conn == null) {
            log("[usb] openDevice 一直返回 null（设备可能已重新枚举）");
            return -1;
        }
        mHeld = conn;
        int fd = conn.getFileDescriptor();
        if (fd < 0) {
            close();
            return -1;
        }
        try {
            mDup = ParcelFileDescriptor.adoptFd(fd);
            Os.fcntlInt(mDup.getFileDescriptor(), OsConstants.F_SETFD, 0);
            return fd;
        } catch (Throwable t) {
            return fd;
        }
    }

    /** 给 PythonRuntime 用的描述符；未打开时为 null。 */
    java.io.FileDescriptor descriptor() {
        return mDup != null ? mDup.getFileDescriptor() : null;
    }

    void close() {
        if (mHeld != null) {
            try {
                mHeld.close();
            } catch (Throwable ignored) {
            }
            mHeld = null;
        }
        // adoptFd 接管的描述符已随 connection 关闭，这里只解除 Java 侧持有，
        // 避免 ParcelFileDescriptor 终结器再 close 一次。
        if (mDup != null) {
            try {
                mDup.detachFd();
            } catch (Throwable ignored) {
            }
            mDup = null;
        }
    }

    private boolean requestPermission(UsbDevice device, long timeoutMs) {
        if (Build.VERSION.SDK_INT < 23) {
            return false;
        }
        mPermLatch = new CountDownLatch(1);
        mPermGranted = false;
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (ACTION_USB_PERM.equals(intent.getAction())) {
                    mPermGranted = intent.getBooleanExtra(
                            UsbManager.EXTRA_PERMISSION_GRANTED, false);
                    log("[usb] 授权回调 granted=" + mPermGranted);
                    mPermLatch.countDown();
                }
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_USB_PERM);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                mContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                mContext.registerReceiver(receiver, filter);
            }
        } catch (Throwable t) {
            log("[usb] 注册授权回调失败: " + t);
            return false;
        }
        try {
            PendingIntent pi = PendingIntent.getBroadcast(
                    mContext, 0, new Intent(ACTION_USB_PERM),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            mManager.requestPermission(device, pi);
            boolean ok = mPermLatch.await(timeoutMs, TimeUnit.MILLISECONDS) && mPermGranted;
            if (!ok) {
                log("[usb] 授权等待结束 granted=" + mPermGranted);
            }
            return ok;
        } catch (Throwable t) {
            log("[usb] requestPermission 异常: " + t);
            return false;
        } finally {
            try {
                mContext.unregisterReceiver(receiver);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 打印当前可见的 Sony 设备，便于日志排查。 */
    String describe() {
        StringBuilder sb = new StringBuilder();
        HashMap<String, UsbDevice> map = mManager.getDeviceList();
        for (UsbDevice dev : map.values()) {
            if (dev.getVendorId() != VENDOR_SONY) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(String.format("%04x:%04x", dev.getVendorId(), dev.getProductId()));
        }
        return sb.toString();
    }

    /** 列出设备接口数量，供 m2 选择端点时交叉验证。 */
    static int interfaceCount(UsbDevice device) {
        return device == null ? 0 : device.getInterfaceCount();
    }

    static String className(int cls) {
        switch (cls) {
            case UsbConstants.USB_CLASS_MASS_STORAGE:
                return "msc";
            case UsbConstants.USB_CLASS_STILL_IMAGE:
                return "still-image";
            case UsbConstants.USB_CLASS_VENDOR_SPEC:
                return "vendor";
            default:
                return "class-" + cls;
        }
    }
}
