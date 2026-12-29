package io.github.cosidegesture;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Path;
import android.graphics.RectF;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.view.Display;
import android.view.RoundedCorner;

final class CornerRegion {
    private static final float FALLBACK_CORNER_RADIUS_DP = 36f;

    private CornerRegion() { }

    static float bottomCornerRadiusPx(Context context, boolean left, float density) {
        if (context != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            DisplayManager dm = context.getSystemService(DisplayManager.class);
            Display display = dm != null ? dm.getDisplay(Display.DEFAULT_DISPLAY) : null;
            if (display != null) {
                RoundedCorner corner = display.getRoundedCorner(left
                        ? RoundedCorner.POSITION_BOTTOM_LEFT
                        : RoundedCorner.POSITION_BOTTOM_RIGHT);
                if (corner != null && corner.getRadius() > 0) {
                    return corner.getRadius();
                }
            }
        }
        if (context != null) {
            int resId = context.getResources().getIdentifier(
                    "rounded_corner_radius_bottom", "dimen", "android");
            if (resId == 0) {
                resId = context.getResources().getIdentifier(
                        "rounded_corner_radius", "dimen", "android");
            }
            if (resId != 0) {
                float px = context.getResources().getDimension(resId);
                if (px > 0f) return px;
            }
        }
        return FALLBACK_CORNER_RADIUS_DP * density;
    }

    static float topCornerRadiusPx(Context context, boolean left, float density) {
        if (context != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            DisplayManager dm = context.getSystemService(DisplayManager.class);
            Display display = dm != null ? dm.getDisplay(Display.DEFAULT_DISPLAY) : null;
            if (display != null) {
                RoundedCorner corner = display.getRoundedCorner(left
                        ? RoundedCorner.POSITION_TOP_LEFT
                        : RoundedCorner.POSITION_TOP_RIGHT);
                if (corner != null && corner.getRadius() > 0) {
                    return corner.getRadius();
                }
            }
        }
        return bottomCornerRadiusPx(context, left, density);
    }

    static int clampWidthDp(int widthDp) {
        return Math.max(Settings.MIN_CORNER_WIDTH, Math.min(Settings.MAX_CORNER_WIDTH, widthDp));
    }

    static int clampLengthDp(int lengthDp) {
        return Math.max(Settings.MIN_CORNER_LENGTH, Math.min(Settings.MAX_CORNER_LENGTH, lengthDp));
    }

    static boolean contains(Context context, SharedPreferences prefs, float x, float y,
            int width, int height, float density) {
        if (!prefs.getBoolean(Settings.CORNERS, false)) return false;
        boolean left = x < width / 2f;
        float bandWidth = clampWidthDp(
                prefs.getInt(Settings.CORNER_WIDTH, Settings.DEFAULT_CORNER_WIDTH)) * density;
        float armLength = clampLengthDp(
                prefs.getInt(Settings.CORNER_HEIGHT, Settings.DEFAULT_CORNER_HEIGHT)) * density;
        float maxArm = Math.min(width * 0.5f, height * 0.5f);
        armLength = Math.min(armLength, maxArm);
        float cornerRadius = Math.min(bottomCornerRadiusPx(context, left, density), maxArm);
        return containsLocal(left ? x : width - x, height - y, bandWidth, armLength, cornerRadius);
    }

    static boolean containsLocal(float u, float v, float bandWidth, float armLength,
            float cornerRadius) {
        if (u < 0f || v < 0f || u > armLength || v > armLength) return false;
        if (u < bandWidth || v < bandWidth) return true;
        float innerRadius = cornerRadius - bandWidth;
        if (innerRadius <= 0f) return false;
        if (u < cornerRadius && v < cornerRadius) {
            float du = cornerRadius - u;
            float dv = cornerRadius - v;
            return du * du + dv * dv >= innerRadius * innerRadius;
        }
        return false;
    }

    static Path buildBandPath(RectF screen, boolean left, float bandWidth, float armLength,
            float cornerRadius) {
        Path band = new Path();
        if (bandWidth <= 0f || armLength <= 0f) return band;
        float clampedArm = Math.min(armLength, Math.min(screen.width() * 0.5f, screen.height() * 0.5f));
        float clampedRadius = Math.min(cornerRadius, Math.min(screen.width() * 0.5f, screen.height() * 0.5f));
        float boxLeft = left ? screen.left : screen.right - clampedArm;
        float boxRight = left ? screen.left + clampedArm : screen.right;
        float boxTop = screen.bottom - clampedArm;
        band.addRect(boxLeft, boxTop, boxRight, screen.bottom, Path.Direction.CW);

        float innerRadius = Math.max(0f, clampedRadius - bandWidth);
        Path cutout = new Path();
        float pad = Math.max(bandWidth, clampedArm) + 4f;
        if (left) {
            RectF innerRect = new RectF(
                    screen.left + bandWidth,
                    boxTop - pad,
                    boxRight + pad,
                    screen.bottom - bandWidth);
            cutout.addRoundRect(innerRect,
                    new float[]{0f, 0f, 0f, 0f, 0f, 0f, innerRadius, innerRadius},
                    Path.Direction.CW);
        } else {
            RectF innerRect = new RectF(
                    boxLeft - pad,
                    boxTop - pad,
                    screen.right - bandWidth,
                    screen.bottom - bandWidth);
            cutout.addRoundRect(innerRect,
                    new float[]{0f, 0f, 0f, 0f, innerRadius, innerRadius, 0f, 0f},
                    Path.Direction.CW);
        }
        band.op(cutout, Path.Op.DIFFERENCE);
        return band;
    }
}
