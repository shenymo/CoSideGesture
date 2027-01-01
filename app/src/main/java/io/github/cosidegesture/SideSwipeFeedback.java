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
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;

import java.lang.ref.WeakReference;

final class SideSwipeFeedback {
    private static final PathInterpolator CANCEL = new PathInterpolator(.4f, 0f, .2f, 1f);
    private static final PathInterpolator COMMIT = new PathInterpolator(.2f, .75f, .3f, 1f);
    private static final PathInterpolator DISTANCE = new PathInterpolator(.2f, 0f, .2f, 1f);
    private static final int TYPE_NAVIGATION_BAR_PANEL = 2024;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final NativeSlantState[] nativeStates = {new NativeSlantState(), new NativeSlantState()};
    private Gesture current;
    private WindowManager windows;
    private Indicator view;
    private boolean attachAttempted;
    private volatile int replacedSide = -1;

    static final class NativeSlantState {
        private static final int SLATE_FILL = 0x263344;
        private static final int ACCENT_FILL = 0x19437D;
        private static final int TWO_TIER_FILL = 0x1D4278;
        private static final int MID_BORDER = 0xDCEBFF;
        private static final int ACCENT_BORDER = 0x7BB8FF;
        private static final int FLASH_COLOR = 0xD2E8FF;

        volatile boolean active;
        volatile boolean finished;
        volatile int generation;
        volatile int tierCount = 1;
        volatile float targetAngle;
        volatile int tier = -1;
        volatile float tierFraction;
        volatile WeakReference<View> viewRef;

        private int drawnGeneration = -1;
        private int lastTier = -1;
        float displayAngle;
        float displayTierProgress;
        private float tierVelocity;
        float displayFraction;
        float bounce;
        private float bounceVelocity;
        float flash;
        private boolean exitLatched;
        private float exitStartBaseReach;
        private float exitStartEffectiveReach;
        private long lastDrawTimeMs;

        void resetForGesture(boolean enable, int tiers) {
            active = enable;
            finished = false;
            tierCount = Math.max(1, Math.min(3, tiers));
            targetAngle = 0f;
            tier = -1;
            tierFraction = 0f;
            generation++;
        }

        void markFinished() {
            finished = true;
            WeakReference<View> ref = viewRef;
            View target = ref == null ? null : ref.get();
            if (target != null && target.getVisibility() == View.VISIBLE) {
                target.postInvalidateOnAnimation();
            }
        }

        void update(float angle, int newTier, float fraction) {
            float clampedFraction = Math.max(0f, Math.min(1f, fraction));
            boolean changed = Math.abs(targetAngle - angle) > 0.05f
                    || tier != newTier
                    || Math.abs(tierFraction - clampedFraction) > 0.01f;
            targetAngle = angle;
            tier = newTier;
            tierFraction = clampedFraction;
            if (changed) {
                WeakReference<View> ref = viewRef;
                View target = ref == null ? null : ref.get();
                if (target != null && target.getVisibility() == View.VISIBLE) {
                    target.postInvalidateOnAnimation();
                }
            }
        }

        void step(View navView) {
            WeakReference<View> ref = viewRef;
            if (ref == null || ref.get() != navView) {
                viewRef = new WeakReference<>(navView);
            }
            long now = SystemClock.uptimeMillis();
            int gen = generation;
            int curTier = tier;
            float goalProgress = Math.max(0f, curTier + 1f);
            if (drawnGeneration != gen) {
                drawnGeneration = gen;
                lastTier = curTier;
                displayAngle = targetAngle;
                displayTierProgress = goalProgress;
                tierVelocity = 0f;
                displayFraction = tierFraction;
                bounce = 0f;
                bounceVelocity = 0f;
                flash = 0f;
                exitLatched = false;
                lastDrawTimeMs = now;
                return;
            }
            if (curTier != lastTier) {
                if (curTier > lastTier && curTier >= 0) {
                    flash = curTier >= 1 ? 1f : 0.45f;
                    bounceVelocity += curTier >= 1 ? 16f : 7f;
                } else if (curTier < lastTier) {
                    bounceVelocity -= 8f;
                }
                lastTier = curTier;
            }
            float goalAngle = targetAngle;
            float goalFraction = tierFraction;
            long dt = Math.max(1L, Math.min(40L, now - lastDrawTimeMs));
            lastDrawTimeMs = now;
            float angleFactor = 1f - (float) Math.exp(-dt / 45f);
            float fracFactor = 1f - (float) Math.exp(-dt / 55f);
            displayAngle += (goalAngle - displayAngle) * angleFactor;
            displayFraction += (goalFraction - displayFraction) * fracFactor;
            flash = Math.max(0f, flash - dt / 220f);

            float remainingSec = dt / 1000f;
            while (remainingSec > 0f) {
                float h = Math.min(0.008f, remainingSec);
                float progressAcc = 576f * (goalProgress - displayTierProgress) - 48f * tierVelocity;
                tierVelocity += progressAcc * h;
                displayTierProgress += tierVelocity * h;

                float bounceAcc = -784f * bounce - 30.8f * bounceVelocity;
                bounceVelocity += bounceAcc * h;
                bounce += bounceVelocity * h;
                remainingSec -= h;
            }
            displayTierProgress = Math.max(0f, Math.min(3f, displayTierProgress));
            bounce = Math.max(-0.35f, Math.min(0.45f, bounce));

            boolean settling = Math.abs(goalAngle - displayAngle) > 0.15f
                    || Math.abs(goalProgress - displayTierProgress) > 0.003f
                    || Math.abs(tierVelocity) > 0.015f
                    || Math.abs(goalFraction - displayFraction) > 0.005f
                    || Math.abs(bounce) > 0.003f
                    || Math.abs(bounceVelocity) > 0.02f
                    || flash > 0.005f;
            if (settling) {
                navView.postInvalidateOnAnimation();
            } else {
                displayAngle = goalAngle;
                displayTierProgress = goalProgress;
                tierVelocity = 0f;
                displayFraction = goalFraction;
                bounce = 0f;
                bounceVelocity = 0f;
                flash = 0f;
            }
        }

        float computeReach(float baseReach, float maxW, float density, boolean exiting) {
            if (baseReach <= 0.5f) {
                exitLatched = false;
                return 0f;
            }
            if (exiting || finished) {
                if (!exitLatched) {
                    exitLatched = true;
                    exitStartBaseReach = Math.max(baseReach, 1f);
                    exitStartEffectiveReach = computeActiveReach(baseReach, maxW, density);
                }
                float ratio = Math.max(0f, Math.min(1f, baseReach / exitStartBaseReach));
                return Math.min(maxW, exitStartEffectiveReach * ratio);
            }
            exitLatched = false;
            return computeActiveReach(baseReach, maxW, density);
        }

        private float computeActiveReach(float baseReach, float maxW, float density) {
            float p = displayTierProgress;
            float armed = clamp01(p);
            float mid = clamp01(p - 1f);
            float far = clamp01(p - 2f);
            float pull = clamp01(baseReach / (18f * density));
            float pop = bounce * 10.5f * density * pull;

            if (tierCount <= 1) {
                float boost = 2.5f * density * armed * pull + pop * 0.5f;
                return Math.max(0f, Math.min(maxW, baseReach + boost));
            }

            float unarmedCap;
            float tier0Target;
            float tier1Target;
            float tier2Target;
            if (tierCount == 2) {
                unarmedCap = Math.min(26f * density, maxW * 0.49f);
                tier0Target = Math.min(34f * density, maxW * 0.64f);
                tier1Target = Math.min(50f * density, maxW * 0.94f);
                tier2Target = tier1Target;
            } else {
                unarmedCap = Math.min(25f * density, maxW * 0.47f);
                tier0Target = Math.min(33f * density, maxW * 0.62f);
                tier1Target = Math.min(43.5f * density, maxW * 0.81f);
                tier2Target = Math.min(53.5f * density, maxW * 0.99f);
            }

            float linearLimit = unarmedCap * 0.75f;
            float unarmedReach = baseReach <= linearLimit
                    ? baseReach
                    : linearLimit + (unarmedCap - linearLimit)
                            * (1f - 1f / (1f + (baseReach - linearLimit) / (12f * density)));

            float tension = 0f;
            if (tier == 0) {
                tension = 2.4f * density * displayFraction;
            } else if (tier == 1 && tierCount >= 3) {
                tension = 2.0f * density * displayFraction;
            }

            float stagedReach = tier0Target
                    + (tier1Target - tier0Target) * mid
                    + (tier2Target - tier1Target) * far
                    + tension;
            float reach = unarmedReach + (stagedReach * pull - unarmedReach) * armed + pop;
            return Math.max(0f, Math.min(maxW, reach));
        }

        float armed() {
            return clamp01(displayTierProgress);
        }

        float mid() {
            return clamp01(displayTierProgress - 1f);
        }

        float far() {
            return clamp01(displayTierProgress - 2f);
        }

        float radiusScale() {
            float armed = armed();
            float mid = mid();
            float far = far();
            if (tierCount <= 1) {
                return 1f + 0.02f * armed + 0.03f * bounce;
            }
            if (tierCount == 2) {
                return 0.94f + 0.06f * armed + 0.13f * mid + 0.04f * bounce;
            }
            return 0.94f + 0.06f * armed + 0.08f * mid + 0.08f * far + 0.04f * bounce;
        }

        int fillColor(int baseColor) {
            int baseRgb = baseColor & 0x00FFFFFF;
            float mid = mid();
            float far = far();
            if (tierCount == 2) {
                return 0xFF000000 | blendRgb(baseRgb, TWO_TIER_FILL, 0.56f * mid);
            }
            int midBlended = blendRgb(baseRgb, SLATE_FILL, 0.45f * mid);
            return 0xFF000000 | blendRgb(midBlended, ACCENT_FILL, 0.62f * far);
        }

        int fillAlpha() {
            float armed = armed();
            float mid = mid();
            float far = far();
            float alpha = 168f + 26f * armed;
            if (tierCount == 2) {
                alpha += 38f * mid;
            } else if (tierCount >= 3) {
                alpha += 26f * mid + 16f * far;
            }
            return Math.max(0, Math.min(255, Math.round(alpha)));
        }

        int borderColor() {
            float mid = mid();
            float far = far();
            if (tierCount == 2) {
                return 0xFF000000 | blendRgb(0xFFFFFF, ACCENT_BORDER, 0.92f * mid);
            }
            int step1 = blendRgb(0xFFFFFF, MID_BORDER, mid);
            return 0xFF000000 | blendRgb(step1, ACCENT_BORDER, far);
        }

        int borderAlpha() {
            float armed = armed();
            float mid = mid();
            float far = far();
            float alpha = 56f + 28f * armed;
            if (tierCount == 2) {
                alpha += 156f * mid;
            } else if (tierCount >= 3) {
                alpha += 116f * mid + 45f * far;
            }
            alpha += 50f * flash;
            return Math.max(0, Math.min(255, Math.round(alpha)));
        }

        float borderWidthDp() {
            float armed = armed();
            float mid = mid();
            float far = far();
            float width = 0.60f + 0.15f * armed;
            if (tierCount == 2) {
                width += 1.15f * mid;
            } else if (tierCount >= 3) {
                width += 0.70f * mid + 0.55f * far;
            }
            return width + 0.55f * flash;
        }

        int flashColor() {
            boolean useAccent = (tierCount == 2 && mid() > 0.1f) || far() > 0.1f;
            return 0xFF000000 | (useAccent ? ACCENT_BORDER : FLASH_COLOR);
        }

        int flashAlpha() {
            return Math.max(0, Math.min(255, Math.round(46f * flash)));
        }

        float leadInsetDp() {
            return 16.5f - 1.8f * mid() - 1.2f * far();
        }

        float chevronAlphaFactor(int index) {
            if (index == 0) {
                return (165f + 90f * armed()) / 255f;
            }
            if (index == 1) {
                return (215f / 255f) * mid();
            }
            if (index == 2) {
                return (180f / 255f) * far();
            }
            return 0f;
        }

        float chevronScale(int index) {
            float mid = mid();
            float far = far();
            float pop = Math.max(0f, bounce);
            if (index == 0) {
                return 1f + 0.04f * mid + 0.04f * far + 0.12f * pop;
            }
            if (index == 1) {
                return (0.86f + 0.10f * mid + 0.04f * far) * (1f + 0.08f * pop);
            }
            return (0.80f + 0.10f * far) * (1f + 0.08f * pop);
        }

        float chevronBackSteps(int index) {
            if (index == 0) return 0f;
            if (index == 1) return 0.35f + 0.65f * mid();
            return 1.35f + 0.65f * far();
        }

        private static float clamp01(float value) {
            return Math.max(0f, Math.min(1f, value));
        }

        private static int blendRgb(int from, int to, float ratio) {
            float t = clamp01(ratio);
            int r = Math.round(((from >> 16) & 0xFF) * (1f - t) + ((to >> 16) & 0xFF) * t);
            int g = Math.round(((from >> 8) & 0xFF) * (1f - t) + ((to >> 8) & 0xFF) * t);
            int b = Math.round((from & 0xFF) * (1f - t) + (to & 0xFF) * t);
            return ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
        }
    }

    void begin(Gesture gesture) {
        int side = gesture.isLeft() ? 0 : 1;
        boolean useNativeSlant = !gesture.isCorner() && !gesture.standalone
                && gesture.animationStyle == Settings.NATIVE_SLANT;
        nativeStates[side].resetForGesture(useNativeSlant, gesture.tierCount());
        nativeStates[1 - side].active = false;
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
        float tierFraction = gesture.tierFraction(tier);
        boolean nativeSlant = !gesture.isCorner() && !gesture.standalone
                && gesture.animationStyle == Settings.NATIVE_SLANT;
        if (nativeSlant) {
            nativeStates[gesture.isLeft() ? 0 : 1].update(angle, tier, tierFraction);
        }
        boolean moved = gesture.isCorner() ? gesture.movedInCorner(gesture.touchSlop)
                : inward > gesture.touchSlop;
        boolean needsOverlay = !gesture.isCorner()
                && (!nativeSlant || (label != null && !label.isEmpty()));
        main.post(() -> {
            if (current != gesture) return;
            if (haptic) HapticFeedbackUtils.perform(context, null, HapticFeedbackConstants.CONTEXT_CLICK);
            if (needsOverlay && !ending && !attachAttempted && moved) {
                attachAttempted = true;
                attach(context, gesture, nativeSlant);
            }
            if (view != null) view.move(inward, vertical, angle, tier, tierFraction, label, eventTime, ending);
        });
    }

    void finish(Gesture gesture, boolean committed) {
        if (!gesture.isCorner() && !gesture.standalone
                && gesture.animationStyle == Settings.NATIVE_SLANT) {
            nativeStates[gesture.isLeft() ? 0 : 1].markFinished();
        }
        main.post(() -> {
            if (current != gesture) return;
            current = null;
            if (view != null) view.finish(committed);
        });
    }

    boolean replacesNative(int side) {
        return replacedSide == side;
    }

    NativeSlantState nativeSlantState(int side) {
        if (side != 0 && side != 1) return null;
        NativeSlantState state = nativeStates[side];
        return state.active ? state : null;
    }

    private void attach(Context context, Gesture gesture, boolean labelOnly) {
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
            view = new Indicator(context, gesture, labelOnly);
            windows.addView(view, params);
            if (!labelOnly) {
                replacedSide = gesture.isLeft() ? 0 : 1;
            }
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
        private final int animationStyle;
        private final boolean labelOnly;
        private final float startY;
        private final float density;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint flashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint marker = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelBackground = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();
        private final NativeSlantState fallbackState;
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

        Indicator(Context context, Gesture gesture, boolean labelOnly) {
            super(context);
            fromLeft = gesture.isLeft();
            animationStyle = gesture.animationStyle;
            this.labelOnly = labelOnly;
            startY = gesture.startY();
            lastMoveTime = gesture.downTime;
            density = getResources().getDisplayMetrics().density;
            if (animationStyle == Settings.NATIVE_SLANT && !labelOnly) {
                fallbackState = new NativeSlantState();
                fallbackState.resetForGesture(true, gesture.tierCount());
            } else {
                fallbackState = null;
            }
            outline.setStyle(Paint.Style.STROKE);
            outline.setStrokeCap(Paint.Cap.ROUND);
            outline.setStrokeJoin(Paint.Join.ROUND);
            marker.setStrokeCap(Paint.Cap.ROUND);
            marker.setStrokeJoin(Paint.Join.ROUND);
            flashPaint.setStyle(Paint.Style.FILL);
            if (animationStyle == Settings.FLOATING_ARROW) {
                outline.setColor(Color.BLACK);
                outline.setStrokeWidth(dp(5f));
                marker.setColor(Color.WHITE);
                marker.setStyle(Paint.Style.STROKE);
                marker.setStrokeWidth(dp(3f));
            } else if (animationStyle == Settings.NATIVE_SLANT) {
                fill.setColor(0xff2f2f2f);
                outline.setColor(Color.WHITE);
                outline.setStrokeWidth(dp(0.75f));
                marker.setColor(Color.WHITE);
                marker.setStyle(Paint.Style.STROKE);
                marker.setStrokeWidth(dp(2.35f));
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

        void move(float inward, float vertical, float angle, int tier, float tierFraction, String label,
                long eventTime, boolean ending) {
            this.inward = Math.max(0f, inward);
            long dt = Math.max(1L, eventTime - lastMoveTime);
            float smoothing = 1f - (float) Math.exp(-dt / 30f);
            this.vertical += (vertical - this.vertical) * smoothing;
            lastMoveTime = eventTime;
            this.angle = (float) Math.toRadians(angle);
            this.label = label;
            if (fallbackState != null) {
                fallbackState.update(angle, tier, tierFraction);
            }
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
            if (fallbackState != null) fallbackState.markFinished();
            if (labelOnly) {
                clear();
                return;
            }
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
            if (!labelOnly) {
                if (animationStyle == Settings.FLOATING_ARROW) {
                    drawArrow(canvas, edge, sign, opacity);
                } else if (animationStyle == Settings.NATIVE_SLANT) {
                    drawNativeSlantFallback(canvas, edge, sign, opacity);
                } else {
                    drawRibbon(canvas, edge, sign, opacity);
                }
            }
            if (label != null && !label.isEmpty()) drawLabel(canvas, edge, sign);
        }

        private void drawNativeSlantFallback(Canvas canvas, float edge, float sign, float opacity) {
            if (fallbackState == null) return;
            fallbackState.step(this);
            float maxRubber = dp(55f);
            float baseReach = (1f - 1f / (0.55f * inward / maxRubber + 1f)) * maxRubber;
            float maxW = dp(53.5f);
            float reach = fallbackState.computeReach(baseReach, maxW, density, false) * opacity;
            if (reach <= 0.5f) return;

            float radiusScale = fallbackState.radiusScale();
            float radius = dp(104.5f) * radiusScale;
            float offset1 = dp(56f) * radiusScale;
            float offset2 = dp(39f) * radiusScale;
            float tipY = Math.max(radius, Math.min(getHeight() - radius, startY + vertical * 0.28f));
            float clampedDeg = Math.max(-55f, Math.min(55f, fallbackState.displayAngle));
            double rad = Math.toRadians(clampedDeg);
            float cosA = (float) Math.cos(rad);
            float sinA = (float) Math.sin(rad);
            float baseShiftY = Math.max(-radius * 0.42f, Math.min(radius * 0.42f, -reach * sinA * 0.9f));
            float baseY = Math.max(radius, Math.min(getHeight() - radius, tipY + baseShiftY));
            float upperOffset2 = offset2 * (1f + 0.14f * sinA);
            float lowerOffset2 = offset2 * (1f - 0.14f * sinA);
            float tipX = edge + sign * reach;

            shape.reset();
            shape.moveTo(edge, baseY - radius);
            shape.cubicTo(edge, baseY - (radius - offset1), tipX, tipY - upperOffset2, tipX, tipY);
            shape.cubicTo(tipX, tipY + lowerOffset2, edge, baseY + (radius - offset1), edge, baseY + radius);

            fill.setColor(fallbackState.fillColor(0x2F2F2F));
            fill.setAlpha(Math.round(fallbackState.fillAlpha() * opacity));
            canvas.drawPath(shape, fill);

            int flashAlpha = Math.round(fallbackState.flashAlpha() * opacity);
            if (flashAlpha > 0) {
                flashPaint.setColor(fallbackState.flashColor());
                flashPaint.setAlpha(flashAlpha);
                canvas.drawPath(shape, flashPaint);
            }

            outline.setColor(fallbackState.borderColor());
            outline.setAlpha(Math.round(fallbackState.borderAlpha() * opacity));
            outline.setStrokeWidth(dp(fallbackState.borderWidthDp()));
            canvas.drawPath(shape, outline);

            float reachFade = Math.max(0f, Math.min(1f, (reach - dp(14f)) / dp(10f))) * opacity;
            if (reachFade > 0.01f) {
                float leadInset = Math.min(dp(fallbackState.leadInsetDp()), reach * 0.52f);
                float leadX = tipX - sign * leadInset;
                float leadY = tipY;
                float step = Math.min(dp(7.2f), reach * 0.17f);
                float dirX = sign * cosA;
                float dirY = sinA;
                float rotateDeg = fromLeft ? clampedDeg : -clampedDeg;
                for (int i = 2; i >= 0; i--) {
                    float alphaFactor = fallbackState.chevronAlphaFactor(i) * reachFade;
                    if (alphaFactor <= 0.01f) continue;
                    float back = fallbackState.chevronBackSteps(i) * step;
                    float cx = leadX - dirX * back;
                    float cy = leadY - dirY * back;
                    float arm = dp(5.2f) * fallbackState.chevronScale(i);
                    marker.setAlpha(Math.max(0, Math.min(255, Math.round(255f * alphaFactor))));
                    int save = canvas.save();
                    canvas.translate(cx, cy);
                    canvas.rotate(rotateDeg);
                    shape.reset();
                    shape.moveTo(-sign * arm * 0.55f, -arm);
                    shape.lineTo(sign * arm * 0.55f, 0f);
                    shape.lineTo(-sign * arm * 0.55f, arm);
                    canvas.drawPath(shape, marker);
                    canvas.restoreToCount(save);
                }
            }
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
            boolean nativeStyle = labelOnly || animationStyle == Settings.NATIVE_SLANT;
            float tierShift = Math.max(0f, distanceProgress - 1f);
            float x = nativeStyle ? edge + sign * (dp(72f) + dp(9f) * tierShift)
                    : edge + sign * ribbonReach();
            float y = startY + vertical * (nativeStyle ? .28f : .58f) - dp(30f);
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
