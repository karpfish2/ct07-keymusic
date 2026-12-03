package io.github.keymusic;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Прошивка дописывает обновлённый пакет в «режим мыши» — вычёркиваем себя сразу после обновления. */
public final class UpdateReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        MouseMode.removeSelf(c);
    }
}
