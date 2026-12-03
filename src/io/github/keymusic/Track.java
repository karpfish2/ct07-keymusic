package io.github.keymusic;

import android.content.ContentUris;
import android.net.Uri;
import android.provider.MediaStore;

import java.io.File;
import java.util.List;

/** Трек из медиатеки (id ≥ 0) или внешний файл/ссылка, открытые через «Просмотр» (id = −1, uri). */
final class Track {
    long id = -1, albumId = -1, dur, added;
    int no;
    String title, artist, album, path, mime, uri;

    Uri uri() {
        if (id >= 0) return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
        if (uri != null) return Uri.parse(uri);
        return Uri.fromFile(new File(path));
    }

    static boolean unknown(String s) {
        return s == null || s.isEmpty() || s.equals(MediaStore.UNKNOWN_STRING);
    }

    String artistOr() {
        return unknown(artist) ? "Неизвестный исполнитель" : artist;
    }

    String albumOr() {
        return unknown(album) ? "Без альбома" : album;
    }

    String dir() {
        if (path == null) return null;
        int k = path.lastIndexOf('/');
        return k > 0 ? path.substring(0, k) : "/";
    }

    String ext() {
        String n = path != null ? path : uri != null ? uri : "";
        int k = n.lastIndexOf('.');
        return k >= 0 && k > n.lastIndexOf('/') ? n.substring(k + 1).toUpperCase(java.util.Locale.US) : "";
    }

    /** Тот же трек: по id, а у внешних — по адресу. */
    boolean same(Track o) {
        if (o == null) return false;
        if (id >= 0 || o.id >= 0) return id == o.id;
        return uri().equals(o.uri());
    }

    /** Группа: исполнитель, альбом, папка или плейлист. */
    static final class Group {
        String key, name, sub;
        List<Track> tracks;
        long playlistId = -1, albumId = -1;
        int count;
    }
}
