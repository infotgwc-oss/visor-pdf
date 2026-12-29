package es.carlos.visorpdf;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.util.ArrayList;

/**
 * Un elemento que el usuario pone encima de una página de PDF
 * (texto, trazo a mano, recuadro, firma o marca).
 * Todas las posiciones van normalizadas: u = x / ancho de página, v = y / alto de página.
 * Los tamaños se expresan como fracción del ANCHO de la página.
 */
final class Annot {
    static final int TEXT = 0, INK = 1, RECT = 2, SIGN = 3, STAMP = 4;

    /** Marca de verificación (en cajas de 0..1, y hacia abajo). */
    static final float[] CHECK = {0.12f, 0.55f, 0.38f, 0.82f, 0.88f, 0.20f};
    /** Dos rayas de la X. */
    static final float[] CROSS = {0.15f, 0.15f, 0.85f, 0.85f, 0.85f, 0.15f, 0.15f, 0.85f};

    private static final Paint MEASURE = new Paint(Paint.ANTI_ALIAS_FLAG);

    final int type;
    int page;
    int color = 0xFF111111;

    // TEXT
    String text = "";
    float u, v;          // esquina superior izquierda
    float size = 0.03f;  // tamaño de letra (fracción del ancho)

    // INK
    final ArrayList<float[]> pts = new ArrayList<>();
    float strokeW = 0.004f;

    // RECT
    float l, t, r, b;
    boolean highlight;

    // SIGN / STAMP (centro)
    float cu, cv;
    float w = 0.3f;      // SIGN: ancho
    Bitmap bmp;
    boolean cross;       // STAMP: false = ✓, true = ✗

    Annot(int type) {
        this.type = type;
    }

    Annot copy() {
        Annot a = new Annot(type);
        a.set(this);
        return a;
    }

    /** Copia todos los datos de otro elemento del mismo tipo. */
    void set(Annot o) {
        page = o.page;
        color = o.color;
        text = o.text;
        u = o.u;
        v = o.v;
        size = o.size;
        ArrayList<float[]> np = new ArrayList<>();
        for (float[] p : o.pts) np.add(p.clone());
        pts.clear();
        pts.addAll(np);
        strokeW = o.strokeW;
        l = o.l;
        t = o.t;
        r = o.r;
        b = o.b;
        highlight = o.highlight;
        cu = o.cu;
        cv = o.cv;
        w = o.w;
        bmp = o.bmp;
        cross = o.cross;
    }

    /** ¿Pasa el dedo (radio en píxeles) por encima? En los trazos se mira la línea, no su recuadro. */
    boolean touches(float x, float y, float radius, float W, float H) {
        if (type != INK) {
            RectF bb = bounds(W, H);
            return x >= bb.left - radius && x <= bb.right + radius
                    && y >= bb.top - radius && y <= bb.bottom + radius;
        }
        float lim = radius + strokeW * W / 2f;
        for (int i = 0; i < pts.size(); i++) {
            float[] q = pts.get(Math.max(0, i - 1)), p = pts.get(i);
            float ax = q[0] * W, ay = q[1] * H, bx = p[0] * W, by = p[1] * H;
            float dx = bx - ax, dy = by - ay, len = dx * dx + dy * dy;
            float k = len == 0 ? 0 : clamp(((x - ax) * dx + (y - ay) * dy) / len, 0f, 1f);
            float ex = ax + k * dx - x, ey = ay + k * dy - y;
            if (ex * ex + ey * ey <= lim * lim) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ geometría

    RectF bounds(float W, float H) {
        switch (type) {
            case TEXT: {
                float fs = size * W;
                MEASURE.setTypeface(Typeface.SANS_SERIF);
                MEASURE.setTextSize(fs);
                String[] lines = text.split("\n", -1);
                float mw = fs;
                for (String s : lines) mw = Math.max(mw, MEASURE.measureText(s));
                return new RectF(u * W, v * H, u * W + mw, v * H + lines.length * fs * 1.2f);
            }
            case INK: {
                float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE;
                float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
                for (float[] p : pts) {
                    minX = Math.min(minX, p[0] * W);
                    maxX = Math.max(maxX, p[0] * W);
                    minY = Math.min(minY, p[1] * H);
                    maxY = Math.max(maxY, p[1] * H);
                }
                if (pts.isEmpty()) return new RectF();
                float pad = strokeW * W / 2f;
                return new RectF(minX - pad, minY - pad, maxX + pad, maxY + pad);
            }
            case RECT:
                return new RectF(Math.min(l, r) * W, Math.min(t, b) * H,
                        Math.max(l, r) * W, Math.max(t, b) * H);
            case SIGN: {
                float bw = w * W;
                float bh = bmp == null ? bw / 3f : bw * bmp.getHeight() / bmp.getWidth();
                return new RectF(cu * W - bw / 2f, cv * H - bh / 2f, cu * W + bw / 2f, cv * H + bh / 2f);
            }
            default: {
                float s = size * W;
                return new RectF(cu * W - s / 2f, cv * H - s / 2f, cu * W + s / 2f, cv * H + s / 2f);
            }
        }
    }

    boolean hit(float x, float y, float W, float H) {
        RectF bb = bounds(W, H);
        float slop = 28f;
        return x >= bb.left - slop && x <= bb.right + slop && y >= bb.top - slop && y <= bb.bottom + slop;
    }

    void moveBy(float du, float dv) {
        switch (type) {
            case TEXT:
                u += du;
                v += dv;
                break;
            case INK:
                for (float[] p : pts) {
                    p[0] += du;
                    p[1] += dv;
                }
                break;
            case RECT:
                l += du;
                r += du;
                t += dv;
                b += dv;
                break;
            default:
                cu += du;
                cv += dv;
        }
    }

    void scaleBy(float f, float W, float H) {
        switch (type) {
            case TEXT:
                size = clamp(size * f, 0.008f, 0.25f);
                break;
            case INK: {
                RectF bb = bounds(W, H);
                float cx = bb.centerX(), cy = bb.centerY();
                for (float[] p : pts) {
                    p[0] = (cx + (p[0] * W - cx) * f) / W;
                    p[1] = (cy + (p[1] * H - cy) * f) / H;
                }
                strokeW = clamp(strokeW * f, 0.0008f, 0.05f);
                break;
            }
            case RECT: {
                float cx = (l + r) / 2f * W, cy = (t + b) / 2f * H;
                l = (cx + (l * W - cx) * f) / W;
                r = (cx + (r * W - cx) * f) / W;
                t = (cy + (t * H - cy) * f) / H;
                b = (cy + (b * H - cy) * f) / H;
                break;
            }
            case SIGN:
                w = clamp(w * f, 0.05f, 1f);
                break;
            default:
                size = clamp(size * f, 0.02f, 0.5f);
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // ------------------------------------------------------------------ dibujo en pantalla

    void draw(Canvas c, float W, float H, Paint p) {
        switch (type) {
            case TEXT: {
                float fs = size * W;
                p.setStyle(Paint.Style.FILL);
                p.setColor(color);
                p.setTypeface(Typeface.SANS_SERIF);
                p.setTextSize(fs);
                String[] lines = text.split("\n", -1);
                for (int i = 0; i < lines.length; i++) {
                    c.drawText(lines[i], u * W, v * H + fs * 0.8f + i * fs * 1.2f, p);
                }
                break;
            }
            case INK: {
                p.setStyle(Paint.Style.STROKE);
                p.setColor(color);
                p.setStrokeWidth(strokeW * W);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeJoin(Paint.Join.ROUND);
                if (pts.size() == 1) {
                    float[] q = pts.get(0);
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(q[0] * W, q[1] * H, strokeW * W / 2f, p);
                } else if (pts.size() > 1) {
                    Path path = new Path();
                    path.moveTo(pts.get(0)[0] * W, pts.get(0)[1] * H);
                    for (int i = 1; i < pts.size(); i++) {
                        path.lineTo(pts.get(i)[0] * W, pts.get(i)[1] * H);
                    }
                    p.setStyle(Paint.Style.STROKE);
                    c.drawPath(path, p);
                }
                break;
            }
            case RECT: {
                p.setStyle(Paint.Style.FILL);
                p.setColor(highlight ? Color.argb(110, 255, 235, 59) : Color.WHITE);
                c.drawRect(bounds(W, H), p);
                break;
            }
            case SIGN: {
                if (bmp != null) {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(Color.WHITE);
                    p.setFilterBitmap(true);
                    c.drawBitmap(bmp, null, bounds(W, H), p);
                }
                break;
            }
            default: {
                RectF bb = bounds(W, H);
                float s = bb.width();
                float[] a = cross ? CROSS : CHECK;
                p.setStyle(Paint.Style.STROKE);
                p.setColor(color);
                p.setStrokeWidth(0.12f * s);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeJoin(Paint.Join.ROUND);
                Path path = new Path();
                if (cross) {
                    path.moveTo(bb.left + a[0] * s, bb.top + a[1] * s);
                    path.lineTo(bb.left + a[2] * s, bb.top + a[3] * s);
                    path.moveTo(bb.left + a[4] * s, bb.top + a[5] * s);
                    path.lineTo(bb.left + a[6] * s, bb.top + a[7] * s);
                } else {
                    path.moveTo(bb.left + a[0] * s, bb.top + a[1] * s);
                    path.lineTo(bb.left + a[2] * s, bb.top + a[3] * s);
                    path.lineTo(bb.left + a[4] * s, bb.top + a[5] * s);
                }
                c.drawPath(path, p);
            }
        }
    }
}
