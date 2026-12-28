package io.github.cosidegesture;

import android.content.ComponentName;

final class RecentTaskCard {
    final int taskId;
    final int userId;
    final String description;
    final ComponentName component;
    final String lockPackageName;

    RecentTaskCard(int taskId, int userId, String description, ComponentName component,
            String lockPackageName) {
        this.taskId = taskId;
        this.userId = userId;
        this.description = description;
        this.component = component;
        this.lockPackageName = lockPackageName;
    }

    boolean sameTask(RecentTaskCard other) {
        return taskId == other.taskId && userId == other.userId
                && lockPackageName.equals(other.lockPackageName);
    }
}
