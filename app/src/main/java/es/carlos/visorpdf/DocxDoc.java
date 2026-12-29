package es.carlos.visorpdf;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

/**
 * Lee un .docx (un zip con XML), lo convierte en bloques que se pueden mostrar y editar,
 * y lo vuelve a escribir cambiando SOLO los párrafos que el usuario ha tocado.
 */
final class DocxDoc {

    static final String W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    static final String R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    static final String A = "http://schemas.openxmlformats.org/drawingml/2006/main";
    static final String VML = "urn:schemas-microsoft-com:vml";

    /** Factor para mostrar puntos de Word como dp en pantalla. */
    static final float DISP = 1.3f;
    private static final int MAX_PARAS = 8000;

    // ------------------------------------------------------------------ modelo

    /** Tamaño de letra explícito, recordando los puntos exactos para no perder precisión. */
    static final class SizeSpan extends AbsoluteSizeSpan {
        final float pt;
        float zoom = 1f; // solo para verlo más grande en pantalla

        SizeSpan(float pt) {
            super(Math.round(pt * DISP), true);
            this.pt = pt;
        }

        @Override
        public void updateDrawState(android.text.TextPaint p) {
            p.setTextSize(getSize() * zoom * p.density);
        }

        @Override
        public void updateMeasureState(android.text.TextPaint p) {
            p.setTextSize(getSize() * zoom * p.density);
        }
    }

    /** Trozo de texto con un único formato. */
    static final class Seg {
        String text = "";
        boolean b, i, u;
        int color;   // 0 = automático
        float pt;
    }

    static abstract class Block {
    }

    static final class Para extends Block {
        Element el;
        SpannableStringBuilder text = new SpannableStringBuilder();
        float basePt = 11f;
        boolean baseB, baseI, baseU;
        int baseColor;
        int align;            // 0 izquierda, 1 centro, 2 derecha
        float indentPt;
        String prefix;        // viñeta o número
        final List<Bitmap> images = new ArrayList<>();
        boolean dirty;
        ParaView view;
        List<Seg> snap;
    }

    static final class Table extends Block {
        final List<List<List<Block>>> rows = new ArrayList<>();
    }

    private static final class Props {
        Boolean b, i, u, strike;
        Float pt;
        Integer color;
        String rStyle;

        void overlay(Props o) {
            if (o.b != null) b = o.b;
            if (o.i != null) i = o.i;
            if (o.u != null) u = o.u;
            if (o.strike != null) strike = o.strike;
            if (o.pt != null) pt = o.pt;
            if (o.color != null) color = o.color;
        }
    }

    private static final class Sty {
        String name, basedOn;
        final Props rp = new Props();
        int jc = -1;
    }

    // ------------------------------------------------------------------ estado

    final File file;
    private Document dom;
    private final Map<String, String> rels = new HashMap<>();
    private final Map<String, Sty> styles = new HashMap<>();
    private String defaultParaStyle;
    private float defaultPt = 11f;
    private final Map<Integer, Integer> numToAbs = new HashMap<>();
    private final Map<Integer, String[]> absFmt = new HashMap<>();
    private final Map<Integer, int[]> counters = new HashMap<>();
    final List<Block> blocks = new ArrayList<>();
    final List<Para> allParas = new ArrayList<>();
    boolean truncated;
    private int paraCount;

    private DocxDoc(File f) {
        file = f;
    }

    // ------------------------------------------------------------------ lectura

    static boolean looksLikeDocx(File f) {
        try (ZipFile z = new ZipFile(f)) {
            return z.getEntry("word/document.xml") != null;
        } catch (Exception e) {
            return false;
        }
    }

    static DocxDoc load(File f) throws Exception {
        DocxDoc d = new DocxDoc(f);
        try (ZipFile z = new ZipFile(f)) {
            ZipEntry de = z.getEntry("word/document.xml");
            if (de == null) throw new IOException("No es un documento de Word");
            try (InputStream in = z.getInputStream(de)) {
                d.dom = parseXml(in);
            }
            d.readRels(z);
            d.parseStyles(z);
            d.parseNumbering(z);
            Element body = child(d.dom.getDocumentElement(), "body");
            if (body != null) d.blocks.addAll(d.parseBlocks(z, body));
        }
        return d;
    }

    private static Document parseXml(InputStream in) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        try {
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        } catch (Exception ignored) {
        }
        return f.newDocumentBuilder().parse(in);
    }

    private static List<Element> kids(Node n) {
        List<Element> out = new ArrayList<>();
        for (Node c = n.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (c instanceof Element) out.add((Element) c);
        }
        return out;
    }

    private static boolean is(Element e, String local) {
        return local.equals(e.getLocalName());
    }

    private static Element child(Element p, String local) {
        for (Node c = p.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (c instanceof Element && local.equals(c.getLocalName())) return (Element) c;
        }
        return null;
    }

    private static String attr(Element e, String name) {
        String s = e.getAttributeNS(W, name);
        if (s == null || s.isEmpty()) s = e.getAttribute("w:" + name);
        return (s == null || s.isEmpty()) ? null : s;
    }

    private static int parseInt(String s, int def) {
        if (s == null) return def;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private void readRels(ZipFile z) {
        try {
            ZipEntry e = z.getEntry("word/_rels/document.xml.rels");
            if (e == null) return;
            try (InputStream in = z.getInputStream(e)) {
                Element root = parseXml(in).getDocumentElement();
                for (Element r : kids(root)) {
                    String id = r.getAttribute("Id");
                    String target = r.getAttribute("Target");
                    if (!id.isEmpty() && !target.isEmpty()) rels.put(id, target);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static boolean onOff(Element e) {
        String v = attr(e, "val");
        return !(v != null && (v.equals("0") || v.equals("false") || v.equals("off")));
    }

    private static void readRPr(Element rPr, Props p) {
        for (Element e : kids(rPr)) {
            String n = e.getLocalName();
            if (n == null) continue;
            switch (n) {
                case "b":
                    p.b = onOff(e);
                    break;
                case "i":
                    p.i = onOff(e);
                    break;
                case "strike":
                    p.strike = onOff(e);
                    break;
                case "u": {
                    String v = attr(e, "val");
                    p.u = v == null || !v.equals("none");
                    break;
                }
                case "sz": {
                    int hp = parseInt(attr(e, "val"), -1);
                    if (hp > 0) p.pt = hp / 2f;
                    break;
                }
                case "color": {
                    String v = attr(e, "val");
                    if (v != null && v.length() == 6) {
                        try {
                            p.color = 0xFF000000 | Integer.parseInt(v, 16);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    break;
                }
                case "rStyle":
                    p.rStyle = attr(e, "val");
                    break;
                default:
                    break;
            }
        }
    }

    private static int jcValue(String v) {
        if (v == null) return -1;
        if (v.equals("center")) return 1;
        if (v.equals("right") || v.equals("end")) return 2;
        return 0;
    }

    private void parseStyles(ZipFile z) {
        try {
            ZipEntry e = z.getEntry("word/styles.xml");
            if (e == null) return;
            Element root;
            try (InputStream in = z.getInputStream(e)) {
                root = parseXml(in).getDocumentElement();
            }
            Element dd = child(root, "docDefaults");
            if (dd != null) {
                Element rd = child(dd, "rPrDefault");
                Element rp = rd == null ? null : child(rd, "rPr");
                if (rp != null) {
                    Props p = new Props();
                    readRPr(rp, p);
                    if (p.pt != null) defaultPt = p.pt;
                }
            }
            for (Element s : kids(root)) {
                if (!is(s, "style")) continue;
                String id = attr(s, "styleId");
                if (id == null) continue;
                Sty st = new Sty();
                Element nm = child(s, "name");
                if (nm != null) st.name = attr(nm, "val");
                Element bo = child(s, "basedOn");
                if (bo != null) st.basedOn = attr(bo, "val");
                Element rp = child(s, "rPr");
                if (rp != null) readRPr(rp, st.rp);
                Element pp = child(s, "pPr");
                if (pp != null) {
                    Element jc = child(pp, "jc");
                    if (jc != null) st.jc = jcValue(attr(jc, "val"));
                }
                styles.put(id, st);
                if ("paragraph".equals(attr(s, "type")) && "1".equals(attr(s, "default"))) {
                    defaultParaStyle = id;
                }
            }
        } catch (Exception ignored) {
        }
    }

    private Props resolve(String id) {
        List<Sty> chain = new ArrayList<>();
        String cur = id;
        int guard = 0;
        while (cur != null && guard++ < 12) {
            Sty s = styles.get(cur);
            if (s == null) break;
            chain.add(0, s);
            cur = s.basedOn;
        }
        Props out = new Props();
        for (Sty s : chain) out.overlay(s.rp);
        return out;
    }

    private int styleJc(String id) {
        String cur = id;
        int guard = 0;
        while (cur != null && guard++ < 12) {
            Sty s = styles.get(cur);
            if (s == null) return -1;
            if (s.jc >= 0) return s.jc;
            cur = s.basedOn;
        }
        return -1;
    }

    private int headingLevel(String id) {
        Sty s = id == null ? null : styles.get(id);
        String n = s != null && s.name != null ? s.name.toLowerCase() : (id == null ? "" : id.toLowerCase());
        if (n.equals("title") || n.equals("título") || n.equals("titulo")) return 1;
        if (n.startsWith("heading") || n.startsWith("título") || n.startsWith("titulo")) {
            for (int i = n.length() - 1; i >= 0; i--) {
                char c = n.charAt(i);
                if (c >= '1' && c <= '9') return c - '0';
            }
            return 1;
        }
        return 0;
    }

    private void parseNumbering(ZipFile z) {
        try {
            ZipEntry e = z.getEntry("word/numbering.xml");
            if (e == null) return;
            Element root;
            try (InputStream in = z.getInputStream(e)) {
                root = parseXml(in).getDocumentElement();
            }
            for (Element el : kids(root)) {
                if (is(el, "abstractNum")) {
                    int id = parseInt(attr(el, "abstractNumId"), -1);
                    String[] fm = new String[9];
                    for (Element lvl : kids(el)) {
                        if (!is(lvl, "lvl")) continue;
                        int il = parseInt(attr(lvl, "ilvl"), 0);
                        Element nf = child(lvl, "numFmt");
                        if (il >= 0 && il < 9 && nf != null) fm[il] = attr(nf, "val");
                    }
                    absFmt.put(id, fm);
                } else if (is(el, "num")) {
                    int nid = parseInt(attr(el, "numId"), -1);
                    Element an = child(el, "abstractNumId");
                    if (an != null) numToAbs.put(nid, parseInt(attr(an, "val"), -1));
                }
            }
        } catch (Exception ignored) {
        }
    }

    private String prefixFor(int numId, int lvl) {
        if (lvl < 0 || lvl > 8) lvl = 0;
        String fmt = null;
        Integer abs = numToAbs.get(numId);
        if (abs != null) {
            String[] f = absFmt.get(abs);
            if (f != null) fmt = f[lvl];
        }
        int[] cnt = counters.get(numId);
        if (cnt == null) {
            cnt = new int[9];
            counters.put(numId, cnt);
        }
        cnt[lvl]++;
        for (int k = lvl + 1; k < 9; k++) cnt[k] = 0;
        int n = cnt[lvl];
        if (fmt == null || fmt.equals("bullet") || fmt.equals("none")) return lvl == 0 ? "•" : "–";
        switch (fmt) {
            case "lowerLetter":
                return (char) ('a' + (n - 1) % 26) + ".";
            case "upperLetter":
                return (char) ('A' + (n - 1) % 26) + ".";
            case "lowerRoman":
                return roman(n).toLowerCase() + ".";
            case "upperRoman":
                return roman(n) + ".";
            default:
                return n + ".";
        }
    }

    private static String roman(int n) {
        int[] v = {1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1};
        String[] s = {"M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length; i++) {
            while (n >= v[i]) {
                sb.append(s[i]);
                n -= v[i];
            }
        }
        return sb.toString();
    }

    private List<Block> parseBlocks(ZipFile z, Element container) {
        List<Block> out = new ArrayList<>();
        for (Element e : kids(container)) {
            if (is(e, "p")) {
                if (paraCount < MAX_PARAS) {
                    paraCount++;
                    out.add(parsePara(z, e));
                } else {
                    truncated = true;
                }
            } else if (is(e, "tbl")) {
                out.add(parseTable(z, e));
            } else if (is(e, "sdt")) {
                Element c = child(e, "sdtContent");
                if (c != null) out.addAll(parseBlocks(z, c));
            } else if (is(e, "customXml") || is(e, "ins")) {
                out.addAll(parseBlocks(z, e));
            }
        }
        return out;
    }

    private Table parseTable(ZipFile z, Element tbl) {
        Table t = new Table();
        for (Element tr : kids(tbl)) {
            if (!is(tr, "tr")) continue;
            List<List<Block>> row = new ArrayList<>();
            for (Element tc : kids(tr)) {
                if (is(tc, "tc")) row.add(parseBlocks(z, tc));
            }
            t.rows.add(row);
        }
        return t;
    }

    private static void collectRuns(Element parent, List<Element> out) {
        for (Element e : kids(parent)) {
            String n = e.getLocalName();
            if ("r".equals(n)) {
                out.add(e);
            } else if ("hyperlink".equals(n) || "ins".equals(n) || "smartTag".equals(n)
                    || "fldSimple".equals(n) || "sdt".equals(n) || "sdtContent".equals(n)
                    || "customXml".equals(n)) {
                collectRuns(e, out);
            }
        }
    }

    private static boolean hasDrawing(Element r) {
        return r.getElementsByTagNameNS(W, "drawing").getLength() > 0
                || r.getElementsByTagNameNS(W, "pict").getLength() > 0
                || r.getElementsByTagNameNS(W, "object").getLength() > 0;
    }

    private Para parsePara(ZipFile z, Element p) {
        Para para = new Para();
        para.el = p;
        allParas.add(para);

        String styleId = null;
        int numId = 0, ilvl = 0;
        int jc = -1;
        float leftTw = -1f;
        Element pPr = child(p, "pPr");
        if (pPr != null) {
            Element ps = child(pPr, "pStyle");
            if (ps != null) styleId = attr(ps, "val");
            Element j = child(pPr, "jc");
            if (j != null) jc = jcValue(attr(j, "val"));
            Element ind = child(pPr, "ind");
            if (ind != null) {
                String l = attr(ind, "left");
                if (l == null) l = attr(ind, "start");
                if (l != null) leftTw = parseInt(l, 0);
            }
            Element np = child(pPr, "numPr");
            if (np != null) {
                Element ni = child(np, "numId");
                Element il = child(np, "ilvl");
                if (ni != null) numId = parseInt(attr(ni, "val"), 0);
                if (il != null) ilvl = parseInt(attr(il, "val"), 0);
            }
        }
        String effStyle = styleId != null ? styleId : defaultParaStyle;
        Props base = resolve(effStyle);
        int hl = headingLevel(styleId);
        if (hl > 0) {
            if (base.pt == null) base.pt = hl == 1 ? 20f : hl == 2 ? 16f : 14f;
            if (base.b == null) base.b = Boolean.TRUE;
        }
        para.basePt = base.pt != null ? base.pt : defaultPt;
        para.baseB = Boolean.TRUE.equals(base.b);
        para.baseI = Boolean.TRUE.equals(base.i);
        para.baseU = Boolean.TRUE.equals(base.u);
        para.baseColor = base.color != null ? base.color : 0;
        int sj = jc >= 0 ? jc : styleJc(effStyle);
        para.align = sj < 0 ? 0 : sj;
        if (leftTw >= 0) para.indentPt = leftTw / 20f;
        if (numId > 0) {
            para.prefix = prefixFor(numId, ilvl);
            if (leftTw < 0) para.indentPt = 18f + 18f * ilvl;
        }

        List<Element> runs = new ArrayList<>();
        collectRuns(p, runs);
        SpannableStringBuilder sb = para.text;
        List<Object[]> pending = new ArrayList<>();
        for (Element r : runs) {
            Props eff = new Props();
            eff.overlay(base);
            Props direct = new Props();
            Element rPr = child(r, "rPr");
            if (rPr != null) readRPr(rPr, direct);
            if (direct.rStyle != null) eff.overlay(resolve(direct.rStyle));
            eff.overlay(direct);

            StringBuilder t = new StringBuilder();
            for (Element c : kids(r)) {
                String n = c.getLocalName();
                if (n == null) continue;
                switch (n) {
                    case "t":
                        t.append(c.getTextContent());
                        break;
                    case "tab":
                        t.append('\t');
                        break;
                    case "br":
                    case "cr":
                        t.append('\n');
                        break;
                    case "noBreakHyphen":
                        t.append('-');
                        break;
                    case "drawing":
                    case "pict":
                    case "object":
                        para.images.addAll(extractImages(z, c));
                        break;
                    default:
                        break;
                }
            }
            if (t.length() == 0) continue;
            int s = sb.length();
            sb.append(t);
            int e = sb.length();
            if (Boolean.TRUE.equals(eff.b)) pending.add(new Object[]{new StyleSpan(Typeface.BOLD), s, e});
            if (Boolean.TRUE.equals(eff.i)) pending.add(new Object[]{new StyleSpan(Typeface.ITALIC), s, e});
            if (Boolean.TRUE.equals(eff.u)) pending.add(new Object[]{new UnderlineSpan(), s, e});
            if (Boolean.TRUE.equals(eff.strike)) pending.add(new Object[]{new StrikethroughSpan(), s, e});
            if (eff.color != null) pending.add(new Object[]{new ForegroundColorSpan(eff.color), s, e});
            if (eff.pt != null && Math.abs(eff.pt - para.basePt) > 0.1f) {
                pending.add(new Object[]{new SizeSpan(eff.pt), s, e});
            }
        }
        for (Object[] o : pending) {
            sb.setSpan(o[0], (Integer) o[1], (Integer) o[2], Spanned.SPAN_EXCLUSIVE_INCLUSIVE);
        }
        return para;
    }

    // ------------------------------------------------------------------ imágenes

    private List<Bitmap> extractImages(ZipFile z, Element container) {
        List<Bitmap> out = new ArrayList<>();
        try {
            NodeList blips = container.getElementsByTagNameNS(A, "blip");
            for (int i = 0; i < blips.getLength(); i++) {
                Element b = (Element) blips.item(i);
                String id = b.getAttributeNS(R, "embed");
                Bitmap bm = loadImage(z, id);
                if (bm != null) out.add(bm);
            }
            NodeList vml = container.getElementsByTagNameNS(VML, "imagedata");
            for (int i = 0; i < vml.getLength(); i++) {
                Element b = (Element) vml.item(i);
                String id = b.getAttributeNS(R, "id");
                Bitmap bm = loadImage(z, id);
                if (bm != null) out.add(bm);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private Bitmap loadImage(ZipFile z, String relId) {
        if (relId == null || relId.isEmpty()) return null;
        String target = rels.get(relId);
        if (target == null) return null;
        String path = target.startsWith("/") ? target.substring(1) : normalize("word/" + target);
        try {
            ZipEntry e = z.getEntry(path);
            if (e == null || e.getSize() > 20L * 1024 * 1024) return null;
            byte[] data;
            try (InputStream in = z.getInputStream(e)) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[32 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                data = bos.toByteArray();
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            int sample = 1;
            while (o.outWidth / sample > 1400) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o2);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String normalize(String path) {
        List<String> parts = new ArrayList<>();
        for (String s : path.split("/")) {
            if (s.equals("..")) {
                if (!parts.isEmpty()) parts.remove(parts.size() - 1);
            } else if (!s.isEmpty() && !s.equals(".")) {
                parts.add(s);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ formato <-> segmentos

    private static boolean covers(Spanned e, Object sp, int s, int t) {
        return e.getSpanStart(sp) <= s && e.getSpanEnd(sp) >= t;
    }

    /** Divide un texto con spans en trozos de formato uniforme. */
    static List<Seg> segments(Editable e, float basePt) {
        List<Seg> out = new ArrayList<>();
        int n = e.length();
        if (n == 0) return out;
        TreeSet<Integer> cuts = new TreeSet<>();
        cuts.add(0);
        cuts.add(n);
        addCuts(cuts, e, e.getSpans(0, n, StyleSpan.class), n);
        addCuts(cuts, e, e.getSpans(0, n, UnderlineSpan.class), n);
        addCuts(cuts, e, e.getSpans(0, n, ForegroundColorSpan.class), n);
        addCuts(cuts, e, e.getSpans(0, n, SizeSpan.class), n);
        Integer[] arr = cuts.toArray(new Integer[0]);
        for (int k = 0; k + 1 < arr.length; k++) {
            int s = arr[k], t = arr[k + 1];
            if (s >= t) continue;
            Seg g = new Seg();
            g.text = e.subSequence(s, t).toString();
            g.pt = basePt;
            for (StyleSpan sp : e.getSpans(s, t, StyleSpan.class)) {
                if (!covers(e, sp, s, t)) continue;
                if ((sp.getStyle() & Typeface.BOLD) != 0) g.b = true;
                if ((sp.getStyle() & Typeface.ITALIC) != 0) g.i = true;
            }
            for (UnderlineSpan sp : e.getSpans(s, t, UnderlineSpan.class)) {
                if ((e.getSpanFlags(sp) & 0x100) != 0) continue; // texto en composición del teclado
                if (covers(e, sp, s, t)) g.u = true;
            }
            for (ForegroundColorSpan sp : e.getSpans(s, t, ForegroundColorSpan.class)) {
                if (covers(e, sp, s, t)) g.color = 0xFF000000 | (sp.getForegroundColor() & 0xFFFFFF);
            }
            for (SizeSpan sp : e.getSpans(s, t, SizeSpan.class)) {
                if (covers(e, sp, s, t)) g.pt = sp.pt;
            }
            Seg prev = out.isEmpty() ? null : out.get(out.size() - 1);
            if (prev != null && prev.b == g.b && prev.i == g.i && prev.u == g.u
                    && prev.color == g.color && Math.abs(prev.pt - g.pt) < 0.01f) {
                prev.text += g.text;
            } else {
                out.add(g);
            }
        }
        return out;
    }

    private static void addCuts(TreeSet<Integer> cuts, Spanned e, Object[] spans, int n) {
        for (Object sp : spans) {
            int s = Math.max(0, Math.min(n, e.getSpanStart(sp)));
            int t = Math.max(0, Math.min(n, e.getSpanEnd(sp)));
            cuts.add(s);
            cuts.add(t);
        }
    }

    /** Guarda en cada párrafo una copia de su texto actual (para exportar en otro hilo). */
    void snapshot() {
        for (Para p : allParas) {
            Editable cur = p.view != null ? p.view.getText() : p.text;
            p.snap = segments(cur, p.basePt);
        }
    }

    // ------------------------------------------------------------------ escritura

    private static final String[] RPR_ORDER = {"rStyle", "rFonts", "b", "bCs", "i", "iCs", "caps",
            "smallCaps", "strike", "dstrike", "outline", "shadow", "emboss", "imprint", "noProof",
            "snapToGrid", "vanish", "webHidden", "color", "spacing", "w", "kern", "position", "sz",
            "szCs", "highlight", "u", "effect", "bdr", "shd", "fitText", "vertAlign", "rtl", "cs",
            "em", "lang", "eastAsianLayout", "specVanish", "oMath"};

    private static int rank(Element e) {
        String n = e.getLocalName();
        for (int i = 0; i < RPR_ORDER.length; i++) if (RPR_ORDER[i].equals(n)) return i;
        return 99;
    }

    private static boolean stripped(String n) {
        return "rStyle".equals(n) || "b".equals(n) || "bCs".equals(n) || "i".equals(n)
                || "iCs".equals(n) || "u".equals(n) || "color".equals(n) || "sz".equals(n)
                || "szCs".equals(n);
    }

    /** Escribe en el documento los párrafos modificados. */
    boolean isDirty() {
        for (Para p : allParas) if (p.dirty) return true;
        return false;
    }

    void commit() {
        for (Para p : allParas) {
            if (p.dirty && p.view != null) {
                rewrite(p);
                p.dirty = false;
            }
        }
    }

    private Element w(String name) {
        return dom.createElementNS(W, "w:" + name);
    }

    private Element onOffEl(String name, boolean on) {
        Element e = w(name);
        if (!on) e.setAttributeNS(W, "w:val", "0");
        return e;
    }

    private void rewrite(Para p) {
        List<Seg> segs = segments(p.view.getText(), p.basePt);
        Element el = p.el;

        // propiedades de letra del primer trozo de texto original (tipo de letra, etc.)
        List<Element> runs = new ArrayList<>();
        collectRuns(el, runs);
        List<Element> template = new ArrayList<>();
        for (Element r : runs) {
            Element rp = child(r, "rPr");
            if (rp != null && !hasDrawing(r)) {
                for (Element k : kids(rp)) {
                    if (!stripped(k.getLocalName())) template.add(k);
                }
                break;
            }
        }
        // las copias se hacen antes de borrar nada
        List<Element> tpl = new ArrayList<>();
        for (Element k : template) tpl.add((Element) k.cloneNode(true));

        List<Node> toRemove = new ArrayList<>();
        for (Node c = el.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (c instanceof Element) {
                Element ce = (Element) c;
                if (is(ce, "pPr")) continue;
                if (is(ce, "r") && hasDrawing(ce)) continue;
            }
            toRemove.add(c);
        }
        for (Node c : toRemove) el.removeChild(c);
        for (Seg g : segs) el.appendChild(buildRun(g, p, tpl));
    }

    private Element buildRun(Seg g, Para p, List<Element> tpl) {
        Element r = w("r");
        List<Element> props = new ArrayList<>();
        for (Element t : tpl) props.add((Element) t.cloneNode(true));
        if (g.b != p.baseB) props.add(onOffEl("b", g.b));
        if (g.i != p.baseI) props.add(onOffEl("i", g.i));
        if (g.u != p.baseU) {
            Element u = w("u");
            u.setAttributeNS(W, "w:val", g.u ? "single" : "none");
            props.add(u);
        }
        if (g.color != 0 && g.color != p.baseColor) {
            Element c = w("color");
            c.setAttributeNS(W, "w:val", String.format("%06X", g.color & 0xFFFFFF));
            props.add(c);
        }
        if (Math.abs(g.pt - p.basePt) > 0.05f) {
            String hp = String.valueOf(Math.round(g.pt * 2f));
            Element sz = w("sz");
            sz.setAttributeNS(W, "w:val", hp);
            props.add(sz);
            Element szCs = w("szCs");
            szCs.setAttributeNS(W, "w:val", hp);
            props.add(szCs);
        }
        if (!props.isEmpty()) {
            Collections.sort(props, new Comparator<Element>() {
                @Override
                public int compare(Element a, Element b) {
                    return rank(a) - rank(b);
                }
            });
            Element rPr = w("rPr");
            for (Element e : props) rPr.appendChild(e);
            r.appendChild(rPr);
        }
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < g.text.length(); i++) {
            char ch = g.text.charAt(i);
            if (ch == '\t' || ch == '\n') {
                flushText(r, cur);
                r.appendChild(w(ch == '\t' ? "tab" : "br"));
            } else if (ch >= 0x20 || ch == '\r') {
                if (ch != '\r') cur.append(ch);
            }
        }
        flushText(r, cur);
        return r;
    }

    private void flushText(Element r, StringBuilder cur) {
        if (cur.length() == 0) return;
        Element t = w("t");
        t.setAttributeNS("http://www.w3.org/XML/1998/namespace", "xml:space", "preserve");
        t.setTextContent(cur.toString());
        r.appendChild(t);
        cur.setLength(0);
    }

    /** Escribe el .docx completo: todo igual salvo word/document.xml. */
    void writeTo(OutputStream out) throws Exception {
        dom.setXmlStandalone(true);
        Transformer tf = TransformerFactory.newInstance().newTransformer();
        tf.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        tf.transform(new DOMSource(dom), new StreamResult(bos));
        byte[] xml = bos.toByteArray();

        try (ZipFile z = new ZipFile(file)) {
            ZipOutputStream zo = new ZipOutputStream(out);
            Enumeration<? extends ZipEntry> en = z.entries();
            byte[] buf = new byte[32 * 1024];
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                zo.putNextEntry(new ZipEntry(e.getName()));
                if (e.getName().equals("word/document.xml")) {
                    zo.write(xml);
                } else if (!e.isDirectory()) {
                    try (InputStream in = z.getInputStream(e)) {
                        int n;
                        while ((n = in.read(buf)) > 0) zo.write(buf, 0, n);
                    }
                }
                zo.closeEntry();
            }
            zo.finish();
            zo.flush();
        }
    }
}
