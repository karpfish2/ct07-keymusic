package io.github.keymusic;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Музыкальный плеер для кнопочного CT07.
 * Библиотека: ↑/↓, OK или → открыть/играть, ← назад, долгое OK — меню строки, цифры — переход по буквам (T9),
 * 0 или зелёная — «Сейчас играет». Плеер: OK пауза, ←/→ трек (удержание — перемотка), ↑/↓ громкость,
 * 1–9 переход на 10–90 %, 0 в начало, * перемешать, # повтор, зелёная — очередь.
 */
public final class MusicActivity extends Activity implements PlayerService.Listener {
    static final String A_PLAYER = "io.github.keymusic.PLAYER";

    // разделы
    private static final int C_NOW = 1, C_QUEUE = 2, C_ALL = 3, C_ARTISTS = 4, C_ALBUMS = 5, C_FOLDERS = 6,
            C_PLAYLISTS = 7, C_RECENT = 8;
    // уровни
    private static final int K_HOME = 0, K_GROUPS = 1, K_TRACKS = 2, K_QUEUE = 3;
    // панели
    private static final int S_MENU = 1, S_TRACK = 2, S_GROUP = 3, S_QUEUE = 4, S_CONFIRM = 5, S_INFO = 6,
            S_PICKPL = 7, S_RING = 8;
    // пункты меню
    private static final int M_PLAYALL = 1, M_SHUFFLEALL = 2, M_NEWPL = 3, M_QUEUE = 4, M_TRACK = 5,
            M_SHUFFLE = 10, M_REPEAT = 11, M_SLEEP = 12, M_EQ = 13, M_BASS = 14, M_REC = 15, M_COLOR = 16,
            M_THEME = 17, M_FONT = 18, M_EXIT = 30;
    // пункты меню трека / группы / очереди
    private static final int T_PLAY = 1, T_NEXT = 2, T_END = 3, T_ADDPL = 4, T_RMPL = 5, T_ARTIST = 6,
            T_ALBUM = 7, T_RING = 8, T_SHARE = 9, T_INFO = 10, T_DELETE = 11, T_SHUFFLE = 12, T_DELPL = 13,
            T_REMOVEQ = 14;
    private static final int CF_FILE = 1, CF_PLAYLIST = 2;
    private static final int IN_NEWPL = 1, IN_NEWPL_ADD = 2;

    private static final String[] T9 = {"", "", "абвгabc", "дежзёdef", "ийклghi", "мнопjkl", "рстуmno",
            "фхцчpqrs", "шщъыtuv", "ьэюяwxyz"};

    private MusicView view;
    private FrameLayout root;
    private Store st;
    private AudioManager audio;
    private final Handler h = new Handler();
    private HandlerThread worker;
    private Handler wh;

    private final ArrayList<MusicView.Level> stack = new ArrayList<>();
    private List<Track> all = new ArrayList<>(), recent = new ArrayList<>();
    private List<Track.Group> artists = new ArrayList<>(), albums = new ArrayList<>(),
            folders = new ArrayList<>(), playlists = new ArrayList<>();
    private boolean loaded, loadingNow, reloadAgain;
    private long pendingPlaylist = -1;

    private int downCode = -1;
    private boolean okMain, scrubbed, resumed, fromView;
    private int sleepIdx;

    private EditText edit;
    private int inputDown = -1, inputMode;
    private boolean inputCancel;
    private List<Track> inputTracks;

    private final ContentObserver mouseObserver = new ContentObserver(new Handler()) {
        @Override
        public void onChange(boolean self) {
            MouseMode.removeSelf(MusicActivity.this);
        }
    };

    private final Runnable reloadRun = new Runnable() {
        @Override
        public void run() {
            reload();
        }
    };

    /** Медиатека меняется пачками (сканер) — перечитываем не чаще раза в 1,5 с. */
    private final ContentObserver mediaObserver = new ContentObserver(new Handler()) {
        @Override
        public void onChange(boolean self) {
            h.removeCallbacks(reloadRun);
            h.postDelayed(reloadRun, 1500);
        }
    };

    private boolean ticking;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            ticking = false;
            refresh();
        }
    };

    private interface TracksCb {
        void run(List<Track> ts);
    }

    // ---------------- жизненный цикл ----------------

    @Override
    protected void onCreate(Bundle b) {
        MouseMode.removeSelf(this);
        super.onCreate(b);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        st = new Store(this);
        view = new MusicView(this);
        view.setFocusable(false); // все клавиши приходят в onKeyDown активити
        view.setFontScale(Store.FONT[st.font]);
        root = new FrameLayout(this);
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);
        root.addView(view);
        setContentView(root);
        worker = new HandlerThread("library");
        worker.start();
        wh = new Handler(worker.getLooper());
        applyTheme();

        MusicView.Level home = new MusicView.Level();
        home.kind = K_HOME;
        home.title = "Музыка";
        stack.add(home);
        view.level = home;
        view.loading = true;
        buildHome(home);

        PlayerService.ensure(this);
        if (hasStorage()) reload();
        else requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        handleIntent(i);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        MouseMode.removeSelf(this);
        getContentResolver().registerContentObserver(MouseMode.URI, false, mouseObserver);
        getContentResolver().registerContentObserver(Uri.parse("content://media/external/audio"), true, mediaObserver);
        PlayerService.ensure(this);
        PlayerService s = PlayerService.get();
        if (s != null) s.attach(this);
        else PlayerService.listener = this;
        onPlayerChanged(null);
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        getContentResolver().unregisterContentObserver(mouseObserver);
        getContentResolver().unregisterContentObserver(mediaObserver);
        h.removeCallbacks(tick);
        h.removeCallbacks(reloadRun);
        ticking = false;
        PlayerService s = PlayerService.get();
        if (s != null) s.attach(null);
        else PlayerService.listener = null;
    }

    @Override
    protected void onDestroy() {
        if (PlayerService.listener == this) PlayerService.listener = null;
        worker.quit();
        super.onDestroy();
    }

    private boolean hasStorage() {
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (hasStorage()) {
            reload();
        } else {
            view.loading = false;
            view.empty = "Нет доступа к памяти";
            refresh();
        }
    }

    private void applyTheme() {
        ThemeColors t = ThemeColors.from(ThemeColors.SEEDS[st.seed], st.dark);
        view.t = t;
        Window w = getWindow();
        w.setStatusBarColor(t.surface);
        w.setNavigationBarColor(t.surface);
        w.getDecorView().setSystemUiVisibility(st.dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        view.invalidate();
    }

    private void handleIntent(Intent i) {
        if (i == null) return;
        String a = i.getAction();
        if (A_PLAYER.equals(a) || "com.android.music.PLAYBACK_VIEWER".equals(a)) {
            closeInput();
            view.sheet = null;
            openPlayer();
            return;
        }
        if (!Intent.ACTION_VIEW.equals(a)) return;
        String type = i.getType();
        if ("vnd.android.cursor.dir/playlist".equals(type)) {
            pendingPlaylist = playlistExtra(i);
            if (loaded) openPendingPlaylist();
            return;
        }
        final Uri u = i.getData();
        if (u == null) return;
        final String mime = type;
        fromView = true;
        closeInput();
        view.sheet = null;
        openPlayer();
        wh.post(new Runnable() {
            @Override
            public void run() {
                final Track t = Library.fromUri(MusicActivity.this, u, mime);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        PlayerService.playQueue(MusicActivity.this, Collections.singletonList(t), 0);
                        refresh();
                    }
                });
            }
        });
    }

    /** FM-радио кладёт id плейлиста в extra «playlist» то числом, то строкой. */
    private static long playlistExtra(Intent i) {
        Bundle b = i.getExtras();
        Object o = b != null ? b.get("playlist") : null;
        try {
            if (o instanceof Number) return ((Number) o).longValue();
            if (o instanceof String) return Long.parseLong((String) o);
        } catch (Exception ignored) {
        }
        Uri u = i.getData();
        if (u != null) {
            try { return Long.parseLong(u.getLastPathSegment()); } catch (Exception ignored) { }
        }
        return -1;
    }

    private void openPendingPlaylist() {
        long id = pendingPlaylist;
        pendingPlaylist = -1;
        if (id < 0) return;
        for (Track.Group g : playlists) {
            if (g.playlistId == id) {
                while (stack.size() > 1) stack.remove(stack.size() - 1);
                openGroup(C_PLAYLISTS, g);
                refresh();
                return;
            }
        }
        view.showSnack("Плейлист не найден");
    }

    // ---------------- медиатека ----------------

    private void reload() {
        if (!hasStorage()) return;
        if (loadingNow) {
            reloadAgain = true;
            return;
        }
        loadingNow = true;
        final boolean rec = st.showRec;
        wh.post(new Runnable() {
            @Override
            public void run() {
                final List<Track> a = Library.load(MusicActivity.this, rec);
                final List<Track.Group> ar = Library.artists(a), al = Library.albums(a), fo = Library.folders(a);
                final List<Track.Group> pl = Library.playlists(MusicActivity.this);
                final List<Track> rc = Library.recent(a);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        all = a;
                        artists = ar;
                        albums = al;
                        folders = fo;
                        playlists = pl;
                        recent = rc;
                        loaded = true;
                        loadingNow = false;
                        view.loading = false;
                        refreshLevels();
                        if (pendingPlaylist >= 0) openPendingPlaylist();
                        if (reloadAgain) {
                            reloadAgain = false;
                            reload();
                        }
                        refresh();
                    }
                });
            }
        });
    }

    private MusicView.Level top() {
        return stack.get(stack.size() - 1);
    }

    private void push(MusicView.Level lv) {
        stack.add(lv);
        view.level = lv;
        view.screen = MusicView.LIST;
    }

    private static MusicView.Item item(int id, String main, String sub, String right) {
        MusicView.Item it = new MusicView.Item();
        it.id = id;
        it.main = main;
        it.sub = sub;
        it.right = right;
        return it;
    }

    private void buildHome(MusicView.Level lv) {
        Object key = selKey(lv);
        lv.items.clear();
        PlayerService s = PlayerService.get();
        Track c = s != null ? s.current() : null;
        if (c != null) {
            lv.items.add(item(C_NOW, "Сейчас играет", c.title + " — " + c.artistOr(), null));
            lv.items.add(item(C_QUEUE, "Очередь", null, String.valueOf(s.queue.size())));
        }
        lv.items.add(item(C_ALL, "Все треки", null, loaded ? String.valueOf(all.size()) : null));
        lv.items.add(item(C_ARTISTS, "Исполнители", null, loaded ? String.valueOf(artists.size()) : null));
        lv.items.add(item(C_ALBUMS, "Альбомы", null, loaded ? String.valueOf(albums.size()) : null));
        lv.items.add(item(C_FOLDERS, "Папки", null, loaded ? String.valueOf(folders.size()) : null));
        lv.items.add(item(C_PLAYLISTS, "Плейлисты", null, loaded ? String.valueOf(playlists.size()) : null));
        lv.items.add(item(C_RECENT, "Недавно добавленные", null, loaded ? String.valueOf(recent.size()) : null));
        restoreSel(lv, key);
    }

    private static String catTitle(int cat) {
        switch (cat) {
            case C_ALL: return "Все треки";
            case C_ARTISTS: return "Исполнители";
            case C_ALBUMS: return "Альбомы";
            case C_FOLDERS: return "Папки";
            case C_PLAYLISTS: return "Плейлисты";
            case C_RECENT: return "Недавно добавленные";
            case C_QUEUE: return "Очередь";
        }
        return "";
    }

    private List<Track.Group> groupsOf(int cat) {
        switch (cat) {
            case C_ARTISTS: return artists;
            case C_ALBUMS: return albums;
            case C_FOLDERS: return folders;
            case C_PLAYLISTS: return playlists;
        }
        return Collections.emptyList();
    }

    private static String emptyText(int cat) {
        switch (cat) {
            case C_PLAYLISTS: return "Плейлистов нет";
            case C_QUEUE: return "Очередь пуста";
        }
        return "Музыки нет";
    }

    private void fillGroups(MusicView.Level lv) {
        lv.items.clear();
        for (Track.Group g : groupsOf(lv.cat)) {
            MusicView.Item it = item(0, g.name, g.sub, lv.cat == C_ALBUMS || lv.cat == C_FOLDERS
                    ? String.valueOf(g.count) : null);
            it.group = g;
            lv.items.add(it);
        }
    }

    private void fillTracks(MusicView.Level lv, List<Track> ts) {
        lv.items.clear();
        for (Track t : ts) {
            MusicView.Item it = item(0, t.title, lv.cat == C_ARTISTS ? t.albumOr() : t.artistOr(),
                    t.dur > 0 ? Library.time(t.dur) : null);
            it.track = t;
            lv.items.add(it);
        }
    }

    private void fillLevelTracks(MusicView.Level lv) {
        switch (lv.cat) {
            case C_ALL: fillTracks(lv, all); return;
            case C_RECENT: fillTracks(lv, recent); return;
            case C_PLAYLISTS: loadPlaylist(lv); return;
        }
        Track.Group g = null;
        for (Track.Group x : groupsOf(lv.cat)) {
            if (x.key.equals(lv.group.key)) { g = x; break; }
        }
        if (g != null) lv.group = g;
        fillTracks(lv, g != null ? g.tracks : Collections.<Track>emptyList());
    }

    private void loadPlaylist(final MusicView.Level lv) {
        final long id = lv.group.playlistId;
        wh.post(new Runnable() {
            @Override
            public void run() {
                final List<Track> ts = Library.playlistTracks(MusicActivity.this, id);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        Object key = selKey(lv);
                        lv.group.tracks = ts;
                        fillTracks(lv, ts);
                        restoreSel(lv, key);
                        refresh();
                    }
                });
            }
        });
    }

    private void fillQueue(MusicView.Level lv) {
        lv.items.clear();
        PlayerService s = PlayerService.get();
        if (s == null) return;
        for (int k = 0; k < s.queue.size(); k++) {
            Track t = s.queue.get(k);
            MusicView.Item it = item(k, t.title, t.artistOr(), t.dur > 0 ? Library.time(t.dur) : null);
            if (k == s.index()) it.track = t; // отметка играющего — только у текущей позиции
            lv.items.add(it);
        }
    }

    /** Ключ выделенной строки, чтобы после перечитывания остаться на ней. */
    private static Object selKey(MusicView.Level lv) {
        if (lv.items.isEmpty() || lv.sel >= lv.items.size()) return null;
        MusicView.Item it = lv.items.get(lv.sel);
        if (lv.kind == K_QUEUE) return null;
        if (it.track != null) return it.track.id;
        if (it.group != null) return it.group.key;
        return it.id;
    }

    private static void restoreSel(MusicView.Level lv, Object key) {
        if (key != null) {
            for (int k = 0; k < lv.items.size(); k++) {
                MusicView.Item it = lv.items.get(k);
                Object x = it.track != null ? (Object) it.track.id : it.group != null ? it.group.key : (Object) it.id;
                if (key.equals(x)) { lv.sel = k; return; }
            }
        }
        lv.sel = Math.max(0, Math.min(lv.sel, lv.items.size() - 1));
    }

    private void refreshLevels() {
        for (MusicView.Level lv : stack) {
            Object key = selKey(lv);
            switch (lv.kind) {
                case K_HOME: buildHome(lv); continue;
                case K_GROUPS: fillGroups(lv); break;
                case K_TRACKS:
                    if (lv.cat == C_PLAYLISTS) { loadPlaylist(lv); continue; }
                    fillLevelTracks(lv);
                    break;
                case K_QUEUE: fillQueue(lv); break;
            }
            restoreSel(lv, key);
        }
    }

    private List<Track> tracksOf(MusicView.Level lv) {
        List<Track> out = new ArrayList<>();
        for (MusicView.Item it : lv.items) if (it.track != null) out.add(it.track);
        return out;
    }

    // ---------------- переходы ----------------

    private void openCat(int cat) {
        if (cat == C_NOW) {
            openPlayer();
            return;
        }
        MusicView.Level lv = new MusicView.Level();
        lv.cat = cat;
        lv.title = catTitle(cat);
        if (cat == C_QUEUE) {
            lv.kind = K_QUEUE;
            fillQueue(lv);
            PlayerService s = PlayerService.get();
            if (s != null) lv.sel = Math.max(0, s.index());
        } else if (cat == C_ALL || cat == C_RECENT) {
            lv.kind = K_TRACKS;
            fillLevelTracks(lv);
        } else {
            lv.kind = K_GROUPS;
            fillGroups(lv);
        }
        view.empty = emptyText(cat);
        push(lv);
    }

    private void openGroup(int cat, Track.Group g) {
        MusicView.Level lv = new MusicView.Level();
        lv.kind = K_TRACKS;
        lv.cat = cat;
        lv.group = g;
        lv.title = g.name;
        if (cat == C_PLAYLISTS) loadPlaylist(lv);
        else fillTracks(lv, g.tracks);
        view.empty = cat == C_PLAYLISTS ? "Плейлист пуст" : "Музыки нет";
        push(lv);
    }

    private void openQueue() {
        view.screen = MusicView.LIST;
        if (top().kind == K_QUEUE) {
            fillQueue(top());
            return;
        }
        openCat(C_QUEUE);
    }

    private void openItem() {
        MusicView.Level lv = top();
        if (lv.items.isEmpty()) return;
        MusicView.Item it = lv.items.get(lv.sel);
        switch (lv.kind) {
            case K_HOME: openCat(it.id); break;
            case K_GROUPS: openGroup(lv.cat, it.group); break;
            case K_TRACKS: playFrom(lv, lv.sel); break;
            case K_QUEUE: {
                PlayerService s = PlayerService.get();
                if (s != null) {
                    s.jumpTo(it.id);
                    openPlayer();
                }
                break;
            }
        }
    }

    private void playFrom(MusicView.Level lv, int idx) {
        List<Track> ts = tracksOf(lv);
        if (ts.isEmpty()) return;
        PlayerService.playQueue(this, ts, Math.max(0, Math.min(ts.size() - 1, idx)));
        openPlayer();
    }

    private void playAll(List<Track> ts, boolean shuffle) {
        if (ts.isEmpty()) return;
        st.shuffle = shuffle;
        st.saveModes();
        PlayerService s = PlayerService.get();
        if (s != null && s.shuffled() != shuffle) s.setShuffle(shuffle);
        PlayerService.playQueue(this, ts, shuffle ? new Random().nextInt(ts.size()) : 0);
        openPlayer();
    }

    private void openPlayer() {
        view.screen = MusicView.PLAYER;
        view.scrub = -1;
        kick();
    }

    private void goHome() {
        while (stack.size() > 1) stack.remove(stack.size() - 1);
        view.level = top();
        buildHome(top());
    }

    private void back() {
        if (view.sheet != null) {
            view.sheet = null;
            return;
        }
        if (view.screen == MusicView.PLAYER) {
            view.screen = MusicView.LIST;
            if (fromView) { // открыли файл из другого приложения — вернуться туда
                fromView = false;
                moveTaskToBack(true);
            }
            if (top().kind == K_HOME) buildHome(top());
            return;
        }
        if (stack.size() > 1) {
            stack.remove(stack.size() - 1);
            view.level = top();
            if (top().kind == K_HOME) buildHome(top());
        } else {
            finish(); // музыка играет дальше в сервисе
        }
    }

    // ---------------- состояние экрана ----------------

    @Override
    public void onPlayerChanged(String message) {
        if (message != null) view.showSnack(message);
        MusicView.Level lv = top();
        if (lv.kind == K_HOME) buildHome(lv);
        else if (lv.kind == K_QUEUE) {
            int sel = lv.sel;
            fillQueue(lv);
            lv.sel = Math.max(0, Math.min(sel, lv.items.size() - 1));
        }
        kick();
    }

    private void kick() {
        h.removeCallbacks(tick);
        ticking = false;
        refresh();
    }

    private String modes(PlayerService s) {
        StringBuilder sb = new StringBuilder();
        if (s.shuffled()) sb.append("Перемешано");
        if (s.repeat() == PlayerService.REPEAT_ALL) sb.append(sb.length() > 0 ? "  ·  " : "").append("Повтор");
        if (s.repeat() == PlayerService.REPEAT_ONE) sb.append(sb.length() > 0 ? "  ·  " : "").append("Повтор трека");
        int sl = s.sleepLeft();
        if (sl > 0) sb.append(sb.length() > 0 ? "  ·  " : "").append("Сон ").append(sl).append(" мин");
        return sb.toString();
    }

    private void refresh() {
        MusicView v = view;
        PlayerService s = PlayerService.get();
        Track c = s != null ? s.current() : null;
        v.playingTrack = c;
        v.playing = s != null && s.isPlaying();
        if (v.screen == MusicView.PLAYER) {
            v.cur = c;
            if (c != null) {
                v.pos = s.position();
                v.dur = s.duration();
                v.queuePos = s.queue.size() > 1 ? (s.index() + 1) + "/" + s.queue.size() : null;
                v.art = s.art();
                v.modes = modes(s);
            } else {
                v.queuePos = null;
                v.art = null;
                v.modes = "";
            }
            v.softLeft = "Меню";
            v.softCenter = c == null ? "" : v.playing ? "Пауза" : "Играть";
            v.softRight = "Назад";
        } else {
            MusicView.Level lv = top();
            v.level = lv;
            if (lv.kind == K_QUEUE) v.empty = "Очередь пуста";
            else if (lv.kind == K_TRACKS && lv.cat == C_PLAYLISTS) v.empty = "Плейлист пуст";
            else if (lv.kind != K_HOME) v.empty = emptyText(lv.cat);
            v.softLeft = "Меню";
            v.softCenter = lv.items.isEmpty() ? "" : lv.kind == K_TRACKS || lv.kind == K_QUEUE ? "Играть" : "Открыть";
            v.softRight = stack.size() > 1 ? "Назад" : "Выход";
        }
        v.invalidate();
        if (v.screen == MusicView.PLAYER && v.playing && resumed && !ticking) {
            ticking = true;
            h.postDelayed(tick, 500);
        }
    }

    // ---------------- клавиши ----------------

    private static boolean isDigit(int code) {
        return code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9;
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        boolean first = e.getRepeatCount() == 0;
        if (first) { downCode = code; okMain = false; }
        boolean handled;
        if (view.sheet != null) handled = sheetKeyDown(code, e);
        else if (view.screen == MusicView.PLAYER) handled = playerKeyDown(code, e);
        else handled = listKeyDown(code, e);
        if (handled) refresh();
        return handled || super.onKeyDown(code, e);
    }

    private boolean commonDown(int code, KeyEvent e) {
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
            case KeyEvent.KEYCODE_DEL:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
            case KeyEvent.KEYCODE_CALL:
                if (e.getRepeatCount() == 0) e.startTracking();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (e.getRepeatCount() == 0) { okMain = true; e.startTracking(); }
                return true;
        }
        return isDigit(code) || code == KeyEvent.KEYCODE_STAR || code == KeyEvent.KEYCODE_POUND;
    }

    private boolean listKeyDown(int code, KeyEvent e) {
        MusicView.Level lv = top();
        int n = lv.items.size();
        boolean first = e.getRepeatCount() == 0;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (n > 0) lv.sel = first ? (lv.sel + n - 1) % n : Math.max(0, lv.sel - 1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (n > 0) lv.sel = first ? (lv.sel + 1) % n : Math.min(n - 1, lv.sel + 1);
                return true;
            case KeyEvent.KEYCODE_STAR:
                if (n > 0) lv.sel = Math.max(0, lv.sel - view.pageRows());
                return true;
            case KeyEvent.KEYCODE_POUND:
                if (n > 0) lv.sel = Math.min(n - 1, lv.sel + view.pageRows());
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (first && stack.size() > 1) back();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (first && n > 0 && (lv.kind == K_HOME || lv.kind == K_GROUPS)) openItem();
                return true;
        }
        if (isDigit(code)) {
            if (!first) return true;
            int dgt = code - KeyEvent.KEYCODE_0;
            if (lv.kind == K_HOME) {
                if (dgt == 0) openPlayer();
                else if (dgt - 1 < n) { lv.sel = dgt - 1; openItem(); }
            } else if (dgt == 0) {
                openPlayer();
            } else if (dgt == 1) {
                goHome();
            } else {
                t9Jump(lv, dgt);
            }
            return true;
        }
        return commonDown(code, e);
    }

    /** Цифра — к следующей строке на одну из её букв (2 = АБВГ/ABC, 3 = ДЕЖЗ/DEF…). */
    private static void t9Jump(MusicView.Level lv, int dgt) {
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

    private boolean playerKeyDown(int code, KeyEvent e) {
        boolean first = e.getRepeatCount() == 0;
        PlayerService s = PlayerService.get();
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT: {
                if (first) {
                    scrubbed = false;
                    view.scrub = -1;
                    return true;
                }
                if (s == null || s.current() == null) return true;
                long dur = s.duration();
                if (view.scrub < 0) view.scrub = s.position();
                long step = e.getRepeatCount() > 20 ? 15000 : e.getRepeatCount() > 8 ? 6000 : 2000;
                view.scrub += code == KeyEvent.KEYCODE_DPAD_RIGHT ? step : -step;
                view.scrub = Math.max(0, dur > 0 ? Math.min(dur, view.scrub) : view.scrub);
                scrubbed = true;
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN: {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, code == KeyEvent.KEYCODE_DPAD_UP
                        ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, 0);
                view.showSnack("Громкость " + audio.getStreamVolume(AudioManager.STREAM_MUSIC) + " из "
                        + audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                return true;
            }
            case KeyEvent.KEYCODE_STAR:
                if (first && s != null && s.current() != null) {
                    s.setShuffle(!s.shuffled());
                    view.showSnack(s.shuffled() ? "Перемешано" : "По порядку");
                }
                return true;
            case KeyEvent.KEYCODE_POUND:
                if (first && s != null) {
                    s.setRepeat((s.repeat() + 1) % Store.REPEAT.length);
                    view.showSnack("Повтор: " + Store.REPEAT[s.repeat()].toLowerCase());
                }
                return true;
        }
        if (isDigit(code)) {
            if (first && s != null && s.current() != null) {
                long dur = s.duration();
                int dgt = code - KeyEvent.KEYCODE_0;
                if (dgt == 0) s.seekTo(0);
                else if (dur > 0) s.seekTo(dur * dgt / 10);
            }
            return true;
        }
        return commonDown(code, e);
    }

    @Override
    public boolean onKeyLongPress(int code, KeyEvent e) {
        if (view.sheet == null && okMain && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
            okMain = false; // долгое OK — меню строки, отпускание уже не «играть»
            if (view.screen == MusicView.PLAYER) {
                PlayerService s = PlayerService.get();
                if (s != null && s.current() != null) openTrackMenu(s.current(), true);
            } else {
                openRowMenu();
            }
            refresh();
        }
        return true;
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        boolean mine = code == downCode; // нажатие началось у нас, а не в другом окне
        if (mine) downCode = -1;
        boolean longPress = e.isCanceled() || (e.getFlags() & KeyEvent.FLAG_CANCELED_LONG_PRESS) != 0;
        boolean act = mine && !longPress;
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
            case KeyEvent.KEYCODE_DEL:
                if (act) back();
                break;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
                if (act) left();
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (act && okMain && view.sheet == null) ok();
                okMain = false;
                break;
            case KeyEvent.KEYCODE_CALL:
                if (act && view.sheet == null) green();
                break; // иначе PhoneWindow откроет звонилку
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (view.screen == MusicView.PLAYER && view.sheet == null && mine) {
                    PlayerService s = PlayerService.get();
                    if (s != null) {
                        if (scrubbed && view.scrub >= 0) s.seekTo(view.scrub);
                        else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) s.next(true);
                        else s.prev();
                    }
                    view.scrub = -1;
                    scrubbed = false;
                    break;
                }
                return super.onKeyUp(code, e);
            default:
                return super.onKeyUp(code, e);
        }
        refresh();
        return true;
    }

    private void ok() {
        if (view.screen == MusicView.PLAYER) {
            PlayerService s = PlayerService.get();
            if (s != null && s.current() != null) s.toggle();
        } else {
            openItem();
        }
    }

    private void green() {
        if (view.screen == MusicView.PLAYER) openQueue();
        else openPlayer();
    }

    private void left() {
        if (view.sheet != null) {
            view.sheet = null;
            return;
        }
        openMenu(-1);
    }

    // ---------------- панели ----------------

    private MusicView.Sheet sheet(int kind, String title, List<Integer> ids, List<String> names) {
        MusicView.Sheet s = new MusicView.Sheet();
        s.kind = kind;
        s.title = title;
        int n = ids.size();
        s.ids = new int[n];
        s.main = new String[n];
        for (int k = 0; k < n; k++) {
            s.ids[k] = ids.get(k);
            s.main[k] = names.get(k);
        }
        return s;
    }

    private void openMenu(int selId) {
        PlayerService s = PlayerService.get();
        List<Integer> ids = new ArrayList<>();
        boolean player = view.screen == MusicView.PLAYER;
        MusicView.Level lv = top();
        if (player) {
            if (s != null && s.current() != null) {
                ids.add(M_TRACK);
                ids.add(M_QUEUE);
                ids.add(M_SHUFFLE);
                ids.add(M_REPEAT);
            }
        } else {
            if (lv.kind == K_TRACKS && !lv.items.isEmpty()) {
                ids.add(M_PLAYALL);
                ids.add(M_SHUFFLEALL);
            }
            if (lv.kind == K_GROUPS && lv.cat == C_PLAYLISTS) ids.add(M_NEWPL);
        }
        ids.add(M_SLEEP);
        ids.add(M_EQ);
        ids.add(M_BASS);
        if (!player) ids.add(M_REC);
        ids.add(M_COLOR);
        ids.add(M_THEME);
        ids.add(M_FONT);
        ids.add(M_EXIT);
        String[] eqNames = s != null ? s.eqNames() : null;
        if (s == null || s.sleepLeft() == 0) sleepIdx = 0;
        MusicView.Sheet sh = new MusicView.Sheet();
        sh.kind = S_MENU;
        sh.title = player ? "Плеер" : "Меню";
        int n = ids.size();
        sh.ids = new int[n];
        sh.main = new String[n];
        sh.value = new String[n];
        sh.adjust = new boolean[n];
        for (int k = 0; k < n; k++) {
            int id = ids.get(k);
            sh.ids[k] = id;
            if (id == selId) sh.sel = k;
            switch (id) {
                case M_PLAYALL: sh.main[k] = "Играть все"; break;
                case M_SHUFFLEALL: sh.main[k] = "Перемешать все"; break;
                case M_NEWPL: sh.main[k] = "Новый плейлист"; break;
                case M_TRACK: sh.main[k] = "Этот трек…"; break;
                case M_QUEUE: sh.main[k] = "Очередь"; sh.value[k] = String.valueOf(s.queue.size()); break;
                case M_SHUFFLE: sh.main[k] = "Перемешать"; sh.value[k] = s.shuffled() ? "Вкл" : "Выкл"; break;
                case M_REPEAT: sh.main[k] = "Повтор"; sh.value[k] = Store.REPEAT[s.repeat()]; break;
                case M_SLEEP:
                    sh.main[k] = "Таймер сна";
                    sh.value[k] = s != null && s.sleepLeft() > 0 ? s.sleepLeft() + " мин" : "Выкл";
                    break;
                case M_EQ:
                    sh.main[k] = "Эквалайзер";
                    sh.value[k] = eqNames == null ? "Нет" : eqNames[Math.min(st.eq, eqNames.length - 1)];
                    break;
                case M_BASS:
                    sh.main[k] = "Басы";
                    sh.value[k] = s != null && s.hasBass() ? Store.BASS[st.bass] : "Нет";
                    break;
                case M_REC: sh.main[k] = "Записи диктофона"; sh.value[k] = st.showRec ? "Показывать" : "Скрывать"; break;
                case M_COLOR: sh.main[k] = "Цвет"; sh.value[k] = ThemeColors.SEED_NAMES[st.seed]; break;
                case M_THEME: sh.main[k] = "Тема"; sh.value[k] = st.dark ? "Тёмная" : "Светлая"; break;
                case M_FONT: sh.main[k] = "Шрифт"; sh.value[k] = Math.round(Store.FONT[st.font] * 100) + " %"; break;
                case M_EXIT: sh.main[k] = "Выход"; sh.value[k] = "стоп"; break;
            }
            sh.adjust[k] = id >= M_SHUFFLE && id <= M_FONT;
        }
        view.sheet = sh;
    }

    private void adjust(int id, int dir) {
        PlayerService s = PlayerService.get();
        switch (id) {
            case M_SHUFFLE:
                if (s != null) s.setShuffle(!s.shuffled());
                break;
            case M_REPEAT:
                if (s != null) s.setRepeat((s.repeat() + dir + Store.REPEAT.length) % Store.REPEAT.length);
                break;
            case M_SLEEP:
                if (s == null) return;
                sleepIdx = (sleepIdx + dir + Store.SLEEP.length) % Store.SLEEP.length;
                s.setSleep(Store.SLEEP[sleepIdx]);
                break;
            case M_EQ: {
                String[] names = s != null ? s.eqNames() : null;
                if (names == null) return;
                st.eq = (Math.min(st.eq, names.length - 1) + dir + names.length) % names.length;
                s.applyEffects(st.eq, st.bass);
                break;
            }
            case M_BASS:
                if (s == null || !s.hasBass()) return;
                st.bass = (st.bass + dir + Store.BASS.length) % Store.BASS.length;
                s.applyEffects(st.eq, st.bass);
                break;
            case M_REC:
                st.showRec = !st.showRec;
                st.save();
                reload();
                break;
            case M_COLOR:
                st.seed = (st.seed + dir + ThemeColors.SEEDS.length) % ThemeColors.SEEDS.length;
                applyTheme();
                break;
            case M_THEME:
                st.dark = !st.dark;
                applyTheme();
                break;
            case M_FONT:
                st.font = Math.max(0, Math.min(Store.FONT.length - 1, st.font + dir));
                view.setFontScale(Store.FONT[st.font]);
                break;
            default:
                return;
        }
        st.save();
        openMenu(id);
    }

    /** Долгое OK на строке списка. */
    private void openRowMenu() {
        MusicView.Level lv = top();
        if (lv.items.isEmpty()) return;
        MusicView.Item it = lv.items.get(lv.sel);
        if (lv.kind == K_QUEUE) {
            List<Integer> ids = new ArrayList<>();
            List<String> names = new ArrayList<>();
            ids.add(T_PLAY); names.add("Играть");
            ids.add(T_REMOVEQ); names.add("Убрать из очереди");
            MusicView.Sheet s = sheet(S_QUEUE, it.main, ids, names);
            s.arg = it.id;
            view.sheet = s;
        } else if (it.track != null) {
            openTrackMenu(it.track, false);
        } else if (it.group != null) {
            openGroupMenu(it.group, lv.cat);
        }
    }

    private void openTrackMenu(Track t, boolean fromPlayer) {
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        boolean lib = t.id >= 0;
        MusicView.Level lv = top();
        if (!fromPlayer) { ids.add(T_PLAY); names.add("Играть"); }
        if (!fromPlayer) { ids.add(T_NEXT); names.add("Играть следующим"); }
        if (!fromPlayer) { ids.add(T_END); names.add("В конец очереди"); }
        if (lib) { ids.add(T_ADDPL); names.add("В плейлист…"); }
        if (lib && !fromPlayer && lv.kind == K_TRACKS && lv.cat == C_PLAYLISTS) {
            ids.add(T_RMPL); names.add("Убрать из плейлиста");
        }
        if (lib && !(lv.kind == K_TRACKS && lv.cat == C_ARTISTS && !fromPlayer)) { ids.add(T_ARTIST); names.add("Исполнитель"); }
        if (lib && !(lv.kind == K_TRACKS && lv.cat == C_ALBUMS && !fromPlayer)) { ids.add(T_ALBUM); names.add("Альбом"); }
        if (lib) { ids.add(T_RING); names.add("Сделать рингтоном…"); }
        ids.add(T_SHARE); names.add("Отправить");
        ids.add(T_INFO); names.add("Сведения");
        if (lib && t.path != null) { ids.add(T_DELETE); names.add("Удалить файл"); }
        MusicView.Sheet s = sheet(S_TRACK, t.title, ids, names);
        s.arg = t;
        view.sheet = s;
    }

    private void openGroupMenu(Track.Group g, int cat) {
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add(T_PLAY); names.add("Играть");
        ids.add(T_SHUFFLE); names.add("Перемешать");
        ids.add(T_NEXT); names.add("Играть следующими");
        ids.add(T_END); names.add("В конец очереди");
        if (cat != C_PLAYLISTS) { ids.add(T_ADDPL); names.add("В плейлист…"); }
        if (cat == C_PLAYLISTS) { ids.add(T_DELPL); names.add("Удалить плейлист"); }
        MusicView.Sheet s = sheet(S_GROUP, g.name, ids, names);
        s.arg = g;
        view.sheet = s;
    }

    private void openConfirm(int what, Object arg, String title) {
        MusicView.Sheet s = new MusicView.Sheet();
        s.kind = S_CONFIRM;
        s.title = title;
        s.main = new String[]{"Удалить", "Отмена"};
        s.ids = new int[]{what, 0};
        s.sel = 1;
        s.arg = arg;
        view.sheet = s;
    }

    private void openPickPlaylist(List<Track> ts) {
        List<Integer> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add(-1); names.add("Новый плейлист…");
        for (int k = 0; k < playlists.size(); k++) {
            ids.add(k);
            names.add(playlists.get(k).name);
        }
        MusicView.Sheet s = sheet(S_PICKPL, "В плейлист", ids, names);
        s.arg = ts;
        s.sel = playlists.isEmpty() ? 0 : 1;
        view.sheet = s;
    }

    private void openRing(Track t) {
        MusicView.Sheet s = new MusicView.Sheet();
        s.kind = S_RING;
        s.title = "Сделать рингтоном";
        s.main = new String[]{"Мелодия звонка", "Уведомления", "Будильник"};
        s.ids = new int[]{RingtoneManager.TYPE_RINGTONE, RingtoneManager.TYPE_NOTIFICATION, RingtoneManager.TYPE_ALARM};
        s.arg = t;
        view.sheet = s;
    }

    private void openInfo(Track t) {
        MusicView.Sheet s = new MusicView.Sheet();
        s.kind = S_INFO;
        s.info = true;
        s.title = t.title;
        long size = t.path != null ? new File(t.path).length() : 0;
        String dir = t.dir();
        s.main = new String[]{"Исполнитель", "Альбом", "Длительность", "Формат", "Размер", "Папка"};
        s.value = new String[]{t.artistOr(), t.albumOr(), t.dur > 0 ? Library.time(t.dur) : "—",
                t.ext().isEmpty() ? "—" : t.ext(), size > 0 ? Library.size(size) : "—",
                dir != null ? Library.shortDir(dir) : t.uri != null ? Uri.parse(t.uri).getHost() + "" : "—"};
        view.sheet = s;
    }

    private boolean sheetKeyDown(int code, KeyEvent e) {
        MusicView.Sheet s = view.sheet;
        int n = s.size();
        boolean first = e.getRepeatCount() == 0;
        if (s.info) {
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                if (first) view.sheet = null; // okMain не ставим, чтобы отпускание OK не сработало в списке
                return true;
            }
            return commonDown(code, e) || true;
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (n > 0) s.sel = (s.sel + (code == KeyEvent.KEYCODE_DPAD_UP ? n - 1 : 1)) % n;
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (s.kind == S_MENU && first && s.adjust[s.sel])
                    adjust(s.ids[s.sel], code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (first && n > 0) select(s);
                return true;
        }
        if (isDigit(code) && first && code != KeyEvent.KEYCODE_0 && code - KeyEvent.KEYCODE_1 < n) {
            s.sel = code - KeyEvent.KEYCODE_1; // цифра = номер пункта
            select(s);
            return true;
        }
        return commonDown(code, e) || true;
    }

    @SuppressWarnings("unchecked")
    private void select(MusicView.Sheet s) {
        int id = s.ids[s.sel];
        switch (s.kind) {
            case S_MENU: selectMenu(id); break;
            case S_TRACK: view.sheet = null; trackAction(id, (Track) s.arg); break;
            case S_GROUP: view.sheet = null; groupAction(id, (Track.Group) s.arg); break;
            case S_QUEUE: {
                view.sheet = null;
                PlayerService ps = PlayerService.get();
                if (ps == null) break;
                int qi = (Integer) s.arg;
                if (id == T_PLAY) { ps.jumpTo(qi); openPlayer(); }
                else ps.removeAt(qi);
                break;
            }
            case S_CONFIRM:
                view.sheet = null;
                if (id == CF_FILE) deleteTrack((Track) s.arg);
                else if (id == CF_PLAYLIST) deletePlaylist((Track.Group) s.arg);
                break;
            case S_PICKPL: {
                view.sheet = null;
                List<Track> ts = (List<Track>) s.arg;
                if (id < 0) openInput(IN_NEWPL_ADD, ts);
                else addToPlaylist(playlists.get(id), ts);
                break;
            }
            case S_RING:
                view.sheet = null;
                setRingtone((Track) s.arg, id);
                break;
        }
    }

    private void selectMenu(int id) {
        MusicView.Level lv = top();
        PlayerService s = PlayerService.get();
        switch (id) {
            case M_PLAYALL: view.sheet = null; playAll(tracksOf(lv), false); break;
            case M_SHUFFLEALL: view.sheet = null; playAll(tracksOf(lv), true); break;
            case M_NEWPL: view.sheet = null; openInput(IN_NEWPL, null); break;
            case M_QUEUE: view.sheet = null; openQueue(); break;
            case M_TRACK: view.sheet = null; if (s != null && s.current() != null) openTrackMenu(s.current(), true); break;
            case M_EXIT:
                view.sheet = null;
                if (s != null) s.quit();
                finish();
                break;
            default: adjust(id, 1);
        }
    }

    private void withTracks(final Track.Group g, final TracksCb cb) {
        if (g.tracks != null) {
            cb.run(g.tracks);
            return;
        }
        wh.post(new Runnable() {
            @Override
            public void run() {
                final List<Track> ts = Library.playlistTracks(MusicActivity.this, g.playlistId);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        g.tracks = ts;
                        cb.run(ts);
                        refresh();
                    }
                });
            }
        });
    }

    private void enqueue(List<Track> ts, boolean next) {
        if (ts.isEmpty()) return;
        PlayerService s = PlayerService.get();
        if (s == null || s.queue.isEmpty()) {
            PlayerService.playQueue(this, ts, 0);
            view.showSnack("Играет");
            return;
        }
        if (next) s.addNext(ts);
        else s.addEnd(ts);
        view.showSnack(next ? "Будет следующим" : "Добавлено в очередь");
    }

    private void trackAction(int id, Track t) {
        MusicView.Level lv = top();
        List<Track> one = Collections.singletonList(t);
        switch (id) {
            case T_PLAY: playFrom(lv, lv.sel); break;
            case T_NEXT: enqueue(one, true); break;
            case T_END: enqueue(one, false); break;
            case T_ADDPL: openPickPlaylist(one); break;
            case T_RMPL: removeFromPlaylist(lv, t); break;
            case T_ARTIST: openGroupByKey(C_ARTISTS, "a:" + t.artistOr().toLowerCase(java.util.Locale.ROOT)); break;
            case T_ALBUM: openGroupByKey(C_ALBUMS, "b:" + t.albumId + ":" + t.albumOr()); break;
            case T_RING: openRing(t); break;
            case T_SHARE: share(t); break;
            case T_INFO: openInfo(t); break;
            case T_DELETE: openConfirm(CF_FILE, t, "Удалить файл?"); break;
        }
    }

    private void groupAction(final int id, final Track.Group g) {
        if (id == T_DELPL) {
            openConfirm(CF_PLAYLIST, g, "Удалить плейлист?");
            return;
        }
        withTracks(g, new TracksCb() {
            @Override
            public void run(List<Track> ts) {
                if (ts.isEmpty()) {
                    view.showSnack("Пусто");
                    return;
                }
                switch (id) {
                    case T_PLAY: playAll(ts, false); break;
                    case T_SHUFFLE: playAll(ts, true); break;
                    case T_NEXT: enqueue(ts, true); break;
                    case T_END: enqueue(ts, false); break;
                    case T_ADDPL: openPickPlaylist(ts); break;
                }
            }
        });
    }

    private void openGroupByKey(int cat, String key) {
        for (Track.Group g : groupsOf(cat)) {
            if (g.key.equals(key)) {
                view.screen = MusicView.LIST;
                openGroup(cat, g);
                return;
            }
        }
        view.showSnack("Не найдено");
    }

    private void share(Track t) {
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType(t.mime != null ? t.mime : "audio/*")
                .putExtra(Intent.EXTRA_STREAM, t.path != null ? Uri.fromFile(new File(t.path)) : t.uri());
        try {
            startActivity(Intent.createChooser(send, "Отправить"));
        } catch (ActivityNotFoundException e) {
            view.showSnack("Некуда отправить");
        }
    }

    private void setRingtone(Track t, int type) {
        if (!Settings.System.canWrite(this)) {
            view.showSnack("Нет права менять настройки");
            return;
        }
        try {
            ContentValues v = new ContentValues();
            String col = type == RingtoneManager.TYPE_NOTIFICATION ? MediaStore.Audio.Media.IS_NOTIFICATION
                    : type == RingtoneManager.TYPE_ALARM ? MediaStore.Audio.Media.IS_ALARM
                    : MediaStore.Audio.Media.IS_RINGTONE;
            v.put(col, 1);
            getContentResolver().update(t.uri(), v, null, null);
            RingtoneManager.setActualDefaultRingtoneUri(this, type, t.uri());
            view.showSnack(type == RingtoneManager.TYPE_RINGTONE ? "Мелодия звонка изменена"
                    : type == RingtoneManager.TYPE_ALARM ? "Мелодия будильника изменена" : "Звук уведомлений изменён");
        } catch (Exception e) {
            view.showSnack("Не удалось установить");
        }
    }

    private void deleteTrack(final Track t) {
        wh.post(new Runnable() {
            @Override
            public void run() {
                final boolean ok = Library.deleteFile(MusicActivity.this, t);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        view.showSnack(ok ? "Удалено" : "Не удалось удалить");
                        reload();
                    }
                });
            }
        });
    }

    private void deletePlaylist(final Track.Group g) {
        wh.post(new Runnable() {
            @Override
            public void run() {
                final boolean ok = Library.deletePlaylist(MusicActivity.this, g.playlistId);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        view.showSnack(ok ? "Плейлист удалён" : "Не удалось удалить");
                        if (top().group == g) back();
                        reload();
                    }
                });
            }
        });
    }

    private void addToPlaylist(final Track.Group g, final List<Track> ts) {
        wh.post(new Runnable() {
            @Override
            public void run() {
                final int n = Library.addToPlaylist(MusicActivity.this, g.playlistId, ts);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        view.showSnack(n > 0 ? "Добавлено в «" + g.name + "»" : "Не удалось добавить");
                        reload();
                    }
                });
            }
        });
    }

    private void removeFromPlaylist(final MusicView.Level lv, final Track t) {
        final long pl = lv.group.playlistId;
        wh.post(new Runnable() {
            @Override
            public void run() {
                final boolean ok = Library.removeFromPlaylist(MusicActivity.this, pl, t.id);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        view.showSnack(ok ? "Убрано из плейлиста" : "Не удалось убрать");
                        reload();
                    }
                });
            }
        });
    }

    private void createPlaylist(final String name, final List<Track> add) {
        wh.post(new Runnable() {
            @Override
            public void run() {
                final long id = Library.createPlaylist(MusicActivity.this, name);
                final int n = id >= 0 && add != null ? Library.addToPlaylist(MusicActivity.this, id, add) : 0;
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (id < 0) view.showSnack("Не удалось создать плейлист");
                        else view.showSnack(add != null && n > 0 ? "Добавлено в «" + name + "»" : "Плейлист создан");
                        reload();
                    }
                });
            }
        });
    }

    // ---------------- ввод имени плейлиста (T9) ----------------

    private void openInput(int mode, List<Track> tracks) {
        inputMode = mode;
        inputTracks = tracks;
        inputDown = -1;
        view.sheet = null;
        view.inputTitle = "Новый плейлист";
        ThemeColors t = view.t;
        edit = new EditText(this);
        edit.setSingleLine(true);
        edit.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        edit.setTextSize(TypedValue.COMPLEX_UNIT_PX, 16 * view.sp);
        edit.setTextColor(t.onSurface);
        edit.setHighlightColor(ThemeColors.withAlpha(t.primary, 0x60));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(t.surfaceContainerHighest);
        bg.setCornerRadius(10 * view.d);
        bg.setStroke(Math.max(1, Math.round(2 * view.d)), t.primary);
        edit.setBackground(bg);
        int pad = Math.round(8 * view.d);
        edit.setPadding(pad, pad / 2, pad, pad / 2);
        String init = "Плейлист " + (playlists.size() + 1);
        edit.setText(init);
        edit.selectAll();
        edit.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView tv, int action, KeyEvent e) {
                if (action == EditorInfo.IME_ACTION_DONE) {
                    confirmInput();
                    return true;
                }
                return false;
            }
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        lp.topMargin = Math.round(view.inputCardTop() + view.inputTitleH());
        lp.leftMargin = lp.rightMargin = Math.round(20 * view.d);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        root.addView(edit, lp);
        edit.requestFocus();
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(edit, 0);
        refresh();
    }

    private void closeInput() {
        if (edit == null) return;
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(edit.getWindowToken(), 0);
        // T9-клавиатура CT07 иначе продолжает считать поле активным и перехватывает OK/D-pad
        edit.setInputType(InputType.TYPE_NULL);
        imm.restartInput(edit);
        edit.clearFocus();
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        root.removeView(edit);
        // фокус — на контейнер без текстового ввода, иначе IME остаётся привязан и всплывает от цифр
        root.requestFocus();
        imm.restartInput(root);
        imm.hideSoftInputFromWindow(root.getWindowToken(), 0);
        edit = null;
        view.inputTitle = null;
        refresh();
    }

    private void confirmInput() {
        if (edit == null) return;
        String name = edit.getText().toString().trim();
        if (name.isEmpty()) {
            view.showSnack("Введите название");
            return;
        }
        for (Track.Group g : playlists) {
            if (g.name.equalsIgnoreCase(name)) {
                view.showSnack("Такой плейлист уже есть");
                return;
            }
        }
        List<Track> add = inputMode == IN_NEWPL_ADD ? inputTracks : null;
        closeInput();
        createPlaylist(name, add);
    }

    private void backspace() {
        Editable t = edit.getText();
        int s = edit.getSelectionStart(), e = edit.getSelectionEnd();
        if (s < 0) s = e = t.length();
        if (s != e) t.delete(Math.min(s, e), Math.max(s, e));
        else if (s > 0) t.delete(s - 1, s);
    }

    /** Ввод: T9-клавиатура получает клавиши раньше нас; сюда доходит то, что она не взяла. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (edit == null) return super.dispatchKeyEvent(e);
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
                if (down && e.getRepeatCount() == 0) inputDown = code;
                else if (!down && inputDown == code) confirmInput(); // нажатие началось уже в поле ввода
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
                if (down) {
                    if (e.getRepeatCount() == 0) {
                        inputDown = code;
                        inputCancel = edit.length() == 0;
                    }
                    if (!inputCancel) backspace();
                    refresh();
                } else if (inputDown == code && inputCancel) {
                    closeInput();
                }
                return true;
            case KeyEvent.KEYCODE_CALL:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return true;
        }
        boolean r = super.dispatchKeyEvent(e);
        refresh();
        return r;
    }
}
