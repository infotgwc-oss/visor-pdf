package es.carlos.visorpdf;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class XlsxTest {

    private static final String NS = "xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" "
            + "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"";
    private static final String HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>";

    @Before
    public void spanish() {
        NumFmt.locale = new Locale("es", "ES");
    }

    static File book(String sheet1, String sheet2) throws Exception {
        File f = File.createTempFile("libro", ".xlsx");
        f.deleteOnExit();
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(f))) {
            put(z, "[Content_Types].xml", HEAD + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                    + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                    + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                    + "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>"
                    + "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>"
                    + "<Override PartName=\"/xl/worksheets/sheet2.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>"
                    + "<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>"
                    + "</Types>");
            put(z, "_rels/.rels", HEAD + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                    + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>");
            put(z, "xl/workbook.xml", HEAD + "<workbook " + NS + "><sheets><sheet name=\"Gastos\" sheetId=\"1\" r:id=\"rId1\"/>"
                    + "<sheet name=\"Resumen año\" sheetId=\"2\" r:id=\"rId2\"/></sheets></workbook>");
            put(z, "xl/_rels/workbook.xml.rels", HEAD + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                    + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/>"
                    + "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet2.xml\"/>"
                    + "<Relationship Id=\"rId3\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/></Relationships>");
            put(z, "xl/styles.xml", HEAD + "<styleSheet " + NS + "><fonts count=\"1\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts>"
                    + "<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills>"
                    + "<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders>"
                    + "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>"
                    + "<cellXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/></cellXfs></styleSheet>");
            put(z, "xl/worksheets/sheet1.xml", HEAD + "<worksheet " + NS + "><sheetData>" + sheet1 + "</sheetData></worksheet>");
            put(z, "xl/worksheets/sheet2.xml", HEAD + "<worksheet " + NS + "><sheetData>" + sheet2 + "</sheetData></worksheet>");
        }
        return f;
    }

    private static void put(ZipOutputStream z, String n, String s) throws Exception {
        z.putNextEntry(new ZipEntry(n));
        z.write(s.getBytes("UTF-8"));
        z.closeEntry();
    }

    private static XlsxDoc again(XlsxDoc d) throws Exception {
        File f = File.createTempFile("guardado", ".xlsx");
        f.deleteOnExit();
        try (OutputStream o = new FileOutputStream(f)) {
            d.writeTo(o);
        }
        return XlsxDoc.load(f);
    }

    private static int[] at(String s) {
        return Formula.parseRef(s);
    }

    private static XlsxDoc.Change type(XlsxDoc d, String ref, String text) {
        return d.type(0, at(ref)[0], at(ref)[1], text);
    }

    private static String show(XlsxDoc d, String ref) {
        return d.display(0, at(ref)[0], at(ref)[1]);
    }

    private static String edit(XlsxDoc d, String ref) {
        return d.editText(0, at(ref)[0], at(ref)[1]);
    }

    private static String calc(String formula) throws Exception {
        XlsxDoc d = XlsxDoc.load(book("", ""));
        String[][] data = {{"A1", "10"}, {"A2", "20"}, {"A3", "30"}, {"A4", "pan"}, {"B1", "leche"}, {"B2", "pan"},
                {"B3", "Pan integral"}, {"B4", ""}, {"C1", "1,5"}, {"C2", "2,5"}, {"C3", "3,5"}};
        for (String[] x : data) type(d, x[0], x[1]);
        type(d, "F9", formula);
        return show(d, "F9");
    }

    @Test
    public void spanishFormulas() throws Exception {
        assertEquals("60", calc("=SUMA(A1:A4)"));
        assertEquals("60", calc("=suma(A1;A2;A3"));
        assertEquals("60", calc("=SUM(A1,A2,A3)"));
        assertEquals("20", calc("=PROMEDIO(A1:A4)"));
        assertEquals("3", calc("=CONTAR(A1:A4)"));
        assertEquals("4", calc("=CONTARA(A1:A4)"));
        assertEquals("mucho", calc("=SI(A1>5;\"mucho\";\"poco\")"));
        assertEquals("3,14", calc("=REDONDEAR(3,14159;2)"));
        assertEquals("2,68", calc("=REDONDEAR(2,675;2)"));
        assertEquals("40", calc("=SUMAR.SI(A1:A3;\"<>20\")"));
        assertEquals("50", calc("=SUMAR.SI(B1:B3;\"pan*\";A1:A3)"));
        assertEquals("1", calc("=CONTAR.SI(B1:B3;\"pan\")"));
        assertEquals("2,5", calc("=BUSCARV(\"pan\";B1:C3;2;FALSO)"));
        assertEquals("#N/A", calc("=BUSCARV(\"queso\";B1:C3;2;FALSO)"));
        assertEquals("no está", calc("=SI.ERROR(BUSCARV(\"queso\";B1:C3;2;FALSO);\"no está\")"));
        assertEquals("#¡DIV/0!", calc("=A1/0"));
        assertEquals("#¡VALOR!", calc("=A4+1"));
        assertEquals("#¿NOMBRE?", calc("=INVENTADA(1)"));
        assertEquals("leche 10", calc("=B1&\" \"&A1"));
        assertEquals("0,3", calc("=0,1+0,2"));
        assertEquals("4", calc("=-2^2"));
        assertEquals("0,5", calc("=50%"));
        assertEquals("28/02/2027", calc("=FECHA.MES(FECHA(2027;1;31);1)"));
        assertEquals("30", calc("=INDICE(A1:A3;COINCIDIR(3,5;C1:C3;0))"));
        assertEquals("165", calc("=SUMAPRODUCTO(A1:A3;C1:C3)-5"));
        assertEquals("60", calc("=SUMA(A:A)"));
        assertEquals("#¡REF!", calc("=F9+1"));
        assertEquals("VERDADERO", calc("=Y(A1=10;A2>A1)"));
        assertEquals("1.234,50 €", calc("=TEXTO(1234,5;\"#,##0.00 €\")"));
    }

    @Test
    public void typing() throws Exception {
        XlsxDoc d = XlsxDoc.load(book("", ""));
        type(d, "A1", "1.234,56");
        type(d, "A2", "12,50 €");
        type(d, "A3", "21%");
        type(d, "A4", "29/12/2026");
        type(d, "A5", "08001");
        type(d, "A6", "18:30");
        type(d, "A7", "31/02/2026");
        type(d, "A8", "3.5");
        type(d, "A9", "=A1*A3");
        XlsxDoc e = again(d);
        assertEquals("1234,56", show(e, "A1"));
        assertEquals("12,50 €", show(e, "A2"));
        assertEquals("21%", show(e, "A3"));
        assertEquals("29/12/2026", show(e, "A4"));
        assertEquals("29/12/2026", edit(e, "A4"));
        assertEquals("08001", show(e, "A5"));
        assertEquals("18:30", show(e, "A6"));
        assertEquals("31/02/2026", show(e, "A7"));
        assertEquals("3,5", show(e, "A8"));
        assertEquals("259,2576", show(e, "A9"));
        assertEquals("=A1*A3", edit(e, "A9"));
        assertTrue(e.sheets.get(0).get(4, 0).value instanceof String);
    }

    @Test
    public void undoAndPaste() throws Exception {
        XlsxDoc d = XlsxDoc.load(book("", ""));
        type(d, "A1", "2");
        type(d, "A2", "3");
        type(d, "B1", "=A1*$A$1");
        XlsxDoc.Change c = d.paste(0, new int[]{1, 1, 1, 1}, d.copy(0, new int[]{0, 1, 0, 1}));
        assertEquals("=A2*$A$1", edit(d, "B2"));
        assertEquals("6", show(d, "B2"));
        d.undo(c);
        assertEquals("", show(d, "B2"));
        d.redo(c);
        assertEquals("6", show(d, "B2"));
        d.pasteText(0, 4, 0, "uno\t1,5\ndos\t2,5\n");
        assertEquals("dos", show(d, "A6"));
        assertEquals("2,5", show(d, "B6"));
        assertEquals("", show(d, "A7"));
    }

    @Test
    public void sharedFormulasSurviveEditingTheFirst() throws Exception {
        XlsxDoc d = XlsxDoc.load(book("<row r=\"1\"><c r=\"A1\"><v>1</v></c><c r=\"B1\"><f t=\"shared\" ref=\"B1:B3\" si=\"0\">A1*2</f><v>2</v></c></row>"
                + "<row r=\"2\"><c r=\"A2\"><v>2</v></c><c r=\"B2\"><f t=\"shared\" si=\"0\"/><v>4</v></c></row>"
                + "<row r=\"3\"><c r=\"A3\"><v>3</v></c><c r=\"B3\"><f t=\"shared\" si=\"0\"/><v>6</v></c></row>", ""));
        assertEquals("=A3*2", edit(d, "B3"));
        type(d, "B1", "hola");
        type(d, "A3", "10");
        XlsxDoc e = again(d);
        assertEquals("hola", show(e, "B1"));
        assertEquals("=A2*2", edit(e, "B2"));
        assertEquals("20", show(e, "B3"));
    }

    @Test
    public void unknownFunctionKeepsItsResult() throws Exception {
        XlsxDoc d = XlsxDoc.load(book("<row r=\"1\"><c r=\"A1\"><f>PMT(0.01,12,1000)</f><v>-88.85</v></c>"
                + "<c r=\"B1\"><f>A1*2</f><v>-177.7</v></c><c r=\"C1\"><v>1</v></c></row>", ""));
        type(d, "C1", "5");
        XlsxDoc e = again(d);
        assertEquals("-88,85", show(e, "A1"));
        assertEquals("-177,7", show(e, "B1"));
        assertEquals("=PAGO(0,01;12;1000)", edit(e, "A1"));
    }

    @Test
    public void insertAndDeleteRows() throws Exception {
        XlsxDoc d = XlsxDoc.load(book("", "<row r=\"1\"><c r=\"A1\"><f>SUM(Gastos!A1:A3)</f><v>0</v></c><c r=\"B1\"><f>A2+1</f><v>1</v></c></row>"));
        for (int i = 1; i <= 3; i++) type(d, "A" + i, "" + i * 10);
        type(d, "A4", "=SUMA(A1:A3)");
        type(d, "B4", "=A2");
        XlsxDoc.Change c = d.restructure(0, true, 1, 1);
        assertEquals("", show(d, "A2"));
        assertEquals("=SUMA(A1:A4)", edit(d, "A5"));
        assertEquals("=A3", edit(d, "B5"));
        type(d, "A2", "5");
        assertEquals("65", show(d, "A5"));
        assertEquals("65", d.display(1, 0, 0));
        assertEquals("=A2+1", d.editText(1, 0, 1));
        XlsxDoc e = again(d);
        assertEquals("65", show(e, "A5"));
        assertEquals("65", e.display(1, 0, 0));
        d.restructure(0, true, 2, -1);
        assertEquals("=SUMA(A1:A3)", edit(d, "A4"));
        assertEquals("#¡REF!", show(d, "B4"));
        d.undo(c);
        assertEquals("=SUMA(A1:A3)", edit(d, "A4"));
        assertEquals("20", show(d, "B4"));
        d.restructure(0, false, 0, 1);
        assertEquals("=SUMA(B1:B3)", edit(d, "B4"));
    }

    @Test
    public void formatsAndLongChains() throws Exception {
        XlsxDoc d = XlsxDoc.load(book("", ""));
        StringBuilder sb = new StringBuilder("1");
        for (int i = 1; i < 20000; i++) sb.append("\n=A").append(i).append("+1");
        d.pasteText(0, 0, 0, sb.toString());
        assertEquals("20000", show(d, "A20000"));
        d.format(0, new int[]{0, 0, 0, 0}, XlsxDoc.F_BOLD, true);
        d.format(0, new int[]{0, 0, 0, 0}, XlsxDoc.F_ITALIC, true);
        d.format(0, new int[]{0, 0, 0, 0}, XlsxDoc.F_FILL, 0xFFFFF2CC);
        d.format(0, new int[]{0, 0, 0, 0}, XlsxDoc.F_FORMAT, "#,##0.00 \"€\"");
        XlsxDoc e = again(d);
        XlsxDoc.Style s = e.style(e.sheets.get(0).get(0, 0).style);
        assertTrue(s.bold && s.italic);
        assertEquals(0xFFFFF2CC, s.fill);
        assertEquals("1,00 €", show(e, "A1"));
    }

    @Test
    public void numberFormats() {
        assertEquals("-1.234,5", NumFmt.format(-1234.5, "#,##0.0"));
        assertEquals("(5)", NumFmt.format(-5, "0;(0)"));
        assertEquals("0", NumFmt.format(-0.2, "0"));
        assertEquals("12,3%", NumFmt.format(0.1234, "0.0%"));
        assertEquals("25:30", NumFmt.format(25.5 / 24, "[h]:mm"));
        assertEquals("1.234,00 €", NumFmt.format(1234, "#,##0.00\\ [$€-C0A]"));
        assertEquals("05-03-26", NumFmt.format(Formula.serial(2026, 3, 5), "dd-mm-yy"));
        assertEquals("1,5E+20", NumFmt.format(1.5e20, "General"));
        assertEquals("0012", NumFmt.format(12, "0000"));
    }

    @Test
    public void healFillsFlatBackground() {
        int w = 40, h = 30;
        int[] px = new int[w * h];
        boolean[] hole = new boolean[w * h];
        java.util.Arrays.fill(px, 0xFF336699);
        for (int y = 10; y < 20; y++) {
            for (int x = 10; x < 30; x++) {
                px[y * w + x] = 0xFF000000;
                hole[y * w + x] = true;
            }
        }
        Heal.fill(px, hole, w, h);
        int[] want = new int[w * h];
        java.util.Arrays.fill(want, 0xFF336699);
        assertArrayEquals(want, px);
    }

    @Test
    public void spans() {
        assertArrayEquals(new int[]{0, 5}, Formula.shiftSpan(0, 4, 2, 1));
        assertArrayEquals(new int[]{0, 3}, Formula.shiftSpan(1, 4, 0, -1));
        assertNull(Formula.shiftSpan(2, 2, 2, -1));
    }
}
