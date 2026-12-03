package io.github.keymusic;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;

import java.util.ArrayList;
import java.util.List;

/**
 * Выбор трека для другого приложения (GET_CONTENT audio/*, PICK vnd.android.cursor.dir/audio).
 * ↑/↓, * и # — по списку, цифры — по буквам, левая софт — послушать, OK — выбрать, правая — отмена.
 * Возвращает content://media/external/audio/media/<id>.
 */
public final class PickActivity extends Activity implements AudioManager.OnAudioFocusChangeListener {
    private static final String[] T9 = {"", "", "абвгabc", "дежзёdef", "ийклghi", "мнопjkl", "рстуmno",
            "фхцчpqrs", "шщъыtuv", "ьэюяwxyz"};

    private MusicView view;
    private final MusicView.Level lv = new MusicView.Level();
    private final Handler h = new Handler();
    private HandlerThread worker;
    private AudioManager audio;
    private MediaPlayer mp;
    private Track previewing;
    private String want;
    private int downCode = -1;

    private final ContentObserver mouseObserver = new ContentObserver(new Handler()) {
        @Override
        public void onChange(boolean self) {
            MouseMode.removeSelf(PickActivity.this);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        MouseMode.removeSelf(this);
        super.onCreate(b);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        Store st = new Store(this);
        view = new MusicView(this);
        view.setFocusable(false);
        view.setFontScale(Store.FONT[st.font]);
        ThemeColors t = ThemeColors.from(ThemeColors.SEEDS[st.seed], st.dark);
        view.t = t;
        Window w = getWindow();
        w.setStatusBarColor(t.surface);
        w.setNavigationBarColor(t.surface);
        w.getDecorView().setSystemUiVisibility(st.dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        setContentView(view);
        lv.kind = 2;
        lv.title = "Выбор мелодии";
        view.level = lv;
        view.loading = true;
        view.empty = "Музыки нет";
        String type = getIntent().getType();
        // конкретный тип (например, audio/amr) — показываем только его; audio/* и dir — всё
        if (type != null && type.contains("/") && !type.endsWith("/*") && !type.startsWith("vnd.android.cursor")) want = type;
        worker = new HandlerThread("pick");
        worker.start();
        if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) load();
        else requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, 1);
        refresh();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
            load();
        } else {
            view.loading = false;
            view.empty = "Нет доступа к памяти";
            refresh();
        }
    }

    private void load() {
        new Handler(worker.getLooper()).post(new Runnable() {
            @Override
            public void run() {
                List<Track> all = Library.load(PickActivity.this, true);
                final List<MusicView.Item> items = new ArrayList<>();
                for (Track t : all) {
                    if (want != null && !want.equalsIgnoreCase(t.mime)) continue;
                    MusicView.Item it = new MusicView.Item();
                    it.main = t.title;
                    it.sub = t.artistOr();
                    it.right = t.dur > 0 ? Library.time(t.dur) : null;
                    it.track = t;
                    items.add(it);
                }
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        lv.items.clear();
                        lv.items.addAll(items);
                        lv.sel = Math.max(0, Math.min(lv.sel, items.size() - 1));
                        view.loading = false;
                        refresh();
                    }
                });
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        MouseMode.removeSelf(this);
        getContentResolver().registerContentObserver(MouseMode.URI, false, mouseObserver);
    }

    @Override
    protected void onPause() {
        super.onPause();
        getContentResolver().unregisterContentObserver(mouseObserver);
        stopPreview();
    }

    @Override
    protected void onDestroy() {
        stopPreview();
        worker.quit();
        super.onDestroy();
    }

    private void refresh() {
        view.playingTrack = previewing;
        view.playing = previewing != null;
        view.softLeft = lv.items.isEmpty() ? "" : previewing != null ? "Стоп" : "Слушать";
        view.softCenter = lv.items.isEmpty() ? "" : "Выбрать";
        view.softRight = "Отмена";
        view.invalidate();
    }

    private Track selected() {
        return lv.items.isEmpty() ? null : lv.items.get(lv.sel).track;
    }

    private void togglePreview() {
        Track t = selected();
        if (t == null) return;
        boolean same = t.same(previewing);
        stopPreview();
        if (same) return;
        if (audio.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return;
        try {
            mp = new MediaPlayer();
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
            mp.setDataSource(this, t.uri());
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer p) {
                    if (p == mp) p.start();
                }
            });
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer p) {
                    stopPreview();
                    refresh();
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer p, int what, int extra) {
                    stopPreview();
                    view.showSnack("Не удалось воспроизвести");
                    refresh();
                    return true;
                }
            });
            mp.prepareAsync();
            previewing = t;
        } catch (Exception e) {
            stopPreview();
            view.showSnack("Не удалось воспроизвести");
        }
    }

    private void stopPreview() {
        if (mp != null) {
            try { mp.release(); } catch (Exception ignored) { }
            mp = null;
            audio.abandonAudioFocus(this);
        }
        previewing = null;
    }

    @Override
    public void onAudioFocusChange(int change) {
        if (change < 0) {
            stopPreview();
            refresh();
        }
    }

    private void choose() {
        Track t = selected();
        if (t == null) return;
        stopPreview();
        Intent r = new Intent().setData(t.uri()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        setResult(RESULT_OK, r);
        finish();
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        boolean first = e.getRepeatCount() == 0;
        if (first) downCode = code;
        int n = lv.items.size();
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (n > 0) lv.sel = first ? (lv.sel + n - 1) % n : Math.max(0, lv.sel - 1);
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (n > 0) lv.sel = first ? (lv.sel + 1) % n : Math.min(n - 1, lv.sel + 1);
                break;
            case KeyEvent.KEYCODE_STAR:
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (n > 0) lv.sel = Math.max(0, lv.sel - view.pageRows());
                break;
            case KeyEvent.KEYCODE_POUND:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (n > 0) lv.sel = Math.min(n - 1, lv.sel + view.pageRows());
                break;
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
                return super.onKeyDown(code, e);
            default:
                if (code >= KeyEvent.KEYCODE_2 && code <= KeyEvent.KEYCODE_9 && first && n > 0) jump(code - KeyEvent.KEYCODE_0);
                break; // остальное (OK, софт-клавиши, зелёная) — на отпускание
        }
        refresh();
        return true;
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        boolean mine = code == downCode;
        if (mine) downCode = -1;
        if (!mine || e.isCanceled()) return true;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                choose();
                break;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
            case KeyEvent.KEYCODE_CALL:
                togglePreview();
                break;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
                stopPreview();
                setResult(RESULT_CANCELED);
                finish();
                return true;
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
                return super.onKeyUp(code, e);
        }
        refresh();
        return true;
    }

    private void jump(int dgt) {
        int n = lv.items.size();
        String g = T9[dgt];
        for (int k = 1; k <= n; k++) {
            int i = (lv.sel + k) % n;
            String m = lv.items.get(i).main;
            char ch = 0;
            for (int j = 0; j < m.length(); j++) {
                char x = m.charAt(j);
                if (Character.isLetterOrDigit(x)) { ch = Character.toLowerCase(x); break; }
            }
            if (ch != 0 && (g.indexOf(ch) >= 0 || ch == (char) ('0' + dgt))) {
                lv.sel = i;
                return;
            }
        }
    }
}
