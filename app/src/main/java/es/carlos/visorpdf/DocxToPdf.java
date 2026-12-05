package es.carlos.visorpdf;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.pdf.PdfDocument;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;

/**
 * Convierte el documento de Word (con las ediciones que lleve) en un PDF A4 para poder firmarlo.
 * Es una maquetación sencilla: texto, formato básico, listas, tablas e imágenes.
 */
final class DocxToPdf {

    private static final int PW = 595, PH = 842;
    private static final float M = 56f;

    private DocxToPdf() {
    }

    /** Hay que llamar antes a doc.snapshot() en el hilo principal. */
    static void export(DocxDoc doc, File out) throws IOException {
        PdfDocument pdf = new PdfDocument();
        try {
            Layouter l = new Layouter(pdf);
            l.newPage();
            l.blocks(doc.blocks, M, PW - 2 * M);
            l.finish();
            try (FileOutputStream fo = new FileOutputStream(out)) {
                pdf.writeTo(fo);
            }
        } finally {
            pdf.close();
        }
    }

    private static final class Layouter {
        final PdfDocument pdf;
        PdfDocument.Page page;
        Canvas c;
        int pageNo = 0;
        float y;
        final float bottom = PH - M;
        final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

        Layouter(PdfDocument pdf) {
            this.pdf = pdf;
            border.setStyle(Paint.Style.STROKE);
            border.setStrokeWidth(0.6f);
            border.setColor(Color.rgb(120, 120, 125));
        }

        void newPage() {
            if (page != null) pdf.finishPage(page);
            pageNo++;
            page = pdf.startPage(new PdfDocument.PageInfo.Builder(PW, PH, pageNo).create());
            c = page.getCanvas();
            y = M;
        }

        void finish() {
            if (page != null) pdf.finishPage(page);
            page = null;
        }

        void blocks(List<DocxDoc.Block> bs, float x, float width) {
            for (DocxDoc.Block b : bs) {
                if (b instanceof DocxDoc.Para) {
                    para((DocxDoc.Para) b, x, width, true);
                } else if (b instanceof DocxDoc.Table) {
                    table((DocxDoc.Table) b, x, width);
                }
            }
        }

        void blocksNoBreak(List<DocxDoc.Block> bs, float x, float width) {
            for (DocxDoc.Block b : bs) {
                if (b instanceof DocxDoc.Para) {
                    para((DocxDoc.Para) b, x, width, false);
                } else if (b instanceof DocxDoc.Table) {
                    table((DocxDoc.Table) b, x, width);
                }
            }
        }

        StaticLayout layout(DocxDoc.Para p, float tw) {
            SpannableStringBuilder sb = new SpannableStringBuilder();
            if (p.snap != null) {
                for (DocxDoc.Seg g : p.snap) {
                    int s = sb.length();
                    sb.append(g.text);
                    int e = sb.length();
                    if (s == e) continue;
                    if (g.b && g.i) {
                        sb.setSpan(new StyleSpan(Typeface.BOLD_ITALIC), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    } else if (g.b) {
                        sb.setSpan(new StyleSpan(Typeface.BOLD), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    } else if (g.i) {
                        sb.setSpan(new StyleSpan(Typeface.ITALIC), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    if (g.u) sb.setSpan(new UnderlineSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    if (g.color != 0) {
                        sb.setSpan(new ForegroundColorSpan(g.color), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    if (Math.abs(g.pt - p.basePt) > 0.05f && p.basePt > 0) {
                        sb.setSpan(new RelativeSizeSpan(g.pt / p.basePt), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                }
            }
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            tp.setTextSize(p.basePt);
            tp.setColor(p.baseColor != 0 ? p.baseColor : Color.BLACK);
            tp.setTypeface(p.baseB ? Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) : Typeface.SANS_SERIF);
            Layout.Alignment al = p.align == 1 ? Layout.Alignment.ALIGN_CENTER
                    : p.align == 2 ? Layout.Alignment.ALIGN_OPPOSITE : Layout.Alignment.ALIGN_NORMAL;
            return StaticLayout.Builder.obtain(sb, 0, sb.length(), tp, Math.max(20, Math.round(tw)))
                    .setAlignment(al)
                    .setLineSpacing(0f, 1.12f)
                    .setIncludePad(false)
                    .build();
        }

        float[] imageSize(Bitmap b, float width) {
            float iw = Math.min(width, b.getWidth() * 0.55f);
            float ih = iw * b.getHeight() / b.getWidth();
            float maxH = bottom - M;
            if (ih > maxH) {
                float f = maxH / ih;
                iw *= f;
                ih = maxH;
            }
            return new float[]{iw, ih};
        }

        void para(DocxDoc.Para p, float x, float width, boolean allowBreak) {
            float indent = Math.min(p.indentPt, width * 0.6f);
            float tx = x + indent;
            float tw = Math.max(40f, width - indent);
            StaticLayout lay = layout(p, tw);
            int n = lay.getLineCount();
            int line = 0;
            boolean first = true;
            while (line < n) {
                float startTop = lay.getLineTop(line);
                int end = line;
                if (allowBreak) {
                    float avail = bottom - y;
                    while (end < n && lay.getLineBottom(end) - startTop <= avail + 0.5f) end++;
                } else {
                    end = n;
                }
                if (end == line) {
                    if (y > M + 1f) {
                        newPage();
                        continue;
                    }
                    end = line + 1;
                }
                float endBottom = lay.getLineBottom(end - 1);
                if (first && p.prefix != null) {
                    TextPaint pp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
                    pp.setTextSize(p.basePt);
                    pp.setColor(Color.BLACK);
                    c.drawText(p.prefix, Math.max(x, tx - 14f), y + lay.getLineBaseline(line) - startTop, pp);
                }
                c.save();
                c.translate(tx, y - startTop);
                c.clipRect(0f, startTop, tw, endBottom);
                lay.draw(c);
                c.restore();
                y += endBottom - startTop;
                line = end;
                first = false;
            }
            y += 4f;
            for (Bitmap b : p.images) {
                float[] sz = imageSize(b, width);
                if (allowBreak && y + sz[1] > bottom && y > M + 1f) newPage();
                c.drawBitmap(b, null, new RectF(x, y, x + sz[0], y + sz[1]), bmpPaint);
                y += sz[1] + 4f;
            }
        }

        float heightOf(List<DocxDoc.Block> bs, float width) {
            float h = 0f;
            for (DocxDoc.Block b : bs) {
                if (b instanceof DocxDoc.Para) {
                    DocxDoc.Para p = (DocxDoc.Para) b;
                    float indent = Math.min(p.indentPt, width * 0.6f);
                    h += layout(p, Math.max(40f, width - indent)).getHeight() + 4f;
                    for (Bitmap bm : p.images) h += imageSize(bm, width)[1] + 4f;
                } else if (b instanceof DocxDoc.Table) {
                    DocxDoc.Table t = (DocxDoc.Table) b;
                    for (List<List<DocxDoc.Block>> row : t.rows) h += rowHeight(row, width);
                    h += 6f;
                }
            }
            return h;
        }

        float rowHeight(List<List<DocxDoc.Block>> row, float width) {
            int n = Math.max(1, row.size());
            float cw = width / n;
            float pad = 4f;
            float h = 0f;
            for (List<DocxDoc.Block> cell : row) {
                h = Math.max(h, heightOf(cell, cw - 2 * pad) + 2 * pad);
            }
            return h;
        }

        void table(DocxDoc.Table t, float x, float width) {
            float pad = 4f;
            for (List<List<DocxDoc.Block>> row : t.rows) {
                int n = Math.max(1, row.size());
                float cw = width / n;
                float h = rowHeight(row, width);
                if (y + h > bottom && y > M + 1f) newPage();
                float top = y;
                for (int i = 0; i < row.size(); i++) {
                    float cx = x + i * cw;
                    c.drawRect(cx, top, cx + cw, top + h, border);
                    y = top + pad;
                    blocksNoBreak(row.get(i), cx + pad, cw - 2 * pad);
                }
                y = top + h;
            }
            y += 6f;
        }
    }
}
