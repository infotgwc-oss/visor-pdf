package es.carlos.visorpdf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;

import org.junit.After;
import org.junit.Before;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runners.MethodSorters;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;

/** Usa la app como la usaría una persona: gestos con dos dedos, toques y textos. */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class AppTest {
    private static final String PKG = "es.carlos.documentos";
    private Instrumentation in;
    private UiAutomation ui;
    private UiDevice dev;
    private Context app;
    private MainActivity act;

    @Before
    public void setUp() {
        in = InstrumentationRegistry.getInstrumentation();
        ui = in.getUiAutomation();
        dev = UiDevice.getInstance(in);
        app = in.getTargetContext();
        NumFmt.locale = new java.util.Locale("es", "ES");
        sh("mkdir -p /sdcard/Download/shots");
    }

    @After
    public void tearDown() {
        if (act != null) in.runOnMainSync(() -> act.finish());
        dev.pressHome();
    }

    // ---------------------------------------------------------------- herramientas

    private String sh(String cmd) {
        try (InputStream is = new ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd))) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = is.read(b)) > 0; ) o.write(b, 0, n);
            return o.toString("UTF-8");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void shot(String name) {
        SystemClock.sleep(700);
        sh("screencap -p /sdcard/Download/shots/" + name + ".png");
    }

    private File asset(String name) throws Exception {
        File f = new File(app.getFilesDir(), name);
        try (InputStream is = in.getContext().getAssets().open(name); OutputStream os = new FileOutputStream(f)) {
            byte[] b = new byte[8192];
            for (int n; (n = is.read(b)) > 0; ) os.write(b, 0, n);
        }
        return f;
    }

    private void open(File f) {
        Intent i = new Intent(f == null ? Intent.ACTION_MAIN : Intent.ACTION_VIEW);
        i.setClass(app, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        if (f != null) i.setData(Uri.fromFile(f));
        act = (MainActivity) in.startActivitySync(i);
        try {
            for (int k = 0; f != null && k < 60 && num(act, "mode") == 0; k++) SystemClock.sleep(250);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        SystemClock.sleep(1500);
    }

    private static Object get(Object o, String field) throws Exception {
        Field f = o.getClass().getDeclaredField(field);
        f.setAccessible(true);
        return f.get(o);
    }

    private static float num(Object o, String field) throws Exception {
        return ((Number) get(o, field)).floatValue();
    }

    private <T> T onUi(final Callable<T> c) {
        final Object[] r = new Object[1];
        in.runOnMainSync(() -> {
            try {
                r[0] = c.call();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        @SuppressWarnings("unchecked") T t = (T) r[0];
        return t;
    }

    private void tapText(String regex) {
        UiObject2 o = dev.wait(Until.findObject(By.text(Pattern.compile(regex, Pattern.DOTALL))), 4000);
        for (int i = 0; o == null && i < 8; i++) { // la barra de abajo se desliza
            int y = barY();
            int r = dev.getDisplayWidth() * 4 / 5, l = dev.getDisplayWidth() / 4;
            dev.swipe(i < 3 ? r : l, y, i < 3 ? l : r, y, 15);
            SystemClock.sleep(500);
            o = dev.findObject(By.text(Pattern.compile(regex, Pattern.DOTALL)));
        }
        if (o == null) shot("fallo_" + SystemClock.uptimeMillis());
        assertNotNull("No aparece: " + regex, o);
        o.click();
        SystemClock.sleep(700);
    }

    private void tapDesc(String d) {
        UiObject2 o = dev.wait(Until.findObject(By.desc(d)), 4000);
        if (o == null) shot("fallo_" + SystemClock.uptimeMillis());
        assertNotNull("No aparece: " + d, o);
        o.click();
        SystemClock.sleep(700);
    }

    private int barY() {
        try {
            View b = (View) get(act, "bottomScroll");
            return at(b)[1] + b.getHeight() / 2;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void event(long t0, int action, float[]... p) {
        MotionEvent.PointerProperties[] pp = new MotionEvent.PointerProperties[p.length];
        MotionEvent.PointerCoords[] pc = new MotionEvent.PointerCoords[p.length];
        for (int i = 0; i < p.length; i++) {
            pp[i] = new MotionEvent.PointerProperties();
            pp[i].id = i;
            pp[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            pc[i] = new MotionEvent.PointerCoords();
            pc[i].x = p[i][0];
            pc[i].y = p[i][1];
            pc[i].pressure = 1;
            pc[i].size = 1;
        }
        MotionEvent e = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), action, p.length, pp, pc, 0, 0, 1, 1,
                0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        ui.injectInputEvent(e, true);
        e.recycle();
    }

    /** Dos dedos separados d0 en torno a (x, y) que acaban a d1; deja medir antes de levantarlos. */
    private void pinch(float x, float y, float d0, float d1, Runnable beforeUp) {
        long t = SystemClock.uptimeMillis();
        float[] a = {x - d0 / 2, y - d0 / 4}, b = {x + d0 / 2, y + d0 / 4};
        event(t, MotionEvent.ACTION_DOWN, a);
        event(t, MotionEvent.ACTION_POINTER_DOWN | 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT, a, b);
        for (int i = 1; i <= 25; i++) {
            float d = d0 + (d1 - d0) * i / 25f;
            a = new float[]{x - d / 2, y - d / 4};
            b = new float[]{x + d / 2, y + d / 4};
            event(t, MotionEvent.ACTION_MOVE, a, b);
            SystemClock.sleep(8);
        }
        if (beforeUp != null) beforeUp.run();
        event(t, MotionEvent.ACTION_POINTER_UP | 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT, a, b);
        event(t, MotionEvent.ACTION_UP, a);
        SystemClock.sleep(900);
    }

    private void drag(float x0, float y0, float x1, float y1) {
        long t = SystemClock.uptimeMillis();
        event(t, MotionEvent.ACTION_DOWN, new float[]{x0, y0});
        for (int i = 1; i <= 20; i++) {
            event(t, MotionEvent.ACTION_MOVE, new float[]{x0 + (x1 - x0) * i / 20f, y0 + (y1 - y0) * i / 20f});
            SystemClock.sleep(8);
        }
        SystemClock.sleep(120);
        event(t, MotionEvent.ACTION_UP, new float[]{x1, y1});
        SystemClock.sleep(500);
    }

    private void tap(float x, float y) {
        long t = SystemClock.uptimeMillis();
        event(t, MotionEvent.ACTION_DOWN, new float[]{x, y});
        event(t, MotionEvent.ACTION_UP, new float[]{x, y});
        SystemClock.sleep(900);
    }

    private int[] at(View v) {
        int[] p = new int[2];
        onUi(() -> {
            v.getLocationOnScreen(p);
            return null;
        });
        return p;
    }

    private void checkFullscreen(float x, float y, String shot) throws Exception {
        View top = (View) get(act, "topBar"), bottom = (View) get(act, "bottomScroll");
        View frame = (View) get(act, "frame");
        int before = frame.getHeight();
        tap(x, y);
        assertEquals("barra de arriba oculta", View.GONE, top.getVisibility());
        assertEquals("barra de abajo oculta", View.GONE, bottom.getVisibility());
        assertTrue("ocupa toda la pantalla: " + frame.getHeight() + " de " + dev.getDisplayHeight(),
                frame.getHeight() >= dev.getDisplayHeight() * 0.97f && frame.getHeight() > before);
        shot(shot);
        tap(x, y);
        assertEquals("vuelve la barra", View.VISIBLE, top.getVisibility());
        assertEquals(View.VISIBLE, bottom.getVisibility());
    }

    // ---------------------------------------------------------------- PDF

    private File pdf() throws Exception {
        PdfDocument d = new PdfDocument();
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (int n = 1; n <= 12; n++) {
            PdfDocument.Page g = d.startPage(new PdfDocument.PageInfo.Builder(595, 842, n).create());
            Canvas c = g.getCanvas();
            p.setTextSize(26);
            c.drawText("Documento de prueba, página " + n, 50, 80, p);
            p.setTextSize(12);
            for (int i = 0; i < 40; i++) c.drawText("Línea " + (i + 1) + ": texto pequeño para leer de cerca.", 50, 120 + i * 17, p);
            d.finishPage(g);
        }
        File f = new File(app.getFilesDir(), "prueba.pdf");
        try (OutputStream os = new FileOutputStream(f)) {
            d.writeTo(os);
        }
        d.close();
        return f;
    }

    @Test
    public void a_pdf() throws Exception {
        open(pdf());
        final PdfPane pane = (PdfPane) get(act, "pdfPane");
        assertEquals(12, pane.pageCount());
        shot("pdf_1_inicio");
        int[] o = at(pane);
        final float x = o[0] + pane.getWidth() * 0.62f, y = o[1] + pane.getHeight() * 0.4f;
        final float lx = x - o[0], ly = y - o[1];
        final float s0 = pane.getScale();
        final float px = (lx - num(pane, "offX")) / s0, py = (ly - num(pane, "offY")) / s0;
        final float[] err = new float[3];
        pinch(x, y, 200, 600, () -> onUi(() -> {
            float s = pane.getScale();
            err[0] = num(pane, "offX") + px * s - lx;
            err[1] = num(pane, "offY") + py * s - ly;
            err[2] = s / s0;
            return null;
        }));
        android.util.Log.i("VISOR", "zoom x" + err[2] + " (dedos x3), desvío " + err[0] + "," + err[1] + " px");
        assertEquals("el zoom sigue a los dedos", 3f, err[2], 0.1f);
        assertTrue("el punto entre los dedos no se mueve: " + err[0] + "," + err[1],
                Math.abs(err[0]) < 8 && Math.abs(err[1]) < 8) // unos 3 dp: con el simulador lento, Android interpola toques
               ;
        shot("pdf_2_cerca");
        pinch(x, y, 700, 120, null);
        pinch(x, y, 700, 120, null);
        assertTrue("se puede alejar por debajo del ancho: " + pane.getScale(), pane.getScale() < 0.5f);
        shot("pdf_3_lejos");
        in.runOnMainSync(pane::fitWidth);
        SystemClock.sleep(900);
        assertEquals(1f, pane.getScale(), 0.02f);
        checkFullscreen(o[0] + pane.getWidth() / 2f, o[1] + pane.getHeight() / 2f, "pdf_4_completa");
        // también con el botón, y se sale con atrás
        dev.findObject(By.desc("Pantalla completa")).click();
        SystemClock.sleep(900);
        assertEquals(View.GONE, ((View) get(act, "topBar")).getVisibility());
        dev.pressBack();
        SystemClock.sleep(700);
        assertEquals(View.VISIBLE, ((View) get(act, "topBar")).getVisibility());
        assertFalse(act.isFinishing());
        // dibujar y deshacer
        tapText("✏ Dibujar");
        drag(o[0] + 200, o[1] + 500, o[0] + 600, o[1] + 800);
        assertTrue(pane.hasAnnots());
        shot("pdf_5_dibujo");
        tapDesc("Deshacer");
        assertFalse(pane.hasAnnots());
    }

    private String clip() {
        return onUi(() -> {
            android.content.ClipData d = ((android.content.ClipboardManager)
                    act.getSystemService(Context.CLIPBOARD_SERVICE)).getPrimaryClip();
            return d == null ? "" : d.getItemAt(0).getText().toString();
        });
    }

    /** Pulsación larga; si dx, dy no son 0, sigue arrastrando sin levantar el dedo. */
    private void hold(float x, float y, float dx, float dy, String shot) {
        long t = SystemClock.uptimeMillis();
        event(t, MotionEvent.ACTION_DOWN, new float[]{x, y});
        SystemClock.sleep(900);
        for (int i = 1; i <= 20; i++) {
            event(t, MotionEvent.ACTION_MOVE, new float[]{x + dx * i / 20f, y + dy * i / 20f});
            SystemClock.sleep(8);
        }
        if (shot != null) shot(shot);
        event(t, MotionEvent.ACTION_UP, new float[]{x + dx, y + dy});
        SystemClock.sleep(900);
    }

    @Test
    public void a2_pdfCopiar() throws Exception {
        open(pdf());
        final PdfPane pane = (PdfPane) get(act, "pdfPane");
        SystemClock.sleep(3000);
        int[] o = at(pane);
        float k = pane.getWidth() / 595f, oy = o[1] + num(pane, "offY");
        // el título empieza en (50, 80) con letra de 26
        hold(o[0] + 90 * k, oy + 72 * k, 0, 0, null);
        assertTrue(pane.hasText());
        shot("copiar_1_palabra");
        tapText("Copiar");
        assertEquals("Documento", clip());
        assertFalse(pane.hasText());
        // sin levantar el dedo, de la línea 1 (y=120) a la 3 (y=154)
        hold(o[0] + 60 * k, oy + 117 * k, 150 * k, 34 * k, "copiar_2_arrastrando");
        shot("copiar_3_varias");
        tapText("Copiar");
        String c = clip();
        assertTrue(c, c.startsWith("Línea 1: texto pequeño para leer de cerca.\nLínea 2:") && c.contains("Línea 3: texto"));
        // tirando del final de la elección
        hold(o[0] + 90 * k, oy + 72 * k, 0, 0, null);
        long b = ((Number) get(pane, "selB")).longValue();
        PdfText.Page t = ((android.util.LruCache<Integer, PdfText.Page>) get(pane, "texts")).get(0);
        float hx = o[0] + t.box[(int) b * 4 + 2] * pane.getWidth();
        float hy = oy + t.box[(int) b * 4 + 3] * 842 * k + 10 * app.getResources().getDisplayMetrics().density;
        drag(hx, hy, hx + 60 * k, hy);
        tapText("Copiar");
        assertTrue(clip(), clip().startsWith("Documento de pr"));
        // página y documento enteros desde el botón
        if (android.os.Build.VERSION.SDK_INT >= 33) SystemClock.sleep(9000); // el aviso del sistema tapa el botón
        tapText(".*Copiar");
        shot("copiar_4_menu");
        tapText("Copiar la página 1");
        SystemClock.sleep(800);
        assertTrue(clip().contains("página 1") && clip().contains("Línea 40") && !clip().contains("página 2"));
        if (android.os.Build.VERSION.SDK_INT >= 33) SystemClock.sleep(9000);
        tapText(".*Copiar");
        tapText("Copiar todo el documento");
        SystemClock.sleep(3000);
        assertTrue(clip().contains("página 1\n") && clip().contains("página 12"));
        // ampliado también acierta, y atrás quita la elección sin cerrar nada
        pinch(o[0] + pane.getWidth() / 2f, o[1] + 300, 200, 400, null);
        SystemClock.sleep(500);
        float s = pane.getScale();
        float x = o[0] + num(pane, "offX") + 230 * k * s, y = o[1] + num(pane, "offY") + 72 * k * s;
        if (y > o[1] + 20 && x > o[0] && x < o[0] + pane.getWidth()) {
            hold(x, y, 0, 0, null);
            assertTrue(pane.hasText());
            shot("copiar_5_ampliado");
            tapText("Copiar");
            assertEquals("prueba", clip().replace(",", ""));
        }
        tap(o[0] + 300, o[1] + 700);
        assertEquals("sigue entrando en pantalla completa", View.GONE, ((View) get(act, "topBar")).getVisibility());
    }

    /** Páginas giradas: cada letra tiene que quedar donde se ve. */
    @Test
    public void a3_textoGirado() throws Exception {
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(app);
        File f = new File(app.getFilesDir(), "girado.pdf");
        com.tom_roush.pdfbox.pdmodel.PDDocument d = new com.tom_roush.pdfbox.pdmodel.PDDocument();
        for (int k = 0; k < 8; k++) {
            int rot = k / 2 * 90, own = k % 2;
            com.tom_roush.pdfbox.pdmodel.PDPage p = new com.tom_roush.pdfbox.pdmodel.PDPage(
                    new com.tom_roush.pdfbox.pdmodel.common.PDRectangle(20, 30, 600, 800));
            p.setRotation(rot);
            d.addPage(p);
            com.tom_roush.pdfbox.pdmodel.PDPageContentStream cs =
                    new com.tom_roush.pdfbox.pdmodel.PDPageContentStream(d, p);
            { // tal cual, y derecho para quien lee la página girada
                cs.beginText();
                cs.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA, 20);
                cs.setTextMatrix(com.tom_roush.pdfbox.util.Matrix.getRotateInstance(
                        Math.toRadians(own * rot), 320, own == 0 ? 230 : 530));
                cs.showText(own == 0 ? "Hola" : "Factura");
                cs.endText();
            }
            cs.close();
        }
        d.save(f);
        d.close();
        PdfPane.Opened op = PdfPane.openFile(f);
        PdfText tx = new PdfText(app, f);
        for (int i = 0; i < 8; i++) {
            PdfText.Page t = tx.read(i);
            String all = t.text.toString();
            assertEquals(i % 2 == 0 ? "Hola" : "Factura", all.trim());
            android.graphics.pdf.PdfRenderer.Page g = op.renderer.openPage(i);
            Bitmap b = Bitmap.createBitmap(g.getWidth(), g.getHeight(), Bitmap.Config.ARGB_8888);
            b.eraseColor(-1);
            g.render(b, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            g.close();
            int in = 0, total = 0;
            for (int y = 0; y < b.getHeight(); y++) {
                for (int x = 0; x < b.getWidth(); x++) {
                    if ((b.getPixel(x, y) & 255) > 100) continue;
                    total++;
                    float u = (x + .5f) / b.getWidth(), v = (y + .5f) / b.getHeight();
                    int n = t.nearest(u, v, (float) b.getHeight() / b.getWidth(), 0.002f);
                    if (n >= 0) in++;
                }
            }
            assertTrue("giro " + i / 2 * 90 + "/" + i % 2 + ": " + in + " de " + total, total > 100 && in > total * 0.97);
        }
        tx.close();
        op.renderer.close();
    }

    @Test
    public void a4_escaneado() throws Exception {
        PdfDocument d = new PdfDocument();
        PdfDocument.Page g = d.startPage(new PdfDocument.PageInfo.Builder(595, 842, 1).create());
        g.getCanvas().drawColor(0xFFCCDDEE);
        d.finishPage(g);
        File f = new File(app.getFilesDir(), "foto.pdf");
        try (OutputStream os = new FileOutputStream(f)) {
            d.writeTo(os);
        }
        d.close();
        open(f);
        PdfPane pane = (PdfPane) get(act, "pdfPane");
        int[] o = at(pane);
        hold(o[0] + 400, o[1] + 500, 0, 0, null);
        assertFalse(pane.hasText());
        shot("copiar_6_escaneado");
    }

    // ---------------------------------------------------------------- Word

    @Test
    public void b_word() throws Exception {
        open(asset("contrato.docx"));
        DocxView v = (DocxView) get(act, "docxView");
        int[] o = at(v);
        float x = o[0] + v.getWidth() / 2f, y = o[1] + v.getHeight() / 2f;
        shot("word_1");
        pinch(x, y, 250, 500, null);
        assertEquals(2f, num(v, "textScale"), 0.15f);
        shot("word_2_cerca");
        pinch(x, y, 600, 250, null);
        assertTrue(num(v, "textScale") < 1f);
        checkFullscreen(x, y, "word_3_completa");
    }

    // ---------------------------------------------------------------- Excel

    @Test
    public void c_excel() throws Exception {
        open(asset("gastos.xlsx"));
        final ExcelPane pane = (ExcelPane) get(act, "excelPane");
        final SheetView g = (SheetView) get(pane, "grid");
        final XlsxDoc d = pane.getDoc();
        shot("excel_1");
        int[] o = at(g);
        float x = o[0] + g.getWidth() / 2f, y = o[1] + g.getHeight() / 2f;
        pinch(x, y, 250, 500, null);
        assertEquals(2f, num(g, "zoom"), 0.15f);
        pinch(x, y, 700, 200, null);
        assertTrue("también se aleja", num(g, "zoom") < 1f);
        shot("excel_2_lejos");
        // hoja en blanco lejos de los datos: dos números y su suma
        final int row = d.lastRow(0) + 3;
        String[] txt = {"12,5", "7,5"};
        for (int i = 0; i < 2; i++) {
            final int r = row + i;
            in.runOnMainSync(() -> g.select(r, 1));
            final String s = txt[i];
            in.runOnMainSync(() -> d.type(0, r, 1, s));
        }
        in.runOnMainSync(() -> g.select(row + 2, 1));
        SystemClock.sleep(500);
        tapText("Σ Suma");
        SystemClock.sleep(600);
        shot("excel_3_suma");
        assertEquals(20.0, ((Number) d.value(0, row + 2, 1)).doubleValue(), 1e-9);
        assertTrue(pane.hasChanges());
        File out = new File(app.getFilesDir(), "guardado.xlsx");
        Method w = MainActivity.class.getDeclaredMethod("writeXlsx", Uri.class);
        w.setAccessible(true);
        onUi(() -> w.invoke(act, Uri.fromFile(out)));
        SystemClock.sleep(3000);
        assertFalse("guardado", pane.hasChanges());
        assertEquals(20.0, ((Number) XlsxDoc.load(out).value(0, row + 2, 1)).doubleValue(), 1e-9);
        shot("excel_4_guardado");
        dev.findObject(By.desc("Pantalla completa")).click();
        SystemClock.sleep(900);
        shot("excel_5_completa");
        assertEquals(View.GONE, ((View) get(act, "topBar")).getVisibility());
        dev.pressBack();
        SystemClock.sleep(600);
        assertEquals(View.VISIBLE, ((View) get(act, "topBar")).getVisibility());
    }

    @Test
    public void d_excelTeclado() throws Exception {
        open(asset("gastos.xlsx"));
        final ExcelPane pane = (ExcelPane) get(act, "excelPane");
        final SheetView g = (SheetView) get(pane, "grid");
        int[] o = at(g);
        long t = SystemClock.uptimeMillis();
        for (int k = 0; k < 2; k++) { // doble toque: escribir en la celda
            event(t, MotionEvent.ACTION_DOWN, new float[]{o[0] + g.getWidth() * 0.4f, o[1] + g.getHeight() * 0.3f});
            event(t, MotionEvent.ACTION_UP, new float[]{o[0] + g.getWidth() * 0.4f, o[1] + g.getHeight() * 0.3f});
            SystemClock.sleep(80);
        }
        SystemClock.sleep(1500);
        assertTrue("está escribiendo", pane.isTyping());
        in.sendStringSync("99");
        shot("excel_6_teclado");
        tapText("✔|✓");
        assertTrue(pane.hasChanges());
        dev.pressBack();
        SystemClock.sleep(600);
        if (dev.findObject(By.textContains("sin guardar")) == null) dev.pressBack();
        assertNotNull("pregunta antes de salir", dev.wait(Until.findObject(By.textContains("sin guardar")), 3000));
        shot("excel_7_pregunta");
        tapText("(?i)No guardar");
    }

    // ---------------------------------------------------------------- imágenes

    private int count(String like) {
        try (Cursor c = app.getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Images.Media._ID}, MediaStore.Images.Media.DISPLAY_NAME + " LIKE ?",
                new String[]{like}, null)) {
            return c == null ? -1 : c.getCount();
        }
    }

    @Test
    public void e_imagenes() throws Exception {
        open(null);
        shot("inicio");
        tapText("Mis imágenes");
        SystemClock.sleep(1200);
        shot("img_0_permiso");
        UiObject2 allow = dev.wait(Until.findObject(By.res(Pattern.compile(
                ".*:id/permission_allow(_all)?_button"))), 3000);
        assertNotNull("pide el permiso", allow);
        allow.click();
        assertNotNull(dev.wait(Until.findObject(By.textStartsWith("Cámara")), 6000));
        shot("img_1_carpetas");
        assertNotNull(dev.findObject(By.textStartsWith("WhatsApp")));
        assertNotNull(dev.findObject(By.textStartsWith("Capturas de pantalla")));
        dev.findObject(By.textStartsWith("Cámara")).click();
        SystemClock.sleep(2000);
        shot("img_2_camara");
        android.widget.GridView grid = (android.widget.GridView) get(get(act, "gallery"), "grid");
        assertEquals(2, grid.getCount());
        int[] c = at(grid.getChildAt(0));
        tap(c[0] + 60, c[1] + 60);
        SystemClock.sleep(2500);
        final PdfPane pane = (PdfPane) get(act, "pdfPane");
        assertTrue(pane.isImage());
        final Bitmap first = pane.getImage();
        int[] o = at(pane);
        float cx = o[0] + pane.getWidth() / 2f, cy = o[1] + pane.getHeight() / 2f;
        shot("img_3_abierta");
        checkFullscreen(cx, cy, "img_4_completa");
        pinch(cx, cy, 200, 400, null);
        assertEquals(2f, pane.getScale(), 0.15f);
        pinch(cx, cy, 600, 150, null);
        in.runOnMainSync(pane::fitWidth);
        SystemClock.sleep(700);

        // borrar el sol: queda el cielo de alrededor
        float side = pane.getWidth(), topY = cy - side * 0.375f;
        final int sx = first.getWidth() * 7 / 10, sy = first.getHeight() / 10 + first.getWidth() / 10;
        int sun = first.getPixel(sx, sy);
        tapText("🧽 Borrar");
        for (int i = 0; i < 5; i++) tapDesc("Más grueso");
        for (int k = -4; k <= 4; k++) {
            float yy = topY + side * 0.75f * sy / first.getHeight() + k * side * 0.026f;
            drag(o[0] + side * 0.585f, yy, o[0] + side * 0.815f, yy);
        }
        SystemClock.sleep(1500);
        shot("img_4b_sin_sol");
        assertTrue("el sol ya no está", first.getPixel(sx, sy) != sun);
        for (int i = 0; i < 9; i++) if (dev.findObject(By.desc("Deshacer")) != null) tapDesc("Deshacer");
        assertEquals("deshacer lo devuelve", sun, first.getPixel(sx, sy));

        tapText("✏ Dibujar");
        shot("img_5_barra");
        drag(cx - 200, cy - 100, cx + 200, cy + 60);
        assertTrue(pane.hasAnnots());
        tapDesc("Deshacer");
        assertFalse(pane.hasAnnots());
        tapDesc("Rehacer");
        assertTrue(pane.hasAnnots());
        shot("img_6_dibujo");

        tapText("Aa Texto");
        SystemClock.sleep(800);
        in.sendStringSync("Hola");
        shot("img_7_escribir");
        tapText("(?i)Añadir|Aceptar|OK|Poner|Listo|Guardar");
        shot("img_8_texto");

        tapText("✂ Recortar");
        shot("img_9_recorte");
        drag(cx - pane.getWidth() * 0.41f, cy, cx - pane.getWidth() / 4f, cy);
        tapText("✂ Recortar así");
        SystemClock.sleep(1500);
        assertTrue("más estrecha: " + pane.getImage().getWidth() + " de " + first.getWidth(),
                pane.getImage().getWidth() < first.getWidth());
        shot("img_10_recortada");

        int w0 = pane.getImage().getWidth();
        tapText("⟳ Girar");
        SystemClock.sleep(1500);
        assertEquals(w0, pane.getImage().getHeight());

        Bitmap b0 = pane.getImage();
        int gen = b0.getGenerationId();
        tapText("🧽 Borrar");
        drag(cx - 80, cy - 60, cx + 80, cy - 60);
        SystemClock.sleep(1500);
        shot("img_11_borrado");
        assertTrue("ha cambiado la foto", pane.getImage().getGenerationId() != gen);

        tapText("☀ Corregir");
        android.widget.LinearLayout ap = (android.widget.LinearLayout) get(act, "adjustPanel");
        android.widget.SeekBar sb = (android.widget.SeekBar) ((android.view.ViewGroup) ap.getChildAt(0)).getChildAt(1);
        in.runOnMainSync(() -> sb.setProgress(150));
        shot("img_12_corregir");
        tapText("✔ Aplicar");
        SystemClock.sleep(1500);

        if (android.os.Build.VERSION.SDK_INT >= 29) {
            dev.findObject(By.desc("Guardar")).click();
            SystemClock.sleep(4000);
            assertEquals("copia guardada", 1, count("%-editada%"));
            assertFalse(pane.hasChanges());
        }
        dev.findObject(By.desc("Enviar")).click();
        SystemClock.sleep(3500);
        shot("img_13_enviar");
        assertFalse("se abre el menú de enviar", PKG.equals(dev.getCurrentPackageName()));
        dev.pressBack();
        SystemClock.sleep(1000);
    }

    @Test
    public void f_eliminarFoto() throws Exception {
        if (android.os.Build.VERSION.SDK_INT < 30) return;
        open(null);
        tapText("Mis imágenes");
        SystemClock.sleep(1500);
        UiObject2 w = dev.wait(Until.findObject(By.textStartsWith("WhatsApp")), 5000);
        assertNotNull(w);
        w.click();
        SystemClock.sleep(1500);
        android.widget.GridView grid = (android.widget.GridView) get(get(act, "gallery"), "grid");
        int[] c = at(grid.getChildAt(0));
        tap(c[0] + 60, c[1] + 60);
        SystemClock.sleep(2000);
        assertEquals(1, count("wasap1%"));
        tapText("🗑 Eliminar foto");
        SystemClock.sleep(1500);
        shot("img_14_eliminar");
        UiObject2 ok = dev.findObject(By.text(Pattern.compile("(?i)allow|permitir|move to trash")));
        assertNotNull(ok);
        ok.click();
        SystemClock.sleep(2500);
        assertEquals("está en la papelera", 0, count("wasap1%"));
        assertFalse(act.isFinishing());
    }
}
