package io.github.keymusic;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Воспроизведение: очередь, MediaPlayer, MediaSession (гарнитура, Bluetooth), audio focus,
 * уведомление с кнопками, эквалайзер, таймер сна. Активити того же процесса зовёт методы напрямую
 * через {@link #get()}; уведомление, гарнитура и чужие приложения — через интенты.
 */
public final class PlayerService extends Service implements MediaPlayer.OnPreparedListener,
        MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener, AudioManager.OnAudioFocusChangeListener {

    interface Listener {
        /** Что-то поменялось; message — короткое сообщение для пользователя или null. */
        void onPlayerChanged(String message);
    }

    static final String A_TOGGLE = "toggle", A_PLAY = "play", A_PAUSE = "pause", A_NEXT = "next",
            A_PREV = "prev", A_STOP = "stop";
    static final int REPEAT_OFF = 0, REPEAT_ALL = 1, REPEAT_ONE = 2;
    private static final int NOTE_ID = 1;
    private static final int[] BASS_STRENGTH = {0, 350, 650, 1000};
    private static final String CMD = "com.android.music.musicservicecommand";

    private static PlayerService instance;
    static Listener listener;
    private static List<Track> pendingQueue;
    private static int pendingIndex;

    final List<Track> queue = new ArrayList<>();
    private List<Track> original; // порядок до перемешивания; null — не перемешано
    private int index = -1;
    private Store st;

    private MediaPlayer mp;
    private boolean prepared, preparing, playing, wantPlay;
    private long resumeAt;
    private int errors;

    private AudioManager am;
    private NotificationManager nm;
    private MediaSession session;
    private Equalizer eq;
    private BassBoost bass;
    private boolean focus, resumeOnGain, ducked, noisyOn, foreground;
    private long sleepAt;

    private final Handler h = new Handler();
    private HandlerThread artThread;
    private Handler artH;
    private Bitmap art;
    private Track artFor;
    private int artSize;

    private final Runnable saver = new Runnable() {
        @Override
        public void run() {
            savePos();
            if (playing) h.postDelayed(this, 15000);
        }
    };

    private final Runnable sleeper = new Runnable() {
        @Override
        public void run() {
            sleepAt = 0;
            pause();
            changed("Таймер сна: пауза");
        }
    };

    /** Сервис без активити и на паузе долго не держим. */
    private final Runnable idleStop = new Runnable() {
        @Override
        public void run() {
            if (!playing && !preparing && listener == null) stopSelf();
        }
    };

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction())) pause(); // выдернули наушники
        }
    };

    /** Команды стокового плеера: FM-радио и MMS шлют «pause», гарнитура в прошивке — togglepause/next/previous. */
    private final BroadcastReceiver commands = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            String cmd = a != null && a.startsWith(CMD + ".") ? a.substring(CMD.length() + 1) : i.getStringExtra("command");
            if (cmd == null) return;
            switch (cmd) {
                case "pause":
                case "stop":
                    pause();
                    break;
                case "togglepause":
                    toggle();
                    break;
                case "play":
                    play();
                    break;
                case "next":
                    next(true);
                    break;
                case "previous":
                    prev();
                    break;
            }
        }
    };

    // ---------------- статический доступ ----------------

    static PlayerService get() {
        return instance;
    }

    static void ensure(Context c) {
        if (instance == null) c.startService(new Intent(c, PlayerService.class));
    }

    /** Сыграть список с трека idx; если сервиса ещё нет — он подхватит очередь при создании. */
    static void playQueue(Context c, List<Track> q, int idx) {
        if (q == null || q.isEmpty()) return;
        if (instance != null) {
            instance.setQueue(q, idx);
        } else {
            pendingQueue = new ArrayList<>(q);
            pendingIndex = idx;
            c.startService(new Intent(c, PlayerService.class));
        }
    }

    static void command(Context c, String action) {
        c.startService(new Intent(c, PlayerService.class).setAction(action));
    }

    // ---------------- жизненный цикл ----------------

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        st = new Store(this);
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        artSize = Math.round(96 * getResources().getDisplayMetrics().density);
        artThread = new HandlerThread("art");
        artThread.start();
        artH = new Handler(artThread.getLooper());

        mp = new MediaPlayer();
        mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
        mp.setOnPreparedListener(this);
        mp.setOnCompletionListener(this);
        mp.setOnErrorListener(this);
        setupEffects();

        session = new MediaSession(this, "KeyMusic");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { play(); }
            @Override public void onPause() { pause(); }
            @Override public void onStop() { pause(); }
            @Override public void onSkipToNext() { next(true); }
            @Override public void onSkipToPrevious() { prev(); }
            @Override public void onSeekTo(long pos) { seekTo(pos); }
        });
        Intent mb = new Intent(Intent.ACTION_MEDIA_BUTTON).setClass(this, CommandReceiver.class);
        session.setMediaButtonReceiver(PendingIntent.getBroadcast(this, 0, mb, 0));
        session.setSessionActivity(openPlayer());
        session.setActive(true);

        IntentFilter f = new IntentFilter(CMD);
        for (String s : new String[]{"pause", "togglepause", "next", "previous", "stop", "play"}) f.addAction(CMD + "." + s);
        registerReceiver(commands, f);

        if (pendingQueue != null) {
            List<Track> q = pendingQueue;
            pendingQueue = null;
            setQueue(q, pendingIndex);
        } else {
            restore();
        }
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        String a = i != null ? i.getAction() : null;
        if (a != null) {
            switch (a) {
                case A_TOGGLE: toggle(); break;
                case A_PLAY: play(); break;
                case A_PAUSE: pause(); break;
                case A_NEXT: next(true); break;
                case A_PREV: prev(); break;
                case A_STOP:
                    pause();
                    if (listener == null) stopSelf();
                    break;
            }
        }
        if (!playing && !preparing && listener == null) {
            h.removeCallbacks(idleStop);
            h.postDelayed(idleStop, 10 * 60 * 1000);
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public void onDestroy() {
        savePos();
        h.removeCallbacksAndMessages(null);
        try { unregisterReceiver(commands); } catch (Exception ignored) { }
        setNoisy(false);
        abandonFocus();
        stopForeground(true);
        nm.cancel(NOTE_ID);
        session.setActive(false);
        session.release();
        releaseEffects();
        try { mp.release(); } catch (Exception ignored) { }
        artThread.quit();
        instance = null;
        playing = false;
        if (listener != null) listener.onPlayerChanged(null);
        super.onDestroy();
    }

    /** Активити на экране (l != null) или ушла. */
    void attach(Listener l) {
        listener = l;
        h.removeCallbacks(idleStop);
        if (l == null && !playing && !preparing) h.postDelayed(idleStop, 10 * 60 * 1000);
    }

    // ---------------- состояние ----------------

    Track current() {
        return index >= 0 && index < queue.size() ? queue.get(index) : null;
    }

    int index() {
        return index;
    }

    boolean isPlaying() {
        return playing || (preparing && wantPlay);
    }

    long position() {
        if (prepared) {
            try { return mp.getCurrentPosition(); } catch (Exception ignored) { }
        }
        return resumeAt;
    }

    long duration() {
        if (prepared) {
            try {
                int d = mp.getDuration();
                if (d > 0) return d;
            } catch (Exception ignored) { }
        }
        Track t = current();
        return t != null ? t.dur : 0;
    }

    boolean shuffled() {
        return original != null;
    }

    int repeat() {
        return st.repeat;
    }

    Bitmap art() {
        return art != null && artFor != null && artFor.same(current()) ? art : null;
    }

    /** Минут до срабатывания таймера сна, 0 — выключен. */
    int sleepLeft() {
        if (sleepAt == 0) return 0;
        return (int) Math.max(1, (sleepAt - SystemClock.uptimeMillis() + 59999) / 60000);
    }

    // ---------------- очередь ----------------

    void setQueue(List<Track> q, int idx) {
        idx = Math.max(0, Math.min(q.size() - 1, idx));
        queue.clear();
        original = null;
        for (Track t : q) queue.add(Library.copy(t)); // копии: один трек может стоять в очереди дважды
        if (st.shuffle && queue.size() > 1) {
            original = new ArrayList<>(queue);
            Track first = queue.remove(idx);
            Collections.shuffle(queue, new Random());
            queue.add(0, first);
            idx = 0;
        }
        errors = 0;
        st.saveQueue(queue, original);
        load(idx, true, 0);
    }

    void jumpTo(int i) {
        if (i < 0 || i >= queue.size()) return;
        errors = 0;
        load(i, true, 0);
    }

    void addNext(List<Track> ts) {
        int at = Math.min(queue.size(), index + 1);
        for (Track t : ts) {
            Track c = Library.copy(t);
            queue.add(at++, c);
            if (original != null) original.add(c);
        }
        afterAdd();
    }

    void addEnd(List<Track> ts) {
        for (Track t : ts) {
            Track c = Library.copy(t);
            queue.add(c);
            if (original != null) original.add(c);
        }
        afterAdd();
    }

    private void afterAdd() {
        if (index < 0 && !queue.isEmpty()) {
            index = 0;
            resumeAt = 0;
            loadArt();
        }
        st.saveQueue(queue, original);
        savePos();
        changed(null);
    }

    void removeAt(int i) {
        if (i < 0 || i >= queue.size()) return;
        Track t = queue.remove(i);
        if (original != null) original.remove(t);
        if (queue.isEmpty()) {
            stopPlayback();
            index = -1;
            st.saveQueue(queue, null);
            savePos();
            changed(null);
            return;
        }
        if (i < index) {
            index--;
        } else if (i == index) {
            boolean was = isPlaying();
            load(Math.min(index, queue.size() - 1), was, 0);
        }
        st.saveQueue(queue, original);
        savePos();
        changed(null);
    }

    void setShuffle(boolean on) {
        st.shuffle = on;
        st.saveModes();
        Track cur = current();
        if (on && original == null && queue.size() > 1) {
            original = new ArrayList<>(queue);
            if (cur != null) queue.remove(index);
            Collections.shuffle(queue, new Random());
            if (cur != null) queue.add(0, cur);
            index = cur != null ? 0 : -1;
        } else if (!on && original != null) {
            queue.clear();
            queue.addAll(original);
            original = null;
            index = cur != null ? Math.max(0, queue.indexOf(cur)) : -1;
        }
        st.saveQueue(queue, original);
        savePos();
        changed(null);
    }

    void setRepeat(int r) {
        st.repeat = r;
        st.saveModes();
        changed(null);
    }

    private void restore() {
        long[] ids = st.queueIds();
        if (ids.length == 0) return;
        List<Track> q = Library.byIds(this, ids);
        if (q.isEmpty()) return;
        queue.addAll(q);
        long[] o = st.originalIds();
        if (o.length > 0) {
            // перемешанная очередь: связываем те же объекты, чтобы снять перемешивание без потерь
            List<Track> orig = new ArrayList<>();
            List<Track> pool = new ArrayList<>(queue);
            for (long id : o) {
                for (int k = 0; k < pool.size(); k++) {
                    if (pool.get(k).id == id) { orig.add(pool.remove(k)); break; }
                }
            }
            orig.addAll(pool);
            original = orig;
        }
        int idx = Math.max(0, Math.min(queue.size() - 1, st.index()));
        long cur = st.curId();
        long pos = 0;
        if (queue.get(idx).id == cur) {
            pos = st.pos();
        } else {
            for (int k = 0; k < queue.size(); k++) {
                if (queue.get(k).id == cur) { idx = k; pos = st.pos(); break; }
            }
        }
        index = idx;
        resumeAt = pos;
        prepared = false;
        loadArt();
        updateSession();
    }

    // ---------------- воспроизведение ----------------

    /** Открыть трек i; play — начать сразу, seek — с какой позиции. */
    private void load(int i, boolean play, long seek) {
        index = i;
        prepared = false;
        preparing = false;
        wantPlay = play;
        resumeAt = seek;
        Track t = current();
        try {
            mp.reset();
            if (t.id < 0 && t.uri == null) mp.setDataSource(t.path);
            else if (t.uri != null && (t.uri.startsWith("http:") || t.uri.startsWith("https:"))) mp.setDataSource(t.uri);
            else mp.setDataSource(this, t.uri());
            preparing = true;
            mp.prepareAsync();
        } catch (Exception e) {
            preparing = false;
            failed();
        }
        playing = false; // до onPrepared играет «isPlaying()» = preparing && wantPlay
        if (!play) setNoisy(false);
        loadArt();
        savePos();
        changed(null);
    }

    @Override
    public void onPrepared(MediaPlayer p) {
        preparing = false;
        prepared = true;
        if (resumeAt > 0) {
            try { mp.seekTo((int) resumeAt); } catch (Exception ignored) { }
        }
        if (wantPlay) start();
        else changed(null);
    }

    private void start() {
        if (!requestFocus()) {
            wantPlay = false;
            playing = false;
            changed("Звук занят другим приложением");
            return;
        }
        try {
            mp.setVolume(1f, 1f);
            ducked = false;
            mp.start();
        } catch (Exception e) {
            failed();
            return;
        }
        playing = true;
        wantPlay = false;
        errors = 0;
        setNoisy(true);
        h.removeCallbacks(idleStop);
        h.removeCallbacks(saver);
        h.postDelayed(saver, 15000);
        changed(null);
    }

    void play() {
        if (queue.isEmpty()) return;
        if (index < 0) index = 0;
        if (prepared) {
            start();
        } else if (preparing) {
            wantPlay = true;
            changed(null);
        } else {
            load(index, true, resumeAt);
        }
    }

    void pause() {
        wantPlay = false;
        resumeOnGain = false;
        if (prepared && playing) {
            try { mp.pause(); } catch (Exception ignored) { }
        }
        if (playing || preparing) {
            playing = false;
            resumeAt = position();
            setNoisy(false);
            savePos();
            h.removeCallbacks(saver);
        }
        changed(null);
    }

    void toggle() {
        if (isPlaying()) pause();
        else play();
    }

    void next(boolean user) {
        if (queue.isEmpty()) return;
        int n = index + 1;
        if (n >= queue.size()) {
            if (user || st.repeat == REPEAT_ALL) n = 0;
            else { endOfQueue(); return; }
        }
        load(n, user ? isPlaying() : true, 0);
    }

    void prev() {
        if (queue.isEmpty()) return;
        if (position() > 3000 || (index == 0 && st.repeat != REPEAT_ALL)) {
            seekTo(0);
            return;
        }
        load(index > 0 ? index - 1 : queue.size() - 1, isPlaying(), 0);
    }

    void seekTo(long ms) {
        ms = Math.max(0, ms);
        long d = duration();
        if (d > 0) ms = Math.min(ms, d - 500);
        if (prepared) {
            try { mp.seekTo((int) Math.max(0, ms)); } catch (Exception ignored) { }
        } else {
            resumeAt = ms;
        }
        updateSession();
        changed(null);
    }

    @Override
    public void onCompletion(MediaPlayer p) {
        if (!prepared) return;
        if (st.repeat == REPEAT_ONE) {
            try {
                mp.seekTo(0);
                mp.start();
                return;
            } catch (Exception ignored) {
            }
        }
        next(false);
    }

    /** Очередь доиграла: встаём на начало первого трека, на паузе. */
    private void endOfQueue() {
        playing = false;
        setNoisy(false);
        abandonFocus();
        h.removeCallbacks(saver);
        load(0, false, 0);
    }

    @Override
    public boolean onError(MediaPlayer p, int what, int extra) {
        preparing = false;
        prepared = false;
        failed();
        return true;
    }

    /** Трек не открылся: сообщить и перейти к следующему (но не по кругу без конца). */
    private void failed() {
        Track t = current();
        boolean go = wantPlay || playing;
        playing = false;
        errors++;
        String msg = "Не удалось воспроизвести" + (t != null ? ": " + t.title : "");
        if (go && errors < queue.size() && index + 1 < queue.size()) {
            final int n = index + 1;
            h.post(new Runnable() {
                @Override
                public void run() {
                    load(n, true, 0);
                }
            });
        } else {
            wantPlay = false;
            setNoisy(false);
        }
        changed(msg);
    }

    private void stopPlayback() {
        try { mp.reset(); } catch (Exception ignored) { }
        prepared = preparing = playing = wantPlay = false;
        resumeAt = 0;
        setNoisy(false);
        abandonFocus();
    }

    /** «Выход» из меню: остановить всё и закрыть сервис. */
    void quit() {
        pause();
        stopSelf();
    }

    // ---------------- таймер сна ----------------

    void setSleep(int minutes) {
        h.removeCallbacks(sleeper);
        sleepAt = 0;
        if (minutes > 0) {
            sleepAt = SystemClock.uptimeMillis() + minutes * 60000L;
            h.postAtTime(sleeper, sleepAt);
        }
        changed(null);
    }

    // ---------------- эквалайзер ----------------

    private void setupEffects() {
        int sid = mp.getAudioSessionId();
        try { eq = new Equalizer(0, sid); } catch (Throwable e) { eq = null; }
        try { bass = new BassBoost(0, sid); } catch (Throwable e) { bass = null; }
        applyEffects(Store.eqOf(this), Store.bassOf(this));
    }

    private void releaseEffects() {
        try { if (eq != null) eq.release(); } catch (Exception ignored) { }
        try { if (bass != null) bass.release(); } catch (Exception ignored) { }
        eq = null;
        bass = null;
    }

    /** Названия пресетов: [0] = «Выкл», дальше пресеты устройства. null — эквалайзера нет. */
    String[] eqNames() {
        if (eq == null) return null;
        try {
            int n = eq.getNumberOfPresets();
            String[] out = new String[n + 1];
            out[0] = "Выкл";
            for (int k = 0; k < n; k++) out[k + 1] = presetRu(eq.getPresetName((short) k));
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    boolean hasBass() {
        try {
            return bass != null && bass.getStrengthSupported();
        } catch (Exception e) {
            return false;
        }
    }

    void applyEffects(int preset, int bassLevel) {
        if (eq != null) {
            try {
                if (preset <= 0 || preset > eq.getNumberOfPresets()) {
                    eq.setEnabled(false);
                } else {
                    eq.usePreset((short) (preset - 1));
                    eq.setEnabled(true);
                }
            } catch (Exception ignored) {
            }
        }
        if (bass != null) {
            try {
                int b = Math.max(0, Math.min(BASS_STRENGTH.length - 1, bassLevel));
                if (b == 0) {
                    bass.setEnabled(false);
                } else {
                    bass.setStrength((short) BASS_STRENGTH[b]);
                    bass.setEnabled(true);
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static String presetRu(String s) {
        if (s == null) return "?";
        switch (s) {
            case "Normal": return "Обычный";
            case "Classical": return "Классика";
            case "Dance": return "Танцевальный";
            case "Flat": return "Ровный";
            case "Folk": return "Фолк";
            case "Heavy Metal": return "Хэви-метал";
            case "Hip Hop": return "Хип-хоп";
            case "Jazz": return "Джаз";
            case "Pop": return "Поп";
            case "Rock": return "Рок";
            default: return s;
        }
    }

    // ---------------- audio focus и наушники ----------------

    private boolean requestFocus() {
        if (focus) return true;
        focus = am.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
                == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        return focus;
    }

    private void abandonFocus() {
        if (!focus) return;
        am.abandonAudioFocus(this);
        focus = false;
    }

    @Override
    public void onAudioFocusChange(int change) {
        switch (change) {
            case AudioManager.AUDIOFOCUS_LOSS:
                resumeOnGain = false;
                pause();
                abandonFocus();
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT: // звонок, будильник
                if (playing) {
                    pause();
                    resumeOnGain = true;
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                if (playing) {
                    try { mp.setVolume(0.2f, 0.2f); } catch (Exception ignored) { }
                    ducked = true;
                }
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                if (ducked) {
                    try { mp.setVolume(1f, 1f); } catch (Exception ignored) { }
                    ducked = false;
                }
                if (resumeOnGain) {
                    resumeOnGain = false;
                    play();
                }
                break;
        }
    }

    private void setNoisy(boolean on) {
        if (on == noisyOn) return;
        noisyOn = on;
        if (on) registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        else try { unregisterReceiver(noisy); } catch (Exception ignored) { }
    }

    // ---------------- сохранение ----------------

    private void savePos() {
        if (st != null) st.savePos(current(), index, position());
    }

    // ---------------- обложка, сессия, уведомление ----------------

    private void loadArt() {
        final Track t = current();
        if (t == null || t.same(artFor)) return;
        artFor = null;
        art = null;
        final Track want = t;
        artH.removeCallbacksAndMessages(null);
        artH.post(new Runnable() {
            @Override
            public void run() {
                final Bitmap b = Library.art(PlayerService.this, want, artSize);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!want.same(current())) {
                            if (b != null) b.recycle();
                            return;
                        }
                        art = b;
                        artFor = want;
                        changed(null);
                    }
                });
            }
        });
    }

    private void changed(String message) {
        updateSession();
        updateNotification();
        if (listener != null) listener.onPlayerChanged(message);
    }

    private void updateSession() {
        if (session == null) return;
        Track t = current();
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP;
        int state = t == null ? PlaybackState.STATE_NONE
                : isPlaying() ? (preparing ? PlaybackState.STATE_BUFFERING : PlaybackState.STATE_PLAYING)
                : PlaybackState.STATE_PAUSED;
        session.setPlaybackState(new PlaybackState.Builder().setActions(actions)
                .setState(state, position(), playing ? 1f : 0f, SystemClock.elapsedRealtime()).build());
        if (t == null) {
            session.setMetadata(null);
            return;
        }
        MediaMetadata.Builder m = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, t.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, t.artistOr())
                .putString(MediaMetadata.METADATA_KEY_ALBUM, t.albumOr())
                .putLong(MediaMetadata.METADATA_KEY_DURATION, duration())
                .putLong(MediaMetadata.METADATA_KEY_TRACK_NUMBER, index + 1)
                .putLong(MediaMetadata.METADATA_KEY_NUM_TRACKS, queue.size());
        Bitmap b = art();
        if (b != null) m.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, b);
        session.setMetadata(m.build());
    }

    private PendingIntent openPlayer() {
        Intent i = new Intent(this, MusicActivity.class).setAction(MusicActivity.A_PLAYER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private PendingIntent action(String a, int code) {
        return PendingIntent.getService(this, code, new Intent(this, PlayerService.class).setAction(a), 0);
    }

    @SuppressWarnings("deprecation")
    private void updateNotification() {
        Track t = current();
        if (t == null) {
            if (foreground) stopForeground(true);
            foreground = false;
            nm.cancel(NOTE_ID);
            return;
        }
        boolean on = isPlaying();
        Notification.Builder b = new Notification.Builder(this)
                .setSmallIcon(R.drawable.ic_stat_music)
                .setContentTitle(t.title)
                .setContentText(t.artistOr())
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .setOngoing(on)
                .setContentIntent(openPlayer())
                .setDeleteIntent(action(A_STOP, 5))
                .addAction(R.drawable.ic_prev, "Назад", action(A_PREV, 1))
                .addAction(on ? R.drawable.ic_pause : R.drawable.ic_play, on ? "Пауза" : "Играть", action(A_TOGGLE, 2))
                .addAction(R.drawable.ic_next, "Вперёд", action(A_NEXT, 3))
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        Bitmap a = art();
        if (a != null) b.setLargeIcon(a);
        Notification n = b.build();
        if (on) {
            startForeground(NOTE_ID, n);
            foreground = true;
        } else {
            if (foreground) stopForeground(false);
            foreground = false;
            nm.notify(NOTE_ID, n);
        }
    }
}
