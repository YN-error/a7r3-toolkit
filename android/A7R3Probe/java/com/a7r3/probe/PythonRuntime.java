package com.a7r3a.injector;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

/**
 * 内置 Python 运行时：首启解压 assets/py-runtime.tar.gz，之后用它跑注入脚本。
 *
 * 目录布局刻意与仓库保持一致，脚本里的 Path(__file__).parents[2] 才能正确
 * 定位 tools/ 与 vendor/：
 *
 *   files/python/files/usr/             <- PYTHONHOME，含 bin/ 与 lib/
 *   files/python/files/usr/home/a7r3/   <- 脚本根，等价于仓库根
 *       mobile/termux/{m1_switch,m2_deploy,keystone,quit}.py
 *       tools/{deploy_ram.py,ram_loader/,vendor/pmca/}
 */
final class PythonRuntime {

    interface Sink {
        void line(String text);
    }

    private static final String ASSET_TGZ = "py-runtime.tar.gz";
    private static final String ASSET_HOME = "home";
    private static final String ASSET_EXTRA = "extra";
    private static final String READY_MARK = ".ready-v2";

    private PythonRuntime() {
    }

    static File root(Context ctx) {
        return new File(ctx.getFilesDir(), "python");
    }

    static File prefix(Context ctx) {
        return new File(root(ctx), "files/usr");
    }

    static File scriptDir(Context ctx) {
        return new File(prefix(ctx), "home/a7r3/mobile/termux");
    }

    static File pythonBin(Context ctx) {
        return new File(prefix(ctx), "bin/python3.14");
    }

    /** 解压运行时与脚本；大包只解一次，脚本树与原生库每次覆盖。 */
    static File ensure(Context ctx, Sink sink) throws IOException {
        File root = root(ctx);
        File marker = new File(root, READY_MARK);
        boolean needUnpack = !(marker.isFile() && pythonBin(ctx).isFile());
        if (needUnpack) {
            root.mkdirs();
            if (sink != null) {
                sink.line("[*] 首次启动：解压 Python 运行时（约 32 MB）");
            }
            long t0 = System.currentTimeMillis();
            untarGz(ctx.getAssets().open(ASSET_TGZ), root, sink);
            try {
                new FileOutputStream(marker).close();
            } catch (IOException ignored) {
            }
            if (sink != null) {
                sink.line(String.format("[+] 运行时解压完成（%d ms）", System.currentTimeMillis() - t0));
            }
        }
        // 脚本与两个 .so 体积小（<2 MB），每次启动覆盖，升级 APK 后无需清数据。
        AssetManager am = ctx.getAssets();
        // 旧版单包 LUT 不在固定扫描表里，残留会占空间，升级时顺手清掉。
        File staleLut = new File(prefix(ctx), "home/a7r3/prebuilt/lut/default-18-film.bin");
        if (staleLut.isFile()) {
            staleLut.delete();
        }
        copyTree(am, ASSET_HOME, new File(prefix(ctx), "home/a7r3"));
        copyTree(am, ASSET_EXTRA, prefix(ctx));
        chmodRecursive(new File(prefix(ctx), "bin"), 0755);
        chmodRecursive(new File(prefix(ctx), "lib"), 0755);
        File bin = pythonBin(ctx);
        if (!bin.isFile()) {
            throw new IOException("运行时解压后缺少 " + bin);
        }
        try {
            Os.chmod(bin.getAbsolutePath(), 0755);
        } catch (Throwable t) {
            bin.setExecutable(true, false);
        }
        return prefix(ctx);
    }

    /** 运行一个脚本，返回退出码；输出逐行喂给 sink。usbFd 为 null 表示不需要 USB。 */
    static int run(Context ctx, String script, FileDescriptor usbFd, boolean withLut,
                   long timeoutSec, Sink sink) throws IOException, InterruptedException {
        return run(ctx, script, usbFd, withLut, timeoutSec, sink, null);
    }

    static int run(Context ctx, String script, FileDescriptor usbFd, boolean withLut,
                   long timeoutSec, Sink sink, List<String> extra)
            throws IOException, InterruptedException {
        File prefix = prefix(ctx);
        File scriptFile = new File(scriptDir(ctx), script);
        if (!scriptFile.isFile()) {
            throw new IOException("脚本不存在：" + scriptFile);
        }
        List<String> cmd = new ArrayList<>();
        cmd.add(pythonBin(ctx).getAbsolutePath());
        cmd.add("-u");
        cmd.add(scriptFile.getAbsolutePath());
        if (withLut) {
            cmd.add("--with-lut");
        }
        if (extra != null) {
            cmd.addAll(extra);
        }
        if (usbFd != null) {
            // 描述符被 dup 到子进程的 stdin，脚本按 fd 0 认领。
            cmd.add("0");
        }
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(scriptDir(ctx));
        pb.redirectErrorStream(true);
        pb.environment().put("PYTHONHOME", prefix.getAbsolutePath());
        pb.environment().put("LD_LIBRARY_PATH", new File(prefix, "lib").getAbsolutePath());
        pb.environment().put("PYTHONUNBUFFERED", "1");
        pb.environment().put("PYTHONDONTWRITEBYTECODE", "1");
        pb.environment().put("TMPDIR", ctx.getCacheDir().getAbsolutePath());
        // Android 的 posix_spawn 带 CLOEXEC_DEFAULT，fd 3 以上一律不继承；
        // /proc/<ppid>/fd 又被 hidepid 挡住。唯一稳定的通道是 0/1/2：
        // 把 USB 描述符临时 dup 到 stdin，子进程按 INHERIT 拿走，再恢复。
        Process p;
        FileDescriptor saved = null;
        if (usbFd != null) {
            pb.environment().put("A7R3_USB_FD", "0");
            pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
            try {
                saved = Os.dup(FileDescriptor.in);
                Os.dup2(usbFd, 0);
            } catch (Throwable ignored) {
                saved = null;
            }
        }
        try {
            p = pb.start();
        } finally {
            if (saved != null) {
                try {
                    Os.dup2(saved, 0);
                    Os.close(saved);
                } catch (Throwable ignored) {
                }
            }
        }
        Thread pump = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (sink != null) {
                        sink.line(line);
                    }
                }
            } catch (IOException ignored) {
            }
        }, "py-out");
        pump.setDaemon(true);
        pump.start();
        boolean done = p.waitFor(timeoutSec, TimeUnit.SECONDS);
        if (!done) {
            p.destroyForcibly();
            pump.join(2000);
            return -9;
        }
        pump.join(2000);
        return p.exitValue();
    }

    // ---------------------------------------------------------------- tar

    private static void untarGz(InputStream raw, File dest, Sink sink) throws IOException {
        try (GZIPInputStream gz = new GZIPInputStream(new BufferedInputStream(raw, 1 << 16))) {
            byte[] hdr = new byte[512];
            byte[] buf = new byte[1 << 16];
            int files = 0;
            while (true) {
                if (!readFully(gz, hdr, 512)) {
                    break;
                }
                if (allZero(hdr)) {
                    break;
                }
                String name = cstr(hdr, 0, 100);
                if (name.isEmpty()) {
                    break;
                }
                long size = octal(hdr, 124, 12);
                char type = (char) (hdr[156] & 0xFF);
                String link = cstr(hdr, 157, 100);
                File out = new File(dest, name);
                if (type == '5' || name.endsWith("/")) {
                    out.mkdirs();
                } else if (type == '2') {
                    out.getParentFile().mkdirs();
                    try {
                        if (out.exists()) {
                            out.delete();
                        }
                        Os.symlink(link, out.getAbsolutePath());
                    } catch (Throwable ignored) {
                        // 符号链接失败就退化成复制目标；Windows 侧打包时也可能没有链接。
                    }
                } else if (type == '0' || type == 0 || type == '7') {
                    out.getParentFile().mkdirs();
                    long left = size;
                    try (OutputStream os = new FileOutputStream(out)) {
                        while (left > 0) {
                            int chunk = (int) Math.min(buf.length, left);
                            int n = gz.read(buf, 0, chunk);
                            if (n < 0) {
                                break;
                            }
                            os.write(buf, 0, n);
                            left -= n;
                        }
                    }
                    long pad = (512 - (size % 512)) % 512;
                    skipFully(gz, pad);
                    files++;
                    if (sink != null && files % 200 == 0) {
                        sink.line("    已解压 " + files + " 个文件");
                    }
                } else {
                    skipFully(gz, size + ((512 - (size % 512)) % 512));
                }
            }
        }
    }

    private static void copyTree(AssetManager am, String assetPath, File dest) throws IOException {
        String[] children = am.list(assetPath);
        if (children == null || children.length == 0) {
            dest.getParentFile().mkdirs();
            try (InputStream in = am.open(assetPath);
                 OutputStream out = new FileOutputStream(dest)) {
                copy(in, out);
            }
            return;
        }
        dest.mkdirs();
        for (String child : children) {
            copyTree(am, assetPath + "/" + child, new File(dest, child));
        }
    }

    private static void chmodRecursive(File f, int mode) {
        if (f == null || !f.exists()) {
            return;
        }
        try {
            Os.chmod(f.getAbsolutePath(), mode);
        } catch (Throwable ignored) {
        }
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                chmodRecursive(k, mode);
            }
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
    }

    private static boolean readFully(InputStream in, byte[] buf, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) {
                return false;
            }
            off += n;
        }
        return true;
    }

    private static void skipFully(InputStream in, long len) throws IOException {
        long left = len;
        byte[] tmp = new byte[8192];
        while (left > 0) {
            int n = in.read(tmp, 0, (int) Math.min(tmp.length, left));
            if (n < 0) {
                return;
            }
            left -= n;
        }
    }

    private static boolean allZero(byte[] b) {
        for (byte v : b) {
            if (v != 0) {
                return false;
            }
        }
        return true;
    }

    private static String cstr(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && b[end] != 0) {
            end++;
        }
        return new String(b, off, end - off, StandardCharsets.UTF_8);
    }

    private static long octal(byte[] b, int off, int len) {
        String s = cstr(b, off, len).trim();
        if (s.isEmpty()) {
            return 0;
        }
        try {
            return Long.parseLong(s, 8);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static int mode(int owner, int group, int other) {
        return owner * 64 + group * 8 + other;
    }
}
