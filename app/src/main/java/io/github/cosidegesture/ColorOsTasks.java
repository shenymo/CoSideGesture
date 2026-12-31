package io.github.cosidegesture;

import android.app.ActivityManager;
import android.app.TaskInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.LauncherApps;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.UserHandle;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class ColorOsTasks {
    private static final String TAG = "CoSideTasks";
    private static final String ATHENA_PACKAGE = "com.oplus.athena";
    private static final String ACTION_CLEAN_RUNNING = "oplus.intent.action.REQUEST_APP_CLEAN_RUNNING";
    private static final String ACTION_CLEAR_SPEC_APP = "oplus.intent.action.REQUEST_CLEAR_SPEC_APP";
    private static final String CALLER_RECENTS = "com.oplus.recents";
    private static final long ATHENA_CLEAR_SETTLE_MS = 180L;

    private static java.lang.reflect.Method sGetRecentTasks;
    private static java.lang.reflect.Method sRemoveTask;
    private static java.lang.reflect.Method sGetCurrentUser;
    private static java.lang.reflect.Method sActivityType;
    private static java.lang.reflect.Method sGetUserId;
    private static java.lang.reflect.Field sUserId;
    private static java.lang.reflect.Field sDisplayId;
    private final Context context;
    private final SharedPreferences prefs;

    ColorOsTasks(Context context) {
        this.context = context;
        prefs = context.getSharedPreferences("cosidegesture_task_switcher", Context.MODE_PRIVATE);
    }

    Set<String> lockedApps() {
        return new HashSet<>(prefs.getStringSet("locked_apps", Set.of()));
    }

    void saveLocks(Set<String> locked) {
        prefs.edit().putStringSet("locked_apps", new HashSet<>(locked)).apply();
    }

    static String lockKey(RecentTaskCard card) {
        return card.lockPackageName + ":" + card.userId;
    }

    private static void ensureReflection(Object service) throws ReflectiveOperationException {
        if (sGetRecentTasks == null) {
            sGetRecentTasks = Reflect.method(service.getClass(), "getRecentTasks",
                    int.class, int.class, int.class);
        }
        if (sRemoveTask == null) {
            sRemoveTask = Reflect.method(service.getClass(), "removeTask", int.class);
        }
        if (sUserId == null) sUserId = Reflect.field(TaskInfo.class, "userId");
        if (sDisplayId == null) sDisplayId = Reflect.field(TaskInfo.class, "displayId");
        if (sActivityType == null) sActivityType = Reflect.method(TaskInfo.class, "getActivityType");
        if (sGetUserId == null) sGetUserId = Reflect.method(UserHandle.class, "getIdentifier");
        if (sGetCurrentUser == null) sGetCurrentUser = Reflect.method(ActivityManager.class, "getCurrentUser");
    }

    List<RecentTaskCard> recentTasks() throws ReflectiveOperationException {
        Object service = SystemActions.activityTaskService();
        ensureReflection(service);
        int currentUser = (int) sGetCurrentUser.invoke(null);
        List<Integer> users = new ArrayList<>();
        users.add(currentUser);
        var launcher = context.getSystemService(LauncherApps.class);
        if (launcher != null) {
            for (UserHandle profile : launcher.getProfiles()) {
                int id = (int) sGetUserId.invoke(profile);
                if (id != currentUser) users.add(id);
            }
        }
        List<RecentTaskCard> cards = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        for (int user : users) {
            Object slice = sGetRecentTasks.invoke(service, 32, ActivityManager.RECENT_IGNORE_UNAVAILABLE, user);
            for (Object value : (List<?>) Reflect.call(slice, "getList")) {
                var info = (ActivityManager.RecentTaskInfo) value;
                int id = info.persistentId >= 0 ? info.persistentId : info.taskId;
                if (sDisplayId.getInt(info) == 0 && (int) sActivityType.invoke(info) == 1) {
                    addTask(cards, seen, info, id, sUserId.getInt(info));
                }
            }
        }
        var manager = context.getSystemService(ActivityManager.class);
        for (ActivityManager.RunningTaskInfo info : manager.getRunningTasks(32)) {
            int user = sUserId.getInt(info);
            if (users.contains(user) && sDisplayId.getInt(info) == 0 && (int) sActivityType.invoke(info) == 1) {
                addTask(cards, seen, info, info.taskId, user);
            }
        }
        return cards;
    }

    private static void addTask(List<RecentTaskCard> cards, Set<Integer> seen, TaskInfo info,
            int taskId, int userId) {
        if (taskId < 0 || info.baseIntent == null
                || (info.baseIntent.getFlags() & Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS) != 0) return;
        ComponentName base = info.baseIntent.getComponent();
        ComponentName component = info.topActivity != null ? info.topActivity
                : info.baseActivity != null ? info.baseActivity : base;
        if (component == null || "com.android.systemui".equals(component.getPackageName())
                || !seen.add(taskId)) return;
        String label = info.taskDescription == null ? null : info.taskDescription.getLabel();
        String lockPackage = base == null ? component.getPackageName() : base.getPackageName();
        cards.add(new RecentTaskCard(taskId, userId,
                label == null || label.isEmpty() ? component.getPackageName() : label,
                component, lockPackage));
    }

    void remove(RecentTaskCard target) throws ReflectiveOperationException {
        for (RecentTaskCard card : recentTasks()) {
            if (!card.sameTask(target)) continue;
            Object service = SystemActions.activityTaskService();
            ensureReflection(service);
            boolean removed = (boolean) sRemoveTask.invoke(service, card.taskId);
            requestAthenaClearTask(card);
            if (!removed) {
                throw new IllegalStateException("Cannot remove task " + card.taskId);
            }
            return;
        }
    }

    void clearUnlocked(Set<String> locked) throws ReflectiveOperationException {
        Object service = SystemActions.activityTaskService();
        ensureReflection(service);
        Set<Integer> visible = new HashSet<>();
        for (ActivityManager.RunningTaskInfo task :
                context.getSystemService(ActivityManager.class).getRunningTasks(32)) {
            if (sDisplayId.getInt(task) != 0) continue;
            int type = (int) sActivityType.invoke(task);
            if (type == 2 || visible.size() == 2) break;
            if (type == 1 && task.isVisible()) visible.add(task.taskId);
        }
        List<RecentTaskCard> toRemove = new ArrayList<>();
        List<RecentTaskCard> toKeep = new ArrayList<>();
        Set<Integer> removeIds = new HashSet<>();
        for (RecentTaskCard card : recentTasks()) {
            if (locked.contains(lockKey(card)) || visible.contains(card.taskId)) {
                toKeep.add(card);
            } else {
                toRemove.add(card);
                removeIds.add(card.taskId);
            }
        }
        if (toRemove.isEmpty()) return;

        boolean athenaRequested = requestAthenaClearAll(toKeep, locked);
        if (athenaRequested) {
            SystemClock.sleep(ATHENA_CLEAR_SETTLE_MS);
        }

        boolean failed = false;
        List<RecentTaskCard> remaining = athenaRequested ? recentTasks() : toRemove;
        for (RecentTaskCard card : remaining) {
            if (removeIds.contains(card.taskId)) {
                boolean removed = (boolean) sRemoveTask.invoke(service, card.taskId);
                if (!removed && !athenaRequested) {
                    failed = true;
                }
            }
        }
        if (failed) throw new IllegalStateException("Some tasks could not be removed");
    }

    private static boolean isDirectAthenaClearSupported() {
        try {
            Class<?> sysProps = Class.forName("android.os.SystemProperties");
            return (boolean) Reflect.method(sysProps, "getBoolean", String.class, boolean.class)
                    .invoke(null, "sys.oplus.athena.direct_clear_request_support", false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean requestAthenaSceneClean(Bundle clearParams) {
        try {
            Bundle sceneBundle = new Bundle();
            sceneBundle.putString("action", "SCENE_SPECIAL_REQUEST");
            sceneBundle.putString("policy", "clean");
            sceneBundle.putBundle("clear_params", clearParams);
            Class<?> clientClass = Class.forName("com.oplus.osense.OsenseResEventClient");
            Object client = Reflect.method(clientClass, "getInstance").invoke(null);
            Reflect.method(clientClass, "requestSceneAction", Bundle.class).invoke(client, sceneBundle);
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "OsenseResEventClient clean request failed, falling back to service", error);
            return false;
        }
    }

    private boolean requestAthenaClearAll(List<RecentTaskCard> keptCards, Set<String> locked) {
        Set<String> filterPackages = new LinkedHashSet<>();
        for (RecentTaskCard card : keptCards) {
            if (card.lockPackageName != null && !card.lockPackageName.isEmpty()) {
                filterPackages.add(card.lockPackageName);
            }
        }
        for (String key : locked) {
            int sep = key.lastIndexOf(':');
            String pkg = sep > 0 ? key.substring(0, sep) : key;
            if (!pkg.isEmpty()) filterPackages.add(pkg);
        }

        boolean singleKept = keptCards.size() == 1 && filterPackages.size() == 1;
        RecentTaskCard singleCard = singleKept ? keptCards.get(0) : null;
        ArrayList<String> filterList = singleKept || filterPackages.isEmpty()
                ? null : new ArrayList<>(filterPackages);

        if (isDirectAthenaClearSupported()) {
            Bundle params = new Bundle();
            params.putString("action", ACTION_CLEAN_RUNNING);
            params.putString("caller_package", CALLER_RECENTS);
            params.putBoolean("IsShowCleanFinishToast", false);
            params.putBoolean("clear_task", true);
            params.putBoolean("clear_system", true);
            params.putBoolean("clean_trash", true);
            if (singleCard != null) {
                params.putString("KillAppFilterName", singleCard.lockPackageName);
                params.putInt("KillAppFilterUserId", singleCard.userId);
                params.putInt("KillAppFilterTaskId", singleCard.taskId);
                if (singleCard.component != null) {
                    params.putString("KillAppFilterActivityName", singleCard.component.getClassName());
                }
            } else if (filterList != null) {
                params.putStringArrayList("filterapplist", filterList);
            }
            if (requestAthenaSceneClean(params)) {
                return true;
            }
        }

        try {
            Intent intent = new Intent(ACTION_CLEAN_RUNNING);
            intent.setPackage(ATHENA_PACKAGE);
            intent.putExtra("caller_package", CALLER_RECENTS);
            intent.putExtra("IsShowCleanFinishToast", false);
            intent.putExtra("clear_task", true);
            intent.putExtra("clear_system", true);
            intent.putExtra("clean_trash", true);
            if (singleCard != null) {
                intent.putExtra("KillAppFilterName", singleCard.lockPackageName);
                intent.putExtra("KillAppFilterUserId", singleCard.userId);
                intent.putExtra("KillAppFilterTaskId", singleCard.taskId);
                if (singleCard.component != null) {
                    intent.putExtra("KillAppFilterActivityName", singleCard.component.getClassName());
                }
            } else if (filterList != null) {
                intent.putStringArrayListExtra("filterapplist", filterList);
            }
            Context appContext = context.getApplicationContext();
            (appContext != null ? appContext : context).startService(intent);
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "Cannot start com.oplus.athena clear-all service", error);
            return false;
        }
    }

    private void requestAthenaClearTask(RecentTaskCard card) {
        requestAthenaClearTask(context, card.taskId, card.userId, card.lockPackageName,
                card.component != null ? card.component.getClassName() : "");
    }

    static void requestAthenaClearTask(Context context, int taskId, int userId,
            String packageName, String className) {
        if (packageName == null || packageName.isEmpty()) return;
        String safeClassName = className != null ? className : "";
        if (isDirectAthenaClearSupported()) {
            Bundle params = new Bundle();
            params.putString("action", ACTION_CLEAR_SPEC_APP);
            params.putString("caller_package", CALLER_RECENTS);
            params.putInt("type", 13);
            ArrayList<String> list = new ArrayList<>(1);
            list.add("-1|" + userId + "|" + packageName + "|" + safeClassName + "|" + taskId);
            params.putStringArrayList("list", list);
            if (requestAthenaSceneClean(params)) {
                return;
            }
        }

        try {
            Intent intent = new Intent(ACTION_CLEAR_SPEC_APP);
            intent.setPackage(ATHENA_PACKAGE);
            intent.putExtra("caller_package", CALLER_RECENTS);
            intent.putExtra("type", 13);
            ArrayList<String> list = new ArrayList<>(1);
            list.add("-1|" + userId + "|" + packageName + "|" + safeClassName);
            intent.putStringArrayListExtra("list", list);
            Context appContext = context.getApplicationContext();
            (appContext != null ? appContext : context).startService(intent);
        } catch (Throwable error) {
            Log.w(TAG, "Cannot start com.oplus.athena single-task clear service for task=" + taskId, error);
        }
    }
}
