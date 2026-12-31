package io.github.cosidegesture;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.AlertDialog;
import android.app.TaskInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.LauncherApps;
import android.content.pm.ResolveInfo;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.util.Log;
import android.view.Gravity;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class SystemActions {
    private static final String TAG = "CoSideGesture";
    private static final int TYPE_STATUS_BAR_SUB_PANEL = 2017;
    private static final long END_TASK_BACKGROUND_WAIT_MAX_MS = 300L;
    private static final long END_TASK_BACKGROUND_POLL_MS = 25L;
    private static final ExecutorService CLEANUP_WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "CoSideEndTask");
        thread.setDaemon(true);
        return thread;
    });
    private final ClassLoader loader;
    private final Handler main = new Handler(Looper.getMainLooper());
    private AlertDialog panel;
    private Context popupContext;
    private Context moduleContext;
    private RecentTaskSwitcher.Popup taskSwitcher;
    private AppLauncherPanel.Popup appLauncher;
    private FloatingWindowPicker.Popup floatingPicker;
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

    void run(Context context, Gesture.Selection selection, boolean left, float anchorY) {
        main.post(() -> {
            try {
                switch (selection.action()) {
                    case BACK -> key(KeyEvent.KEYCODE_BACK);
                    case HOME -> key(KeyEvent.KEYCODE_HOME);
                    case RECENTS -> Reflect.call(commandQueue(), "toggleRecentApps");
                    case LOCK -> Reflect.method(PowerManager.class, "goToSleep", long.class)
                            .invoke(context.getSystemService(PowerManager.class), SystemClock.uptimeMillis());
                    case END_TASK -> endCurrentTask(context);
                    case OPEN_APP, OPEN_ACTIVITY, OPEN_LINK, INTENT_URI -> {
                        Intent intent = targetIntent(context, selection);
                        if (intent != null) context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    }
                    case APP_LAUNCHER -> {
                        preparePopupContext(context);
                        if (appLauncher == null) {
                            appLauncher = new AppLauncherPanel.Popup(context, moduleContext);
                            appLauncher.prepare();
                        }
                        appLauncher.show(left, anchorY);
                    }
                    case FLOAT_LAUNCHER -> {
                        preparePopupContext(context);
                        if (floatingPicker == null) {
                            floatingPicker = new FloatingWindowPicker.Popup(context, moduleContext);
                            floatingPicker.prepare();
                        }
                        floatingPicker.show(left);
                    }
                    case FLOAT_CURRENT -> {
                        var task = currentTask(context);
                        if (task != null) startTask(task.taskId, true);
                    }
                    case TASK_SWITCHER -> {
                        preparePopupContext(context);
                        if (taskSwitcher == null) {
                            taskSwitcher = new RecentTaskSwitcher.Popup(context, moduleContext);
                            taskSwitcher.prepare();
                        }
                        taskSwitcher.show(left, anchorY);
                    }
                    case QUICK_TOOLS -> quickTools(context, left);
                    case SYSTEM, NONE -> { }
                }
            } catch (Exception error) {
                failure(context, error);
            }
        });
    }

    private void preparePopupContext(Context context)
            throws android.content.pm.PackageManager.NameNotFoundException {
        if (panel != null) panel.dismiss();
        if (popupContext == context) return;
        Context resources = context.createPackageContext("io.github.cosidegesture", 0);
        if (taskSwitcher != null) taskSwitcher.release();
        if (appLauncher != null) appLauncher.release();
        if (floatingPicker != null) floatingPicker.release();
        taskSwitcher = null;
        appLauncher = null;
        floatingPicker = null;
        popupContext = context;
        moduleContext = resources;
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
        var task = foregroundTask(context);
        return task != null && (int) Reflect.call(task, "getActivityType") == 1 && task.taskId >= 0
                ? task : null;
    }

    private void endCurrentTask(Context context) throws ReflectiveOperationException {
        var task = currentTask(context);
        if (task == null) return;
        String packageName = taskPackageName(task);
        if ("com.android.systemui".equals(packageName)) return;

        int taskId = task.taskId;
        int userId = taskUserId(task);
        ComponentName base = task.baseIntent != null ? task.baseIntent.getComponent() : null;
        ComponentName component = task.topActivity != null ? task.topActivity
                : task.baseActivity != null ? task.baseActivity : base;
        String className = component != null ? component.getClassName() : "";

        Object service = activityTaskService();
        Reflect.method(service.getClass(), "removeTask", int.class).invoke(service, taskId);

        if (packageName == null || packageName.isEmpty()) return;
        Context appContext = context.getApplicationContext();
        Context clearContext = appContext != null ? appContext : context;
        CLEANUP_WORKER.execute(() -> {
            waitUntilTaskLeavesForeground(clearContext, taskId, packageName);
            ColorOsTasks.requestAthenaClearTask(clearContext, taskId, userId, packageName, className);
        });
    }

    private static String taskPackageName(TaskInfo task) {
        ComponentName base = task.baseIntent != null ? task.baseIntent.getComponent() : null;
        if (base != null) return base.getPackageName();
        if (task.baseIntent != null && task.baseIntent.getPackage() != null) {
            return task.baseIntent.getPackage();
        }
        if (task.baseActivity != null) return task.baseActivity.getPackageName();
        if (task.topActivity != null) return task.topActivity.getPackageName();
        return null;
    }

    private static int taskUserId(TaskInfo task) {
        try {
            return Reflect.field(TaskInfo.class, "userId").getInt(task);
        } catch (ReflectiveOperationException ignored) {
            try {
                return (int) Reflect.method(ActivityManager.class, "getCurrentUser").invoke(null);
            } catch (ReflectiveOperationException ignoredAgain) {
                return 0;
            }
        }
    }

    private static void waitUntilTaskLeavesForeground(Context context, int taskId, String packageName) {
        long deadline = SystemClock.uptimeMillis() + END_TASK_BACKGROUND_WAIT_MAX_MS;
        while (SystemClock.uptimeMillis() < deadline) {
            ActivityManager.RunningTaskInfo top = foregroundTask(context);
            if (top == null) return;
            if (top.taskId != taskId && !packageName.equals(taskPackageName(top))) return;
            SystemClock.sleep(END_TASK_BACKGROUND_POLL_MS);
        }
    }

    static boolean isHomeForeground(Context context) throws ReflectiveOperationException {
        var task = foregroundTask(context);
        return task != null && (int) Reflect.call(task, "getActivityType") == 2;
    }

    private static ActivityManager.RunningTaskInfo foregroundTask(Context context) {
        var tasks = context.getSystemService(ActivityManager.class).getRunningTasks(5);
        if (tasks.isEmpty()) return null;
        ActivityManager.RunningTaskInfo firstOnPrimary = null;
        for (ActivityManager.RunningTaskInfo task : tasks) {
            try {
                int displayId = Reflect.field(task.getClass(), "displayId").getInt(task);
                if (displayId != 0) continue;
                if (firstOnPrimary == null) firstOnPrimary = task;
                if (task.isVisible()) return task;
            } catch (ReflectiveOperationException ignored) {
                return tasks.get(0);
            }
        }
        return firstOnPrimary != null ? firstOnPrimary : tasks.get(0);
    }

    static Bundle launchOptions() {
        ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(0);
        try {
            Reflect.method(ActivityOptions.class, "setPendingIntentBackgroundActivityStartMode", int.class)
                    .invoke(options, 1);
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
        return options.toBundle();
    }

    static void launchMainActivity(Context context, ComponentName component, UserHandle user)
            throws ReflectiveOperationException {
        try {
            int existingTaskId = findExistingTaskId(context, component, user);
            if (existingTaskId >= 0) {
                startTask(existingTaskId, false);
                return;
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "startTask fallback failed for " + component, error);
        }
        Bundle options = launchOptions();
        LauncherApps launcherApps = context.getSystemService(LauncherApps.class);
        if (launcherApps != null) {
            try {
                launcherApps.startMainActivity(component, user, null, options);
                return;
            } catch (RuntimeException error) {
                Log.w(TAG, "LauncherApps.startMainActivity failed for " + component + ", falling back", error);
            }
        }
        Intent intent = Intent.makeMainActivity(component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        if (Process.myUserHandle().equals(user)) {
            context.startActivity(intent, options);
        } else {
            try {
                Reflect.method(Context.class, "startActivityAsUser", Intent.class, Bundle.class, UserHandle.class)
                        .invoke(context, intent, options, user);
            } catch (NoSuchMethodException ignored) {
                Reflect.method(Context.class, "startActivityAsUser", Intent.class, UserHandle.class)
                        .invoke(context, intent, user);
            }
        }
    }

    private static int findExistingTaskId(Context context, ComponentName component, UserHandle user)
            throws ReflectiveOperationException {
        int targetUserId = (int) Reflect.call(user, "getIdentifier");
        Object service = activityTaskService();
        var userIdField = Reflect.field(TaskInfo.class, "userId");
        var displayIdField = Reflect.field(TaskInfo.class, "displayId");
        var activityTypeMethod = Reflect.method(TaskInfo.class, "getActivityType");
        var getRecentTasks = Reflect.method(service.getClass(), "getRecentTasks",
                int.class, int.class, int.class);
        String targetPkg = component.getPackageName();
        int fallbackTaskId = -1;

        Object slice = getRecentTasks.invoke(service, 32,
                ActivityManager.RECENT_IGNORE_UNAVAILABLE, targetUserId);
        for (Object value : (java.util.List<?>) Reflect.call(slice, "getList")) {
            ActivityManager.RecentTaskInfo info = (ActivityManager.RecentTaskInfo) value;
            int id = info.persistentId >= 0 ? info.persistentId : info.taskId;
            if (id < 0 || displayIdField.getInt(info) != 0
                    || userIdField.getInt(info) != targetUserId
                    || (int) activityTypeMethod.invoke(info) != 1) {
                continue;
            }
            int match = matchTaskComponent(info, component, targetPkg);
            if (match == 2) return id;
            if (match == 1 && fallbackTaskId < 0) fallbackTaskId = id;
        }

        ActivityManager am = context.getSystemService(ActivityManager.class);
        if (am != null) {
            for (ActivityManager.RunningTaskInfo info : am.getRunningTasks(32)) {
                if (info.taskId < 0 || displayIdField.getInt(info) != 0
                        || userIdField.getInt(info) != targetUserId
                        || (int) activityTypeMethod.invoke(info) != 1) {
                    continue;
                }
                int match = matchTaskComponent(info, component, targetPkg);
                if (match == 2) return info.taskId;
                if (match == 1 && fallbackTaskId < 0) fallbackTaskId = info.taskId;
            }
        }
        return fallbackTaskId;
    }

    private static int matchTaskComponent(TaskInfo info, ComponentName target, String targetPkg) {
        ComponentName base = info.baseIntent != null ? info.baseIntent.getComponent() : null;
        if (target.equals(base) || target.equals(info.baseActivity)) return 2;
        if (base != null && targetPkg.equals(base.getPackageName())) return 1;
        if (info.baseActivity != null && targetPkg.equals(info.baseActivity.getPackageName())) return 1;
        if (info.topActivity != null && targetPkg.equals(info.topActivity.getPackageName())) return 1;
        return 0;
    }

    static Object activityTaskService() throws ReflectiveOperationException {
        return Reflect.method(Class.forName("android.app.ActivityTaskManager"), "getService").invoke(null);
    }

    static void startTask(int id, boolean floating) throws ReflectiveOperationException {
        Object service = activityTaskService();
        Bundle options = floating ? floatOptions() : null;
        int result = (int) Reflect.method(service.getClass(), "startActivityFromRecents", int.class, Bundle.class)
                .invoke(service, id, options);
        if (result < 0) throw new IllegalStateException("Cannot open task " + id + ": " + result);
    }

    static Bundle floatOptions() {
        Bundle options = new Bundle();
        options.putInt("android:activity.mZoomLaunchFlags", 4);
        options.putInt("android.activity.windowingMode", 100);
        return options;
    }

    private Intent targetIntent(Context context, Gesture.Selection selection) {
        SideGestureTargetStore.Target target = selection.target();
        if (target == null) return null;
        return switch (selection.action()) {
            case OPEN_APP -> context.getPackageManager().getLaunchIntentForPackage(target.value);
            case OPEN_ACTIVITY -> {
                ComponentName component = ComponentName.unflattenFromString(target.value);
                if (component == null) yield null;
                Intent intent = new Intent().setComponent(component);
                if (!target.action.isEmpty()) intent.setAction(target.action);
                if (!target.dataUri.isEmpty()) intent.setData(Uri.parse(target.dataUri));
                for (String line : target.extras.split("\\r?\\n")) {
                    int separator = line.indexOf('=');
                    if (separator <= 0) continue;
                    String key = line.substring(0, separator).trim();
                    if (!key.isEmpty()) intent.putExtra(key, line.substring(separator + 1).trim());
                }
                yield intent;
            }
            case OPEN_LINK -> new Intent(Intent.ACTION_VIEW, Uri.parse(target.value));
            case INTENT_URI -> {
                try {
                    yield Intent.parseUri(target.value, Intent.URI_INTENT_SCHEME);
                } catch (java.net.URISyntaxException error) {
                    yield null;
                }
            }
            default -> null;
        };
    }

    static void launchFloatingComponent(Context context, ComponentName component, UserHandle user)
            throws ReflectiveOperationException {
        try {
            int existingTaskId = findExistingTaskId(context, component, user);
            if (existingTaskId >= 0) {
                startTask(existingTaskId, true);
                return;
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "Floating startTask fallback failed for " + component, error);
        }

        Intent intent = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            Class<?> oplusIntent = Class.forName("com.oplus.content.OplusIntent");
            Reflect.method(oplusIntent, "setOplusFlags", Intent.class, int.class)
                    .invoke(null, intent, 2048);
        } catch (Throwable ignored) { }

        Bundle options = launchOptions();
        options.putInt("android:activity.mZoomLaunchFlags", 4);
        options.putInt("android.activity.windowingMode", 100);
        options.putInt("extra_window_mode", 100);

        try {
            Reflect.method(Context.class, "startActivityAsUser", Intent.class, Bundle.class, UserHandle.class)
                    .invoke(context, intent, options, user);
            return;
        } catch (Throwable error) {
            Log.w(TAG, "startActivityAsUser floating failed for " + component + ", trying OplusZoomWindowManager", error);
        }

        int userId = (int) Reflect.call(user, "getIdentifier");
        launchFloatingActivity(intent, userId, context.getPackageName());
    }

    static void launchFloatingActivity(Intent intent, int userId, String callerPackage)
            throws ReflectiveOperationException {
        Class<?> zoomManager = Class.forName("com.oplus.zoomwindow.OplusZoomWindowManager");
        Object zoom = Reflect.method(zoomManager, "getInstance").invoke(null);
        Bundle options = launchOptions();
        options.putInt("android:activity.mZoomLaunchFlags", 4);
        options.putInt("android.activity.windowingMode", 100);
        options.putInt("extra_window_mode", 100);
        Reflect.method(zoomManager, "startZoomWindow", Intent.class, Bundle.class,
                int.class, String.class).invoke(zoom, intent, options, userId, callerPackage);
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
        RecentTaskSwitcher.dismissActivePopup();
        AppLauncherPanel.dismissActivePopup();
        FloatingWindowPicker.dismissActivePopup();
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
}
