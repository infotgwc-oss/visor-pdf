package es.carlos.visorpdf;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.pdf.PdfRenderer;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Visor de páginas (un PDF o una imagen) con zoom continuo y capa de anotaciones:
 * firma, texto, dibujo, resaltado, tapar, marcas, goma y recorte.
 */
public class PdfPane extends FrameLayout {

    static final int TOOL_NONE = 0, TOOL_INK = 1, TOOL_HIGHLIGHT = 2, TOOL_COVER = 3,
            TOOL_ERASE = 4, TOOL_CROP = 5;

    static final float MAX_SCALE = 10f;
    private static final int MAX_IMAGE_UNDO = 4;

    interface Listener {
        void onPaneChanged();

        /** Toque sobre la página mientras se lee (sin herramientas ni nada seleccionado). */
        void onPaneTap();

        /** Texto elegido en el PDF: se copia, o se envía a otra app. */
        void onPaneText(String text, boolean send);

        void onPaneInfo(String msg);
    }

    /** Resultado de abrir un PDF (se hace fuera del hilo principal). */
    static final class Opened {
        File file;
        PdfRenderer renderer;
        ParcelFileDescriptor pfd;
        float[] aspect;
    }

    static Opened openFile(File f) throws IOException {
        Opened o = new Opened();
        o.file = f;
        o.pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        try {
            o.renderer = new PdfRenderer(o.pfd);
            int n = o.renderer.getPageCount();
            o.aspect = new float[n];
            for (int i = 0; i < n; i++) {
                PdfRenderer.Page p = o.renderer.openPage(i);
                o.aspect[i] = p.getWidth() == 0 ? 1.41f : (float) p.getHeight() / p.getWidth();
                p.close();
            }
        } catch (IOException | RuntimeException e) {
            try {
                o.pfd.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
        return o;
    }

    /** Un cambio que se puede deshacer y rehacer. */
    private static final class Act {
        final Runnable undo, redo;
        final boolean heavy; // guarda una copia de la imagen

        Act(Runnable undo, Runnable redo, boolean heavy) {
            this.undo = undo;
            this.redo = redo;
            this.heavy = heavy;
        }
    }

    /** Trozo de página dibujado con toda la nitidez para el zoom actual. */
    private static final class Patch {
        int page;
        RectF area; // en fracciones de página
        Bitmap bmp;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService ex = Executors.newSingleThreadExecutor();
    private final Object lock = new Object();

    private PdfRenderer renderer;
    private ParcelFileDescriptor pfd;
    private Bitmap image;          // modo imagen
    private Bitmap imagePreview;   // copia reducida si la pantalla no admite la original
    private ColorMatrix imageFilter;

    private final PageCanvas canvasView;
    private final TouchNav nav;
    private final TextView pageInd;

    // geometría: a escala 1 la página mide baseW de ancho
    private float[] aspect = new float[0];
    private float[] tops = new float[1];
    private float baseW = 1f, totalH = 1f;
    private float scale = 1f, offX, offY;
    private final float gap;
    private int viewW, viewH;

    private final LruCache<Integer, Bitmap> cache;
    private final Set<Integer> pending = new HashSet<>();
    private volatile int visFirst, visLast;
    private volatile int docToken;
    private int patchToken;
    private List<Patch> patches = new ArrayList<>();

    private final List<List<Annot>> annots = new ArrayList<>();
    private final ArrayList<Act> history = new ArrayList<>();
    private final ArrayList<Act> future = new ArrayList<>();
    private Act savedAt;
    private boolean lostSaved;
    private Annot selected;
    private int tool = TOOL_NONE;
    private int penColor = 0xFF111111;
    private float penWidth = 0.004f;
    private Listener listener;

    private final RectF crop = new RectF();
    private final float density;

    public PdfPane(Context ctx) {
        super(ctx);
        density = getResources().getDisplayMetrics().density;
        gap = 8 * density;
        setBackgroundColor(Color.rgb(40, 40, 44));

        int mb = android.os.Build.VERSION.SDK_INT >= 26
                ? 140 : (int) Math.min(100, Runtime.getRuntime().maxMemory() / 3 / 1048576);
        cache = new LruCache<Integer, Bitmap>(mb * 1024) {
            @Override
            protected int sizeOf(Integer k, Bitmap b) {
                return b.getByteCount() / 1024;
            }
        };

        canvasView = new PageCanvas(ctx);
        nav = new TouchNav(canvasView, canvasView);
        addView(canvasView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        pageInd = new TextView(ctx);
        pageInd.setTextColor(Color.WHITE);
        pageInd.setBackgroundColor(Color.argb(170, 0, 0, 0));
        pageInd.setPadding(28, 10, 28, 10);
        pageInd.setTextSize(13);
        pageInd.setVisibility(View.GONE);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        ip.setMargins(24, 0, 0, 36);
        addView(pageInd, ip);
    }

    // ------------------------------------------------------------------ abrir / cerrar

    void setListener(Listener l) {
        listener = l;
    }

    void show(Opened o) {
        reset();
        synchronized (lock) {
            pfd = o.pfd;
            renderer = o.renderer;
        }
        aspect = o.aspect;
        text = new PdfText(getContext(), o.file);
        start();
        canvasView.onSettled();
    }

    void showImage(Bitmap b) {
        reset();
        image = b;
        aspect = new float[]{(float) b.getHeight() / b.getWidth()};
        penWidth = 0.008f;
        start();
    }

    private void start() {
        for (int i = 0; i < aspect.length; i++) annots.add(new ArrayList<>());
        layoutPages();
        scale = 1f;
        offX = offY = 0;
        clampOffsets();
        canvasView.invalidate();
        updateIndicator();
        fireChanged();
    }

    private void reset() {
        docToken++;
        patchToken++;
        clearText();
        final PdfText oldText = text;
        text = null;
        texts.evictAll();
        textPending.clear();
        waitPress = null;
        if (oldText != null) textEx.execute(oldText::close);
        nav.cancelAll();
        synchronized (lock) {
            try {
                if (renderer != null) renderer.close();
            } catch (Exception ignored) {
            }
            try {
                if (pfd != null) pfd.close();
            } catch (Exception ignored) {
            }
            renderer = null;
            pfd = null;
        }
        image = null;
        imagePreview = null;
        imageFilter = null;
        cache.evictAll();
        pending.clear();
        patches = new ArrayList<>();
        aspect = new float[0];
        annots.clear();
        history.clear();
        future.clear();
        savedAt = null;
        lostSaved = false;
        selected = null;
        tool = TOOL_NONE;
        penWidth = 0.004f;
    }

    /** Vacía el visor (se usa al pasar a otro tipo de documento). */
    void clear() {
        reset();
        pageInd.setVisibility(View.GONE);
        canvasView.invalidate();
    }

    void destroy() {
        reset();
        ex.shutdownNow();
        textEx.shutdown();
    }

    // ------------------------------------------------------------------ texto del PDF

    private final ExecutorService textEx = Executors.newSingleThreadExecutor();
    private PdfText text;
    private final LruCache<Integer, PdfText.Page> texts = new LruCache<>(40);
    private final Set<Integer> textPending = new HashSet<>();
    private float[] waitPress; // pulsación larga hecha antes de tener el texto de la página
    // elección: de (página, letra) a (página, letra), las dos incluidas
    private long selA = -1, selB = -1, pivA, pivB;
    private android.view.ActionMode menu;

    private static long pos(int page, int i) {
        return (long) page << 32 | i;
    }

    private void requestText(final int p) {
        if (text == null || p < 0 || p >= aspect.length || texts.get(p) != null || !textPending.add(p)) return;
        final PdfText src = text;
        final int token = docToken;
        textEx.execute(() -> {
            if (token != docToken) return;
            PdfText.Page got;
            try {
                got = src.read(p);
            } catch (Throwable t) {
                got = new PdfText.Page(); // sin texto que copiar
            }
            final PdfText.Page g = got;
            main.post(() -> {
                if (token != docToken) return;
                textPending.remove(p);
                texts.put(p, g);
                if (waitPress != null && (int) waitPress[0] == p) {
                    float[] w = waitPress;
                    waitPress = null;
                    if (canvasView.pickWord(p, w[1], w[2])) canvasView.showMenu();
                }
                if (hasText()) canvasView.invalidate();
            });
        });
    }

    boolean hasText() {
        return selA >= 0;
    }

    void clearText() {
        if (menu != null) menu.finish();
        menu = null;
        if (selA < 0) return;
        selA = selB = -1;
        canvasView.invalidate();
    }

    /** Copia o envía el texto elegido. */
    private void takeSelection(boolean send) {
        if (hasText()) take(selA, selB, send);
    }

    /** Copia páginas enteras, de la a a la b. */
    void copyPages(int a, int b) {
        take(pos(a, 0), pos(b, Integer.MAX_VALUE), false);
    }

    private void take(final long a, final long b, final boolean send) {
        if (text == null) return;
        final PdfText src = text;
        final int token = docToken, p0 = (int) (a >> 32), p1 = (int) (b >> 32);
        textEx.execute(() -> {
            StringBuilder s = new StringBuilder();
            for (int p = p0; p <= p1 && token == docToken; p++) {
                try {
                    PdfText.Page t = texts.get(p);
                    if (t == null) t = src.read(p);
                    String part = t.slice(p == p0 ? (int) a : 0, p == p1 ? Math.min((int) b, t.text.length() - 1)
                            : t.text.length() - 1);
                    if (!part.isEmpty()) s.append(s.length() > 0 ? "\n" : "").append(part);
                } catch (Throwable ignored) {
                }
            }
            main.post(() -> {
                if (token != docToken || listener == null) return;
                clearText();
                if (s.length() == 0) listener.onPaneInfo(NO_TEXT);
                else listener.onPaneText(s.toString(), send);
            });
        });
    }

    private static final String NO_TEXT =
            "Aquí no hay texto que copiar: la página es una foto o un escaneo";

    // ------------------------------------------------------------------ geometría

    private void layoutPages() {
        int n = aspect.length;
        baseW = Math.max(1, viewW);
        if (image != null && viewH > 0) baseW = Math.max(1f, Math.min(viewW, viewH / aspect[0]));
        tops = new float[n + 1];
        float y = 0;
        for (int i = 0; i < n; i++) {
            tops[i] = y;
            y += baseW * aspect[i] + (i < n - 1 ? gap : 0);
        }
        tops[n] = y;
        totalH = Math.max(1f, y);
    }

    /** Lo más lejos que se puede alejar: varias páginas a la vez. */
    private float minScale() {
        if (image != null) return 0.5f;
        if (aspect.length == 0 || viewH == 0) return 0.3f;
        float whole = viewH / (baseW * aspect[0]);
        return Math.min(0.3f, whole * 0.5f);
    }

    private void clampOffsets() {
        float w = baseW * scale, h = totalH * scale;
        offX = w <= viewW ? (viewW - w) / 2f : clamp(offX, viewW - w, 0);
        offY = h <= viewH ? (viewH - h) / 2f : clamp(offY, viewH - h, 0);
    }

    private int pageAt(float screenY) {
        float y = (screenY - offY) / scale;
        int lo = 0, hi = aspect.length - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (tops[mid] <= y) lo = mid;
            else hi = mid - 1;
        }
        return Math.max(0, lo);
    }

    private float pageW() {
        return baseW * scale;
    }

    private float pageH(int p) {
        return baseW * aspect[p] * scale;
    }

    private float pageTop(int p) {
        return offY + tops[p] * scale;
    }

    float getScale() {
        return scale;
    }

    int currentPage() {
        return aspect.length == 0 ? 0 : pageAt(viewH / 2f);
    }

    int pageCount() {
        return aspect.length;
    }

    void goToPage(int p) {
        if (p < 0 || p >= aspect.length) return;
        nav.stop();
        offY = -tops[p] * scale;
        clampOffsets();
        moved();
        canvasView.onSettled();
    }

    void fitWidth() {
        zoomTo(1f, viewW / 2f, viewH / 2f);
    }

    private void zoomTo(float s, float fx, float fy) {
        nav.animateZoom(scale, clamp(s, minScale(), MAX_SCALE), fx, fy);
    }

    private void moved() {
        canvasView.invalidate();
        updateIndicator();
    }

    private void updateIndicator() {
        if (aspect.length == 0) {
            pageInd.setVisibility(View.GONE);
            return;
        }
        String z = Math.round(scale * 100) + " %";
        if (image != null) {
            pageInd.setVisibility(nav.isPinching() ? View.VISIBLE : View.GONE);
            pageInd.setText(z);
            return;
        }
        pageInd.setVisibility(View.VISIBLE);
        String t = "Pág. " + (currentPage() + 1) + " / " + aspect.length;
        if (nav.isPinching()) t += "  ·  " + z;
        if (!t.contentEquals(pageInd.getText())) pageInd.setText(t);
    }

    void setIndicatorClick(View.OnClickListener l) {
        pageInd.setOnClickListener(l);
    }

    // ------------------------------------------------------------------ dibujar páginas

    /** Dibuja una zona de la página como si esta midiera w x h píxeles. */
    private Bitmap renderPdf(int page, int w, int h, Rect area) {
        synchronized (lock) {
            if (renderer == null) return null;
            PdfRenderer.Page p = renderer.openPage(page);
            try {
                Bitmap b = Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888);
                b.eraseColor(Color.WHITE);
                Matrix m = new Matrix();
                m.setScale((float) w / p.getWidth(), (float) h / p.getHeight());
                m.postTranslate(-area.left, -area.top);
                p.render(b, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return b;
            } finally {
                p.close();
            }
        }
    }

    private void requestPage(final int page) {
        if (image != null || page < 0 || page >= aspect.length) return;
        if (cache.get(page) != null || !pending.add(page)) return;
        final int token = docToken;
        final int w = Math.max(1, Math.min(2200, Math.round(baseW)));
        final int h = Math.max(1, Math.round(w * aspect[page]));
        ex.execute(() -> {
            Bitmap b = null;
            boolean wanted = token == docToken && page >= visFirst - 1 && page <= visLast + 1;
            if (wanted) {
                try {
                    // una página larguísima se dibuja más pequeña para no agotar la memoria
                    float k = Math.min(1f, (float) Math.sqrt(12e6 / ((double) w * h)));
                    int rw = Math.max(1, Math.round(w * k)), rh = Math.max(1, Math.round(h * k));
                    b = renderPdf(page, rw, rh, new Rect(0, 0, rw, rh));
                } catch (Throwable ignored) {
                }
            }
            final Bitmap done = b;
            main.post(() -> {
                if (token != docToken) return;
                pending.remove(page);
                if (done != null) {
                    cache.put(page, done);
                    canvasView.invalidate();
                } else if (!wanted) {
                    canvasView.invalidate(); // si ha vuelto a hacer falta, se pide otra vez
                }
            });
        });
    }

    /** Al parar, se redibuja lo que se ve con la nitidez exacta de este zoom. */
    private final Runnable sharpen = new Runnable() {
        @Override
        public void run() {
            if (image != null || aspect.length == 0 || nav.isMoving()) return;
            final int token = docToken, pt = ++patchToken;
            if (scale <= 1.02f) {
                if (!patches.isEmpty()) {
                    patches = new ArrayList<>();
                    canvasView.invalidate();
                }
                return;
            }
            final List<int[]> jobs = new ArrayList<>(); // página, w, h, l, t, r, b
            int a = pageAt(0), b = pageAt(viewH);
            for (int p = a; p <= b; p++) {
                int w = Math.round(pageW()), h = Math.round(pageH(p));
                int l = Math.max(0, (int) Math.floor(-offX)), t = Math.max(0, (int) Math.floor(-pageTop(p)));
                int r = Math.min(w, (int) Math.ceil(viewW - offX));
                int bt = Math.min(h, (int) Math.ceil(viewH - pageTop(p)));
                if (r - l > 2 && bt - t > 2) jobs.add(new int[]{p, w, h, l, t, r, bt});
            }
            ex.execute(() -> {
                final List<Patch> out = new ArrayList<>();
                try {
                    for (int[] j : jobs) {
                        if (token != docToken || pt != patchToken) return;
                        Patch q = new Patch();
                        q.page = j[0];
                        q.area = new RectF((float) j[3] / j[1], (float) j[4] / j[2],
                                (float) j[5] / j[1], (float) j[6] / j[2]);
                        q.bmp = renderPdf(j[0], j[1], j[2], new Rect(j[3], j[4], j[5], j[6]));
                        if (q.bmp != null) out.add(q);
                    }
                } catch (Throwable e) {
                    return;
                }
                main.post(() -> {
                    if (token != docToken || pt != patchToken) return;
                    patches = out;
                    canvasView.invalidate();
                });
            });
        }
    };

    // ------------------------------------------------------------------ imagen

    boolean isImage() {
        return image != null;
    }

    Bitmap getImage() {
        return image;
    }

    /** Cambia los colores que se ven, sin tocar todavía la imagen. null = como está. */
    void previewFilter(ColorMatrix m) {
        imageFilter = m;
        canvasView.invalidate();
    }

    /** Sustituye la imagen (giro, recorte, ajuste…). Lo dibujado ya va incluido en la nueva. */
    void replaceImage(final Bitmap next) {
        if (image == null) return;
        final Bitmap prev = image;
        final List<Annot> old = new ArrayList<>(annots.get(0));
        Runnable redo = () -> setImage(next, new ArrayList<>());
        redo.run();
        push(new Act(() -> setImage(prev, old), redo, true));
    }

    private void setImage(Bitmap b, List<Annot> l) {
        image = b;
        imagePreview = null;
        imageFilter = null;
        aspect = new float[]{(float) b.getHeight() / b.getWidth()};
        annots.clear();
        annots.add(new ArrayList<>(l));
        selected = null;
        layoutPages();
        scale = 1f;
        clampOffsets();
        moved();
    }

    /** La imagen con todo lo dibujado encima. Se puede llamar desde otro hilo. */
    static Bitmap flatten(Bitmap src, List<Annot> list) {
        Bitmap out = src.copy(Bitmap.Config.ARGB_8888, true);
        if (out == null) throw new OutOfMemoryError();
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (Annot a : list) a.draw(c, out.getWidth(), out.getHeight(), p);
        return out;
    }

    RectF getCrop() {
        return new RectF(crop);
    }

    // ------------------------------------------------------------------ historial

    private void push(Act a) {
        history.add(a);
        if (savedAt != null && future.contains(savedAt)) lostSaved = true;
        future.clear();
        if (a.heavy) {
            int heavy = 0;
            for (int i = history.size() - 1; i >= 0; i--) {
                if (history.get(i).heavy && ++heavy > MAX_IMAGE_UNDO) {
                    if (savedAt == null || history.subList(0, i + 1).contains(savedAt)) lostSaved = true;
                    history.subList(0, i + 1).clear();
                    break;
                }
            }
        }
        canvasView.invalidate();
        fireChanged();
    }

    boolean canUndo() {
        return !history.isEmpty();
    }

    boolean canRedo() {
        return !future.isEmpty();
    }

    void undo() {
        if (history.isEmpty()) return;
        Act a = history.remove(history.size() - 1);
        selected = null;
        a.undo.run();
        future.add(a);
        canvasView.invalidate();
        fireChanged();
    }

    void redo() {
        if (future.isEmpty()) return;
        Act a = future.remove(future.size() - 1);
        selected = null;
        a.redo.run();
        history.add(a);
        canvasView.invalidate();
        fireChanged();
    }

    private Act top() {
        return history.isEmpty() ? null : history.get(history.size() - 1);
    }

    boolean hasChanges() {
        return lostSaved || top() != savedAt;
    }

    /** Marca que sirve para saber, al acabar de guardar, qué estado se guardó. */
    Object saveMark() {
        return top();
    }

    void markSaved(Object mark) {
        savedAt = (Act) mark;
        lostSaved = false;
    }

    // ------------------------------------------------------------------ herramientas

    int getTool() {
        return tool;
    }

    void setTool(int t) {
        clearText();
        boolean wasCrop = tool == TOOL_CROP;
        tool = t;
        selected = null;
        if (t == TOOL_CROP) {
            crop.set(0, 0, 1, 1);
            // la foto se encoge un poco: junto al borde, Android toma el gesto por «atrás»
            zoomTo(0.82f, viewW / 2f, viewH / 2f);
        } else if (wasCrop) {
            fitWidth();
        }
        canvasView.invalidate();
        fireChanged();
    }

    int getPenColor() {
        return penColor;
    }

    void penWider(float f) {
        penWidth = clamp(penWidth * f, 0.0015f, 0.08f);
        canvasView.showBrush();
    }

    Annot getSelected() {
        return selected;
    }

    void select(Annot a) {
        if (selected == a) return;
        selected = a;
        if (a != null) {
            tool = TOOL_NONE;
            clearText();
        }
        canvasView.invalidate();
        fireChanged();
    }

    /** Aplica un cambio a un elemento de forma que se pueda deshacer. */
    private void change(final Annot a, Runnable r) {
        final Annot before = a.copy();
        r.run();
        final Annot after = a.copy();
        push(new Act(() -> a.set(before), () -> a.set(after), false));
    }

    void recolor(final int color) {
        penColor = color;
        if (selected != null && selected.type != Annot.SIGN && selected.type != Annot.RECT) {
            final Annot s = selected;
            change(s, () -> s.color = color);
        }
        canvasView.invalidate();
        fireChanged();
    }

    void setText(final Annot a, final String s) {
        change(a, () -> a.text = s);
    }

    void scaleSelected(final float f) {
        if (selected == null) return;
        final Annot s = selected;
        final float w = pageW(), h = pageH(s.page);
        change(s, () -> s.scaleBy(f, w, h));
    }

    void deleteSelected() {
        if (selected == null) return;
        List<Annot> one = new ArrayList<>();
        one.add(selected);
        selected = null;
        remove(one);
    }

    private void remove(final List<Annot> gone) {
        final int[] idx = new int[gone.size()];
        for (int i = 0; i < idx.length; i++) {
            idx[i] = annots.get(gone.get(i).page).indexOf(gone.get(i));
            annots.get(gone.get(i).page).remove(gone.get(i));
        }
        push(new Act(() -> {
            for (int i = idx.length - 1; i >= 0; i--) {
                List<Annot> l = annots.get(gone.get(i).page);
                l.add(Math.max(0, Math.min(idx[i], l.size())), gone.get(i));
            }
        }, () -> {
            for (Annot a : gone) annots.get(a.page).remove(a);
        }, false));
    }

    boolean hasAnnots() {
        for (List<Annot> l : annots) if (!l.isEmpty()) return true;
        return false;
    }

    /** Copia de las anotaciones por página, para guardarlas en otro hilo. */
    List<List<Annot>> snapshot() {
        List<List<Annot>> out = new ArrayList<>();
        for (List<Annot> l : annots) {
            List<Annot> c = new ArrayList<>();
            for (Annot a : l) c.add(a.copy());
            out.add(c);
        }
        return out;
    }

    /** Pone el elemento en el centro de lo que se ve en pantalla y lo deja seleccionado. */
    void addCentered(Annot a) {
        if (annots.isEmpty()) return;
        int p = currentPage();
        float u = clamp((viewW / 2f - offX) / pageW(), 0.1f, 0.9f);
        float v = clamp((viewH / 2f - pageTop(p)) / pageH(p), 0.1f, 0.9f);
        // con mucho zoom, el elemento aparece a un tamaño razonable en pantalla
        float k = scale > 1f ? 1f / scale : 1f;
        a.page = p;
        if (a.type == Annot.TEXT) {
            a.size = Math.max(0.008f, a.size * k);
            a.u = Math.max(0.02f, u - 0.15f * k);
            a.v = v;
        } else {
            a.size = Math.max(0.02f, a.size * k);
            a.w = Math.max(0.05f, a.w * k);
            a.cu = u;
            a.cv = v;
        }
        tool = TOOL_NONE;
        selected = a;
        commit(a);
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private void commit(final Annot a) {
        annots.get(a.page).add(a);
        push(new Act(() -> annots.get(a.page).remove(a), () -> annots.get(a.page).add(a), false));
    }

    private Annot hitTest(int page, float x, float y) {
        if (page < 0 || page >= annots.size()) return null;
        List<Annot> l = annots.get(page);
        for (int i = l.size() - 1; i >= 0; i--) {
            if (l.get(i).hit(x - offX, y - pageTop(page), pageW(), pageH(page))) return l.get(i);
        }
        return null;
    }

    private void fireChanged() {
        if (listener != null) listener.onPaneChanged();
    }

    // ------------------------------------------------------------------ lienzo

    private final class PageCanvas extends View implements TouchNav.Host {
        private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint white = new Paint();
        private final Paint selPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dim = new Paint();
        private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rub = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF dst = new RectF();

        private static final int G_INK = 1, G_RECT = 2, G_MOVE = 3, G_ERASE = 4, G_CROP = 5, G_TEXT = 6;
        private int gesture, gPage;
        private Annot draft, before;
        private float gx, gy;
        private int cropEdges; // 1 izq, 2 arriba, 4 dcha, 8 abajo, 16 mover
        private final List<float[]> rubPts = new ArrayList<>();
        private long brushUntil;

        PageCanvas(Context c) {
            super(c);
            white.setColor(Color.WHITE);
            selPaint.setStyle(Paint.Style.STROKE);
            selPaint.setColor(Color.rgb(41, 121, 255));
            selPaint.setStrokeWidth(4f);
            selPaint.setPathEffect(new DashPathEffect(new float[]{18f, 10f}, 0f));
            dim.setColor(Color.argb(150, 0, 0, 0));
            frame.setColor(Color.WHITE);
            frame.setStyle(Paint.Style.STROKE);
            frame.setStrokeWidth(2 * density);
            rub.setColor(Color.argb(120, 255, 80, 80));
            rub.setStyle(Paint.Style.STROKE);
            rub.setStrokeCap(Paint.Cap.ROUND);
            rub.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            float fx = 0.5f, fy = 0;
            int p = 0;
            boolean had = aspect.length > 0 && viewW > 0 && viewH > 0;
            float mid = ow == w ? 0 : viewH / 2f; // al girar se conserva el centro
            if (had) {
                p = pageAt(mid);
                fx = (viewW / 2f - offX) / pageW();
                fy = (mid - pageTop(p)) / pageH(p);
            }
            viewW = w;
            viewH = h;
            if (aspect.length == 0) return;
            layoutPages();
            if (had) {
                offX = w / 2f - fx * pageW();
                offY = (ow == w ? 0 : h / 2f) - fy * pageH(p) - tops[p] * scale;
            }
            if (ow != w) {
                cache.evictAll();
                patches = new ArrayList<>();
            }
            clampOffsets();
            onSettled();
            post(PdfPane.this::updateIndicator);
        }

        @Override
        protected void onDraw(Canvas c) {
            if (aspect.length == 0) return;
            int a = pageAt(0), b = pageAt(viewH);
            visFirst = a;
            visLast = b;
            float w = pageW();
            for (int p = a; p <= b; p++) {
                float h = pageH(p), top = pageTop(p);
                dst.set(offX, top, offX + w, top + h);
                if (image != null) {
                    drawImage(c);
                } else {
                    c.drawRect(dst, white);
                    Bitmap base = cache.get(p);
                    if (base != null) c.drawBitmap(base, null, dst, bmpPaint);
                    else requestPage(p);
                    for (Patch q : patches) {
                        if (q.page != p) continue;
                        dst.set(offX + q.area.left * w, top + q.area.top * h,
                                offX + q.area.right * w, top + q.area.bottom * h);
                        c.drawBitmap(q.bmp, null, dst, bmpPaint);
                    }
                }
                c.save();
                c.clipRect(offX, top, offX + w, top + h);
                c.translate(offX, top);
                for (Annot n : annots.get(p)) n.draw(c, w, h, paint);
                if (draft != null && gPage == p) draft.draw(c, w, h, paint);
                c.restore();
                if (selected != null && selected.page == p) {
                    RectF bb = selected.bounds(w, h);
                    bb.offset(offX, top);
                    bb.inset(-10f, -10f);
                    c.drawRect(bb, selPaint);
                }
            }
            if (hasText()) drawText(c);
            if (image == null && !nav.isPinching()) {
                requestPage(b + 1);
                requestPage(a - 1);
            }
            if (gesture == G_ERASE && !rubPts.isEmpty()) {
                rub.setStrokeWidth(rubRadius() * 2);
                Path path = new Path();
                path.moveTo(rubPts.get(0)[0], rubPts.get(0)[1]);
                for (float[] q : rubPts) path.lineTo(q[0], q[1]);
                path.lineTo(gx + 0.1f, gy);
                c.drawPath(path, rub);
            }
            if (tool == TOOL_CROP) drawCrop(c);
            if (System.currentTimeMillis() < brushUntil) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(tool == TOOL_ERASE ? Color.argb(150, 255, 80, 80) : penColor);
                float r = tool == TOOL_ERASE ? rubRadius() : penWidth * w / 2f;
                c.drawCircle(viewW / 2f, viewH / 2f, r, paint);
                frame.setStrokeWidth(density);
                c.drawCircle(viewW / 2f, viewH / 2f, r + density, frame);
                frame.setStrokeWidth(2 * density);
            }
        }

        private void drawImage(Canvas c) {
            Bitmap b = image;
            int mw = c.getMaximumBitmapWidth(), mh = c.getMaximumBitmapHeight();
            if (c.isHardwareAccelerated() && (b.getWidth() > mw || b.getHeight() > mh)) {
                if (imagePreview == null) {
                    float k = Math.min((float) mw / b.getWidth(), (float) mh / b.getHeight());
                    imagePreview = Bitmap.createScaledBitmap(b, Math.max(1, (int) (b.getWidth() * k)),
                            Math.max(1, (int) (b.getHeight() * k)), true);
                }
                b = imagePreview;
            }
            bmpPaint.setColorFilter(imageFilter == null ? null : new ColorMatrixColorFilter(imageFilter));
            c.drawBitmap(b, null, dst, bmpPaint);
            bmpPaint.setColorFilter(null);
        }

        private RectF cropOnScreen() {
            float w = pageW(), h = pageH(0), t = pageTop(0);
            return new RectF(offX + crop.left * w, t + crop.top * h,
                    offX + crop.right * w, t + crop.bottom * h);
        }

        private void drawCrop(Canvas c) {
            RectF r = cropOnScreen();
            c.drawRect(0, 0, viewW, r.top, dim);
            c.drawRect(0, r.bottom, viewW, viewH, dim);
            c.drawRect(0, r.top, r.left, r.bottom, dim);
            c.drawRect(r.right, r.top, viewW, r.bottom, dim);
            c.drawRect(r, frame);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            float k = 8 * density;
            for (float x : new float[]{r.left, r.centerX(), r.right}) {
                for (float y : new float[]{r.top, r.centerY(), r.bottom}) {
                    if (x == r.centerX() && y == r.centerY()) continue;
                    c.drawCircle(x, y, k, paint);
                }
            }
        }

        void showBrush() {
            brushUntil = System.currentTimeMillis() + 900;
            invalidate();
            postDelayed(this::invalidate, 950);
        }

        /** Radio de la goma en pantalla. */
        private float rubRadius() {
            float k = penWidth / (image != null ? 0.008f : 0.004f);
            return clamp(12 * density * k, 3 * density, 70 * density);
        }

        // -------------------------------------------------------------- gestos

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            return aspect.length > 0 && nav.onTouch(ev);
        }

        @Override
        public boolean onGrab(float x, float y) {
            gPage = pageAt(y);
            gx = x;
            gy = y;
            gesture = 0;
            draft = null;
            float u = (x - offX) / pageW(), v = (y - pageTop(gPage)) / pageH(gPage);
            if (hasText() && grabHandle(x, y)) return true;
            if (tool == TOOL_INK) {
                draft = new Annot(Annot.INK);
                draft.page = gPage;
                draft.color = penColor;
                draft.strokeW = penWidth / Math.max(1f, scale);
                draft.pts.add(new float[]{u, v});
                gesture = G_INK;
            } else if (tool == TOOL_HIGHLIGHT || tool == TOOL_COVER) {
                draft = new Annot(Annot.RECT);
                draft.page = gPage;
                draft.highlight = tool == TOOL_HIGHLIGHT;
                draft.l = draft.r = u;
                draft.t = draft.b = v;
                gesture = G_RECT;
            } else if (tool == TOOL_ERASE) {
                rubPts.clear();
                rubPts.add(new float[]{x, y});
                gesture = G_ERASE;
            } else if (tool == TOOL_CROP) {
                RectF r = cropOnScreen();
                float s = 32 * density;
                cropEdges = 0;
                if (x > r.left - s && x < r.right + s && y > r.top - s && y < r.bottom + s) {
                    float in = Math.min(s, Math.min(r.width(), r.height()) / 3f);
                    if (x < r.left + in) cropEdges |= 1;
                    else if (x > r.right - in) cropEdges |= 4;
                    if (y < r.top + in) cropEdges |= 2;
                    else if (y > r.bottom - in) cropEdges |= 8;
                    if (cropEdges == 0) cropEdges = 16;
                }
                if (cropEdges == 0) return false;
                gesture = G_CROP;
            } else if (selected != null && selected.page == gPage
                    && selected.hit(x - offX, y - pageTop(gPage), pageW(), pageH(gPage))) {
                before = selected.copy();
                gesture = G_MOVE;
            }
            if (gesture != 0) invalidate();
            return gesture != 0;
        }

        @Override
        public void onGrabMove(float x, float y) {
            if (gesture == G_TEXT) {
                gx = x;
                gy = y;
                extend();
                removeCallbacks(edge);
                postOnAnimation(edge);
                return;
            }
            float w = pageW(), h = pageH(gPage);
            float u = clamp((x - offX) / w, 0f, 1f), v = clamp((y - pageTop(gPage)) / h, 0f, 1f);
            float du = (x - gx) / w, dv = (y - gy) / h;
            switch (gesture) {
                case G_INK: {
                    float[] last = draft.pts.get(draft.pts.size() - 1);
                    float dx = (u - last[0]) * w, dy = (v - last[1]) * h;
                    if (dx * dx + dy * dy < 4f) return;
                    draft.pts.add(new float[]{u, v});
                    break;
                }
                case G_RECT:
                    draft.r = u;
                    draft.b = v;
                    break;
                case G_MOVE:
                    if (selected == null) return;
                    selected.moveBy(du, dv);
                    break;
                case G_ERASE:
                    rubPts.add(new float[]{x, y});
                    break;
                case G_CROP: {
                    float mu = Math.min(0.9f, 48 * density / w), mv = Math.min(0.9f, 48 * density / h);
                    if (cropEdges == 16) {
                        du = clamp(du, -crop.left, 1 - crop.right);
                        dv = clamp(dv, -crop.top, 1 - crop.bottom);
                        crop.offset(du, dv);
                    }
                    if ((cropEdges & 1) != 0) crop.left = clamp(crop.left + du, 0, crop.right - mu);
                    if ((cropEdges & 4) != 0) crop.right = clamp(crop.right + du, crop.left + mu, 1);
                    if ((cropEdges & 2) != 0) crop.top = clamp(crop.top + dv, 0, crop.bottom - mv);
                    if ((cropEdges & 8) != 0) crop.bottom = clamp(crop.bottom + dv, crop.top + mv, 1);
                    break;
                }
                default:
            }
            gx = x;
            gy = y;
            invalidate();
        }

        @Override
        public void onGrabEnd(boolean cancelled) {
            final Annot d = draft;
            int g = gesture;
            draft = null;
            gesture = 0;
            if (g == G_TEXT) {
                removeCallbacks(edge);
                magnify(false);
                showMenu();
                onSettled();
                return;
            }
            float w = pageW(), h = aspect.length == 0 ? 1 : pageH(gPage);
            if (g == G_MOVE && selected != null) {
                final Annot s = selected, b = before, after = s.copy();
                if (cancelled) s.set(b);
                else if (!same(b, after)) push(new Act(() -> s.set(b), () -> s.set(after), false));
            } else if (!cancelled && g == G_INK) {
                commit(d);
            } else if (!cancelled && g == G_RECT) {
                float l = Math.min(d.l, d.r), r = Math.max(d.l, d.r);
                float t = Math.min(d.t, d.b), b = Math.max(d.t, d.b);
                d.l = l;
                d.r = r;
                d.t = t;
                d.b = b;
                if ((r - l) * w > 12f && (b - t) * h > 8f) commit(d);
            } else if (!cancelled && g == G_ERASE) {
                erase();
            }
            invalidate();
        }

        private boolean same(Annot a, Annot b) {
            RectF x = a.bounds(1000, 1000), y = b.bounds(1000, 1000);
            return Math.abs(x.left - y.left) < 0.5f && Math.abs(x.top - y.top) < 0.5f;
        }

        /** La goma quita lo que se ha dibujado; si no hay nada dibujado debajo, borra en la foto. */
        private void erase() {
            float w = pageW(), h = pageH(gPage), top = pageTop(gPage), rad = rubRadius();
            List<Annot> gone = new ArrayList<>();
            for (Annot a : annots.get(gPage)) {
                for (float[] q : rubPts) {
                    if (a.touches(q[0] - offX, q[1] - top, rad, w, h)) {
                        gone.add(a);
                        break;
                    }
                }
            }
            if (!gone.isEmpty()) {
                remove(gone);
                return;
            }
            if (image == null) return;
            float k = image.getWidth() / w;
            List<float[]> pts = new ArrayList<>();
            for (float[] q : rubPts) pts.add(new float[]{(q[0] - offX) * k, (q[1] - top) * k});
            final Bitmap target = image;
            ImageOps.Healed healed = null;
            try {
                healed = ImageOps.heal(target, pts, rad * k);
            } catch (OutOfMemoryError ignored) {
            }
            if (healed == null) return;
            final ImageOps.Healed r = healed;
            Runnable redo = () -> {
                r.put(target, r.after);
                imagePreview = null;
            };
            redo.run();
            push(new Act(() -> {
                r.put(target, r.before);
                imagePreview = null;
            }, redo, false));
        }

        @Override
        public void onPan(float dx, float dy) {
            float ox = offX, oy = offY;
            offX += dx;
            offY += dy;
            clampOffsets();
            if (ox != offX || oy != offY) moved();
        }

        @Override
        public void onZoom(float f, float fx, float fy) {
            float ns = clamp(scale * f, minScale(), MAX_SCALE);
            float k = ns / scale;
            if (k != 1f) {
                offX = fx - (fx - offX) * k;
                offY = fy - (fy - offY) * k;
                scale = ns;
            }
            clampOffsets();
            moved();
        }

        @Override
        public void onTap(float x, float y) {
            if (aspect.length == 0 || tool != TOOL_NONE) return;
            if (hasText()) {
                if (onSelection(x, y)) showMenu();
                else clearText();
                return;
            }
            Annot hit = hitTest(pageAt(y), x, y);
            if (hit != null) select(hit);
            else if (selected != null) select(null);
            else if (listener != null) listener.onPaneTap();
        }

        @Override
        public void onDoubleTap(float x, float y) {
            if (tool != TOOL_NONE) return;
            // de lejos o ampliado vuelve a ajustar; ajustado, acerca justo donde se toca
            zoomTo(Math.abs(scale - 1f) > 0.05f ? 1f : 2.5f, x, y);
        }

        @Override
        public boolean onLongPress(float x, float y) {
            if (text == null || image != null || tool != TOOL_NONE || aspect.length == 0) return false;
            int p = pageAt(y);
            if (hitTest(p, x, y) != null) return false;
            float u = (x - offX) / pageW(), v = (y - pageTop(p)) / pageH(p);
            if (texts.get(p) == null) {
                waitPress = new float[]{p, u, v};
                requestText(p);
                return false;
            }
            if (!pickWord(p, u, v)) return false;
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            grabDX = grabDY = 0;
            gx = x;
            gy = y;
            gesture = G_TEXT;
            return true;
        }

        // -------------------------------------------------------------- elegir texto

        private float grabDX, grabDY; // del dedo a la letra que se arrastra
        private final Paint mark = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Object lens;

        private final Runnable edge = new Runnable() {
            @Override
            public void run() {
                if (gesture != G_TEXT) return;
                float m = 56 * density, d = gy < m ? m - gy : gy > viewH - m ? viewH - m - gy : 0;
                if (d == 0) return;
                onPan(0, clamp(d / 4f, -14 * density, 14 * density));
                extend();
                postOnAnimation(this);
            }
        };

        /** Elige la palabra que hay en ese punto de la página. */
        boolean pickWord(int p, float u, float v) {
            PdfText.Page t = texts.get(p);
            if (t == null) return false;
            int i = t.nearest(u, v, aspect[p], 22 * density / pageW());
            if (i < 0) {
                if (t.empty() && listener != null) listener.onPaneInfo(NO_TEXT);
                return false;
            }
            if (selected != null) select(null);
            if (menu != null) menu.finish();
            int[] w = t.word(i);
            selA = pivA = pos(p, w[0]);
            selB = pivB = pos(p, w[1]);
            invalidate();
            return true;
        }

        /** Lleva el extremo que se arrastra hasta la letra más cercana al dedo. */
        private void extend() {
            float x = gx + grabDX, y = gy + grabDY;
            int p = pageAt(y);
            PdfText.Page t = texts.get(p);
            if (t == null) {
                requestText(p);
                return;
            }
            int i = t.nearest((x - offX) / pageW(), (y - pageTop(p)) / pageH(p), aspect[p], 0);
            if (i < 0) return;
            long q = pos(p, i), a = Math.min(q, pivA), b = Math.max(q, pivB);
            if (a != selA || b != selB) {
                selA = a;
                selB = b;
                if (android.os.Build.VERSION.SDK_INT >= 27) {
                    performHapticFeedback(android.view.HapticFeedbackConstants.TEXT_HANDLE_MOVE);
                }
            }
            invalidate();
            magnify(true);
        }

        private void magnify(boolean on) {
            if (android.os.Build.VERSION.SDK_INT < 28) return;
            android.widget.Magnifier m = (android.widget.Magnifier) lens;
            if (on) {
                if (m == null) lens = m = new android.widget.Magnifier(this);
                m.show(clamp(gx + grabDX, 0, viewW), clamp(gy + grabDY, 0, viewH));
            } else if (m != null) {
                m.dismiss();
                lens = null;
            }
        }

        /** Rectángulo en pantalla de una letra; null si su página aún no está leída. */
        private RectF charBox(long q) {
            int p = (int) (q >> 32), i = (int) q;
            PdfText.Page t = p < aspect.length ? texts.get(p) : null;
            if (t == null || !t.has(i)) return null;
            float w = pageW(), h = pageH(p), top = pageTop(p);
            return new RectF(offX + t.box[i * 4] * w, top + t.box[i * 4 + 1] * h,
                    offX + t.box[i * 4 + 2] * w, top + t.box[i * 4 + 3] * h);
        }

        /** Zonas elegidas a la vista, una por renglón. */
        private List<RectF> selection() {
            List<RectF> out = new ArrayList<>();
            int p0 = (int) (selA >> 32), p1 = (int) (selB >> 32);
            for (int p = Math.max(p0, pageAt(0)); p <= Math.min(p1, pageAt(viewH)); p++) {
                PdfText.Page t = texts.get(p);
                if (t == null) {
                    requestText(p);
                    continue;
                }
                int a = p == p0 ? (int) selA : 0, b = p == p1 ? (int) selB : t.text.length() - 1;
                RectF r = null;
                int line = -1;
                for (int i = a; i <= b; i++) {
                    if (!t.has(i)) continue;
                    RectF q = charBox(pos(p, i));
                    if (r == null || t.line[i] != line) {
                        out.add(r = q);
                        line = t.line[i];
                    } else {
                        r.union(q);
                    }
                }
            }
            return out;
        }

        private void drawText(Canvas c) {
            mark.setColor(Color.argb(80, 41, 121, 255));
            for (RectF r : selection()) c.drawRect(r, mark);
            mark.setColor(Color.rgb(41, 121, 255));
            float k = 10 * density;
            RectF a = charBox(selA), b = charBox(selB);
            if (a != null) {
                c.drawRect(a.left - density, a.top, a.left + density, a.bottom + k, mark);
                c.drawCircle(a.left, a.bottom + k, k, mark);
            }
            if (b != null) {
                c.drawRect(b.right - density, b.top, b.right + density, b.bottom + k, mark);
                c.drawCircle(b.right, b.bottom + k, k, mark);
            }
        }

        private boolean grabHandle(float x, float y) {
            RectF a = charBox(selA), b = charBox(selB);
            float k = 10 * density, max = 30 * density;
            float da = a == null ? 1e9f : (float) Math.hypot(x - a.left, y - a.bottom - k);
            float db = b == null ? 1e9f : (float) Math.hypot(x - b.right, y - b.bottom - k);
            if (Math.min(da, db) > max) return false;
            boolean end = db <= da;
            RectF r = end ? b : a;
            pivA = pivB = end ? selA : selB;
            grabDX = (end ? r.right - density : r.left + density) - x;
            grabDY = r.centerY() - y;
            gx = x;
            gy = y;
            gesture = G_TEXT;
            if (menu != null) menu.finish();
            return true;
        }

        private boolean onSelection(float x, float y) {
            for (RectF r : selection()) {
                if (x > r.left - 8 * density && x < r.right + 8 * density
                        && y > r.top - 8 * density && y < r.bottom + 8 * density) return true;
            }
            return false;
        }

        void showMenu() {
            if (!hasText()) return;
            if (menu != null) menu.finish();
            menu = startActionMode(new android.view.ActionMode.Callback2() {
                @Override
                public boolean onCreateActionMode(android.view.ActionMode m, android.view.Menu l) {
                    l.add(0, 1, 0, "Copiar");
                    l.add(0, 2, 1, "Toda la página");
                    l.add(0, 3, 2, "Enviar");
                    return true;
                }

                @Override
                public boolean onPrepareActionMode(android.view.ActionMode m, android.view.Menu l) {
                    return false;
                }

                @Override
                public boolean onActionItemClicked(android.view.ActionMode m, android.view.MenuItem i) {
                    if (i.getItemId() == 2) {
                        int p = (int) (selB >> 32);
                        PdfText.Page t = texts.get(p);
                        if (t == null || t.empty()) return true;
                        selA = pos(p, t.first());
                        selB = pos(p, t.last());
                        PageCanvas.this.invalidate();
                        m.invalidateContentRect();
                    } else {
                        takeSelection(i.getItemId() == 3);
                    }
                    return true;
                }

                @Override
                public void onDestroyActionMode(android.view.ActionMode m) {
                    if (menu == m) menu = null;
                }

                @Override
                public void onGetContentRect(android.view.ActionMode m, View v, Rect out) {
                    RectF u = null;
                    for (RectF r : selection()) {
                        if (u == null) u = new RectF(r);
                        else u.union(r);
                    }
                    if (u == null) u = new RectF(0, viewH / 2f, viewW, viewH / 2f);
                    out.set((int) clamp(u.left, 0, viewW), (int) clamp(u.top, 0, viewH),
                            (int) clamp(u.right, 0, viewW), (int) clamp(u.bottom + 22 * density, 0, viewH));
                }
            }, android.view.ActionMode.TYPE_FLOATING);
        }

        @Override
        public boolean wantsDoubleTap(float x, float y) {
            return tool == TOOL_NONE && selected == null && !hasText() && hitTest(pageAt(y), x, y) == null;
        }

        @Override
        public void onSettled() {
            updateIndicator();
            invalidate();
            removeCallbacks(sharpen);
            postDelayed(sharpen, 60);
            if (menu != null) menu.invalidateContentRect();
            if (text != null) for (int p = pageAt(0), z = Math.min(p + 3, pageAt(viewH)); p <= z; p++) requestText(p);
        }
    }
}
