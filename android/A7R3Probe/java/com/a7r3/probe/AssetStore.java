package com.a7r3a.injector;

import android.content.Context;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Enumeration;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * SO / KO 来源管理：内置（APK assets）/ GitHub 同步 / 本地选择。
 *
 * 覆盖文件放在 files/overrides/r3a/，结构与可执行目录里的 prebuilt/r3a 一致：
 *
 *   addon_lut.so            菜单模块
 *   a7r3_fl4_r3a.ko         LUT 内核模块
 *   a7r3_fl4_r3a_probe.ko   内核站点探针（只在 GitHub 同步时带下来）
 *   lut/*.bin               6 个 LUT 包
 *   SOURCE.txt              来源标记：第一行 github <tag> / local
 *
 * PythonRuntime.ensure() 每次运行都会用 assets 覆盖脚本树，所以这里必须在
 * 覆盖之后再把用户选择的文件复制回去（applyOverrides）。
 */
final class AssetStore {

    interface Sink {
        void line(String text);
    }

    static final String REPO_SLUG = "1219864497a-tech/A7R3A-expanded-menu";
    private static final String RAW_BASE =
            "https://raw.githubusercontent.com/" + REPO_SLUG + "/main/";
    private static final String API_LATEST =
            "https://api.github.com/repos/" + REPO_SLUG + "/releases/latest";

    private AssetStore() {
    }

    static File dir(Context ctx) {
        return new File(ctx.getFilesDir(), "overrides/r3a");
    }

    static File so(Context ctx) {
        return new File(dir(ctx), "addon_lut.so");
    }

    static File ko(Context ctx) {
        return new File(dir(ctx), "a7r3_fl4_r3a.ko");
    }

    static boolean hasOverride(Context ctx) {
        return so(ctx).isFile() || ko(ctx).isFile();
    }

    static void clear(Context ctx) {
        deleteTree(dir(ctx));
    }

    /** 把覆盖文件复制到运行时脚本树的 prebuilt/r3a（ensure() 覆盖 assets 之后调用）。 */
    static void applyOverrides(Context ctx) throws IOException {
        File src = dir(ctx);
        if (!src.isDirectory()) {
            return;
        }
        File dst = new File(PythonRuntime.prefix(ctx), "home/a7r3/prebuilt/r3a");
        if (!dst.isDirectory() && !dst.mkdirs()) {
            throw new IOException("无法创建 " + dst);
        }
        copyTree(src, dst);
    }

    static String describe(Context ctx) {
        if (!hasOverride(ctx)) {
            return "内置（随 APK 打包，当前版本）";
        }
        String tag = markerTag(ctx);
        StringBuilder sb = new StringBuilder("自定义");
        if (!tag.isEmpty()) {
            sb.append("（").append(tag).append("）");
        }
        sb.append(" · SO ").append(sizeLabel(so(ctx)));
        sb.append(" · KO ").append(sizeLabel(ko(ctx)));
        return sb.toString();
    }

    // ---------------------------------------------------------------- GitHub

    /** 从本仓库最新 Release 拉取 SO/KO/探针/6 个 LUT 包；没有资产时回退 raw/main。 */
    static String syncFromGitHub(Context ctx, Sink sink) throws Exception {
        File dir = dir(ctx);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("无法创建 " + dir);
        }
        String tag = "main(raw)";
        int copied = 0;
        String zipUrl = null;
        try {
            JSONObject rel = new JSONObject(httpGet(API_LATEST, 65536));
            tag = rel.optString("tag_name", tag);
            JSONArray assets = rel.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    String name = a.optString("name", "");
                    if (name.endsWith(".zip")) {
                        zipUrl = a.optString("browser_download_url", null);
                        break;
                    }
                }
            }
        } catch (Throwable t) {
            if (sink != null) {
                sink.line("[!] 读不到 GitHub Release API（" + t.getMessage() + "），改用 raw/main");
            }
        }

        if (zipUrl != null) {
            File tmp = new File(ctx.getCacheDir(), "a7r3a-release.zip");
            try {
                download(zipUrl, tmp, sink);
                copied = extractRelease(tmp, dir, sink);
            } finally {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } else {
            copied += fetchRaw("dist/addon_lut.so", so(ctx), sink);
            copied += fetchRaw("prebuilt/a7r3_fl4_r3a.ko", ko(ctx), sink);
            copied += fetchRaw("prebuilt/a7r3_fl4_r3a_probe.ko",
                    new File(dir, "a7r3_fl4_r3a_probe.ko"), sink);
            if (sink != null) {
                sink.line("[*] raw 模式只同步 SO/KO/探针，LUT 包沿用 APK 内置");
            }
        }

        if (!so(ctx).isFile() || !isElf(so(ctx))) {
            throw new IOException("同步结果里没有有效的 addon_lut.so");
        }
        if (ko(ctx).isFile() && !isKmod(ko(ctx))) {
            throw new IOException("同步到的 a7r3_fl4_r3a.ko 不是内核模块");
        }
        writeMarker(ctx, "github " + tag);
        if (sink != null) {
            sink.line("[+] GitHub 同步完成: " + tag + "（" + copied + " 个文件）");
            sink.line("    SO " + sizeLabel(so(ctx)) + " sha256 " + shortSha(so(ctx)));
            if (ko(ctx).isFile()) {
                sink.line("    KO " + sizeLabel(ko(ctx)) + " sha256 " + shortSha(ko(ctx)));
            }
        }
        return tag;
    }

    private static int extractRelease(File zip, File dir, Sink sink) throws IOException {
        int n = 0;
        ZipFile zf = new ZipFile(zip);
        try {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                if (e.isDirectory()) {
                    continue;
                }
                String name = e.getName();
                String rel = null;
                if (name.endsWith("/dist/addon_lut.so")) {
                    rel = "addon_lut.so";
                } else if (name.endsWith("/prebuilt/a7r3_fl4_r3a.ko")) {
                    rel = "a7r3_fl4_r3a.ko";
                } else if (name.endsWith("/prebuilt/a7r3_fl4_r3a_probe.ko")) {
                    rel = "a7r3_fl4_r3a_probe.ko";
                } else if (name.contains("/lut/")) {
                    String base = name.substring(name.lastIndexOf("/lut/") + 5);
                    if (base.endsWith(".bin") || base.endsWith(".md")) {
                        rel = "lut/" + base;
                    }
                }
                if (rel == null) {
                    continue;
                }
                File out = new File(dir, rel);
                File parent = out.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new IOException("无法创建 " + parent);
                }
                copy(zf.getInputStream(e), new FileOutputStream(out));
                n++;
            }
        } finally {
            zf.close();
        }
        if (sink != null) {
            sink.line("[*] 解压 Release: " + n + " 个文件");
        }
        return n;
    }

    private static int fetchRaw(String rel, File out, Sink sink) throws IOException {
        if (sink != null) {
            sink.line("[*] 下载 " + rel);
        }
        File parent = out.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("无法创建 " + parent);
        }
        byte[] data = httpGetBytes(RAW_BASE + rel, 4 << 20);
        FileOutputStream fos = new FileOutputStream(out);
        try {
            fos.write(data);
        } finally {
            fos.close();
        }
        return 1;
    }

    private static String httpGet(String url, int maxBytes) throws IOException {
        return new String(httpGetBytes(url, maxBytes), StandardCharsets.UTF_8);
    }

    private static byte[] httpGetBytes(String url, int maxBytes) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "A7R3Probe");
        c.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code + " " + url);
            }
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            int total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                total += n;
                if (total > maxBytes) {
                    throw new IOException("响应过大: " + url);
                }
            }
            return bos.toByteArray();
        } finally {
            c.disconnect();
        }
    }

    private static void download(String url, File out, Sink sink) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(120000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "A7R3Probe");
        InputStream in = null;
        FileOutputStream fos = null;
        try {
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code + " " + url);
            }
            long len = c.getContentLength();
            in = c.getInputStream();
            fos = new FileOutputStream(out);
            byte[] buf = new byte[1 << 16];
            long total = 0;
            long lastLog = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
                total += n;
                if (sink != null && total - lastLog >= (1 << 20)) {
                    lastLog = total;
                    sink.line("[*] 下载中 " + (total >> 20) + " MB"
                            + (len > 0 ? " / " + (len >> 20) + " MB" : ""));
                }
            }
        } finally {
            if (in != null) {
                in.close();
            }
            if (fos != null) {
                fos.close();
            }
            c.disconnect();
        }
    }

    // ---------------------------------------------------------------- 本地

    /** 从系统文件选择器导入一个 SO 或 KO；校验通过后写入覆盖目录。 */
    static void importUri(Context ctx, Uri uri, boolean isSo, Sink sink) throws IOException {
        File dir = dir(ctx);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("无法创建 " + dir);
        }
        File tmp = new File(ctx.getCacheDir(), isSo ? "local_addon.so" : "local_fl4.ko");
        InputStream in = ctx.getContentResolver().openInputStream(uri);
        if (in == null) {
            throw new IOException("读不到所选文件");
        }
        FileOutputStream fos = new FileOutputStream(tmp);
        try {
            long total = 0;
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > (isSo ? 6 << 20 : 1 << 20)) {
                    throw new IOException("文件过大");
                }
                fos.write(buf, 0, n);
            }
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
            fos.close();
        }

        if (isSo) {
            if (!isElf(tmp) || tmp.length() < 4096) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                throw new IOException("不是有效的 ARM ELF 菜单模块");
            }
            moveTo(tmp, so(ctx));
        } else {
            if (!isKmod(tmp)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                throw new IOException("不是 A7R3A 的内核模块（缺 vermagic 3.0.27）");
            }
            moveTo(tmp, ko(ctx));
        }
        writeMarker(ctx, "local");
        if (sink != null) {
            File target = isSo ? so(ctx) : ko(ctx);
            sink.line("[+] 已导入 " + target.getName() + "：" + sizeLabel(target)
                    + " sha256 " + shortSha(target));
        }
    }

    // ---------------------------------------------------------------- 工具

    static boolean isElf(File f) {
        byte[] head = new byte[4];
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            if (in.read(head) != 4) {
                return false;
            }
            return head[0] == 0x7f && head[1] == 'E' && head[2] == 'L' && head[3] == 'F';
        } catch (IOException e) {
            return false;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    static boolean isKmod(File f) {
        if (!isElf(f) || f.length() > (1 << 20)) {
            return false;
        }
        byte[] data = new byte[(int) f.length()];
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) {
                    break;
                }
                off += n;
            }
        } catch (IOException e) {
            return false;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
        String text = new String(data, StandardCharsets.ISO_8859_1);
        return text.contains("vermagic=") && text.contains("3.0.27");
    }

    static String shortSha(File f) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            FileInputStream in = new FileInputStream(f);
            try {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) {
                    md.update(buf, 0, n);
                }
            } finally {
                in.close();
            }
            StringBuilder sb = new StringBuilder();
            byte[] d = md.digest();
            for (int i = 0; i < 6; i++) {
                sb.append(String.format(Locale.US, "%02x", d[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return "?";
        }
    }

    static String markerTag(Context ctx) {
        File m = new File(dir(ctx), "SOURCE.txt");
        if (!m.isFile()) {
            return "";
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(m);
            byte[] buf = new byte[128];
            int n = in.read(buf);
            if (n <= 0) {
                return "";
            }
            String first = new String(buf, 0, n, StandardCharsets.UTF_8);
            int nl = first.indexOf('\n');
            if (nl >= 0) {
                first = first.substring(0, nl);
            }
            return first.trim();
        } catch (IOException e) {
            return "";
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static void writeMarker(Context ctx, String firstLine) {
        File dir = dir(ctx);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        String when = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date());
        String text = firstLine + "\n" + when + "\n";
        try {
            FileOutputStream fos = new FileOutputStream(new File(dir, "SOURCE.txt"));
            try {
                fos.write(text.getBytes(StandardCharsets.UTF_8));
            } finally {
                fos.close();
            }
        } catch (IOException ignored) {
        }
    }

    private static void moveTo(File src, File dst) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("无法创建 " + parent);
        }
        //noinspection ResultOfMethodCallIgnored
        dst.delete();
        if (!src.renameTo(dst)) {
            copy(new FileInputStream(src), new FileOutputStream(dst));
            //noinspection ResultOfMethodCallIgnored
            src.delete();
        }
    }

    private static void copyTree(File src, File dst) throws IOException {
        File[] kids = src.listFiles();
        if (kids == null) {
            return;
        }
        for (File k : kids) {
            if (k.getName().equals("SOURCE.txt")) {
                continue;
            }
            File out = new File(dst, k.getName());
            if (k.isDirectory()) {
                if (!out.isDirectory() && !out.mkdirs()) {
                    throw new IOException("无法创建 " + out);
                }
                copyTree(k, out);
            } else {
                copy(new FileInputStream(k), new FileOutputStream(out));
            }
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        try {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
            try {
                out.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteTree(k);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static String sizeLabel(File f) {
        if (f == null || !f.isFile()) {
            return "缺";
        }
        long n = f.length();
        if (n >= (1 << 20)) {
            return String.format(Locale.US, "%.1f MB", n / 1048576.0);
        }
        return String.format(Locale.US, "%.0f KB", n / 1024.0);
    }
}
