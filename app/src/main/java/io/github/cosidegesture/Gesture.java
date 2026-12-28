package io.github.cosidegesture;

import android.content.SharedPreferences;
import android.view.MotionEvent;

final class Gesture {
    private final GestureState state = new GestureState();
    private final boolean left;
    private final boolean corner;
    private final boolean fan;
    private final boolean split;
    private final boolean far;
    private final boolean release;
    private final float nearDistance;
    private final float middleDistance;
    private final float farDistance;
    private final int[][] boundaries = new int[2][];
    private final Selection[][] selections = new Selection[3][];
    private int fanTier = -1;
    private int fanZone = -1;
    final long downTime;
    Selection preview;
    boolean consumed;
    boolean actionReady;

    record Selection(Settings.Action action, String target) { }

    Gesture(SharedPreferences prefs, MotionEvent down, float density, boolean left, boolean corner) {
        this.left = left;
        this.corner = corner;
        downTime = down.getDownTime();
        fan = !corner && prefs.getBoolean(Settings.FAN, false);
        split = fan || prefs.getBoolean(Settings.SPLIT, false);
        far = split && prefs.getBoolean(Settings.FAR, false);
        release = corner || split || prefs.getBoolean(Settings.RELEASE, true);
        int[] distances = Settings.distances(prefs, corner);
        nearDistance = distances[0] * density;
        middleDistance = split ? distances[1] * density : Float.POSITIVE_INFINITY;
        farDistance = fan ? middleDistance + prefs.getInt(Settings.FAN_OUTER, 80) * density
                : far ? distances[2] * density : Float.POSITIVE_INFINITY;
        float up = prefs.getInt(Settings.UP_ANGLE, 24);
        float downAngle = prefs.getInt(Settings.DOWN_ANGLE, 24);
        state.begin(down.getX(), down.getY(), nearDistance, 12 * density, left,
                up, downAngle, 24 * density);
        for (int tier = 0; tier < selections.length; tier++) {
            if (fan && tier < 2) boundaries[tier] = Settings.fanBoundaries(prefs, left, tier);
            int count = corner ? 1 : !fan ? 3 : Settings.FAN_BOUNDARIES[tier].length + 1;
            selections[tier] = new Selection[count];
            for (int zone = 0; zone < count; zone++) {
                String slot = Settings.slot(left, fan, corner, tier, zone);
                selections[tier][zone] = new Selection(Settings.action(prefs, slot),
                        Settings.target(prefs, slot));
            }
        }
    }

    Selection update(MotionEvent event) {
        for (int i = 0; i < event.getHistorySize(); i++) {
            state.move(event.getHistoricalX(i), event.getHistoricalY(i), event.getPointerCount());
            select();
        }
        state.move(event.getX(), event.getY(), event.getPointerCount());
        return select();
    }

    boolean atReleaseOnly() {
        return release;
    }

    boolean isCorner() {
        return corner;
    }

    boolean isLeft() {
        return left;
    }

    boolean hasBindings() {
        int tierCount = fan || far ? 3 : split ? 2 : 1;
        for (int tier = 0; tier < tierCount; tier++) {
            for (Selection selection : selections[tier]) {
                if (selection.action() != Settings.Action.SYSTEM) return true;
            }
        }
        return false;
    }

    private Selection select() {
        if (corner && !(state.verticalDelta() < -state.inwardDistance() * .5f)) return null;
        if (!(fan || corner ? state.readyForFan(nearDistance) : state.ready())) return null;
        float distance = state.travelDistance();
        int tier = distance >= farDistance ? 2 : distance >= middleDistance ? 1 : 0;
        int zone = corner ? 0 : fan ? fanZone(tier) : state.direction();
        return selections[tier][zone];
    }

    private int fanZone(int tier) {
        int[] ends = tier == 2 ? Settings.FAN_BOUNDARIES[2] : boundaries[tier];
        float angle = state.angleDegrees();
        int zone = 0;
        while (zone < ends.length && angle >= ends[zone]) zone++;
        if (fanTier == tier && zone != fanZone) {
            int boundary = zone > fanZone ? fanZone : zone;
            if (Math.abs(angle - ends[boundary]) < 3f) zone = fanZone;
        }
        fanTier = tier;
        fanZone = zone;
        return zone;
    }
}
