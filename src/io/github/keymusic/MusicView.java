package io.github.keymusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.util.DisplayMetrics;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Весь экран — один View: библиотека и списки, «Сейчас играет», выдвижная панель, карточка ввода,
 * всплывашка и бар софт-клавиш. Состояние и подписи задаёт активити, здесь только отрисовка.
 */
final class MusicView extends View {
    static final int LIST = 0, PLAYER = 1;

    /** Строка списка. */
    static final class Item {
        String main, sub, right;
        Track track;
        Track.Group group;
        int id;
    }

    /** Уровень навигации: главная, список групп, список треков, очередь. */
    static final class Level {
        int kind, cat;
        String title;
        List<Item> items = new ArrayList<>();
        int sel, top;
        Track.Group group;
    }

    /** Выдвижная панель-список. */
    static final class Sheet {
        String title;
        String[] main = new String[0], value;
        boolean[] adjust;
        int[] ids;
        int sel, top, kind;
        boolean info; // только просмотр: без подсветки строки
        Object arg;

        int size() {
            return main.length;
        }
    }

    ThemeColors t;
    int screen;
    Level level;
    String softLeft = "", softCenter = "", softRight = "";
    Sheet sheet;
    String inputTitle; // не null — показана карточка ввода (сам EditText лежит поверх)
    String empty = "Пусто";
    boolean loading;

    // «Сейчас играет»
    Track cur;
    long pos, dur, scrub = -1;
    boolean playing;
    String queuePos, modes = "";
    Bitmap art;
    long playingId = Long.MIN_VALUE;
    Track playingTrack;

    final float d;
    float sp;
    private final float baseSp;
    private float fontScale = 1f;
    private String snack;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
    private final Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final RectF r = new RectF();
    private final Rect src = new Rect(), dst = new Rect();
    private final Path path = new Path();

    private final Runnable hideSnack = new Runnable() {
        @Override
        public void run() {
            snack = null;
            invalidate();
        }
    };

    MusicView(Context c) {
        super(c);
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        d = dm.density;
        baseSp = dm.scaledDensity;
        sp = baseSp;
    }

    void setFontScale(float s) {
        fontScale = s;
        sp = baseSp * s;
        invalidate();
    }

    void showSnack(String s) {
        snack = s;
        removeCallbacks(hideSnack);
        postDelayed(hideSnack, 2500);
        invalidate();
    }

    /** Сколько строк списка видно (для постраничной прокрутки). */
    int pageRows() {
        return Math.max(1, (int) ((getHeight() - softH() - headH()) / rowH(true)));
    }

    float inputCardTop() {
        return getHeight() * 0.22f;
    }

    float inputTitleH() {
        return 17 * sp * 2.4f;
    }

    private float softH() {
        return Math.max(28 * d, 15 * sp * 1.9f);
    }

    private float headH() {
        return Math.max(34 * d, 17 * sp * 2.1f);
    }

    private float rowH(boolean two) {
        return two ? (16 + 13) * sp * 1.4f + 10 * d : 16 * sp * 1.9f + 10 * d;
    }

    private float mid(float cy) {
        return cy - (text.ascent() + text.descent()) / 2;
    }

    private void set(Typeface tf, float size, int color) {
        text.setTypeface(tf);
        text.setTextSize(size);
        text.setColor(color);
    }

    private void center(Canvas c, String s, float cx, float base) {
        c.drawText(s, cx - text.measureText(s) / 2, base, text);
    }

    private String fit(String s, float maxW) {
        if (s == null) return "";
        if (text.measureText(s) <= maxW) return s;
        while (s.length() > 1 && text.measureText(s + "…") > maxW) s = s.substring(0, s.length() - 1);
        return s + "…";
    }

    private boolean isPlayingRow(Item it) {
        return it.track != null && playingTrack != null && it.track.same(playingTrack);
    }

    // ---------------- отрисовка ----------------

    @Override
    protected void onDraw(Canvas c) {
        if (t == null) return;
        int w = getWidth(), h = getHeight();
        c.drawColor(t.surface);
        float bottom = h - softH();
        if (screen == PLAYER) drawPlayer(c, w, bottom);
        else drawList(c, w, bottom);
        if (sheet != null) {
            fill.setColor(t.scrim);
            c.drawRect(0, 0, w, h, fill);
            drawSheet(c, w, h);
        } else if (inputTitle != null) {
            drawInput(c, w);
        }
        drawSoftBar(c, w, h);
        if (snack != null) drawSnack(c, w, h);
    }

    private void drawHeader(Canvas c, int w, String head, String right) {
        float hh = headH();
        float base = mid(hh / 2);
        float rightW = 0;
        if (right != null && !right.isEmpty()) {
            set(medium, 12 * sp, t.onSecondaryContainer);
            float tw = text.measureText(right);
            float ch = 12 * sp * 2f;
            r.set(w - 12 * d - tw - 20 * d, hh / 2 - ch / 2, w - 12 * d, hh / 2 + ch / 2);
            fill.setColor(t.secondaryContainer);
            c.drawRoundRect(r, ch / 2, ch / 2, fill);
            c.drawText(right, r.left + 10 * d, mid(hh / 2), text);
            rightW = r.width() + 8 * d;
        }
        set(medium, 17 * sp, t.onSurface);
        c.drawText(fit(head, w - 24 * d - rightW), 12 * d, base, text);
    }

    private void drawList(Canvas c, int w, float bottom) {
        Level lv = level;
        if (lv == null) return;
        int n = lv.items.size();
        drawHeader(c, w, lv.title, n > 1 ? (lv.sel + 1) + "/" + n : null);
        float top = headH();
        if (n == 0) {
            set(regular, 15 * sp, t.onSurfaceVariant);
            center(c, loading ? "Загрузка…" : empty, w / 2f, mid(top + (bottom - top) * 0.4f));
            return;
        }
        float avail = bottom - top;
        lv.sel = Math.max(0, Math.min(n - 1, lv.sel));
        // прокрутка при строках разной высоты: держим выделенную строку видимой
        if (lv.sel < lv.top) lv.top = lv.sel;
        while (lv.top < lv.sel && span(lv, lv.top, lv.sel) > avail) lv.top++;
        // не оставлять пустоту внизу, если список можно сдвинуть вверх
        while (lv.top > 0 && span(lv, lv.top - 1, n - 1) <= avail) lv.top--;
        float y = top;
        int last = lv.top;
        for (int k = lv.top; k < n; k++) {
            Item it = lv.items.get(k);
            float rh = rowH(it.sub != null);
            if (y + rh > bottom + 1 && k > lv.top) break;
            drawRow(c, w, it, y, rh, k == lv.sel);
            y += rh;
            last = k;
        }
        // полоса прокрутки
        int vis = last - lv.top + 1;
        if (n > vis) {
            float trackH = avail - 8 * d;
            float th = Math.max(12 * d, trackH * vis / n);
            float ty = top + 4 * d + (trackH - th) * lv.top / Math.max(1, n - vis);
            fill.setColor(t.outlineVariant);
            r.set(w - 4 * d, ty, w - 2 * d, ty + th);
            c.drawRoundRect(r, d, d, fill);
        }
    }

    private float span(Level lv, int from, int to) {
        float s = 0;
        for (int k = from; k <= to; k++) s += rowH(lv.items.get(k).sub != null);
        return s;
    }

    private void drawRow(Canvas c, int w, Item it, float y, float rh, boolean on) {
        if (on) {
            fill.setColor(t.primaryContainer);
            r.set(6 * d, y + 2 * d, w - 6 * d, y + rh - 2 * d);
            c.drawRoundRect(r, Math.min(16 * d, (rh - 4 * d) / 2), Math.min(16 * d, (rh - 4 * d) / 2), fill);
        }
        float left = 16 * d, right = w - 16 * d;
        boolean now = isPlayingRow(it);
        int accent = on ? t.onPrimaryContainer : t.primary;
        if (now) {
            // «эквалайзер» из трёх столбиков у играющего трека
            float bw = 2.5f * d, gap = 1.5f * d, bh = 11 * d, cy = y + rh / 2;
            float x = right - 3 * bw - 2 * gap;
            fill.setColor(accent);
            float[] hs = playing ? new float[]{0.6f, 1f, 0.75f} : new float[]{0.35f, 0.35f, 0.35f};
            for (int k = 0; k < 3; k++) {
                float hh = bh * hs[k];
                r.set(x, cy + bh / 2 - hh, x + bw, cy + bh / 2);
                c.drawRect(r, fill);
                x += bw + gap;
            }
            right -= 3 * bw + 2 * gap + 8 * d;
        } else if (it.right != null) {
            set(regular, 13 * sp, on ? t.onPrimaryContainer : t.onSurfaceVariant);
            float vw = text.measureText(it.right);
            c.drawText(it.right, right - vw, it.sub != null ? y + 5 * d + 16 * sp * 1.1f : mid(y + rh / 2), text);
            right -= vw + 8 * d;
        }
        int mainColor = on ? t.onPrimaryContainer : now ? t.primary : t.onSurface;
        set(on || now ? medium : regular, 16 * sp, mainColor);
        if (it.sub == null) {
            c.drawText(fit(it.main, right - left), left, mid(y + rh / 2), text);
            return;
        }
        float b1 = y + 5 * d + 16 * sp * 1.1f;
        c.drawText(fit(it.main, right - left), left, b1, text);
        set(regular, 13 * sp, on ? t.onPrimaryContainer : t.onSurfaceVariant);
        float subRight = now || it.right == null ? right : w - 16 * d;
        c.drawText(fit(it.sub, subRight - left), left, b1 + 13 * sp * 1.45f, text);
    }

    // ---------------- «Сейчас играет» ----------------

    private void drawPlayer(Canvas c, int w, float bottom) {
        drawHeader(c, w, "Сейчас играет", queuePos);
        float top = headH(), cx = w / 2f;
        if (cur == null) {
            set(regular, 15 * sp, t.onSurfaceVariant);
            center(c, "Ничего не играет", cx, mid(top + (bottom - top) * 0.35f));
            set(regular, 13 * sp, t.onSurfaceVariant);
            center(c, fit("Выберите трек в библиотеке", w - 24 * d), cx, mid(top + (bottom - top) * 0.35f) + 13 * sp * 1.8f);
            return;
        }
        long shown = scrub >= 0 ? scrub : pos;
        float titleH = 16 * sp * 1.45f, subH = 13 * sp * 1.5f, barH = 14 * d, timesH = 12 * sp * 1.5f;
        float ctrlR = 20 * d * Math.min(fontScale, 1.1f);
        float ctrlH = ctrlR * 2 + 8 * d;
        float modesH = modes.isEmpty() ? 0 : 12 * sp * 1.7f;
        float fixed = titleH + subH + barH + timesH + ctrlH + modesH + 18 * d;
        float side = Math.min(w * 0.5f, bottom - top - fixed);
        float y = top + 4 * d;
        if (side >= 40 * d) {
            float l = cx - side / 2;
            r.set(l, y, l + side, y + side);
            if (art != null) {
                src.set(0, 0, art.getWidth(), art.getHeight());
                dst.set(Math.round(r.left), Math.round(r.top), Math.round(r.right), Math.round(r.bottom));
                c.drawBitmap(art, src, dst, bmp);
            } else {
                fill.setColor(t.primaryContainer);
                c.drawRoundRect(r, 12 * d, 12 * d, fill);
                fill.setColor(t.onPrimaryContainer);
                note(c, r.centerX(), r.centerY(), side * 0.32f);
            }
            y += side + 6 * d;
        } else {
            y += 4 * d;
        }
        // название и исполнитель
        set(medium, 16 * sp, t.onSurface);
        center(c, fit(cur.title, w - 24 * d), cx, y + 16 * sp * 1.05f);
        y += titleH;
        set(regular, 13 * sp, t.onSurfaceVariant);
        String sub = cur.artistOr() + (Track.unknown(cur.album) ? "" : "  ·  " + cur.album);
        center(c, fit(sub, w - 24 * d), cx, y + 13 * sp);
        y += subH;
        // прогресс
        float py = y + barH / 2, x0 = 16 * d, x1 = w - 16 * d;
        float frac = dur > 0 ? Math.max(0, Math.min(1, shown / (float) dur)) : 0;
        float tr = 2.5f * d;
        fill.setColor(t.surfaceContainerHighest);
        r.set(x0, py - tr, x1, py + tr);
        c.drawRoundRect(r, tr, tr, fill);
        fill.setColor(t.primary);
        r.set(x0, py - tr, x0 + (x1 - x0) * frac, py + tr);
        c.drawRoundRect(r, tr, tr, fill);
        c.drawCircle(x0 + (x1 - x0) * frac, py, scrub >= 0 ? 7 * d : 5 * d, fill);
        y += barH;
        set(regular, 12 * sp, scrub >= 0 ? t.primary : t.onSurfaceVariant);
        c.drawText(Library.time(shown), x0, y + 12 * sp, text);
        set(regular, 12 * sp, t.onSurfaceVariant);
        String total = dur > 0 ? Library.time(dur) : "--:--";
        c.drawText(total, x1 - text.measureText(total), y + 12 * sp, text);
        y += timesH;
        // кнопки
        float cy = y + ctrlH / 2;
        fill.setColor(t.primary);
        c.drawCircle(cx, cy, ctrlR, fill);
        fill.setColor(t.onPrimary);
        if (playing) pause(c, cx, cy, ctrlR * 0.42f);
        else play(c, cx + ctrlR * 0.06f, cy, ctrlR * 0.42f);
        fill.setColor(t.onSurfaceVariant);
        skip(c, cx - ctrlR * 2.7f, cy, ctrlR * 0.45f, false);
        skip(c, cx + ctrlR * 2.7f, cy, ctrlR * 0.45f, true);
        // режимы
        if (!modes.isEmpty()) {
            set(regular, 12 * sp, t.onSurfaceVariant);
            center(c, fit(modes, w - 24 * d), cx, bottom - 6 * d);
        }
    }

    private void note(Canvas c, float cx, float cy, float s) {
        c.drawCircle(cx - s * 0.25f, cy + s * 0.55f, s * 0.38f, fill);
        r.set(cx + s * 0.02f, cy - s * 0.9f, cx + s * 0.13f + s * 0.0f + 1.5f * d, cy + s * 0.55f);
        c.drawRect(r, fill);
        path.reset();
        path.moveTo(cx + s * 0.02f, cy - s * 0.9f);
        path.lineTo(cx + s * 0.75f, cy - s * 0.6f);
        path.lineTo(cx + s * 0.75f, cy - s * 0.25f);
        path.lineTo(cx + s * 0.02f, cy - s * 0.5f);
        path.close();
        c.drawPath(path, fill);
    }

    private void pause(Canvas c, float cx, float cy, float s) {
        float bw = s * 0.62f;
        r.set(cx - s * 0.85f, cy - s, cx - s * 0.85f + bw, cy + s);
        c.drawRoundRect(r, bw / 3, bw / 3, fill);
        r.set(cx + s * 0.85f - bw, cy - s, cx + s * 0.85f, cy + s);
        c.drawRoundRect(r, bw / 3, bw / 3, fill);
    }

    private void play(Canvas c, float cx, float cy, float s) {
        path.reset();
        path.moveTo(cx - s * 0.7f, cy - s);
        path.lineTo(cx + s, cy);
        path.lineTo(cx - s * 0.7f, cy + s);
        path.close();
        c.drawPath(path, fill);
    }

    /** «Следующий» (fwd) или «предыдущий»: треугольник и черта. */
    private void skip(Canvas c, float cx, float cy, float s, boolean fwd) {
        float dir = fwd ? 1 : -1;
        path.reset();
        path.moveTo(cx - dir * s * 0.8f, cy - s);
        path.lineTo(cx + dir * s * 0.5f, cy);
        path.lineTo(cx - dir * s * 0.8f, cy + s);
        path.close();
        c.drawPath(path, fill);
        float bx = cx + dir * s * 0.55f, bw = s * 0.28f;
        r.set(Math.min(bx, bx + dir * bw), cy - s, Math.max(bx, bx + dir * bw), cy + s);
        c.drawRect(r, fill);
    }

    // ---------------- бар софт-клавиш, панель, ввод, всплывашка ----------------

    private void drawSoftBar(Canvas c, int w, int h) {
        float softH = softH(), top = h - softH;
        fill.setColor(sheet != null || inputTitle != null ? t.surfaceContainerHigh : t.surfaceContainer);
        c.drawRect(0, top, w, h, fill);
        String left = softLeft, center = softCenter, right = softRight;
        if (sheet != null) {
            left = "";
            center = sheet.info ? "OK" : sheet.size() > 0 ? "Выбрать" : "";
            right = "Назад";
        } else if (inputTitle != null) {
            left = "Готово";
            center = "OK";
            right = "Стереть";
        }
        set(medium, 15 * sp, t.onSurface);
        float base = mid(top + softH / 2);
        c.drawText(left, 10 * d, base, text);
        c.drawText(right, w - 10 * d - text.measureText(right), base, text);
        text.setColor(t.primary);
        c.drawText(center, (w - text.measureText(center)) / 2, base, text);
    }

    private void drawSheet(Canvas c, int w, int h) {
        Sheet s = sheet;
        float rowH = 34 * sp / baseSp * d;
        float titleH = 40 * d * fontScale;
        float bottom = h - softH();
        float maxList = h * 0.82f - softH() - titleH;
        int visible = Math.max(1, (int) (maxList / rowH));
        int rows = Math.min(visible, Math.max(1, s.size()));
        if (s.sel < s.top) s.top = s.sel;
        if (s.sel >= s.top + visible) s.top = s.sel - visible + 1;
        float top = bottom - titleH - rows * rowH - 8 * d;
        float rad = 24 * d;

        fill.setColor(t.surfaceContainerHigh);
        r.set(0, top, w, bottom + rad);
        c.drawRoundRect(r, rad, rad, fill);

        set(medium, 17 * sp, t.onSurface);
        float tb = mid(top + titleH / 2) + 2 * d;
        String pos = s.size() > visible ? (s.sel + 1) + "/" + s.size() : null;
        float posW = 0;
        if (pos != null) {
            set(regular, 13 * sp, t.onSurfaceVariant);
            posW = text.measureText(pos) + 8 * d;
            c.drawText(pos, w - 20 * d - text.measureText(pos), tb, text);
            set(medium, 17 * sp, t.onSurface);
        }
        c.drawText(fit(s.title, w - 40 * d - posW), 20 * d, tb, text);
        float y = top + titleH;
        for (int k = s.top; k < Math.min(s.size(), s.top + visible); k++, y += rowH) {
            boolean sel = k == s.sel && !s.info;
            if (sel) {
                fill.setColor(t.primaryContainer);
                r.set(8 * d, y + 2 * d, w - 8 * d, y + rowH - 2 * d);
                c.drawRoundRect(r, (rowH - 4 * d) / 2, (rowH - 4 * d) / 2, fill);
            }
            float left = 20 * d, right = w - 20 * d;
            String val = s.value != null ? s.value[k] : null;
            if (val != null) {
                if (sel && s.adjust != null && s.adjust[k]) val = "‹ " + val + " ›";
                set(regular, 15 * sp, sel ? t.onPrimaryContainer : t.onSurfaceVariant);
                val = fit(val, (right - left) * 0.62f);
                float vw = text.measureText(val);
                c.drawText(val, right - vw, mid(y + rowH / 2), text);
                right -= vw + 8 * d;
            }
            set(sel ? medium : regular, 16 * sp, sel ? t.onPrimaryContainer : t.onSurface);
            c.drawText(fit(s.main[k], right - left), left, mid(y + rowH / 2), text);
        }
    }

    private void drawInput(Canvas c, int w) {
        float top = inputCardTop();
        float bottom = top + inputTitleH() + 17 * sp * 2.6f + 13 * sp * 2.2f + 8 * d;
        fill.setColor(t.scrim);
        c.drawRect(0, 0, w, getHeight(), fill);
        fill.setColor(t.surfaceContainerHigh);
        r.set(8 * d, top, w - 8 * d, bottom);
        c.drawRoundRect(r, 20 * d, 20 * d, fill);
        set(medium, 17 * sp, t.onSurface);
        c.drawText(fit(inputTitle, w - 48 * d), 22 * d, mid(top + inputTitleH() / 2 + 2 * d), text);
        set(regular, 12 * sp, t.onSurfaceVariant);
        c.drawText(fit("OK — готово · Правая — стереть", w - 48 * d), 22 * d, bottom - 10 * d, text);
    }

    private void drawSnack(Canvas c, int w, int h) {
        set(regular, 14 * sp, t.surface);
        String s = fit(snack, w - 48 * d);
        float tw = text.measureText(s);
        float ch = 14 * sp * 2.2f;
        float bottom = h - softH() - 8 * d;
        r.set((w - tw) / 2 - 16 * d, bottom - ch, (w + tw) / 2 + 16 * d, bottom);
        fill.setColor(t.onSurface);
        c.drawRoundRect(r, ch / 2, ch / 2, fill);
        c.drawText(s, (w - tw) / 2, mid(r.centerY()), text);
    }
}
