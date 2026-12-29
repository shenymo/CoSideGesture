package io.github.cosidegesture;

import android.content.SharedPreferences;
import java.util.Map;

final class Settings {
    static final String PREFS = "cosidegesture";
    static final String ENABLED = "enabled";
    static final String HOME_GESTURES = "home_gestures";
    static final String FAN = "fan";
    static final String CORNERS = "corners";
    static final String CORNER_WIDTH = "corner_width_dp";
    static final String CORNER_HEIGHT = "corner_height_dp";
    static final int MIN_CORNER_WIDTH = 8;
    static final int MAX_CORNER_WIDTH = 80;
    static final int DEFAULT_CORNER_WIDTH = 24;
    static final int MIN_CORNER_LENGTH = 24;
    static final int MAX_CORNER_LENGTH = 200;
    static final int DEFAULT_CORNER_HEIGHT = 96;
    static final String SPLIT = "split";
    static final String FAR = "far";
    static final String CORNER_SPLIT = "corner_split";
    static final String CORNER_FAR = "corner_far_enabled";
    static final String PREVIEW = "preview";
    static final String ANIMATION = "side_back_animation_style";
    static final int RIBBON = 0;
    static final int FLOATING_ARROW = 1;
    static final int NATIVE_SLANT = 2;
    static final String HAPTIC = "haptic";
    static final String RELEASE = "release";

    static final String[] SIDE_DISTANCE = {"side_near", "side_middle", "side_far"};
    static final int[] SIDE_DEFAULT = {140, 280, 360};
    static final String[] CORNER_DISTANCE = {"corner_near", "corner_middle", "corner_far"};
    static final int[] CORNER_DEFAULT = {80, 180, 280};
    static final String FAN_OUTER = "fan_outer";
    static final String UP_ANGLE = "up_angle";
    static final String DOWN_ANGLE = "down_angle";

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

        private static final Action[] VALUES = values();

        static Action fromId(int id) {
            return id >= 0 && id < VALUES.length ? VALUES[id] : SYSTEM;
        }

        boolean hasTarget() {
            return this == OPEN_APP || this == OPEN_ACTIVITY || this == OPEN_LINK || this == INTENT_URI;
        }
    }

    static String slot(boolean left, boolean fan, boolean corner, int tier, int zone) {
        String kind = corner ? "corner" : fan ? "fan" : "direction";
        return kind + (left ? "_left_" : "_right_") + tier + "_" + zone;
    }

    static int actionId(Map<String, ?> values, String slot, int fallback) {
        Object value = values.get(slot);
        if (value instanceof Integer id) return id;
        if (value instanceof String name) return Action.valueOf(name).ordinal();
        return fallback;
    }

    static void migrate(SharedPreferences prefs) {
        if (prefs.getBoolean("editor_preferences", false)) return;
        var values = prefs.getAll();
        var editor = prefs.edit();
        var targets = SideGestureTargetStore.parse(SideGestureTargetStore.readRaw(prefs));
        for (String[][] groups : new String[][][]{SettingsStore.SIDE_GESTURE_ACTION_KEYS,
                SettingsStore.CORNER_GESTURE_ACTION_KEYS, SettingsStore.SIDE_GESTURE_FAN_ACTION_KEYS}) {
            for (String[] group : groups) {
                for (String key : group) {
                    Object value = values.get(key);
                    if (!(value instanceof String name)) {
                        if (value == null && !values.isEmpty()) {
                            editor.putInt(key, SettingsStore.SIDE_GESTURE_ACTION_SYSTEM);
                        }
                        continue;
                    }
                    Action action = Action.valueOf(name);
                    int id = action.ordinal();
                    String target = prefs.getString(key + "_target", "");
                    if (action.hasTarget() && !target.isEmpty()) {
                        id = SideGestureTargetStore.nextId(targets);
                        targets.add(new SideGestureTargetStore.Target(id, action.ordinal(), target, target, ""));
                    }
                    editor.putInt(key, id).remove(key + "_target");
                }
            }
        }
        editor.putBoolean(CORNER_SPLIT, prefs.getBoolean(SPLIT, false));
        editor.putBoolean(CORNER_FAR, prefs.getBoolean(FAR, false));
        editor.putString(SettingsStore.KEY_SIDE_GESTURE_TARGETS_JSON, SideGestureTargetStore.encode(targets));
        editor.putBoolean("editor_preferences", true).apply();
    }

    static int[] distances(SharedPreferences prefs, boolean corner) {
        String[] keys = corner ? CORNER_DISTANCE : SIDE_DISTANCE;
        int[] defaults = corner ? CORNER_DEFAULT : SIDE_DEFAULT;
        int near = prefs.getInt(keys[0], defaults[0]);
        int middle = Math.max(near + 1, prefs.getInt(keys[1], defaults[1]));
        int far = Math.max(middle + 1, prefs.getInt(keys[2], defaults[2]));
        return new int[]{near, middle, far};
    }

    static String boundaryKey(boolean left, int tier, int index) {
        return "angle_" + left + "_" + tier + "_" + index;
    }
}
