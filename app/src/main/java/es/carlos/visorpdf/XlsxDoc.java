package es.carlos.visorpdf;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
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
 * Un libro de Excel (.xlsx). Se lee entero, se calcula y se edita; al guardar se copia el archivo
 * original y solo cambian las celdas tocadas, así que gráficos, imágenes, macros, etc. se conservan.
 * Sin clases de Android, para poder probarlo en un ordenador.
 */
final class XlsxDoc implements Formula.Source {

    private static final String RNS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    /** Tamaño máximo (ya descomprimido) de una hoja que se puede abrir en un teléfono. */
    private static final long MAX_SHEET = 60L * 1024 * 1024;
    static final int MAX_ROWS = 1048576, MAX_COLS = 16384;

    static final class TooBig extends IOException {
        TooBig() {
            super("demasiado grande");
        }
    }

    static final class Cell {
        Object value;      // Double, String, Boolean, Formula.Err o null
        String formula;    // forma del archivo, sin =
        boolean array;     // fórmula matricial: se respeta, no se edita
        int style;
        Formula.Compiled code;
        boolean codeTried;
        int calc;          // última vuelta de cálculo en la que se resolvió
        boolean busy;

        Cell copy() {
            Cell c = new Cell();
            c.value = value;
            c.formula = formula;
            c.array = array;
            c.style = style;
            return c;
        }

        boolean blank() {
            return value == null && formula == null;
        }
    }

    static final class Sheet {
        String name, path;
        boolean hidden;
        Document dom;
        final TreeMap<Integer, TreeMap<Integer, Cell>> rows = new TreeMap<>();
        final Map<Integer, Float> colW = new HashMap<>(), rowH = new HashMap<>();
        final Set<Integer> hiddenRows = new HashSet<>(), hiddenCols = new HashSet<>();
        final Map<Integer, Integer> colStyle = new HashMap<>(), rowStyle = new HashMap<>();
        final List<int[]> merges = new ArrayList<>(); // r1, c1, r2, c2
        float defW = 8.43f + 0.71f, defH = 15f;
        int lastRow = -1, lastCol = -1;
        int freezeRows, freezeCols;
        final Set<Long> dirty = new HashSet<>();
        boolean structure; // el DOM ya se ha cambiado (filas o columnas)

        Cell get(int r, int c) {
            TreeMap<Integer, Cell> m = rows.get(r);
            return m == null ? null : m.get(c);
        }

        void put(int r, int c, Cell x) {
            TreeMap<Integer, Cell> m = rows.get(r);
            if (x == null) {
                if (m != null) m.remove(c);
                return;
            }
            if (m == null) rows.put(r, m = new TreeMap<>());
            m.put(c, x);
            if (!x.blank()) {
                lastRow = Math.max(lastRow, r);
                lastCol = Math.max(lastCol, c);
            }
        }

        int styleAt(int r, int c) {
            Cell x = get(r, c);
            if (x != null) return x.style;
            Integer s = rowStyle.get(r);
            if (s == null) s = colStyle.get(c);
            return s == null ? 0 : s;
        }
    }

    /** Aspecto de una celda. Los colores son 0xAARRGGBB; 0 = sin color. */
    static final class Style {
        boolean bold, italic, underline, strike, wrap;
        float size = 11;
        int color = 0xFF000000, fill;
        int h; // 0 automático, 1 izquierda, 2 centro, 3 derecha
        int v = 2; // 0 arriba, 1 centro, 2 abajo
        int[] border = new int[4]; // izq, arriba, dcha, abajo: color o 0
        String fmt = "General";
        boolean date;
    }

    final File file;
    final List<Sheet> sheets = new ArrayList<>();
    final List<Style> styles = new ArrayList<>();
    int active;
    private Document book, styleDom;
    private String bookPath, stylePath;
    private final List<String> shared = new ArrayList<>();
    private final int[] theme = {0xFFFFFFFF, 0xFF000000, 0xFFEEECE1, 0xFF1F497D, 0xFF4F81BD, 0xFFC0504D,
            0xFF9BBB59, 0xFF8064A2, 0xFF4BACC6, 0xFFF79646, 0xFF0000FF, 0xFF800080};
    private boolean stylesDirty, formulasDirty;
    private boolean date1904;
    private int round;

    // ------------------------------------------------------------------ abrir

    static boolean looksLikeXlsx(File f) {
        try (ZipFile z = new ZipFile(f)) {
            return z.getEntry("xl/workbook.xml") != null || findBook(z) != null;
        } catch (Exception e) {
            return false;
        }
    }

    private static String findBook(ZipFile z) throws Exception {
        ZipEntry e = z.getEntry("_rels/.rels");
        if (e == null) return null;
        for (Element r : kids(parse(z, e).getDocumentElement(), "Relationship")) {
            if (r.getAttribute("Type").endsWith("/officeDocument")) {
                String t = r.getAttribute("Target");
                if (t.startsWith("/")) t = t.substring(1);
                ZipEntry b = z.getEntry(t);
                if (b != null && t.endsWith(".xml") && parse(z, b).getDocumentElement().getLocalName().equals("workbook")) {
                    return t;
                }
            }
        }
        return null;
    }

    private XlsxDoc(File f) {
        file = f;
    }

    static XlsxDoc load(File f) throws Exception {
        XlsxDoc d = new XlsxDoc(f);
        try (ZipFile z = new ZipFile(f)) {
            d.bookPath = z.getEntry("xl/workbook.xml") != null ? "xl/workbook.xml" : findBook(z);
            if (d.bookPath == null) throw new IOException("no es un Excel");
            d.book = parse(z, z.getEntry(d.bookPath));
            Map<String, String[]> rels = new HashMap<>();
            String dir = d.bookPath.contains("/") ? d.bookPath.substring(0, d.bookPath.lastIndexOf('/') + 1) : "";
            ZipEntry re = z.getEntry(dir + "_rels/" + d.bookPath.substring(dir.length()) + ".rels");
            String sst = null, thm = null;
            if (re != null) {
                for (Element r : kids(parse(z, re).getDocumentElement(), "Relationship")) {
                    String t = r.getAttribute("Target"), type = r.getAttribute("Type");
                    t = t.startsWith("/") ? t.substring(1) : dir + t;
                    rels.put(r.getAttribute("Id"), new String[]{t, type});
                    if (type.endsWith("/sharedStrings")) sst = t;
                    else if (type.endsWith("/styles")) d.stylePath = t;
                    else if (type.endsWith("/theme")) thm = t;
                }
            }
            if (sst != null && z.getEntry(sst) != null) d.readShared(parse(z, z.getEntry(sst)));
            if (thm != null && z.getEntry(thm) != null) d.readTheme(parse(z, z.getEntry(thm)));
            if (d.stylePath != null && z.getEntry(d.stylePath) != null) {
                d.styleDom = parse(z, z.getEntry(d.stylePath));
                d.readStyles();
            }
            if (d.styles.isEmpty()) d.styles.add(new Style());
            Element root = d.book.getDocumentElement();
            Element pr = kid(root, "workbookPr");
            d.date1904 = pr != null && truth(pr.getAttribute("date1904"));
            Element list = kid(root, "sheets");
            if (list != null) {
                for (Element s : kids(list, "sheet")) {
                    String id = s.getAttributeNS(RNS, "id");
                    if (id.isEmpty()) id = s.getAttributeNS("http://purl.oclc.org/ooxml/officeDocument/relationships", "id");
                    String[] rel = rels.get(id);
                    if (rel == null || !rel[1].endsWith("/worksheet")) continue; // hojas de gráfico
                    ZipEntry e = z.getEntry(rel[0]);
                    if (e == null) continue;
                    if (e.getSize() > MAX_SHEET) throw new TooBig();
                    Sheet sh = new Sheet();
                    sh.name = s.getAttribute("name");
                    sh.path = rel[0];
                    sh.hidden = !s.getAttribute("state").isEmpty() && !s.getAttribute("state").equals("visible");
                    sh.dom = parse(z, e);
                    d.readSheet(sh);
                    d.sheets.add(sh);
                }
            }
        }
        if (d.sheets.isEmpty()) throw new IOException("sin hojas");
        while (d.active < d.sheets.size() - 1 && d.sheets.get(d.active).hidden) d.active++;
        if (d.missingResults()) d.recalc();
        return d;
    }

    private static Document parse(ZipFile z, ZipEntry e) throws Exception {
        try (InputStream in = z.getInputStream(e)) {
            return parse(in);
        }
    }

    private static Document parse(InputStream in) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        try {
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        } catch (Exception ignored) {
            // el lector de Android no conoce esta opción y tampoco carga entidades externas
        }
        return f.newDocumentBuilder().parse(in);
    }

    // ---- atajos de XML

    static List<Element> kids(Element p, String name) {
        List<Element> l = new ArrayList<>();
        if (p == null) return l;
        for (Node n = p.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element && name.equals(n.getLocalName())) l.add((Element) n);
        }
        return l;
    }

    static Element kid(Element p, String name) {
        if (p == null) return null;
        for (Node n = p.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element && name.equals(n.getLocalName())) return (Element) n;
        }
        return null;
    }

    private static Element make(Element like, String name) {
        String p = like.getPrefix();
        return like.getOwnerDocument().createElementNS(like.getNamespaceURI(), p == null ? name : p + ":" + name);
    }

    private static boolean truth(String s) {
        return s.equals("1") || s.equals("true");
    }

    private static int integer(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static float decimal(String s, float def) {
        try {
            return Float.parseFloat(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    // ---- textos, colores y estilos

    private void readShared(Document d) {
        for (Element si : kids(d.getDocumentElement(), "si")) shared.add(richText(si));
    }

    private static String richText(Element si) {
        StringBuilder sb = new StringBuilder();
        for (Node n = si.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element)) continue;
            if ("t".equals(n.getLocalName())) sb.append(n.getTextContent());
            else if ("r".equals(n.getLocalName())) {
                Element t = kid((Element) n, "t");
                if (t != null) sb.append(t.getTextContent());
            }
        }
        String s = sb.toString();
        return s.contains("_x000D_") ? s.replace("_x000D_", "") : s;
    }

    private void readTheme(Document d) {
        Element s = kid(kid(d.getDocumentElement(), "themeElements"), "clrScheme");
        String[] names = {"lt1", "dk1", "lt2", "dk2", "accent1", "accent2", "accent3", "accent4", "accent5",
                "accent6", "hlink", "folHlink"};
        for (int i = 0; i < names.length; i++) {
            Element c = kid(s, names[i]);
            if (c == null) continue;
            Element rgb = kid(c, "srgbClr"), sys = kid(c, "sysClr");
            String v = rgb != null ? rgb.getAttribute("val") : sys != null ? sys.getAttribute("lastClr") : "";
            if (v.length() == 6) theme[i] = 0xFF000000 | (int) Long.parseLong(v, 16);
        }
    }

    private static final int[] INDEXED = {0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
            0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
            0x800000, 0x008000, 0x000080, 0x808000, 0x800080, 0x008080, 0xC0C0C0, 0x808080,
            0x9999FF, 0x993366, 0xFFFFCC, 0xCCFFFF, 0x660066, 0xFF8080, 0x0066CC, 0xCCCCFF,
            0x000080, 0xFF00FF, 0xFFFF00, 0x00FFFF, 0x800080, 0x800000, 0x008080, 0x0000FF,
            0x00CCFF, 0xCCFFFF, 0xCCFFCC, 0xFFFF99, 0x99CCFF, 0xFF99CC, 0xCC99FF, 0xFFCC99,
            0x3366FF, 0x33CCCC, 0x99CC00, 0xFFCC00, 0xFF9900, 0xFF6600, 0x666699, 0x969696,
            0x003366, 0x339966, 0x003300, 0x333300, 0x993300, 0x993366, 0x333399, 0x333333};

    private int color(Element e, int def) {
        if (e == null) return def;
        int c;
        try {
            if (e.hasAttribute("rgb")) {
                String v = e.getAttribute("rgb");
                c = 0xFF000000 | (int) Long.parseLong(v.length() > 6 ? v.substring(v.length() - 6) : v, 16);
            } else if (e.hasAttribute("theme")) {
                int t = integer(e.getAttribute("theme"), 1);
                if (t < 0 || t >= theme.length) return def;
                c = theme[t];
            } else if (e.hasAttribute("indexed")) {
                int t = integer(e.getAttribute("indexed"), 64);
                if (t >= INDEXED.length) return def;
                c = 0xFF000000 | INDEXED[t];
            } else {
                return def;
            }
        } catch (NumberFormatException x) {
            return def;
        }
        float t = e.hasAttribute("tint") ? decimal(e.getAttribute("tint"), 0) : 0;
        if (t == 0) return c;
        int out = 0xFF;
        for (int s = 16; s >= 0; s -= 8) {
            float v = (c >> s) & 255;
            v = t < 0 ? v * (1 + t) : v + (255 - v) * t;
            out = out << 8 | Math.max(0, Math.min(255, Math.round(v)));
        }
        return out;
    }

    private void readStyles() {
        styles.clear();
        Element root = styleDom.getDocumentElement();
        Map<Integer, String> fmts = new HashMap<>();
        for (Element f : kids(kid(root, "numFmts"), "numFmt")) {
            fmts.put(integer(f.getAttribute("numFmtId"), -1), f.getAttribute("formatCode"));
        }
        List<Element> fonts = kids(kid(root, "fonts"), "font"), fills = kids(kid(root, "fills"), "fill"),
                borders = kids(kid(root, "borders"), "border");
        for (Element x : kids(kid(root, "cellXfs"), "xf")) {
            Style s = new Style();
            int id = integer(x.getAttribute("numFmtId"), 0);
            s.fmt = fmts.containsKey(id) ? fmts.get(id) : NumFmt.builtin(id);
            s.date = NumFmt.isDate(s.fmt);
            int k = integer(x.getAttribute("fontId"), 0);
            if (k >= 0 && k < fonts.size()) {
                Element f = fonts.get(k);
                s.bold = on(f, "b");
                s.italic = on(f, "i");
                s.strike = on(f, "strike");
                Element u = kid(f, "u");
                s.underline = u != null && !u.getAttribute("val").equals("none");
                Element z = kid(f, "sz");
                if (z != null) s.size = decimal(z.getAttribute("val"), 11);
                s.color = color(kid(f, "color"), 0xFF000000);
            }
            k = integer(x.getAttribute("fillId"), 0);
            if (k >= 0 && k < fills.size()) {
                Element p = kid(fills.get(k), "patternFill");
                String t = p == null ? "none" : p.getAttribute("patternType");
                if (t.equals("solid")) s.fill = color(kid(p, "fgColor"), 0);
                else if (t.startsWith("gray")) s.fill = 0xFFD9D9D9;
            }
            k = integer(x.getAttribute("borderId"), 0);
            if (k >= 0 && k < borders.size()) {
                String[] side = {"left", "top", "right", "bottom"};
                for (int i = 0; i < 4; i++) {
                    Element b = kid(borders.get(k), side[i]);
                    if (b != null && !b.getAttribute("style").isEmpty() && !b.getAttribute("style").equals("none")) {
                        s.border[i] = color(kid(b, "color"), 0xFF000000);
                    }
                }
            }
            Element a = kid(x, "alignment");
            if (a != null) {
                String h = a.getAttribute("horizontal"), v = a.getAttribute("vertical");
                s.h = h.equals("left") ? 1 : h.startsWith("center") ? 2 : h.equals("right") ? 3 : 0;
                s.v = v.equals("top") ? 0 : v.equals("center") ? 1 : 2;
                s.wrap = truth(a.getAttribute("wrapText"));
            }
            styles.add(s);
        }
    }

    private static boolean on(Element font, String name) {
        Element e = kid(font, name);
        return e != null && (!e.hasAttribute("val") || truth(e.getAttribute("val")));
    }

    Style style(int i) {
        return styles.get(i >= 0 && i < styles.size() ? i : 0);
    }

    // ---- hoja

    private void readSheet(Sheet s) {
        s.rows.clear();
        s.colW.clear();
        s.rowH.clear();
        s.hiddenCols.clear();
        s.hiddenRows.clear();
        s.colStyle.clear();
        s.rowStyle.clear();
        s.merges.clear();
        s.lastRow = s.lastCol = -1;
        Element root = s.dom.getDocumentElement();
        Element fp = kid(root, "sheetFormatPr");
        if (fp != null) {
            if (fp.hasAttribute("defaultColWidth")) s.defW = decimal(fp.getAttribute("defaultColWidth"), s.defW);
            if (fp.hasAttribute("defaultRowHeight")) s.defH = decimal(fp.getAttribute("defaultRowHeight"), s.defH);
        }
        Element pane = kid(kid(kid(root, "sheetViews"), "sheetView"), "pane");
        if (pane != null && pane.getAttribute("state").startsWith("frozen")) {
            s.freezeCols = Math.round(decimal(pane.getAttribute("xSplit"), 0));
            s.freezeRows = Math.round(decimal(pane.getAttribute("ySplit"), 0));
        }
        for (Element c : kids(kid(root, "cols"), "col")) {
            int a = integer(c.getAttribute("min"), 1) - 1, b = Math.min(integer(c.getAttribute("max"), 1) - 1, a + 2000);
            for (int i = a; i <= b; i++) {
                if (c.hasAttribute("width")) s.colW.put(i, decimal(c.getAttribute("width"), s.defW));
                if (truth(c.getAttribute("hidden"))) s.hiddenCols.add(i);
                if (c.hasAttribute("style")) s.colStyle.put(i, integer(c.getAttribute("style"), 0));
            }
        }
        for (Element m : kids(kid(root, "mergeCells"), "mergeCell")) {
            int[] q = range(m.getAttribute("ref"));
            if (q != null) s.merges.add(q);
        }
        Map<String, Object[]> sharedF = new HashMap<>();
        int r = -1;
        for (Element row : kids(kid(root, "sheetData"), "row")) {
            r = row.hasAttribute("r") ? integer(row.getAttribute("r"), r + 2) - 1 : r + 1;
            if (row.hasAttribute("ht")) s.rowH.put(r, decimal(row.getAttribute("ht"), s.defH));
            if (truth(row.getAttribute("hidden"))) s.hiddenRows.add(r);
            if (truth(row.getAttribute("customFormat"))) s.rowStyle.put(r, integer(row.getAttribute("s"), 0));
            int c = -1;
            for (Element e : kids(row, "c")) {
                int[] q = e.hasAttribute("r") ? Formula.parseRef(e.getAttribute("r")) : null;
                c = q == null ? c + 1 : q[1];
                Cell x = new Cell();
                x.style = integer(e.getAttribute("s"), 0);
                x.value = readValue(e);
                Element f = kid(e, "f");
                if (f != null) {
                    String t = f.getAttribute("t"), txt = f.getTextContent();
                    if (t.equals("shared")) {
                        String si = f.getAttribute("si");
                        if (!txt.isEmpty()) {
                            sharedF.put(si, new Object[]{txt, r, c});
                            x.formula = txt;
                        } else if (sharedF.containsKey(si)) {
                            Object[] m = sharedF.get(si);
                            x.formula = Formula.translate((String) m[0], r - (Integer) m[1], c - (Integer) m[2]);
                        }
                    } else if (t.equals("dataTable")) {
                        x.array = true;
                        x.formula = txt;
                    } else {
                        x.array = t.equals("array");
                        x.formula = txt;
                    }
                }
                s.put(r, c, x);
            }
        }
    }

    private Object readValue(Element c) {
        String t = c.getAttribute("t");
        if (t.equals("inlineStr")) {
            Element is = kid(c, "is");
            return is == null ? null : richText(is);
        }
        Element v = kid(c, "v");
        if (v == null) return null;
        String s = v.getTextContent();
        switch (t) {
            case "s": {
                int i = integer(s, -1);
                return i >= 0 && i < shared.size() ? shared.get(i) : "";
            }
            case "str":
                return s;
            case "b":
                return truth(s.trim());
            case "e":
                return new Formula.Err(s);
            default:
                try {
                    return s.trim().isEmpty() ? null : (Object) Double.parseDouble(s.trim());
                } catch (NumberFormatException e) {
                    return s;
                }
        }
    }

    static int[] range(String s) {
        String[] p = s.split(":");
        int[] a = Formula.parseRef(p[0]), b = p.length > 1 ? Formula.parseRef(p[1]) : a;
        if (a == null || b == null) return null;
        return new int[]{Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.max(a[0], b[0]), Math.max(a[1], b[1])};
    }

    // ------------------------------------------------------------------ cálculo

    @Override
    public int sheet(String name) {
        for (int i = 0; i < sheets.size(); i++) if (sheets.get(i).name.equalsIgnoreCase(name)) return i;
        return -1;
    }

    @Override
    public int lastRow(int s) {
        return sheets.get(s).lastRow;
    }

    @Override
    public int lastCol(int s) {
        return sheets.get(s).lastCol;
    }

    @Override
    public Object value(int s, int r, int c) {
        Cell x = sheets.get(s).get(r, c);
        if (x == null) return null;
        if (x.formula != null && x.calc != round) solve(s, r, c, x);
        return x.value;
    }

    private void solve(int s, int r, int c, Cell x) {
        if (x.busy) {
            x.value = Formula.CYCLE; // la celda depende de sí misma
            return;
        }
        if (!x.codeTried) {
            x.codeTried = true;
            if (!x.array && !date1904) {
                try {
                    x.code = Formula.compile(x.formula);
                } catch (Formula.Unsupported e) {
                    x.code = null;
                }
            }
        }
        x.calc = round;
        if (x.code == null) return; // se queda el valor que calculó Excel
        x.busy = true;
        x.calc = round - 1;
        try {
            Object v = x.code.eval(this, s, r, c);
            x.value = v;
        } catch (Formula.Unsupported e) {
            x.code = null;
        } finally {
            x.busy = false;
            x.calc = round;
        }
    }

    /** Recalcula el libro. Va en un hilo con mucha pila porque unas celdas llaman a otras en cadena. */
    void recalc() {
        round++;
        Thread t = new Thread(null, () -> {
            for (int s = 0; s < sheets.size(); s++) {
                for (Map.Entry<Integer, TreeMap<Integer, Cell>> row : sheets.get(s).rows.entrySet()) {
                    for (Map.Entry<Integer, Cell> e : row.getValue().entrySet()) {
                        if (e.getValue().formula != null) value(s, row.getKey(), e.getKey());
                    }
                }
            }
        }, "calculo", 256L * 1024 * 1024);
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Hay programas que guardan las fórmulas sin su resultado. */
    private boolean missingResults() {
        for (Sheet s : sheets) {
            for (TreeMap<Integer, Cell> row : s.rows.values()) {
                for (Cell c : row.values()) if (c.formula != null && c.value == null) return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ mostrar

    String display(int s, int r, int c) {
        Cell x = sheets.get(s).get(r, c);
        if (x == null || x.value == null) return "";
        if (x.value instanceof Double) {
            double v = (Double) x.value;
            Style st = style(x.style);
            if (st.date && date1904) v += 1462;
            return NumFmt.format(v, st.fmt);
        }
        if (x.value instanceof Boolean) return (Boolean) x.value ? NumFmt.TRUE() : NumFmt.FALSE();
        if (x.value instanceof Formula.Err) return Formula.errText(((Formula.Err) x.value).code, NumFmt.es());
        return (String) x.value;
    }

    /** Lo que aparece en la barra al tocar la celda. */
    String editText(int s, int r, int c) {
        Cell x = sheets.get(s).get(r, c);
        if (x == null) return "";
        if (x.formula != null) return "=" + Formula.toUser(x.formula, NumFmt.es());
        if (x.value instanceof Double) {
            double v = (Double) x.value;
            Style st = style(x.style);
            if (st.date) return display(s, r, c).contains("#") ? NumFmt.general(v, 15) : dateText(date1904 ? v + 1462 : v);
            if (st.fmt.endsWith("%")) return NumFmt.general(v * 100, 15) + "%";
            return NumFmt.general(v, 15);
        }
        return display(s, r, c);
    }

    private static String dateText(double v) {
        if (v < 1) return NumFmt.format(v, "h:mm:ss").replaceAll(":00$", "");
        String d = NumFmt.format(v, "dd/mm/yyyy");
        return v == Math.floor(v) ? d : d + " " + NumFmt.format(v, "h:mm");
    }

    // ------------------------------------------------------------------ editar

    /** Un cambio que se puede deshacer: celdas de antes y de después, o las hojas enteras. */
    static final class Change {
        int sheet;
        final Map<Long, Cell> before = new LinkedHashMap<>(), after = new LinkedHashMap<>();
        List<byte[]> xmlBefore, xmlAfter;
    }

    private static long key(int r, int c) {
        return (long) r << 20 | c;
    }

    private final class Edit {
        final Change ch = new Change();
        final Sheet sh;

        Edit(int s) {
            ch.sheet = s;
            sh = sheets.get(s);
        }

        void set(int r, int c, Cell x) {
            long k = key(r, c);
            Cell old = sh.get(r, c);
            if (!ch.before.containsKey(k)) ch.before.put(k, old == null ? null : old.copy());
            ch.after.put(k, x == null ? null : x.copy());
            if ((old != null && old.formula != null) || (x != null && x.formula != null)) formulasDirty = true;
            sh.put(r, c, x);
            sh.dirty.add(k);
        }

        Change done() {
            recalc();
            return ch;
        }
    }

    private void apply(Change c, boolean undo) throws Exception {
        if (c.xmlBefore != null) {
            formulasDirty = true;
            restore(undo ? c.xmlBefore : c.xmlAfter);
        } else {
            Sheet sh = sheets.get(c.sheet);
            for (Map.Entry<Long, Cell> e : (undo ? c.before : c.after).entrySet()) {
                int r = (int) (e.getKey() >> 20), k = (int) (e.getKey() & 0xFFFFF);
                Cell old = sh.get(r, k), x = e.getValue() == null ? null : e.getValue().copy();
                if ((old != null && old.formula != null) || (x != null && x.formula != null)) formulasDirty = true;
                sh.put(r, k, x);
                sh.dirty.add(e.getKey());
            }
        }
        recalc();
    }

    void undo(Change c) throws Exception {
        apply(c, true);
    }

    void redo(Change c) throws Exception {
        apply(c, false);
    }

    boolean canEdit(int s, int r, int c) {
        Cell x = sheets.get(s).get(r, c);
        return x == null || !x.array;
    }

    /** Escribe en una celda lo que ha tecleado la persona, entendiendo números, fechas y fórmulas. */
    Change type(int s, int r, int c, String text) {
        Edit e = new Edit(s);
        typeInto(e, r, c, text);
        return e.done();
    }

    private void typeInto(Edit e, int r, int c, String text) {
        int st = e.sh.styleAt(r, c);
        Cell x = new Cell();
        x.style = st;
        String t = text.trim();
        Style cur = style(st);
        if (t.isEmpty()) {
            e.set(r, c, st == 0 ? null : x);
            return;
        }
        if (cur.fmt.equals("@") && !t.startsWith("=")) {
            x.value = text;
        } else if (t.startsWith("=") && t.length() > 1) {
            x.formula = Formula.toFile(t.substring(1), NumFmt.es());
            String up = x.formula.toUpperCase(java.util.Locale.ROOT);
            if (cur.fmt.equals("General") && (up.startsWith("TODAY(") || up.startsWith("DATE(") || up.startsWith("EDATE(")
                    || up.startsWith("EOMONTH("))) {
                x.style = restyle(st, F_FORMAT, "dd/mm/yyyy");
            } else if (cur.fmt.equals("General") && up.startsWith("NOW(")) {
                x.style = restyle(st, F_FORMAT, "dd/mm/yyyy h:mm");
            }
            try {
                Formula.compile(x.formula);
            } catch (Formula.Unsupported u) {
                x.value = Formula.NAME;
            }
        } else if (t.equalsIgnoreCase("VERDADERO") || t.equalsIgnoreCase("TRUE")) {
            x.value = true;
        } else if (t.equalsIgnoreCase("FALSO") || t.equalsIgnoreCase("FALSE")) {
            x.value = false;
        } else {
            String money = t.replaceAll("[€\\s\\u00A0]", "");
            Double d;
            Double when = parseDate(t);
            if (when != null) {
                x.value = date1904 ? (Object) (when - 1462) : when;
                if (!cur.date) {
                    x.style = restyle(st, F_FORMAT, when < 1 ? "h:mm" : when == Math.floor(when) ? "dd/mm/yyyy" : "dd/mm/yyyy h:mm");
                }
            } else if (keepAsText(t)) {
                x.value = text;
            } else if ((d = Formula.parseNum(t)) != null) {
                x.value = d;
                if (t.endsWith("%") && !cur.fmt.contains("%")) {
                    x.style = restyle(st, F_FORMAT, d * 100 == Math.rint(d * 100) ? "0%" : "0.00%");
                }
            } else if (t.contains("€") && (d = Formula.parseNum(money)) != null) {
                x.value = d;
                if (!cur.fmt.contains("€")) x.style = restyle(st, F_FORMAT, "#,##0.00 \"€\"");
            } else {
                x.value = text;
            }
        }
        e.set(r, c, x);
    }

    /** Teléfonos, códigos postales y números de cuenta: si se tratan como número se estropean. */
    private static boolean keepAsText(String t) {
        String d = t.replaceAll("\\D", "");
        return t.matches("0\\d+") || t.matches("\\+\\d[\\d ]{6,}") || (t.matches("\\d+") && d.length() > 15);
    }

    private static Double parseDate(String t) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "(?:(\\d{1,2})[/-](\\d{1,2})[/-](\\d{4}|\\d{2}))?\\s*(?:(\\d{1,2}):(\\d{2})(?::(\\d{2}))?)?").matcher(t);
        if (!m.matches() || (m.group(1) == null && m.group(4) == null)) return null;
        double v = 0;
        if (m.group(1) != null) {
            int d = Integer.parseInt(m.group(1)), mo = Integer.parseInt(m.group(2)), y = Integer.parseInt(m.group(3));
            if (y < 100) y += y < 30 ? 2000 : 1900;
            if (mo < 1 || mo > 12 || d < 1 || y < 1900) return null;
            v = Formula.serial(y, mo, d);
            if (Formula.date(v).get(java.util.Calendar.DAY_OF_MONTH) != d) return null;
        }
        if (m.group(4) != null) {
            int h = Integer.parseInt(m.group(4)), mi = Integer.parseInt(m.group(5));
            int s = m.group(6) == null ? 0 : Integer.parseInt(m.group(6));
            if (h > 23 || mi > 59 || s > 59) return null;
            v += (h * 3600 + mi * 60 + s) / 86400.0;
        }
        return v;
    }

    /** Vacía un rango, dejando el formato. */
    Change clear(int s, int[] q) {
        Edit e = new Edit(s);
        for (int r = q[0]; r <= Math.min(q[2], e.sh.lastRow); r++) {
            for (int c = q[1]; c <= Math.min(q[3], e.sh.lastCol); c++) {
                Cell old = e.sh.get(r, c);
                if (old == null || old.blank() || old.array) continue;
                Cell x = new Cell();
                x.style = old.style;
                e.set(r, c, x);
            }
        }
        return e.done();
    }

    /** Copia de un rango, para pegarla después. */
    static final class Clip {
        int r, c, h, w;
        Cell[][] cells;
        String text;
    }

    Clip copy(int s, int[] q) {
        Sheet sh = sheets.get(s);
        Clip k = new Clip();
        k.r = q[0];
        k.c = q[1];
        k.h = Math.max(1, Math.min(q[2], Math.max(q[0], sh.lastRow)) - q[0] + 1);
        k.w = Math.max(1, Math.min(q[3], Math.max(q[1], sh.lastCol)) - q[1] + 1);
        k.cells = new Cell[k.h][k.w];
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < k.h; i++) {
            if (i > 0) sb.append('\n');
            for (int j = 0; j < k.w; j++) {
                Cell x = sh.get(k.r + i, k.c + j);
                k.cells[i][j] = x == null ? null : x.copy();
                if (j > 0) sb.append('\t');
                sb.append(display(s, k.r + i, k.c + j));
            }
        }
        k.text = sb.toString();
        return k;
    }

    /** Pega con la esquina en (r, c). Si el destino es mayor y lo copiado es una celda, lo rellena entero. */
    Change paste(int s, int[] q, Clip k) {
        Edit e = new Edit(s);
        int h = k.h, w = k.w;
        if (h == 1 && w == 1) {
            h = Math.min(q[2] - q[0] + 1, 20000);
            w = Math.min(q[3] - q[1] + 1, 500);
        }
        for (int i = 0; i < h && q[0] + i < MAX_ROWS; i++) {
            for (int j = 0; j < w && q[1] + j < MAX_COLS; j++) {
                int r = q[0] + i, c = q[1] + j;
                if (!canEdit(s, r, c)) continue;
                Cell src = k.cells[i % k.h][j % k.w];
                if (src == null) {
                    if (e.sh.get(r, c) != null) e.set(r, c, null);
                    continue;
                }
                Cell x = src.copy();
                x.array = false;
                if (src.array) x.formula = null;
                if (x.formula != null) {
                    x.formula = Formula.translate(x.formula, r - k.r - i % k.h, c - k.c - j % k.w);
                }
                e.set(r, c, x);
            }
        }
        return e.done();
    }

    /** Pega un texto de otra app: tabuladores entre columnas y saltos entre filas. */
    Change pasteText(int s, int r, int c, String text) {
        Edit e = new Edit(s);
        String[] rows = text.replace("\r\n", "\n").replaceAll("\n$", "").split("\n", -1);
        for (int i = 0; i < rows.length && r + i < MAX_ROWS; i++) {
            String[] cols = rows[i].split("\t", -1);
            for (int j = 0; j < cols.length && c + j < MAX_COLS; j++) {
                if (canEdit(s, r + i, c + j)) typeInto(e, r + i, c + j, cols[j]);
            }
        }
        return e.done();
    }

    // ---- formato

    static final int F_BOLD = 0, F_ITALIC = 1, F_FILL = 2, F_FORMAT = 3, F_ALIGN = 4;

    Change format(int s, int[] q, int what, Object v) {
        Edit e = new Edit(s);
        int r2 = Math.min(q[2], q[2] - q[0] > 5000 ? Math.max(q[0], e.sh.lastRow) : q[2]);
        int c2 = Math.min(q[3], q[3] - q[1] > 200 ? Math.max(q[1], e.sh.lastCol) : q[3]);
        for (int r = q[0]; r <= r2; r++) {
            for (int c = q[1]; c <= c2; c++) {
                Cell old = e.sh.get(r, c), x = old == null ? new Cell() : old.copy();
                x.style = restyle(e.sh.styleAt(r, c), what, v);
                e.set(r, c, x);
            }
        }
        return e.done();
    }

    private final Map<String, Integer> made = new HashMap<>();

    /** Índice de un estilo igual al dado salvo en una cosa; si hace falta se añade al libro. */
    private int restyle(int base, int what, Object v) {
        if (styleDom == null) return base;
        String k = base + "/" + what + "/" + v;
        Integer hit = made.get(k);
        if (hit != null) return hit;
        Element root = styleDom.getDocumentElement(), xfs = kid(root, "cellXfs");
        List<Element> all = kids(xfs, "xf");
        if (base >= all.size()) return base;
        Element x = (Element) all.get(base).cloneNode(true);
        if (what == F_BOLD || what == F_ITALIC) {
            Element fonts = kid(root, "fonts");
            List<Element> fl = kids(fonts, "font");
            int id = integer(x.getAttribute("fontId"), 0);
            if (id >= fl.size()) return base;
            Element f = (Element) fl.get(id).cloneNode(true);
            String tag = what == F_BOLD ? "b" : "i";
            Element had = kid(f, tag);
            if (had != null) f.removeChild(had);
            if ((Boolean) v) {
                // el orden importa para Excel: b, i, strike…
                Element b = kid(f, "b");
                f.insertBefore(make(f, tag), what == F_ITALIC && b != null ? b.getNextSibling() : f.getFirstChild());
            }
            fonts.appendChild(f);
            count(fonts, fl.size() + 1);
            x.setAttribute("fontId", "" + fl.size());
            x.setAttribute("applyFont", "1");
        } else if (what == F_FILL) {
            Element fills = kid(root, "fills");
            int n = kids(fills, "fill").size(), col = (Integer) v;
            if (col == 0) {
                x.setAttribute("fillId", "0");
            } else {
                Element f = make(fills, "fill"), p = make(fills, "patternFill"), fg = make(fills, "fgColor"),
                        bg = make(fills, "bgColor");
                p.setAttribute("patternType", "solid");
                fg.setAttribute("rgb", String.format("%08X", col));
                bg.setAttribute("indexed", "64");
                p.appendChild(fg);
                p.appendChild(bg);
                f.appendChild(p);
                fills.appendChild(f);
                count(fills, n + 1);
                x.setAttribute("fillId", "" + n);
            }
            x.setAttribute("applyFill", "1");
        } else if (what == F_FORMAT) {
            x.setAttribute("numFmtId", "" + formatId(root, (String) v));
            x.setAttribute("applyNumberFormat", "1");
        } else {
            Element a = kid(x, "alignment");
            if (a == null) {
                a = make(x, "alignment");
                x.insertBefore(a, x.getFirstChild());
            }
            a.setAttribute("horizontal", (String) v);
            x.setAttribute("applyAlignment", "1");
        }
        xfs.appendChild(x);
        count(xfs, all.size() + 1);
        stylesDirty = true;
        readStyles();
        made.put(k, all.size());
        return all.size();
    }

    private static void count(Element e, int n) {
        e.setAttribute("count", "" + n);
    }

    private int formatId(Element root, String code) {
        String[][] std = {{"General", "0"}, {"0", "1"}, {"0.00", "2"}, {"#,##0", "3"}, {"#,##0.00", "4"}, {"0%", "9"},
                {"0.00%", "10"}, {"dd/mm/yyyy", "14"}, {"h:mm", "20"}, {"@", "49"}};
        for (String[] s : std) if (s[0].equals(code)) return Integer.parseInt(s[1]);
        Element l = kid(root, "numFmts");
        int max = 163;
        for (Element f : kids(l, "numFmt")) {
            if (f.getAttribute("formatCode").equals(code)) return integer(f.getAttribute("numFmtId"), 0);
            max = Math.max(max, integer(f.getAttribute("numFmtId"), 0));
        }
        if (l == null) {
            l = make(root, "numFmts");
            root.insertBefore(l, root.getFirstChild());
        }
        Element f = make(l, "numFmt");
        f.setAttribute("numFmtId", "" + (max + 1));
        f.setAttribute("formatCode", code);
        l.appendChild(f);
        count(l, kids(l, "numFmt").size());
        return max + 1;
    }

    // ---- insertar y quitar filas o columnas

    /** Motivo por el que no se puede, o null. */
    String cannotRestructure(int s) {
        Element root = sheets.get(s).dom.getDocumentElement();
        if (kid(root, "tableParts") != null) return "tabla";
        for (TreeMap<Integer, Cell> row : sheets.get(s).rows.values()) for (Cell c : row.values()) if (c.array) return "matriz";
        return null;
    }

    Change restructure(int s, boolean rows, int at, int n) throws Exception {
        Change ch = new Change();
        ch.sheet = s;
        ch.xmlBefore = freeze();
        Sheet t = sheets.get(s);
        shiftSheet(t, rows, at, n);
        for (Sheet sh : sheets) {
            boolean changed = false;
            for (Element row : kids(kid(sh.dom.getDocumentElement(), "sheetData"), "row")) {
                for (Element c : kids(row, "c")) {
                    Element f = kid(c, "f");
                    if (f == null) continue;
                    String a = f.getTextContent(), b = Formula.shift(a, sh.name, t.name, rows, at, n);
                    if (!a.equals(b)) {
                        f.setTextContent(b);
                        changed = true;
                    }
                }
            }
            if (changed || sh == t) {
                sh.structure = true;
                readSheet(sh);
            }
        }
        for (Element d : kids(kid(book.getDocumentElement(), "definedNames"), "definedName")) {
            d.setTextContent(Formula.shift(d.getTextContent(), "", t.name, rows, at, n));
        }
        formulasDirty = true;
        recalc();
        ch.xmlAfter = freeze();
        return ch;
    }

    private static void shiftSheet(Sheet t, boolean rows, int at, int n) {
        Element root = t.dom.getDocumentElement(), data = kid(root, "sheetData");
        for (Element row : kids(data, "row")) {
            int r = integer(row.getAttribute("r"), 1) - 1;
            if (rows) {
                int[] m = Formula.shiftSpan(r, r, at, n);
                if (m == null) {
                    data.removeChild(row);
                    continue;
                }
                r = m[0];
                row.setAttribute("r", "" + (r + 1));
            }
            row.removeAttribute("spans");
            for (Element c : kids(row, "c")) {
                int[] q = Formula.parseRef(c.getAttribute("r"));
                if (!rows) {
                    int[] m = Formula.shiftSpan(q[1], q[1], at, n);
                    if (m == null) {
                        row.removeChild(c);
                        continue;
                    }
                    q[1] = m[0];
                }
                c.setAttribute("r", Formula.refName(r, q[1]));
            }
        }
        if (!rows) {
            Element cols = kid(root, "cols");
            for (Element c : kids(cols, "col")) {
                int[] m = Formula.shiftSpan(integer(c.getAttribute("min"), 1) - 1, integer(c.getAttribute("max"), 1) - 1, at, n);
                if (m == null) {
                    cols.removeChild(c);
                } else {
                    c.setAttribute("min", "" + (m[0] + 1));
                    c.setAttribute("max", "" + Math.min(MAX_COLS, m[1] + 1));
                }
            }
            if (cols != null && kids(cols, "col").isEmpty()) root.removeChild(cols);
        }
        Element merges = kid(root, "mergeCells");
        for (Element m : kids(merges, "mergeCell")) {
            String v = shiftRefs(m.getAttribute("ref"), rows, at, n);
            if (v.isEmpty() || !v.contains(":") || v.split(":")[0].equals(v.split(":")[1])) merges.removeChild(m);
            else m.setAttribute("ref", v);
        }
        if (merges != null) {
            int k = kids(merges, "mergeCell").size();
            if (k == 0) root.removeChild(merges);
            else count(merges, k);
        }
        attr(root, "dimension", "ref", rows, at, n);
        attr(root, "autoFilter", "ref", rows, at, n);
        attr(root, "conditionalFormatting", "sqref", rows, at, n);
        for (Element c : kids(root, "conditionalFormatting")) {
            for (Element r : kids(c, "cfRule")) {
                for (Element f : kids(r, "formula")) f.setTextContent(Formula.shift(f.getTextContent(), t.name, t.name, rows, at, n));
            }
        }
        Element dv = kid(root, "dataValidations");
        if (dv != null) {
            attr(dv, "dataValidation", "sqref", rows, at, n);
            int k = kids(dv, "dataValidation").size();
            if (k == 0) root.removeChild(dv);
            else count(dv, k);
        }
        Element hl = kid(root, "hyperlinks");
        if (hl != null) {
            attr(hl, "hyperlink", "ref", rows, at, n);
            if (kids(hl, "hyperlink").isEmpty()) root.removeChild(hl);
        }
    }

    private static void attr(Element p, String tag, String a, boolean rows, int at, int n) {
        for (Element e : kids(p, tag)) {
            String v = shiftRefs(e.getAttribute(a), rows, at, n);
            if (v.isEmpty()) p.removeChild(e);
            else e.setAttribute(a, v);
        }
    }

    private static String shiftRefs(String list, boolean rows, int at, int n) {
        StringBuilder sb = new StringBuilder();
        for (String s : list.trim().split("\\s+")) {
            String v = Formula.shift(s, "x", "x", rows, at, n);
            if (v.contains("#REF!")) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(v);
        }
        return sb.toString();
    }

    /** Pasa los cambios al XML y guarda una copia de todas las hojas (la última es el libro). */
    private List<byte[]> freeze() throws Exception {
        List<byte[]> l = new ArrayList<>();
        for (Sheet s : sheets) {
            flush(s);
            l.add(xml(s.dom));
        }
        l.add(xml(book));
        return l;
    }

    private void restore(List<byte[]> l) throws Exception {
        for (int i = 0; i < sheets.size(); i++) {
            Sheet s = sheets.get(i);
            s.dom = parse(new ByteArrayInputStream(l.get(i)));
            s.dirty.clear();
            s.structure = true;
            readSheet(s);
        }
        book = parse(new ByteArrayInputStream(l.get(l.size() - 1)));
    }

    // ------------------------------------------------------------------ guardar

    /** Escribe en el XML de la hoja las celdas tocadas y los resultados de las fórmulas. */
    private void flush(Sheet s) {
        Element root = s.dom.getDocumentElement(), data = kid(root, "sheetData");
        if (data == null) return;
        TreeMap<Integer, Element> rowEl = new TreeMap<>();
        int prev = -1;
        for (Element row : kids(data, "row")) {
            prev = row.hasAttribute("r") ? integer(row.getAttribute("r"), prev + 2) - 1 : prev + 1;
            row.setAttribute("r", "" + (prev + 1));
            rowEl.put(prev, row);
        }
        // celdas que hay que reescribir, por filas
        TreeMap<Integer, Set<Integer>> todo = new TreeMap<>();
        for (long k : s.dirty) todo.computeIfAbsent((int) (k >> 20), z -> new HashSet<>()).add((int) (k & 0xFFFFF));
        for (Map.Entry<Integer, TreeMap<Integer, Cell>> row : s.rows.entrySet()) {
            for (Map.Entry<Integer, Cell> e : row.getValue().entrySet()) {
                if (e.getValue().formula != null && !e.getValue().array) {
                    todo.computeIfAbsent(row.getKey(), z -> new HashSet<>()).add(e.getKey());
                }
            }
        }
        for (Map.Entry<Integer, Set<Integer>> t : todo.entrySet()) {
            int r = t.getKey();
            Element row = rowEl.get(r);
            if (row == null) {
                row = make(data, "row");
                row.setAttribute("r", "" + (r + 1));
                Map.Entry<Integer, Element> next = rowEl.higherEntry(r);
                data.insertBefore(row, next == null ? null : next.getValue());
                rowEl.put(r, row);
            }
            row.removeAttribute("spans");
            TreeMap<Integer, Element> cellEl = new TreeMap<>();
            int pc = -1;
            for (Element c : kids(row, "c")) {
                int[] q = c.hasAttribute("r") ? Formula.parseRef(c.getAttribute("r")) : null;
                pc = q == null ? pc + 1 : q[1];
                c.setAttribute("r", Formula.refName(r, pc));
                cellEl.put(pc, c);
            }
            for (int c : t.getValue()) {
                Cell x = s.get(r, c);
                Element old = cellEl.get(c);
                if (x == null) {
                    if (old != null) {
                        row.removeChild(old);
                        cellEl.remove(c);
                    }
                    continue;
                }
                if (old == null) {
                    old = make(row, "c");
                    old.setAttribute("r", Formula.refName(r, c));
                    Map.Entry<Integer, Element> next = cellEl.higherEntry(c);
                    row.insertBefore(old, next == null ? null : next.getValue());
                    cellEl.put(c, old);
                }
                writeCell(old, x);
            }
        }
        if (!s.dirty.isEmpty()) s.structure = true;
        s.dirty.clear();
        // el rango usado, para que otros programas no corten la hoja
        Element dim = kid(root, "dimension");
        if (dim != null && s.lastRow >= 0) {
            int[] q = range(dim.getAttribute("ref"));
            int r0 = q == null ? 0 : q[0], c0 = q == null ? 0 : q[1];
            if (!s.rows.isEmpty()) r0 = Math.min(r0, s.rows.firstKey());
            for (TreeMap<Integer, Cell> m : s.rows.values()) if (!m.isEmpty()) c0 = Math.min(c0, m.firstKey());
            dim.setAttribute("ref", Formula.refName(r0, c0) + ":" + Formula.refName(
                    Math.max(s.lastRow, q == null ? 0 : q[2]), Math.max(s.lastCol, q == null ? 0 : q[3])));
        }
    }

    private static void writeCell(Element e, Cell x) {
        while (e.getFirstChild() != null) e.removeChild(e.getFirstChild());
        e.removeAttribute("t");
        e.removeAttribute("cm");
        e.removeAttribute("vm");
        if (x.style != 0) e.setAttribute("s", "" + x.style);
        else e.removeAttribute("s");
        if (x.formula != null) {
            Element f = make(e, "f");
            f.setTextContent(x.formula);
            e.appendChild(f);
        }
        if (x.value == null) return;
        if (x.value instanceof String && x.formula == null) {
            e.setAttribute("t", "inlineStr");
            Element is = make(e, "is"), t = make(e, "t");
            t.setTextContent(legal((String) x.value));
            t.setAttributeNS("http://www.w3.org/XML/1998/namespace", "xml:space", "preserve");
            is.appendChild(t);
            e.appendChild(is);
            return;
        }
        Element v = make(e, "v");
        if (x.value instanceof String) {
            e.setAttribute("t", "str");
            v.setTextContent(legal((String) x.value));
        } else if (x.value instanceof Boolean) {
            e.setAttribute("t", "b");
            v.setTextContent((Boolean) x.value ? "1" : "0");
        } else if (x.value instanceof Formula.Err) {
            e.setAttribute("t", "e");
            v.setTextContent(((Formula.Err) x.value).code);
        } else {
            double d = (Double) x.value;
            v.setTextContent(d == Math.rint(d) && Math.abs(d) < 1e15 ? Long.toString((long) d) : Double.toString(d));
        }
        e.appendChild(v);
    }

    /** Fuera los caracteres que un XML no admite. */
    private static String legal(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x20 && c != 0xFFFE && c != 0xFFFF || c == '\n' || c == '\t') sb.append(c);
        }
        return sb.toString();
    }

    private static byte[] xml(Document d) throws Exception {
        d.setXmlStandalone(true);
        Transformer tf = TransformerFactory.newInstance().newTransformer();
        tf.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        tf.transform(new DOMSource(d), new StreamResult(bos));
        return bos.toByteArray();
    }

    void writeTo(OutputStream out) throws Exception {
        Map<String, byte[]> swap = new HashMap<>();
        for (Sheet s : sheets) {
            if (s.dirty.isEmpty() && !s.structure && !recalcNeeded(s)) continue;
            flush(s);
            s.structure = true; // desde ahora, en cada guardado va el XML cambiado
            swap.put(s.path, xml(s.dom));
        }
        Set<String> drop = new HashSet<>();
        if (!swap.isEmpty()) {
            // Excel vuelve a calcular todo al abrirlo
            Element root = book.getDocumentElement(), pr = kid(root, "calcPr");
            if (pr == null) {
                pr = make(root, "calcPr");
                Node before = null;
                for (String t : new String[]{"oleSize", "customWorkbookViews", "pivotCaches", "smartTagPr", "smartTagTypes",
                        "webPublishing", "fileRecoveryPr", "webPublishObjects", "extLst"}) {
                    if (before == null) before = kid(root, t);
                }
                root.insertBefore(pr, before);
            }
            pr.setAttribute("fullCalcOnLoad", "1");
            swap.put(bookPath, xml(book));
        }
        if (stylesDirty) swap.put(stylePath, xml(styleDom));
        try (ZipFile z = new ZipFile(file)) {
            if (formulasDirty) {
                // la cadena de cálculo antigua ya no vale; Excel la rehace solo
                for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
                    String n = en.nextElement().getName();
                    if (n.endsWith("calcChain.xml")) drop.add(n);
                }
                if (!drop.isEmpty()) {
                    strip(z, swap, "[Content_Types].xml", "PartName");
                    String dir = bookPath.substring(0, bookPath.lastIndexOf('/') + 1);
                    strip(z, swap, dir + "_rels/" + bookPath.substring(dir.length()) + ".rels", "Target");
                }
            }
            ZipOutputStream zo = new ZipOutputStream(out);
            byte[] buf = new byte[32 * 1024];
            for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                if (drop.contains(e.getName())) continue;
                zo.putNextEntry(new ZipEntry(e.getName()));
                byte[] x = swap.get(e.getName());
                if (x != null) {
                    zo.write(x);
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

    /** ¿Alguna hoja sin tocar tiene fórmulas cuyo resultado puede haber cambiado? */
    private boolean recalcNeeded(Sheet s) {
        if (round == 0) return false;
        for (TreeMap<Integer, Cell> row : s.rows.values()) for (Cell c : row.values()) if (c.formula != null) return true;
        return false;
    }

    private static void strip(ZipFile z, Map<String, byte[]> swap, String part, String a) throws Exception {
        ZipEntry e = z.getEntry(part);
        if (e == null) return;
        Document d = parse(z, e);
        Element root = d.getDocumentElement();
        for (Node n = root.getFirstChild(); n != null; ) {
            Node next = n.getNextSibling();
            if (n instanceof Element && ((Element) n).getAttribute(a).endsWith("calcChain.xml")) root.removeChild(n);
            n = next;
        }
        swap.put(part, xml(d));
    }
}
