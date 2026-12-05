package es.carlos.visorpdf;

import android.content.Context;
import android.graphics.Bitmap;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import com.tom_roush.pdfbox.pdmodel.font.PDFont;
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font;
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory;
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject;
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;
import com.tom_roush.pdfbox.util.Matrix;

import java.io.File;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Escribe las anotaciones DENTRO del PDF original (el texto del documento se conserva).
 */
final class PdfSaver {

    private PdfSaver() {
    }

    static void save(Context ctx, File src, OutputStream out, List<List<Annot>> pages) throws Exception {
        PDFBoxResourceLoader.init(ctx.getApplicationContext());
        PDDocument doc = PDDocument.load(src);
        try {
            Map<Bitmap, PDImageXObject> images = new HashMap<>();
            for (int i = 0; i < pages.size() && i < doc.getNumberOfPages(); i++) {
                List<Annot> list = pages.get(i);
                if (list.isEmpty()) continue;
                PDPage page = doc.getPage(i);
                PDRectangle box = page.getCropBox();
                int rot = ((page.getRotation() % 360) + 360) % 360;
                float w = box.getWidth(), h = box.getHeight();
                float llx = box.getLowerLeftX(), lly = box.getLowerLeftY();
                boolean swap = rot == 90 || rot == 270;
                float dw = swap ? h : w;   // medidas tal y como se ve la página
                float dh = swap ? w : h;
                Matrix m;
                switch (rot) {
                    case 90:
                        m = new Matrix(0, 1, -1, 0, llx + w, lly);
                        break;
                    case 180:
                        m = new Matrix(-1, 0, 0, -1, llx + w, lly + h);
                        break;
                    case 270:
                        m = new Matrix(0, -1, 1, 0, llx, lly + h);
                        break;
                    default:
                        m = new Matrix(1, 0, 0, 1, llx, lly);
                }
                PDPageContentStream cs = new PDPageContentStream(
                        doc, page, PDPageContentStream.AppendMode.APPEND, true, true);
                try {
                    cs.transform(m);
                    for (Annot a : list) drawAnnot(cs, doc, a, dw, dh, images);
                } finally {
                    cs.close();
                }
            }
            doc.save(out);
        } finally {
            doc.close();
        }
    }

    private static int red(int c) {
        return (c >> 16) & 0xFF;
    }

    private static int green(int c) {
        return (c >> 8) & 0xFF;
    }

    private static int blue(int c) {
        return c & 0xFF;
    }

    /** Dibuja en coordenadas "de pantalla" pasadas a PDF: origen abajo a la izquierda. */
    private static void drawAnnot(PDPageContentStream cs, PDDocument doc, Annot a,
                                  float dw, float dh, Map<Bitmap, PDImageXObject> images) throws Exception {
        switch (a.type) {
            case Annot.TEXT: {
                float fs = a.size * dw;
                PDFont font = PDType1Font.HELVETICA;
                String[] lines = a.text.split("\n", -1);
                for (int i = 0; i < lines.length; i++) {
                    String s = clean(lines[i]);
                    if (s.isEmpty()) continue;
                    float base = dh - (a.v * dh + fs * 0.8f + i * fs * 1.2f);
                    cs.beginText();
                    cs.setFont(font, fs);
                    cs.setNonStrokingColor(red(a.color), green(a.color), blue(a.color));
                    cs.newLineAtOffset(a.u * dw, base);
                    cs.showText(s);
                    cs.endText();
                }
                break;
            }
            case Annot.INK: {
                if (a.pts.isEmpty()) break;
                cs.setStrokingColor(red(a.color), green(a.color), blue(a.color));
                cs.setNonStrokingColor(red(a.color), green(a.color), blue(a.color));
                float sw = Math.max(0.3f, a.strokeW * dw);
                cs.setLineWidth(sw);
                cs.setLineCapStyle(1);
                cs.setLineJoinStyle(1);
                if (a.pts.size() == 1) {
                    float[] p = a.pts.get(0);
                    cs.moveTo(p[0] * dw, dh - p[1] * dh);
                    cs.lineTo(p[0] * dw + 0.01f, dh - p[1] * dh);
                } else {
                    float[] p0 = a.pts.get(0);
                    cs.moveTo(p0[0] * dw, dh - p0[1] * dh);
                    for (int i = 1; i < a.pts.size(); i++) {
                        float[] p = a.pts.get(i);
                        cs.lineTo(p[0] * dw, dh - p[1] * dh);
                    }
                }
                cs.stroke();
                break;
            }
            case Annot.RECT: {
                float x = Math.min(a.l, a.r) * dw;
                float x2 = Math.max(a.l, a.r) * dw;
                float yTop = Math.min(a.t, a.b) * dh;
                float yBot = Math.max(a.t, a.b) * dh;
                cs.saveGraphicsState();
                if (a.highlight) {
                    PDExtendedGraphicsState gs = new PDExtendedGraphicsState();
                    gs.setNonStrokingAlphaConstant(0.4f);
                    cs.setGraphicsStateParameters(gs);
                    cs.setNonStrokingColor(255, 235, 59);
                } else {
                    cs.setNonStrokingColor(255, 255, 255);
                }
                cs.addRect(x, dh - yBot, x2 - x, yBot - yTop);
                cs.fill();
                cs.restoreGraphicsState();
                break;
            }
            case Annot.SIGN: {
                if (a.bmp == null) break;
                PDImageXObject img = images.get(a.bmp);
                if (img == null) {
                    img = LosslessFactory.createFromImage(doc, a.bmp);
                    images.put(a.bmp, img);
                }
                float bw = a.w * dw;
                float bh = bw * a.bmp.getHeight() / a.bmp.getWidth();
                float x = a.cu * dw - bw / 2f;
                float yTop = a.cv * dh - bh / 2f;
                cs.drawImage(img, x, dh - (yTop + bh), bw, bh);
                break;
            }
            default: {
                float s = a.size * dw;
                float left = a.cu * dw - s / 2f;
                float top = a.cv * dh - s / 2f;
                float[] pts = a.cross ? Annot.CROSS : Annot.CHECK;
                cs.setStrokingColor(red(a.color), green(a.color), blue(a.color));
                cs.setLineWidth(0.12f * s);
                cs.setLineCapStyle(1);
                cs.setLineJoinStyle(1);
                if (a.cross) {
                    cs.moveTo(left + pts[0] * s, dh - (top + pts[1] * s));
                    cs.lineTo(left + pts[2] * s, dh - (top + pts[3] * s));
                    cs.stroke();
                    cs.moveTo(left + pts[4] * s, dh - (top + pts[5] * s));
                    cs.lineTo(left + pts[6] * s, dh - (top + pts[7] * s));
                    cs.stroke();
                } else {
                    cs.moveTo(left + pts[0] * s, dh - (top + pts[1] * s));
                    cs.lineTo(left + pts[2] * s, dh - (top + pts[3] * s));
                    cs.lineTo(left + pts[4] * s, dh - (top + pts[5] * s));
                    cs.stroke();
                }
            }
        }
    }

    /** Helvetica estándar solo admite Latin-1: dejamos acentos y ñ, cambiamos lo demás. */
    private static String clean(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '€') {
                sb.append("EUR");
            } else if (c == '\t') {
                sb.append("    ");
            } else if ((c >= 0x20 && c <= 0x7E) || (c >= 0xA0 && c <= 0xFF)) {
                sb.append(c);
            } else if (c == '“' || c == '”') {
                sb.append('"');
            } else if (c == '‘' || c == '’') {
                sb.append('\'');
            } else if (c == '–' || c == '—') {
                sb.append('-');
            } else if (c >= 0x20 && !Character.isISOControl(c) && !Character.isSurrogate(c)) {
                sb.append('?');
            }
        }
        return sb.toString();
    }
}
