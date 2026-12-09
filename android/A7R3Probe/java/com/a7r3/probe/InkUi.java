package com.a7r3a.injector;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

/**
 * Comic-book primitives: ink panels with a hard offset shadow, halftone paper,
 * press-bounce feedback and page transitions. Everything is drawn as flat black
 * on paper white - no gradients, no rounded blur, no colour.
 *
 * A single stolen-accent red is allowed, Persona 5 style: slanted panels,
 * diagonal hatching and four-point stars.
 */
final class InkUi {

    static final int INK = 0xFF121212;
    static final int PAPER = 0xFFF6F4EC;
    static final int CARD = 0xFFFFFFFF;
    /** Persona 5 violet, the only chromatic ink in the whole sheet. */
    static final int RED = 0xFF5C1A82;
    /** Persona 3 midnight blue: structure, shadows, star dust. */
    static final int P3 = 0xFF1B2A6B;

    private InkUi() {
    }

    /** Sparse blue star dust, the Dark Hour layer over the paper. */
    static final class Starry extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        int color = 0x2A1B2A6B;
        float cellDp = 26f;

        Starry(float density) {
            this.density = density;
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float cell = cellDp * density;
            p.setColor(color);
            p.setStyle(Paint.Style.FILL);
            int row = 0;
            for (float y = b.top; y < b.bottom; y += cell, row++) {
                int col = 0;
                for (float x = b.left; x < b.right; x += cell, col++) {
                    int h = (row * 73856093) ^ (col * 19349663) ^ 0x5DEECE66;
                    if ((h & 7) != 0) {
                        continue;
                    }
                    float px = x + (((h >> 3) & 15) / 15f) * cell;
                    float py = y + (((h >> 7) & 15) / 15f) * cell;
                    float r = ((((h >> 11) & 3) + 1) * 0.5f) * density;
                    c.drawCircle(px, py, r, p);
                }
            }
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** Crescent moon, cut out with a difference op. */
    static final class Moon extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path full = new Path();
        private final Path bite = new Path();
        int color = INK;

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float r = Math.min(b.width(), b.height()) / 2f;
            float cx = b.centerX();
            float cy = b.centerY();
            full.reset();
            full.addCircle(cx, cy, r, Path.Direction.CW);
            bite.reset();
            bite.addCircle(cx + r * 0.62f, cy - r * 0.44f, r * 0.86f, Path.Direction.CW);
            if (android.os.Build.VERSION.SDK_INT >= 19) {
                full.op(bite, Path.Op.DIFFERENCE);
            }
            p.setStyle(Paint.Style.FILL);
            p.setColor(color);
            c.drawPath(full, p);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** Parallelogram panel with a hard offset shadow - the P5 slant. */
    static final class SlantBox extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path body = new Path();
        private final Path shade = new Path();
        private final float density;
        int fill = INK;
        int ink = INK;
        int borderColor = INK;
        float slantDp = 9f;
        float shadowDp = 5f;
        float borderDp = 2.2f;

        SlantBox(float density) {
            this.density = density;
            p.setStrokeJoin(Paint.Join.MITER);
        }

        private void shape(Path out, Rect b, float dx, float dy, float inset) {
            float s = slantDp * density;
            float topIn = Math.max(0f, s);
            float botIn = Math.max(0f, -s);
            float l = b.left;
            float t = b.top;
            float r = b.right - inset;
            float bo = b.bottom - inset;
            out.reset();
            out.moveTo(l + topIn + dx, t + dy);
            out.lineTo(r - botIn + dx, t + dy);
            out.lineTo(r - topIn + dx, bo + dy);
            out.lineTo(l + botIn + dx, bo + dy);
            out.close();
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float off = shadowDp * density;
            if (off > 0f) {
                shape(shade, b, off, off, off);
                p.setStyle(Paint.Style.FILL);
                p.setColor(ink);
                c.drawPath(shade, p);
            }
            shape(body, b, 0f, 0f, off);
            p.setStyle(Paint.Style.FILL);
            p.setColor(fill);
            c.drawPath(body, p);
            if (borderDp > 0f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(borderDp * density);
                p.setColor(borderColor);
                c.drawPath(body, p);
            }
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }
    }

    /** Radiating speed lines from the top-right corner. */
    static final class SpeedLines extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        int color = 0x2A121212;
        int count = 26;
        float spreadDeg = 62f;
        float startDeg = -98f;

        SpeedLines(float density) {
            this.density = density;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.3f * density);
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            c.save();
            c.clipRect(b);
            p.setColor(color);
            float cx = b.right;
            float cy = b.top;
            float len = (float) Math.hypot(b.width(), b.height());
            for (int i = 0; i < count; i++) {
                float deg = startDeg + spreadDeg * i / (count - 1f);
                double rad = Math.toRadians(deg);
                float x2 = cx + (float) (Math.cos(rad) * len);
                float y2 = cy + (float) (Math.sin(rad) * len);
                c.drawLine(cx, cy, x2, y2, p);
            }
            c.restore();
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** 45-degree hatching, laid under or over the halftone. */
    static final class Stripes extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        float spacingDp = 8.5f;
        float widthDp = 2.2f;
        int color = 0x20121212;
        float angle = 45f;

        Stripes(float density) {
            this.density = density;
            p.setStyle(Paint.Style.STROKE);
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            c.save();
            c.clipRect(b);
            p.setColor(color);
            p.setStrokeWidth(widthDp * density);
            float sp = spacingDp * density;
            float len = b.width() + b.height();
            c.rotate(angle, b.centerX(), b.centerY());
            for (float x = b.centerX() - len; x < b.centerX() + len; x += sp) {
                c.drawLine(x, b.centerY() - len, x, b.centerY() + len, p);
            }
            c.restore();
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** A scatter of hand-cut paper shards: the collage bed every panel sits on. */
    static final class Shards extends Drawable {
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint lineP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float density;
        int seed = 7;
        int count = 8;
        int[] colors = {0xFFFFFFFF, PAPER, RED, PAPER, 0xFFDCD5C6, 0xFFFFFFFF, RED};
        int borderColor = INK;
        float borderDp = 1.8f;
        float minSizeDp = 22f;
        float maxSizeDp = 54f;
        float spread = 1.0f;

        Shards(float density) {
            this.density = density;
            lineP.setStyle(Paint.Style.STROKE);
            lineP.setStrokeJoin(Paint.Join.MITER);
            lineP.setStrokeMiter(8f);
        }

        private float hash(int i, int salt) {
            int h = seed * 374761393 + i * 668265263 + salt * 1274126177;
            h = (h ^ (h >>> 13)) * 1274126177;
            return ((h ^ (h >>> 16)) & 0x7fffffff) / (float) 0x7fffffff;
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float w = b.width(), h = b.height();
            int save = c.save();
            c.clipRect(b);
            for (int i = 0; i < count; i++) {
                float cx = b.left + hash(i, 1) * w;
                float cy = b.top + hash(i, 2) * h;
                float size = (minSizeDp + hash(i, 3) * (maxSizeDp - minSizeDp)) * density;
                int n = 4 + (int) (hash(i, 4) * 4f);
                float sx = 0.62f + hash(i, 40) * 1.05f;
                float sy = 0.62f + hash(i, 41) * 1.05f;
                path.reset();
                for (int k = 0; k < n; k++) {
                    double a = -Math.PI / 2 + 2 * Math.PI * k / n
                            + (hash(i, k + 20) - 0.5) * 0.72;
                    float r = size * (0.46f + hash(i, k + 30) * 0.94f) * spread;
                    float px = cx + (float) Math.cos(a) * r * sx;
                    float py = cy + (float) Math.sin(a) * r * sy * 0.88f;
                    if (k == 0) {
                        path.moveTo(px, py);
                    } else {
                        path.lineTo(px, py);
                    }
                }
                path.close();
                fillP.setColor(colors[(int) (hash(i, 5) * colors.length) % colors.length]);
                c.drawPath(path, fillP);
                lineP.setColor(borderColor);
                lineP.setStrokeWidth(borderDp * density);
                c.drawPath(path, lineP);
            }
            c.restoreToCount(save);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** Persona-5 signature star: hard five-point outline with a thick violet rim
     *  and a translucent violet core, exactly like the sticker stars in the refs. */
    static final class P5Star extends Drawable {
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint lineP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float density;
        int rim = RED;
        int core = 0x775C1A82;
        float rimDp = 7f;
        float innerRatio = 0.44f;

        P5Star(float density) {
            this.density = density;
            lineP.setStyle(Paint.Style.STROKE);
            lineP.setStrokeJoin(Paint.Join.MITER);
            lineP.setStrokeMiter(10f);
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float cx = b.centerX();
            float cy = b.centerY();
            float half = rimDp * density * 0.5f;
            float r = Math.min(b.width(), b.height()) / 2f - half;
            path.reset();
            for (int i = 0; i < 10; i++) {
                double a = -Math.PI / 2 + Math.PI * i / 5;
                float rr = (i % 2 == 0) ? r : r * innerRatio;
                float px = cx + (float) Math.cos(a) * rr;
                float py = cy + (float) Math.sin(a) * rr;
                if (i == 0) {
                    path.moveTo(px, py);
                } else {
                    path.lineTo(px, py);
                }
            }
            path.close();
            fillP.setStyle(Paint.Style.FILL);
            fillP.setColor(core);
            c.drawPath(path, fillP);
            lineP.setColor(rim);
            lineP.setStrokeWidth(rimDp * density);
            c.drawPath(path, lineP);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** A long translucent violet wedge, the speed-shard from the reference frames. */
    static final class Wedge extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        int color = 0x555C1A82;
        int edge = 0x005C1A82;
        float edgeDp = 0f;

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            path.reset();
            path.moveTo(b.left, b.bottom);
            path.lineTo(b.left + w * 0.72f, b.top);
            path.lineTo(b.left + w, b.top);
            path.lineTo(b.left + w * 0.34f, b.bottom);
            path.close();
            p.setStyle(Paint.Style.FILL);
            p.setColor(color);
            c.drawPath(path, p);
            if (edgeDp > 0) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(edgeDp * 3f);
                p.setColor(edge);
                c.drawPath(path, p);
            }
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** Paper-white sawtooth that bites up into the panel above it. */
    static final class TornEdge extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float density;
        private final int fill;
        float teethDp = 15f;
        float depthDp = 9f;

        TornEdge(float density, int fill) {
            this.density = density;
            this.fill = fill;
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float tw = teethDp * density;
            float dep = depthDp * density;
            path.reset();
            path.moveTo(b.left, b.bottom);
            path.lineTo(b.left, b.bottom - dep);
            float x = b.left;
            boolean up = true;
            while (x < b.right) {
                x += tw;
                path.lineTo(x, up ? b.bottom : b.bottom - dep);
                up = !up;
            }
            path.lineTo(b.right, b.bottom);
            path.close();
            p.setStyle(Paint.Style.FILL);
            p.setColor(fill);
            c.drawPath(path, p);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * Torn-paper panel: a closed polygon whose twelve vertices sit on the
     * rectangle but are pushed around by a fixed per-seed jitter, so no two
     * panels share the same silhouette. Cut-out sticker look, P5 collage.
     */
    static final class JaggedBox extends Drawable {
        private static final float[][] OUTLINE = {
                {0.00f, 0.00f, 1.00f},
                {0.09f, 0.00f, 0.34f}, {0.16f, 0.00f, 1.55f}, {0.34f, 0.00f, 0.30f},
                {0.42f, 0.00f, 1.80f}, {0.61f, 0.00f, 0.42f}, {0.70f, 0.00f, 0.28f},
                {0.88f, 0.00f, 1.35f},
                {1.00f, 0.00f, 1.00f},
                {1.00f, 0.07f, 0.38f}, {1.00f, 0.18f, 1.70f}, {1.00f, 0.27f, 0.28f},
                {1.00f, 0.49f, 1.90f}, {1.00f, 0.58f, 0.34f}, {1.00f, 0.78f, 0.30f},
                {1.00f, 0.89f, 1.45f},
                {1.00f, 1.00f, 1.00f},
                {0.92f, 1.00f, 0.42f}, {0.84f, 1.00f, 1.75f}, {0.66f, 1.00f, 0.28f},
                {0.55f, 1.00f, 1.60f}, {0.37f, 1.00f, 0.36f}, {0.26f, 1.00f, 0.30f},
                {0.08f, 1.00f, 1.85f},
                {0.00f, 1.00f, 1.00f},
                {0.00f, 0.93f, 0.40f}, {0.00f, 0.81f, 1.65f}, {0.00f, 0.62f, 0.30f},
                {0.00f, 0.51f, 1.50f}, {0.00f, 0.32f, 0.34f}, {0.00f, 0.21f, 0.28f},
                {0.00f, 0.06f, 1.80f}
        };
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path body = new Path();
        private final Path shade = new Path();
        private final float density;
        int fill = CARD;
        int borderColor = INK;
        int shadowColor = INK;
        int accentColor = 0;
        float accentDp = 0f;
        float borderDp = 3f;
        float shadowDp = 5f;
        float jitterDp = 3.6f;
        int seed = 11;
        boolean pressed;
        int normalFill;
        float normalShadow;

        JaggedBox(float density) {
            this.density = density;
            p.setStrokeJoin(Paint.Join.MITER);
            p.setStrokeMiter(12f);
        }

        private static float hash(int i, int seed, int axis) {
            int n = i * 374761393 + seed * 668265263 + axis * 32987;
            n = (n ^ (n >>> 13)) * 1274126177;
            n = n ^ (n >>> 16);
            return (n & 0xFFFF) / 65535f;
        }

        private void build(Path out, Rect b, float dx, float dy, float inset) {
            float l = b.left + inset * 0.5f;
            float t = b.top + inset * 0.5f;
            float r = b.right - inset * 0.5f;
            float bo = b.bottom - inset * 0.5f;
            float w = r - l;
            float h = bo - t;
            float j = Math.min(jitterDp * density, Math.min(w, h) * 0.11f);
            out.reset();
            for (int i = 0; i < OUTLINE.length; i++) {
                float wgt = OUTLINE[i][2];
                float ux = OUTLINE[i][0] < 0.5f ? -1f : 1f;
                float uy = OUTLINE[i][1] < 0.5f ? -1f : 1f;
                float ox = ux * (hash(i, seed, 1) * 1.75f - 0.22f) * j * wgt;
                float oy = uy * (hash(i, seed, 2) * 1.75f - 0.22f) * j * wgt;
                float x = l + OUTLINE[i][0] * w + ox + dx;
                float y = t + OUTLINE[i][1] * h + oy + dy;
                if (i == 0) {
                    out.moveTo(x, y);
                } else {
                    out.lineTo(x, y);
                }
            }
            out.close();
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float off = shadowDp * density;
            if (off > 0f) {
                build(shade, b, off, off, off);
                p.setStyle(Paint.Style.FILL);
                p.setColor(shadowColor);
                c.drawPath(shade, p);
            }
            build(body, b, 0f, 0f, off);
            p.setStyle(Paint.Style.FILL);
            p.setColor(fill);
            c.drawPath(body, p);

            if (accentDp > 0f && accentColor != 0) {
                c.save();
                c.clipPath(body);
                p.setStyle(Paint.Style.FILL);
                p.setColor(accentColor);
                c.drawRect(b.left, b.top, b.left + accentDp * density, b.bottom, p);
                c.restore();
            }

            if (borderDp > 0f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(borderDp * density);
                p.setColor(borderColor);
                c.drawPath(body, p);
            }
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }
    }

    /**
     * Hand-cut star with an uneven number of spikes - each arm a slightly
     * different length, so it reads as scissor work rather than geometry.
     */
    static final class SpikeStar extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float density;
        int color = 0xFFFFFFFF;
        int borderColor = INK;
        float borderDp = 2.2f;
        int points = 9;
        float innerRatio = 0.44f;
        float wobble = 0.22f;
        int seed = 5;

        SpikeStar(float density) {
            this.density = density;
            p.setStrokeJoin(Paint.Join.MITER);
            p.setStrokeMiter(10f);
        }

        private float hash(int i) {
            int n = (i * 1103515245 + seed * 12345) ^ 0x5DEECE66;
            n = (n ^ (n >>> 15)) * 0x2C1B3C6D;
            n = n ^ (n >>> 12);
            return (n & 0xFFFF) / 65535f;
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float cx = b.centerX();
            float cy = b.centerY();
            float r = Math.min(b.width(), b.height()) / 2f;
            int n = points * 2;
            path.reset();
            for (int i = 0; i < n; i++) {
                double a = -Math.PI / 2 + Math.PI * i / points;
                boolean outer = (i % 2) == 0;
                float h = hash(i);
                float rr = outer
                        ? r * (1f - wobble * 0.5f + h * wobble)
                        : r * innerRatio * (0.86f + h * 0.28f);
                float x = cx + (float) (Math.cos(a) * rr);
                float y = cy + (float) (Math.sin(a) * rr);
                if (i == 0) {
                    path.moveTo(x, y);
                } else {
                    path.lineTo(x, y);
                }
            }
            path.close();
            p.setStyle(Paint.Style.FILL);
            p.setColor(color);
            c.drawPath(path, p);
            if (borderDp > 0f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(borderDp * density);
                p.setColor(borderColor);
                c.drawPath(path, p);
            }
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** Four-point spark, the little punctuation mark of the style. */
    static final class Star extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        int color = RED;

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float cx = b.centerX();
            float cy = b.centerY();
            float r = Math.min(b.width(), b.height()) / 2f;
            float w = r * 0.26f;
            path.reset();
            path.moveTo(cx, cy - r);
            path.lineTo(cx + w, cy - w);
            path.lineTo(cx + r, cy);
            path.lineTo(cx + w, cy + w);
            path.lineTo(cx, cy + r);
            path.lineTo(cx - w, cy + w);
            path.lineTo(cx - r, cy);
            path.lineTo(cx - w, cy - w);
            path.close();
            p.setStyle(Paint.Style.FILL);
            p.setColor(color);
            c.drawPath(path, p);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** White panel, heavy black border, solid black shadow offset to bottom-right. */
    static final class InkBox extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF body = new RectF();
        private final RectF shade = new RectF();
        private final float density;
        int fill = CARD;
        int ink = INK;
        int shadowColor = INK;
        int accentColor = 0;
        float accentDp = 0f;
        float borderDp = 2.4f;
        float shadowDp = 5f;
        float radiusDp = 3f;
        boolean shadow = true;
        boolean pressed;
        int normalFill;
        float normalShadow;

        InkBox(float density) {
            this.density = density;
            p.setStrokeJoin(Paint.Join.MITER);
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float bw = borderDp * density;
            float off = shadow ? shadowDp * density : 0f;
            float rad = radiusDp * density;

            if (off > 0f) {
                shade.set(b.left + off, b.top + off, b.right, b.bottom);
                p.setStyle(Paint.Style.FILL);
                p.setColor(shadowColor);
                c.drawRoundRect(shade, rad, rad, p);
            }

            body.set(b.left, b.top, b.right - off, b.bottom - off);
            p.setStyle(Paint.Style.FILL);
            p.setColor(fill);
            c.drawRoundRect(body, rad, rad, p);

            if (accentDp > 0f && accentColor != 0) {
                float aw = accentDp * density;
                p.setStyle(Paint.Style.FILL);
                p.setColor(accentColor);
                c.drawRect(body.left + bw * 0.5f, body.top + bw * 0.5f,
                        body.left + bw * 0.5f + aw, body.bottom - bw * 0.5f, p);
            }

            if (bw > 0f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(bw);
                p.setColor(ink);
                c.drawRoundRect(body, rad, rad, p);
            }
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }
    }

    /** Flat halftone dot field, used as the paper texture behind headers. */
    static final class Halftone extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        float spacingDp = 5.2f;
        float radiusDp = 1.05f;
        int color = 0x1A121212;

        Halftone(float density) {
            this.density = density;
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            p.setColor(color);
            p.setStyle(Paint.Style.FILL);
            float sp = spacingDp * density;
            float rad = radiusDp * density;
            int row = 0;
            for (float y = b.top; y <= b.bottom + sp; y += sp * 0.86f, row++) {
                float x0 = b.left + (((row & 1) == 0) ? 0f : sp * 0.5f);
                for (float x = x0; x <= b.right + sp; x += sp) {
                    c.drawCircle(x, y, rad, p);
                }
            }
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * Torn-paper panel: even sawtooth teeth with noisy depth, filled and stroked
     * so the edge still reads as a continuous sheet rather than broken lines.
     */
    static final class TornBox extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float density;
        int fill = 0xFFFCFAF3;
        int ink = INK;
        float borderDp = 3f;
        float stepDp = 9f;
        float depthDp = 5f;
        int seed = 5;

        TornBox(float density) {
            this.density = density;
            p.setStrokeJoin(Paint.Join.MITER);
            p.setStrokeMiter(8f);
        }

        private float n(int i) {
            int h = i * 374761393 + seed * 668265263;
            h = (h ^ (h >>> 13)) * 1274126177;
            h = h ^ (h >>> 16);
            return 0.18f + ((h & 0xFFFF) / 65535f) * 0.82f;
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float st = stepDp * density;
            float dep = depthDp * density;
            path.reset();
            int i = 0;
            path.moveTo(b.left + n(i) * dep, b.top + n(i++) * dep);
            for (float x = b.left + st; x < b.right - st * 0.4f; x += st) {
                path.lineTo(x, b.top + n(i++) * dep);
            }
            path.lineTo(b.right - n(i) * dep, b.top + n(i++) * dep);
            for (float y = b.top + st; y < b.bottom - st * 0.4f; y += st) {
                path.lineTo(b.right - n(i++) * dep, y);
            }
            path.lineTo(b.right - n(i) * dep, b.bottom - n(i++) * dep);
            for (float x = b.right - st; x > b.left + st * 0.4f; x -= st) {
                path.lineTo(x, b.bottom - n(i++) * dep);
            }
            path.lineTo(b.left + n(i) * dep, b.bottom - n(i++) * dep);
            for (float y = b.bottom - st; y > b.top + st * 0.4f; y -= st) {
                path.lineTo(b.left + n(i++) * dep, y);
            }
            path.lineTo(b.left + n(i) * dep, b.top + n(i++) * dep);
            path.close();

            p.setStyle(Paint.Style.FILL);
            p.setColor(fill);
            c.drawPath(path, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(borderDp * density);
            p.setColor(ink);
            c.drawPath(path, p);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** Dashed panel outline, used for empty slots so they read as "to be filled". */
    static final class DashedBox extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        int ink = INK;
        float dashDp = 7f;
        float gapDp = 5f;
        float widthDp = 1.8f;

        DashedBox(float density) {
            this.density = density;
            p.setStyle(Paint.Style.STROKE);
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float w = widthDp * density;
            p.setColor(ink);
            p.setStrokeWidth(w);
            p.setPathEffect(new android.graphics.DashPathEffect(
                    new float[]{dashDp * density, gapDp * density}, 0f));
            c.drawRect(b.left + w, b.top + w, b.right - w, b.bottom - w, p);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** Expand or collapse a block by animating its height; the arrow flips with it. */
    static void collapse(final View v, final boolean show, final android.widget.TextView arrow) {
        if (v == null) return;
        v.animate().cancel();
        final ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (show) {
            v.setVisibility(View.VISIBLE);
            int parentW = 0;
            if (v.getParent() instanceof View) {
                parentW = ((View) v.getParent()).getWidth();
            }
            v.measure(View.MeasureSpec.makeMeasureSpec(parentW, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            final int target = Math.max(v.getMeasuredHeight(), 1);
            lp.height = 0;
            v.setLayoutParams(lp);
            v.setAlpha(0f);
            ValueAnimator a = ValueAnimator.ofInt(0, target);
            a.setDuration(210);
            a.setInterpolator(new DecelerateInterpolator());
            a.addUpdateListener(an -> {
                lp.height = (int) an.getAnimatedValue();
                v.setLayoutParams(lp);
            });
            a.start();
            v.animate().alpha(1f).setDuration(160).start();
            if (arrow != null) arrow.setText("▲");
        } else {
            final int from = Math.max(v.getHeight(), 1);
            v.animate().alpha(0f).setDuration(110).start();
            ValueAnimator a = ValueAnimator.ofInt(from, 0);
            a.setDuration(170);
            a.setInterpolator(new DecelerateInterpolator());
            a.addUpdateListener(an -> {
                lp.height = (int) an.getAnimatedValue();
                v.setLayoutParams(lp);
            });
            a.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                    v.setLayoutParams(lp);
                    v.setVisibility(View.GONE);
                    v.setAlpha(1f);
                }
            });
            a.start();
            if (arrow != null) arrow.setText("▼");
        }
    }

    /**
     * Rubber-band feedback: the view squashes inward on touch-down and springs
     * back overshooting on release. Return false so the click listener still runs.
     */
    static void bounce(final View v) {
        final float d = v.getResources().getDisplayMetrics().density;
        final float restRot = v.getRotation();
        v.setOnTouchListener((view, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    press(view, true);
                    view.animate().cancel();
                    view.animate()
                            .scaleX(0.972f).scaleY(0.972f)
                            .rotation(restRot * 0.25f)
                            .setDuration(85)
                            .setInterpolator(new DecelerateInterpolator())
                            .start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    press(view, false);
                    view.animate().cancel();
                    view.animate()
                            .scaleX(1f).scaleY(1f).rotation(restRot)
                            .setDuration(300)
                            .setInterpolator(new OvershootInterpolator(2.2f))
                            .start();
                    break;
                default:
                    break;
            }
            return false;
        });
    }

    /** Flatten the panel and kill its shadow while the finger is down. */
    private static void press(View v, boolean down) {
        Drawable bg = v.getBackground();
        if (bg instanceof InkBox) {
            InkBox b = (InkBox) bg;
            if (down) {
                if (!b.pressed) {
                    b.pressed = true;
                    b.normalFill = b.fill;
                    b.normalShadow = b.shadowDp;
                }
                b.fill = 0xFFDDD7C8;
                b.shadowDp = 1f;
            } else if (b.pressed) {
                b.fill = b.normalFill;
                b.shadowDp = b.normalShadow;
                b.pressed = false;
            }
            b.invalidateSelf();
        } else if (bg instanceof JaggedBox) {
            JaggedBox b = (JaggedBox) bg;
            if (down) {
                if (!b.pressed) {
                    b.pressed = true;
                    b.normalFill = b.fill;
                    b.normalShadow = b.shadowDp;
                }
                b.fill = 0xFFFFFFFF;
                b.shadowDp = 2.4f;
            } else if (b.pressed) {
                b.fill = b.normalFill;
                b.shadowDp = b.normalShadow;
                b.pressed = false;
            }
            b.invalidateSelf();
        }
    }

    /** Old page shrinks away, new page rises into place. */
    static void swapPage(View out, View in) {
        if (out != null && out.getVisibility() == View.VISIBLE) {
            final View o = out;
            o.animate().cancel();
            o.animate()
                    .alpha(0f).scaleX(0.975f).scaleY(0.975f)
                    .setDuration(150)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(() -> {
                        o.setVisibility(View.GONE);
                        o.setAlpha(1f);
                        o.setScaleX(1f);
                        o.setScaleY(1f);
                    })
                    .start();
        }
        if (in != null) {
            final float d = in.getResources().getDisplayMetrics().density;
            in.animate().cancel();
            in.setVisibility(View.VISIBLE);
            in.setAlpha(0f);
            in.setTranslationY(30f * d);
            in.animate()
                    .alpha(1f).translationY(0f)
                    .setDuration(320)
                    .setInterpolator(new DecelerateInterpolator(1.7f))
                    .start();
        }
    }

    /** Children rise in one after another, comic-panel style. */
    static void staggerIn(ViewGroup container, long baseDelay) {
        final float d = container.getResources().getDisplayMetrics().density;
        for (int i = 0; i < container.getChildCount(); i++) {
            View c = container.getChildAt(i);
            c.animate().cancel();
            c.setAlpha(0f);
            c.setTranslationY(26f * d);
            c.animate()
                    .alpha(1f).translationY(0f)
                    .setStartDelay(baseDelay + i * 55L)
                    .setDuration(340)
                    .setInterpolator(new OvershootInterpolator(1.15f))
                    .start();
        }
    }

    /** Small pop used when a status pill changes text. */
    static void pop(View v) {
        v.animate().cancel();
        v.setScaleX(1f);
        v.setScaleY(1f);
        v.animate()
                .scaleX(1.12f).scaleY(1.12f)
                .setDuration(110)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> v.animate()
                        .scaleX(1f).scaleY(1f)
                        .setDuration(260)
                        .setInterpolator(new OvershootInterpolator(3f))
                        .start())
                .start();
    }
}
