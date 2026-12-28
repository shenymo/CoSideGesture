package io.github.cosidegesture;

import android.app.Application;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.Map;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

public final class CoSideApplication extends Application {
    private final Handler main = new Handler(Looper.getMainLooper());
    private SharedPreferences local;
    private SharedPreferences remote;
    private XposedService service;
    private Runnable statusListener;
    private final SharedPreferences.OnSharedPreferenceChangeListener sync = (prefs, key) -> publish();

    @Override
    public void onCreate() {
        super.onCreate();
        local = getSharedPreferences(Settings.PREFS, MODE_PRIVATE);
        Settings.migrate(local);
        local.registerOnSharedPreferenceChangeListener(sync);
        XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
            @Override public void onServiceBind(XposedService connected) {
                main.post(() -> {
                    service = connected;
                    try {
                        remote = connected.getRemotePreferences(Settings.PREFS);
                        publish();
                    } catch (RuntimeException error) {
                        Log.w("CoSideGesture", "Cannot connect to LSPosed preferences", error);
                    }
                    notifyStatus();
                });
            }

            @Override public void onServiceDied(XposedService disconnected) {
                main.post(() -> {
                    if (service != disconnected) return;
                    service = null;
                    remote = null;
                    notifyStatus();
                });
            }
        });
    }

    SharedPreferences preferences() {
        return local;
    }

    boolean connected() {
        return remote != null;
    }

    void setStatusListener(Runnable listener) {
        statusListener = listener;
    }

    private void publish() {
        if (remote == null) return;
        try {
            SharedPreferences.Editor editor = remote.edit().clear();
            for (Map.Entry<String, ?> entry : local.getAll().entrySet()) {
                String key = entry.getKey();
                Object value = entry.getValue();
                if (value instanceof Boolean flag) editor.putBoolean(key, flag);
                else if (value instanceof Integer number) editor.putInt(key, number);
                else if (value instanceof String string) editor.putString(key, string);
            }
            editor.apply();
        } catch (RuntimeException error) {
            Log.w("CoSideGesture", "Cannot publish settings", error);
        }
    }

    private void notifyStatus() {
        if (statusListener != null) statusListener.run();
    }
}
