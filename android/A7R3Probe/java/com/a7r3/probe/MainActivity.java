package com.a7r3a.injector;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.UriPermission;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * v3: adds the Sony senser handshake that moves the camera from
 * mass-storage mode (PID 0x0BFF / A7R3A 0x0D99) into Service Mode (PID 0x0336).
 *
 * The handshake is three challenge/response rounds plus a final status packet.
 * In MSC mode only the first 4 bytes of each challenge are hashed, so no key
 * tables are needed yet - those come into play only when authenticating again
 * on the 0x0336 device.
 *
 * Sony's senser ships a buggy SHA-1: the padding writes (len & 0x1f) * 8 as the
 * bit length instead of len * 8. sha1Faulty() reproduces that exactly.
 */
public class MainActivity extends Activity {

    private static final String TAG = "A7R3PROBE";
    private static final int REQ_PICK_CAMERA = 1001;
    private static final String PREFS = "a7r3_probe";
    /** 本 APK 只支持 ILCE-7RM3A（A7R3 支持已移除）。 */
    private String mModel = "A7R3A";
    private static final String KEY_TREE = "camera_tree";
    private static final String KEY_MODEL = "model";
    private static final String KEY_ASSET_SOURCE = "asset_source";
    private static final int REQ_PICK_SO = 1002;
    private static final int REQ_PICK_KO = 1003;
    private static final int PAGE_MAIN = 0;
    private static final int PAGE_INJECT = 1;
    private static final int PAGE_PHOTO = 2;
    private static final int PAGE_SETTINGS = 3;

    // v1.6 palette：由「暗色模式」（白天 / 黑夜 / 跟随系统）决定
    private int P_BG;
    private int P_CARD;
    private int P_TEXT;
    private int P_MUTED;
    private int P_LINE;
    private int P_ACCENT;
    private int P_SOFT;
    private int P_LOG_BG;
    private int P_LOG_TEXT;
    private boolean mDark;
    private static final String KEY_THEME = "theme_mode";
    private String mThemeMode = "system";

    // Comic palette: ink on paper. Every accent collapses to black; hierarchy is
    // carried by weight, borders and shadows instead of hue.
    private static final int C_BG = 0xFFF6F4EC;
    private static final int C_INK = 0xFF121212;
    private static final int C_RED = 0xFF5C1A82;
    private static final int C_BLUE = 0xFF121212;
    private static final int C_TEXT = 0xFF121212;
    private static final int C_MUTED = 0xFF6B6760;
    private static final int C_GREEN = 0xFF121212;
    private static final int C_LOG = 0xFF2A2A2A;
    private static final int C_CARD = 0xFFFFFFFF;
    private static final int C_SEPARATOR = 0xFF121212;

    private static final int[] TILE_COLORS = {
            0xFF121212, 0xFF2E2E2E, 0xFF121212, 0xFF3A3A3A, 0xFF121212
    };

    private TextView mLog;
    private TextView mStatus;
    private ScrollView mLogScroll;
    private TextView mInjectStatus;
    private String mAssetSource = "builtin";
    private TextView mAssetStatus;
    private TextView[] mAssetPills;
    private TextView mPhotoLog;
    private ScrollView mPhotoLogScroll;
    private TextView mPhotoStatus;
    private View mPhotoDot;
    private TextView mPhotoCount;
    private TextView mExportAll;
    private GridView mPhotoGrid;
    private View mPhotoEmpty;
    private View mMainPage;
    private View mInjectPage;
    private View mPhotoPage;
    private View mSettingsPage;
    private TextView[] mTabItems;
    private TabIcon[] mTabIcons;
    private CheckBox mCleanLut;
    private int mPage = PAGE_MAIN;
    private PhotoAdapter mPhotoAdapter;
    private final List<PhotoEntry> mPhotos = new ArrayList<>();
    private LruCache<String, Bitmap> mThumbCache;
    private ExecutorService mThumbExecutor;
    private float mD;

    private Uri mSavedTree;
    private StorageVolume mUsbVolume;
    private boolean mPromptedForVolume;
    private volatile boolean mInjectRunning;
    private UsbBridge mUsbBridge;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        mModel = "A7R3A";
        mAssetSource = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(KEY_ASSET_SOURCE, "builtin");
        super.onCreate(savedInstanceState);
        Thread.setDefaultUncaughtExceptionHandler(
                new CrashCatcher(this, Thread.getDefaultUncaughtExceptionHandler()));
        try {
        mD = getResources().getDisplayMetrics().density;
        String savedTree = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(KEY_TREE, null);
        if (savedTree != null) {
            mSavedTree = Uri.parse(savedTree);
        }

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        applyPalette();

        mThumbCache = new LruCache<String, Bitmap>(
                (int) (Runtime.getRuntime().maxMemory() / 8)) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return value.getByteCount();
            }
        };
        mThumbExecutor = Executors.newFixedThreadPool(2);

        stage("页面: 开始构建");
        FrameLayout host = new FrameLayout(this);
        host.setBackgroundColor(P_BG);
        mInjectPage = buildCleanInjectPage();
        stage("页面: 注入页 OK");
        mPhotoPage = buildPhotoPage();
        stage("页面: 图库页 OK");
        mSettingsPage = buildSettingsPage();
        stage("页面: 设置页 OK");
        ViewGroup.LayoutParams full = new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        host.addView(mInjectPage, new FrameLayout.LayoutParams(full));
        host.addView(mPhotoPage, new FrameLayout.LayoutParams(full));
        host.addView(mSettingsPage, new FrameLayout.LayoutParams(full));
        mPhotoPage.setVisibility(View.GONE);
        mSettingsPage.setVisibility(View.GONE);

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(P_BG);
        shell.addView(host, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        shell.addView(buildTabBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(shell);
        stage("页面: setContentView OK");
        showPage(PAGE_INJECT);
        applyIntentExtras(getIntent());
        log("就绪：相机设为「大容量存储」并 OTG 接上，点「一键注入」。");
        stage("页面: 就绪");
        SharedPreferences diagPrefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (diagPrefs.getInt("diag_ver", 0) < 2) {
            // 旧版本留下的崩溃记录只对那次构建有意义，升级后清掉，避免误报。
            diagPrefs.edit().remove("last_crash").putInt("diag_ver", 2).apply();
        }
        String lastCrash = diagPrefs.getString("last_crash", null);
        String lastStage = getSharedPreferences(PREFS, MODE_PRIVATE).getString("last_stage", "");
        if (lastCrash != null) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .remove("last_crash").apply();
            log("[!] 上次崩溃（阶段：" + lastStage + "）：\n" + lastCrash);
            new AlertDialog.Builder(this)
                    .setTitle("上次启动崩溃日志")
                    .setMessage("阶段：" + lastStage + "\n\n" + lastCrash)
                    .setPositiveButton("知道了", null)
                    .show();
        }
        } catch (Throwable t) {
            showStartupCrash(t);
        }
    }

    private void stage(String s) {
        try {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("last_stage", s).commit();
        } catch (Throwable ignored) {
        }
    }

    private void showStartupCrash(Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        String trace = sw.toString();
        String path = "";
        try {
            File dir = getExternalFilesDir("crash");
            if (dir == null) {
                dir = new File(getFilesDir(), "crash");
            }
            if (!dir.isDirectory() && !dir.mkdirs()) {
                throw new IOException("mkdir failed");
            }
            File f = new File(dir, "crash-" + System.currentTimeMillis() + ".txt");
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(trace.getBytes(StandardCharsets.UTF_8));
            fos.close();
            path = f.getAbsolutePath();
        } catch (Throwable ignored) {
        }
        try {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("last_crash", trace.length() > 8000 ? trace.substring(0, 8000) : trace)
                    .commit();
        } catch (Throwable ignored) {
        }
        TextView tv = new TextView(this);
        tv.setText("启动失败\n\n" + trace + (path.isEmpty() ? "" : "\n\n日志: " + path));
        tv.setTextSize(10);
        tv.setTextColor(0xFFB3261E);
        tv.setBackgroundColor(0xFFFFFFFF);
        tv.setPadding(24, 60, 24, 24);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFFFFFFFF);
        sv.addView(tv);
        setContentView(sv);
    }

    private static final class CrashCatcher implements Thread.UncaughtExceptionHandler {
        private final Context ctx;
        private final Thread.UncaughtExceptionHandler prev;

        CrashCatcher(Context c, Thread.UncaughtExceptionHandler p) {
            ctx = c;
            prev = p;
        }

        @Override
        public void uncaughtException(Thread th, Throwable t) {
            try {
                StringWriter sw = new StringWriter();
                t.printStackTrace(new PrintWriter(sw));
                String trace = sw.toString();
                if (trace.length() > 8000) {
                    trace = trace.substring(0, 8000);
                }
                ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putString("last_crash", trace).commit();
                File dir = ctx.getExternalFilesDir("crash");
                if (dir == null) {
                    dir = new File(ctx.getFilesDir(), "crash");
                }
                dir.mkdirs();
                File f = new File(dir, "crash-" + System.currentTimeMillis() + ".txt");
                FileOutputStream fos = new FileOutputStream(f);
                fos.write(trace.getBytes(StandardCharsets.UTF_8));
                fos.close();
            } catch (Throwable ignored) {
            }
            if (prev != null) {
                prev.uncaughtException(th, t);
            }
        }
    }

    private View buildMainPage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(0x00000000);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, 0, 0, dp(28));

        FrameLayout masthead = new FrameLayout(this);
        InkUi.SpeedLines headSpeed = new InkUi.SpeedLines(mD);
        headSpeed.color = 0x2A121212;
        InkUi.Stripes headStripe = new InkUi.Stripes(mD);
        headStripe.color = 0x1A121212;
        masthead.setBackground(new android.graphics.drawable.LayerDrawable(
                new Drawable[]{new android.graphics.drawable.ColorDrawable(C_BG),
                        new InkUi.Halftone(mD), headSpeed, headStripe}));
        masthead.setPadding(dp(20), dp(32), dp(20), dp(18));

        LinearLayout headBox = new LinearLayout(this);
        headBox.setOrientation(LinearLayout.VERTICAL);

        TextView kicker = new TextView(this);
        kicker.setText("SONY  ·  ILCE-7RM3 / 7RM3A");
        kicker.setTextColor(0xFFFFFFFF);
        kicker.setTextSize(10);
        kicker.setLetterSpacing(0.18f);
        kicker.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        kicker.setIncludeFontPadding(false);
        kicker.setPadding(dp(8), dp(4), dp(8), dp(5));
        kicker.setBackground(rounded(C_RED, 0, C_INK, 2f));
        headBox.addView(kicker);

        LinearLayout titleBlock = new LinearLayout(this);
        titleBlock.setOrientation(LinearLayout.VERTICAL);
        titleBlock.setRotation(-2.8f);
        titleBlock.setClipChildren(false);

        FrameLayout cineStack = new FrameLayout(this);
        cineStack.setClipChildren(false);
        TextView cineRed = new TextView(this);
        cineRed.setText("CINE");
        cineRed.setTextColor(C_RED);
        cineRed.setTextSize(56);
        cineRed.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        cineRed.setIncludeFontPadding(false);
        cineRed.setLetterSpacing(-0.035f);
        cineRed.setTranslationX(dp(10));
        cineRed.setTranslationY(dp(10));
        TextView cine = new TextView(this);
        cine.setText("CINE");
        cine.setTextColor(C_INK);
        cine.setTextSize(56);
        cine.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        cine.setIncludeFontPadding(false);
        cine.setLetterSpacing(-0.035f);
        cineStack.addView(cineRed);
        cineStack.addView(cine);

        LinearLayout titleLine1 = new LinearLayout(this);
        titleLine1.setOrientation(LinearLayout.HORIZONTAL);
        titleLine1.setGravity(Gravity.BOTTOM);
        titleLine1.setClipChildren(false);
        titleLine1.addView(cineStack);
        View titleStar = new View(this);
        InkUi.SpikeStar starDraw = new InkUi.SpikeStar(mD);
        starDraw.points = 7;
        starDraw.color = 0xFF7B2E9E;
        starDraw.borderColor = 0xFFFFFFFF;
        starDraw.borderDp = 2.4f;
        starDraw.seed = 9;
        titleStar.setBackground(starDraw);
        titleStar.setRotation(-12f);
        LinearLayout.LayoutParams starLp = new LinearLayout.LayoutParams(dp(30), dp(30));
        starLp.leftMargin = dp(14);
        starLp.bottomMargin = dp(12);
        titleLine1.addView(titleStar, starLp);
        titleBlock.addView(titleLine1);

        FrameLayout pivotStack = new FrameLayout(this);
        pivotStack.setClipChildren(false);
        TextView pivotRed = new TextView(this);
        pivotRed.setText("PIVOT");
        pivotRed.setTextColor(C_RED);
        pivotRed.setTextSize(56);
        pivotRed.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        pivotRed.setIncludeFontPadding(false);
        pivotRed.setLetterSpacing(-0.035f);
        pivotRed.setTranslationX(dp(10));
        pivotRed.setTranslationY(dp(10));
        TextView pivot = new TextView(this);
        pivot.setText("PIVOT");
        pivot.setTextColor(C_INK);
        pivot.setTextSize(56);
        pivot.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        pivot.setIncludeFontPadding(false);
        pivot.setLetterSpacing(-0.035f);
        pivotStack.addView(pivotRed);
        pivotStack.addView(pivot);
        LinearLayout.LayoutParams pivotLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pivotLp.leftMargin = dp(42);
        pivotLp.topMargin = -dp(16);
        titleBlock.addView(pivotStack, pivotLp);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = dp(6);
        headBox.addView(titleBlock, titleLp);

        View rule = new View(this);
        rule.setBackgroundColor(C_RED);
        LinearLayout.LayoutParams ruleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
        ruleLp.topMargin = dp(10);
        headBox.addView(rule, ruleLp);

        View inkRule = new View(this);
        inkRule.setBackgroundColor(0xFFFFFFFF);
        LinearLayout.LayoutParams inkLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2));
        inkLp.topMargin = dp(3);
        headBox.addView(inkRule, inkLp);

        TextView subtitle = new TextView(this);
        subtitle.setText("v1.7.0");
        subtitle.setTextColor(0xFFB7B0A4);
        subtitle.setTextSize(12);
        subtitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        subtitle.setIncludeFontPadding(false);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(8);
        headBox.addView(subtitle, subLp);

        mStatus = statusPill();
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.topMargin = dp(14);
        headBox.addView(mStatus, statusLp);

        View headerRule = new View(this);
        headerRule.setBackgroundColor(C_INK);
        FrameLayout.LayoutParams hrLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
        hrLp.gravity = Gravity.BOTTOM;
        masthead.addView(headerRule, hrLp);

        View purpleSlab = new View(this);
        purpleSlab.setBackgroundColor(C_RED);
        FrameLayout.LayoutParams slabLp = new FrameLayout.LayoutParams(dp(250), dp(250));
        slabLp.gravity = Gravity.TOP | Gravity.END;
        slabLp.topMargin = -dp(64);
        slabLp.rightMargin = -dp(148);
        purpleSlab.setRotation(-18f);
        masthead.addView(purpleSlab, slabLp);

        masthead.addView(headBox);

        View decoA = new View(this);
        InkUi.P5Star decoADraw = new InkUi.P5Star(mD);
        decoADraw.rimDp = 9f;
        decoADraw.innerRatio = 0.42f;
        decoADraw.rim = 0xFFFFFFFF;
        decoADraw.core = 0x005C1A82;
        decoA.setBackground(decoADraw);
        decoA.setRotation(12f);
        FrameLayout.LayoutParams decoALp = new FrameLayout.LayoutParams(dp(96), dp(96));
        decoALp.gravity = Gravity.TOP | Gravity.END;
        decoALp.topMargin = dp(6);
        decoALp.rightMargin = -dp(18);
        masthead.addView(decoA, decoALp);

        View decoB = new View(this);
        InkUi.SpikeStar decoBDraw = new InkUi.SpikeStar(mD);
        decoBDraw.points = 6;
        decoBDraw.color = 0xFFFFFFFF;
        decoBDraw.borderColor = C_INK;
        decoBDraw.borderDp = 2.2f;
        decoBDraw.seed = 5;
        decoB.setBackground(decoBDraw);
        decoB.setRotation(-24f);
        FrameLayout.LayoutParams decoBLp = new FrameLayout.LayoutParams(dp(48), dp(48));
        decoBLp.gravity = Gravity.TOP | Gravity.END;
        decoBLp.topMargin = dp(182);
        decoBLp.rightMargin = dp(24);
        masthead.addView(decoB, decoBLp);

        root.addView(masthead, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(22), dp(20), dp(22), dp(10));
        body.addView(sectionLabel("模块 / MODULES"));

        addModuleCard(body, "01", "注入", "一键注入，全在本应用内完成", PAGE_INJECT);
        View gap = new View(this);
        body.addView(gap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(18)));
        addModuleCard(body, "02", "照片", "浏览相机 JPEG，预览并单张保存", PAGE_PHOTO);

        TextView battle = new TextView(this);
        battle.setText("USB OTG  ·  MASS STORAGE  ·  SERVICE MODE");
        battle.setTextColor(0xFF121212);
        battle.setTextSize(9);
        battle.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        battle.setLetterSpacing(0.2f);
        battle.setRotation(-2.4f);
        battle.setIncludeFontPadding(false);
        battle.setSingleLine(true);
        battle.setPadding(dp(9), dp(5), dp(11), dp(7));
        android.graphics.drawable.GradientDrawable bplate =
                new android.graphics.drawable.GradientDrawable();
        bplate.setColor(0xF2FFFFFF);
        bplate.setStroke(dp(2), C_INK);
        battle.setBackground(bplate);
        LinearLayout.LayoutParams battleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        battleLp.topMargin = dp(22);
        battleLp.leftMargin = dp(4);
        body.addView(battle, battleLp);

        View footGap = new View(this);
        body.addView(footGap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(26)));

        View hazard = new View(this);
        InkUi.Stripes hazardStripe = new InkUi.Stripes(mD);
        hazardStripe.color = 0x4DFFFFFF;
        hazard.setBackground(new android.graphics.drawable.LayerDrawable(
                new Drawable[]{new android.graphics.drawable.ColorDrawable(C_RED),
                        hazardStripe}));
        LinearLayout.LayoutParams hazardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(14));
        hazardLp.leftMargin = -dp(18);
        hazardLp.rightMargin = -dp(18);
        body.addView(hazard, hazardLp);

        View footGap2 = new View(this);
        body.addView(footGap2, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(24)));

        TextView footer = new TextView(this);
        footer.setText("CINEPIVOT  ·  YN404 MOD");
        footer.setTextColor(0xFF6B6760);
        footer.setTextSize(10);
        footer.setLetterSpacing(0.08f);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(dp(12), dp(7), dp(14), dp(9));
        android.graphics.drawable.GradientDrawable fplate =
                new android.graphics.drawable.GradientDrawable();
        fplate.setColor(0xFFFFFFFF);
        fplate.setStroke(dp(2), C_INK);
        footer.setBackground(fplate);
        LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footerLp.gravity = Gravity.CENTER_HORIZONTAL;
        body.addView(footer, footerLp);

        root.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.post(() -> InkUi.staggerIn(body, 90));
        return scroll;
    }

    private void addModuleCard(LinearLayout parent, String number, String title,
                               String subtitle, int page) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setClipChildren(false);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setMinimumHeight(dp(94));
        card.setPadding(dp(20), dp(20), dp(26), dp(26));
        InkUi.JaggedBox box = new InkUi.JaggedBox(mD);
        box.fill = C_CARD;
        box.borderDp = 3f;
        box.shadowDp = 7f;
        box.jitterDp = 3.8f;
        box.seed = "01".equals(number) ? 7 : 23;

        boolean first = "01".equals(number);
        card.setBackground(box);
        card.setClickable(true);
        card.setFocusable(true);
        card.setRotation(first ? -1.8f : 1.5f);
        InkUi.bounce(card);
        card.setOnClickListener(v -> showPage(page));

        TextView badge = new TextView(this);
        badge.setText(number);
        badge.setTextColor(0xFFFFFFFF);
        badge.setTextSize(17);
        badge.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        badge.setGravity(Gravity.CENTER);
        InkUi.JaggedBox badgeBox = new InkUi.JaggedBox(mD);
        badgeBox.fill = C_RED;
        badgeBox.borderColor = C_INK;
        badgeBox.borderDp = 2.6f;
        badgeBox.shadowDp = 5f;
        badgeBox.jitterDp = 2.6f;
        badgeBox.seed = "01".equals(number) ? 3 : 17;
        badge.setBackground(badgeBox);
        card.addView(badge, new LinearLayout.LayoutParams(dp(56), dp(54)));
        badge.setRotation("01".equals(number) ? 7f : -6f);

        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textLp.leftMargin = dp(15);
        card.addView(text, textLp);

        TextView name = new TextView(this);
        name.setText(title);
        name.setTextColor(C_TEXT);
        name.setTextSize(21);
        name.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        name.setIncludeFontPadding(false);
        text.addView(name);

        TextView desc = new TextView(this);
        desc.setText(subtitle);
        desc.setTextColor(C_MUTED);
        desc.setTextSize(12);
        desc.setIncludeFontPadding(false);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.topMargin = dp(4);
        text.addView(desc, descLp);

        if ("02".equals(number)) {
            InkUi.P5Star tip = new InkUi.P5Star(mD);
            tip.rim = C_RED;
            tip.core = 0x005C1A82;
            tip.rimDp = 4.2f;
            tip.innerRatio = 0.44f;
            View tipView = new View(this);
            tipView.setBackground(tip);
            LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(dp(38), dp(38));
            tipLp.leftMargin = dp(2);
            card.addView(tipView, tipLp);
        } else {
            TextView arrow = new TextView(this);
            arrow.setText("▶");
            arrow.setTextColor(C_INK);
            arrow.setTextSize(13);
            arrow.setPadding(dp(8), 0, 0, 0);
            card.addView(arrow);
        }

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.topMargin = first ? dp(2) : dp(20);
        parent.addView(card, cardLp);
    }


    // ================= v1.6 clean UI (欢太工具箱 style) =================

    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;

    private LinearLayout uiCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(P_CARD, 18f, 0, 0));
        card.setPadding(dp(16), dp(2), dp(16), dp(2));
        card.setElevation(dp(1));
        return card;
    }

    private LinearLayout uiRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(14), 0, dp(14));
        return row;
    }

    private View uiDivider() {
        View v = new View(this);
        v.setBackgroundColor(P_LINE);
        v.setLayoutParams(new LinearLayout.LayoutParams(MATCH, Math.max(1, dp(1))));
        return v;
    }

    private TextView uiKey(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(P_TEXT);
        t.setTextSize(15);
        return t;
    }

    private TextView uiValue(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(P_MUTED);
        t.setTextSize(13.5f);
        return t;
    }

    private TextView uiPrimary(String text) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(16);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(12), dp(15), dp(12), dp(16));
        b.setBackground(rounded(P_ACCENT, 13f, 0, 0));
        b.setClickable(true);
        return b;
    }

    private TextView uiOutline(String text) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextColor(P_TEXT);
        b.setTextSize(15);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(12), dp(14), dp(12), dp(15));
        b.setBackground(rounded(P_CARD, 13f, P_LINE, 1.4f));
        b.setClickable(true);
        return b;
    }


    private void applyPalette() {
        mThemeMode = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(KEY_THEME, "system");
        boolean dark;
        if ("light".equals(mThemeMode)) {
            dark = false;
        } else if ("dark".equals(mThemeMode)) {
            dark = true;
        } else {
            dark = (getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        }
        mDark = dark;
        if (dark) {
            P_BG = 0xFF0F1013;
            P_CARD = 0xFF1B1C20;
            P_TEXT = 0xFFF3F4F6;
            P_MUTED = 0xFF9698A1;
            P_LINE = 0xFF2A2C32;
            P_ACCENT = 0xFF7AA2FF;
            P_SOFT = 0x337AA2FF;
            P_LOG_BG = 0xFF141518;
            P_LOG_TEXT = 0xFFC7C9D1;
        } else {
            P_BG = 0xFFF2F3F5;
            P_CARD = 0xFFFFFFFF;
            P_TEXT = 0xFF17171A;
            P_MUTED = 0xFF8A8A8E;
            P_LINE = 0xFFEDEDF0;
            P_ACCENT = 0xFF2F6BFF;
            P_SOFT = 0x142F6BFF;
            P_LOG_BG = 0xFFF7F8FA;
            P_LOG_TEXT = 0xFF3A3A3E;
        }
        getWindow().setStatusBarColor(P_BG);
        getWindow().setNavigationBarColor(P_BG);
        int vis = 0;
        if (Build.VERSION.SDK_INT >= 23 && !dark) {
            vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        }
        if (Build.VERSION.SDK_INT >= 26 && !dark) {
            vis |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(vis);
    }

    private String themeLabel() {
        if ("light".equals(mThemeMode)) {
            return "白天";
        }
        if ("dark".equals(mThemeMode)) {
            return "黑夜";
        }
        return "跟随系统";
    }

    private void chooseTheme() {
        final String[] values = {"system", "light", "dark"};
        final String[] names = {"跟随系统", "白天", "黑夜"};
        int checked = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(mThemeMode)) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("暗色模式")
                .setSingleChoiceItems(names, checked, (d, which) -> {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putString(KEY_THEME, values[which]).apply();
                    d.dismiss();
                    recreate();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private LinearLayout buildCleanLogPanel(boolean photo) {
        LinearLayout card = uiCard();
        LinearLayout head = uiRow();
        TextView t = uiKey(photo ? "照片日志" : "运行日志");
        t.setTextSize(13);
        head.addView(t, new LinearLayout.LayoutParams(0, WRAP, 1f));
        TextView export = new TextView(this);
        export.setText("导出");
        export.setTextSize(12);
        export.setTextColor(P_ACCENT);
        export.setPadding(dp(8), dp(4), 0, dp(5));
        export.setClickable(true);
        head.addView(export);
        card.addView(head);
        card.addView(uiDivider());

        TextView log = new TextView(this);
        log.setTextSize(11);
        log.setTextColor(P_LOG_TEXT);
        log.setTypeface(Typeface.MONOSPACE);
        log.setLineSpacing(dp(2), 1f);
        log.setPadding(dp(2), dp(9), dp(2), dp(9));
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(P_LOG_BG);
        scroll.addView(log, new ScrollView.LayoutParams(MATCH, WRAP));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(MATCH, 0, 1f);
        slp.topMargin = dp(6);
        card.addView(scroll, slp);
        if (photo) {
            mPhotoLog = log;
            mPhotoLogScroll = scroll;
            export.setOnClickListener(v -> exportLogText(log, "photo-log"));
        } else {
            mLog = log;
            mLogScroll = scroll;
            export.setOnClickListener(v -> exportLogText(log, "run-log"));
        }
        return card;
    }

    private void exportLogText(TextView view, String prefix) {
        String text = view == null ? "" : view.getText().toString();
        if (text.trim().isEmpty()) {
            toast("日志为空");
            return;
        }
        try {
            File dir = new File(getExternalFilesDir(null), "logs");
            if (!dir.isDirectory() && !dir.mkdirs()) {
                throw new IOException("无法创建 " + dir);
            }
            String ts = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                    .format(new java.util.Date());
            File out = new File(dir, prefix + "-" + ts + ".txt");
            FileOutputStream fos = new FileOutputStream(out);
            try {
                fos.write(text.getBytes(StandardCharsets.UTF_8));
            } finally {
                fos.close();
            }
            toast("日志已导出：" + out.getAbsolutePath());
            log("[+] 日志已导出: " + out.getAbsolutePath());
        } catch (Throwable t) {
            toast("导出失败：" + t.getMessage());
        }
    }

    private View buildCleanInjectPage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(P_BG);
        scroll.setClipToPadding(false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(18), dp(16), dp(16));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("一键注入扩展菜单");
        title.setTextColor(P_TEXT);
        title.setTextSize(23);
        title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        titleRow.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1f));
        mInjectStatus = new TextView(this);
        mInjectStatus.setText("就绪");
        mInjectStatus.setTextSize(11);
        mInjectStatus.setTextColor(P_ACCENT);
        mInjectStatus.setPadding(dp(9), dp(4), dp(9), dp(5));
        mInjectStatus.setBackground(rounded(0x142F6BFF, 9f, 0, 0));
        titleRow.addView(mInjectStatus);
        root.addView(titleRow);

        TextView sub = uiValue("纯内存注入 · 不改固件 · 断电即恢复");
        sub.setTextSize(12);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(MATCH, WRAP);
        subLp.topMargin = dp(6);
        root.addView(sub, subLp);

        LinearLayout card = uiCard();
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(MATCH, WRAP);
        cardLp.topMargin = dp(16);
        root.addView(card, cardLp);

        LinearLayout r1 = uiRow();
        r1.addView(uiKey("机型支持"), new LinearLayout.LayoutParams(0, WRAP, 1f));
        TextView v1 = uiValue("A7RM3A");
        v1.setTextColor(P_TEXT);
        r1.addView(v1);
        card.addView(r1);
        card.addView(uiDivider());

        LinearLayout r2 = uiRow();
        r2.addView(uiKey("SO / KO 来源"), new LinearLayout.LayoutParams(0, WRAP, 1f));
        TextView v2 = uiValue("内置（随 APK）");
        v2.setTextColor(P_TEXT);
        r2.addView(v2);
        card.addView(r2);
        card.addView(uiDivider());

        LinearLayout r3 = new LinearLayout(this);
        r3.setOrientation(LinearLayout.VERTICAL);
        r3.setPadding(0, dp(12), 0, dp(10));
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(MATCH, WRAP);
        brLp.topMargin = dp(8);
        TextView go = uiPrimary("一键注入");
        go.setOnClickListener(x -> startInject(true));
        TextView quit = uiOutline("退出插件");
        quit.setOnClickListener(x -> startQuit());
        btnRow.addView(go, new LinearLayout.LayoutParams(0, WRAP, 1.6f));
        LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        qLp.leftMargin = dp(10);
        btnRow.addView(quit, qLp);
        r3.addView(btnRow);
        card.addView(r3);

        LinearLayout logCard = uiCard();
        LinearLayout.LayoutParams lcLp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lcLp.topMargin = dp(14);
        root.addView(logCard, lcLp);
        LinearLayout logHead = uiRow();
        logHead.addView(uiKey("运行日志"), new LinearLayout.LayoutParams(0, WRAP, 1f));
        TextView export = new TextView(this);
        export.setText("导出");
        export.setTextSize(13);
        export.setTextColor(P_ACCENT);
        export.setPadding(dp(10), dp(4), 0, dp(4));
        export.setClickable(true);
        export.setOnClickListener(x -> exportLog());
        logHead.addView(export);
        logCard.addView(logHead);
        logCard.addView(uiDivider());

        mLog = new TextView(this);
        mLog.setTextSize(11);
        mLog.setTextColor(P_LOG_TEXT);
        mLog.setTypeface(Typeface.MONOSPACE);
        mLog.setLineSpacing(dp(2), 1f);
        mLog.setPadding(dp(2), dp(10), dp(2), dp(10));
        mLogScroll = new ScrollView(this);
        mLogScroll.setBackgroundColor(P_LOG_BG);
        mLogScroll.addView(mLog, new ScrollView.LayoutParams(MATCH, WRAP));
        LinearLayout.LayoutParams lsLp = new LinearLayout.LayoutParams(MATCH, dp(250));
        lsLp.topMargin = dp(8);
        logCard.addView(mLogScroll, lsLp);

        scroll.addView(root, new ScrollView.LayoutParams(MATCH, WRAP));
        return scroll;
    }

    private View buildSettingsPage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(P_BG);
        scroll.setClipToPadding(false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(18), dp(16), dp(16));

        TextView title = new TextView(this);
        title.setText("设置");
        title.setTextColor(P_TEXT);
        title.setTextSize(23);
        title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        root.addView(title);

        LinearLayout card = uiCard();
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(MATCH, WRAP);
        cardLp.topMargin = dp(16);
        root.addView(card, cardLp);

        card.addView(settingsRow("软件版本",
                "v" + Update.currentVersion(this), null));
        card.addView(uiDivider());
        card.addView(settingsRow("暗色模式", themeLabel(), this::chooseTheme));
        card.addView(uiDivider());
        card.addView(settingsRow("鸣谢 Kevin", "a7r3-ram-extension-menu",
                () -> openUrl("https://github.com/Kevin2651486613/a7r3-ram-extension-menu")));
        card.addView(uiDivider());
        card.addView(settingsRow("鸣谢 YN", "a7r3-toolkit",
                () -> openUrl("https://github.com/YN-error/a7r3-toolkit")));
        card.addView(uiDivider());
        card.addView(settingsRow("GitHub 仓库",
                "1219864497a-tech/A7R3A-expanded-menu", this::openRepo));
        card.addView(uiDivider());
        card.addView(settingsRow("交流 QQ 群", "922040981", this::copyQq));
        card.addView(uiDivider());
        card.addView(settingsRow("检查版本更新", "", this::checkUpdate));

        TextView foot = uiValue("只改内存、不写 Flash；非官方修改，仅面向个人自用。");
        foot.setTextSize(11);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(MATCH, WRAP);
        footLp.topMargin = dp(16);
        footLp.leftMargin = dp(4);
        root.addView(foot, footLp);

        scroll.addView(root, new ScrollView.LayoutParams(MATCH, WRAP));
        return scroll;
    }

    private View settingsRow(String name, String value, Runnable action) {
        LinearLayout row = uiRow();
        row.addView(uiKey(name), new LinearLayout.LayoutParams(0, WRAP, 1f));
        TextView v = uiValue(value);
        v.setMaxLines(1);
        row.addView(v);
        TextView arrow = uiValue("›");
        arrow.setTextSize(19);
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(WRAP, WRAP);
        aLp.leftMargin = dp(4);
        row.addView(arrow, aLp);
        if (action != null) {
            row.setClickable(true);
            row.setOnClickListener(x -> action.run());
        }
        return row;
    }

    private View buildTabBar() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(P_CARD);

        View line = new View(this);
        line.setBackgroundColor(P_LINE);
        wrap.addView(line, new LinearLayout.LayoutParams(MATCH, Math.max(1, dp(1))));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(P_CARD);
        bar.setPadding(dp(6), dp(6), dp(6), dp(8));

        final int[] pages = {PAGE_INJECT, PAGE_PHOTO, PAGE_SETTINGS};
        final String[] names = {"注入", "图库", "设置"};
        mTabItems = new TextView[names.length];
        mTabIcons = new TabIcon[names.length];
        for (int i = 0; i < names.length; i++) {
            final int page = pages[i];
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(0, dp(4), 0, 0);
            TabIcon icon = new TabIcon(this, i, P_ACCENT, P_MUTED);
            item.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));
            TextView label = new TextView(this);
            label.setText(names[i]);
            label.setTextSize(11);
            label.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, WRAP);
            lp.topMargin = dp(3);
            item.addView(label, lp);
            item.setClickable(true);
            item.setOnClickListener(v -> showPage(page));
            bar.addView(item, new LinearLayout.LayoutParams(0, WRAP, 1f));
            mTabItems[i] = label;
            mTabIcons[i] = icon;
        }
        wrap.addView(bar, new LinearLayout.LayoutParams(MATCH, WRAP));
        updateTabs();
        return wrap;
    }

    private void updateTabs() {
        if (mTabItems == null) {
            return;
        }
        final int[] pages = {PAGE_INJECT, PAGE_PHOTO, PAGE_SETTINGS};
        for (int i = 0; i < mTabItems.length; i++) {
            boolean on = pages[i] == mPage;
            mTabItems[i].setTextColor(on ? P_ACCENT : P_MUTED);
            if (mTabIcons != null) {
                mTabIcons[i].setActive(on);
            }
        }
    }

    static class TabIcon extends View {
        private final int kind;
        private final int iconOn;
        private final int iconOff;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private boolean active;

        TabIcon(Context c, int kind, int on, int off) {
            super(c);
            this.kind = kind;
            this.iconOn = on;
            this.iconOff = off;
        }

        void setActive(boolean on) {
            active = on;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float c = Math.min(w, h) / 2f;
            float cx = w / 2f;
            float cy = h / 2f;
            float r = c * 0.62f;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(2f, c * 0.16f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setColor(active ? iconOn : iconOff);
            path.reset();
            if (kind == 0) {
                path.moveTo(cx, cy - r * 0.75f);
                path.lineTo(cx, cy + r * 0.15f);
                path.moveTo(cx - r * 0.45f, cy - r * 0.28f);
                path.lineTo(cx, cy + r * 0.15f);
                path.lineTo(cx + r * 0.45f, cy - r * 0.28f);
                canvas.drawPath(path, paint);
                canvas.drawLine(cx - r, cy + r * 0.75f, cx + r, cy + r * 0.75f, paint);
                canvas.drawLine(cx - r, cy + r * 0.2f, cx - r, cy + r * 0.75f, paint);
                canvas.drawLine(cx + r, cy + r * 0.2f, cx + r, cy + r * 0.75f, paint);
            } else if (kind == 1) {
                RectF box = new RectF(cx - r, cy - r * 0.8f, cx + r, cy + r * 0.8f);
                canvas.drawRoundRect(box, c * 0.2f, c * 0.2f, paint);
                canvas.drawCircle(cx - r * 0.4f, cy - r * 0.35f, c * 0.14f, paint);
                path.moveTo(cx - r * 0.8f, cy + r * 0.5f);
                path.lineTo(cx - r * 0.1f, cy - r * 0.1f);
                path.lineTo(cx + r * 0.35f, cy + r * 0.35f);
                path.lineTo(cx + r * 0.65f, cy + r * 0.05f);
                path.lineTo(cx + r * 0.8f, cy + r * 0.5f);
                canvas.drawPath(path, paint);
            } else {
                canvas.drawCircle(cx, cy, r * 0.6f, paint);
                for (int i = 0; i < 6; i++) {
                    double a = Math.PI * i / 3.0;
                    float x1 = cx + (float) Math.cos(a) * r * 0.6f;
                    float y1 = cy + (float) Math.sin(a) * r * 0.6f;
                    float x2 = cx + (float) Math.cos(a) * r;
                    float y2 = cy + (float) Math.sin(a) * r;
                    canvas.drawLine(x1, y1, x2, y2, paint);
                }
            }
        }
    }

    private void exportLog() {
        String text = mLog == null ? "" : mLog.getText().toString();
        if (text.trim().isEmpty()) {
            toast("日志为空");
            return;
        }
        try {
            File dir = new File(getExternalFilesDir(null), "logs");
            if (!dir.isDirectory() && !dir.mkdirs()) {
                throw new IOException("无法创建 " + dir);
            }
            String ts = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                    .format(new java.util.Date());
            File out = new File(dir, "a7r3a-log-" + ts + ".txt");
            FileOutputStream fos = new FileOutputStream(out);
            try {
                fos.write(text.getBytes(StandardCharsets.UTF_8));
            } finally {
                fos.close();
            }
            toast("日志已导出：" + out.getAbsolutePath());
            log("[+] 日志已导出: " + out.getAbsolutePath());
        } catch (Throwable t) {
            toast("导出失败：" + t.getMessage());
        }
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Throwable t) {
            toast("打不开链接：" + t.getMessage());
        }
    }

    private void openRepo() {
        openUrl("https://github.com/1219864497a-tech/A7R3A-expanded-menu");
    }

    private void copyQq() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("QQ", "922040981"));
            toast("QQ 群号已复制：922040981");
        } catch (Throwable t) {
            toast("复制失败：" + t.getMessage());
        }
    }

    private void checkUpdate() {
        toast("正在检查更新…");
        new Thread(() -> {
            try {
                final Update.Info info = Update.latest();
                final String cur = Update.currentVersion(MainActivity.this);
                runOnUiThread(() -> {
                    if (!Update.isNewer(info, cur)) {
                        toast("已是最新版本 v" + cur);
                        return;
                    }
                    showUpdateDialog(info, cur);
                });
            } catch (Throwable t) {
                runOnUiThread(() -> toast("检查失败：" + t.getMessage()));
            }
        }, "a7r3-update").start();
    }

    private void showUpdateDialog(Update.Info info, String cur) {
        new AlertDialog.Builder(this)
                .setTitle("发现新版本 " + info.tag)
                .setMessage("当前 v" + cur + "，最新 " + info.tag + "。\n是否从 GitHub 下载并安装？")
                .setPositiveButton("下载安装", (d, w) -> downloadUpdate(info))
                .setNegativeButton("稍后", null)
                .show();
    }

    private void downloadUpdate(Update.Info info) {
        log(">>> 下载更新 " + info.tag);
        new Thread(() -> {
            try {
                final File apk = Update.download(MainActivity.this, info, this::log);
                runOnUiThread(() -> {
                    log("[+] 下载完成: " + apk.getAbsolutePath());
                    try {
                        Update.install(MainActivity.this, apk);
                    } catch (Throwable t) {
                        toast("无法拉起安装器：" + t.getMessage());
                    }
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    log("!! 下载失败: " + t);
                    toast("下载失败：" + t.getMessage());
                });
            }
        }, "a7r3-download").start();
    }

    private void toast(String s) {
        runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_SHORT).show());
    }

    private View buildInjectPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0x00000000);
        page.addView(buildInjectHeader(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), dp(6), dp(20), dp(16));
        InkUi.Shards iBed = new InkUi.Shards(mD);
        iBed.seed = 34;
        iBed.count = 11;
        iBed.minSizeDp = 20f;
        iBed.maxSizeDp = 46f;

        body.addView(sectionLabel("注入菜单 / MENU"));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(18), dp(24), dp(24));
        InkUi.JaggedBox box = new InkUi.JaggedBox(mD);
        box.fill = C_CARD;
        box.shadowDp = 5.5f;
        box.jitterDp = 2.9f;
        box.seed = 61;

        InkUi.JaggedBox violetSlab = new InkUi.JaggedBox(mD);
        violetSlab.fill = C_RED;
        violetSlab.borderColor = C_INK;
        violetSlab.borderDp = 2.6f;
        violetSlab.shadowDp = 0f;
        violetSlab.jitterDp = 3.4f;
        violetSlab.seed = 62;

        card.setBackground(box);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(titleRow);

        TextView cardTitle = new TextView(this);
        cardTitle.setText("一键注入扩展菜单");
        cardTitle.setTextColor(C_TEXT);
        cardTitle.setTextSize(22);
        cardTitle.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        cardTitle.setIncludeFontPadding(false);
        titleRow.addView(cardTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView moreBtn = new TextView(this);
        moreBtn.setText("▼");
        moreBtn.setTextColor(C_INK);
        moreBtn.setTextSize(10);
        moreBtn.setGravity(Gravity.CENTER);
        moreBtn.setPadding(dp(12), dp(4), dp(2), dp(6));
        titleRow.addView(moreBtn);

        TextView cardSub = new TextView(this);
        cardSub.setText("全部在本应用内完成：切换 USB 模式 → 0336 认证 → 上传并 dlopen。"
                + "全程不改固件，断电即恢复原厂。\n\n"
                + "首次运行会解压内置的 Python 运行时（约 32 MB），之后秒开。");
        cardSub.setTextColor(C_MUTED);
        cardSub.setTextSize(12.5f);
        cardSub.setLineSpacing(0, 1.32f);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(8);
        cardSub.setVisibility(View.GONE);
        card.addView(cardSub, subLp);

        View.OnClickListener toggleDesc = v -> {
            boolean show = cardSub.getVisibility() != View.VISIBLE;
            InkUi.collapse(cardSub, show, moreBtn);
        };


        View rule = new View(this);
        rule.setBackgroundColor(0xFF121212);
        LinearLayout.LayoutParams ruleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        ruleLp.topMargin = dp(14);
        card.addView(rule, ruleLp);

        LinearLayout lutRow = new LinearLayout(this);
        lutRow.setOrientation(LinearLayout.HORIZONTAL);
        lutRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lutLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lutLp.topMargin = dp(10);
        card.addView(lutRow, lutLp);

        CheckBox lutBox = new CheckBox(this);
        lutBox.setText("启用 LUT（加载内核模块）");
        lutBox.setTextColor(C_TEXT);
        lutBox.setTextSize(14);
        lutBox.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        lutBox.setButtonTintList(ColorStateList.valueOf(0xFF121212));
        lutBox.setBackground(null);
        lutBox.setChecked(false);
        lutRow.addView(lutBox, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView lutMore = new TextView(this);
        lutMore.setText("▼");
        lutMore.setTextColor(C_INK);
        lutMore.setTextSize(10);
        lutMore.setGravity(Gravity.CENTER);
        lutMore.setPadding(dp(12), dp(4), dp(2), dp(6));
        lutRow.addView(lutMore);

        TextView lutWarn = new TextView(this);
        lutWarn.setText("！该模块无法机内卸载，只能拔电池清除");
        lutWarn.setTextColor(0xFFA3231C);
        lutWarn.setTextSize(11.5f);
        lutWarn.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        lutWarn.setPadding(dp(9), dp(6), dp(11), dp(8));
        InkUi.JaggedBox warnPlate = new InkUi.JaggedBox(mD);
        warnPlate.fill = 0xFFF6E2DE;
        warnPlate.borderDp = 1.8f;
        warnPlate.shadowDp = 0f;
        warnPlate.jitterDp = 1.8f;
        warnPlate.seed = 33;
        lutWarn.setBackground(warnPlate);
        lutWarn.setRotation(-0.8f);
        LinearLayout.LayoutParams warnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        warnLp.topMargin = dp(5);
        card.addView(lutWarn, warnLp);

        TextView lutHint = new TextView(this);
        lutHint.setText("默认只注菜单，随时可用「退出插件」还原。勾选后加载 A7R3A 内核模块"
                + "（a7r3_fl4_r3a.ko）并注入 LUT，共 60 条。");
        lutHint.setTextColor(0xFF7A4A00);
        lutHint.setTextSize(11.5f);
        lutHint.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams lutHintLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lutHintLp.topMargin = dp(8);
        lutHint.setVisibility(View.GONE);
        card.addView(lutHint, lutHintLp);

        View.OnClickListener toggleLut = v -> {
            boolean show = lutHint.getVisibility() != View.VISIBLE;
            InkUi.collapse(lutHint, show, lutMore);
        };


        TextView modelTitle = new TextView(this);
        modelTitle.setText("机型");
        modelTitle.setTextColor(C_TEXT);
        modelTitle.setTextSize(13);
        modelTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams modelTitleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        modelTitleLp.topMargin = dp(12);
        card.addView(modelTitle, modelTitleLp);

        LinearLayout modelRow = new LinearLayout(this);
        modelRow.setOrientation(LinearLayout.HORIZONTAL);
        modelRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams modelRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        modelRowLp.topMargin = dp(6);
        card.addView(modelRow, modelRowLp);

        TextView modelPill = new TextView(this);
        modelPill.setText("● ILCE-7RM3A");
        modelPill.setTextSize(13);
        modelPill.setTextColor(0xFFFFFFFF);
        modelPill.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        modelPill.setGravity(Gravity.CENTER);
        modelPill.setPadding(dp(10), dp(7), dp(10), dp(8));
        modelPill.setBackground(rounded(C_RED, 3f, C_INK, 1.6f));
        modelRow.addView(modelPill);

        TextView modelHint = new TextView(this);
        modelHint.setText("本版只支持 A7R3A");
        modelHint.setTextColor(C_MUTED);
        modelHint.setTextSize(11.5f);
        LinearLayout.LayoutParams modelHintLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        modelHintLp.leftMargin = dp(8);
        modelRow.addView(modelHint, modelHintLp);

        // ---- SO / KO 来源：内置 / GitHub / 本地 ---------------------------
        TextView assetTitle = new TextView(this);
        assetTitle.setText("SO / KO 来源");
        assetTitle.setTextColor(C_TEXT);
        assetTitle.setTextSize(13);
        assetTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams assetTitleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        assetTitleLp.topMargin = dp(12);
        card.addView(assetTitle, assetTitleLp);

        LinearLayout assetRow = new LinearLayout(this);
        assetRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams assetRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        assetRowLp.topMargin = dp(6);
        card.addView(assetRow, assetRowLp);

        final String[] assetKeys = {"builtin", "github", "local"};
        final String[] assetNames = {"内置", "GitHub", "本地"};
        mAssetPills = new TextView[assetKeys.length];
        for (int i = 0; i < assetKeys.length; i++) {
            final String key = assetKeys[i];
            TextView pill = new TextView(this);
            pill.setTextSize(13);
            pill.setGravity(Gravity.CENTER);
            pill.setPadding(dp(10), dp(7), dp(10), dp(8));
            pill.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                plp.leftMargin = dp(6);
            }
            pill.setOnClickListener(v -> onAssetSourcePicked(key));
            assetRow.addView(pill, plp);
            mAssetPills[i] = pill;
        }
        paintAssetPills();

        mAssetStatus = new TextView(this);
        mAssetStatus.setTextSize(11.5f);
        mAssetStatus.setTextColor(C_MUTED);
        mAssetStatus.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams assetStatusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        assetStatusLp.topMargin = dp(8);
        card.addView(mAssetStatus, assetStatusLp);

        LinearLayout assetBtns = new LinearLayout(this);
        assetBtns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams assetBtnsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        assetBtnsLp.topMargin = dp(8);
        card.addView(assetBtns, assetBtnsLp);
        final String[] btnTexts = {"GitHub 同步", "选 SO", "选 KO", "恢复内置"};
        final Runnable[] btnRuns = {
                this::startGithubSync,
                () -> pickAsset(true),
                () -> pickAsset(false),
                this::resetAssets,
        };
        for (int i = 0; i < btnTexts.length; i++) {
            TextView b = assetButton(btnTexts[i], btnRuns[i]);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                blp.leftMargin = dp(5);
            }
            assetBtns.addView(b, blp);
        }
        refreshAssetStatus();

        TextView go = new TextView(this);
        go.setText("一键注入  ▶");
        go.setTextColor(0xFFFFFFFF);
        go.setTextSize(18);
        go.setLetterSpacing(0.08f);
        go.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        go.setGravity(Gravity.CENTER);
        go.setPadding(dp(14), dp(16), dp(14), dp(18));
        InkUi.JaggedBox goBox = new InkUi.JaggedBox(mD);
        goBox.fill = C_RED;
        goBox.borderColor = C_INK;
        goBox.shadowDp = 6.5f;
        goBox.borderDp = 3f;
        goBox.jitterDp = 2.8f;
        goBox.seed = 41;
        go.setBackground(goBox);
        go.setClickable(true);
        go.setFocusable(true);
        InkUi.bounce(go);
        go.setOnClickListener(v -> startInject(lutBox.isChecked()));
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.topMargin = dp(18);
        btnLp.rightMargin = dp(4);
        card.addView(go, btnLp);

        TextView quit = new TextView(this);
        quit.setText("退出插件");
        quit.setTextColor(C_INK);
        quit.setTextSize(15);
        quit.setLetterSpacing(0.08f);
        quit.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        quit.setGravity(Gravity.CENTER);
        quit.setPadding(dp(12), dp(14), dp(12), dp(16));
        InkUi.JaggedBox quitBox = new InkUi.JaggedBox(mD);
        quitBox.fill = 0xFFFFFFFF;
        quitBox.shadowDp = 4.5f;
        quitBox.borderDp = 2.6f;
        quitBox.jitterDp = 3f;
        quitBox.seed = 41;
        quit.setBackground(quitBox);
        quit.setClickable(true);
        quit.setFocusable(true);
        InkUi.bounce(quit);
        quit.setOnClickListener(v -> startQuit());
        LinearLayout.LayoutParams quitLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        quitLp.topMargin = dp(12);
        quitLp.rightMargin = dp(4);
        card.addView(quit, quitLp);

        body.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout logPanel = buildLogPanel(false);
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        logLp.topMargin = dp(20);
        body.addView(logPanel, logLp);

        page.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        page.postDelayed(() -> {
            moreBtn.setOnClickListener(toggleDesc);
            lutMore.setOnClickListener(toggleLut);
        }, 450);
        page.post(() -> InkUi.staggerIn(body, 60));
        return page;
    }
    private LinearLayout buildInjectHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(16), dp(20), dp(18), dp(6));
        header.setBackground(new android.graphics.drawable.LayerDrawable(new Drawable[]{new android.graphics.drawable.ColorDrawable(C_BG), new InkUi.Halftone(mD)}));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView back = backButton();
        top.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));

        TextView titleRed = new TextView(this);
        titleRed.setText("注入");
        titleRed.setTextColor(C_RED);
        titleRed.setTextSize(30);
        titleRed.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        titleRed.setIncludeFontPadding(false);
        titleRed.setTranslationX(dp(5));
        titleRed.setTranslationY(dp(5));

        TextView title = new TextView(this);
        title.setText("注入");
        title.setTextColor(C_INK);
        title.setTextSize(30);
        title.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        title.setIncludeFontPadding(false);

        FrameLayout titleStack = new FrameLayout(this);
        titleStack.setClipChildren(false);
        titleStack.addView(titleRed);
        titleStack.addView(title);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.leftMargin = dp(8);
        top.addView(titleStack, titleLp);

        mInjectStatus = statusPill();
        top.addView(mInjectStatus);
        header.addView(top);

        View rule = new View(this);
        rule.setBackgroundColor(C_RED);
        LinearLayout.LayoutParams ruleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        ruleLp.topMargin = dp(8);
        header.addView(rule, ruleLp);

        View ruleInk = new View(this);
        ruleInk.setBackgroundColor(C_INK);
        LinearLayout.LayoutParams ruleInkLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2));
        ruleInkLp.topMargin = dp(2);
        header.addView(ruleInk, ruleInkLp);

        TextView sub = new TextView(this);
        sub.setText("全在本应用内完成，无需电脑");
        sub.setTextColor(C_MUTED);
        sub.setTextSize(11.5f);
        sub.setLetterSpacing(0.04f);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(7);
        header.addView(sub, subLp);
        return header;
    }

    private View buildPhotoPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(P_BG);
        page.setPadding(dp(16), dp(16), dp(16), dp(0));

        page.addView(buildPhotoHeader(), new LinearLayout.LayoutParams(MATCH, WRAP));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(MATCH, WRAP);
        actLp.topMargin = dp(12);
        TextView imp = uiPrimary("从相机导入照片");
        imp.setTextSize(14);
        imp.setOnClickListener(v -> pickCameraFolder());
        TextView res = uiOutline("重新选择目录");
        res.setTextSize(14);
        res.setOnClickListener(v -> resetCameraFolder());
        actions.addView(imp, new LinearLayout.LayoutParams(0, WRAP, 1.5f));
        LinearLayout.LayoutParams rsLp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        rsLp.leftMargin = dp(10);
        actions.addView(res, rsLp);
        page.addView(actions, actLp);

        FrameLayout photoBox = new FrameLayout(this);
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(MATCH, 0, 1f);
        boxLp.topMargin = dp(12);
        page.addView(photoBox, boxLp);

        mPhotoGrid = new GridView(this);
        mPhotoGrid.setNumColumns(3);
        mPhotoGrid.setHorizontalSpacing(dp(6));
        mPhotoGrid.setVerticalSpacing(dp(6));
        mPhotoGrid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        mPhotoGrid.setClipToPadding(false);
        mPhotoGrid.setVisibility(View.GONE);
        mPhotoAdapter = new PhotoAdapter();
        mPhotoGrid.setAdapter(mPhotoAdapter);
        mPhotoGrid.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < mPhotos.size()) {
                showPhotoPreview(mPhotos.get(position));
            }
        });
        photoBox.addView(mPhotoGrid, new FrameLayout.LayoutParams(MATCH, MATCH));

        LinearLayout empty = new LinearLayout(this);
        empty.setOrientation(LinearLayout.VERTICAL);
        empty.setGravity(Gravity.CENTER);
        empty.setBackground(rounded(P_CARD, 18f, 0, 0));
        TextView emptyTitle = new TextView(this);
        emptyTitle.setText("还没有照片");
        emptyTitle.setTextColor(P_TEXT);
        emptyTitle.setTextSize(16);
        emptyTitle.setGravity(Gravity.CENTER);
        emptyTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        empty.addView(emptyTitle);
        TextView emptySub = new TextView(this);
        emptySub.setText("连接相机后点「从相机导入照片」");
        emptySub.setTextColor(P_MUTED);
        emptySub.setTextSize(12);
        emptySub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams esLp = new LinearLayout.LayoutParams(WRAP, WRAP);
        esLp.topMargin = dp(8);
        empty.addView(emptySub, esLp);
        mPhotoEmpty = empty;
        photoBox.addView(empty, new FrameLayout.LayoutParams(MATCH, MATCH));

        TextView hint = new TextView(this);
        hint.setText("点按照片可预览，并保存单张到相册");
        hint.setTextColor(P_MUTED);
        hint.setTextSize(11);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(MATCH, WRAP);
        hintLp.topMargin = dp(6);
        page.addView(hint, hintLp);

        LinearLayout photoLog = buildCleanLogPanel(true);
        LinearLayout.LayoutParams plogLp = new LinearLayout.LayoutParams(MATCH, dp(118));
        plogLp.topMargin = dp(8);
        page.addView(photoLog, plogLp);
        return page;
    }

    private LinearLayout buildPhotoHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setBackgroundColor(P_BG);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("图库");
        title.setTextColor(P_TEXT);
        title.setTextSize(23);
        title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        titleRow.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1f));

        mPhotoCount = new TextView(this);
        mPhotoCount.setText("0 张");
        mPhotoCount.setTextSize(11);
        mPhotoCount.setTextColor(P_MUTED);
        mPhotoCount.setPadding(dp(9), dp(4), dp(9), dp(5));
        mPhotoCount.setBackground(rounded(P_LINE, 9f, 0, 0));
        titleRow.addView(mPhotoCount);
        header.addView(titleRow);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(MATCH, WRAP);
        srLp.topMargin = dp(8);
        header.addView(statusRow, srLp);

        mPhotoDot = new View(this);
        mPhotoDot.setBackground(oval(P_MUTED));
        statusRow.addView(mPhotoDot, new LinearLayout.LayoutParams(dp(7), dp(7)));

        mPhotoStatus = new TextView(this);
        mPhotoStatus.setText("等待连接相机");
        mPhotoStatus.setTextColor(P_MUTED);
        mPhotoStatus.setTextSize(12);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        stLp.leftMargin = dp(6);
        statusRow.addView(mPhotoStatus, stLp);

        mExportAll = new TextView(this);
        mExportAll.setText("全部导出");
        mExportAll.setTextSize(12);
        mExportAll.setTextColor(P_ACCENT);
        mExportAll.setPadding(dp(8), dp(4), 0, dp(5));
        mExportAll.setEnabled(false);
        mExportAll.setAlpha(0.35f);
        mExportAll.setOnClickListener(v -> {
            if (!mPhotos.isEmpty()) {
                exportPhotos(new ArrayList<>(mPhotos));
            }
        });
        statusRow.addView(mExportAll);
        return header;
    }

    private TextView backButton() {
        TextView back = new TextView(this);
        back.setText("◀");
        back.setTextColor(C_INK);
        back.setTextSize(15);
        back.setIncludeFontPadding(false);
        back.setGravity(Gravity.CENTER);
        InkUi.InkBox box = new InkUi.InkBox(mD);
        box.fill = 0xFFFFFFFF;
        box.shadowDp = 3.5f;
        box.radiusDp = 2f;
        back.setBackground(box);
        back.setClickable(true);
        back.setFocusable(true);
        InkUi.bounce(back);
        back.setOnClickListener(v -> showPage(PAGE_INJECT));
        return back;
    }

    private TextView statusPill() {
        TextView pill = new TextView(this);
        pill.setTextSize(10);
        pill.setLetterSpacing(0.14f);
        pill.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(11), dp(6), dp(11), dp(7));
        pill.setText("SCANNING");
        pill.setTextColor(0xFFFFFFFF);
        pill.setBackground(rounded(C_INK, 1, 0, 0));
        return pill;
    }

    private LinearLayout buildLogPanel(boolean photo) {
        LinearLayout logPanel = new LinearLayout(this);
        logPanel.setOrientation(LinearLayout.VERTICAL);
        InkUi.InkBox box = new InkUi.InkBox(mD);
        box.fill = 0xFFFFFFFF;
        box.shadowDp = 4.5f;
        logPanel.setBackground(box);
        logPanel.setPadding(0, 0, dp(7), dp(7));

        LinearLayout logHeader = new LinearLayout(this);
        logHeader.setOrientation(LinearLayout.HORIZONTAL);
        logHeader.setGravity(Gravity.CENTER_VERTICAL);
        logHeader.setPadding(dp(12), dp(9), dp(6), dp(9));

        View liveDot = new View(this);
        liveDot.setBackground(rounded(C_INK, 1, 0, 0));
        logHeader.addView(liveDot, new LinearLayout.LayoutParams(dp(7), dp(7)));

        TextView logTitle = new TextView(this);
        logTitle.setText("运行日志 / LOG");
        logTitle.setTextColor(C_INK);
        logTitle.setTextSize(10);
        logTitle.setLetterSpacing(0.1f);
        logTitle.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        LinearLayout.LayoutParams logTitleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        logTitleLp.leftMargin = dp(7);
        logHeader.addView(logTitle, logTitleLp);

        View headerSpacer = new View(this);
        logHeader.addView(headerSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView clear = new TextView(this);
        clear.setText("清空");
        clear.setTextColor(C_INK);
        clear.setTextSize(10);
        clear.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        clear.setGravity(Gravity.CENTER);
        clear.setPadding(dp(10), dp(5), dp(10), dp(6));
        clear.setBackground(rounded(0x00000000, 1, C_INK, 1));
        InkUi.bounce(clear);
        clear.setOnClickListener(v -> {
            if (mLog != null) {
                mLog.setText("");
            }
            if (mPhotoLog != null) {
                mPhotoLog.setText("");
            }
        });
        logHeader.addView(clear);

        logPanel.addView(logHeader, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View divider = new View(this);
        divider.setBackgroundColor(C_INK);
        logPanel.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1.5f))));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setPadding(dp(12), dp(8), dp(10), dp(8));

        TextView log = new TextView(this);
        log.setTextColor(C_LOG);
        log.setTextSize(10);
        log.setTypeface(Typeface.MONOSPACE);
        log.setLineSpacing(dp(2.5f), 1f);
        log.setTextIsSelectable(true);
        scroll.addView(log, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        logPanel.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (photo) {
            mPhotoLog = log;
            mPhotoLogScroll = scroll;
        } else {
            mLog = log;
            mLogScroll = scroll;
        }
        return logPanel;
    }

    private void showPage(int page) {
        mPage = page;
        if (mInjectPage != null) {
            mInjectPage.setVisibility(page == PAGE_INJECT ? View.VISIBLE : View.GONE);
        }
        if (mPhotoPage != null) {
            mPhotoPage.setVisibility(page == PAGE_PHOTO ? View.VISIBLE : View.GONE);
        }
        if (mSettingsPage != null) {
            mSettingsPage.setVisibility(page == PAGE_SETTINGS ? View.VISIBLE : View.GONE);
        }
        updateTabs();
        if (page == PAGE_PHOTO) {
            maybePromptForUsb();
        }
    }

    @Override
    public void onBackPressed() {
        if (mPage != PAGE_INJECT) {
            showPage(PAGE_INJECT);
        } else {
            super.onBackPressed();
        }
    }

    private void resetCameraFolder() {
        mSavedTree = null;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(KEY_TREE).apply();
        mPromptedForVolume = false;
        pickCameraFolder();
    }

    private TextView sectionLabel(String cn) {
        TextView label = new TextView(this);
        label.setText(cn);
        label.setTextColor(C_INK);
        label.setTextSize(10);
        label.setLetterSpacing(0.16f);
        label.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        label.setPadding(dp(9), dp(6), dp(11), dp(8));
        label.setRotation(-0.8f);
        android.graphics.drawable.GradientDrawable plate =
                new android.graphics.drawable.GradientDrawable();
        plate.setColor(0xFFFFFFFF);
        plate.setStroke(dp(2), C_INK);
        label.setBackground(plate);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        lp.topMargin = dp(4);
        label.setLayoutParams(lp);
        return label;
    }

    private TextView sectionLabelTorn(String cn, int seed) {
        TextView label = new TextView(this);
        label.setText(cn);
        label.setTextColor(0xFFFFFFFF);
        label.setTextSize(10);
        label.setLetterSpacing(0.16f);
        label.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        label.setPadding(dp(10), dp(6), dp(12), dp(8));
        label.setRotation(-1.8f);
        InkUi.TornBox plate = new InkUi.TornBox(mD);
        plate.fill = C_RED;
        plate.ink = C_INK;
        plate.borderDp = 2f;
        plate.stepDp = 6f;
        plate.depthDp = 2f;
        plate.seed = seed;
        label.setBackground(plate);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        lp.topMargin = dp(4);
        label.setLayoutParams(lp);
        return label;
    }

    private void addAction(LinearLayout parent, int number, String title,
                           String subtitle, Runnable action) {
        addTileAction(parent, String.valueOf(number),
                TILE_COLORS[(number - 1) % TILE_COLORS.length], number > 1,
                title, subtitle, action);
    }

    private void addTileAction(LinearLayout parent, String badgeText, int tileColor,
                               boolean separator, String title, String subtitle,
                               Runnable action) {
        if (separator) {
            View line = new View(this);
            line.setBackgroundColor(C_INK);
            LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
            lineLp.leftMargin = dp(58);
            lineLp.rightMargin = dp(7);
            parent.addView(line, lineLp);
        }

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(64));
        row.setPadding(dp(14), dp(11), dp(10), dp(11));
        row.setBackground(rounded(0x00000000, 0, 0, 0));
        row.setClickable(true);
        row.setFocusable(true);
        InkUi.bounce(row);
        row.setOnClickListener(v -> action.run());

        TextView badge = new TextView(this);
        badge.setText(badgeText);
        badge.setTextColor(0xFFFFFFFF);
        badge.setTextSize(13);
        badge.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(rounded(C_INK, 1, 0, 0));
        row.addView(badge, new LinearLayout.LayoutParams(dp(30), dp(30)));

        LinearLayout textBox = new LinearLayout(this);
        textBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textLp.leftMargin = dp(13);
        row.addView(textBox, textLp);

        TextView name = new TextView(this);
        name.setText(title);
        name.setTextColor(C_TEXT);
        name.setTextSize(15);
        name.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        name.setIncludeFontPadding(false);
        textBox.addView(name);

        TextView desc = new TextView(this);
        desc.setText(subtitle);
        desc.setTextColor(C_MUTED);
        desc.setTextSize(11);
        desc.setIncludeFontPadding(false);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.topMargin = dp(3);
        textBox.addView(desc, descLp);

        TextView arrow = new TextView(this);
        arrow.setText("▶");
        arrow.setTextColor(C_INK);
        arrow.setTextSize(11);
        arrow.setPadding(dp(8), 0, 0, 0);
        row.addView(arrow);

        parent.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private class PhotoAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return mPhotos.size();
        }

        @Override
        public Object getItem(int position) {
            return mPhotos.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout cell;
            Holder holder;
            if (convertView == null) {
                cell = new LinearLayout(MainActivity.this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setPadding(dp(2), dp(2), dp(2), dp(4));

                ImageView image = new ImageView(MainActivity.this);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                image.setClipToOutline(true);
                image.setBackground(rounded(P_LINE, 10, 0, 0));
                cell.addView(image, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(98)));

                TextView name = new TextView(MainActivity.this);
                name.setTextColor(P_MUTED);
                name.setTextSize(9.5f);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                name.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                nameLp.topMargin = dp(3);
                cell.addView(name, nameLp);

                holder = new Holder();
                holder.image = image;
                holder.name = name;
                cell.setTag(holder);
            } else {
                cell = (LinearLayout) convertView;
                holder = (Holder) cell.getTag();
            }

            PhotoEntry photo = mPhotos.get(position);
            holder.name.setText(photo.name);
            final String key = photo.uri.toString();
            holder.image.setTag(key);
            Bitmap cached = mThumbCache.get(key);
            if (cached != null) {
                holder.image.setBackground(rounded(0x00000000, 10, 0, 0));
                holder.image.setImageBitmap(cached);
                return cell;
            }

            holder.image.setImageDrawable(null);
            holder.image.setBackground(rounded(P_LINE, 10, 0, 0));
            mThumbExecutor.execute(() -> {
                Bitmap bitmap = decodeSampled(photo.uri, 240);
                if (bitmap == null) {
                    return;
                }
                mThumbCache.put(key, bitmap);
                runOnUiThread(() -> {
                    if (key.equals(holder.image.getTag())) {
                        holder.image.setBackground(rounded(0x00000000, 10, 0, 0));
                        holder.image.setImageBitmap(bitmap);
                    }
                });
            });
            return cell;
        }
    }

    private static class Holder {
        ImageView image;
        TextView name;
    }

    private static class PhotoEntry {
        final Uri uri;
        final String name;
        final long size;

        PhotoEntry(Uri uri, String name, long size) {
            this.uri = uri;
            this.name = name;
            this.size = size;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        maybePromptForUsb();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        mPromptedForVolume = false;
        applyIntentExtras(intent);
        maybePromptForUsb();
    }

    private void applyIntentExtras(Intent intent) {
        if (intent == null) {
            return;
        }
        String startPage = intent.getStringExtra("page");
        if ("photo".equals(startPage)) {
            showPage(PAGE_PHOTO);
        } else if ("inject".equals(startPage)) {
            showPage(PAGE_INJECT);
            if (intent.getBooleanExtra("autostart", false)) {
                mInjectPage.postDelayed(() -> startInject(false), 600);
            }
        } else if ("quit".equals(startPage)) {
            showPage(PAGE_INJECT);
            if (intent.getBooleanExtra("autostart", false)) {
                mInjectPage.postDelayed(this::startQuit, 600);
            }
        }
    }

    private void maybePromptForUsb() {
        detectUsbVolume();
        if (mUsbVolume != null) {
            boolean remembered = mSavedTree != null && hasReadPermission(mSavedTree);
            setPhotoStatus("已检测到 " + mUsbVolume.getDescription(this)
                    + (remembered ? " · 直接读取上次目录" : ""), C_GREEN, C_GREEN);
        } else if (mSavedTree != null && hasReadPermission(mSavedTree)) {
            setPhotoStatus("已记住相机目录，等待相机连接", C_MUTED, 0xFFC7C7CC);
        } else {
            setPhotoStatus("等待连接相机", C_MUTED, 0xFFC7C7CC);
        }

        if (mPage != PAGE_PHOTO || mUsbVolume == null || mPromptedForVolume) {
            return;
        }
        mPromptedForVolume = true;
        if (mSavedTree != null && hasReadPermission(mSavedTree)) {
            plog("检测到 USB 存储，点「从相机导入照片」会直接读取上次的目录。");
        } else {
            new AlertDialog.Builder(this)
                    .setTitle("检测到 USB 存储")
                    .setMessage(mUsbVolume.getDescription(this)
                            + "\n是否读取相机照片？")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("读取", (d, w) -> pickCameraFolder())
                    .show();
        }
    }

    private void setPhotoStatus(final String text, final int color, final int dotColor) {
        runOnUiThread(() -> {
            if (mPhotoStatus != null) {
                mPhotoStatus.setText(text);
                mPhotoStatus.setTextColor(P_TEXT);
            }
            if (mPhotoDot != null) {
                mPhotoDot.setBackground(oval(dotColor));
            }
        });
    }

    private void detectUsbVolume() {
        if (Build.VERSION.SDK_INT < 24) {
            return;
        }
        StorageManager sm = (StorageManager) getSystemService(Context.STORAGE_SERVICE);
        if (sm == null) {
            return;
        }
        StorageVolume best = null;
        for (StorageVolume v : sm.getStorageVolumes()) {
            if (!v.isRemovable() || v.isPrimary()) {
                continue;
            }
            if (!Environment.MEDIA_MOUNTED.equals(v.getState())) {
                continue;
            }
            String desc = v.getDescription(this);
            if (desc != null && desc.toLowerCase(Locale.US).contains("usb")) {
                best = v;
                break;
            }
            best = v;
        }
        if (best == null) {
            mUsbVolume = null;
            mPromptedForVolume = false;
            return;
        }
        mUsbVolume = best;
        plog("检测到 USB 存储: " + best.getDescription(this));
    }

    private boolean hasReadPermission(Uri uri) {
        for (UriPermission p : getContentResolver().getPersistedUriPermissions()) {
            if (p.getUri().equals(uri) && p.isReadPermission()) {
                return true;
            }
        }
        return false;
    }

    private void pickCameraFolder() {
        if (mSavedTree != null && hasReadPermission(mSavedTree)) {
            plog("使用上次的相机目录");
            scanPhotos(mSavedTree);
            return;
        }

        mPromptedForVolume = true;
        detectUsbVolume();
        if (mUsbVolume != null) {
            Intent intent = buildVolumePickerIntent(mUsbVolume);
            if (intent == null && Build.VERSION.SDK_INT >= 26
                    && mUsbVolume.getUuid() != null) {
                intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                        DocumentsContract.buildDocumentUri(
                                "com.android.externalstorage.documents",
                                mUsbVolume.getUuid() + ":DCIM"));
            }
            if (intent != null) {
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                plog("已定位到 USB 存储的 DCIM，请确认访问。");
                startActivityForResult(intent, REQ_PICK_CAMERA);
                return;
            }
            plog("无法自动定位 USB 目录，改为手动选择。");
        } else {
            plog("未检测到可用的 USB 存储，打开系统选择器手动选。");
        }

        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_PICK_CAMERA);
        } catch (Throwable t) {
            plog("!! 打不开系统文件选择器: " + t.getMessage());
        }
    }

    private Intent buildVolumePickerIntent(StorageVolume volume) {
        try {
            Intent intent;
            if (Build.VERSION.SDK_INT >= 29) {
                intent = volume.createOpenDocumentTreeIntent();
            } else if (Build.VERSION.SDK_INT >= 24) {
                intent = volume.createAccessIntent(null);
            } else {
                return null;
            }
            if (intent == null) {
                return null;
            }
            if (Build.VERSION.SDK_INT >= 26) {
                Uri initial = intent.getParcelableExtra(DocumentsContract.EXTRA_INITIAL_URI);
                if (initial != null) {
                    String docId = null;
                    try {
                        docId = DocumentsContract.getTreeDocumentId(initial);
                    } catch (Throwable ignored) {
                    }
                    if (docId == null) {
                        try {
                            docId = DocumentsContract.getDocumentId(initial);
                        } catch (Throwable ignored) {
                        }
                    }
                    if (docId == null) {
                        docId = initial.getLastPathSegment();
                    }
                    if (docId == null || docId.isEmpty()) {
                        return null;
                    }
                    if (!docId.contains(":")) {
                        docId = docId + ":DCIM";
                    } else if (docId.endsWith(":")) {
                        docId = docId + "DCIM";
                    }
                    Uri dcim = DocumentsContract.buildDocumentUri(
                            initial.getAuthority(), docId);
                    intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, dcim);
                } else if (volume.getUuid() != null) {
                    Uri dcim = DocumentsContract.buildDocumentUri(
                            "com.android.externalstorage.documents",
                            volume.getUuid() + ":DCIM");
                    intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, dcim);
                }
            }
            return intent;
        } catch (Throwable t) {
            plog("构建 USB 选择器失败: " + t.getMessage());
            return null;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_SO || requestCode == REQ_PICK_KO) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                importAsset(data.getData(), requestCode == REQ_PICK_SO);
            }
            return;
        }
        if (requestCode != REQ_PICK_CAMERA || resultCode != RESULT_OK || data == null) {
            return;
        }
        final Uri tree = data.getData();
        if (tree == null) {
            plog("!! 没有拿到存储目录");
            return;
        }
        try {
            getContentResolver().takePersistableUriPermission(
                    tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Throwable t) {
            plog("权限保留失败，本次仍可读取: " + t.getMessage());
        }
        mSavedTree = tree;
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        prefs.edit().putString(KEY_TREE, tree.toString()).apply();
        plog("已选择: " + tree);
        scanPhotos(tree);
    }

    private void scanPhotos(final Uri tree) {
        plog("---- 读取相机照片 ----");
        setPhotoStatus("正在扫描相机照片…", C_BLUE, C_BLUE);
        new Thread(() -> {
            List<PhotoEntry> found = new ArrayList<>();
            try {
                String rootId = DocumentsContract.getTreeDocumentId(tree);
                String dcimId = findChildDir(tree, rootId, "DCIM");
                if (dcimId != null) {
                    plog("找到 DCIM，开始扫描 JPEG");
                    collectPhotos(tree, dcimId, found, 0);
                } else {
                    plog("没找到 DCIM，扫描所选目录");
                    collectPhotos(tree, rootId, found, 0);
                }
                Collections.sort(found, (a, b) -> a.name.compareToIgnoreCase(b.name));
                if (found.isEmpty() && mSavedTree != null && tree.equals(mSavedTree)) {
                    mSavedTree = null;
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .remove(KEY_TREE).apply();
                    plog("上次目录里没有 JPEG，已清除；再点一次会重新定位 USB。");
                }
                final List<PhotoEntry> photos = found;
                runOnUiThread(() -> showPhotos(photos));
            } catch (Throwable t) {
                plog("!! 读取照片失败: " + t.getMessage());
            }
        }, "photo-scan").start();
    }

    private String findChildDir(Uri tree, String parentId, String wanted) {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        String[] projection = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
        };
        try (Cursor c = getContentResolver().query(children, projection, null, null, null)) {
            if (c == null) {
                return null;
            }
            while (c.moveToNext()) {
                String name = c.getString(1);
                String mime = c.getString(2);
                if (wanted.equalsIgnoreCase(name)
                        && DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    return c.getString(0);
                }
            }
        } catch (Throwable ignored) {
            // provider may not support this query
        }
        return null;
    }

    private void collectPhotos(Uri tree, String docId, List<PhotoEntry> out, int depth) {
        if (depth > 6 || out.size() >= 3000) {
            return;
        }
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        String[] projection = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
        };
        try (Cursor c = getContentResolver().query(children, projection, null, null, null)) {
            if (c == null) {
                return;
            }
            while (c.moveToNext()) {
                String id = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                long size = c.isNull(3) ? 0 : c.getLong(3);
                if (id == null || name == null) {
                    continue;
                }
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    if (!name.startsWith(".")) {
                        collectPhotos(tree, id, out, depth + 1);
                    }
                } else if (isJpeg(name, mime)) {
                    out.add(new PhotoEntry(
                            DocumentsContract.buildDocumentUriUsingTree(tree, id), name, size));
                }
                if (out.size() >= 3000) {
                    return;
                }
            }
        } catch (Throwable t) {
            plog("  跳过目录: " + t.getMessage());
        }
    }

    private boolean isJpeg(String name, String mime) {
        String lower = name.toLowerCase(Locale.US);
        return "image/jpeg".equalsIgnoreCase(mime)
                || lower.endsWith(".jpg") || lower.endsWith(".jpeg");
    }

    private void showPhotos(final List<PhotoEntry> photos) {
        mPhotos.clear();
        mPhotos.addAll(photos);
        if (mPhotoAdapter != null) {
            mPhotoAdapter.notifyDataSetChanged();
        }
        if (mPhotoCount != null) {
            mPhotoCount.setText(photos.size() + " 张");
        }
        if (mPhotoEmpty != null) {
            mPhotoEmpty.setVisibility(photos.isEmpty() ? View.VISIBLE : View.GONE);
        }
        if (mPhotoGrid != null) {
            mPhotoGrid.setVisibility(photos.isEmpty() ? View.GONE : View.VISIBLE);
        }
        if (mExportAll != null) {
            mExportAll.setEnabled(!photos.isEmpty());
            mExportAll.setAlpha(photos.isEmpty() ? 0.35f : 1f);
            mExportAll.setTextColor(P_TEXT);
        }

        if (photos.isEmpty()) {
            setPhotoStatus("没有找到 JPEG", 0xFFFF3B30, 0xFFFF3B30);
            plog("!! 没找到 JPEG。确认相机已挂载为 USB 存储，且 DCIM 里有照片。");
            return;
        }
        long total = 0;
        for (PhotoEntry p : photos) {
            total += p.size;
        }
        setPhotoStatus("已读取 " + photos.size() + " 张 · " + formatSize(total),
                C_GREEN, C_GREEN);
        plog("找到 " + photos.size() + " 张 JPEG，共 " + formatSize(total));
    }

    private void showPhotoPreview(final PhotoEntry photo) {
        FrameLayout previewBox = new FrameLayout(this);
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setBackgroundColor(0xFF000000);
        image.setClipToOutline(true);
        image.setBackground(rounded(0xFF000000, 12, 0, 0));
        previewBox.addView(image, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ProgressBar progress = new ProgressBar(this);
        FrameLayout.LayoutParams progressLp = new FrameLayout.LayoutParams(
                dp(38), dp(38), Gravity.CENTER);
        previewBox.addView(progress, progressLp);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(14), dp(16), dp(6));
        int previewHeight = (int) (getResources().getDisplayMetrics().heightPixels * 0.5f);
        box.addView(previewBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, previewHeight));

        TextView name = new TextView(this);
        name.setText(photo.name);
        name.setTextColor(P_TEXT);
        name.setTextSize(14);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nameLp.topMargin = dp(12);
        box.addView(name, nameLp);

        TextView meta = new TextView(this);
        meta.setText(formatSize(photo.size) + "  ·  保存到 Pictures/A7R3A");
        meta.setTextColor(P_MUTED);
        meta.setTextSize(12);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        metaLp.topMargin = dp(3);
        box.addView(meta, metaLp);

        AlertDialog.Builder previewBuilder = new AlertDialog.Builder(this,
                mDark ? android.R.style.Theme_Material_Dialog_Alert
                        : android.R.style.Theme_Material_Light_Dialog_Alert);
        AlertDialog dialog = previewBuilder
                .setView(box)
                .setNegativeButton("关闭", null)
                .setPositiveButton("保存到相册", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    exportPhotos(Collections.singletonList(photo));
                    dialog.dismiss();
                }));
        dialog.show();

        new Thread(() -> {
            Bitmap bitmap = decodeSampled(photo.uri, 1600);
            runOnUiThread(() -> {
                progress.setVisibility(View.GONE);
                if (bitmap != null) {
                    image.setImageBitmap(bitmap);
                } else {
                    Toast.makeText(this, "预览加载失败", Toast.LENGTH_SHORT).show();
                }
            });
        }, "photo-preview").start();
    }

    private Bitmap decodeSampled(Uri uri, int maxSize) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    return null;
                }
                BitmapFactory.decodeStream(in, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null;
            }
            int sample = 1;
            while (bounds.outWidth / sample > maxSize
                    || bounds.outHeight / sample > maxSize) {
                sample *= 2;
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    return null;
                }
                return BitmapFactory.decodeStream(in, null, options);
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private void exportPhotos(final List<PhotoEntry> photos) {
        plog("---- 开始导出 " + photos.size() + " 张 ----");
        new Thread(() -> {
            int ok = 0;
            int fail = 0;
            for (PhotoEntry p : photos) {
                try {
                    copyPhoto(p);
                    ok++;
                    if (ok % 10 == 0 || ok == photos.size()) {
                        plog("  已导出 " + ok + "/" + photos.size());
                    }
                } catch (Throwable t) {
                    fail++;
                    plog("!! " + p.name + ": " + t.getMessage());
                }
            }
            plog("[+] 导出完成：成功 " + ok + "，失败 " + fail);
            if (ok > 0) {
                setPhotoStatus("已保存 " + ok + " 张到相册", C_GREEN, C_GREEN);
            }
            final int saved = ok;
            runOnUiThread(() -> Toast.makeText(this,
                    "已保存 " + saved + " 张到 Pictures/A7R3A",
                    Toast.LENGTH_SHORT).show());
        }, "photo-export").start();
    }

    private void copyPhoto(PhotoEntry p) throws IOException {
        InputStream in = getContentResolver().openInputStream(p.uri);
        if (in == null) {
            throw new IOException("无法打开源文件");
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, p.name);
                values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                values.put(MediaStore.Images.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/A7R3A");
                values.put(MediaStore.Images.Media.IS_PENDING, 1);
                Uri outUri = getContentResolver().insert(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (outUri == null) {
                    throw new IOException("相册写入失败");
                }
                try {
                    OutputStream out = getContentResolver().openOutputStream(outUri);
                    if (out == null) {
                        throw new IOException("相册输出流为空");
                    }
                    try {
                        copyStream(in, out);
                    } finally {
                        out.close();
                    }
                } catch (Throwable t) {
                    getContentResolver().delete(outUri, null, null);
                    if (t instanceof IOException) {
                        throw (IOException) t;
                    }
                    throw new IOException(t.getMessage(), t);
                }
                values.clear();
                values.put(MediaStore.Images.Media.IS_PENDING, 0);
                getContentResolver().update(outUri, values, null, null);
            } else {
                File dir = new File(getExternalFilesDir(Environment.DIRECTORY_PICTURES),
                        "A7R3A");
                if (!dir.exists() && !dir.mkdirs()) {
                    throw new IOException("无法创建输出目录");
                }
                try (OutputStream out = new FileOutputStream(new File(dir, p.name))) {
                    copyStream(in, out);
                }
            }
        } finally {
            in.close();
        }
    }

    private void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
    }

    private String formatSize(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) {
            return String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024 * 1024));
        }
        if (bytes >= 1024L * 1024) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024));
        }
        if (bytes >= 1024L) {
            return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
        }
        return bytes + " B";
    }

    private void setStatus(final String text, final int fg, final int fill, final int stroke) {
        runOnUiThread(() -> {
            applyStatus(mStatus, text, fg, fill, stroke);
            applyStatus(mInjectStatus, text, fg, fill, stroke);
        });
    }

    private void applyStatus(TextView view, String text, int fg, int fill, int stroke) {
        if (view == null) {
            return;
        }
        int lum = (((fill >> 16) & 0xFF) * 77 + ((fill >> 8) & 0xFF) * 151
                + (fill & 0xFF) * 28) >> 8;
        boolean solid = lum < 110;
        String t = text == null ? "" : text;
        boolean hot = t.startsWith("READY") || t.contains("已连接") || t.contains("运行中");
        view.setText(text);
        view.setTextColor((solid || hot) ? 0xFFFFFFFF : C_INK);
        view.setBackground(rounded(hot ? C_RED : (solid ? C_INK : 0xFFFFFFF0),
                1, C_INK, 1.4f));
        InkUi.pop(view);
    }

    private int dp(float v) {
        return (int) (v * mD + 0.5f);
    }

    private void paintModelPill(TextView pill, String key, String name) {
        boolean on = key.equals(mModel);
        pill.setText(on ? ("● " + name) : name);
        pill.setTextColor(on ? 0xFFFFFFFF : C_TEXT);
        pill.setBackground(on
                ? rounded(C_RED, 3f, C_INK, 1.6f)
                : rounded(0x00000000, 3f, C_INK, 1.2f));
    }

    private GradientDrawable rounded(int fill, float radiusDp, int stroke, float strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) {
            g.setStroke(dp(strokeDp), stroke);
        }
        return g;
    }

    private GradientDrawable oval(int fill) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(fill);
        return g;
    }

    private Drawable ripple(int color, Drawable content) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            return new RippleDrawable(ColorStateList.valueOf(color), content, null);
        }
        return content;
    }

    @Override
    protected void onDestroy() {
        if (mThumbExecutor != null) {
            mThumbExecutor.shutdownNow();
        }
        super.onDestroy();
    }

    // ------------------------------------------------------ local python runner

    private void startInject(boolean withLut) {
        runStep(true, withLut);
    }

    private void startQuit() {
        runStep(false, false);
    }

    /**
     * 完整链路：解压运行时 -> 找相机 -> (Mass Storage 时先切 Service Mode) -> 跑 m2/quit。
     * 全程在后台线程；USB fd 由 UsbBridge 打开并清掉 FD_CLOEXEC，python 子进程直接继承。
     */
    private void runStep(boolean inject, boolean withLut) {
        if (mInjectRunning) {
            log("上一轮还没结束，等它退出再点。");
            return;
        }
        mInjectRunning = true;
        setInjectPill("准备中", C_BLUE);
        new Thread(() -> {
            UsbBridge bridge = new UsbBridge(MainActivity.this);
            try {
                PythonRuntime.ensure(MainActivity.this, this::log);

                if (!bridge.available()) {
                    log("!! 系统没有 USB 服务");
                    setInjectPill("失败", 0xFFFF3B30);
                    return;
                }
                UsbBridge.LOGGER = this::log;
                log("Sony 设备：" + (bridge.describe().isEmpty() ? "未发现" : bridge.describe()));

                UsbDevice dev = bridge.findCamera();
                if (dev == null) {
                    log("!! 没找到相机：确认 OTG 已插、相机 USB 连接设为 Mass Storage");
                    setInjectPill("未连接", 0xFFFF3B30);
                    return;
                }

                if (UsbBridge.isMsc(dev)) {
                    if (!inject) {
                        log("相机在 Mass Storage 模式，插件本来就没在跑。");
                        setInjectPill("无需退出", C_GREEN);
                        return;
                    }
                    setInjectPill("切换模式", C_BLUE);
                    int fd = bridge.open(dev, 60000);
                    if (fd < 0) {
                        log("!! 相机授权被拒绝或打开失败");
                        setInjectPill("失败", 0xFFFF3B30);
                        return;
                    }
                    log(">>> m1_switch.py（Mass Storage -> Service Mode）");
                    int rc = PythonRuntime.run(MainActivity.this, "m1_switch.py", bridge.descriptor(),
                            false, 180, this::log);
                    bridge.close();
                    if (rc != 0) {
                        log("!! 切换失败 rc=" + rc);
                        setInjectPill("失败", 0xFFFF3B30);
                        return;
                    }
                    setInjectPill("等待重枚举", C_BLUE);
                    dev = bridge.waitForService(30000);
                    if (dev == null) {
                        log("!! 相机没回到 Service Mode，拔插一次再试");
                        setInjectPill("失败", 0xFFFF3B30);
                        return;
                    }
                }

                int fd = bridge.open(dev, 60000);
                if (fd < 0) {
                    log("!! 打开 Service Mode 设备失败");
                    setInjectPill("失败", 0xFFFF3B30);
                    return;
                }
                String script = inject ? "m2_deploy.py" : "quit.py";
                setInjectPill(inject ? "注入中" : "退出中", C_BLUE);
                log(">>> " + script);
                java.util.List<String> extraArgs = new java.util.ArrayList<>();
                if (inject) {
                    // 本 APK 只支持 A7R3A，机型不再可选。
                    extraArgs.add("--model");
                    extraArgs.add("A7R3A");
                }
                int rc = PythonRuntime.run(MainActivity.this, script, bridge.descriptor(),
                        withLut, 900, this::log, extraArgs);
                bridge.close();
                if (rc == 0) {
                    setInjectPill(inject ? "注入完成" : "已退出", C_GREEN);
                    log(inject ? "[OK] 相机按 MENU -> 第 7 个标签" : "[OK] 插件已停用，菜单已还原；重启相机可彻底清除");
                } else {
                    setInjectPill("失败 rc=" + rc, 0xFFFF3B30);
                    log("!! " + script + " 退出码 " + rc);
                }
            } catch (Throwable t) {
                log("!! " + t);
                setInjectPill("异常", 0xFFFF3B30);
            } finally {
                bridge.close();
                mInjectRunning = false;
            }
        }, "a7r3-inject").start();
    }

    // ------------------------------------------------------ SO / KO source

    private TextView assetButton(String text, Runnable onClick) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(11.5f);
        b.setTextColor(C_INK);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(4), dp(7), dp(4), dp(8));
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setBackground(rounded(0x00000000, 3f, C_INK, 1.2f));
        b.setClickable(true);
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    private void paintAssetPills() {
        if (mAssetPills == null) {
            return;
        }
        final String[] keys = {"builtin", "github", "local"};
        final String[] names = {"内置", "GitHub", "本地"};
        for (int i = 0; i < mAssetPills.length && i < keys.length; i++) {
            boolean on = keys[i].equals(mAssetSource);
            mAssetPills[i].setText(on ? ("● " + names[i]) : names[i]);
            mAssetPills[i].setTextColor(on ? 0xFFFFFFFF : C_TEXT);
            mAssetPills[i].setBackground(on ? rounded(C_RED, 3f, C_INK, 1.6f)
                    : rounded(0x00000000, 3f, C_INK, 1.2f));
        }
    }

    private void setAssetSource(String key) {
        mAssetSource = key;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_ASSET_SOURCE, key).apply();
        paintAssetPills();
    }

    private void onAssetSourcePicked(String key) {
        if ("builtin".equals(key)) {
            resetAssets();
            return;
        }
        setAssetSource(key);
        if ("github".equals(key)) {
            startGithubSync();
        } else {
            pickAsset(true);
        }
    }

    private void resetAssets() {
        AssetStore.clear(this);
        setAssetSource("builtin");
        refreshAssetStatus();
        log("[*] SO / KO 已切回内置（随 APK 打包）");
    }

    private void refreshAssetStatus() {
        if (mAssetStatus != null) {
            mAssetStatus.setText(AssetStore.describe(this));
        }
    }

    private void startGithubSync() {
        if (mInjectRunning) {
            log("注入进行中，稍后再同步。");
            return;
        }
        setInjectPill("同步中", C_BLUE);
        if (mAssetStatus != null) {
            mAssetStatus.setText("正在从 GitHub 同步最新 SO / KO…");
        }
        new Thread(() -> {
            try {
                final String tag = AssetStore.syncFromGitHub(MainActivity.this, this::log);
                runOnUiThread(() -> {
                    setAssetSource("github");
                    refreshAssetStatus();
                    setInjectPill("就绪", C_GREEN);
                    log("[+] SO / KO 已同步: " + tag + " · "
                            + AssetStore.describe(MainActivity.this));
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    refreshAssetStatus();
                    setInjectPill("同步失败", 0xFFFF3B30);
                    log("!! GitHub 同步失败: " + t);
                });
            }
        }, "a7r3-gh-sync").start();
    }

    private void pickAsset(boolean isSo) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, isSo ? REQ_PICK_SO : REQ_PICK_KO);
        } catch (Throwable t) {
            log("!! 打不开文件选择器: " + t);
        }
    }

    private void importAsset(Uri uri, boolean isSo) {
        if (mAssetStatus != null) {
            mAssetStatus.setText("正在导入…");
        }
        new Thread(() -> {
            try {
                AssetStore.importUri(MainActivity.this, uri, isSo, this::log);
                runOnUiThread(() -> {
                    setAssetSource("local");
                    refreshAssetStatus();
                    log("[+] 当前 SO / KO：" + AssetStore.describe(MainActivity.this));
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    refreshAssetStatus();
                    log("!! 导入失败: " + t);
                });
            }
        }, "a7r3-asset").start();
    }

    private void setInjectPill(String text, int color) {
        runOnUiThread(() -> applyStatus(mInjectStatus, text, color,
                (color & 0x00FFFFFF) | 0x1A000000, 0));
    }
    private void log(final String s) {
        Log.i(TAG, s);
        runOnUiThread(() -> appendLog(mLog, mLogScroll, s, logColor(s)));
    }

    private void plog(final String s) {
        Log.i(TAG, s);
        runOnUiThread(() -> appendLog(mPhotoLog, mPhotoLogScroll, s, logColor(s)));
    }

    private int logColor(String s) {
        String t = s.trim();
        if (t.startsWith("!!") || t.contains("FAIL") || t.contains("失败")) {
            return mDark ? 0xFFFF7B72 : 0xFFFF3B30;
        }
        if (t.startsWith("[+]") || t.contains("PASS") || t.startsWith("OK")) {
            return mDark ? 0xFF6FD08C : 0xFF1F9D55;
        }
        if (t.startsWith("----") || t.startsWith("===") || t.startsWith("---")) {
            return mDark ? 0xFFFFB74D : 0xFFFF9500;
        }
        return P_LOG_TEXT;
    }

    private void appendLog(TextView view, ScrollView scroll, String text, int color) {
        if (view == null) {
            return;
        }
        SpannableString line = new SpannableString(text + "\n");
        line.setSpan(new ForegroundColorSpan(color), 0, line.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        view.append(line);
        if (scroll != null) {
            scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        }
    }
}
