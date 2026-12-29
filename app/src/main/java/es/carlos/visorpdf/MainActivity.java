package es.carlos.visorpdf;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class MainActivity extends Activity {

    private static final int REQ_PICK = 1, REQ_SAVE_PDF = 2, REQ_SAVE_DOCX = 3,
            REQ_SAVE_XLSX = 4, REQ_SAVE_IMAGE = 5, REQ_DELETE = 6, REQ_PERMISSION = 7;
    private static final String MIME_DOCX =
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final String MIME_XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private static final String MIME_XLSM = "application/vnd.ms-excel.sheet.macroEnabled.12";
    private static final int MODE_NONE = 0, MODE_PDF = 1, MODE_DOCX = 2, MODE_XLSX = 3, MODE_IMAGE = 4,
            MODE_GALLERY = 5;
    private static final int KIND_UNKNOWN = 0, KIND_PDF = 1, KIND_DOCX = 2, KIND_OLD = 3, KIND_XLSX = 4,
            KIND_IMAGE = 5;

    private static final int C_BG = Color.rgb(40, 40, 44);
    private static final int C_BAR = Color.rgb(28, 28, 32);
    private static final int C_CTX = Color.rgb(52, 52, 62);
    private static final int C_ACCENT = Color.rgb(41, 121, 255);

    private final ExecutorService ex = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicInteger counter = new AtomicInteger();
    private float density;

    private FrameLayout frame;
    private LinearLayout emptyView;
    private PdfPane pdfPane;
    private DocxView docxView;
    private TextView title;
    private Button btnSave, btnShare;
    private HorizontalScrollView bottomScroll, ctxScroll;
    private LinearLayout bottomBar, ctxBar;
    private Button btnInk, btnHi, btnCover;

    private int mode = MODE_NONE;
    private String displayName = "";
    private String baseName = "documento";
    private File pdfFile, docxFile;
    private boolean pdfFromDocx;
    private boolean signAfterOpen;

    private LinearLayout topBar;
    private ExcelPane excelPane;
    private GalleryView gallery;
    private boolean fromGallery, fullscreen, wasDirtyDocx;
    private File xlsxFile;
    private Uri imageUri;
    private boolean imagePng;
    private Button btnHome, btnFull, btnErase, btnCrop;
    private TextView btnExitFull;
    private LinearLayout adjustPanel;
    private Runnable afterSave;

    private interface TextResult {
        void got(String s);
    }

    private static final String APP = "PDF y Word";

    // ------------------------------------------------------------------ construcción de la pantalla

    /** Copias de documentos que quedaron de la última vez. */
    private void cleanCache() {
        File[] l = getCacheDir().listFiles();
        if (l == null) return;
        for (File f : l) if (f.isFile() && f.getName().matches("(in|doc|conv)_.*")) f.delete();
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        density = getResources().getDisplayMetrics().density;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);

        LinearLayout top = new LinearLayout(this);
        topBar = top;
        top.setBaselineAligned(false);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(C_BAR);
        top.setPadding(dp(14), 0, dp(4), 0);
        btnHome = barBtn("‹", v -> goBack());
        btnHome.setTextSize(26);
        btnHome.setPadding(dp(4), dp(4), dp(14), dp(8));
        btnHome.setContentDescription("Atrás");
        top.addView(btnHome);
        title = new TextView(this);
        title.setText(APP);
        title.setTextColor(Color.WHITE);
        title.setTextSize(16);
        title.setSingleLine(true);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(title, new LinearLayout.LayoutParams(0, dp(52), 1f));
        Button btnOpen = barBtn("📂", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pick();
            }
        });
        btnOpen.setTextSize(20);
        btnSave = barBtn("💾", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                askSave();
            }
        });
        btnSave.setTextSize(20);
        btnShare = barBtn("📤", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                share();
            }
        });
        btnShare.setTextSize(20);
        btnFull = barBtn("⛶", v -> setFullscreen(true));
        btnFull.setTextSize(20);
        btnFull.setContentDescription("Pantalla completa");
        btnOpen.setContentDescription("Abrir archivo");
        btnSave.setContentDescription("Guardar");
        btnShare.setContentDescription("Enviar");
        top.addView(btnFull);
        top.addView(btnOpen);
        top.addView(btnSave);
        top.addView(btnShare);
        root.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        frame = new FrameLayout(this);
        root.addView(frame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        buildEmpty();
        btnExitFull = new TextView(this);
        btnExitFull.setText("✕");
        btnExitFull.setContentDescription("Salir de pantalla completa");
        btnExitFull.setTextColor(Color.WHITE);
        btnExitFull.setTextSize(18);
        btnExitFull.setGravity(Gravity.CENTER);
        GradientDrawable eg = new GradientDrawable();
        eg.setShape(GradientDrawable.OVAL);
        eg.setColor(Color.argb(130, 0, 0, 0));
        btnExitFull.setBackground(eg);
        btnExitFull.setElevation(dp(8));
        btnExitFull.setVisibility(View.GONE);
        btnExitFull.setOnClickListener(v -> setFullscreen(false));
        FrameLayout.LayoutParams el = new FrameLayout.LayoutParams(dp(42), dp(42), Gravity.TOP | Gravity.END);
        el.setMargins(0, dp(12), dp(12), 0);
        frame.addView(btnExitFull, el);

        ctxBar = new LinearLayout(this);
        ctxBar.setOrientation(LinearLayout.HORIZONTAL);
        ctxBar.setGravity(Gravity.CENTER_VERTICAL);
        ctxScroll = new HorizontalScrollView(this);
        ctxScroll.setHorizontalScrollBarEnabled(false);
        ctxScroll.setBackgroundColor(C_CTX);
        ctxScroll.addView(ctxBar);
        ctxScroll.setVisibility(View.GONE);
        root.addView(ctxScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        adjustPanel = new LinearLayout(this);
        adjustPanel.setOrientation(LinearLayout.VERTICAL);
        adjustPanel.setBackgroundColor(C_CTX);
        adjustPanel.setPadding(dp(14), dp(8), dp(14), dp(4));
        adjustPanel.setVisibility(View.GONE);
        root.addView(adjustPanel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        bottomScroll = new HorizontalScrollView(this);
        bottomScroll.setHorizontalScrollBarEnabled(false);
        bottomScroll.setBackgroundColor(C_BAR);
        bottomScroll.addView(bottomBar);
        bottomScroll.setVisibility(View.GONE);
        root.addView(bottomScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            // a pantalla completa se aprovecha también la zona de la cámara
            WindowManager.LayoutParams wl = getWindow().getAttributes();
            wl.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(wl);
        }
        cleanCache();
        rebuildBars();
        handleIntent(getIntent());
    }

    private void buildEmpty() {
        emptyView = new LinearLayout(this);
        emptyView.setOrientation(LinearLayout.VERTICAL);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(24), dp(24), dp(24), dp(24));
        TextView t1 = new TextView(this);
        t1.setText(APP);
        t1.setTextColor(Color.WHITE);
        t1.setTextSize(26);
        t1.setGravity(Gravity.CENTER);
        TextView t2 = new TextView(this);
        t2.setText("PDF, Word, Excel e imágenes.\nÁbrelos, edítalos y envíalos. Sin anuncios.");
        t2.setTextColor(Color.rgb(205, 205, 210));
        t2.setTextSize(16);
        t2.setGravity(Gravity.CENTER);
        t2.setPadding(0, dp(12), 0, dp(24));
        Button open = new Button(this);
        open.setText("Abrir archivo");
        open.setAllCaps(false);
        open.setTextColor(Color.WHITE);
        open.setTextSize(17);
        open.setBackgroundColor(C_ACCENT);
        open.setPadding(dp(28), dp(12), dp(28), dp(12));
        open.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pick();
            }
        });
        emptyView.addView(t1);
        emptyView.addView(t2);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(dp(260), dp(56));
        bl.bottomMargin = dp(14);
        emptyView.addView(open, bl);
        Button pics = new Button(this);
        pics.setText("Mis imágenes");
        pics.setAllCaps(false);
        pics.setTextColor(Color.WHITE);
        pics.setTextSize(17);
        pics.setBackgroundColor(Color.rgb(40, 140, 95));
        pics.setOnClickListener(v -> showGallery());
        emptyView.addView(pics, new LinearLayout.LayoutParams(dp(260), dp(56)));
        frame.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private Button barBtn(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        if (label.equals("−")) b.setContentDescription("Más fino");
        if (label.equals("+")) b.setContentDescription("Más grueso");
        b.setTextSize(label.equals("−") || label.equals("+") ? 22 : 14);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(12), dp(12), dp(12), dp(12));
        b.setOnClickListener(l);
        return b;
    }

    private void setActive(Button b, boolean on) {
        if (b != null) b.setBackgroundColor(on ? C_ACCENT : Color.TRANSPARENT);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void toastLong(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private void postToast(final String s, final boolean longer) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (longer) toastLong(s);
                else toast(s);
            }
        });
    }

    // ------------------------------------------------------------------ barras de herramientas

    private void rebuildBars() {
        bottomBar.removeAllViews();
        btnInk = null;
        btnHi = null;
        btnCover = null;
        btnErase = null;
        btnCrop = null;

        if (mode == MODE_IMAGE) {
            imageBar();
        } else if (mode == MODE_XLSX) {
            excelBar();
        } else if (mode == MODE_PDF) {
            bottomBar.addView(barBtn("📋 Copiar", v -> copyMenu()));
            bottomBar.addView(barBtn("✍ Firmar", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    startSign();
                }
            }));
            bottomBar.addView(barBtn("Aa Texto", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    addText();
                }
            }));
            bottomBar.addView(barBtn("📅 Fecha", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    addDate();
                }
            }));
            bottomBar.addView(barBtn("✓", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    addStamp(false);
                }
            }));
            bottomBar.addView(barBtn("✗", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    addStamp(true);
                }
            }));
            btnInk = barBtn("✏ Dibujar", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleTool(PdfPane.TOOL_INK);
                }
            });
            btnHi = barBtn("🖍 Resaltar", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleTool(PdfPane.TOOL_HIGHLIGHT);
                }
            });
            btnCover = barBtn("⬜ Tapar", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleTool(PdfPane.TOOL_COVER);
                }
            });
            bottomBar.addView(btnInk);
            bottomBar.addView(btnHi);
            bottomBar.addView(btnCover);
            btnErase = barBtn("🧽 Borrar", v -> toggleTool(PdfPane.TOOL_ERASE));
            bottomBar.addView(btnErase);
            if (pdfFromDocx) {
                bottomBar.addView(barBtn("↩ Volver al Word", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        backToWord();
                    }
                }));
            }
        } else if (mode == MODE_DOCX && docxView != null) {
            if (!docxView.isEditing()) {
                bottomBar.addView(barBtn("✏ Editar", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        startEdit();
                    }
                }));
                bottomBar.addView(barBtn("✍ Firmar", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        startSign();
                    }
                }));
            } else {
                Button bold = barBtn("B", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        format(0);
                    }
                });
                bold.setTypeface(null, android.graphics.Typeface.BOLD);
                bold.setTextSize(18);
                Button ital = barBtn("I", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        format(1);
                    }
                });
                ital.setTypeface(null, android.graphics.Typeface.ITALIC);
                ital.setTextSize(18);
                Button und = barBtn("U", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        format(2);
                    }
                });
                und.setPaintFlags(und.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
                und.setTextSize(18);
                bottomBar.addView(bold);
                bottomBar.addView(ital);
                bottomBar.addView(und);
                bottomBar.addView(barBtn("✔ Listo", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        stopEdit();
                    }
                }));
            }
        }

        boolean doc = mode != MODE_NONE && mode != MODE_GALLERY;
        int vis = doc ? View.VISIBLE : View.GONE;
        bottomScroll.setVisibility(fullscreen ? View.GONE : vis);
        btnSave.setVisibility(vis);
        btnShare.setVisibility(vis);
        btnFull.setVisibility(vis);
        btnHome.setVisibility(mode == MODE_NONE ? View.GONE : View.VISIBLE);
        if (mode == MODE_NONE) title.setText(APP);
        refreshCtx();
    }

    private void onPaneChanged() {
        refreshCtx();
    }

    private void refreshCtx() {
        ctxBar.removeAllViews();
        if (fullscreen) {
            ctxScroll.setVisibility(View.GONE);
            return;
        }
        if (mode == MODE_XLSX && excelPane != null) {
            if (excelPane.canUndo()) ctxBar.addView(barBtn("↩ Deshacer", v -> excelPane.undo()));
            if (excelPane.canRedo()) ctxBar.addView(barBtn("↪ Rehacer", v -> excelPane.redo()));
            ctxScroll.setVisibility(ctxBar.getChildCount() > 0 ? View.VISIBLE : View.GONE);
            return;
        }
        if ((mode != MODE_PDF && mode != MODE_IMAGE) || pdfPane == null) {
            ctxScroll.setVisibility(View.GONE);
            return;
        }
        final Annot s = pdfPane.getSelected();
        int tool = pdfPane.getTool();
        setActive(btnInk, tool == PdfPane.TOOL_INK);
        setActive(btnHi, tool == PdfPane.TOOL_HIGHLIGHT);
        setActive(btnCover, tool == PdfPane.TOOL_COVER);
        setActive(btnErase, tool == PdfPane.TOOL_ERASE);
        setActive(btnCrop, tool == PdfPane.TOOL_CROP);

        // deshacer va lo primero, para que no quede escondido detrás de los colores
        if (tool != PdfPane.TOOL_CROP) {
            boolean brief = s != null || tool != PdfPane.TOOL_NONE;
            if (pdfPane.canUndo()) undoBtn(brief ? "↩" : "↩ Deshacer", "Deshacer", v -> pdfPane.undo());
            if (pdfPane.canRedo()) undoBtn(brief ? "↪" : "↪ Rehacer", "Rehacer", v -> pdfPane.redo());
        }
        if (s != null) {
            ctxBar.addView(barBtn("−", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pdfPane.scaleSelected(0.85f);
                }
            }));
            ctxBar.addView(barBtn("+", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pdfPane.scaleSelected(1.18f);
                }
            }));
            if (s.type == Annot.TEXT) {
                ctxBar.addView(barBtn("Editar", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        editText(s);
                    }
                }));
            }
            if (s.type == Annot.TEXT || s.type == Annot.INK || s.type == Annot.STAMP) addDots();
            ctxBar.addView(barBtn("🗑 Borrar", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pdfPane.deleteSelected();
                }
            }));
            ctxBar.addView(barBtn("✔ Listo", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pdfPane.select(null);
                }
            }));
        } else if (tool == PdfPane.TOOL_CROP) {
            ctxBar.addView(barBtn("✂ Recortar así", v -> applyCrop()));
            ctxBar.addView(barBtn("✕ Cancelar", v -> pdfPane.setTool(PdfPane.TOOL_NONE)));
        } else if (tool != PdfPane.TOOL_NONE) {
            String hint = tool == PdfPane.TOOL_INK ? "Dibuja con el dedo"
                    : tool == PdfPane.TOOL_HIGHLIGHT ? "Arrastra para resaltar"
                    : tool == PdfPane.TOOL_ERASE ? "Pasa el dedo por lo que quieras borrar" : "Arrastra para tapar";
            TextView tv = new TextView(this);
            tv.setText(hint);
            tv.setTextColor(Color.rgb(205, 205, 210));
            tv.setTextSize(13);
            tv.setPadding(dp(12), 0, dp(6), 0);
            ctxBar.addView(tv);
            if (tool == PdfPane.TOOL_INK || tool == PdfPane.TOOL_ERASE) {
                ctxBar.addView(barBtn("−", v -> pdfPane.penWider(0.7f)));
                ctxBar.addView(barBtn("+", v -> pdfPane.penWider(1.4f)));
            }
            if (tool == PdfPane.TOOL_INK) addDots();
            ctxBar.addView(barBtn("✔ Listo", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pdfPane.setTool(PdfPane.TOOL_NONE);
                }
            }));
        }
        if (tool == PdfPane.TOOL_CROP) {
            ctxScroll.setVisibility(View.VISIBLE);
            return;
        }
        ctxScroll.setVisibility(ctxBar.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    }

    private void undoBtn(String label, String name, View.OnClickListener l) {
        Button b = barBtn(label, l);
        if (label.length() == 1) b.setTextSize(20);
        b.setContentDescription(name);
        ctxBar.addView(b);
    }

    private void addDots() {
        int[] cols = {0xFF111111, 0xFFFFFFFF, 0xFFD02020, 0xFF1A3FD0, 0xFF1E9E4A, 0xFFFFC400};
        for (final int col : cols) {
            View dot = new View(this);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(col);
            g.setStroke(dp(pdfPane.getPenColor() == col ? 4 : 2), pdfPane.getPenColor() == col ? C_ACCENT : Color.GRAY);
            dot.setBackground(g);
            dot.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pdfPane.recolor(col);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(28), dp(28));
            lp.setMargins(dp(8), dp(8), dp(8), dp(8));
            ctxBar.addView(dot, lp);
        }
    }

    private void toggleTool(int t) {
        if (pdfPane == null) return;
        pdfPane.setTool(pdfPane.getTool() == t ? PdfPane.TOOL_NONE : t);
    }

    // ------------------------------------------------------------------ abrir archivos

    private void pick() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/pdf", MIME_DOCX,
                MIME_XLSX, MIME_XLSM, "image/*"});
        startActivityForResult(i, REQ_PICK);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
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
        if (uri != null) {
            final Uri u = uri;
            intent.setAction(null);
            leave(() -> openUri(u, null));
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_DELETE) {
            if (res == RESULT_OK) imageDeleted();
            return;
        }
        if (res != RESULT_OK || data == null || data.getData() == null) {
            afterSave = null;
            return;
        }
        final Uri u = data.getData();
        if (req == REQ_PICK) leave(() -> openUri(u, null));
        else if (req == REQ_SAVE_XLSX) writeXlsx(u);
        else if (req == REQ_SAVE_IMAGE) writeImage(u);
        else if (req == REQ_SAVE_PDF) writePdf(u);
        else if (req == REQ_SAVE_DOCX) writeDocx(u);
    }

    private String queryName(Uri uri) {
        String name = null;
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) {
        }
        if (name == null || name.isEmpty()) {
            String p = uri.getLastPathSegment();
            name = p == null ? "documento" : p;
        }
        return name;
    }

    private static String baseOf(String name) {
        int dot = name.lastIndexOf('.');
        String b = dot > 0 ? name.substring(0, dot) : name;
        return b.isEmpty() ? "documento" : b;
    }

    private int sniff(File f) throws IOException {
        byte[] b = new byte[1024];
        int n;
        try (InputStream in = new FileInputStream(f)) {
            n = in.read(b);
        }
        if (n < 4) return KIND_UNKNOWN;
        String head = new String(b, 0, n, StandardCharsets.ISO_8859_1);
        if (head.contains("%PDF")) return KIND_PDF;
        if (b[0] == 0x50 && b[1] == 0x4B) {
            return DocxDoc.looksLikeDocx(f) ? KIND_DOCX : XlsxDoc.looksLikeXlsx(f) ? KIND_XLSX : KIND_UNKNOWN;
        }
        if ((b[0] & 0xFF) == 0xD0 && (b[1] & 0xFF) == 0xCF && (b[2] & 0xFF) == 0x11
                && (b[3] & 0xFF) == 0xE0) return KIND_OLD;
        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
        return o.outWidth > 0 ? KIND_IMAGE : KIND_UNKNOWN;
    }

    /** known = nombre de la imagen si viene de la galería. */
    private void openUri(final Uri uri, final String known) {
        toast("Abriendo…");
        ex.execute(new Runnable() {
            @Override
            public void run() {
                final int id = counter.incrementAndGet();
                File tmp = new File(getCacheDir(), "in_" + id + ".bin");
                try {
                    try (InputStream in = getContentResolver().openInputStream(uri);
                         OutputStream out = new FileOutputStream(tmp)) {
                        if (in == null) throw new IOException("sin datos");
                        byte[] buf = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                    final String name = queryName(uri);
                    int kind = sniff(tmp);
                    if (kind == KIND_PDF) {
                        File f = new File(getCacheDir(), "doc_" + id + ".pdf");
                        if (!tmp.renameTo(f)) f = tmp;
                        final PdfPane.Opened o = PdfPane.openFile(f);
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                showPdf(o, name, false);
                            }
                        });
                    } else if (kind == KIND_DOCX) {
                        File f = new File(getCacheDir(), "doc_" + id + ".docx");
                        if (!tmp.renameTo(f)) f = tmp;
                        final File ff = f;
                        final DocxDoc d = DocxDoc.load(ff);
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                showDocx(d, ff, name);
                            }
                        });
                    } else if (kind == KIND_XLSX) {
                        final XlsxDoc d;
                        try {
                            d = XlsxDoc.load(tmp);
                        } catch (XlsxDoc.TooBig | OutOfMemoryError e) {
                            tmp.delete();
                            postToast("Ese Excel es demasiado grande para abrirlo en el teléfono", true);
                            return;
                        }
                        main.post(() -> showXlsx(d, tmp, name));
                    } else if (kind == KIND_IMAGE) {
                        String type = getContentResolver().getType(uri);
                        final boolean png = "image/png".equals(type) || name.toLowerCase(Locale.ROOT).endsWith(".png");
                        final Bitmap b = ImageOps.load(getContentResolver(), Uri.fromFile(tmp));
                        tmp.delete();
                        main.post(() -> showImage(b, uri, known != null ? known : name, png, known != null));
                    } else if (kind == KIND_OLD) {
                        tmp.delete();
                        postToast("Ese archivo es del formato antiguo (.doc o .xls). Ábrelo en Word, Excel o Google "
                                + "Drive, guárdalo como .docx o .xlsx y vuelve a abrirlo aquí.", true);
                    } else {
                        tmp.delete();
                        postToast("Ese archivo no es un PDF, un Word (.docx), un Excel (.xlsx) ni una imagen", true);
                    }
                } catch (Throwable t) {
                    tmp.delete();
                    postToast(t instanceof SecurityException
                            ? "Ese PDF tiene contraseña y no puedo abrirlo" : "No he podido abrir ese archivo", true);
                }
            }
        });
    }

    private void showPdf(PdfPane.Opened o, String name, boolean fromDocx) {
        ensurePane();
        leaveOthers(MODE_PDF);
        File old = pdfFile;
        pdfPane.show(o);
        pdfFile = o.file;
        if (old != null && !old.equals(pdfFile)) old.delete();
        pdfPane.setVisibility(View.VISIBLE);
        emptyView.setVisibility(View.GONE);
        if (fromDocx) {
            if (docxView != null) docxView.setVisibility(View.GONE);
            pdfFromDocx = true;
            title.setText(displayName + "  ·  para firmar");
        } else {
            if (docxView != null) {
                docxView.release();
                docxView.setVisibility(View.GONE);
            }
            if (docxFile != null) docxFile.delete();
            docxFile = null;
            pdfFromDocx = false;
            displayName = name;
            baseName = baseOf(name);
            title.setText(name);
        }
        mode = MODE_PDF;
        rebuildBars();
        if (signAfterOpen) {
            signAfterOpen = false;
            startSign();
        }
    }

    private void showDocx(DocxDoc d, File f, String name) {
        leaveOthers(MODE_DOCX);
        if (docxView == null) {
            docxView = new DocxView(this);
            docxView.setOnTap(this::toggleFullscreen);
            frame.addView(docxView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        if (pdfPane != null) {
            pdfPane.clear();
            pdfPane.setVisibility(View.GONE);
        }
        if (pdfFile != null) pdfFile.delete();
        pdfFile = null;
        if (docxFile != null && !docxFile.equals(f)) docxFile.delete();
        docxFile = f;
        pdfFromDocx = false;
        docxView.load(d);
        docxView.setVisibility(View.VISIBLE);
        emptyView.setVisibility(View.GONE);
        displayName = name;
        baseName = baseOf(name);
        title.setText(name);
        mode = MODE_DOCX;
        rebuildBars();
        if (d.truncated) {
            toastLong("El documento es muy largo: se muestran los primeros párrafos. "
                    + "Al guardar se conserva todo.");
        }
    }

    // ------------------------------------------------------------------ Word: editar

    private void startEdit() {
        if (docxView == null) return;
        docxView.setEditing(true);
        rebuildBars();
        toast("Toca un párrafo para escribir");
    }

    private void stopEdit() {
        if (docxView == null) return;
        docxView.setEditing(false);
        rebuildBars();
    }

    private void format(int what) {
        if (docxView == null) return;
        String msg = docxView.toggle(what);
        if (msg != null) toast(msg);
    }

    @Override
    public void onBackPressed() {
        if (mode == MODE_NONE) super.onBackPressed();
        else goBack();
    }

    /** Atrás, paso a paso: pantalla completa, herramienta, documento, carpeta, inicio. */
    private void goBack() {
        if (mode == MODE_PDF && pdfPane != null && pdfPane.hasText()) {
            pdfPane.clearText();
        } else if (fullscreen) {
            setFullscreen(false);
        } else if (adjustPanel.getVisibility() == View.VISIBLE) {
            closeAdjust();
        } else if ((mode == MODE_PDF || mode == MODE_IMAGE) && pdfPane != null
                && (pdfPane.getTool() != PdfPane.TOOL_NONE || pdfPane.getSelected() != null)) {
            pdfPane.setTool(PdfPane.TOOL_NONE);
        } else if (mode == MODE_DOCX && docxView != null && docxView.isEditing()) {
            stopEdit();
        } else if (mode == MODE_XLSX && excelPane != null && excelPane.stopTyping(false)) {
            toast("Celda sin cambiar");
        } else if (mode == MODE_PDF && pdfFromDocx) {
            backToWord();
        } else if (mode == MODE_GALLERY) {
            if (!gallery.back()) goHome();
        } else if (mode != MODE_NONE) {
            leave(() -> {
                if (fromGallery) showGallery();
                else goHome();
            });
        }
    }

    private boolean isDirty() {
        if (mode == MODE_PDF || mode == MODE_IMAGE) return pdfPane != null && pdfPane.hasChanges();
        if (mode == MODE_XLSX) return excelPane != null && excelPane.hasChanges();
        if (mode == MODE_DOCX) {
            return wasDirtyDocx || (docxView != null && docxView.getDoc() != null && docxView.getDoc().isDirty());
        }
        return false;
    }

    /** Antes de dejar un documento con cambios, pregunta si se guardan. */
    private void leave(final Runnable next) {
        if (!isDirty()) {
            next.run();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Tienes cambios sin guardar")
                .setMessage("¿Quieres guardarlos antes de salir?")
                .setPositiveButton("Guardar", (d, w) -> {
                    afterSave = next;
                    askSave();
                })
                .setNegativeButton("No guardar", (d, w) -> next.run())
                .setNeutralButton("Seguir aquí", null)
                .show();
    }

    private void saved() {
        toast("Guardado ✔");
        Runnable r = afterSave;
        afterSave = null;
        if (r != null) r.run();
    }

    private void ensurePane() {
        if (pdfPane != null) return;
        pdfPane = new PdfPane(this);
        pdfPane.setListener(new PdfPane.Listener() {
            @Override
            public void onPaneChanged() {
                MainActivity.this.onPaneChanged();
            }

            @Override
            public void onPaneTap() {
                toggleFullscreen();
            }

            @Override
            public void onPaneText(String text, boolean send) {
                gotText(text, send);
            }

            @Override
            public void onPaneInfo(String msg) {
                toastLong(msg);
            }
        });
        pdfPane.setIndicatorClick(v -> askPage());
        frame.addView(pdfPane, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void gotText(String text, boolean send) {
        try {
            if (send) {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_TEXT, text);
                startActivity(Intent.createChooser(i, "Enviar texto"));
                return;
            }
            android.content.ClipboardManager cb =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cb.setPrimaryClip(android.content.ClipData.newPlainText("Texto del PDF", text));
            // desde Android 13 ya avisa el propio sistema
            if (android.os.Build.VERSION.SDK_INT < 33) toast("Texto copiado ✔");
        } catch (RuntimeException e) {
            toastLong("Es demasiado texto de una vez. Prueba a copiarlo por páginas.");
        }
    }

    private void copyMenu() {
        if (pdfPane == null) return;
        pdfPane.setTool(PdfPane.TOOL_NONE);
        final int p = pdfPane.currentPage(), n = pdfPane.pageCount();
        String[] all = {"Elegir con el dedo", "Copiar la página " + (p + 1), "Copiar todo el documento"};
        menu("Copiar texto", n > 1 ? all : new String[]{all[0], all[1]}, k -> {
            if (k == 0) {
                toastLong("Deja el dedo sobre una palabra y arrastra hasta donde quieras");
            } else {
                if (k == 2 && n > 20) toast("Leyendo el documento…");
                pdfPane.copyPages(k == 1 ? p : 0, k == 1 ? p : n - 1);
            }
        });
    }

    private void askPage() {
        if (pdfPane == null || pdfPane.pageCount() < 2) return;
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setHint("1 - " + pdfPane.pageCount());
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(et, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this).setTitle("Ir a la página").setView(box)
                .setPositiveButton("Ir", (d, w) -> {
                    try {
                        pdfPane.goToPage(Math.max(1, Math.min(pdfPane.pageCount(),
                                Integer.parseInt(et.getText().toString().trim()))) - 1);
                    } catch (NumberFormatException ignored) {
                    }
                })
                .setNegativeButton("Cancelar", null).show();
    }

    /** Cierra lo que hubiera abierto de otro tipo antes de enseñar un documento o una pantalla. */
    private void leaveOthers(int next) {
        closeAdjust();
        emptyView.setVisibility(View.GONE);
        if (gallery != null) gallery.setVisibility(View.GONE);
        if (next != MODE_XLSX && excelPane != null) {
            excelPane.release();
            excelPane.setVisibility(View.GONE);
            if (xlsxFile != null) xlsxFile.delete();
            xlsxFile = null;
        }
        if (next != MODE_PDF && next != MODE_IMAGE && pdfPane != null) {
            pdfPane.clear();
            pdfPane.setVisibility(View.GONE);
        }
        if (next != MODE_PDF) {
            if (pdfFile != null) pdfFile.delete();
            pdfFile = null;
            pdfFromDocx = false;
            // el Word se conserva solo mientras se firma su PDF
            if (docxView != null && next != MODE_DOCX) {
                docxView.release();
                docxView.setVisibility(View.GONE);
                if (docxFile != null) docxFile.delete();
                docxFile = null;
            }
        }
        if (next != MODE_PDF || !signAfterOpen) wasDirtyDocx = false;
        if (next != MODE_IMAGE) {
            imageUri = null;
            fromGallery = false;
        }
    }

    private void goHome() {
        setFullscreen(false);
        leaveOthers(MODE_NONE);
        emptyView.setVisibility(View.VISIBLE);
        mode = MODE_NONE;
        rebuildBars();
    }

    // ------------------------------------------------------------------ pantalla completa

    private void toggleFullscreen() {
        setFullscreen(!fullscreen);
    }

    @SuppressWarnings("deprecation")
    private void setFullscreen(boolean on) {
        if (on && (mode == MODE_NONE || mode == MODE_GALLERY)) return;
        if (on == fullscreen) return;
        if (on) {
            closeAdjust();
            if (pdfPane != null && (mode == MODE_PDF || mode == MODE_IMAGE)) pdfPane.setTool(PdfPane.TOOL_NONE);
            if (mode == MODE_DOCX && docxView.isEditing()) stopEdit();
        }
        fullscreen = on;
        topBar.setVisibility(on ? View.GONE : View.VISIBLE);
        btnExitFull.setVisibility(on ? View.VISIBLE : View.GONE);
        if (excelPane != null) excelPane.setChrome(!on);
        getWindow().getDecorView().setSystemUiVisibility(on
                ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                : View.SYSTEM_UI_FLAG_VISIBLE);
        rebuildBars();
    }

    // ------------------------------------------------------------------ Excel

    private void showXlsx(XlsxDoc d, File f, String name) {
        leaveOthers(MODE_XLSX);
        if (excelPane == null) {
            excelPane = new ExcelPane(this, new ExcelPane.Listener() {
                @Override
                public void onExcelChanged() {
                    if (mode == MODE_XLSX) refreshCtx();
                }

                @Override
                public void excelToast(String s) {
                    toastLong(s);
                }
            });
            frame.addView(excelPane, 0, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        if (xlsxFile != null && !xlsxFile.equals(f)) xlsxFile.delete();
        xlsxFile = f;
        displayName = name;
        baseName = baseOf(name);
        title.setText(name);
        mode = MODE_XLSX;
        excelPane.setVisibility(View.VISIBLE);
        excelPane.load(d);
        excelPane.setChrome(!fullscreen);
        rebuildBars();
    }

    private boolean macros() {
        return displayName.toLowerCase(Locale.ROOT).endsWith(".xlsm");
    }

    private void excelBar() {
        bottomBar.addView(barBtn("Σ Suma", v -> excelPane.autoSum()));
        bottomBar.addView(barBtn("ƒ Función", v -> pickFunction()));
        Button b = barBtn("N", v -> excelPane.toggle(XlsxDoc.F_BOLD));
        b.setTypeface(null, android.graphics.Typeface.BOLD);
        b.setTextSize(18);
        b.setContentDescription("Negrita");
        Button i = barBtn("K", v -> excelPane.toggle(XlsxDoc.F_ITALIC));
        i.setTypeface(null, android.graphics.Typeface.ITALIC);
        i.setTextSize(18);
        i.setContentDescription("Cursiva");
        bottomBar.addView(b);
        bottomBar.addView(i);
        bottomBar.addView(barBtn("🎨 Color", v -> menu("Color de la celda",
                new String[]{"Sin color", "Amarillo", "Verde", "Azul", "Rojo claro", "Gris"}, k -> excelPane.format(
                        XlsxDoc.F_FILL, new int[]{0, 0xFFFFF2A8, 0xFFCDEBC8, 0xFFCFE2FF, 0xFFFFCDD2, 0xFFE0E0E0}[k]))));
        bottomBar.addView(barBtn("€ % Formato", v -> menu("Cómo se ve el número",
                new String[]{"Normal", "1.234,50", "1.234,50 €", "12,5 %", "Fecha", "Texto"}, k -> excelPane.format(
                        XlsxDoc.F_FORMAT, new String[]{"General", "#,##0.00", "#,##0.00 \"€\"", "0.0%",
                                "dd/mm/yyyy", "@"}[k]))));
        bottomBar.addView(barBtn("≡ Alinear", v -> menu("Alinear",
                new String[]{"Izquierda", "Centro", "Derecha"}, k -> excelPane.format(
                        XlsxDoc.F_ALIGN, new String[]{"left", "center", "right"}[k]))));
        bottomBar.addView(barBtn("Copiar", v -> excelPane.copy()));
        bottomBar.addView(barBtn("Pegar", v -> excelPane.paste()));
        bottomBar.addView(barBtn("🗑 Vaciar", v -> excelPane.clearCells()));
        bottomBar.addView(barBtn("Filas y columnas", v -> menu("Filas y columnas",
                new String[]{"Insertar fila encima", "Quitar la fila", "Insertar columna a la izquierda",
                        "Quitar la columna"}, k -> excelPane.restructure(k < 2, k % 2 == 0))));
    }

    private interface Choice {
        void got(int k);
    }

    private void menu(String t, String[] items, final Choice c) {
        new AlertDialog.Builder(this).setTitle(t).setItems(items, (d, k) -> c.got(k)).show();
    }

    private void pickFunction() {
        final String[][] f = {
                {"SUMA", "SUM", "suma un rango"}, {"PROMEDIO", "AVERAGE", "la media"},
                {"MAX", "MAX", "el mayor"}, {"MIN", "MIN", "el menor"},
                {"CONTAR", "COUNT", "cuántos números hay"}, {"CONTARA", "COUNTA", "cuántas celdas con algo"},
                {"SI", "IF", "SI(condición; si se cumple; si no)"},
                {"REDONDEAR", "ROUND", "REDONDEAR(número; decimales)"},
                {"SUMAR.SI", "SUMIF", "SUMAR.SI(rango; condición; qué sumar)"},
                {"CONTAR.SI", "COUNTIF", "CONTAR.SI(rango; condición)"},
                {"BUSCARV", "VLOOKUP", "BUSCARV(qué; tabla; columna; FALSO)"},
                {"SI.ERROR", "IFERROR", "SI.ERROR(fórmula; si falla)"},
                {"HOY", "TODAY", "la fecha de hoy"}};
        final int col = NumFmt.es() ? 0 : 1;
        String[] l = new String[f.length];
        for (int i = 0; i < l.length; i++) l[i] = f[i][col] + "  –  " + f[i][2];
        menu("Funciones", l, k -> {
            excelPane.insertFunction(f[k][col]);
            toastLong("Toca las celdas para meterlas en la fórmula");
        });
    }

    private void writeXlsx(final Uri uri) {
        if (excelPane == null || excelPane.getDoc() == null) return;
        final XlsxDoc d = excelPane.getDoc();
        final Object mark = excelPane.saveMark();
        excelPane.lock(true);
        toast("Guardando…");
        ex.execute(() -> {
            boolean ok = false;
            try (OutputStream os = getContentResolver().openOutputStream(uri, "wt")) {
                if (os == null) throw new IOException("sin destino");
                d.writeTo(os);
                ok = true;
            } catch (Throwable t) {
                postToast("No he podido guardar el Excel", true);
            }
            final boolean done = ok;
            main.post(() -> {
                excelPane.lock(false);
                if (!done) {
                    afterSave = null;
                    return;
                }
                if (excelPane.getDoc() == d) excelPane.markSaved(mark);
                saved();
            });
        });
    }

    // ------------------------------------------------------------------ imágenes

    private void showGallery() {
        setFullscreen(false);
        leaveOthers(MODE_GALLERY);
        if (gallery == null) {
            gallery = new GalleryView(this, new GalleryView.Host() {
                @Override
                public void openImage(Uri uri, String name) {
                    openUri(uri, name);
                }

                @Override
                public void askImagePermission() {
                    MainActivity.this.askImagePermission();
                }

                @Override
                public void galleryTitle(String t) {
                    if (mode == MODE_GALLERY) title.setText(t);
                }
            });
            frame.addView(gallery, 0, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        gallery.setVisibility(View.VISIBLE);
        mode = MODE_GALLERY;
        rebuildBars();
        gallery.reload();
        if (!askedPermission && !gallery.hasFullAccess()) {
            askedPermission = true;
            requestPermissions(GalleryView.permissions(), REQ_PERMISSION);
        }
    }

    private boolean askedPermission, settingsNext;

    private void askImagePermission() {
        if (settingsNext) {
            // Android ya no vuelve a preguntar: solo se puede cambiar en los ajustes de la app
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
        } else {
            requestPermissions(GalleryView.permissions(), REQ_PERMISSION);
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        super.onRequestPermissionsResult(req, p, r);
        if (req != REQ_PERMISSION || gallery == null) return;
        settingsNext = !gallery.hasFullAccess() && !shouldShowRequestPermissionRationale(GalleryView.permissions()[0]);
        if (mode == MODE_GALLERY) gallery.reload();
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        if (mode == MODE_GALLERY && gallery != null) gallery.reload();
    }

    private void showImage(Bitmap b, Uri uri, String name, boolean png, boolean gal) {
        ensurePane();
        boolean back = gal || (fromGallery && mode == MODE_IMAGE);
        leaveOthers(MODE_IMAGE);
        fromGallery = back;
        imageUri = uri;
        imagePng = png;
        displayName = name;
        baseName = baseOf(name);
        title.setText(name);
        mode = MODE_IMAGE;
        pdfPane.setVisibility(View.VISIBLE);
        pdfPane.showImage(b);
        rebuildBars();
    }

    private void imageBar() {
        btnInk = barBtn("✏ Dibujar", v -> toggleTool(PdfPane.TOOL_INK));
        btnHi = barBtn("🖍 Resaltar", v -> toggleTool(PdfPane.TOOL_HIGHLIGHT));
        btnCover = barBtn("⬜ Tapar", v -> toggleTool(PdfPane.TOOL_COVER));
        btnErase = barBtn("🧽 Borrar", v -> toggleTool(PdfPane.TOOL_ERASE));
        btnCrop = barBtn("✂ Recortar", v -> toggleTool(PdfPane.TOOL_CROP));
        bottomBar.addView(barBtn("Aa Texto", v -> addText()));
        bottomBar.addView(btnInk);
        bottomBar.addView(btnCrop);
        bottomBar.addView(btnErase);
        bottomBar.addView(barBtn("☀ Corregir", v -> openAdjust()));
        bottomBar.addView(barBtn("⟳ Girar", v -> bake(b -> ImageOps.rotate(b, 90))));
        bottomBar.addView(barBtn("⇋ Voltear", v -> bake(ImageOps::mirror)));
        bottomBar.addView(btnHi);
        bottomBar.addView(btnCover);
        if (deletable()) bottomBar.addView(barBtn("🗑 Eliminar foto", v -> deleteImage()));
    }

    private interface Op {
        Bitmap run(Bitmap b);
    }

    private boolean baking;

    /** Junta lo dibujado con la foto y le aplica un cambio, fuera del hilo de la pantalla. */
    private void bake(final Op op) {
        if (baking || pdfPane == null || !pdfPane.isImage()) return;
        baking = true;
        closeAdjustPanelOnly();
        pdfPane.setTool(PdfPane.TOOL_NONE);
        final Bitmap src = pdfPane.getImage();
        final List<Annot> l = pdfPane.snapshot().get(0);
        ex.execute(() -> {
            Bitmap r = null;
            try {
                r = op.run(l.isEmpty() ? src : PdfPane.flatten(src, l));
            } catch (Throwable t) {
                postToast("La imagen es demasiado grande para hacer esto", true);
            }
            final Bitmap done = r;
            main.post(() -> {
                baking = false;
                if (pdfPane == null || pdfPane.getImage() != src) return;
                if (done != null) pdfPane.replaceImage(done);
                else pdfPane.previewFilter(null);
            });
        });
    }

    private void applyCrop() {
        final android.graphics.RectF r = pdfPane.getCrop();
        bake(b -> ImageOps.crop(b, r));
    }

    private void openAdjust() {
        pdfPane.setTool(PdfPane.TOOL_NONE);
        adjustPanel.removeAllViews();
        final int[] val = new int[3];
        String[] names = {"Luz", "Contraste", "Color"};
        for (int i = 0; i < 3; i++) {
            final int k = i;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView t = new TextView(this);
            t.setText(names[i]);
            t.setTextColor(Color.WHITE);
            t.setTextSize(14);
            row.addView(t, new LinearLayout.LayoutParams(dp(76), ViewGroup.LayoutParams.WRAP_CONTENT));
            android.widget.SeekBar sb = new android.widget.SeekBar(this);
            sb.setMax(200);
            sb.setProgress(100);
            sb.setContentDescription(names[i]);
            sb.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(android.widget.SeekBar s, int p, boolean user) {
                    val[k] = p - 100;
                    pdfPane.previewFilter(ImageOps.matrix(val[0], val[1], val[2]));
                }

                @Override
                public void onStartTrackingTouch(android.widget.SeekBar s) {
                }

                @Override
                public void onStopTrackingTouch(android.widget.SeekBar s) {
                }
            });
            row.addView(sb, new LinearLayout.LayoutParams(0, dp(40), 1f));
            adjustPanel.addView(row);
        }
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.END);
        row.addView(barBtn("✕ Cancelar", v -> closeAdjust()));
        row.addView(barBtn("✔ Aplicar", v -> {
            if (val[0] == 0 && val[1] == 0 && val[2] == 0) {
                closeAdjust();
                return;
            }
            final android.graphics.ColorMatrix m = ImageOps.matrix(val[0], val[1], val[2]);
            bake(b -> ImageOps.adjust(b, m));
        }));
        adjustPanel.addView(row);
        adjustPanel.setVisibility(View.VISIBLE);
        bottomScroll.setVisibility(View.GONE);
    }

    private void closeAdjustPanelOnly() {
        if (adjustPanel.getVisibility() != View.VISIBLE) return;
        adjustPanel.setVisibility(View.GONE);
        bottomScroll.setVisibility(fullscreen ? View.GONE : View.VISIBLE);
    }

    private void closeAdjust() {
        if (adjustPanel.getVisibility() == View.VISIBLE && pdfPane != null) pdfPane.previewFilter(null);
        closeAdjustPanelOnly();
    }

    private static void encode(Bitmap b, List<Annot> l, boolean png, OutputStream os) throws IOException {
        Bitmap f = l.isEmpty() ? b : PdfPane.flatten(b, l);
        if (!f.compress(png ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 95, os)) {
            throw new IOException("no se ha podido codificar");
        }
    }

    /** Guarda una copia en Imágenes; la foto original no se toca. */
    private void saveImage() {
        if (pdfPane == null || !pdfPane.isImage()) return;
        final String name = safeName() + "-editada";
        final String mime = imagePng ? "image/png" : "image/jpeg";
        if (android.os.Build.VERSION.SDK_INT < 29) {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType(mime);
            i.putExtra(Intent.EXTRA_TITLE, name + (imagePng ? ".png" : ".jpg"));
            startActivityForResult(i, REQ_SAVE_IMAGE);
            return;
        }
        android.content.ContentValues v = new android.content.ContentValues();
        v.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name + (imagePng ? ".png" : ".jpg"));
        v.put(android.provider.MediaStore.Images.Media.MIME_TYPE, mime);
        v.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Editadas");
        v.put(android.provider.MediaStore.Images.Media.IS_PENDING, 1);
        Uri u = null;
        try {
            u = getContentResolver().insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        } catch (Exception ignored) {
        }
        if (u == null) {
            afterSave = null;
            toastLong("No he podido guardar la imagen");
            return;
        }
        writeImage(u);
    }

    private void writeImage(final Uri u) {
        if (pdfPane == null || !pdfPane.isImage()) return;
        final Bitmap b = pdfPane.getImage();
        final List<Annot> l = pdfPane.snapshot().get(0);
        final Object mark = pdfPane.saveMark();
        final boolean png = imagePng;
        final boolean mine = android.os.Build.VERSION.SDK_INT >= 29
                && "media".equals(u.getAuthority());
        toast("Guardando…");
        ex.execute(() -> {
            try (OutputStream os = getContentResolver().openOutputStream(u, "wt")) {
                if (os == null) throw new IOException("sin destino");
                encode(b, l, png, os);
            } catch (Throwable t) {
                if (mine) getContentResolver().delete(u, null, null);
                main.post(() -> {
                    afterSave = null;
                    toastLong("No he podido guardar la imagen");
                });
                return;
            }
            if (mine) {
                android.content.ContentValues v = new android.content.ContentValues();
                v.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0);
                getContentResolver().update(u, v, null, null);
            }
            main.post(() -> {
                if (pdfPane.getImage() == b) pdfPane.markSaved(mark);
                saved();
                if (mine) toastLong("Tienes la copia en la carpeta Editadas de Mis imágenes");
            });
        });
    }

    private boolean deletable() {
        return imageUri != null && "media".equals(imageUri.getAuthority());
    }

    private void deleteImage() {
        if (!deletable()) return;
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            // Android pide la confirmación y la foto pasa 30 días en la papelera
            try {
                android.app.PendingIntent p = android.provider.MediaStore.createTrashRequest(
                        getContentResolver(), java.util.Collections.singletonList(imageUri), true);
                startIntentSenderForResult(p.getIntentSender(), REQ_DELETE, null, 0, 0, 0);
            } catch (Exception e) {
                toastLong("No he podido eliminar la foto");
            }
            return;
        }
        new AlertDialog.Builder(this).setTitle("¿Eliminar esta foto?")
                .setMessage("Se borrará del teléfono y no se puede recuperar.")
                .setPositiveButton("Eliminar", (d, w) -> {
                    try {
                        if (getContentResolver().delete(imageUri, null, null) > 0) imageDeleted();
                        else toastLong("No he podido eliminar la foto");
                    } catch (SecurityException e) {
                        if (android.os.Build.VERSION.SDK_INT == 29
                                && e instanceof android.app.RecoverableSecurityException) {
                            try {
                                startIntentSenderForResult(((android.app.RecoverableSecurityException) e)
                                        .getUserAction().getActionIntent().getIntentSender(), REQ_DELETE, null, 0, 0, 0);
                                return;
                            } catch (Exception ignored) {
                            }
                        }
                        toastLong("No he podido eliminar la foto");
                    }
                })
                .setNegativeButton("Cancelar", null).show();
    }

    private void imageDeleted() {
        if (android.os.Build.VERSION.SDK_INT == 29 && imageUri != null) {
            // en Android 10 el permiso solo desbloquea el borrado: hay que repetirlo
            try {
                getContentResolver().delete(imageUri, null, null);
            } catch (Exception e) {
                toastLong("No he podido eliminar la foto");
                return;
            }
        }
        toast("Foto eliminada");
        showGallery();
    }

    // ------------------------------------------------------------------ PDF: poner cosas

    private void askText(String heading, String initial, final TextResult cb) {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        et.setText(initial);
        et.setSelection(initial.length());
        et.setMinLines(2);
        et.setGravity(Gravity.TOP | Gravity.START);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(et, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(heading)
                .setView(box)
                .setPositiveButton("Aceptar", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        cb.got(et.getText().toString());
                    }
                })
                .setNegativeButton("Cancelar", null)
                .create();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        dlg.show();
        et.requestFocus();
    }

    private void addText() {
        if (pdfPane == null) return;
        askText("Escribe el texto", "", new TextResult() {
            @Override
            public void got(String s) {
                if (s.trim().isEmpty()) return;
                Annot a = new Annot(Annot.TEXT);
                a.text = s;
                if (mode == MODE_IMAGE) a.size = 0.07f;
                a.color = pdfPane.getPenColor();
                pdfPane.addCentered(a);
                toast("Arrástralo hasta su sitio");
            }
        });
    }

    private void editText(final Annot a) {
        askText("Editar texto", a.text, new TextResult() {
            @Override
            public void got(String s) {
                if (s.trim().isEmpty()) {
                    pdfPane.deleteSelected();
                } else {
                    pdfPane.setText(a, s);
                }
            }
        });
    }

    private void addDate() {
        if (pdfPane == null) return;
        Annot a = new Annot(Annot.TEXT);
        a.text = new SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(new Date());
        a.color = pdfPane.getPenColor();
        pdfPane.addCentered(a);
    }

    private void addStamp(boolean cross) {
        if (pdfPane == null) return;
        Annot a = new Annot(Annot.STAMP);
        a.cross = cross;
        a.size = 0.045f;
        a.color = pdfPane.getPenColor();
        pdfPane.addCentered(a);
    }

    // ------------------------------------------------------------------ firma

    private void startSign() {
        if (mode == MODE_DOCX) {
            convertAndSign();
            return;
        }
        if (mode != MODE_PDF || pdfPane == null) return;
        final Bitmap saved = SignaturePad.load(this);
        if (saved == null) {
            showPad();
            return;
        }
        ImageView iv = new ImageView(this);
        iv.setImageBitmap(saved);
        iv.setBackgroundColor(Color.WHITE);
        iv.setAdjustViewBounds(true);
        iv.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(iv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(110)));
        new AlertDialog.Builder(this)
                .setTitle("Tu firma")
                .setView(box)
                .setPositiveButton("Usar esta", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        placeSignature(saved);
                    }
                })
                .setNeutralButton("Nueva firma", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        showPad();
                    }
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void showPad() {
        final SignaturePad pad = new SignaturePad(this);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        box.addView(pad, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(220)));
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Dibuja tu firma")
                .setView(box)
                .setPositiveButton("Usar", null)
                .setNeutralButton("Borrar", null)
                .setNegativeButton("Cancelar", null)
                .create();
        dlg.setOnShowListener(new android.content.DialogInterface.OnShowListener() {
            @Override
            public void onShow(android.content.DialogInterface d) {
                dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        Bitmap b = pad.toBitmap();
                        if (b == null) {
                            toast("Dibuja primero tu firma");
                            return;
                        }
                        SignaturePad.save(MainActivity.this, b);
                        dlg.dismiss();
                        placeSignature(b);
                    }
                });
                dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        pad.clear();
                    }
                });
            }
        });
        dlg.show();
    }

    private void placeSignature(Bitmap b) {
        if (pdfPane == null || mode != MODE_PDF) return;
        Annot a = new Annot(Annot.SIGN);
        a.bmp = b;
        a.w = 0.28f;
        pdfPane.addCentered(a);
        toast("Arrastra la firma hasta su sitio");
    }

    /** Para firmar un Word se pasa a PDF (como se hace siempre) y se abre con la firma. */
    private void convertAndSign() {
        if (docxView == null || docxView.getDoc() == null) return;
        final DocxDoc d = docxView.getDoc();
        docxView.setEditing(false);
        d.snapshot();
        toast("Preparando el documento para firmarlo…");
        ex.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    File out = new File(getCacheDir(), "conv_" + counter.incrementAndGet() + ".pdf");
                    DocxToPdf.export(d, out);
                    final PdfPane.Opened o = PdfPane.openFile(out);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            signAfterOpen = true;
                            showPdf(o, displayName, true);
                        }
                    });
                } catch (Throwable t) {
                    postToast("No he podido preparar el documento para firmarlo", true);
                }
            }
        });
    }

    private void backToWord() {
        if (docxView == null || docxView.getDoc() == null) return;
        if (pdfPane != null && pdfPane.hasAnnots()) {
            new AlertDialog.Builder(this)
                    .setTitle("Volver al Word")
                    .setMessage("Lo que has añadido al PDF y no hayas guardado se perderá.")
                    .setPositiveButton("Volver", new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int w) {
                            doBackToWord();
                        }
                    })
                    .setNegativeButton("Quedarme", null)
                    .show();
        } else {
            doBackToWord();
        }
    }

    private void doBackToWord() {
        if (pdfPane != null) {
            pdfPane.clear();
            pdfPane.setVisibility(View.GONE);
        }
        if (pdfFile != null) pdfFile.delete();
        pdfFile = null;
        pdfFromDocx = false;
        docxView.setVisibility(View.VISIBLE);
        title.setText(displayName);
        mode = MODE_DOCX;
        rebuildBars();
    }

    // ------------------------------------------------------------------ guardar y compartir

    private void askSave() {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        if (mode == MODE_PDF && pdfPane != null) {
            i.setType("application/pdf");
            i.putExtra(Intent.EXTRA_TITLE, baseName + (pdfPane.hasAnnots() ? "-firmado" : "") + ".pdf");
            startActivityForResult(i, REQ_SAVE_PDF);
        } else if (mode == MODE_DOCX && docxView != null) {
            i.setType(MIME_DOCX);
            i.putExtra(Intent.EXTRA_TITLE, baseName + "-editado.docx");
            startActivityForResult(i, REQ_SAVE_DOCX);
        } else if (mode == MODE_XLSX && excelPane != null) {
            excelPane.stopTyping(true);
            i.setType(macros() ? MIME_XLSM : MIME_XLSX);
            i.putExtra(Intent.EXTRA_TITLE, baseName + "-editado" + (macros() ? ".xlsm" : ".xlsx"));
            startActivityForResult(i, REQ_SAVE_XLSX);
        } else if (mode == MODE_IMAGE) {
            saveImage();
        }
    }

    private static boolean anyAnnots(List<List<Annot>> pages) {
        for (List<Annot> l : pages) if (!l.isEmpty()) return true;
        return false;
    }

    private static void copyFile(File src, OutputStream out) throws IOException {
        try (InputStream in = new FileInputStream(src)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private void writePdfTo(OutputStream os, File src, List<List<Annot>> snap) throws Exception {
        if (anyAnnots(snap)) {
            PdfSaver.save(this, src, os, snap);
        } else {
            copyFile(src, os);
        }
    }

    private void writePdf(final Uri uri) {
        if (pdfPane == null || pdfFile == null) return;
        final List<List<Annot>> snap = pdfPane.snapshot();
        final File src = pdfFile;
        final Object mark = pdfPane.saveMark();
        toast("Guardando…");
        ex.execute(new Runnable() {
            @Override
            public void run() {
                try (OutputStream os = getContentResolver().openOutputStream(uri, "wt")) {
                    if (os == null) throw new IOException("sin destino");
                    writePdfTo(os, src, snap);
                    main.post(() -> {
                        if (src.equals(pdfFile)) pdfPane.markSaved(mark);
                        saved();
                    });
                } catch (Throwable t) {
                    postToast("No he podido guardar el PDF", true);
                }
            }
        });
    }

    private void writeDocx(final Uri uri) {
        if (docxView == null || docxView.getDoc() == null) return;
        final DocxDoc d = docxView.getDoc();
        wasDirtyDocx |= d.isDirty();
        d.commit();
        toast("Guardando…");
        ex.execute(new Runnable() {
            @Override
            public void run() {
                try (OutputStream os = getContentResolver().openOutputStream(uri, "wt")) {
                    if (os == null) throw new IOException("sin destino");
                    d.writeTo(os);
                    main.post(() -> {
                        wasDirtyDocx = false;
                        saved();
                    });
                } catch (Throwable t) {
                    postToast("No he podido guardar el Word", true);
                }
            }
        });
    }

    private String safeName() {
        String s = baseName.replaceAll("[^\\p{L}\\p{N} ._-]", "_");
        return s.isEmpty() ? "documento" : s;
    }

    private File shareDir() {
        File d = new File(getCacheDir(), "enviar");
        d.mkdirs();
        File[] old = d.listFiles();
        if (old != null) for (File f : old) f.delete();
        return d;
    }

    private void share() {
        if (mode == MODE_XLSX || mode == MODE_IMAGE) {
            sendImageOrExcel();
            return;
        }
        if (mode == MODE_PDF && pdfPane != null && pdfFile != null) {
            final List<List<Annot>> snap = pdfPane.snapshot();
            final File src = pdfFile;
            final File out = new File(shareDir(), safeName() + (anyAnnots(snap) ? "-firmado" : "") + ".pdf");
            ex.execute(new Runnable() {
                @Override
                public void run() {
                    boolean ok = false;
                    try (OutputStream os = new FileOutputStream(out)) {
                        writePdfTo(os, src, snap);
                        ok = true;
                    } catch (Throwable t) {
                        postToast("No he podido preparar el PDF para enviarlo", true);
                    }
                    if (ok) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                sendFile(out, "application/pdf");
                            }
                        });
                    }
                }
            });
        } else if (mode == MODE_DOCX && docxView != null && docxView.getDoc() != null) {
            final DocxDoc d = docxView.getDoc();
            wasDirtyDocx |= d.isDirty();
            d.commit();
            final File out = new File(shareDir(), safeName() + "-editado.docx");
            ex.execute(new Runnable() {
                @Override
                public void run() {
                    boolean ok = false;
                    try (OutputStream os = new FileOutputStream(out)) {
                        d.writeTo(os);
                        ok = true;
                    } catch (Throwable t) {
                        postToast("No he podido preparar el Word para enviarlo", true);
                    }
                    if (ok) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                sendFile(out, MIME_DOCX);
                            }
                        });
                    }
                }
            });
        }
    }

    private void sendImageOrExcel() {
        if (mode == MODE_XLSX && excelPane != null) {
            excelPane.stopTyping(true);
            final XlsxDoc d = excelPane.getDoc();
            final File out = new File(shareDir(), safeName() + (excelPane.hasChanges() ? "-editado" : "")
                    + (macros() ? ".xlsm" : ".xlsx"));
            final String mime = macros() ? MIME_XLSM : MIME_XLSX;
            excelPane.lock(true);
            ex.execute(() -> {
                boolean ok = false;
                try (OutputStream os = new FileOutputStream(out)) {
                    d.writeTo(os);
                    ok = true;
                } catch (Throwable t) {
                    postToast("No he podido preparar el Excel para enviarlo", true);
                }
                final boolean done = ok;
                main.post(() -> {
                    excelPane.lock(false);
                    if (done) sendFile(out, mime);
                });
            });
        } else if (mode == MODE_IMAGE && pdfPane != null && pdfPane.isImage()) {
            final Bitmap b = pdfPane.getImage();
            final List<Annot> l = pdfPane.snapshot().get(0);
            final boolean png = imagePng;
            final File out = new File(shareDir(), safeName() + (png ? ".png" : ".jpg"));
            toast("Preparando la imagen…");
            ex.execute(() -> {
                try (OutputStream os = new FileOutputStream(out)) {
                    encode(b, l, png, os);
                } catch (Throwable t) {
                    postToast("No he podido preparar la imagen para enviarla", true);
                    return;
                }
                main.post(() -> sendFile(out, png ? "image/png" : "image/jpeg"));
            });
        }
    }

    private void sendFile(File f, String mime) {
        try {
            Uri u = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType(mime);
            i.putExtra(Intent.EXTRA_STREAM, u);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, "Enviar con…"));
        } catch (Exception e) {
            toastLong("No he podido abrir el menú de compartir");
        }
    }

    // ------------------------------------------------------------------ ciclo de vida

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (pdfPane != null) pdfPane.destroy();
        if (gallery != null) gallery.destroy();
        ex.shutdownNow();
    }
}
