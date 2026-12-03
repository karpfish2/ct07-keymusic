package io.github.keymusic;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.List;

/**
 * Настройки и сохранённая очередь. Активити и сервис живут в одном процессе и читают одни
 * SharedPreferences, но каждый держит свои поля: эквалайзер и басы сервис берёт из параметров,
 * а перемешивание и повтор хранит только сервис.
 */
final class Store {
    static final float[] FONT = {0.88f, 1f, 1.12f, 1.25f, 1.3f};
    static final int[] SLEEP = {0, 15, 30, 45, 60, 90, 120};
    static final String[] BASS = {"Выкл", "Слабое", "Среднее", "Сильное"};
    static final String[] REPEAT = {"Выкл", "Все", "Один трек"};
    static final int MAX_QUEUE = 1000;

    int seed, font, eq, bass, repeat;
    boolean dark, showRec, shuffle;

    private final SharedPreferences p, q;

    Store(Context c) {
        p = c.getSharedPreferences("settings", Context.MODE_PRIVATE);
        q = c.getSharedPreferences("queue", Context.MODE_PRIVATE);
        seed = Math.max(0, Math.min(ThemeColors.SEEDS.length - 1, p.getInt("seed", ThemeColors.defaultSeed(c, 1))));
        dark = p.getBoolean("dark", true);
        font = Math.max(0, Math.min(FONT.length - 1, p.getInt("font", 1)));
        eq = Math.max(0, p.getInt("eq", 0));
        bass = Math.max(0, Math.min(BASS.length - 1, p.getInt("bass", 0)));
        showRec = p.getBoolean("rec", false);
        shuffle = q.getBoolean("shuffle", false);
        repeat = Math.max(0, Math.min(REPEAT.length - 1, q.getInt("repeat", 0)));
    }

    void save() {
        p.edit().putInt("seed", seed).putBoolean("dark", dark).putInt("font", font).putInt("eq", eq)
                .putInt("bass", bass).putBoolean("rec", showRec).apply();
    }

    static int eqOf(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE).getInt("eq", 0);
    }

    static int bassOf(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE).getInt("bass", 0);
    }

    // ---------------- очередь ----------------

    void saveModes() {
        q.edit().putBoolean("shuffle", shuffle).putInt("repeat", repeat).apply();
    }

    /** Очередь из треков медиатеки; с внешними файлами (id < 0) не сохраняется. */
    void saveQueue(List<Track> queue, List<Track> original) {
        String a = ids(queue), b = original != null ? ids(original) : "";
        if (a == null || b == null) a = b = "";
        q.edit().putString("ids", a).putString("orig", b).apply();
    }

    private static String ids(List<Track> l) {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(l.size(), MAX_QUEUE);
        for (int k = 0; k < n; k++) {
            Track t = l.get(k);
            if (t.id < 0) return null;
            if (k > 0) sb.append(',');
            sb.append(t.id);
        }
        return sb.toString();
    }

    void savePos(Track cur, int index, long pos) {
        q.edit().putLong("cur", cur != null ? cur.id : -1).putInt("index", index).putLong("pos", pos).apply();
    }

    long[] queueIds() {
        return parse(q.getString("ids", ""));
    }

    long[] originalIds() {
        return parse(q.getString("orig", ""));
    }

    long curId() {
        return q.getLong("cur", -1);
    }

    int index() {
        return q.getInt("index", 0);
    }

    long pos() {
        return q.getLong("pos", 0);
    }

    private static long[] parse(String s) {
        if (s == null || s.isEmpty()) return new long[0];
        String[] parts = s.split(",");
        long[] out = new long[parts.length];
        int n = 0;
        for (String x : parts) {
            try {
                out[n++] = Long.parseLong(x);
            } catch (NumberFormatException ignored) {
            }
        }
        if (n == out.length) return out;
        long[] r = new long[n];
        System.arraycopy(out, 0, r, 0, n);
        return r;
    }
}
