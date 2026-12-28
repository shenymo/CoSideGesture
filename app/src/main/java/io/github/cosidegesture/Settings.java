package io.github.cosidegesture;

import android.content.SharedPreferences;

final class Settings {
    static final String PREFS = "cosidegesture";
    static final String ENABLED = "enabled";
    static final String FAN = "fan";
    static final String CORNERS = "corners";
    static final String SPLIT = "split";
    static final String FAR = "far";
    static final String PREVIEW = "preview";
    static final String HAPTIC = "haptic";
    static final String RELEASE = "release";

    static final String[] SIDE_DISTANCE = {"side_near", "side_middle", "side_far"};
    static final int[] SIDE_DEFAULT = {140, 280, 360};
    static final String[] CORNER_DISTANCE = {"corner_near", "corner_middle", "corner_far"};
    static final int[] CORNER_DEFAULT = {80, 180, 280};
    static final String FAN_OUTER = "fan_outer";
    static final String UP_ANGLE = "up_angle";
    static final String DOWN_ANGLE = "down_angle";
    static final int[][] FAN_BOUNDARIES = {{-25, 25}, {-60, -30, 0, 30}, {0}};

    enum Action {
        SYSTEM("系统默认"), NONE("无动作"), BACK("返回"), HOME("主页"),
        RECENTS("最近任务"), TASK_SWITCHER("任务切换器"), QUICK_TOOLS("快捷工具"),
        APP_LAUNCHER("应用启动器"), LOCK("锁屏"), END_TASK("结束当前任务"),
        OPEN_APP("打开应用"), OPEN_ACTIVITY("打开 Activity"), OPEN_LINK("打开链接"),
        INTENT_URI("打开 Intent URI"), FLOAT_CURRENT("当前应用小窗"),
        FLOAT_LAUNCHER("小窗选择");

        final String label;

        Action(String label) {
            this.label = label;
        }

        boolean hasTarget() {
            return this == OPEN_APP || this == OPEN_ACTIVITY || this == OPEN_LINK || this == INTENT_URI;
        }
    }

    static String slot(boolean left, boolean fan, boolean corner, int tier, int zone) {
        String kind = corner ? "corner" : fan ? "fan" : "direction";
        return kind + (left ? "_left_" : "_right_") + tier + "_" + zone;
    }

    static Action action(SharedPreferences prefs, String slot) {
        return Action.valueOf(prefs.getString(slot, Action.SYSTEM.name()));
    }

    static String target(SharedPreferences prefs, String slot) {
        return prefs.getString(slot + "_target", "");
    }

    static int[] distances(SharedPreferences prefs, boolean corner) {
        String[] keys = corner ? CORNER_DISTANCE : SIDE_DISTANCE;
        int[] defaults = corner ? CORNER_DEFAULT : SIDE_DEFAULT;
        int near = prefs.getInt(keys[0], defaults[0]);
        int middle = Math.max(near + 1, prefs.getInt(keys[1], defaults[1]));
        int far = Math.max(middle + 1, prefs.getInt(keys[2], defaults[2]));
        return new int[]{near, middle, far};
    }

    static int[] fanBoundaries(SharedPreferences prefs, boolean left, int tier) {
        int[] boundaries = FAN_BOUNDARIES[tier].clone();
        if (tier == 2) return boundaries;
        for (int i = 0; i < boundaries.length; i++) {
            boundaries[i] = prefs.getInt(boundaryKey(left, tier, i), boundaries[i]);
        }
        return boundaries;
    }

    static String boundaryKey(boolean left, int tier, int index) {
        return "angle_" + left + "_" + tier + "_" + index;
    }
}
