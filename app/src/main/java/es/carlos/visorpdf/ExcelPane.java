package es.carlos.visorpdf;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;

/** Pantalla de Excel: barra para escribir, cuadrícula y pestañas de las hojas. */
final class ExcelPane extends LinearLayout implements SheetView.Listener {

    interface Listener {
        void onExcelChanged();

        void excelToast(String s);
    }

    private final float density;
    private final Listener listener;
    private final LinearLayout editRow, bottomRow, tabs;
    private final TextView ref, ok, cancel, stats;
    private final EditText input;
    private final SheetView grid;
    private XlsxDoc doc;
    private final ArrayList<XlsxDoc.Change> history = new ArrayList<>(), future = new ArrayList<>();
    private XlsxDoc.Change savedAt;
    private boolean lostSaved;
    private XlsxDoc.Clip clip;
    private boolean typing, filling;
    private int editRowAt, editColAt;
    private int pickStart = -1, pickEnd = -1; // última celda metida en la fórmula con un toque
    private boolean locked;

    ExcelPane(Context c, Listener l) {
        super(c);
        listener = l;
        density = getResources().getDisplayMetrics().density;
        setOrientation(VERTICAL);
        setBackgroundColor(Color.WHITE);

        editRow = new LinearLayout(c);
        editRow.setGravity(Gravity.CENTER_VERTICAL);
        editRow.setBackgroundColor(Color.rgb(246, 247, 250));
        editRow.setPadding(dp(8), dp(4), dp(4), dp(4));
        ref = label(14, Color.rgb(70, 74, 84));
        ref.setMinWidth(dp(46));
        ref.setGravity(Gravity.CENTER);
        editRow.addView(ref);
        input = new EditText(c);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        input.setTextColor(Color.BLACK);
        input.setHintTextColor(Color.rgb(150, 154, 164));
        input.setHint("Escribe un dato o =");
        input.setTextSize(16);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.WHITE);
        g.setCornerRadius(dp(6));
        g.setStroke(1, Color.rgb(200, 204, 212));
        input.setBackground(g);
        input.setPadding(dp(8), dp(7), dp(8), dp(7));
        LayoutParams il = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        il.setMargins(dp(6), 0, dp(2), 0);
        editRow.addView(input, il);
        cancel = label(20, Color.rgb(200, 50, 50));
        cancel.setText("✕");
        cancel.setContentDescription("Descartar");
        cancel.setPadding(dp(10), dp(6), dp(10), dp(6));
        cancel.setOnClickListener(v -> stopTyping(false));
        ok = label(20, Color.rgb(20, 140, 70));
        ok.setText("✔");
        ok.setContentDescription("Aceptar");
        ok.setPadding(dp(10), dp(6), dp(10), dp(6));
        ok.setOnClickListener(v -> {
            stopTyping(true);
            hideKeyboard();
        });
        editRow.addView(cancel);
        editRow.addView(ok);
        addView(editRow, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        grid = new SheetView(c);
        grid.setListener(this);
        addView(grid, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        bottomRow = new LinearLayout(c);
        bottomRow.setGravity(Gravity.CENTER_VERTICAL);
        bottomRow.setBackgroundColor(Color.rgb(238, 240, 244));
        tabs = new LinearLayout(c);
        HorizontalScrollView hs = new HorizontalScrollView(c);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(tabs);
        bottomRow.addView(hs, new LayoutParams(0, dp(38), 1f));
        stats = label(13, Color.rgb(60, 64, 74));
        stats.setSingleLine(true);
        stats.setPadding(dp(8), 0, dp(10), 0);
        bottomRow.addView(stats);
        addView(bottomRow, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int d) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int d) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (filling) return;
                pickStart = -1;
                begin();
            }
        });
        input.setOnFocusChangeListener((v, has) -> {
            if (has) begin();
        });
        input.setOnEditorActionListener((v, id, ev) -> {
            if (ev != null && ev.getAction() != KeyEvent.ACTION_DOWN) return true;
            stopTyping(true);
            grid.select(grid.row() + 1, grid.col());
            input.requestFocus();
            begin();
            input.selectAll();
            return true;
        });
        showButtons();
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private TextView label(int size, int color) {
        TextView t = new TextView(getContext());
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    private void hideKeyboard() {
        InputMethodManager m = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (m != null) m.hideSoftInputFromWindow(getWindowToken(), 0);
        input.clearFocus();
    }

    // ------------------------------------------------------------------ documento

    void load(XlsxDoc d) {
        history.clear();
        future.clear();
        savedAt = null;
        lostSaved = false;
        typing = false;
        locked = false;
        clip = null;
        doc = d;
        input.clearFocus();
        grid.show(d, d.active);
        buildTabs();
        showButtons();
    }

    void release() {
        grid.release();
        history.clear();
        future.clear();
        clip = null;
        doc = null;
        typing = false;
    }

    XlsxDoc getDoc() {
        return doc;
    }

    /** Mientras se guarda no se puede cambiar nada. */
    void lock(boolean on) {
        locked = on;
        input.setEnabled(!on);
    }

    void setChrome(boolean on) {
        if (!on) {
            stopTyping(true);
            hideKeyboard();
        }
        editRow.setVisibility(on ? VISIBLE : GONE);
        bottomRow.setVisibility(on ? VISIBLE : GONE);
    }

    private void buildTabs() {
        tabs.removeAllViews();
        for (int i = 0; i < doc.sheets.size(); i++) {
            if (doc.sheets.get(i).hidden) continue;
            final int k = i;
            boolean on = i == grid.sheet();
            TextView t = label(14, on ? Color.rgb(20, 90, 220) : Color.rgb(70, 74, 84));
            t.setText(doc.sheets.get(i).name);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(14), 0, dp(14), 0);
            t.setBackgroundColor(on ? Color.WHITE : Color.TRANSPARENT);
            t.setOnClickListener(v -> {
                stopTyping(true);
                grid.show(doc, k);
                buildTabs();
            });
            tabs.addView(t, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
    }

    // ------------------------------------------------------------------ escribir

    private void showButtons() {
        ok.setVisibility(typing ? VISIBLE : GONE);
        cancel.setVisibility(typing ? VISIBLE : GONE);
    }

    private void begin() {
        if (typing || doc == null) return;
        if (!doc.canEdit(grid.sheet(), grid.row(), grid.col())) {
            listener.excelToast("Esta celda forma parte de una fórmula especial y no se puede cambiar aquí");
            fill();
            input.clearFocus();
            return;
        }
        typing = true;
        editRowAt = grid.row();
        editColAt = grid.col();
        showButtons();
    }

    /** Termina de escribir. save = false deja la celda como estaba. */
    boolean stopTyping(boolean save) {
        if (!typing) return false;
        typing = false;
        pickStart = -1;
        String t = input.getText().toString();
        if (save && !locked && !t.equals(doc.editText(grid.sheet(), editRowAt, editColAt))) {
            push(doc.type(grid.sheet(), editRowAt, editColAt, t));
        }
        fill();
        showButtons();
        if (!save) hideKeyboard();
        return true;
    }

    boolean isTyping() {
        return typing;
    }

    private void fill() {
        filling = true;
        input.setText(doc == null ? "" : doc.editText(grid.sheet(), grid.row(), grid.col()));
        input.setSelection(input.length());
        filling = false;
    }

    @Override
    public void onSelect() {
        if (doc == null) return;
        stopTyping(true);
        fill();
        int[] q = grid.range();
        boolean one = grid.single();
        ref.setText(one ? Formula.refName(q[0], q[1])
                : Formula.refName(q[0], q[1]) + ":" + Formula.refName(q[2], q[3]));
        ref.setTextSize(one ? 14 : 11);
        if (input.hasFocus()) {
            begin();
            input.selectAll();
        }
        String s = "";
        if (!one) {
            double sum = 0;
            int n = 0;
            XlsxDoc.Sheet sh = doc.sheets.get(grid.sheet());
            for (int r = q[0]; r <= Math.min(q[2], sh.lastRow); r++) {
                for (int c = q[1]; c <= Math.min(q[3], sh.lastCol); c++) {
                    XlsxDoc.Cell x = sh.get(r, c);
                    if (x != null && x.value instanceof Double) {
                        sum += (Double) x.value;
                        n++;
                    }
                }
            }
            if (n > 0) s = "Suma " + NumFmt.format(sum, sum == Math.rint(sum) ? "#,##0" : "#,##0.00")
                    + "  ·  Media " + NumFmt.format(sum / n, "#,##0.##").replaceAll("[.,]$", "");
        }
        stats.setText(s);
        listener.onExcelChanged();
    }

    @Override
    public boolean onPickRef(int r, int c) {
        if (!typing || !input.hasFocus()) return false;
        Editable e = input.getText();
        if (e.length() == 0 || e.charAt(0) != '=') return false;
        int a = input.getSelectionStart(), b = input.getSelectionEnd();
        if (pickStart >= 0 && a == pickEnd && b == pickEnd) {
            a = pickStart;
        } else if (a == 0 || "=(;,+-*/^&<>:".indexOf(e.charAt(a - 1)) < 0) {
            return false;
        }
        String name = Formula.refName(r, c);
        filling = true;
        e.replace(Math.min(a, b), Math.max(a, b), name);
        filling = false;
        pickStart = Math.min(a, b);
        pickEnd = pickStart + name.length();
        input.setSelection(pickEnd);
        return true;
    }

    @Override
    public void onEditCell() {
        if (locked) return;
        input.requestFocus();
        begin();
        input.setSelection(input.length());
        InputMethodManager m = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (m != null) m.showSoftInput(input, 0);
    }

    // ------------------------------------------------------------------ cambios

    private void push(XlsxDoc.Change c) {
        history.add(c);
        if (savedAt != null && future.contains(savedAt)) lostSaved = true;
        future.clear();
        if (history.size() > 100) {
            if (savedAt == null || savedAt == history.get(0)) lostSaved = true;
            history.remove(0);
        }
        refresh();
    }

    private void refresh() {
        grid.layoutCells();
        fill();
        listener.onExcelChanged();
    }

    private XlsxDoc.Change top() {
        return history.isEmpty() ? null : history.get(history.size() - 1);
    }

    boolean hasChanges() {
        return doc != null && (typing && !input.getText().toString().equals(
                doc.editText(grid.sheet(), editRowAt, editColAt)) || lostSaved || top() != savedAt);
    }

    Object saveMark() {
        return top();
    }

    void markSaved(Object m) {
        savedAt = (XlsxDoc.Change) m;
        lostSaved = false;
    }

    boolean canUndo() {
        return !history.isEmpty();
    }

    boolean canRedo() {
        return !future.isEmpty();
    }

    void undo() {
        if (stopTyping(false) || locked || history.isEmpty()) return;
        step(history, future, true);
    }

    void redo() {
        if (stopTyping(false) || locked || future.isEmpty()) return;
        step(future, history, false);
    }

    private void step(ArrayList<XlsxDoc.Change> from, ArrayList<XlsxDoc.Change> to, boolean undo) {
        XlsxDoc.Change c = from.remove(from.size() - 1);
        try {
            if (undo) doc.undo(c);
            else doc.redo(c);
            to.add(c);
        } catch (Exception e) {
            listener.excelToast("No se ha podido deshacer");
        }
        if (c.sheet != grid.sheet()) {
            grid.show(doc, c.sheet);
            buildTabs();
        }
        refresh();
    }

    private boolean ready() {
        if (doc == null) return false;
        stopTyping(true);
        if (locked) listener.excelToast("Un momento, se está guardando…");
        return !locked;
    }

    /** Σ: suma los números que hay justo encima (o a la izquierda), o el rango elegido. */
    void autoSum() {
        if (!ready()) return;
        int[] q = grid.range();
        int s = grid.sheet();
        XlsxDoc.Sheet sh = doc.sheets.get(s);
        int r = q[0], c = q[1];
        int[] src;
        if (grid.single()) {
            int k = r;
            while (k > 0 && number(sh, k - 1, c)) k--;
            if (k < r) {
                src = new int[]{k, c, r - 1, c};
            } else {
                k = c;
                while (k > 0 && number(sh, r, k - 1)) k--;
                if (k == c) {
                    listener.excelToast("No hay números encima. Elige primero las celdas que quieres sumar");
                    return;
                }
                src = new int[]{r, k, r, c - 1};
            }
        } else {
            q[2] = Math.min(q[2], Math.max(q[0], sh.lastRow));
            q[3] = Math.min(q[3], Math.max(q[1], sh.lastCol));
            src = q;
            if (q[0] == q[2]) c = q[3] + 1; // una fila: el total va a la derecha
            else r = q[2] + 1;
            XlsxDoc.Cell x = sh.get(r, c);
            if (x != null && !x.blank()) {
                listener.excelToast("La celda " + Formula.refName(r, c) + " ya tiene algo. Déjala vacía y repite");
                return;
            }
        }
        push(doc.type(s, r, c, "=SUM(" + Formula.refName(src[0], src[1]) + ":" + Formula.refName(src[2], src[3]) + ")"));
        grid.select(r, c);
    }

    private static boolean number(XlsxDoc.Sheet s, int r, int c) {
        XlsxDoc.Cell x = s.get(r, c);
        return x != null && x.value instanceof Double;
    }

    /** Empieza a escribir =FUNCIÓN( en la celda, o la añade a la fórmula que se está escribiendo. */
    void insertFunction(String name) {
        if (doc == null || locked) return;
        String t = input.getText().toString();
        if (typing && t.startsWith("=") && input.hasFocus()) {
            input.getText().insert(input.getSelectionStart(), name + "(");
        } else {
            begin();
            if (!typing) return;
            input.setText("=" + name + "(");
            input.setSelection(input.length());
        }
        onEditCell();
    }

    void toggle(int what) {
        if (!ready()) return;
        XlsxDoc.Style st = doc.style(doc.sheets.get(grid.sheet()).styleAt(grid.row(), grid.col()));
        push(doc.format(grid.sheet(), grid.range(), what, what == XlsxDoc.F_BOLD ? !st.bold : !st.italic));
    }

    void format(int what, Object v) {
        if (ready()) push(doc.format(grid.sheet(), grid.range(), what, v));
    }

    void clearCells() {
        if (ready()) push(doc.clear(grid.sheet(), grid.range()));
    }

    void copy() {
        if (!ready()) return;
        clip = doc.copy(grid.sheet(), grid.range());
        ClipboardManager m = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
        String t = clip.text.length() > 200000 ? clip.text.substring(0, 200000) : clip.text;
        if (m != null) m.setPrimaryClip(ClipData.newPlainText("celdas", t));
        listener.excelToast("Copiado");
    }

    void paste() {
        if (!ready()) return;
        ClipboardManager m = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
        String t = null;
        if (m != null && m.hasPrimaryClip() && m.getPrimaryClip() != null && m.getPrimaryClip().getItemCount() > 0) {
            CharSequence s = m.getPrimaryClip().getItemAt(0).coerceToText(getContext());
            t = s == null ? null : s.toString();
        }
        // si lo último copiado es de otra app, se pega eso
        boolean own = clip != null && (t == null || clip.text.startsWith(t) || clip.text.isEmpty());
        if (own) push(doc.paste(grid.sheet(), grid.range(), clip));
        else if (t != null && !t.isEmpty()) push(doc.pasteText(grid.sheet(), grid.row(), grid.col(), t));
        else listener.excelToast("No hay nada copiado");
    }

    /** Inserta delante de lo elegido, o quita lo elegido. */
    void restructure(boolean rows, boolean insert) {
        if (!ready()) return;
        int s = grid.sheet();
        String no = doc.cannotRestructure(s);
        if (no != null) {
            listener.excelToast("Esta hoja tiene una " + no + " de Excel: insertar o quitar aquí la estropearía");
            return;
        }
        int[] q = grid.range();
        int a = rows ? q[0] : q[1], n = (rows ? q[2] : q[3]) - a + 1;
        if (n > 1000) {
            listener.excelToast("Son demasiadas de una vez");
            return;
        }
        try {
            push(doc.restructure(s, rows, a, insert ? n : -n));
            grid.select(grid.row(), grid.col());
        } catch (Exception e) {
            listener.excelToast("No se ha podido hacer el cambio");
        }
    }
}
