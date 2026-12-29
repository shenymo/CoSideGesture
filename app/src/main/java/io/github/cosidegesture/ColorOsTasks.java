package io.github.cosidegesture;

import android.app.ActivityManager;
import android.app.TaskInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.LauncherApps;
import android.os.UserHandle;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class ColorOsTasks {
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
            if (!(boolean) Reflect.method(service.getClass(), "removeTask", int.class)
                    .invoke(service, card.taskId)) {
                throw new IllegalStateException("Cannot remove task " + card.taskId);
            }
            return;
        }
    }

    void clearUnlocked(Set<String> locked) throws ReflectiveOperationException {
        Object service = SystemActions.activityTaskService();
        var remove = Reflect.method(service.getClass(), "removeTask", int.class);
        var activityType = Reflect.method(TaskInfo.class, "getActivityType");
        var displayId = Reflect.field(TaskInfo.class, "displayId");
        Set<Integer> visible = new HashSet<>();
        for (ActivityManager.RunningTaskInfo task :
                context.getSystemService(ActivityManager.class).getRunningTasks(32)) {
            if (displayId.getInt(task) != 0) continue;
            int type = (int) activityType.invoke(task);
            if (type == 2 || visible.size() == 2) break;
            if (type == 1 && task.isVisible()) visible.add(task.taskId);
        }
        boolean failed = false;
        for (RecentTaskCard card : recentTasks()) {
            if (!locked.contains(lockKey(card)) && !visible.contains(card.taskId)) {
                failed |= !(boolean) remove.invoke(service, card.taskId);
            }
        }
        if (failed) throw new IllegalStateException("Some tasks could not be removed");
    }
}
