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

    private static final int REQ_PICK = 1, REQ_SAVE_PDF = 2, REQ_SAVE_DOCX = 3;
    private static final String MIME_DOCX =
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final int MODE_NONE = 0, MODE_PDF = 1, MODE_DOCX = 2;
    private static final int KIND_UNKNOWN = 0, KIND_PDF = 1, KIND_DOCX = 2, KIND_DOC = 3;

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

    private interface TextResult {
        void got(String s);
    }

    // ------------------------------------------------------------------ construcción de la pantalla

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
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(C_BAR);
        top.setPadding(dp(14), 0, dp(4), 0);
        title = new TextView(this);
        title.setText("PDF y Word");
        title.setTextColor(Color.WHITE);
        title.setTextSize(16);
        title.setSingleLine(true);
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
        top.addView(btnOpen);
        top.addView(btnSave);
        top.addView(btnShare);
        root.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        frame = new FrameLayout(this);
        root.addView(frame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        buildEmpty();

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
        rebuildBars();
        handleIntent(getIntent());
    }

    private void buildEmpty() {
        emptyView = new LinearLayout(this);
        emptyView.setOrientation(LinearLayout.VERTICAL);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(24), dp(24), dp(24), dp(24));
        TextView t1 = new TextView(this);
        t1.setText("PDF y Word");
        t1.setTextColor(Color.WHITE);
        t1.setTextSize(26);
        t1.setGravity(Gravity.CENTER);
        TextView t2 = new TextView(this);
        t2.setText("Abre un PDF o un documento de Word.\nLéelo, edítalo y fírmalo.\nSin anuncios.");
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
        emptyView.addView(open, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        frame.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private Button barBtn(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(14);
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

        if (mode == MODE_PDF) {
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

        bottomScroll.setVisibility(mode == MODE_NONE ? View.GONE : View.VISIBLE);
        int vis = mode == MODE_NONE ? View.GONE : View.VISIBLE;
        btnSave.setVisibility(vis);
        btnShare.setVisibility(vis);
        refreshCtx();
    }

    private void onPaneChanged() {
        refreshCtx();
    }

    private void refreshCtx() {
        ctxBar.removeAllViews();
        if (mode != MODE_PDF || pdfPane == null) {
            ctxScroll.setVisibility(View.GONE);
            return;
        }
        final Annot s = pdfPane.getSelected();
        int tool = pdfPane.getTool();
        setActive(btnInk, tool == PdfPane.TOOL_INK);
        setActive(btnHi, tool == PdfPane.TOOL_HIGHLIGHT);
        setActive(btnCover, tool == PdfPane.TOOL_COVER);

        if (s != null) {
            ctxBar.addView(barBtn("➖", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pdfPane.scaleSelected(0.85f);
                }
            }));
            ctxBar.addView(barBtn("➕", new View.OnClickListener() {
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
        } else if (tool != PdfPane.TOOL_NONE) {
            String hint = tool == PdfPane.TOOL_INK ? "Dibuja con el dedo"
                    : tool == PdfPane.TOOL_HIGHLIGHT ? "Arrastra para resaltar" : "Arrastra para tapar";
            TextView tv = new TextView(this);
            tv.setText(hint);
            tv.setTextColor(Color.rgb(205, 205, 210));
            tv.setTextSize(13);
            tv.setPadding(dp(12), 0, dp(6), 0);
            ctxBar.addView(tv);
            if (tool == PdfPane.TOOL_INK) addDots();
            ctxBar.addView(barBtn("✔ Listo", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pdfPane.setTool(PdfPane.TOOL_NONE);
                }
            }));
        }
        if (pdfPane.canUndo()) {
            ctxBar.addView(barBtn("↩ Deshacer", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pdfPane.undo();
                }
            }));
        }
        ctxScroll.setVisibility(ctxBar.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    }

    private void addDots() {
        int[] cols = {0xFF111111, 0xFF1A3FD0, 0xFFD02020};
        for (final int col : cols) {
            View dot = new View(this);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(col);
            g.setStroke(dp(2), Color.WHITE);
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
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/pdf", MIME_DOCX});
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
        if (uri != null) openUri(uri);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        if (req == REQ_PICK) openUri(u);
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
        if (b[0] == 0x50 && b[1] == 0x4B) return DocxDoc.looksLikeDocx(f) ? KIND_DOCX : KIND_UNKNOWN;
        if ((b[0] & 0xFF) == 0xD0 && (b[1] & 0xFF) == 0xCF && (b[2] & 0xFF) == 0x11
                && (b[3] & 0xFF) == 0xE0) return KIND_DOC;
        return KIND_UNKNOWN;
    }

    private void openUri(final Uri uri) {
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
                    } else if (kind == KIND_DOC) {
                        tmp.delete();
                        postToast("Ese Word es del formato antiguo (.doc). Ábrelo en Word o Google Docs, "
                                + "guárdalo como .docx y vuelve a abrirlo aquí.", true);
                    } else {
                        tmp.delete();
                        postToast("Ese archivo no es un PDF ni un Word (.docx)", true);
                    }
                } catch (Throwable t) {
                    tmp.delete();
                    postToast("No he podido abrir ese archivo", true);
                }
            }
        });
    }

    private void showPdf(PdfPane.Opened o, String name, boolean fromDocx) {
        if (pdfPane == null) {
            pdfPane = new PdfPane(this);
            pdfPane.setListener(new PdfPane.Listener() {
                @Override
                public void onPaneChanged() {
                    MainActivity.this.onPaneChanged();
                }
            });
            frame.addView(pdfPane, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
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
        if (docxView == null) {
            docxView = new DocxView(this);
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
        if (mode == MODE_PDF && pdfPane != null
                && (pdfPane.getTool() != PdfPane.TOOL_NONE || pdfPane.getSelected() != null)) {
            pdfPane.setTool(PdfPane.TOOL_NONE);
            return;
        }
        if (mode == MODE_DOCX && docxView != null && docxView.isEditing()) {
            stopEdit();
            return;
        }
        super.onBackPressed();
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
                    a.text = s;
                    pdfPane.refresh();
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
        toast("Guardando…");
        ex.execute(new Runnable() {
            @Override
            public void run() {
                try (OutputStream os = getContentResolver().openOutputStream(uri, "wt")) {
                    if (os == null) throw new IOException("sin destino");
                    writePdfTo(os, src, snap);
                    postToast("Guardado ✔", false);
                } catch (Throwable t) {
                    postToast("No he podido guardar el PDF", true);
                }
            }
        });
    }

    private void writeDocx(final Uri uri) {
        if (docxView == null || docxView.getDoc() == null) return;
        final DocxDoc d = docxView.getDoc();
        d.commit();
        toast("Guardando…");
        ex.execute(new Runnable() {
            @Override
            public void run() {
                try (OutputStream os = getContentResolver().openOutputStream(uri, "wt")) {
                    if (os == null) throw new IOException("sin destino");
                    d.writeTo(os);
                    postToast("Guardado ✔", false);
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
        ex.shutdownNow();
    }
}
