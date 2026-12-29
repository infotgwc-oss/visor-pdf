package es.carlos.visorpdf;

import android.Manifest;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Las imágenes del teléfono, separadas por carpetas: Cámara, WhatsApp, Capturas y las demás. */
final class GalleryView extends FrameLayout {

    interface Host {
        void openImage(Uri uri, String name);

        void askImagePermission();

        void galleryTitle(String t);
    }

    static final String CAMERA = "Cámara", WHATSAPP = "WhatsApp", SHOTS = "Capturas de pantalla";

    static final class Pic {
        Uri uri;
        String name;
    }

    static final class Folder {
        String name;
        final List<Pic> pics = new ArrayList<>();
    }

    private final Activity act;
    private final Host host;
    private final float density;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService ex = Executors.newFixedThreadPool(3);
    private final LruCache<Uri, Bitmap> thumbs = new LruCache<Uri, Bitmap>(40 * 1024) {
        @Override
        protected int sizeOf(Uri k, Bitmap b) {
            return b.getByteCount() / 1024;
        }
    };

    private final GridView grid;
    private final LinearLayout notice;
    private final TextView noticeText;
    private final Button noticeBtn;
    private List<Folder> folders = new ArrayList<>();
    private Folder open;
    private int folderPos;

    GalleryView(Activity a, Host h) {
        super(a);
        act = a;
        host = h;
        density = getResources().getDisplayMetrics().density;
        setBackgroundColor(Color.rgb(40, 40, 44));

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        notice = new LinearLayout(a);
        notice.setOrientation(LinearLayout.VERTICAL);
        notice.setGravity(Gravity.CENTER);
        notice.setPadding(dp(20), dp(16), dp(20), dp(16));
        noticeText = new TextView(a);
        noticeText.setTextColor(Color.rgb(220, 220, 225));
        noticeText.setTextSize(15);
        noticeText.setGravity(Gravity.CENTER);
        noticeBtn = new Button(a);
        noticeBtn.setAllCaps(false);
        noticeBtn.setTextColor(Color.WHITE);
        noticeBtn.setBackgroundColor(Color.rgb(41, 121, 255));
        noticeBtn.setPadding(dp(20), 0, dp(20), 0);
        noticeBtn.setOnClickListener(v -> host.askImagePermission());
        notice.addView(noticeText);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        bl.topMargin = dp(12);
        notice.addView(noticeBtn, bl);
        col.addView(notice, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        grid = new GridView(a);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setSelector(android.R.color.transparent);
        grid.setOnItemClickListener((p, v, pos, id) -> {
            if (open == null) {
                folderPos = grid.getFirstVisiblePosition();
                openFolder(folders.get(pos));
            } else {
                Pic pic = open.pics.get(pos);
                host.openImage(pic.uri, pic.name);
            }
        });
        col.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        addView(col);
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    // ------------------------------------------------------------------ permisos

    static String[] permissions() {
        if (Build.VERSION.SDK_INT >= 34) {
            return new String[]{Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED};
        }
        if (Build.VERSION.SDK_INT >= 33) return new String[]{Manifest.permission.READ_MEDIA_IMAGES};
        if (Build.VERSION.SDK_INT >= 29) return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE};
    }

    private boolean has(String p) {
        return act.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    boolean hasFullAccess() {
        return has(permissions()[0]);
    }

    private boolean hasSomeAccess() {
        return hasFullAccess() || (Build.VERSION.SDK_INT >= 34
                && has(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED));
    }

    // ------------------------------------------------------------------ carpetas

    /** Vuelve a leer las imágenes del teléfono, sin salir de la carpeta que se está viendo. */
    void reload() {
        if (!hasSomeAccess()) {
            folders = new ArrayList<>();
            open = null;
            show();
            return;
        }
        final String keep = open == null ? null : open.name;
        ex.execute(() -> {
            final List<Folder> l = query(act.getContentResolver());
            main.post(() -> {
                folders = l;
                open = null;
                for (Folder f : l) if (f.name.equals(keep)) open = f;
                show();
            });
        });
    }

    static List<Folder> query(ContentResolver cr) {
        Map<String, Folder> map = new LinkedHashMap<>();
        for (String s : new String[]{CAMERA, WHATSAPP, SHOTS}) map.put(s, folder(s));
        boolean q = Build.VERSION.SDK_INT >= 29;
        String pathCol = q ? MediaStore.Images.Media.RELATIVE_PATH : MediaStore.Images.Media.DATA;
        String[] cols = {MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME, pathCol};
        try (Cursor c = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cols, null, null,
                MediaStore.Images.Media.DATE_MODIFIED + " DESC")) {
            while (c != null && c.moveToNext()) {
                Pic p = new Pic();
                p.uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0));
                p.name = c.getString(1) == null ? "imagen" : c.getString(1);
                String n = classify(c.getString(2), c.getString(3));
                Folder f = map.get(n);
                if (f == null) map.put(n, f = folder(n));
                f.pics.add(p);
            }
        } catch (Exception ignored) {
        }
        List<Folder> out = new ArrayList<>(map.values());
        List<Folder> rest = new ArrayList<>(out.subList(3, out.size()));
        Collections.sort(rest, (a, b) -> b.pics.size() - a.pics.size());
        out = new ArrayList<>(out.subList(0, 3));
        out.addAll(rest);
        return out;
    }

    private static Folder folder(String n) {
        Folder f = new Folder();
        f.name = n;
        return f;
    }

    /** En qué carpeta de las nuestras va una imagen según la carpeta real del teléfono. */
    static String classify(String bucket, String path) {
        String b = bucket == null ? "" : bucket, p = ((path == null ? "" : path) + "/" + b).toLowerCase(Locale.ROOT);
        if (p.contains("whatsapp")) return WHATSAPP;
        if (p.contains("screenshot") || p.contains("captura")) return SHOTS;
        if (p.contains("dcim/camera") || p.contains("dcim/100") || b.equalsIgnoreCase("camera")) return CAMERA;
        return b.isEmpty() ? "Otras" : b;
    }

    private void openFolder(Folder f) {
        open = f;
        show();
        grid.setSelection(0);
    }

    /** Atrás: de las fotos a la lista de carpetas. Devuelve false si ya estaba en la lista. */
    boolean back() {
        if (open == null) return false;
        open = null;
        show();
        grid.setSelection(folderPos);
        return true;
    }

    private void show() {
        host.galleryTitle(open == null ? "Mis imágenes" : open.name);
        String msg = null;
        String btn = null;
        if (!hasSomeAccess()) {
            msg = "Para enseñarte tus fotos, las de WhatsApp y tus capturas, la app necesita permiso para "
                    + "ver las imágenes del teléfono. No se envían a ningún sitio.";
            btn = "Dar permiso";
        } else if (!hasFullAccess()) {
            msg = "Solo ves las fotos que elegiste. Para verlas todas, permite el acceso a todas las fotos.";
            btn = "Ver todas";
        } else if (open != null && open.pics.isEmpty()) {
            msg = open.name.equals(WHATSAPP)
                    ? "No hay imágenes de WhatsApp a la vista. En WhatsApp, activa Ajustes > Chats > "
                    + "Visibilidad de archivos multimedia para que aparezcan aquí."
                    : "Esta carpeta está vacía.";
        }
        notice.setVisibility(msg == null ? View.GONE : View.VISIBLE);
        noticeText.setText(msg);
        noticeBtn.setVisibility(btn == null ? View.GONE : View.VISIBLE);
        noticeBtn.setText(btn);
        int w = getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
        int g = dp(open == null ? 12 : 3);
        int n = Math.max(open == null ? 2 : 3, w / dp(open == null ? 200 : 125));
        grid.setNumColumns(n);
        grid.setHorizontalSpacing(g);
        grid.setVerticalSpacing(g);
        int pad = open == null ? g : 0;
        grid.setPadding(pad, pad, pad, pad);
        grid.setAdapter(new Tiles((w - pad * 2 - g * (n - 1)) / n));
        grid.setVisibility(hasSomeAccess() ? View.VISIBLE : View.GONE);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w != ow && ow > 0) post(this::show);
    }

    void destroy() {
        ex.shutdownNow();
    }

    // ------------------------------------------------------------------ miniaturas

    private Bitmap thumb(Uri u) throws Exception {
        ContentResolver cr = act.getContentResolver();
        if (Build.VERSION.SDK_INT >= 29) return cr.loadThumbnail(u, new Size(320, 320), null);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = cr.openInputStream(u)) {
            BitmapFactory.decodeStream(in, null, o);
        }
        int s = 1;
        while (Math.min(o.outWidth, o.outHeight) / (s * 2) >= 300) s *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = s;
        try (InputStream in = cr.openInputStream(u)) {
            return BitmapFactory.decodeStream(in, null, o);
        }
    }

    private void loadInto(final ImageView iv, final Uri u) {
        iv.setTag(u);
        Bitmap b = u == null ? null : thumbs.get(u);
        iv.setImageBitmap(b);
        if (u == null || b != null) return;
        ex.execute(() -> {
            if (!u.equals(iv.getTag())) return; // ya se ha pasado de largo
            try {
                final Bitmap t = thumb(u);
                if (t == null) return;
                main.post(() -> {
                    thumbs.put(u, t);
                    if (u.equals(iv.getTag())) iv.setImageBitmap(t);
                });
            } catch (Exception ignored) {
            }
        });
    }

    private final class Tiles extends BaseAdapter {
        private final int side;
        private final Folder f = open;

        Tiles(int side) {
            this.side = Math.max(1, side);
        }

        @Override
        public int getCount() {
            return f == null ? folders.size() : f.pics.size();
        }

        @Override
        public Object getItem(int i) {
            return i;
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public View getView(int i, View old, ViewGroup parent) {
            LinearLayout box = (LinearLayout) old;
            if (box == null) {
                box = new LinearLayout(act);
                box.setOrientation(LinearLayout.VERTICAL);
                ImageView iv = new ImageView(act);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setBackgroundColor(Color.rgb(58, 58, 66));
                box.addView(iv, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, f == null ? side * 3 / 4 : side));
                if (f == null) {
                    TextView tv = new TextView(act);
                    tv.setTextColor(Color.WHITE);
                    tv.setTextSize(15);
                    tv.setSingleLine(true);
                    tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    tv.setPadding(dp(4), dp(6), 0, dp(6));
                    box.addView(tv);
                }
            }
            ImageView iv = (ImageView) box.getChildAt(0);
            if (f == null) {
                Folder d = folders.get(i);
                ((TextView) box.getChildAt(1)).setText(d.name + "  ·  " + d.pics.size());
                loadInto(iv, d.pics.isEmpty() ? null : d.pics.get(0).uri);
            } else {
                iv.setContentDescription(f.pics.get(i).name);
                loadInto(iv, f.pics.get(i).uri);
            }
            return box;
        }
    }
}
