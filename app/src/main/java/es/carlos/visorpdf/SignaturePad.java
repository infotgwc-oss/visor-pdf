package es.carlos.visorpdf;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/** Recuadro para dibujar la firma con el dedo, y utilidades para guardarla. */
final class SignaturePad extends View {

    static final int INK = 0xFF0A2472;

    private final List<List<float[]>> strokes = new ArrayList<>();
    private List<float[]> current;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guide = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float penW;

    SignaturePad(Context c) {
        super(c);
        float d = c.getResources().getDisplayMetrics().density;
        penW = 3f * d;
        pen.setColor(INK);
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeCap(Paint.Cap.ROUND);
        pen.setStrokeJoin(Paint.Join.ROUND);
        pen.setStrokeWidth(penW);
        guide.setColor(Color.rgb(200, 200, 205));
        guide.setStrokeWidth(2f * d);
        guide.setTextSize(14f * d);
        setBackgroundColor(Color.WHITE);
    }

    boolean isEmpty() {
        return strokes.isEmpty();
    }

    void clear() {
        strokes.clear();
        current = null;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float y = getHeight() * 0.72f;
        canvas.drawLine(getWidth() * 0.06f, y, getWidth() * 0.94f, y, guide);
        if (strokes.isEmpty()) {
            canvas.drawText("Firma aquí con el dedo", getWidth() * 0.08f, y + guide.getTextSize() * 1.6f, guide);
        }
        for (List<float[]> s : strokes) drawStroke(canvas, s, pen);
    }

    private static void drawStroke(Canvas c, List<float[]> s, Paint p) {
        if (s.isEmpty()) return;
        if (s.size() == 1) {
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(s.get(0)[0], s.get(0)[1], p.getStrokeWidth() / 2f, p);
            p.setStyle(Paint.Style.STROKE);
            return;
        }
        Path path = new Path();
        path.moveTo(s.get(0)[0], s.get(0)[1]);
        for (int i = 1; i < s.size(); i++) {
            float[] a = s.get(i - 1), b = s.get(i);
            path.quadTo(a[0], a[1], (a[0] + b[0]) / 2f, (a[1] + b[1]) / 2f);
        }
        float[] last = s.get(s.size() - 1);
        path.lineTo(last[0], last[1]);
        c.drawPath(path, p);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                current = new ArrayList<>();
                current.add(new float[]{e.getX(), e.getY()});
                strokes.add(current);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (current != null) {
                    current.add(new float[]{e.getX(), e.getY()});
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                current = null;
                return true;
            default:
                return true;
        }
    }

    /** Firma recortada al contorno, con fondo transparente. Null si no hay nada dibujado. */
    Bitmap toBitmap() {
        if (strokes.isEmpty()) return null;
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (List<float[]> s : strokes) {
            for (float[] p : s) {
                minX = Math.min(minX, p[0]);
                maxX = Math.max(maxX, p[0]);
                minY = Math.min(minY, p[1]);
                maxY = Math.max(maxY, p[1]);
            }
        }
        float bw = Math.max(maxX - minX, 1f), bh = Math.max(maxY - minY, 1f);
        float k = 900f / bw;
        if (bh * k > 500f) k = 500f / bh;
        int pad = 14;
        int ow = Math.max(8, Math.round(bw * k) + 2 * pad);
        int oh = Math.max(8, Math.round(bh * k) + 2 * pad);
        Bitmap out = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.translate(pad, pad);
        c.scale(k, k);
        c.translate(-minX, -minY);
        Paint p = new Paint(pen);
        p.setStrokeWidth(penW * 1.1f);
        for (List<float[]> s : strokes) drawStroke(c, s, p);
        return out;
    }

    // ------------------------------------------------------------ guardar / cargar

    private static File file(Context c) {
        return new File(c.getFilesDir(), "firma.png");
    }

    static Bitmap load(Context c) {
        File f = file(c);
        if (!f.exists()) return null;
        try {
            return BitmapFactory.decodeFile(f.getAbsolutePath());
        } catch (Throwable t) {
            return null;
        }
    }

    static void save(Context c, Bitmap b) {
        try (FileOutputStream out = new FileOutputStream(file(c))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (Exception ignored) {
        }
    }
}
