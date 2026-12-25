package io.github.panda35064.edifierpods;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * High-resolution transparent-background fallback artwork renderer for Edifier
 * over-ear headphones (e.g. Fit900NB Turbo, WH950NB) and TWS earbuds/case.
 * Uses ColorOS 17 Living Flow cyan-sapphire subtle sheen with Edifier's 3-bar accent.
 */
public final class EdifierArtworkFallback {
    private EdifierArtworkFallback() {
    }

    public static Bitmap createFallbackBitmap(String modelName, int colorCode, int sizePx) {
        int size = Math.max(128, Math.min(1024, sizePx));
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Palette pal = resolvePalette(colorCode);
        if (EdifierDeviceDetector.isEdifierOverEarModel(modelName)) {
            drawOverEar(canvas, size, pal);
        } else {
            drawEarbudsAndCase(canvas, size, pal);
        }
        return bmp;
    }

    private static final class Palette {
        final int bodyLight;
        final int bodyDark;
        final int accent;
        final int pad;
        final int shadowAlpha;

        Palette(int bodyLight, int bodyDark, int accent, int pad, int shadowAlpha) {
            this.bodyLight = bodyLight;
            this.bodyDark = bodyDark;
            this.accent = accent;
            this.pad = pad;
            this.shadowAlpha = shadowAlpha;
        }
    }

    private static Palette resolvePalette(int colorCode) {
        int low = (colorCode >= 0) ? (colorCode & 0x0F) : 0x01;
        switch (low) {
            case 0x02: // Ivory / Pearl White
            case 0x03: // Silver
                return new Palette(0xFFF3F6F9, 0xFFCCD4DD, 0xFF28B8FF, 0xFFB8C2CC, 0x26000000);
            case 0x05: // Deep Azure / Navy
                return new Palette(0xFF3E5E7A, 0xFF1C2E40, 0xFF5EEAD4, 0xFF162230, 0x33000000);
            case 0x06: // Mist Pink
                return new Palette(0xFFE7C5CB, 0xFFBE939B, 0xFF7DD3FC, 0xFFA67E86, 0x26000000);
            default: // Obsidian Black + Living Flow Cyan Accent (Fit900NB Turbo signature)
                return new Palette(0xFF3D4550, 0xFF1B2027, 0xFF38BDF8, 0xFF12161C, 0x3C000000);
        }
    }

    private static void drawOverEar(Canvas c, int s, Palette pal) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        p.setShader(new RadialGradient(s * 0.50f, s * 0.87f, s * 0.36f,
                pal.shadowAlpha, Color.TRANSPARENT, Shader.TileMode.CLAMP));
        c.drawOval(new RectF(s * 0.16f, s * 0.80f, s * 0.84f, s * 0.92f), p);
        p.setShader(null);

        Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
        band.setStyle(Paint.Style.STROKE);
        band.setStrokeCap(Paint.Cap.ROUND);
        band.setStrokeWidth(s * 0.072f);
        band.setShader(new LinearGradient(s * 0.2f, s * 0.1f, s * 0.8f, s * 0.5f,
                pal.bodyLight, pal.bodyDark, Shader.TileMode.CLAMP));
        Path arch = new Path();
        arch.addArc(new RectF(s * 0.20f, s * 0.12f, s * 0.80f, s * 0.72f), 190f, 160f);
        c.drawPath(arch, band);

        Paint slider = new Paint(Paint.ANTI_ALIAS_FLAG);
        slider.setColor(pal.accent);
        slider.setStrokeWidth(s * 0.020f);
        slider.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(s * 0.22f, s * 0.43f, s * 0.25f, s * 0.54f, slider);
        c.drawLine(s * 0.78f, s * 0.43f, s * 0.75f, s * 0.54f, slider);

        drawEarCup(c, s, s * 0.26f, s * 0.64f, -12f, true, pal);
        drawEarCup(c, s, s * 0.74f, s * 0.64f, 12f, false, pal);
    }

    private static void drawEarCup(Canvas c, int s, float cx, float cy, float tilt, boolean isLeft, Palette pal) {
        c.save();
        c.translate(cx, cy);
        c.rotate(tilt);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float rw = s * 0.12f;
        float rh = s * 0.19f;
        p.setColor(pal.pad);
        float padOff = isLeft ? rw * 0.45f : -rw * 0.45f;
        c.drawOval(new RectF(-rw * 0.85f + padOff, -rh * 0.94f, rw * 0.85f + padOff, rh * 0.94f), p);
        p.setShader(new LinearGradient(-rw, -rh, rw, rh, pal.bodyLight, pal.bodyDark, Shader.TileMode.CLAMP));
        c.drawOval(new RectF(-rw, -rh, rw, rh), p);
        p.setShader(null);
        p.setColor(pal.accent);
        c.drawCircle(isLeft ? -rw * 0.25f : rw * 0.25f, -rh * 0.44f, s * 0.011f, p);
        c.restore();
    }

    private static void drawEarbudsAndCase(Canvas c, int s, Palette pal) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(s * 0.50f, s * 0.84f, s * 0.34f,
                pal.shadowAlpha, Color.TRANSPARENT, Shader.TileMode.CLAMP));
        c.drawOval(new RectF(s * 0.14f, s * 0.77f, s * 0.86f, s * 0.90f), p);
        p.setShader(null);

        RectF caseBody = new RectF(s * 0.24f, s * 0.14f, s * 0.76f, s * 0.62f);
        p.setShader(new LinearGradient(caseBody.left, caseBody.top, caseBody.right, caseBody.bottom,
                pal.bodyLight, pal.bodyDark, Shader.TileMode.CLAMP));
        c.drawRoundRect(caseBody, s * 0.14f, s * 0.14f, p);
        p.setShader(null);

        Paint lineP = new Paint(Paint.ANTI_ALIAS_FLAG);
        lineP.setStyle(Paint.Style.STROKE);
        lineP.setStrokeWidth(Math.max(1.5f, s * 0.008f));
        lineP.setColor(0x45000000);
        c.drawLine(caseBody.left + s * 0.02f, s * 0.34f, caseBody.right - s * 0.02f, s * 0.34f, lineP);

        p.setColor(pal.accent);
        p.setAlpha(180);
        c.drawCircle(s * 0.50f, s * 0.46f, s * 0.016f, p);
        p.setAlpha(255);

        drawBud(c, s, s * 0.31f, s * 0.64f, -14f, true, pal);
        drawBud(c, s, s * 0.69f, s * 0.64f, 14f, false, pal);
    }

    private static void drawBud(Canvas c, int s, float cx, float cy, float tilt, boolean isLeft, Palette pal) {
        c.save();
        c.translate(cx, cy);
        c.rotate(tilt);
        float r = s * 0.145f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float tipX = isLeft ? r * 0.78f : -r * 0.78f;
        p.setColor(pal.pad);
        c.drawOval(new RectF(tipX - r * 0.42f, r * 0.05f, tipX + r * 0.42f, r * 0.65f), p);
        p.setShader(new LinearGradient(-r, -r, r, r, pal.bodyLight, pal.bodyDark, Shader.TileMode.CLAMP));
        c.drawOval(new RectF(-r * 0.85f, -r, r * 0.85f, r * 0.90f), p);
        p.setShader(null);
        p.setColor(pal.accent);
        c.drawRoundRect(new RectF(-r * 0.18f, r * 0.25f, r * 0.18f, r * 0.95f), r * 0.12f, r * 0.12f, p);
        c.restore();
    }
}
