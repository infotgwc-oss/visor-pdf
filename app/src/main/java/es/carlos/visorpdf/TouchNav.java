package es.carlos.visorpdf;

import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.widget.OverScroller;

/**
 * Gestos compartidos por el visor de páginas y la hoja de cálculo.
 * Con dos dedos el contenido queda "pegado" a los dedos: el punto que hay entre ellos no se mueve
 * de sitio, y el zoom es continuo, sin saltos ni pasos.
 */
final class TouchNav {

    interface Host {
        /** Un dedo toca la pantalla. Devuelve true si una herramienta se queda con el gesto. */
        boolean onGrab(float x, float y);

        void onGrabMove(float x, float y);

        /** cancelled = true si el gesto se interrumpe (por ejemplo, llega un segundo dedo). */
        void onGrabEnd(boolean cancelled);

        /** Desplaza el contenido esos píxeles. */
        void onPan(float dx, float dy);

        /** Multiplica el zoom por f dejando fijo el punto (fx, fy) de la pantalla. */
        void onZoom(float f, float fx, float fy);

        void onTap(float x, float y);

        void onDoubleTap(float x, float y);

        /** true si la pulsación agarra algo: el dedo sigue mandando con onGrabMove. */
        boolean onLongPress(float x, float y);

        /** Si es false, cada toque se atiende al instante, sin esperar un posible doble toque. */
        boolean wantsDoubleTap(float x, float y);

        /** Todo se ha quedado quieto. */
        void onSettled();
    }

    private static final int IDLE = 0, WAIT = 1, PAN = 2, PINCH = 3, GRAB = 4, DONE = 5;
    private static final int DOUBLE_MS = 260;

    private final View view;
    private final Host host;
    private final OverScroller scroller;
    private final int slop, minFling, maxFling, doubleSlop;
    private VelocityTracker vt;

    private int state = IDLE;
    private float downX, downY, lastX, lastY;
    private float pDist, pMidX, pMidY;
    private long lastTapTime;
    private float lastTapX, lastTapY;
    private int flingX, flingY;

    // zoom animado (doble toque)
    private float animFrom, animTo, animDone, animX, animY;
    private long animStart;

    TouchNav(View v, Host h) {
        view = v;
        host = h;
        Context c = v.getContext();
        ViewConfiguration vc = ViewConfiguration.get(c);
        scroller = new OverScroller(c);
        slop = vc.getScaledTouchSlop();
        doubleSlop = vc.getScaledDoubleTapSlop();
        minFling = vc.getScaledMinimumFlingVelocity();
        maxFling = vc.getScaledMaximumFlingVelocity();
    }

    private final Runnable singleTap = new Runnable() {
        @Override
        public void run() {
            lastTapTime = 0;
            host.onTap(lastTapX, lastTapY);
        }
    };

    private final Runnable longPress = new Runnable() {
        @Override
        public void run() {
            if (state != WAIT) return;
            state = DONE;
            if (host.onLongPress(downX, downY)) state = GRAB;
        }
    };

    private final Runnable flinger = new Runnable() {
        @Override
        public void run() {
            if (!scroller.computeScrollOffset()) {
                host.onSettled();
                return;
            }
            int x = scroller.getCurrX(), y = scroller.getCurrY();
            host.onPan(x - flingX, y - flingY);
            flingX = x;
            flingY = y;
            view.postOnAnimation(this);
        }
    };

    private final Runnable zoomer = new Runnable() {
        @Override
        public void run() {
            float t = Math.min(1f, (System.nanoTime() - animStart) / 1e6f / 230f);
            float e = 1f - (1f - t) * (1f - t) * (1f - t);
            float want = (float) (animFrom * Math.pow(animTo / animFrom, e));
            host.onZoom(want / animDone, animX, animY);
            animDone = want;
            if (t < 1f) view.postOnAnimation(this);
            else host.onSettled();
        }
    };

    boolean isMoving() {
        return state == PAN || state == PINCH || !scroller.isFinished();
    }

    boolean isPinching() {
        return state == PINCH;
    }

    void stop() {
        scroller.forceFinished(true);
        view.removeCallbacks(flinger);
        view.removeCallbacks(zoomer);
    }

    void cancelAll() {
        stop();
        view.removeCallbacks(singleTap);
        view.removeCallbacks(longPress);
        lastTapTime = 0;
    }

    void animateZoom(float from, float to, float fx, float fy) {
        stop();
        if (from <= 0 || Math.abs(from - to) < 0.0001f) return;
        animFrom = from;
        animDone = from;
        animTo = to;
        animX = fx;
        animY = fy;
        animStart = System.nanoTime();
        view.postOnAnimation(zoomer);
    }

    private void startPinch(MotionEvent ev, int skip) {
        int a = -1, b = -1;
        for (int i = 0; i < ev.getPointerCount(); i++) {
            if (i == skip) continue;
            if (a < 0) a = i;
            else if (b < 0) b = i;
        }
        if (b < 0) return;
        pDist = dist(ev, a, b);
        pMidX = (ev.getX(a) + ev.getX(b)) / 2f;
        pMidY = (ev.getY(a) + ev.getY(b)) / 2f;
        state = PINCH;
    }

    private static float dist(MotionEvent ev, int a, int b) {
        return Math.max(1f, (float) Math.hypot(ev.getX(a) - ev.getX(b), ev.getY(a) - ev.getY(b)));
    }

    boolean onTouch(MotionEvent ev) {
        if (vt == null) vt = VelocityTracker.obtain();
        vt.addMovement(ev);
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                boolean wasMoving = !scroller.isFinished();
                stop();
                ViewParent p = view.getParent();
                if (p != null) p.requestDisallowInterceptTouchEvent(true);
                downX = lastX = ev.getX();
                downY = lastY = ev.getY();
                if (host.onGrab(downX, downY)) {
                    view.removeCallbacks(singleTap);
                    lastTapTime = 0;
                    state = GRAB;
                } else if (wasMoving) {
                    state = PAN; // el toque solo frena el desplazamiento
                } else {
                    state = WAIT;
                    view.postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                }
                return true;
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                view.removeCallbacks(longPress);
                if (state == GRAB) host.onGrabEnd(true);
                startPinch(ev, -1);
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (state == PINCH && ev.getPointerCount() >= 2) {
                    float d = dist(ev, 0, 1);
                    float mx = (ev.getX(0) + ev.getX(1)) / 2f, my = (ev.getY(0) + ev.getY(1)) / 2f;
                    // primero el zoom: a tamaño ajustado, el tope lateral se comería el desplazamiento
                    host.onZoom(d / pDist, pMidX, pMidY);
                    host.onPan(mx - pMidX, my - pMidY);
                    pDist = d;
                    pMidX = mx;
                    pMidY = my;
                } else if (state == GRAB) {
                    // también los puntos intermedios, para que los trazos salgan redondos
                    for (int i = 0; i < ev.getHistorySize(); i++) {
                        host.onGrabMove(ev.getHistoricalX(0, i), ev.getHistoricalY(0, i));
                    }
                    host.onGrabMove(ev.getX(), ev.getY());
                } else if (state == WAIT) {
                    float dx = ev.getX() - downX, dy = ev.getY() - downY;
                    if (dx * dx + dy * dy > slop * slop) {
                        view.removeCallbacks(longPress);
                        state = PAN;
                        lastX = ev.getX();
                        lastY = ev.getY();
                    }
                } else if (state == PAN) {
                    host.onPan(ev.getX() - lastX, ev.getY() - lastY);
                    lastX = ev.getX();
                    lastY = ev.getY();
                }
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                if (state != PINCH) return true;
                int up = ev.getActionIndex();
                if (ev.getPointerCount() - 1 >= 2) {
                    startPinch(ev, up);
                } else {
                    int rest = up == 0 ? 1 : 0;
                    state = PAN;
                    lastX = ev.getX(rest);
                    lastY = ev.getY(rest);
                    vt.clear();
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                view.removeCallbacks(longPress);
                int s = state;
                state = IDLE;
                if (s == GRAB) {
                    host.onGrabEnd(false);
                } else if (s == WAIT) {
                    tap(ev.getX(), ev.getY());
                } else if (s == PAN) {
                    vt.computeCurrentVelocity(1000, maxFling);
                    float vx = vt.getXVelocity(), vy = vt.getYVelocity();
                    if (Math.abs(vx) < Math.abs(vy) * 0.35f) vx = 0;
                    if (Math.max(Math.abs(vx), Math.abs(vy)) > minFling * 2) {
                        flingX = flingY = 0;
                        scroller.fling(0, 0, Math.round(vx), Math.round(vy),
                                Integer.MIN_VALUE / 2, Integer.MAX_VALUE / 2,
                                Integer.MIN_VALUE / 2, Integer.MAX_VALUE / 2);
                        view.postOnAnimation(flinger);
                    } else {
                        host.onSettled();
                    }
                }
                recycle();
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                view.removeCallbacks(longPress);
                if (state == GRAB) host.onGrabEnd(true);
                state = IDLE;
                host.onSettled();
                recycle();
                return true;
            }
            default:
                return true;
        }
    }

    private void recycle() {
        if (vt != null) vt.recycle();
        vt = null;
    }

    private void tap(float x, float y) {
        long now = android.os.SystemClock.uptimeMillis();
        view.removeCallbacks(singleTap);
        if (lastTapTime > 0 && now - lastTapTime < DOUBLE_MS + 60
                && Math.hypot(x - lastTapX, y - lastTapY) < doubleSlop) {
            lastTapTime = 0;
            host.onDoubleTap(x, y);
            return;
        }
        lastTapX = x;
        lastTapY = y;
        if (!host.wantsDoubleTap(x, y)) {
            lastTapTime = 0;
            host.onTap(x, y);
            return;
        }
        lastTapTime = now;
        view.postDelayed(singleTap, DOUBLE_MS);
    }
}
