package io.github.cosidegesture;

/** Tracks one touchscreen pointer, signed edge displacement, and direction. */
final class GestureState {
    static final int HORIZONTAL = GestureGeometry.HORIZONTAL;
    private boolean tracking;
    private float startX, startY, dx, dy, backwardLimit;
    private GestureGeometry geometry;
    private int inwardDirection;

    void begin(float x, float y, float distance, float backwardLimit, boolean leftEdge,
            float upAngleDegrees, float downAngleDegrees, float minVertical) {
        inwardDirection = leftEdge ? 1 : -1;
        tracking = true;
        startX = x;
        startY = y;
        dx = dy = 0;
        this.backwardLimit = backwardLimit;
        geometry = new GestureGeometry(distance, upAngleDegrees, downAngleDegrees,
                minVertical);
    }

    void move(float x, float y, int pointerCount) {
        dx = (x - startX) * inwardDirection;
        dy = y - startY;
        if (pointerCount != 1 || !Float.isFinite(dx) || !Float.isFinite(dy)
                || dx < -backwardLimit) cancel();
    }

    boolean ready() {
        return tracking && geometry.ready(dx, dy);
    }

    boolean readyForFan(float distance) {
        return tracking && dx > 0f && travelDistance() >= distance;
    }

    int direction() {
        return dx <= 0f ? HORIZONTAL : geometry.direction(dx, dy);
    }

    float inwardDistance() { return dx; }
    float verticalDelta() { return dy; }
    float travelDistance() { return (float) Math.hypot(dx, dy); }
    float angleDegrees() { return (float) Math.toDegrees(Math.atan2(dy, dx)); }

    boolean isTracking() { return tracking; }

    void cancel() { tracking = false; }
}
