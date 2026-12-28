package io.github.cosidegesture;

import android.content.SharedPreferences;

final class SettingsStore {
    static final int[] FAN_OUTER_BOUNDARIES = {0};
    static final int SIDE_GESTURE_SHORT = 0;
    static final int SIDE_GESTURE_LONG = 1;
    static final int SIDE_GESTURE_FAR = 2;
    static final int SIDE_GESTURE_INHERIT_LONG = -1;

    static final int SIDE_GESTURE_ACTION_SYSTEM = 0;
    static final int SIDE_GESTURE_ACTION_NONE = 1;
    static final int SIDE_GESTURE_ACTION_BACK = 2;
    static final int SIDE_GESTURE_ACTION_HOME = 3;
    static final int SIDE_GESTURE_ACTION_RECENTS = 4;
    static final int SIDE_GESTURE_ACTION_TASK_SWITCHER = 5;
    static final int SIDE_GESTURE_ACTION_QUICK_TOOLS = 6;
    static final int SIDE_GESTURE_ACTION_APP_LAUNCHER = 7;
    static final int SIDE_GESTURE_ACTION_LOCK_SCREEN = 8;
    static final int SIDE_GESTURE_ACTION_END_CURRENT_TASK = 9;
    static final int SIDE_GESTURE_ACTION_OPEN_APP = 10;
    static final int SIDE_GESTURE_ACTION_OPEN_ACTIVITY = 11;
    static final int SIDE_GESTURE_ACTION_OPEN_SCHEME_URL = 12;
    static final int SIDE_GESTURE_ACTION_OPEN_INTENT_URI = 13;
    static final int SIDE_GESTURE_ACTION_WELT_WINDOW = 14;
    static final int SIDE_GESTURE_ACTION_WINDOWMODE_PANEL = 15;

    static final String KEY_SIDE_GESTURE_TARGETS_JSON = "custom_actions";
    static final String KEY_ASSISTANT_GESTURE_DISTANCE_DP = Settings.SIDE_DISTANCE[0];
    static final String KEY_ASSISTANT_GESTURE_LONG_DISTANCE_DP = Settings.SIDE_DISTANCE[1];
    static final String KEY_ASSISTANT_GESTURE_FAR_DISTANCE_DP = Settings.SIDE_DISTANCE[2];
    static final String KEY_CORNER_GESTURE_DISTANCE_DP = Settings.CORNER_DISTANCE[0];
    static final String KEY_CORNER_GESTURE_LONG_DISTANCE_DP = Settings.CORNER_DISTANCE[1];
    static final String KEY_CORNER_GESTURE_FAR_DISTANCE_DP = Settings.CORNER_DISTANCE[2];
    static final String KEY_ASSISTANT_GESTURE_DISTANCE_SPLIT_ENABLED = Settings.SPLIT;
    static final String KEY_ASSISTANT_GESTURE_FAR_ENABLED = Settings.FAR;
    static final String KEY_CORNER_GESTURE_SPLIT_ENABLED = Settings.CORNER_SPLIT;
    static final String KEY_CORNER_GESTURE_FAR_ENABLED = Settings.CORNER_FAR;
    static final String KEY_ASSISTANT_GESTURE_UP_ANGLE = "up_angle_tenths";
    static final String KEY_ASSISTANT_GESTURE_DOWN_ANGLE = "down_angle_tenths";
    static final String KEY_ASSISTANT_GESTURE_MIN_VERTICAL_DP = "min_vertical";
    static final String KEY_SIDE_GESTURE_FAN_CORNER_DISTANCE_DP = Settings.FAN_OUTER;

    static final int DEFAULT_ASSISTANT_GESTURE_DISTANCE_DP = Settings.SIDE_DEFAULT[0];
    static final int DEFAULT_ASSISTANT_GESTURE_LONG_DISTANCE_DP = Settings.SIDE_DEFAULT[1];
    static final int DEFAULT_CORNER_GESTURE_DISTANCE_DP = Settings.CORNER_DEFAULT[0];
    static final int DEFAULT_CORNER_GESTURE_LONG_DISTANCE_DP = Settings.CORNER_DEFAULT[1];
    static final int DEFAULT_CORNER_GESTURE_FAR_DISTANCE_DP = Settings.CORNER_DEFAULT[2];
    static final boolean DEFAULT_ASSISTANT_GESTURE_DISTANCE_SPLIT_ENABLED = false;
    static final int DEFAULT_ASSISTANT_GESTURE_UP_ANGLE = 240;
    static final int DEFAULT_ASSISTANT_GESTURE_DOWN_ANGLE = 240;
    static final int DEFAULT_ASSISTANT_GESTURE_MIN_VERTICAL_DP = 24;
    static final int DEFAULT_SIDE_GESTURE_FAN_CORNER_DISTANCE_DP = 80;
    static final int DEFAULT_SIDE_GESTURE_FAN_SHORT_BOUNDARY_1 = -250;
    static final int DEFAULT_SIDE_GESTURE_FAN_SHORT_BOUNDARY_2 = 250;
    static final int DEFAULT_SIDE_GESTURE_FAN_LONG_BOUNDARY_1 = -600;
    static final int DEFAULT_SIDE_GESTURE_FAN_LONG_BOUNDARY_2 = -300;
    static final int DEFAULT_SIDE_GESTURE_FAN_LONG_BOUNDARY_3 = 0;
    static final int DEFAULT_SIDE_GESTURE_FAN_LONG_BOUNDARY_4 = 300;

    static final int MIN_ASSISTANT_GESTURE_DISTANCE_DP = 0;
    static final int MAX_ASSISTANT_GESTURE_DISTANCE_DP = 240;
    static final int MIN_ASSISTANT_GESTURE_LONG_DISTANCE_DP = 0;
    static final int MAX_ASSISTANT_GESTURE_LONG_DISTANCE_DP = 480;
    static final int MAX_ASSISTANT_GESTURE_FAR_DISTANCE_DP = 720;
    static final int MIN_ASSISTANT_GESTURE_ANGLE = 50;
    static final int MAX_ASSISTANT_GESTURE_ANGLE = 800;
    static final int MIN_ASSISTANT_GESTURE_MIN_VERTICAL_DP = 0;
    static final int MAX_ASSISTANT_GESTURE_MIN_VERTICAL_DP = 120;

    static final String[][] SIDE_GESTURE_ACTION_KEYS = actionKeys(false, false, 3, 3, 3);
    static final String[][] CORNER_GESTURE_ACTION_KEYS = actionKeys(false, true, 1, 1, 1);
    static final String[][] SIDE_GESTURE_FAN_ACTION_KEYS = actionKeys(true, false, 3, 5, 2);
    static final String[][] SIDE_GESTURE_FAN_SHORT_BOUNDARY_KEYS = boundaryKeys(0, 2);
    static final String[][] SIDE_GESTURE_FAN_LONG_BOUNDARY_KEYS = boundaryKeys(1, 4);

    private static String[][] actionKeys(boolean fan, boolean corner, int... counts) {
        String[][] groups = new String[3][];
        for (int tier = 0; tier < counts.length; tier++) {
            int count = counts[tier];
            groups[tier] = new String[2 * count];
            for (int slot = 0; slot < groups[tier].length; slot++) {
                groups[tier][slot] = Settings.slot(slot < count, fan, corner, tier, slot % count);
            }
        }
        return groups;
    }

    private static String[][] boundaryKeys(int tier, int count) {
        String[][] keys = new String[2][count];
        for (int side = 0; side < 2; side++) {
            for (int index = 0; index < count; index++) {
                keys[side][index] = Settings.boundaryKey(side == 0, tier, index) + "_tenths";
            }
        }
        return keys;
    }

    static String sideGestureActionKey(int tier, int slot) {
        return SIDE_GESTURE_ACTION_KEYS[tier][slot];
    }

    static String cornerGestureActionKey(int tier, int slot) {
        return CORNER_GESTURE_ACTION_KEYS[tier][slot];
    }

    static int readInt(SharedPreferences prefs, String key, int fallback) {
        return prefs.getInt(key, fallback);
    }

    static boolean readBoolean(SharedPreferences prefs, String key, boolean fallback) {
        return prefs.getBoolean(key, fallback);
    }

    static int[][] readSideGestureActions(SharedPreferences prefs, boolean resolve) {
        return readActions(prefs, SIDE_GESTURE_ACTION_KEYS, SIDE_GESTURE_FAR, resolve);
    }

    static int[][] readCornerGestureActions(SharedPreferences prefs, boolean resolve) {
        return readActions(prefs, CORNER_GESTURE_ACTION_KEYS, SIDE_GESTURE_LONG, resolve);
    }

    static int[][] readSideGestureFanActions(SharedPreferences prefs) {
        return readActions(prefs, SIDE_GESTURE_FAN_ACTION_KEYS, SIDE_GESTURE_FAR + 1, false);
    }

    private static int[][] readActions(SharedPreferences prefs, String[][] keys, int inheritFrom,
            boolean resolve) {
        var values = prefs.getAll();
        int[][] actions = new int[keys.length][];
        for (int tier = 0; tier < keys.length; tier++) {
            actions[tier] = new int[keys[tier].length];
            for (int slot = 0; slot < keys[tier].length; slot++) {
                int fallback = tier >= inheritFrom ? SIDE_GESTURE_INHERIT_LONG : SIDE_GESTURE_ACTION_SYSTEM;
                int action = Settings.actionId(values, keys[tier][slot], fallback);
                actions[tier][slot] = resolve && tier > 0 && action == SIDE_GESTURE_INHERIT_LONG
                        ? actions[tier - 1][slot] : action;
            }
        }
        return actions;
    }

    static int readSideGestureFarDistance(SharedPreferences prefs, int middle) {
        return Math.max(middle + 1, prefs.getInt(KEY_ASSISTANT_GESTURE_FAR_DISTANCE_DP,
                Settings.SIDE_DEFAULT[2]));
    }

    static int[] readSideGestureFanBoundaries(SharedPreferences prefs, String[] keys, int[] defaults) {
        int[] values = new int[defaults.length];
        for (int i = 0; i < keys.length; i++) {
            String legacyKey = keys[i].substring(0, keys[i].length() - "_tenths".length());
            values[i] = prefs.getInt(keys[i], prefs.getInt(legacyKey, defaults[i] / 10) * 10);
        }
        return values;
    }

    static int sideGestureFanZone(float angle, int[] boundaries) {
        int zone = 0;
        while (zone < boundaries.length && Math.round(angle * 10f) >= boundaries[zone]) zone++;
        return zone;
    }

    static int sideGestureTier(float distance, float middle, float far) {
        return distance >= far ? 2 : distance >= middle ? 1 : 0;
    }
}
