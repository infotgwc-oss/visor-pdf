package es.carlos.visorpdf;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.net.Uri;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/** Abrir y retocar imágenes. */
final class ImageOps {

    /** Límite de trabajo: una foto de móvil normal (12-16 MP) entra entera. */
    private static final double MAX_PIXELS = 16.5e6;
    private static final int MAX_SIDE = 8192;

    private ImageOps() {
    }

    static Bitmap load(ContentResolver cr, Uri uri) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = cr.openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, o);
        }
        if (o.outWidth <= 0 || o.outHeight <= 0) throw new IOException("No es una imagen");
        double px = (double) o.outWidth * o.outHeight;
        double k = Math.min(1.0, Math.sqrt(MAX_PIXELS / px));
        k = Math.min(k, (double) MAX_SIDE / Math.max(o.outWidth, o.outHeight));
        int sample = 1;
        while (1.0 / (sample * 2) >= k) sample *= 2;
        int turn = 0;
        boolean mirror = false;
        try (InputStream in = cr.openInputStream(uri)) {
            if (in != null) {
                switch (new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                    case 2: mirror = true; break;
                    case 3: turn = 180; break;
                    case 4: turn = 180; mirror = true; break;
                    case 5: turn = 90; mirror = true; break;
                    case 6: turn = 90; break;
                    case 7: turn = 270; mirror = true; break;
                    case 8: turn = 270; break;
                    default:
                }
            }
        } catch (Exception ignored) {
            // sin datos de orientación (PNG, WebP…)
        }
        o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        o.inMutable = true;
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap b;
        try (InputStream in = cr.openInputStream(uri)) {
            b = BitmapFactory.decodeStream(in, null, o);
        }
        if (b == null) throw new IOException("No se ha podido leer la imagen");
        double rest = Math.min(1.0, Math.sqrt(MAX_PIXELS / ((double) b.getWidth() * b.getHeight())));
        rest = Math.min(rest, (double) MAX_SIDE / Math.max(b.getWidth(), b.getHeight()));
        if (turn == 0 && !mirror && rest >= 1.0) return editable(b);
        Matrix m = new Matrix();
        m.postScale((float) (mirror ? -rest : rest), (float) rest);
        m.postRotate(turn);
        return editable(Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true));
    }

    private static Bitmap editable(Bitmap b) {
        if (b.isMutable() && b.getConfig() == Bitmap.Config.ARGB_8888) return b;
        return b.copy(Bitmap.Config.ARGB_8888, true);
    }

    static Bitmap rotate(Bitmap b, int deg) {
        Matrix m = new Matrix();
        m.postRotate(deg);
        return editable(Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true));
    }

    static Bitmap mirror(Bitmap b) {
        Matrix m = new Matrix();
        m.postScale(-1, 1);
        return editable(Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true));
    }

    static Bitmap crop(Bitmap b, RectF f) {
        int l = Math.max(0, Math.round(f.left * b.getWidth()));
        int t = Math.max(0, Math.round(f.top * b.getHeight()));
        int w = Math.max(1, Math.min(b.getWidth() - l, Math.round(f.width() * b.getWidth())));
        int h = Math.max(1, Math.min(b.getHeight() - t, Math.round(f.height() * b.getHeight())));
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        new Canvas(out).drawBitmap(b, new Rect(l, t, l + w, t + h), new Rect(0, 0, w, h), null);
        return out;
    }

    /** Cada valor va de -100 a 100; 0 = como está. */
    static ColorMatrix matrix(int light, int contrast, int color) {
        ColorMatrix m = new ColorMatrix();
        m.setSaturation(1f + color / 100f);
        float c = contrast >= 0 ? 1f + contrast / 100f : 1f + contrast / 160f;
        float add = light * 1.1f + 127.5f * (1f - c);
        m.postConcat(new ColorMatrix(new float[]{
                c, 0, 0, 0, add,
                0, c, 0, 0, add,
                0, 0, c, 0, add,
                0, 0, 0, 1, 0}));
        return m;
    }

    static Bitmap adjust(Bitmap b, ColorMatrix m) {
        Bitmap out = Bitmap.createBitmap(b.getWidth(), b.getHeight(), Bitmap.Config.ARGB_8888);
        Paint p = new Paint();
        p.setColorFilter(new ColorMatrixColorFilter(m));
        new Canvas(out).drawBitmap(b, 0, 0, p);
        return out;
    }

    /** Zona retocada, con los píxeles de antes y de después para poder deshacer. */
    static final class Healed {
        int x, y, w, h;
        int[] before, after;

        void put(Bitmap b, int[] px) {
            b.setPixels(px, 0, w, x, y, w, h);
        }
    }

    /** Borra lo que hay bajo el trazo (en píxeles de la imagen). null si queda fuera. */
    static Healed heal(Bitmap b, List<float[]> pts, float radius) {
        float l = Float.MAX_VALUE, t = l, r = -l, bt = -l;
        for (float[] p : pts) {
            l = Math.min(l, p[0]);
            r = Math.max(r, p[0]);
            t = Math.min(t, p[1]);
            bt = Math.max(bt, p[1]);
        }
        float m = radius * 1.6f + 8;
        Rect z = new Rect((int) (l - m), (int) (t - m), (int) (r + m), (int) (bt + m));
        if (!z.intersect(0, 0, b.getWidth(), b.getHeight())) return null;
        // con un trazo enorme se trabaja a menos resolución: el relleno es suave de todos modos
        float k = Math.min(1f, (float) Math.sqrt(1.5e6 / ((double) z.width() * z.height())));
        int w = Math.max(1, Math.round(z.width() * k)), h = Math.max(1, Math.round(z.height() * k));

        Bitmap mask = Bitmap.createBitmap(z.width(), z.height(), Bitmap.Config.ALPHA_8);
        Canvas mc = new Canvas(mask);
        mc.translate(-z.left, -z.top);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.BLACK);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(radius * 2);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        Path path = new Path();
        path.moveTo(pts.get(0)[0], pts.get(0)[1]);
        for (float[] q : pts) path.lineTo(q[0], q[1]);
        path.lineTo(pts.get(pts.size() - 1)[0] + 0.1f, pts.get(pts.size() - 1)[1]);
        mc.drawPath(path, p);

        Bitmap area = Bitmap.createBitmap(b, z.left, z.top, z.width(), z.height());
        Bitmap small = k < 1f ? Bitmap.createScaledBitmap(area, w, h, true) : area;
        Bitmap smask = k < 1f ? Bitmap.createScaledBitmap(mask, w, h, true) : mask;
        int[] px = new int[w * h];
        small.getPixels(px, 0, w, 0, 0, w, h);
        int[] mk = new int[w * h];
        smask.copy(Bitmap.Config.ARGB_8888, false).getPixels(mk, 0, w, 0, 0, w, h);
        boolean[] hole = new boolean[w * h];
        for (int i = 0; i < mk.length; i++) hole[i] = (mk[i] >>> 24) > 20;
        Heal.fill(px, hole, w, h);

        Healed out = new Healed();
        out.x = z.left;
        out.y = z.top;
        out.w = z.width();
        out.h = z.height();
        out.before = new int[out.w * out.h];
        area.getPixels(out.before, 0, out.w, 0, 0, out.w, out.h);
        if (k < 1f) {
            Bitmap filled = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
            int[] big = new int[out.w * out.h];
            Bitmap.createScaledBitmap(filled, out.w, out.h, true).getPixels(big, 0, out.w, 0, 0, out.w, out.h);
            int[] full = new int[out.w * out.h];
            mask.copy(Bitmap.Config.ARGB_8888, false).getPixels(full, 0, out.w, 0, 0, out.w, out.h);
            out.after = out.before.clone();
            for (int i = 0; i < full.length; i++) if ((full[i] >>> 24) > 20) out.after[i] = big[i];
        } else {
            out.after = px;
        }
        return out;
    }
}
