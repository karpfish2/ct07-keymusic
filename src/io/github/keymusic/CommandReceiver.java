package io.github.keymusic;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.view.KeyEvent;

/**
 * Кнопки гарнитуры и Bluetooth, когда сервиса нет: система шлёт MEDIA_BUTTON сюда (media button receiver
 * сессии). «Играть» поднимает сервис с сохранённой очередью; паузу ради пустого сервиса не запускаем.
 */
public final class CommandReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (!Intent.ACTION_MEDIA_BUTTON.equals(i.getAction())) return;
        KeyEvent e = i.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
        if (e == null || e.getAction() != KeyEvent.ACTION_DOWN || e.getRepeatCount() > 0) return;
        String a;
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_HEADSETHOOK:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: a = PlayerService.A_TOGGLE; break;
            case KeyEvent.KEYCODE_MEDIA_PLAY: a = PlayerService.A_PLAY; break;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_STOP: a = PlayerService.A_PAUSE; break;
            case KeyEvent.KEYCODE_MEDIA_NEXT: a = PlayerService.A_NEXT; break;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: a = PlayerService.A_PREV; break;
            default: return;
        }
        boolean starts = a.equals(PlayerService.A_TOGGLE) || a.equals(PlayerService.A_PLAY);
        if (PlayerService.get() == null && !starts) return;
        PlayerService.command(c, a);
    }
}
