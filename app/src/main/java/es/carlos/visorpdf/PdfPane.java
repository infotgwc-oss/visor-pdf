package es.carlos.visorpdf;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.pdf.PdfRenderer;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Visor de PDF con capa de anotaciones: firma, texto, dibujo, resaltado, tapar y marcas.
 */
public class PdfPane extends FrameLayout {

    static final int TOOL_NONE = 0, TOOL_INK = 1, TOOL_HIGHLIGHT = 2, TOOL_COVER = 3;
    private static final int MAX_BITMAP_W = 2200;

    interface Listener {
        void onPaneChanged();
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

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService ex = Executors.newSingleThreadExecutor();
    private final Object lock = new Object();

    private PdfRenderer renderer;
    private ParcelFileDescriptor pfd;

    private final RecyclerView list;
    private final HorizontalScrollView hsv;
    private final LinearLayoutManager lm;
    private final TextView pageInd;
    private Adapter adapter;

    private float scale = 1f;
    private float pendingFactor = 1f;
    private int paneW;
    private final ScaleGestureDetector sgd;

    private float[] aspect = new float[0];
    private final List<List<Annot>> annots = new ArrayList<>();
    private final List<Annot> history = new ArrayList<>();
    private Annot selected;
    private int tool = TOOL_NONE;
    private int penColor = 0xFF111111;
    private Listener listener;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public PdfPane(Context ctx) {
        super(ctx);
        setBackgroundColor(Color.rgb(40, 40, 44));
        paneW = getResources().getDisplayMetrics().widthPixels;

        selPaint.setStyle(Paint.Style.STROKE);
        selPaint.setColor(Color.rgb(41, 121, 255));
        selPaint.setStrokeWidth(4f);
        selPaint.setPathEffect(new DashPathEffect(new float[]{18f, 10f}, 0f));

        hsv = new HorizontalScrollView(ctx);
        hsv.setFillViewport(false);
        hsv.setHorizontalScrollBarEnabled(false);
        list = new RecyclerView(ctx);
        lm = new LinearLayoutManager(ctx);
        list.setLayoutManager(lm);
        list.setItemViewCacheSize(2);
        hsv.addView(list, new ViewGroup.LayoutParams(paneW, ViewGroup.LayoutParams.MATCH_PARENT));
        addView(hsv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        pageInd = new TextView(ctx);
        pageInd.setTextColor(Color.WHITE);
        pageInd.setBackgroundColor(Color.argb(170, 0, 0, 0));
        pageInd.setPadding(28, 10, 28, 10);
        pageInd.setTextSize(13);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.BOTTOM | android.view.Gravity.END);
        ip.setMargins(0, 0, 24, 36);
        addView(pageInd, ip);

        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView rv, int dx, int dy) {
                updateIndicator();
            }
        });

        sgd = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                pendingFactor *= d.getScaleFactor();
                return true;
            }

            @Override
            public void onScaleEnd(ScaleGestureDetector d) {
                float ns = Math.max(1f, Math.min(3f, scale * pendingFactor));
                pendingFactor = 1f;
                if (Math.abs(ns - scale) > 0.05f) {
                    scale = ns;
                    applyScale();
                }
            }
        });
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        sgd.onTouchEvent(ev);
        return super.dispatchTouchEvent(ev);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w > 0 && w != paneW) {
            paneW = w;
            if (adapter != null) applyScale();
        }
    }

    // ------------------------------------------------------------------ abrir / cerrar

    void setListener(Listener l) {
        listener = l;
    }

    void show(Opened o) {
        closeRenderer();
        synchronized (lock) {
            pfd = o.pfd;
            renderer = o.renderer;
        }
        aspect = o.aspect;
        annots.clear();
        history.clear();
        selected = null;
        tool = TOOL_NONE;
        for (int i = 0; i < aspect.length; i++) annots.add(new ArrayList<Annot>());
        scale = 1f;
        pendingFactor = 1f;
        adapter = new Adapter(aspect.length);
        list.setAdapter(adapter);
        applyScale();
        updateIndicator();
        fireChanged();
    }

    private void closeRenderer() {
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
    }

    /** Vacía el visor (se usa al pasar a un documento de Word). */
    void clear() {
        closeRenderer();
        adapter = null;
        list.setAdapter(null);
        annots.clear();
        history.clear();
        selected = null;
        tool = TOOL_NONE;
        pageInd.setVisibility(View.GONE);
    }

    void destroy() {
        closeRenderer();
        ex.shutdownNow();
    }

    private void applyScale() {
        ViewGroup.LayoutParams lp = list.getLayoutParams();
        lp.width = Math.round(paneW * scale);
        list.setLayoutParams(lp);
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    private void updateIndicator() {
        if (adapter == null || adapter.getItemCount() == 0) {
            pageInd.setVisibility(View.GONE);
            return;
        }
        int first = lm.findFirstVisibleItemPosition();
        if (first < 0) first = 0;
        pageInd.setVisibility(View.VISIBLE);
        pageInd.setText("Pág. " + (first + 1) + " / " + adapter.getItemCount());
    }

    // ------------------------------------------------------------------ herramientas

    int getTool() {
        return tool;
    }

    void setTool(int t) {
        tool = t;
        selected = null;
        invalidateAll();
        fireChanged();
    }

    int getPenColor() {
        return penColor;
    }

    Annot getSelected() {
        return selected;
    }

    void select(Annot a) {
        if (selected == a) return;
        selected = a;
        if (a != null) tool = TOOL_NONE;
        invalidateAll();
        fireChanged();
    }

    void recolor(int color) {
        penColor = color;
        if (selected != null && selected.type != Annot.SIGN && selected.type != Annot.RECT) {
            selected.color = color;
        }
        invalidateAll();
        fireChanged();
    }

    void scaleSelected(float f) {
        if (selected == null) return;
        float W = paneW * scale;
        float H = W * aspect[selected.page];
        selected.scaleBy(f, W, H);
        invalidateAll();
    }

    void deleteSelected() {
        if (selected == null) return;
        annots.get(selected.page).remove(selected);
        history.remove(selected);
        selected = null;
        invalidateAll();
        fireChanged();
    }

    boolean canUndo() {
        return !history.isEmpty();
    }

    void undo() {
        if (history.isEmpty()) return;
        Annot last = history.remove(history.size() - 1);
        annots.get(last.page).remove(last);
        if (selected == last) selected = null;
        invalidateAll();
        fireChanged();
    }

    boolean hasAnnots() {
        return !history.isEmpty();
    }

    /** Copia de las anotaciones por página, para guardarlas en otro hilo. */
    List<List<Annot>> snapshot() {
        List<List<Annot>> out = new ArrayList<>();
        for (List<Annot> l : annots) out.add(new ArrayList<>(l));
        return out;
    }

    /** Pone el elemento en el centro de lo que se ve en pantalla y lo deja seleccionado. */
    void addCentered(Annot a) {
        if (annots.isEmpty()) return;
        int pos = 0;
        float u = 0.5f, v = 0.5f;
        if (adapter != null && adapter.getItemCount() > 0) {
            float cx = Math.min(hsv.getScrollX() + hsv.getWidth() / 2f, list.getWidth() - 1f);
            float cy = list.getHeight() / 2f;
            View c = list.findChildViewUnder(cx, cy);
            if (c == null && list.getChildCount() > 0) c = list.getChildAt(0);
            if (c != null) {
                int p = list.getChildAdapterPosition(c);
                if (p >= 0) pos = p;
                u = clamp((cx - c.getLeft()) / Math.max(1, c.getWidth()), 0.2f, 0.8f);
                v = clamp((cy - c.getTop()) / Math.max(1, c.getHeight()), 0.15f, 0.85f);
            }
        }
        a.page = Math.min(pos, annots.size() - 1);
        if (a.type == Annot.TEXT) {
            a.u = Math.max(0.03f, u - 0.15f);
            a.v = v;
        } else {
            a.cu = u;
            a.cv = v;
        }
        annots.get(a.page).add(a);
        history.add(a);
        tool = TOOL_NONE;
        selected = a;
        invalidateAll();
        fireChanged();
    }

    void refresh() {
        invalidateAll();
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private void commit(Annot a) {
        annots.get(a.page).add(a);
        history.add(a);
        invalidateAll();
        fireChanged();
    }

    private Annot hitTest(int page, float x, float y, float W, float H) {
        if (page < 0 || page >= annots.size()) return null;
        List<Annot> l = annots.get(page);
        for (int i = l.size() - 1; i >= 0; i--) {
            if (l.get(i).hit(x, y, W, H)) return l.get(i);
        }
        return null;
    }

    private void invalidateAll() {
        for (int i = 0; i < list.getChildCount(); i++) list.getChildAt(i).invalidate();
    }

    private void fireChanged() {
        if (listener != null) listener.onPaneChanged();
    }

    // ------------------------------------------------------------------ página

    private final class PageView extends ImageView {
        int page;
        private Annot draft;
        private int gesture; // 0 nada, 1 trazo, 2 recuadro, 3 arrastrar
        private float lastX, lastY, downX, downY, startU, startV;
        private boolean moved;

        PageView(Context c) {
            super(c);
            setBackgroundColor(Color.WHITE);
            setScaleType(ScaleType.FIT_XY);
        }

        private void disallow(boolean b) {
            ViewParent p = getParent();
            if (p != null) p.requestDisallowInterceptTouchEvent(b);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float W = getWidth(), H = getHeight();
            if (W <= 0 || H <= 0 || page >= annots.size()) return;
            for (Annot a : annots.get(page)) a.draw(canvas, W, H, paint);
            if (draft != null) draft.draw(canvas, W, H, paint);
            if (selected != null && selected.page == page) {
                RectF bb = selected.bounds(W, H);
                bb.inset(-10f, -10f);
                canvas.drawRect(bb, selPaint);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            float W = getWidth(), H = getHeight();
            if (W <= 0 || H <= 0) return false;
            float x = ev.getX(), y = ev.getY();
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    moved = false;
                    downX = x;
                    downY = y;
                    lastX = x;
                    lastY = y;
                    gesture = 0;
                    draft = null;
                    if (tool == TOOL_INK) {
                        Annot a = new Annot(Annot.INK);
                        a.page = page;
                        a.color = penColor;
                        a.pts.add(new float[]{x / W, y / H});
                        draft = a;
                        gesture = 1;
                        disallow(true);
                        invalidate();
                        return true;
                    }
                    if (tool == TOOL_HIGHLIGHT || tool == TOOL_COVER) {
                        Annot a = new Annot(Annot.RECT);
                        a.page = page;
                        a.highlight = tool == TOOL_HIGHLIGHT;
                        startU = x / W;
                        startV = y / H;
                        a.l = a.r = startU;
                        a.t = a.b = startV;
                        draft = a;
                        gesture = 2;
                        disallow(true);
                        invalidate();
                        return true;
                    }
                    Annot hit = hitTest(page, x, y, W, H);
                    if (hit != null) {
                        select(hit);
                        gesture = 3;
                        disallow(true);
                    }
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (Math.abs(x - downX) > 12f || Math.abs(y - downY) > 12f) moved = true;
                    if (gesture == 1 && draft != null && ev.getPointerCount() == 1) {
                        float[] last = draft.pts.get(draft.pts.size() - 1);
                        float dx = (x / W - last[0]) * W, dy = (y / H - last[1]) * H;
                        if (dx * dx + dy * dy >= 4f) {
                            draft.pts.add(new float[]{x / W, y / H});
                            invalidate();
                        }
                    } else if (gesture == 2 && draft != null) {
                        draft.l = Math.min(startU, x / W);
                        draft.r = Math.max(startU, x / W);
                        draft.t = Math.min(startV, y / H);
                        draft.b = Math.max(startV, y / H);
                        invalidate();
                    } else if (gesture == 3 && selected != null) {
                        selected.moveBy((x - lastX) / W, (y - lastY) / H);
                        lastX = x;
                        lastY = y;
                        invalidate();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    if (gesture == 1 && draft != null) {
                        commit(draft);
                    } else if (gesture == 2 && draft != null) {
                        if ((draft.r - draft.l) * W > 12f && (draft.b - draft.t) * H > 8f) commit(draft);
                    } else if (gesture == 3) {
                        fireChanged();
                    } else if (!moved && tool == TOOL_NONE) {
                        select(null);
                    }
                    draft = null;
                    gesture = 0;
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_CANCEL: {
                    draft = null;
                    gesture = 0;
                    invalidate();
                    return true;
                }
                default:
                    return true;
            }
        }
    }

    private final class Adapter extends RecyclerView.Adapter<Adapter.VH> {
        private final int count;

        Adapter(int count) {
            this.count = count;
        }

        final class VH extends RecyclerView.ViewHolder {
            final PageView iv;

            VH(PageView v) {
                super(v);
                iv = v;
            }
        }

        @Override
        public VH onCreateViewHolder(ViewGroup parent, int type) {
            PageView iv = new PageView(parent.getContext());
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = 12;
            iv.setLayoutParams(lp);
            return new VH(iv);
        }

        @Override
        public void onBindViewHolder(final VH h, final int position) {
            final int w = Math.round(paneW * scale);
            final float asp = position < aspect.length ? aspect[position] : 1.41f;
            h.iv.page = position;
            h.iv.setImageBitmap(null);
            h.iv.setAdjustViewBounds(false);
            h.iv.setMinimumHeight(Math.round(w * asp));
            h.iv.setTag(position);
            ex.execute(new Runnable() {
                @Override
                public void run() {
                    Bitmap bmp;
                    try {
                        synchronized (lock) {
                            if (renderer == null) return;
                            PdfRenderer.Page page = renderer.openPage(position);
                            int bw = Math.min(w, MAX_BITMAP_W);
                            int bh = Math.max(1, Math.round(bw * (float) page.getHeight() / page.getWidth()));
                            bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                            bmp.eraseColor(Color.WHITE);
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            page.close();
                        }
                    } catch (Throwable e) {
                        return;
                    }
                    final Bitmap done = bmp;
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            Object tag = h.iv.getTag();
                            if (tag != null && (Integer) tag == position) {
                                h.iv.setMinimumHeight(0);
                                h.iv.setAdjustViewBounds(true);
                                h.iv.setImageBitmap(done);
                            }
                        }
                    });
                }
            });
        }

        @Override
        public int getItemCount() {
            return count;
        }
    }
}
