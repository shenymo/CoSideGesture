package io.github.cosidegesture;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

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
    private final float upAngle;
    private final float downAngle;
    private final int[][] boundaries = new int[2][];
    private final Selection[][] selections = new Selection[3][];
    private int fanTier = -1;
    private int fanZone = -1;
    final long downTime;
    final int touchSlop;
    final int animationStyle;
    final boolean standalone;
    private final float startY;
    Selection preview;
    boolean consumed;
    boolean actionReady;
    boolean pilfered;
    MotionEvent downEvent;

    void recycle() {
        if (downEvent != null) {
            downEvent.recycle();
            downEvent = null;
        }
    }

    boolean isTracking() {
        return state.isTracking();
    }

    static final class Selection {
        private final Settings.Action action;
        private final SideGestureTargetStore.Target target;
        private final int tier;

        Selection(Settings.Action action, SideGestureTargetStore.Target target, int tier) {
            this.action = action;
            this.target = target;
            this.tier = tier;
        }

        Settings.Action action() {
            return action;
        }

        SideGestureTargetStore.Target target() {
            return target;
        }

        int tier() {
            return tier;
        }

        String label() {
            return target != null && !target.customName.isEmpty() ? target.customName : action.label;
        }
    }

    Gesture(Context context, SharedPreferences prefs, MotionEvent down, boolean left, boolean corner,
            boolean standalone) {
        this.left = left;
        this.corner = corner;
        this.standalone = standalone;
        float density = context.getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        int style = prefs.getInt(Settings.ANIMATION, Settings.FLOATING_ARROW);
        animationStyle = (style == Settings.RIBBON || style == Settings.NATIVE_SLANT)
                ? style : Settings.FLOATING_ARROW;
        downTime = down.getDownTime();
        startY = down.getY();
        fan = !corner && prefs.getBoolean(Settings.FAN, false);
        split = fan || prefs.getBoolean(corner ? Settings.CORNER_SPLIT : Settings.SPLIT, false);
        far = split && prefs.getBoolean(corner ? Settings.CORNER_FAR : Settings.FAR, false);
        release = corner || split || prefs.getBoolean(Settings.RELEASE, true);
        int[] distances = Settings.distances(prefs, corner);
        nearDistance = distances[0] * density;
        middleDistance = split ? distances[1] * density : Float.POSITIVE_INFINITY;
        farDistance = fan ? middleDistance + prefs.getInt(Settings.FAN_OUTER, 80) * density
                : far ? distances[2] * density : Float.POSITIVE_INFINITY;
        upAngle = prefs.getInt(SettingsStore.KEY_ASSISTANT_GESTURE_UP_ANGLE,
                prefs.getInt(Settings.UP_ANGLE, 24) * 10) / 10f;
        downAngle = prefs.getInt(SettingsStore.KEY_ASSISTANT_GESTURE_DOWN_ANGLE,
                prefs.getInt(Settings.DOWN_ANGLE, 24) * 10) / 10f;
        float minimumVertical = prefs.getInt(SettingsStore.KEY_ASSISTANT_GESTURE_MIN_VERTICAL_DP, 24);
        state.begin(down.getX(), down.getY(), nearDistance, (corner ? 48 : 12) * density, left,
                upAngle, downAngle, minimumVertical * density);
        int[][] actions = corner ? SettingsStore.readCornerGestureActions(prefs, true)
                : fan ? SettingsStore.readSideGestureFanActions(prefs)
                : SettingsStore.readSideGestureActions(prefs, true);
        int side = left ? 0 : 1;
        if (fan) {
            boundaries[0] = SettingsStore.readSideGestureFanBoundaries(prefs,
                    SettingsStore.SIDE_GESTURE_FAN_SHORT_BOUNDARY_KEYS[side], new int[]{-250, 250});
            boundaries[1] = SettingsStore.readSideGestureFanBoundaries(prefs,
                    SettingsStore.SIDE_GESTURE_FAN_LONG_BOUNDARY_KEYS[side], new int[]{-600, -300, 0, 300});
        }
        var targets = SideGestureTargetStore.parse(SideGestureTargetStore.readRaw(prefs));
        for (int tier = 0; tier < selections.length; tier++) {
            int count = actions[tier].length / 2;
            selections[tier] = new Selection[count];
            for (int zone = 0; zone < count; zone++) {
                int id = actions[tier][side * count + zone];
                SideGestureTargetStore.Target target = null;
                if (SideGestureTargetStore.isDynamicAction(id)) {
                    for (var candidate : targets) {
                        if (candidate.id == id) {
                            target = candidate;
                            break;
                        }
                    }
                }
                selections[tier][zone] = new Selection(
                        Settings.Action.fromId(target == null ? id : target.type), target, tier);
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

    float anchorY(float endY) {
        return (startY + endY) / 2f;
    }

    float startY() {
        return startY;
    }

    float inwardDistance() {
        return state.isTracking() ? state.inwardDistance() : 0f;
    }

    float verticalDelta() {
        return state.verticalDelta();
    }

    float arrowAngle() {
        if (fan || corner) return state.angleDegrees();
        return switch (state.direction()) {
            case GestureGeometry.UP -> -upAngle;
            case GestureGeometry.DOWN -> downAngle;
            default -> 0f;
        };
    }

    boolean atReleaseOnly() {
        return release;
    }

    boolean isCorner() {
        return corner;
    }

    boolean movedInCorner(float distance) {
        return state.isTracking()
                && (state.inwardDistance() >= distance || state.verticalDelta() <= -distance);
    }

    boolean movedInward(float distance) {
        return state.isTracking()
                && state.inwardDistance() >= distance
                && state.inwardDistance() >= Math.abs(state.verticalDelta()) * 0.5f;
    }

    boolean isLeft() {
        return left;
    }

    int tierCount() {
        return fan || far ? 3 : split ? 2 : 1;
    }

    float tierFraction(int tier) {
        if (!state.isTracking()) return 0f;
        float distance = state.travelDistance();
        if (tier < 0) {
            return Math.max(0f, Math.min(1f, distance / Math.max(1f, nearDistance)));
        }
        if (tier == 0 && Float.isFinite(middleDistance)) {
            return Math.max(0f, Math.min(1f,
                    (distance - nearDistance) / Math.max(1f, middleDistance - nearDistance)));
        }
        if (tier == 1 && Float.isFinite(farDistance)) {
            return Math.max(0f, Math.min(1f,
                    (distance - middleDistance) / Math.max(1f, farDistance - middleDistance)));
        }
        return 0f;
    }

    boolean hasBindings() {
        int tierCount = tierCount();
        for (int tier = 0; tier < tierCount; tier++) {
            for (Selection selection : selections[tier]) {
                if (selection.action() != Settings.Action.SYSTEM) return true;
            }
        }
        return false;
    }

    private Selection select() {
        float distance;
        if (corner) {
            float upward = -state.verticalDelta();
            if (!state.isTracking() || upward <= 0f) return null;
            distance = (float) Math.hypot(Math.max(0f, state.inwardDistance()), upward);
            if (distance < nearDistance) return null;
        } else {
            if (!(fan ? state.readyForFan(nearDistance) : state.ready())) return null;
            distance = state.travelDistance();
        }
        int tier = SettingsStore.sideGestureTier(distance, middleDistance, farDistance);
        int zone = corner ? 0 : fan ? fanZone(tier) : state.direction();
        return selections[tier][zone];
    }

    private int fanZone(int tier) {
        int[] ends = tier == 2 ? SettingsStore.FAN_OUTER_BOUNDARIES : boundaries[tier];
        float angle = state.angleDegrees();
        int zone = tier == 2 ? (angle < 0f ? 0 : 1) : SettingsStore.sideGestureFanZone(angle, ends);
        if (fanTier == tier && zone != fanZone) {
            int boundary = zone > fanZone ? fanZone : zone;
            if (Math.abs(angle - ends[boundary] / 10f) < 3f) zone = fanZone;
        }
        fanTier = tier;
        fanZone = zone;
        return zone;
    }
}
