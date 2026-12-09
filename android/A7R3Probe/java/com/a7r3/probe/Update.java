package com.a7r3a.injector;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** 版本检查与 APK 下载：读 GitHub 最新 Release，比较版本号，下载资产并拉起安装器。 */
final class Update {

    interface Sink {
        void line(String text);
    }

    static final String REPO_SLUG = "1219864497a-tech/a7r3-toolkit";
    private static final String API_LATEST =
            "https://api.github.com/repos/" + REPO_SLUG + "/releases/latest";

    static final class Info {
        String tag = "";
        String apkUrl;
        long apkSize;
    }

    private Update() {
    }

    static String currentVersion(Context ctx) {
        try {
            return ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "0";
        }
    }

    static Info latest() throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(API_LATEST).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        c.setRequestProperty("User-Agent", "A7R3A-Probe");
        c.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code);
            }
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > (1 << 20)) {
                    throw new IOException("响应过大");
                }
            }
            JSONObject rel = new JSONObject(new String(bos.toByteArray(), "UTF-8"));
            Info info = new Info();
            info.tag = rel.optString("tag_name", "");
            JSONArray assets = rel.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    String name = a.optString("name", "");
                    if (name.endsWith(".apk")) {
                        info.apkUrl = a.optString("browser_download_url", null);
                        info.apkSize = a.optLong("size", 0);
                        break;
                    }
                }
            }
            return info;
        } finally {
            c.disconnect();
        }
    }

    /** 返回 a 与 b 的数值差（按点分段）；a>b 为正。 */
    static int compare(String a, String b) {
        String[] pa = norm(a).split("\\.");
        String[] pb = norm(b).split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? parseInt(pa[i]) : 0;
            int vb = i < pb.length ? parseInt(pb[i]) : 0;
            if (va != vb) {
                return va - vb;
            }
        }
        return 0;
    }

    private static String norm(String v) {
        String s = v == null ? "" : v.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1);
        }
        int cut = s.length();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (!(Character.isDigit(ch) || ch == '.')) {
                cut = i;
                break;
            }
        }
        return cut <= 0 ? "0" : s.substring(0, cut);
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static boolean isNewer(Info info, String current) {
        return info != null && info.apkUrl != null && compare(info.tag, current) > 0;
    }

    static File download(Context ctx, Info info, Sink sink) throws IOException {
        if (info.apkUrl == null) {
            throw new IOException("Release 里没有 APK 资产");
        }
        File dir = ctx.getExternalFilesDir("updates");
        if (dir == null) {
            dir = new File(ctx.getFilesDir(), "updates");
        }
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("无法创建 " + dir);
        }
        String name = "A7R3Probe-" + (info.tag.isEmpty() ? "latest" : info.tag) + ".apk";
        File out = new File(dir, name);
        HttpURLConnection c = (HttpURLConnection) new URL(info.apkUrl).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(180000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "A7R3A-Probe");
        InputStream in = null;
        FileOutputStream fos = null;
        try {
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code);
            }
            long total = c.getContentLength();
            in = c.getInputStream();
            fos = new FileOutputStream(out);
            byte[] buf = new byte[1 << 16];
            long got = 0;
            long next = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
                got += n;
                if (sink != null && got >= next) {
                    next = got + (1 << 20);
                    sink.line("[*] 下载 " + (got >> 20) + " MB"
                            + (total > 0 ? " / " + (total >> 20) + " MB" : ""));
                }
            }
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
            if (fos != null) {
                fos.close();
            }
            c.disconnect();
        }
        if (out.length() < 1024 * 1024) {
            throw new IOException("下载内容不像 APK（" + out.length() + " B）");
        }
        return out;
    }

    static void install(Context ctx, File apk) {
        Uri uri = ApkProvider.uriFor(ctx, apk);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(i);
    }
}
