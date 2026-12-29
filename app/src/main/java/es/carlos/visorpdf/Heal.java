package es.carlos.visorpdf;

/**
 * Rellena los píxeles borrados con los colores de alrededor. Sin clases de Android, para poder probarlo.
 * Se reduce la zona a la mitad una y otra vez promediando solo lo conocido, y al volver a ampliar
 * se rellenan los huecos: en fondos lisos o degradados el parche no se nota.
 */
final class Heal {

    private Heal() {
    }

    static void fill(int[] px, boolean[] hole, int w, int h) {
        int n = w * h;
        float[][] c = new float[4][n];
        float[] k = new float[n];
        for (int i = 0; i < n; i++) {
            if (hole[i]) continue;
            int p = px[i];
            c[0][i] = (p >>> 24) & 255;
            c[1][i] = (p >> 16) & 255;
            c[2][i] = (p >> 8) & 255;
            c[3][i] = p & 255;
            k[i] = 1f;
        }
        solve(c, k, w, h);
        for (int i = 0; i < n; i++) {
            if (!hole[i]) continue;
            px[i] = b(c[0][i]) << 24 | b(c[1][i]) << 16 | b(c[2][i]) << 8 | b(c[3][i]);
        }
    }

    private static int b(float v) {
        return Math.max(0, Math.min(255, Math.round(v)));
    }

    private static void solve(float[][] c, float[] k, int w, int h) {
        boolean holes = false;
        for (float v : k) {
            if (v == 0f) {
                holes = true;
                break;
            }
        }
        if (!holes || (w == 1 && h == 1)) return;
        int sw = (w + 1) / 2, sh = (h + 1) / 2;
        float[][] sc = new float[4][sw * sh];
        float[] sk = new float[sw * sh];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                if (k[i] == 0f) continue;
                int j = (y / 2) * sw + x / 2;
                sk[j] += 1f;
                for (int q = 0; q < 4; q++) sc[q][j] += c[q][i];
            }
        }
        for (int j = 0; j < sk.length; j++) {
            if (sk[j] == 0f) continue;
            for (int q = 0; q < 4; q++) sc[q][j] /= sk[j];
            sk[j] = 1f;
        }
        solve(sc, sk, sw, sh);
        for (int y = 0; y < h; y++) {
            float fy = Math.max(0f, Math.min(sh - 1f, (y - 0.5f) / 2f));
            int y0 = (int) fy, y1 = Math.min(sh - 1, y0 + 1);
            float ty = fy - y0;
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                if (k[i] != 0f) continue;
                float fx = Math.max(0f, Math.min(sw - 1f, (x - 0.5f) / 2f));
                int x0 = (int) fx, x1 = Math.min(sw - 1, x0 + 1);
                float tx = fx - x0;
                for (int q = 0; q < 4; q++) {
                    float[] s = sc[q];
                    float a = s[y0 * sw + x0] * (1 - tx) + s[y0 * sw + x1] * tx;
                    float d = s[y1 * sw + x0] * (1 - tx) + s[y1 * sw + x1] * tx;
                    c[q][i] = a * (1 - ty) + d * ty;
                }
            }
        }
        // unas pasadas de suavizado para que no se vean escalones
        for (int it = 0; it < 4; it++) {
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int i = y * w + x;
                    if (k[i] != 0f) continue;
                    int l = x > 0 ? i - 1 : i, r = x < w - 1 ? i + 1 : i;
                    int u = y > 0 ? i - w : i, d = y < h - 1 ? i + w : i;
                    for (int q = 0; q < 4; q++) c[q][i] = (c[q][l] + c[q][r] + c[q][u] + c[q][d]) / 4f;
                }
            }
        }
    }
}
