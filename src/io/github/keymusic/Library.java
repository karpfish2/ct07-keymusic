package io.github.keymusic;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.MediaStore.Audio;

import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Запросы к медиатеке (MediaStore.Audio). Всё, кроме форматирования, звать не из главного потока. */
final class Library {
    private Library() {}

    private static final String[] PROJ = {
            Audio.Media._ID, Audio.Media.TITLE, Audio.Media.ARTIST, Audio.Media.ALBUM, Audio.Media.ALBUM_ID,
            Audio.Media.DURATION, Audio.Media.DATA, Audio.Media.TRACK, Audio.Media.DATE_ADDED, Audio.Media.MIME_TYPE,
    };
    /** Тот же набор колонок для участников плейлиста: id трека там в AUDIO_ID. */
    private static final String[] MEMBER_PROJ = {
            Audio.Playlists.Members.AUDIO_ID, Audio.Media.TITLE, Audio.Media.ARTIST, Audio.Media.ALBUM,
            Audio.Media.ALBUM_ID, Audio.Media.DURATION, Audio.Media.DATA, Audio.Media.TRACK, Audio.Media.DATE_ADDED,
            Audio.Media.MIME_TYPE,
    };
    static final Uri MEDIA = Audio.Media.EXTERNAL_CONTENT_URI;
    static final Uri PLAYLISTS = Audio.Playlists.EXTERNAL_CONTENT_URI;
    private static final Uri ALBUM_ART = Uri.parse("content://media/external/audio/albumart");

    static final Collator COLL = Collator.getInstance(new Locale("ru"));

    static {
        COLL.setStrength(Collator.SECONDARY);
    }

    private static Track read(Cursor c) {
        Track t = new Track();
        t.id = c.getLong(0);
        t.title = c.getString(1);
        t.artist = c.getString(2);
        t.album = c.getString(3);
        t.albumId = c.isNull(4) ? -1 : c.getLong(4);
        t.dur = c.getLong(5);
        t.path = c.getString(6);
        t.no = c.getInt(7);
        t.added = c.getLong(8);
        t.mime = c.getString(9);
        if (t.title == null || t.title.isEmpty()) t.title = name(t.path);
        return t;
    }

    static String name(String path) {
        if (path == null) return "Без названия";
        String n = path.substring(path.lastIndexOf('/') + 1);
        int k = n.lastIndexOf('.');
        return k > 0 ? n.substring(0, k) : n;
    }

    private static final Comparator<Track> BY_TITLE = new Comparator<Track>() {
        @Override
        public int compare(Track a, Track b) {
            return COLL.compare(a.title, b.title);
        }
    };

    /** Порядок внутри альбома: номер дорожки, затем название. */
    private static final Comparator<Track> BY_NO = new Comparator<Track>() {
        @Override
        public int compare(Track a, Track b) {
            int x = a.no % 1000, y = b.no % 1000; // MediaStore кодирует диск как 1000×диск + дорожка
            if (a.no / 1000 != b.no / 1000) return a.no / 1000 - b.no / 1000;
            if (x != y) return x - y;
            return COLL.compare(a.title, b.title);
        }
    };

    private static final Comparator<Track> BY_FILE = new Comparator<Track>() {
        @Override
        public int compare(Track a, Track b) {
            return COLL.compare(name(a.path), name(b.path));
        }
    };

    private static final Comparator<Track.Group> GROUP_NAME = new Comparator<Track.Group>() {
        @Override
        public int compare(Track.Group a, Track.Group b) {
            return COLL.compare(a.name, b.name);
        }
    };

    /** Все треки, по названию. Записи диктофона (папка Recordings) — только если попросили. */
    static List<Track> load(Context ctx, boolean withRecordings) {
        String sel = Audio.Media.IS_MUSIC + "!=0";
        if (!withRecordings) sel += " AND " + Audio.Media.DATA + " NOT LIKE '%/Recordings/%'";
        List<Track> out = new ArrayList<>();
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(MEDIA, PROJ, sel, null, null);
            if (c != null) while (c.moveToNext()) out.add(read(c));
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        Collections.sort(out, BY_TITLE);
        return out;
    }

    /** Треки по списку id в том же порядке; пропавшие пропускаются. */
    static List<Track> byIds(Context ctx, long[] ids) {
        Map<Long, Track> found = new HashMap<>();
        ContentResolver cr = ctx.getContentResolver();
        for (int from = 0; from < ids.length; from += 200) {
            StringBuilder sb = new StringBuilder(Audio.Media._ID).append(" IN (");
            int to = Math.min(ids.length, from + 200);
            for (int k = from; k < to; k++) sb.append(k > from ? "," : "").append(ids[k]);
            sb.append(')');
            Cursor c = null;
            try {
                c = cr.query(MEDIA, PROJ, sb.toString(), null, null);
                if (c != null) while (c.moveToNext()) {
                    Track t = read(c);
                    found.put(t.id, t);
                }
            } catch (Exception ignored) {
            } finally {
                if (c != null) c.close();
            }
        }
        List<Track> out = new ArrayList<>();
        for (long id : ids) {
            Track t = found.get(id);
            if (t != null) out.add(copy(t));
        }
        return out;
    }

    static Track copy(Track s) {
        Track t = new Track();
        t.id = s.id; t.albumId = s.albumId; t.dur = s.dur; t.added = s.added; t.no = s.no;
        t.title = s.title; t.artist = s.artist; t.album = s.album; t.path = s.path; t.mime = s.mime; t.uri = s.uri;
        return t;
    }

    private static Track one(Context ctx, String sel, String[] args) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(MEDIA, PROJ, sel, args, null);
            if (c != null && c.moveToFirst()) return read(c);
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }

    /** Трек для «Просмотра»: из медиатеки, если он там есть, иначе — внешний файл/ссылка. */
    static Track fromUri(Context ctx, Uri u, String type) {
        Track t = null;
        String scheme = u.getScheme();
        if ("content".equals(scheme) && "media".equals(u.getAuthority())) {
            try {
                t = one(ctx, Audio.Media._ID + "=?", new String[]{String.valueOf(ContentUris.parseId(u))});
            } catch (Exception ignored) {
            }
        } else if ("file".equals(scheme) && u.getPath() != null) {
            // медиатека хранит /storage/emulated/0/…, а файл могут открыть как /sdcard/…
            String p = u.getPath();
            String ext = android.os.Environment.getExternalStorageDirectory().getPath();
            String canon = p;
            try { canon = new File(p).getCanonicalPath(); } catch (Exception ignored) { }
            for (String c : new String[]{p, canon, p.replaceFirst("^/(sdcard|storage/self/primary)(?=/)", ext)}) {
                t = one(ctx, Audio.Media.DATA + "=?", new String[]{c});
                if (t != null) break;
            }
        }
        if (t != null) return t;
        t = new Track();
        t.uri = u.toString();
        t.mime = type;
        if ("file".equals(scheme)) t.path = u.getPath();
        t.title = name(u.getLastPathSegment() != null ? Uri.decode(u.getLastPathSegment()) : u.toString());
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(ctx, u);
                String s = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
                if (s != null && !s.trim().isEmpty()) t.title = s.trim();
                t.artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
                t.album = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
                String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (d != null) t.dur = Long.parseLong(d);
            } catch (Exception ignored) {
            } finally {
                try { r.release(); } catch (Exception ignored) { }
            }
        }
        return t;
    }

    // ---------------- группы ----------------

    static List<Track.Group> artists(List<Track> all) {
        Map<String, Track.Group> m = new LinkedHashMap<>();
        for (Track t : all) {
            String name = t.artistOr();
            String key = "a:" + name.toLowerCase(Locale.ROOT);
            Track.Group g = m.get(key);
            if (g == null) {
                g = new Track.Group();
                g.key = key;
                g.name = name;
                g.tracks = new ArrayList<>();
                m.put(key, g);
            }
            g.tracks.add(t);
        }
        List<Track.Group> out = new ArrayList<>(m.values());
        for (Track.Group g : out) {
            Collections.sort(g.tracks, new Comparator<Track>() {
                @Override
                public int compare(Track a, Track b) {
                    int r = COLL.compare(a.albumOr(), b.albumOr());
                    return r != 0 ? r : BY_NO.compare(a, b);
                }
            });
            g.count = g.tracks.size();
            g.sub = plural(g.count, "трек", "трека", "треков");
        }
        Collections.sort(out, GROUP_NAME);
        return out;
    }

    static List<Track.Group> albums(List<Track> all) {
        Map<String, Track.Group> m = new LinkedHashMap<>();
        for (Track t : all) {
            String key = "b:" + t.albumId + ":" + t.albumOr();
            Track.Group g = m.get(key);
            if (g == null) {
                g = new Track.Group();
                g.key = key;
                g.name = t.albumOr();
                g.albumId = t.albumId;
                g.tracks = new ArrayList<>();
                m.put(key, g);
            }
            g.tracks.add(t);
        }
        List<Track.Group> out = new ArrayList<>(m.values());
        for (Track.Group g : out) {
            Collections.sort(g.tracks, BY_NO);
            g.count = g.tracks.size();
            String artist = g.tracks.get(0).artistOr();
            for (Track t : g.tracks) {
                if (!t.artistOr().equals(artist)) { artist = "Разные исполнители"; break; }
            }
            g.sub = artist;
        }
        Collections.sort(out, GROUP_NAME);
        return out;
    }

    static List<Track.Group> folders(List<Track> all) {
        Map<String, Track.Group> m = new LinkedHashMap<>();
        for (Track t : all) {
            String dir = t.dir();
            if (dir == null) continue;
            String key = "f:" + dir;
            Track.Group g = m.get(key);
            if (g == null) {
                g = new Track.Group();
                g.key = key;
                g.name = dir.substring(dir.lastIndexOf('/') + 1);
                if (g.name.isEmpty()) g.name = "/";
                g.sub = shortDir(dir);
                g.tracks = new ArrayList<>();
                m.put(key, g);
            }
            g.tracks.add(t);
        }
        List<Track.Group> out = new ArrayList<>(m.values());
        for (Track.Group g : out) {
            Collections.sort(g.tracks, BY_FILE);
            g.count = g.tracks.size();
        }
        Collections.sort(out, GROUP_NAME);
        return out;
    }

    /** «/storage/emulated/0/Music/Rock» → «Music/Rock». */
    static String shortDir(String dir) {
        String s = dir.replaceFirst("^/storage/emulated/\\d+/?", "").replaceFirst("^/sdcard/?", "");
        return s.isEmpty() ? "Память телефона" : s;
    }

    static List<Track> recent(List<Track> all) {
        List<Track> out = new ArrayList<>(all);
        Collections.sort(out, new Comparator<Track>() {
            @Override
            public int compare(Track a, Track b) {
                return a.added == b.added ? 0 : a.added > b.added ? -1 : 1;
            }
        });
        return out.size() > 100 ? new ArrayList<>(out.subList(0, 100)) : out;
    }

    // ---------------- плейлисты ----------------

    static List<Track.Group> playlists(Context ctx) {
        List<Track.Group> out = new ArrayList<>();
        ContentResolver cr = ctx.getContentResolver();
        Cursor c = null;
        try {
            c = cr.query(PLAYLISTS, new String[]{Audio.Playlists._ID, Audio.Playlists.NAME}, null, null, null);
            if (c != null) while (c.moveToNext()) {
                Track.Group g = new Track.Group();
                g.playlistId = c.getLong(0);
                g.key = "p:" + g.playlistId;
                g.name = c.getString(1);
                if (g.name == null || g.name.isEmpty()) g.name = "Без названия";
                out.add(g);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        for (Track.Group g : out) {
            g.count = count(cr, g.playlistId);
            g.sub = plural(g.count, "трек", "трека", "треков");
        }
        Collections.sort(out, GROUP_NAME);
        return out;
    }

    private static int count(ContentResolver cr, long pl) {
        Cursor c = null;
        try {
            c = cr.query(Audio.Playlists.Members.getContentUri("external", pl),
                    new String[]{Audio.Playlists.Members.AUDIO_ID}, null, null, null);
            return c != null ? c.getCount() : 0;
        } catch (Exception e) {
            return 0;
        } finally {
            if (c != null) c.close();
        }
    }

    static List<Track> playlistTracks(Context ctx, long pl) {
        List<Track> out = new ArrayList<>();
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(Audio.Playlists.Members.getContentUri("external", pl),
                    MEMBER_PROJ, null, null, Audio.Playlists.Members.PLAY_ORDER);
            if (c != null) while (c.moveToNext()) out.add(read(c));
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    static String playlistName(Context ctx, long pl) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(ContentUris.withAppendedId(PLAYLISTS, pl),
                    new String[]{Audio.Playlists.NAME}, null, null, null);
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }

    static long createPlaylist(Context ctx, String name) {
        ContentValues v = new ContentValues();
        v.put(Audio.Playlists.NAME, name);
        long now = System.currentTimeMillis() / 1000;
        v.put(Audio.Playlists.DATE_ADDED, now);
        v.put(Audio.Playlists.DATE_MODIFIED, now);
        try {
            Uri u = ctx.getContentResolver().insert(PLAYLISTS, v);
            return u != null ? ContentUris.parseId(u) : -1;
        } catch (Exception e) {
            return -1;
        }
    }

    /** Добавить треки в конец плейлиста. Возвращает, сколько добавлено. */
    static int addToPlaylist(Context ctx, long pl, List<Track> tracks) {
        ContentResolver cr = ctx.getContentResolver();
        Uri mu = Audio.Playlists.Members.getContentUri("external", pl);
        int order = 0;
        Cursor c = null;
        try {
            c = cr.query(mu, new String[]{"max(" + Audio.Playlists.Members.PLAY_ORDER + ")"}, null, null, null);
            if (c != null && c.moveToFirst()) order = c.getInt(0) + 1;
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        List<ContentValues> vs = new ArrayList<>();
        for (Track t : tracks) {
            if (t.id < 0) continue;
            ContentValues v = new ContentValues();
            v.put(Audio.Playlists.Members.AUDIO_ID, t.id);
            v.put(Audio.Playlists.Members.PLAY_ORDER, order++);
            vs.add(v);
        }
        if (vs.isEmpty()) return 0;
        try {
            return cr.bulkInsert(mu, vs.toArray(new ContentValues[0]));
        } catch (Exception e) {
            return 0;
        }
    }

    static boolean removeFromPlaylist(Context ctx, long pl, long audioId) {
        try {
            return ctx.getContentResolver().delete(Audio.Playlists.Members.getContentUri("external", pl),
                    Audio.Playlists.Members.AUDIO_ID + "=?", new String[]{String.valueOf(audioId)}) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    static boolean deletePlaylist(Context ctx, long pl) {
        try {
            return ctx.getContentResolver().delete(ContentUris.withAppendedId(PLAYLISTS, pl), null, null) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    static boolean deleteFile(Context ctx, Track t) {
        boolean ok = t.path != null && new File(t.path).delete();
        if (ok && t.id >= 0) {
            try {
                ctx.getContentResolver().delete(t.uri(), null, null);
            } catch (Exception ignored) {
            }
        }
        return ok;
    }

    // ---------------- обложки ----------------

    /** Обложка размером не больше size×size: сначала из медиатеки, потом встроенная в файл. */
    static Bitmap art(Context ctx, Track t, int size) {
        if (t == null) return null;
        byte[] data = null;
        if (t.albumId >= 0) {
            ParcelFileDescriptor fd = null;
            try {
                fd = ctx.getContentResolver().openFileDescriptor(ContentUris.withAppendedId(ALBUM_ART, t.albumId), "r");
                if (fd != null) {
                    Bitmap b = decode(null, fd, size);
                    if (b != null) return b;
                }
            } catch (Exception ignored) {
            } finally {
                if (fd != null) try { fd.close(); } catch (Exception ignored) { }
            }
        }
        if (t.uri != null && (t.uri.startsWith("http:") || t.uri.startsWith("https:"))) return null;
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(ctx, t.uri());
            data = r.getEmbeddedPicture();
        } catch (Exception ignored) {
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
        return data != null ? decode(data, null, size) : null;
    }

    private static Bitmap decode(byte[] data, ParcelFileDescriptor fd, int size) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        if (data != null) BitmapFactory.decodeByteArray(data, 0, data.length, o);
        else BitmapFactory.decodeFileDescriptor(fd.getFileDescriptor(), null, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int s = 1;
        while (Math.min(o.outWidth, o.outHeight) / (s * 2) >= size) s *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = s;
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap b;
        try {
            if (data != null) b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            else {
                try { android.system.Os.lseek(fd.getFileDescriptor(), 0, android.system.OsConstants.SEEK_SET); } catch (Exception ignored) { }
                b = BitmapFactory.decodeFileDescriptor(fd.getFileDescriptor(), null, o);
            }
        } catch (OutOfMemoryError e) {
            return null;
        }
        if (b == null) return null;
        // квадрат по центру, ровно size×size
        int side = Math.min(b.getWidth(), b.getHeight());
        Bitmap sq = Bitmap.createBitmap(b, (b.getWidth() - side) / 2, (b.getHeight() - side) / 2, side, side);
        Bitmap out = side == size ? sq : Bitmap.createScaledBitmap(sq, size, size, true);
        if (sq != b && sq != out) sq.recycle();
        if (b != out) b.recycle();
        return out;
    }

    // ---------------- форматирование ----------------

    static String time(long ms) {
        long s = Math.max(0, ms) / 1000;
        if (s >= 3600) return String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    static String plural(int n, String one, String few, String many) {
        int m10 = n % 10, m100 = n % 100;
        String w = m10 == 1 && m100 != 11 ? one : m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14) ? few : many;
        return n + " " + w;
    }

    static String size(long b) {
        if (b < 1024) return b + " Б";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.0f КБ", b / 1024.0);
        return String.format(Locale.US, "%.1f МБ", b / 1048576.0).replace('.', ',');
    }
}
