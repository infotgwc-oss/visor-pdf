package es.carlos.visorpdf;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_PICK = 1;
    private static final int MAX_BITMAP_W = 2200;

    private final ExecutorService ex = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private PdfRenderer renderer;
    private ParcelFileDescriptor pfd;
    private final Object lock = new Object();

    private RecyclerView list;
    private HorizontalScrollView hsv;
    private LinearLayoutManager lm;
    private Adapter adapter;
    private TextView emptyText;
    private Button pickBtn;
    private TextView pageInd;

    private float scale = 1f;
    private float pendingFactor = 1f;
    private int screenW;
    private ScaleGestureDetector sgd;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        screenW = getResources().getDisplayMetrics().widthPixels;

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(40, 40, 44));

        hsv = new HorizontalScrollView(this);
        hsv.setFillViewport(false);
        hsv.setHorizontalScrollBarEnabled(false);
        list = new RecyclerView(this);
        lm = new LinearLayoutManager(this);
        list.setLayoutManager(lm);
        list.setItemViewCacheSize(2);
        hsv.addView(list, new ViewGroup.LayoutParams(screenW, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(hsv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        hsv.setVisibility(View.GONE);

        emptyText = new TextView(this);
        emptyText.setText("Visor de PDF\nSin anuncios. Abre un PDF desde WhatsApp\no elígelo aquí.");
        emptyText.setTextColor(Color.WHITE);
        emptyText.setTextSize(18);
        emptyText.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams ep = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        ep.bottomMargin = 200;
        root.addView(emptyText, ep);

        pickBtn = new Button(this);
        pickBtn.setText("Elegir PDF");
        pickBtn.setOnClickListener(v -> pick());
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        bp.topMargin = 160;
        root.addView(pickBtn, bp);

        pageInd = new TextView(this);
        pageInd.setTextColor(Color.WHITE);
        pageInd.setBackgroundColor(Color.argb(170, 0, 0, 0));
        pageInd.setPadding(28, 10, 28, 10);
        pageInd.setTextSize(13);
        pageInd.setVisibility(View.GONE);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        ip.setMargins(0, 0, 24, 48);
        root.addView(pageInd, ip);

        setContentView(root);

        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView rv, int dx, int dy) {
                updateIndicator();
            }
        });

        sgd = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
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

        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        sgd.onTouchEvent(ev);
        return super.dispatchTouchEvent(ev);
    }

    private void pick() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/pdf");
        startActivityForResult(i, REQ_PICK);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK && res == RESULT_OK && data != null && data.getData() != null) {
            open(data.getData());
        }
    }

    @SuppressWarnings("deprecation")
    private void handleIntent(Intent intent) {
        if (intent == null) return;
        Uri uri = null;
        String action = intent.getAction();
        if (Intent.ACTION_VIEW.equals(action)) {
            uri = intent.getData();
        } else if (Intent.ACTION_SEND.equals(action)) {
            uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        }
        if (uri != null) open(uri);
    }

    private void open(final Uri uri) {
        ex.execute(() -> {
            try {
                // Copiamos a cache: PdfRenderer necesita un archivo con acceso aleatorio.
                File f = new File(getCacheDir(), "actual.pdf");
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(f)) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                final ParcelFileDescriptor newPfd =
                        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
                final PdfRenderer newRenderer = new PdfRenderer(newPfd);
                main.post(() -> show(newPfd, newRenderer));
            } catch (Exception e) {
                main.post(() -> Toast.makeText(this,
                        "No he podido abrir ese PDF", Toast.LENGTH_LONG).show());
            }
        });
    }

    private void show(ParcelFileDescriptor newPfd, PdfRenderer newRenderer) {
        closeRenderer();
        synchronized (lock) {
            pfd = newPfd;
            renderer = newRenderer;
        }
        scale = 1f;
        emptyText.setVisibility(View.GONE);
        pickBtn.setVisibility(View.GONE);
        hsv.setVisibility(View.VISIBLE);
        pageInd.setVisibility(View.VISIBLE);
        adapter = new Adapter();
        list.setAdapter(adapter);
        applyScale();
        updateIndicator();
    }

    private void applyScale() {
        ViewGroup.LayoutParams lp = list.getLayoutParams();
        lp.width = Math.round(screenW * scale);
        list.setLayoutParams(lp);
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    private void updateIndicator() {
        if (renderer == null) return;
        int first = lm.findFirstVisibleItemPosition();
        if (first < 0) first = 0;
        pageInd.setText("Pág. " + (first + 1) + " / " + adapter.getItemCount());
    }

    private void closeRenderer() {
        synchronized (lock) {
            try { if (renderer != null) renderer.close(); } catch (Exception ignored) { }
            try { if (pfd != null) pfd.close(); } catch (Exception ignored) { }
            renderer = null;
            pfd = null;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        closeRenderer();
        ex.shutdownNow();
    }

    private class Adapter extends RecyclerView.Adapter<Adapter.VH> {
        private final int count;

        Adapter() {
            synchronized (lock) {
                count = renderer == null ? 0 : renderer.getPageCount();
            }
        }

        class VH extends RecyclerView.ViewHolder {
            final ImageView iv;
            VH(ImageView v) {
                super(v);
                iv = v;
            }
        }

        @Override
        public VH onCreateViewHolder(ViewGroup parent, int type) {
            ImageView iv = new ImageView(parent.getContext());
            iv.setBackgroundColor(Color.WHITE);
            iv.setScaleType(ImageView.ScaleType.FIT_XY);
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = 12;
            iv.setLayoutParams(lp);
            return new VH(iv);
        }

        @Override
        public void onBindViewHolder(final VH h, final int position) {
            final int w = Math.round(screenW * scale);
            h.iv.setImageBitmap(null);
            h.iv.setMinimumHeight(Math.round(w * 1.41f));
            h.iv.setTag(position);
            ex.execute(() -> {
                Bitmap bmp = null;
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
                } catch (Exception e) {
                    return;
                }
                final Bitmap done = bmp;
                main.post(() -> {
                    Object tag = h.iv.getTag();
                    if (tag != null && (Integer) tag == position) {
                        h.iv.setMinimumHeight(0);
                        h.iv.setAdjustViewBounds(true);
                        h.iv.setImageBitmap(done);
                    }
                });
            });
        }

        @Override
        public int getItemCount() {
            return count;
        }
    }
}
