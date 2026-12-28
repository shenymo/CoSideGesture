package io.github.cosidegesture;

final class GestureGeometry {
    static final int HORIZONTAL = 0;
    static final int UP = 1;
    static final int DOWN = 2;
    private final float distance;
    private final float upTan;
    private final float downTan;
    private final float minVertical;

    GestureGeometry(float distance, float upAngle, float downAngle, float minVertical) {
        this.distance = distance;
        upTan = (float) Math.tan(Math.toRadians(upAngle));
        downTan = (float) Math.tan(Math.toRadians(downAngle));
        this.minVertical = minVertical;
    }

    int direction(float dx, float dy) {
        if (dx <= 0f) return HORIZONTAL;
        float threshold = Math.max(minVertical, dx * (dy < 0f ? upTan : downTan));
        return Math.abs(dy) < threshold ? HORIZONTAL : dy < 0f ? UP : DOWN;
    }

    boolean ready(float dx, float dy) {
        if (dx <= 0f) return false;
        if (direction(dx, dy) == HORIZONTAL) return dx >= distance;
        return (float) Math.hypot(dx, dy) >= distance && dx >= distance * .35f;
    }
}
