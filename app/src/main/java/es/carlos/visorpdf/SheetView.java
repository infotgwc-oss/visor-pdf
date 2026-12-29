package es.carlos.visorpdf;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

import java.util.HashMap;
import java.util.Map;

/** La cuadrícula de una hoja de Excel: se arrastra, se amplía con dos dedos y se tocan las celdas. */
final class SheetView extends View implements TouchNav.Host {

    interface Listener {
        /** La persona ha elegido otra celda o rango. */
        void onSelect();

        /** Toca una celda. Devuelve true si se ha usado para escribir su nombre en una fórmula. */
        boolean onPickRef(int r, int c);

        void onEditCell();
    }

    private static final int GRID = Color.rgb(212, 214, 220), HEAD = Color.rgb(238, 240, 244),
            HEAD_ON = Color.rgb(200, 216, 245), ACCENT = Color.rgb(41, 121, 255);

    private final TouchNav nav;
    private final float density;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint();
    private Listener listener;

    private XlsxDoc doc;
    private int sheet;
    private float zoom = 1f, sx, sy; // desplazamiento en píxeles
    private int nRows, nCols;
    private float[] rowTop = new float[1], colLeft = new float[1]; // sin zoom, en píxeles
    private Map<Long, int[]> mergeAt = new HashMap<>();

    // selección: ancla (la celda activa) y extremo
    private int ar, ac, er, ec;
    private boolean dragging;

    SheetView(Context c) {
        super(c);
        density = getResources().getDisplayMetrics().density;
        nav = new TouchNav(this, this);
        setBackgroundColor(Color.WHITE);
        line.setColor(GRID);
        line.setStrokeWidth(1);
    }

    void setListener(Listener l) {
        listener = l;
    }

    void show(XlsxDoc d, int s) {
        nav.cancelAll();
        doc = d;
        sheet = s;
        zoom = 1f;
        sx = sy = 0;
        ar = ac = er = ec = 0;
        layoutCells();
        if (listener != null) listener.onSelect();
    }

    void release() {
        nav.cancelAll();
        doc = null;
        invalidate();
    }

    int sheet() {
        return sheet;
    }

    int row() {
        return ar;
    }

    int col() {
        return ac;
    }

    /** Rango elegido {r1, c1, r2, c2}. */
    int[] range() {
        return new int[]{Math.min(ar, er), Math.min(ac, ec), Math.max(ar, er), Math.max(ac, ec)};
    }

    boolean single() {
        int[] q = range(), m = mergeAt.get(key(ar, ac));
        return (q[0] == q[2] && q[1] == q[3]) || (m != null && q[0] == m[0] && q[1] == m[1] && q[2] == m[2] && q[3] == m[3]);
    }

    private static long key(int r, int c) {
        return (long) r << 20 | c;
    }

    /** Vuelve a medir filas y columnas (hoja nueva, o han cambiado los datos). */
    void layoutCells() {
        if (doc == null) return;
        XlsxDoc.Sheet s = doc.sheets.get(sheet);
        nRows = Math.min(XlsxDoc.MAX_ROWS, Math.max(100, s.lastRow + 51));
        nCols = Math.min(XlsxDoc.MAX_COLS, Math.max(26, s.lastCol + 11));
        rowTop = new float[nRows + 1];
        colLeft = new float[nCols + 1];
        for (int r = 0; r < nRows; r++) {
            Float h = s.rowH.get(r);
            float px = s.hiddenRows.contains(r) ? 0 : Math.max(4f, (h == null ? s.defH : h) * 1.55f) * density;
            rowTop[r + 1] = rowTop[r] + px;
        }
        for (int c = 0; c < nCols; c++) {
            Float w = s.colW.get(c);
            float px = s.hiddenCols.contains(c) ? 0 : ((w == null ? s.defW : w) * 7.6f + 5) * density;
            colLeft[c + 1] = colLeft[c] + px;
        }
        mergeAt = new HashMap<>();
        for (int[] m : s.merges) {
            if ((long) (m[2] - m[0] + 1) * (m[3] - m[1] + 1) > 20000) continue;
            for (int r = m[0]; r <= m[2]; r++) for (int c = m[1]; c <= m[3]; c++) mergeAt.put(key(r, c), m);
        }
        ar = Math.min(ar, nRows - 1);
        er = Math.min(er, nRows - 1);
        ac = Math.min(ac, nCols - 1);
        ec = Math.min(ec, nCols - 1);
        clamp();
        invalidate();
    }

    void select(int r, int c) {
        ar = Math.max(0, Math.min(nRows - 1, r));
        ac = Math.max(0, Math.min(nCols - 1, c));
        int[] m = mergeAt.get(key(ar, ac));
        if (m != null) {
            ar = m[0];
            ac = m[1];
            er = m[2];
            ec = m[3];
        } else {
            er = ar;
            ec = ac;
        }
        reveal();
        invalidate();
        if (listener != null) listener.onSelect();
    }

    void selectRange(int r1, int c1, int r2, int c2) {
        ar = r1;
        ac = c1;
        er = Math.min(nRows - 1, r2);
        ec = Math.min(nCols - 1, c2);
        invalidate();
        if (listener != null) listener.onSelect();
    }

    // ------------------------------------------------------------------ medidas

    private float headW() {
        return Math.max(30, 12 + 8.5f * String.valueOf(nRows).length()) * density * headZoom();
    }

    private float headH() {
        return 26 * density * headZoom();
    }

    private float headZoom() {
        return Math.max(0.7f, Math.min(1.3f, zoom));
    }

    /** Filas y columnas fijas; si ocupan demasiada pantalla se desplazan con el resto. */
    private int fRows() {
        int n = doc == null ? 0 : Math.min(doc.sheets.get(sheet).freezeRows, nRows - 1);
        return n > 0 && rowTop[n] * zoom < (getHeight() - headH()) * 0.6f ? n : 0;
    }

    private int fCols() {
        int n = doc == null ? 0 : Math.min(doc.sheets.get(sheet).freezeCols, nCols - 1);
        return n > 0 && colLeft[n] * zoom < (getWidth() - headW()) * 0.6f ? n : 0;
    }

    private float x(int c) {
        return headW() + colLeft[c] * zoom - (c < fCols() ? 0 : sx);
    }

    private float y(int r) {
        return headH() + rowTop[r] * zoom - (r < fRows() ? 0 : sy);
    }

    private float w(int c1, int c2) {
        return (colLeft[c2 + 1] - colLeft[c1]) * zoom;
    }

    private float h(int r1, int r2) {
        return (rowTop[r2 + 1] - rowTop[r1]) * zoom;
    }

    private static int search(float[] a, float v) {
        int i = java.util.Arrays.binarySearch(a, v);
        if (i < 0) i = -i - 2;
        i = Math.max(0, Math.min(a.length - 2, i));
        while (i < a.length - 2 && a[i + 1] == a[i]) i++;
        return i;
    }

    private int rowAt(float py) {
        float v = (py - headH()) / zoom;
        int f = fRows();
        if (f > 0 && v < rowTop[f]) return search(rowTop, v);
        return search(rowTop, v + sy / zoom);
    }

    private int colAt(float px) {
        float v = (px - headW()) / zoom;
        int f = fCols();
        if (f > 0 && v < colLeft[f]) return search(colLeft, v);
        return search(colLeft, v + sx / zoom);
    }

    private void clamp() {
        float mx = colLeft[nCols] * zoom - (getWidth() - headW());
        float my = rowTop[nRows] * zoom - (getHeight() - headH());
        sx = Math.max(0, Math.min(sx, Math.max(0, mx)));
        sy = Math.max(0, Math.min(sy, Math.max(0, my)));
    }

    private void reveal() {
        if (getWidth() == 0 || doc == null) return;
        int fr = fRows(), fc = fCols();
        if (ac >= fc) {
            float left = headW() + colLeft[fc] * zoom, x = x(ac), w = w(ac, ac);
            if (x < left) sx -= left - x;
            else if (x + w > getWidth()) sx += Math.min(x + w - getWidth() + 8 * density, x - left);
        }
        if (ar >= fr) {
            float top = headH() + rowTop[fr] * zoom, y = y(ar), h = h(ar, ar);
            if (y < top) sy -= top - y;
            else if (y + h > getHeight()) sy += y + h - getHeight() + 8 * density;
        }
        clamp();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        clamp();
        if (h < oh) reveal(); // al salir el teclado, la celda sigue a la vista
    }

    // ------------------------------------------------------------------ dibujo

    @Override
    protected void onDraw(Canvas c) {
        if (doc == null) return;
        int fr = fRows(), fc = fCols();
        float hx = headW(), hy = headH(), W = getWidth(), H = getHeight();
        float fx = hx + colLeft[fc] * zoom, fy = hy + rowTop[fr] * zoom;
        int r1 = Math.max(fr, search(rowTop, (sy + fy - hy) / zoom)), r2 = rowAt(H);
        int c1 = Math.max(fc, search(colLeft, (sx + fx - hx) / zoom)), c2 = colAt(W);

        block(c, r1, r2, c1, c2, fx, fy, W, H);
        if (fr > 0) block(c, 0, fr - 1, c1, c2, fx, hy, W, fy);
        if (fc > 0) block(c, r1, r2, 0, fc - 1, hx, fy, fx, H);
        if (fr > 0 && fc > 0) block(c, 0, fr - 1, 0, fc - 1, hx, hy, fx, fy);
        line.setColor(Color.rgb(120, 124, 134));
        if (fr > 0) c.drawLine(hx, fy, W, fy, line);
        if (fc > 0) c.drawLine(fx, hy, fx, H, line);
        line.setColor(GRID);

        // cabeceras
        int[] q = range();
        p.setTypeface(Typeface.DEFAULT);
        p.setTextSize(12 * density * headZoom());
        p.setTextAlign(Paint.Align.CENTER);
        p.setStrikeThruText(false);
        p.setUnderlineText(false);
        p.setStyle(Paint.Style.FILL);
        p.setColor(HEAD);
        c.drawRect(0, 0, W, hy, p);
        c.drawRect(0, 0, hx, H, p);
        float mid = (p.ascent() + p.descent()) / 2f;
        c.save();
        c.clipRect(fx, 0, W, hy);
        for (int i = c1; i <= c2; i++) headCol(c, i, q, mid);
        c.restore();
        for (int i = 0; i < fc; i++) headCol(c, i, q, mid);
        c.save();
        c.clipRect(0, fy, hx, H);
        for (int i = r1; i <= r2; i++) headRow(c, i, q, mid);
        c.restore();
        for (int i = 0; i < fr; i++) headRow(c, i, q, mid);
        p.setColor(HEAD);
        c.drawRect(0, 0, hx, hy, p);
        c.drawLine(0, hy, W, hy, line);
        c.drawLine(hx, 0, hx, H, line);
        p.setTextAlign(Paint.Align.LEFT);
    }

    private void headCol(Canvas c, int i, int[] q, float mid) {
        float x = x(i), w = w(i, i);
        if (w <= 0) return;
        if (i >= q[1] && i <= q[3]) {
            p.setColor(HEAD_ON);
            c.drawRect(x, 0, x + w, headH(), p);
        }
        p.setColor(Color.rgb(70, 74, 84));
        c.drawText(Formula.colName(i), x + w / 2, headH() / 2 - mid, p);
        c.drawLine(x + w, 0, x + w, headH(), line);
    }

    private void headRow(Canvas c, int i, int[] q, float mid) {
        float y = y(i), h = h(i, i);
        if (h <= 0) return;
        if (i >= q[0] && i <= q[2]) {
            p.setColor(HEAD_ON);
            c.drawRect(0, y, headW(), y + h, p);
        }
        p.setColor(Color.rgb(70, 74, 84));
        c.drawText(String.valueOf(i + 1), headW() / 2, y + h / 2 - mid, p);
        c.drawLine(0, y + h, headW(), y + h, line);
    }

    private void block(Canvas c, int r1, int r2, int c1, int c2, float l, float t, float r, float b) {
        if (l >= r || t >= b) return;
        c.save();
        c.clipRect(l, t, r, b);
        c.drawColor(Color.WHITE);
        XlsxDoc.Sheet s = doc.sheets.get(sheet);
        // 1. fondos y rejilla
        for (int i = r1; i <= r2; i++) {
            float y = y(i), h = h(i, i);
            if (h <= 0) continue;
            for (int j = c1; j <= c2; j++) {
                float w = w(j, j);
                if (w <= 0) continue;
                XlsxDoc.Style st = doc.style(s.styleAt(i, j));
                float x = x(j);
                if (st.fill != 0) {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(st.fill);
                    c.drawRect(x, y, x + w, y + h, p);
                } else {
                    c.drawLine(x + w, y, x + w, y + h, line);
                    c.drawLine(x, y + h, x + w, y + h, line);
                }
            }
        }
        // 2. textos; se empieza unas columnas antes por si alguno largo asoma desde la izquierda
        int from = c1 >= fCols() ? Math.max(fCols(), c1 - 12) : c1;
        for (int i = r1; i <= r2; i++) {
            if (h(i, i) <= 0) continue;
            for (int j = from; j <= c2; j++) {
                if (w(j, j) > 0 && !mergeAt.containsKey(key(i, j))) text(c, s, i, j, i, j);
            }
        }
        for (int[] m : s.merges) {
            if (m[2] < r1 || m[0] > r2 || m[3] < c1 || m[1] > c2) continue;
            XlsxDoc.Style st = doc.style(s.styleAt(m[0], m[1]));
            float x = x(m[1]), y = y(m[0]), w = w(m[1], m[3]), h = h(m[0], m[2]);
            p.setStyle(Paint.Style.FILL);
            p.setColor(st.fill != 0 ? st.fill : Color.WHITE);
            c.drawRect(x, y, x + w, y + h, p);
            c.drawLine(x + w, y, x + w, y + h, line);
            c.drawLine(x, y + h, x + w, y + h, line);
            text(c, s, m[0], m[1], m[2], m[3]);
        }
        // 3. bordes
        for (int i = r1; i <= r2; i++) {
            for (int j = c1; j <= c2; j++) {
                int[] bd = doc.style(s.styleAt(i, j)).border;
                if ((bd[0] | bd[1] | bd[2] | bd[3]) == 0) continue;
                float x = x(j), y = y(i), w = w(j, j), h = h(i, i);
                p.setStrokeWidth(Math.max(1.5f, density * zoom));
                for (int k = 0; k < 4; k++) {
                    if (bd[k] == 0) continue;
                    p.setColor(bd[k]);
                    if (k == 0) c.drawLine(x, y, x, y + h, p);
                    else if (k == 1) c.drawLine(x, y, x + w, y, p);
                    else if (k == 2) c.drawLine(x + w, y, x + w, y + h, p);
                    else c.drawLine(x, y + h, x + w, y + h, p);
                }
            }
        }
        // 4. selección
        int[] q = range();
        RectF z = selRect(q);
        if (!single()) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(38, 41, 121, 255));
            c.drawRect(z, p);
        }
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2 * density);
        p.setColor(ACCENT);
        c.drawRect(z, p);
        p.setStyle(Paint.Style.FILL);
        c.drawCircle(z.right, z.bottom, 6 * density, p);
        p.setColor(Color.WHITE);
        c.drawCircle(z.right, z.bottom, 3 * density, p);
        c.restore();
    }

    private RectF selRect(int[] q) {
        return new RectF(x(q[1]), y(q[0]), x(q[3]) + w(q[3], q[3]), y(q[2]) + h(q[2], q[2]));
    }

    private void text(Canvas c, XlsxDoc.Sheet s, int r, int col, int r2, int c2) {
        XlsxDoc.Cell cell = s.get(r, col);
        if (cell == null || cell.value == null) return;
        String t = doc.display(sheet, r, col);
        if (t.isEmpty()) return;
        XlsxDoc.Style st = doc.style(cell.style);
        float x = x(col), y = y(r), w = w(col, c2), h = h(r, r2), pad = 3 * density * zoom;
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(Typeface.create(Typeface.SANS_SERIF, (st.bold ? Typeface.BOLD : 0) | (st.italic ? Typeface.ITALIC : 0)));
        p.setTextSize(st.size * 1.18f * density * zoom);
        p.setColor(st.color);
        p.setUnderlineText(st.underline);
        p.setStrikeThruText(st.strike);
        boolean number = cell.value instanceof Double;
        int al = st.h != 0 ? st.h : number ? 3 : cell.value instanceof String ? 1 : 2;
        float lineH = p.descent() - p.ascent();
        String[] lines = t.split("\n", -1);
        if (st.wrap) lines = wrap(t, w - pad * 2);
        float tw = 0;
        for (String q : lines) tw = Math.max(tw, p.measureText(q));

        float l = x, rr = x + w;
        if (tw > w - pad * 2) {
            if (number) {
                // un número que no cabe nunca se corta: engañaría
                String fit = NumFmt.general((Double) cell.value, 4);
                if (doc.style(cell.style).fmt.equals("General") && p.measureText(fit) <= w - pad * 2) t = fit;
                else {
                    StringBuilder sb = new StringBuilder("#");
                    while (p.measureText(sb + "#") <= w - pad * 2 && sb.length() < 40) sb.append('#');
                    t = sb.toString();
                }
                lines = new String[]{t};
            } else if (!st.wrap && r == r2 && col == c2) {
                // el texto asoma sobre las celdas vacías de al lado
                for (int j = col + 1; al != 3 && j < nCols && rr - x < tw + pad * 2 && free(s, r, j); j++) rr += w(j, j);
                for (int j = col - 1; al != 1 && j >= 0 && x + w - l < tw + pad * 2 && free(s, r, j); j--) l -= w(j, j);
            }
        }
        float total = lineH * lines.length;
        float ty = st.v == 0 ? y + pad / 2 : st.v == 1 ? y + (h - total) / 2 : y + h - total - pad / 2;
        if (total > h && lines.length > 1) ty = y;
        c.save();
        c.clipRect(l, y, rr, y + h);
        for (String q : lines) {
            float m = p.measureText(q);
            float tx = al == 1 ? x + pad : al == 3 ? x + w - pad - m : x + (w - m) / 2;
            c.drawText(q, tx, ty - p.ascent(), p);
            ty += lineH;
        }
        c.restore();
        p.setUnderlineText(false);
        p.setStrikeThruText(false);
    }

    private boolean free(XlsxDoc.Sheet s, int r, int c) {
        XlsxDoc.Cell x = s.get(r, c);
        return (x == null || x.value == null) && !mergeAt.containsKey(key(r, c));
    }

    private String[] wrap(String t, float w) {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        for (String par : t.split("\n", -1)) {
            StringBuilder cur = new StringBuilder();
            for (String word : par.split(" ", -1)) {
                if (cur.length() > 0 && p.measureText(cur + " " + word) > w) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
                if (cur.length() > 0) cur.append(' ');
                cur.append(word);
            }
            out.add(cur.toString());
            if (out.size() > 60) break;
        }
        return out.toArray(new String[0]);
    }

    // ------------------------------------------------------------------ gestos

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        return doc != null && nav.onTouch(ev);
    }

    @Override
    public boolean onGrab(float x, float y) {
        if (x < headW() || y < headH()) return false;
        RectF z = selRect(range());
        dragging = Math.hypot(x - z.right, y - z.bottom) < 24 * density && zoom > 0.5f;
        return dragging;
    }

    @Override
    public void onGrabMove(float x, float y) {
        // cerca del borde la hoja avanza sola
        float m = 28 * density;
        if (x > getWidth() - m) sx += m / 3;
        else if (x < headW() + m / 2 && sx > 0) sx -= m / 3;
        if (y > getHeight() - m) sy += m / 3;
        else if (y < headH() + m / 2 && sy > 0) sy -= m / 3;
        clamp();
        er = Math.max(0, rowAt(y));
        ec = Math.max(0, colAt(x));
        invalidate();
    }

    @Override
    public void onGrabEnd(boolean cancelled) {
        dragging = false;
        if (listener != null) listener.onSelect();
    }

    @Override
    public void onPan(float dx, float dy) {
        sx -= dx;
        sy -= dy;
        clamp();
        invalidate();
    }

    @Override
    public void onZoom(float f, float fx, float fy) {
        float nz = Math.max(0.35f, Math.min(4f, zoom * f));
        float ax = (fx - headW() + sx) / zoom, ay = (fy - headH() + sy) / zoom;
        zoom = nz;
        sx = ax * zoom - (fx - headW());
        sy = ay * zoom - (fy - headH());
        clamp();
        invalidate();
    }

    @Override
    public void onTap(float x, float y) {
        if (x < headW() && y < headH()) {
            XlsxDoc.Sheet s = doc.sheets.get(sheet);
            selectRange(0, 0, Math.max(0, s.lastRow), Math.max(0, s.lastCol));
        } else if (y < headH()) {
            int c = colAt(x);
            selectRange(0, c, nRows - 1, c);
        } else if (x < headW()) {
            int r = rowAt(y);
            selectRange(r, 0, r, nCols - 1);
        } else {
            int r = rowAt(y), c = colAt(x);
            if (listener != null && listener.onPickRef(r, c)) return;
            boolean again = r >= Math.min(ar, er) && r <= Math.max(ar, er) && c >= Math.min(ac, ec)
                    && c <= Math.max(ac, ec) && single();
            if (again && listener != null) listener.onEditCell();
            else select(r, c);
        }
    }

    @Override
    public void onDoubleTap(float x, float y) {
    }

    @Override
    public void onLongPress(float x, float y) {
        if (x > headW() && y > headH()) {
            select(rowAt(y), colAt(x));
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            if (listener != null) listener.onEditCell();
        }
    }

    @Override
    public boolean wantsDoubleTap(float x, float y) {
        return false; // así la celda se elige al instante
    }

    @Override
    public void onSettled() {
        invalidate();
    }
}
