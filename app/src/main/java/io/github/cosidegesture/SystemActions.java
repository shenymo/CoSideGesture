package io.github.cosidegesture;

import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;
import android.view.Gravity;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

final class SystemActions {
    private static final String TAG = "CoSideGesture";
    private static final int TYPE_NAVIGATION_BAR_PANEL = 2024;
    private static final int TYPE_STATUS_BAR_SUB_PANEL = 2017;
    private final ClassLoader loader;
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView preview;
    private WindowManager previewWindows;
    private Gesture previewGesture;
    private int previewY;
    private AlertDialog panel;
    private boolean torch;

    SystemActions(ClassLoader loader) {
        this.loader = loader;
    }

    boolean canRun(Context context, Gesture.Selection selection) {
        if (!selection.action().hasTarget()) return true;
        Intent intent = targetIntent(context, selection);
        if (intent == null) return false;
        ResolveInfo resolved = context.getPackageManager().resolveActivity(intent, 0);
        return resolved != null && resolved.activityInfo.exported
                && (resolved.activityInfo.permission == null
                    || context.checkSelfPermission(resolved.activityInfo.permission)
                        == android.content.pm.PackageManager.PERMISSION_GRANTED);
    }

    void preview(Context context, Gesture gesture, Gesture.Selection selection, float y,
            boolean show, boolean haptic) {
        main.post(() -> {
            try {
                if (haptic) {
                    Vibrator vibrator = context.getSystemService(Vibrator.class);
                    vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK));
                }
                if (!show) {
                    if (previewGesture == gesture) hidePreview();
                    return;
                }
                int pos = (int) y;
                if (previewGesture != gesture) hidePreview();
                boolean add = preview == null;
                if (!add && Math.abs(pos - previewY) < 12
                        && preview.getText().equals(selection.action().label)) return;
                if (add) {
                    previewWindows = context.getSystemService(WindowManager.class);
                    preview = new TextView(context);
                    preview.setTextColor(Color.WHITE);
                    preview.setTextSize(15);
                    preview.setPadding(dp(context, 15), dp(context, 8), dp(context, 15), dp(context, 8));
                    GradientDrawable background = new GradientDrawable();
                    background.setColor(0xED253750);
                    background.setCornerRadius(dp(context, 18));
                    preview.setBackground(background);
                }
                preview.setText(selection.action().label);
                var params = new WindowManager.LayoutParams(-2, -2, TYPE_NAVIGATION_BAR_PANEL,
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                        PixelFormat.TRANSLUCENT);
                params.gravity = Gravity.TOP | (gesture.isLeft() ? Gravity.LEFT : Gravity.RIGHT);
                params.x = dp(context, 28);
                params.y = Math.max(0, pos - dp(context, 44));
                params.setFitInsetsTypes(0);
                params.setTitle(TAG);
                if (add) previewWindows.addView(preview, params);
                else previewWindows.updateViewLayout(preview, params);
                previewGesture = gesture;
                previewY = pos;
            } catch (RuntimeException error) {
                hidePreview();
                Log.w(TAG, "Cannot update action preview", error);
            }
        });
    }

    void clearPreview(Gesture gesture) {
        main.post(() -> {
            if (previewGesture == gesture) hidePreview();
        });
    }

    private void hidePreview() {
        if (preview != null && preview.getParent() != null) previewWindows.removeViewImmediate(preview);
        preview = null;
        previewWindows = null;
        previewGesture = null;
    }

    void run(Context context, Gesture.Selection selection, boolean left) {
        main.post(() -> {
            try {
                switch (selection.action()) {
                    case BACK -> key(KeyEvent.KEYCODE_BACK);
                    case HOME -> key(KeyEvent.KEYCODE_HOME);
                    case RECENTS -> Reflect.call(commandQueue(), "toggleRecentApps");
                    case LOCK -> Reflect.method(PowerManager.class, "goToSleep", long.class)
                            .invoke(context.getSystemService(PowerManager.class), SystemClock.uptimeMillis());
                    case END_TASK -> {
                        var task = currentTask(context);
                        if (task != null) {
                            Object service = activityTaskService();
                            Reflect.method(service.getClass(), "removeTask", int.class).invoke(service, task.taskId);
                        }
                    }
                    case OPEN_APP, OPEN_ACTIVITY, OPEN_LINK, INTENT_URI -> {
                        Intent intent = targetIntent(context, selection);
                        if (intent != null) context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    }
                    case APP_LAUNCHER -> apps(context, false, left);
                    case FLOAT_LAUNCHER -> apps(context, true, left);
                    case FLOAT_CURRENT -> {
                        var task = currentTask(context);
                        if (task != null) startTask(task.taskId, true);
                    }
                    case TASK_SWITCHER -> recentTasks(context, left);
                    case QUICK_TOOLS -> quickTools(context, left);
                    case SYSTEM, NONE -> { }
                }
            } catch (Exception error) {
                failure(context, error);
            }
        });
    }

    private Object commandQueue() throws ReflectiveOperationException {
        Class<?> dependency = Class.forName("com.android.systemui.Dependency", false, loader);
        Class<?> queue = Class.forName("com.android.systemui.statusbar.CommandQueue", false, loader);
        Object instance = Reflect.field(dependency, "sDependency").get(null);
        return Reflect.method(dependency, "getDependencyInner", Object.class).invoke(instance, queue);
    }

    private void key(int keyCode) throws ReflectiveOperationException {
        Class<?> manager = Class.forName("android.hardware.input.InputManagerGlobal");
        Object input = Reflect.method(manager, "getInstance").invoke(null);
        var inject = Reflect.method(manager, "injectInputEvent", InputEvent.class, int.class);
        long now = SystemClock.uptimeMillis();
        inject.invoke(input, new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0,
                0, -1, 0, KeyEvent.FLAG_FROM_SYSTEM, android.view.InputDevice.SOURCE_KEYBOARD), 0);
        inject.invoke(input, new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0,
                0, -1, 0, KeyEvent.FLAG_FROM_SYSTEM, android.view.InputDevice.SOURCE_KEYBOARD), 0);
    }

    private ActivityManager.RunningTaskInfo currentTask(Context context) throws ReflectiveOperationException {
        var tasks = context.getSystemService(ActivityManager.class).getRunningTasks(1);
        if (tasks.isEmpty()) return null;
        var task = tasks.get(0);
        return (int) Reflect.call(task, "getActivityType") == 1 && task.taskId >= 0 ? task : null;
    }

    private Object activityTaskService() throws ReflectiveOperationException {
        return Reflect.method(Class.forName("android.app.ActivityTaskManager"), "getService").invoke(null);
    }

    private void startTask(int id, boolean floating) throws ReflectiveOperationException {
        Object service = activityTaskService();
        Bundle options = floating ? floatOptions() : null;
        Reflect.method(service.getClass(), "startActivityFromRecents", int.class, Bundle.class)
                .invoke(service, id, options);
    }

    private Bundle floatOptions() {
        Bundle options = new Bundle();
        options.putInt("android:activity.mZoomLaunchFlags", 4);
        options.putInt("android.activity.windowingMode", 100);
        return options;
    }

    private Intent targetIntent(Context context, Gesture.Selection selection) {
        String target = selection.target();
        if (target.isBlank()) return null;
        return switch (selection.action()) {
            case OPEN_APP -> context.getPackageManager().getLaunchIntentForPackage(target);
            case OPEN_ACTIVITY -> {
                ComponentName component = ComponentName.unflattenFromString(target);
                yield component == null ? null : new Intent().setComponent(component);
            }
            case OPEN_LINK -> new Intent(Intent.ACTION_VIEW, Uri.parse(target));
            case INTENT_URI -> {
                try {
                    yield Intent.parseUri(target, Intent.URI_INTENT_SCHEME);
                } catch (java.net.URISyntaxException error) {
                    yield null;
                }
            }
            default -> null;
        };
    }

    private void apps(Context context, boolean floating, boolean left) {
        var pm = context.getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        var choices = new ArrayList<>(pm.queryIntentActivities(launcher, 0));
        choices.sort(new ResolveInfo.DisplayNameComparator(pm));
        CharSequence[] labels = choices.stream().map(app -> app.loadLabel(pm)).toArray(CharSequence[]::new);
        showPanel(context, floating ? "小窗选择" : "应用启动器", labels, left, index -> {
            var app = choices.get(index).activityInfo;
            Intent intent = new Intent(launcher).setClassName(app.packageName, app.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (floating) {
                var zoomManager = Class.forName("com.oplus.zoomwindow.OplusZoomWindowManager");
                Object zoom = Reflect.method(zoomManager, "getInstance").invoke(null);
                Bundle options = floatOptions();
                options.putInt("extra_window_mode", 100);
                Reflect.method(zoomManager, "startZoomWindow", Intent.class, Bundle.class,
                        int.class, String.class).invoke(zoom, intent, options, userId(), app.packageName);
            } else {
                context.startActivity(intent);
            }
        });
    }

    private void recentTasks(Context context, boolean left) throws ReflectiveOperationException {
        Object service = activityTaskService();
        Object results = Reflect.method(service.getClass(), "getRecentTasks",
                int.class, int.class, int.class).invoke(service, 20, ActivityManager.RECENT_IGNORE_UNAVAILABLE, userId());
        List<?> recent = (List<?>) Reflect.call(results, "getList");
        List<Integer> ids = new ArrayList<>();
        List<CharSequence> labels = new ArrayList<>();
        var pm = context.getPackageManager();
        for (Object item : recent) {
            var task = (ActivityManager.RecentTaskInfo) item;
            ComponentName component = task.baseActivity;
            if (component == null || task.persistentId < 0) continue;
            try {
                labels.add(pm.getActivityInfo(component, 0).loadLabel(pm));
                ids.add(task.persistentId);
            } catch (android.content.pm.PackageManager.NameNotFoundException ignored) { }
        }
        showPanel(context, "任务切换器", labels.toArray(CharSequence[]::new), left,
                index -> startTask(ids.get(index), false));
    }

    private int userId() throws ReflectiveOperationException {
        return (int) Reflect.method(android.os.UserHandle.class, "myUserId").invoke(null);
    }

    private void quickTools(Context context, boolean left) {
        showPanel(context, "快捷工具", new String[]{"截图", "音量", "手电筒", "通知栏"}, left, index -> {
            switch (index) {
                case 0 -> main.postDelayed(() -> {
                    try {
                        key(KeyEvent.KEYCODE_SYSRQ);
                    } catch (Exception error) {
                        failure(context, error);
                    }
                }, 250);
                case 1 -> context.getSystemService(AudioManager.class)
                        .adjustVolume(AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI);
                case 2 -> toggleTorch(context);
                case 3 -> Reflect.call(commandQueue(), "animateExpandNotificationsPanel");
            }
        });
    }

    private void toggleTorch(Context context) throws android.hardware.camera2.CameraAccessException {
        CameraManager camera = context.getSystemService(CameraManager.class);
        for (String id : camera.getCameraIdList()) {
            if (Boolean.TRUE.equals(camera.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE))) {
                camera.setTorchMode(id, !torch);
                torch = !torch;
                return;
            }
        }
    }

    private void showPanel(Context context, String title, CharSequence[] entries, boolean left,
            PanelAction perform) {
        if (panel != null) panel.dismiss();
        panel = new AlertDialog.Builder(context)
                .setTitle(title)
                .setItems(entries, (dialog, index) -> main.post(() -> {
                    try {
                        perform.select(index);
                    } catch (Exception error) {
                        failure(context, error);
                    }
                })).create();
        var window = panel.getWindow();
        window.setType(TYPE_STATUS_BAR_SUB_PANEL);
        window.setGravity(Gravity.CENTER_VERTICAL | (left ? Gravity.LEFT : Gravity.RIGHT));
        panel.show();
    }

    private void failure(Context context, Exception error) {
        Log.w(TAG, "Gesture action failed", error);
        Toast.makeText(context, "动作执行失败", Toast.LENGTH_SHORT).show();
    }

    private interface PanelAction {
        void select(int index) throws Exception;
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
