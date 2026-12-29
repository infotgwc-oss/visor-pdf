package es.carlos.visorpdf;

import android.content.Context;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.text.PDFTextStripper;
import com.tom_roush.pdfbox.text.TextPosition;

import java.io.File;
import java.io.IOException;
import java.io.Writer;
import java.util.Arrays;
import java.util.List;

/** El texto de un PDF con el sitio que ocupa cada letra, para poder elegirlo y copiarlo. Un solo hilo. */
final class PdfText {

    /** Texto de una página. Las posiciones son fracciones de la página tal y como se ve. */
    static final class Page {
        final StringBuilder text = new StringBuilder();
        float[] box = new float[1024]; // izquierda, arriba, derecha, abajo; NaN en espacios y saltos añadidos
        int[] line = new int[256];
        private int lines;
        int tilted;

        private void add(char c, float l, float t, float r, float b) {
            int i = text.length();
            text.append(c);
            if (i >= line.length) {
                line = Arrays.copyOf(line, i * 2);
                box = Arrays.copyOf(box, i * 8);
            }
            line[i] = lines;
            box[i * 4] = l;
            box[i * 4 + 1] = t;
            box[i * 4 + 2] = r;
            box[i * 4 + 3] = b;
        }

        private void gap(char c) {
            int n = text.length();
            if (n == 0) return;
            char last = text.charAt(n - 1);
            if (last == '\n' || (c == ' ' && Character.isWhitespace(last))) return;
            add(c, Float.NaN, 0, 0, 0);
            if (c == '\n') lines++;
        }

        boolean has(int i) {
            return i >= 0 && i < text.length() && !Float.isNaN(box[i * 4]);
        }

        boolean empty() {
            return first() < 0;
        }

        int first() {
            for (int i = 0; i < text.length(); i++) if (has(i)) return i;
            return -1;
        }

        int last() {
            for (int i = text.length() - 1; i >= 0; i--) if (has(i)) return i;
            return -1;
        }

        /**
         * Letra más cercana al punto (u, v), o -1 si queda a más de max. ratio = alto / ancho de la página;
         * las distancias van en fracciones del ancho. La altura pesa más: manda el renglón.
         */
        int nearest(float u, float v, float ratio, float max) {
            int best = -1;
            float bd = Float.MAX_VALUE;
            for (int i = 0; i < text.length(); i++) {
                if (!has(i)) continue;
                float dx = Math.max(0, Math.max(box[i * 4] - u, u - box[i * 4 + 2]));
                float dy = Math.max(0, Math.max(box[i * 4 + 1] - v, v - box[i * 4 + 3])) * ratio;
                if (max > 0 && (dx > max || dy > max)) continue;
                float d = dx * dx + 9 * dy * dy;
                if (d < bd) {
                    bd = d;
                    best = i;
                }
            }
            return best;
        }

        /** Palabra que contiene la letra i: también correos, importes o teléfonos sin espacios. */
        int[] word(int i) {
            int a = i, b = i;
            while (a > 0 && !Character.isWhitespace(text.charAt(a - 1)) && text.charAt(a - 1) != 0xA0) a--;
            while (b < text.length() - 1 && !Character.isWhitespace(text.charAt(b + 1))
                    && text.charAt(b + 1) != 0xA0) b++;
            while (a < i && !Character.isLetterOrDigit(text.charAt(a))) a++;
            while (b > i && !Character.isLetterOrDigit(text.charAt(b))
                    && "€%$".indexOf(text.charAt(b)) < 0) b--;
            return new int[]{a, b};
        }

        String slice(int a, int b) {
            return text.substring(Math.max(0, a), Math.min(text.length(), b + 1)).trim();
        }
    }

    private final Context ctx;
    private final File file;
    private PDDocument doc;

    PdfText(Context c, File f) {
        ctx = c.getApplicationContext();
        file = f;
    }

    Page read(final int page) throws IOException {
        if (doc == null) {
            PDFBoxResourceLoader.init(ctx);
            doc = PDDocument.load(file);
        }
        Page out = extract(page, false);
        // texto tumbado en la página: hay que ordenarlo según su propia dirección
        return out.tilted * 2 > out.text.length() ? extract(page, true) : out;
    }

    private Page extract(final int page, boolean sort) throws IOException {
        final Page out = new Page();
        if (page < 0 || page >= doc.getNumberOfPages()) return out;
        final int rot = ((doc.getPage(page).getRotation() % 360) + 360) % 360;
        boolean swap = rot == 90 || rot == 270;
        float bw = doc.getPage(page).getCropBox().getWidth(), bh = doc.getPage(page).getCropBox().getHeight();
        final float w = swap ? bh : bw, h = swap ? bw : bh;
        PDFTextStripper st = new PDFTextStripper() {
            @Override
            protected void writeString(String s, List<TextPosition> pos) {
                for (TextPosition p : pos) put(out, p, rot, w, h);
            }

            @Override
            protected void writeWordSeparator() {
                out.gap(' ');
            }

            @Override
            protected void writeLineSeparator() {
                out.gap('\n');
            }

            @Override
            protected void writeParagraphSeparator() {
                out.gap('\n');
            }
        };
        st.setSortByPosition(sort);
        st.setStartPage(page + 1);
        st.setEndPage(page + 1);
        st.writeText(doc, new Writer() {
            @Override
            public void write(char[] b, int o, int n) {
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        return out;
    }

    private static void put(Page out, TextPosition p, int rot, float w, float h) {
        String s = p.getUnicode();
        if (s == null) return;
        float x = p.getX(), y = p.getY(), gw = p.getWidthDirAdj(), gh = Math.max(1f, p.getHeightDir());
        float up = gh * 1.25f, down = gh * 0.35f;
        int dir = ((Math.round(p.getDir()) - rot) % 360 + 360) % 360;
        if (dir != 0) out.tilted++;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < ' ' || c == 0xAD) continue;
            float a = gw * i / s.length(), b = gw * (i + 1) / s.length();
            float l, t, r, bt;
            if (dir == 90) {
                l = x - up;
                r = x + down;
                t = y - b;
                bt = y - a;
            } else if (dir == 270) {
                l = x - down;
                r = x + up;
                t = y + a;
                bt = y + b;
            } else if (dir == 180) {
                l = x - b;
                r = x - a;
                t = y - down;
                bt = y + up;
            } else {
                l = x + a;
                r = x + b;
                t = y - up;
                bt = y + down;
            }
            out.add(c, l / w, t / h, r / w, bt / h);
        }
    }

    void close() {
        try {
            if (doc != null) doc.close();
        } catch (IOException ignored) {
        }
        doc = null;
    }
}
