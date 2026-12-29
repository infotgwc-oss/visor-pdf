package es.carlos.visorpdf;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Muestra un documento de Word como una hoja que se desplaza, y deja editar el texto. */
final class DocxView extends ScrollView {

    private static final int FLAGS = Spanned.SPAN_EXCLUSIVE_INCLUSIVE;

    private final List<ParaView> views = new ArrayList<>();
    private final float density;
    private ParaView focused;
    private boolean editing;
    private DocxDoc doc;

    // zoom con dos dedos: mientras se pellizca se estira la hoja; al soltar se recoloca el texto
    private LinearLayout sheet;
    private final List<TextView> prefixes = new ArrayList<>();
    private float textScale = 1f, live = 1f, pinchDist, midY;
    private boolean pinching;
    private Runnable onTap;
    private final android.view.GestureDetector taps;

    DocxView(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        setBackgroundColor(Color.rgb(222, 222, 226));
        taps = new android.view.GestureDetector(c, new android.view.GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (!editing && onTap != null) onTap.run();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (!editing) rescale(textScale > 1.05f || textScale < 0.95f ? 1f : 1.5f, e.getY());
                return true;
            }
        });
    }

    void setOnTap(Runnable r) {
        onTap = r;
    }

    private static float dist(MotionEvent e) {
        return Math.max(1f, (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)));
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (sheet == null) return super.dispatchTouchEvent(ev);
        int a = ev.getActionMasked();
        if (a == MotionEvent.ACTION_POINTER_DOWN && ev.getPointerCount() == 2) {
            MotionEvent stop = MotionEvent.obtain(ev);
            stop.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(stop);
            taps.onTouchEvent(stop);
            stop.recycle();
            pinching = true;
            live = 1f;
            pinchDist = dist(ev);
            midY = (ev.getY(0) + ev.getY(1)) / 2f;
            sheet.setPivotX((ev.getX(0) + ev.getX(1)) / 2f - sheet.getLeft());
            sheet.setPivotY(midY + getScrollY() - sheet.getTop());
            return true;
        }
        if (pinching) {
            if (a == MotionEvent.ACTION_MOVE && ev.getPointerCount() >= 2) {
                live = Math.max(0.6f / textScale, Math.min(3.5f / textScale, dist(ev) / pinchDist));
                sheet.setScaleX(live);
                sheet.setScaleY(live);
            } else if (a == MotionEvent.ACTION_POINTER_UP || a == MotionEvent.ACTION_UP
                    || a == MotionEvent.ACTION_CANCEL) {
                if (live != 1f) rescale(textScale * live, midY);
                live = 1f;
                if (a != MotionEvent.ACTION_POINTER_UP) pinching = false;
            }
            return true;
        }
        taps.onTouchEvent(ev);
        return super.dispatchTouchEvent(ev);
    }

    /** Cambia el tamaño de la letra dejando a la vista lo que había a la altura y. */
    private void rescale(float s, final float y) {
        textScale = s;
        final float at = (getScrollY() + y) / Math.max(1, sheet.getHeight());
        sheet.setScaleX(1f);
        sheet.setScaleY(1f);
        for (ParaView v : views) {
            v.setTextSize(TypedValue.COMPLEX_UNIT_DIP, v.para.basePt * DocxDoc.DISP * s);
            for (DocxDoc.SizeSpan q : v.getText().getSpans(0, v.length(), DocxDoc.SizeSpan.class)) q.zoom = s;
        }
        for (TextView t : prefixes) t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, (Float) t.getTag() * s);
        final LinearLayout now = sheet;
        now.addOnLayoutChangeListener(new OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                v.removeOnLayoutChangeListener(this);
                post(() -> scrollTo(0, Math.max(0, Math.round(at * now.getHeight() - y))));
            }
        });
        now.requestLayout();
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    DocxDoc getDoc() {
        return doc;
    }

    void load(DocxDoc d) {
        removeAllViews();
        views.clear();
        prefixes.clear();
        textScale = 1f;
        pinching = false;
        focused = null;
        editing = false;
        doc = d;
        LinearLayout col = new LinearLayout(getContext());
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(Color.WHITE);
        col.setPadding(dp(18), dp(22), dp(18), dp(60));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(8), dp(8), dp(8), dp(8));
        addView(col, lp);
        sheet = col;
        build(col, d.blocks);
        scrollTo(0, 0);
    }

    void release() {
        removeAllViews();
        views.clear();
        prefixes.clear();
        sheet = null;
        focused = null;
        doc = null;
    }

    private void build(LinearLayout parent, List<DocxDoc.Block> blocks) {
        for (DocxDoc.Block b : blocks) {
            if (b instanceof DocxDoc.Para) {
                parent.addView(buildPara((DocxDoc.Para) b));
            } else if (b instanceof DocxDoc.Table) {
                parent.addView(buildTable((DocxDoc.Table) b));
            }
        }
    }

    private View buildPara(DocxDoc.Para p) {
        Context ctx = getContext();
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wl.bottomMargin = dp(6);
        wrap.setLayoutParams(wl);

        ParaView pv = new ParaView(ctx, p);
        p.view = pv;
        views.add(pv);
        pv.setGravity(p.align == 1 ? Gravity.CENTER_HORIZONTAL
                : p.align == 2 ? Gravity.END : Gravity.START);
        pv.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean has) {
                if (has && v instanceof ParaView) focused = (ParaView) v;
            }
        });
        pv.setEditing(editing);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(Math.min(p.indentPt, 200f)), 0, 0, 0);
        if (p.prefix != null) {
            TextView pre = new TextView(ctx);
            pre.setText(p.prefix);
            pre.setTextColor(Color.BLACK);
            pre.setTextSize(TypedValue.COMPLEX_UNIT_DIP, p.basePt * DocxDoc.DISP);
            pre.setTag(p.basePt * DocxDoc.DISP);
            prefixes.add(pre);
            pre.setMinWidth(dp(22));
            pre.setPadding(0, 2, dp(6), 2);
            row.addView(pre, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        row.addView(pv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        wrap.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int maxW = getResources().getDisplayMetrics().widthPixels - dp(70);
        for (Bitmap b : p.images) {
            ImageView iv = new ImageView(ctx);
            iv.setAdjustViewBounds(true);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setImageBitmap(b);
            int w = Math.max(dp(40), Math.min(maxW, b.getWidth()));
            LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(
                    w, ViewGroup.LayoutParams.WRAP_CONTENT);
            il.topMargin = dp(4);
            wrap.addView(iv, il);
        }
        return wrap;
    }

    private View buildTable(DocxDoc.Table t) {
        Context ctx = getContext();
        LinearLayout tbl = new LinearLayout(ctx);
        tbl.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.bottomMargin = dp(8);
        tbl.setLayoutParams(tl);
        for (List<List<DocxDoc.Block>> row : t.rows) {
            LinearLayout r = new LinearLayout(ctx);
            r.setOrientation(LinearLayout.HORIZONTAL);
            tbl.addView(r, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            for (List<DocxDoc.Block> cell : row) {
                LinearLayout cl = new LinearLayout(ctx);
                cl.setOrientation(LinearLayout.VERTICAL);
                cl.setPadding(dp(6), dp(6), dp(6), dp(2));
                GradientDrawable gd = new GradientDrawable();
                gd.setColor(Color.WHITE);
                gd.setStroke(Math.max(1, dp(1)), Color.rgb(170, 170, 175));
                cl.setBackground(gd);
                build(cl, cell);
                r.addView(cl, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            }
        }
        return tbl;
    }

    // ------------------------------------------------------------------ edición

    boolean isEditing() {
        return editing;
    }

    void setEditing(boolean on) {
        editing = on;
        for (ParaView v : views) v.setEditing(on);
        if (!on) {
            View f = findFocus();
            if (f != null) {
                InputMethodManager imm = (InputMethodManager)
                        getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(f.getWindowToken(), 0);
                f.clearFocus();
            }
        }
    }

    /** what: 0 negrita, 1 cursiva, 2 subrayado. Devuelve un aviso si no se pudo, o null. */
    String toggle(int what) {
        ParaView pv = focused;
        if (pv == null) return "Toca primero el texto que quieres cambiar";
        Editable e = pv.getText();
        int s = pv.getSelectionStart(), t = pv.getSelectionEnd();
        if (s > t) {
            int x = s;
            s = t;
            t = x;
        }
        if (s < 0 || s == t) return "Selecciona primero el texto (mantén el dedo sobre una palabra)";
        if (what == 2) {
            toggleUnderline(e, s, t);
        } else {
            toggleStyle(e, s, t, what == 0 ? Typeface.BOLD : Typeface.ITALIC);
        }
        pv.para.dirty = true;
        return null;
    }

    private static void toggleStyle(Editable e, int s, int t, int flag) {
        boolean all = true;
        for (int i = s; i < t && all; i++) {
            boolean has = false;
            for (StyleSpan sp : e.getSpans(i, i + 1, StyleSpan.class)) {
                if ((sp.getStyle() & flag) != 0) {
                    has = true;
                    break;
                }
            }
            if (!has) all = false;
        }
        for (StyleSpan sp : e.getSpans(s, t, StyleSpan.class)) {
            if ((sp.getStyle() & flag) == 0) continue;
            int st = e.getSpanStart(sp), en = e.getSpanEnd(sp), style = sp.getStyle();
            e.removeSpan(sp);
            if (st < s) e.setSpan(new StyleSpan(style), st, s, FLAGS);
            if (en > t) e.setSpan(new StyleSpan(style), t, en, FLAGS);
            int rest = style & ~flag;
            if (rest != 0) e.setSpan(new StyleSpan(rest), Math.max(st, s), Math.min(en, t), FLAGS);
        }
        if (!all) e.setSpan(new StyleSpan(flag), s, t, FLAGS);
    }

    private static void toggleUnderline(Editable e, int s, int t) {
        boolean all = true;
        for (int i = s; i < t && all; i++) {
            boolean has = false;
            for (UnderlineSpan sp : e.getSpans(i, i + 1, UnderlineSpan.class)) {
                if ((e.getSpanFlags(sp) & 0x100) == 0) {
                    has = true;
                    break;
                }
            }
            if (!has) all = false;
        }
        for (UnderlineSpan sp : e.getSpans(s, t, UnderlineSpan.class)) {
            if ((e.getSpanFlags(sp) & 0x100) != 0) continue;
            int st = e.getSpanStart(sp), en = e.getSpanEnd(sp);
            e.removeSpan(sp);
            if (st < s) e.setSpan(new UnderlineSpan(), st, s, FLAGS);
            if (en > t) e.setSpan(new UnderlineSpan(), t, en, FLAGS);
        }
        if (!all) e.setSpan(new UnderlineSpan(), s, t, FLAGS);
    }
}
