package io.github.cosidegesture;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;

final class SideSwipeFeedback {
    private static final PathInterpolator CANCEL = new PathInterpolator(.4f, 0f, .2f, 1f);
    private static final PathInterpolator COMMIT = new PathInterpolator(.2f, .75f, .3f, 1f);
    private static final PathInterpolator DISTANCE = new PathInterpolator(.2f, 0f, .2f, 1f);
    private static final int TYPE_NAVIGATION_BAR_PANEL = 2024;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Gesture current;
    private WindowManager windows;
    private Indicator view;
    private boolean attachAttempted;
    private volatile int replacedSide = -1;

    void begin(Gesture gesture) {
        main.post(() -> {
            clear();
            current = gesture;
            attachAttempted = false;
        });
    }

    void move(Context context, Gesture gesture, Gesture.Selection selection, String label, boolean haptic,
            long eventTime, boolean ending) {
        float inward = gesture.inwardDistance();
        float vertical = gesture.verticalDelta();
        float angle = gesture.arrowAngle();
        int tier = selection == null ? -1 : selection.tier();
        boolean moved = gesture.isCorner() ? gesture.movedInCorner(gesture.touchSlop)
                : inward > gesture.touchSlop;
        main.post(() -> {
            if (current != gesture) return;
            if (haptic) HapticFeedbackUtils.perform(context, null, HapticFeedbackConstants.CONTEXT_CLICK);
            if (!gesture.isCorner() && !ending && !attachAttempted && moved) {
                attachAttempted = true;
                attach(context, gesture);
            }
            if (view != null) view.move(inward, vertical, angle, tier, label, eventTime, ending);
        });
    }

    void finish(Gesture gesture, boolean committed) {
        main.post(() -> {
            if (current != gesture) return;
            current = null;
            if (view != null) view.finish(committed);
        });
    }

    boolean replacesNative(int side) {
        return replacedSide == side;
    }

    private void attach(Context context, Gesture gesture) {
        try {
            windows = context.getSystemService(WindowManager.class);
            var params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    TYPE_NAVIGATION_BAR_PANEL, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.LEFT;
            params.setFitInsetsTypes(0);
            params.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            params.setTitle("CoSideGesture:SwipeFeedback");
            params.packageName = context.getPackageName();
            Reflect.call(params, "setTrustedOverlay");
            view = new Indicator(context, gesture);
            windows.addView(view, params);
            replacedSide = gesture.isLeft() ? 0 : 1;
        } catch (ReflectiveOperationException | RuntimeException error) {
            windows = null;
            view = null;
            Log.w("CoSideGesture", "Cannot attach side swipe animation", error);
        }
    }

    private void clear() {
        current = null;
        replacedSide = -1;
        Indicator previous = view;
        view = null;
        if (previous == null) return;
        if (previous.distanceAnimator != null) previous.distanceAnimator.cancel();
        if (previous.releaseAnimator != null) previous.releaseAnimator.cancel();
        if (previous.getParent() != null) windows.removeViewImmediate(previous);
        windows = null;
    }

    private final class Indicator extends View {
        private final boolean fromLeft;
        private final boolean floatingArrow;
        private final float startY;
        private final float density;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint marker = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelBackground = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();
        private long lastMoveTime;
        private float inward;
        private float vertical;
        private float angle;
        private int tier = -1;
        private float distanceProgress;
        private String label;
        private boolean committed;
        private float releaseProgress;
        private ValueAnimator distanceAnimator;
        private ValueAnimator releaseAnimator;

        Indicator(Context context, Gesture gesture) {
            super(context);
            fromLeft = gesture.isLeft();
            floatingArrow = gesture.floatingArrow;
            startY = gesture.startY();
            lastMoveTime = gesture.downTime;
            density = getResources().getDisplayMetrics().density;
            outline.setStyle(Paint.Style.STROKE);
            outline.setStrokeCap(Paint.Cap.ROUND);
            outline.setStrokeJoin(Paint.Join.ROUND);
            marker.setStrokeCap(Paint.Cap.ROUND);
            marker.setStrokeJoin(Paint.Join.ROUND);
            if (floatingArrow) {
                outline.setColor(Color.BLACK);
                outline.setStrokeWidth(dp(5f));
                marker.setColor(Color.WHITE);
                marker.setStyle(Paint.Style.STROKE);
                marker.setStrokeWidth(dp(3f));
            } else {
                fill.setColor(0xff3c3c3c);
                outline.setColor(Color.WHITE);
                outline.setStrokeWidth(dp(1.25f));
                marker.setColor(Color.WHITE);
                marker.setStyle(Paint.Style.STROKE);
                marker.setStrokeWidth(dp(1.5f));
            }
            labelBackground.setColor(0xe6222222);
            labelPaint.setColor(Color.WHITE);
            labelPaint.setTypeface(Typeface.DEFAULT_BOLD);
            labelPaint.setTextAlign(Paint.Align.CENTER);
            labelPaint.setTextSize(15f * getResources().getDisplayMetrics().scaledDensity);
        }

        void move(float inward, float vertical, float angle, int tier, String label,
                long eventTime, boolean ending) {
            this.inward = Math.max(0f, inward);
            float smoothing = 1f - (float) Math.exp(-Math.max(1L, eventTime - lastMoveTime) / 30f);
            this.vertical += (vertical - this.vertical) * smoothing;
            lastMoveTime = eventTime;
            this.angle = (float) Math.toRadians(angle);
            this.label = label;
            if (this.tier != tier) {
                this.tier = tier;
                if (distanceAnimator != null) distanceAnimator.cancel();
                if (ending) {
                    distanceProgress = tier + 1f;
                    return;
                }
                distanceAnimator = ValueAnimator.ofFloat(distanceProgress, tier + 1f);
                distanceAnimator.setDuration(180L);
                distanceAnimator.setInterpolator(DISTANCE);
                distanceAnimator.addUpdateListener(animator -> {
                    distanceProgress = (float) animator.getAnimatedValue();
                    postInvalidateOnAnimation();
                });
                distanceAnimator.start();
            }
            postInvalidateOnAnimation();
        }

        void finish(boolean committed) {
            this.committed = committed;
            label = null;
            if (distanceAnimator != null) distanceAnimator.cancel();
            releaseAnimator = ValueAnimator.ofFloat(0f, 1f);
            releaseAnimator.setDuration(committed ? 196L : 228L);
            releaseAnimator.setInterpolator(committed ? COMMIT : CANCEL);
            releaseAnimator.addUpdateListener(animator -> {
                releaseProgress = (float) animator.getAnimatedValue();
                postInvalidateOnAnimation();
            });
            releaseAnimator.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator animation) {
                    if (view == Indicator.this) clear();
                }
            });
            releaseAnimator.start();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float edge = fromLeft ? 0f : getWidth();
            float sign = fromLeft ? 1f : -1f;
            float opacity = 1f - releaseProgress;
            if (floatingArrow) drawArrow(canvas, edge, sign, opacity);
            else drawRibbon(canvas, edge, sign, opacity);
            if (label != null && !label.isEmpty()) drawLabel(canvas, edge, sign);
        }

        private void drawArrow(Canvas canvas, float edge, float sign, float opacity) {
            float offset = dp(16f) + Math.min(dp(12f), inward * .08f);
            float band = Math.max(0f, distanceProgress - 1f);
            float progress = Math.min(1f, band);
            float remaining = 1f - progress;
            float curve = 3f * remaining * remaining * progress * .24f
                    + 3f * remaining * progress * progress * .78f + progress * progress * progress;
            float along = dp(22f) * (curve + Math.max(0f, band - 1f));
            float unitX = sign * (float) Math.cos(angle);
            float unitY = (float) Math.sin(angle);
            if (committed) {
                along += dp(20f) * Math.min(1f, band) * releaseProgress;
            } else {
                offset *= opacity;
                along *= opacity;
            }
            float tipX = edge + sign * offset + unitX * along;
            float tipY = startY + vertical * .2f + unitY * along;
            float length = dp(7f);
            float wing = length * (float) Math.tan(Math.toRadians(40f));
            float baseX = tipX - unitX * length;
            float baseY = tipY - unitY * length;
            shape.reset();
            shape.moveTo(baseX - unitY * wing, baseY + unitX * wing);
            shape.lineTo(tipX, tipY);
            shape.lineTo(baseX + unitY * wing, baseY - unitX * wing);
            float armed = Math.min(1f, distanceProgress);
            outline.setAlpha(Math.round((110f + 70f * armed) * opacity));
            marker.setAlpha(Math.round((130f + 90f * armed) * opacity));
            canvas.drawPath(shape, outline);
            canvas.drawPath(shape, marker);
        }

        private void drawRibbon(Canvas canvas, float edge, float sign, float opacity) {
            float reach = ribbonReach();
            float trackedVertical = vertical;
            float scale = 1f;
            if (committed) {
                float pop = Math.min(1f, releaseProgress / .3f);
                float settle = Math.max(0f, (releaseProgress - .3f) / .7f);
                settle = settle * settle * (3f - 2f * settle);
                reach = reach * (1f - .28f * settle) + dp(14f) * pop;
                scale -= .35f * settle;
            } else {
                reach *= opacity;
                trackedVertical *= opacity;
                scale -= .3f * releaseProgress;
            }
            float endX = edge + sign * reach;
            float endY = startY + trackedVertical * .58f * scale;
            float thickness = (dp(10f) + Math.min(dp(9f),
                    (float) Math.hypot(inward, vertical) * .045f)) * scale;
            float curve = Math.min(dp(48f), Math.abs(trackedVertical) * .35f) * scale;
            float top = startY - thickness * .52f;
            float bottom = startY + thickness * .52f;
            float halfEnd = thickness * .61f;
            shape.reset();
            shape.moveTo(edge, top);
            shape.cubicTo(edge + sign * reach * .28f, top,
                    endX - sign * reach * .25f, endY - halfEnd - curve, endX, endY - halfEnd);
            shape.cubicTo(endX + sign * dp(8f), endY,
                    endX + sign * dp(8f), endY, endX, endY + halfEnd);
            shape.cubicTo(endX - sign * reach * .25f, endY + halfEnd + curve,
                    edge + sign * reach * .28f, bottom, edge, bottom);
            shape.close();
            fill.setAlpha(Math.round((76f + 22f * distanceProgress) * opacity));
            outline.setAlpha(Math.round(42f * opacity));
            marker.setAlpha(Math.round((54f + 40f * distanceProgress) * opacity));
            canvas.drawPath(shape, fill);
            canvas.drawPath(shape, outline);
            canvas.drawCircle(endX, endY, thickness * (.4f + .16f * distanceProgress), marker);
        }

        private float ribbonReach() {
            return dp(28f) + Math.min(dp(170f), inward * .72f)
                    + dp(10f) * Math.max(0f, distanceProgress - 1f);
        }

        private void drawLabel(Canvas canvas, float edge, float sign) {
            float height = dp(40f);
            float margin = dp(8f);
            float width = Math.min(getWidth() - 2f * margin, labelPaint.measureText(label) + dp(36f));
            if (width <= 0f || getHeight() < height) return;
            float x = edge + sign * ribbonReach();
            float y = startY + vertical * .58f - dp(30f);
            float left = Math.max(margin, Math.min(getWidth() - width - margin, x - width / 2f));
            float top = Math.max(margin, Math.min(getHeight() - height - margin, y - height / 2f));
            canvas.drawRoundRect(left, top, left + width, top + height, height / 2f, height / 2f,
                    labelBackground);
            int save = canvas.save();
            canvas.clipRect(left + margin, top, left + width - margin, top + height);
            canvas.drawText(label, left + width / 2f,
                    top + (height - labelPaint.ascent() - labelPaint.descent()) / 2f, labelPaint);
            canvas.restoreToCount(save);
        }

        private float dp(float value) {
            return value * density;
        }
    }
}
