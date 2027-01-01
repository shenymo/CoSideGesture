package io.github.cosidegesture;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Point;
import android.graphics.PointF;
import android.graphics.Rect;
import android.os.Handler;
import android.util.Log;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

public final class ColorOsModule extends XposedModule {
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String LAUNCHER = "com.android.launcher";
    private static final String TAG = "CoSideGesture";

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!param.isFirstPackage()) return;
        String pkg = param.getPackageName();
        if (SYSTEM_UI.equals(pkg)) {
            try {
                var edge = new EdgeHandler(param.getClassLoader(), getRemotePreferences(Settings.PREFS));
                hook(edge.motion).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(edge::onMotion);
                edge.installAnimationHooks(param.getClassLoader());
                log(Log.INFO, TAG, "Installed ColorOS SideGestureDetector");
            } catch (ReflectiveOperationException | RuntimeException error) {
                log(Log.ERROR, TAG, "Cannot install ColorOS side gestures", error);
            }
        } else if (LAUNCHER.equals(pkg)) {
            SharedPreferences prefs = getRemotePreferences(Settings.PREFS);
            if (!prefs.getBoolean(Settings.ENABLED, false)
                    || !prefs.getBoolean(Settings.CORNERS, false)) {
                return;
            }
            try {
                var launcher = new LauncherCornerHandler(param.getClassLoader(), prefs);
                hook(launcher.onInputEvent).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(launcher::onInput);
                log(Log.INFO, TAG, "Installed ColorOS Launcher corner guard");
            } catch (ReflectiveOperationException | RuntimeException error) {
                log(Log.WARN, TAG, "Cannot install Launcher corner guard", error);
            }
        }
    }

    static boolean isCornerTouch(Context context, SharedPreferences prefs, float x, float y,
            int width, int height, float density) {
        return CornerRegion.contains(context, prefs, x, y, width, height, density);
    }

    private static boolean hasCornerBindings(SharedPreferences prefs, boolean left) {
        boolean split = prefs.getBoolean(Settings.CORNER_SPLIT, false);
        boolean far = split && prefs.getBoolean(Settings.CORNER_FAR, false);
        int tierCount = far ? 3 : split ? 2 : 1;
        int[][] actions = SettingsStore.readCornerGestureActions(prefs, true);
        int side = left ? 0 : 1;
        for (int tier = 0; tier < tierCount; tier++) {
            if (Settings.Action.fromId(actions[tier][side]) != Settings.Action.SYSTEM) return true;
        }
        return false;
    }

    private final class LauncherCornerHandler {
        final Method onInputEvent;
        private final SharedPreferences prefs;
        private final Method eventDisplay;
        private long suppressedDownTime = -1L;

        LauncherCornerHandler(ClassLoader loader, SharedPreferences prefs) throws ReflectiveOperationException {
            this.prefs = prefs;
            this.eventDisplay = Reflect.method(MotionEvent.class, "getDisplayId");
            Class<?> tis = Class.forName(
                    "com.android.quickstep.OplusBaseTouchInteractionService", false, loader);
            Method found = null;
            for (Method method : tis.getDeclaredMethods()) {
                Class<?>[] types = method.getParameterTypes();
                if (types.length == 1 && types[0] == InputEvent.class) {
                    method.setAccessible(true);
                    found = method;
                    break;
                }
            }
            if (found == null) {
                throw new NoSuchMethodException("OplusBaseTouchInteractionService(InputEvent)");
            }
            onInputEvent = found;
        }

        private Object onInput(Chain chain) throws Throwable {
            Object raw = chain.getArg(0);
            if (!(raw instanceof MotionEvent event)) return chain.proceed();
            int kind = event.getActionMasked();
            if (kind == MotionEvent.ACTION_DOWN) {
                suppressedDownTime = -1L;
                if (!prefs.getBoolean(Settings.ENABLED, false)
                        || !prefs.getBoolean(Settings.CORNERS, false)
                        || event.getPointerCount() != 1
                        || !event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                        || (int) eventDisplay.invoke(event) != 0) {
                    return chain.proceed();
                }
                Context service = (Context) chain.getThisObject();
                WindowManager wm = service.getSystemService(WindowManager.class);
                if (wm == null) return chain.proceed();
                Rect bounds = wm.getMaximumWindowMetrics().getBounds();
                int width = bounds.width();
                int height = bounds.height();
                float density = service.getResources().getDisplayMetrics().density;
                float x = event.getX();
                float y = event.getY();
                if (isCornerTouch(service, prefs, x, y, width, height, density)
                        && hasCornerBindings(prefs, x < width / 2f)
                        && !service.getSystemService(KeyguardManager.class).isKeyguardLocked()) {
                    suppressedDownTime = event.getDownTime();
                    return null;
                }
                return chain.proceed();
            }
            if (suppressedDownTime >= 0L && event.getDownTime() == suppressedDownTime) {
                if (kind == MotionEvent.ACTION_UP || kind == MotionEvent.ACTION_CANCEL) {
                    suppressedDownTime = -1L;
                }
                return null;
            }
            return chain.proceed();
        }
    }

    private final class EdgeHandler {
        final Method motion;
        private final Field context;
        private final Field displayId;
        private final Field side;
        private final Field allowed;
        private final Field displaySize;
        private final Field statusBarHeight;
        private final Field configuration;
        private final Field monitorCompat;
        private final Field mainHandler;
        private final Field inputMonitor;
        private final Method bottomHeight;
        private final Method leftWidth;
        private final Method rightWidth;
        private final Method responds;
        private final Method pilfer;
        private final Method setBatchingEnabled;
        private final Method resetInjection;
        private final Method eventDisplay;
        private final Method injectorInstance;
        private final Method injectAllEvent;
        private final Field thresholdCrossed;
        private final Field lastAction;
        private final Field misTouchUpEvent;
        private final SharedPreferences prefs;
        private final Map<Object, Gesture> gestures = new WeakHashMap<>();
        private final SystemActions actions;
        private final SideSwipeFeedback feedback = new SideSwipeFeedback();

        EdgeHandler(ClassLoader loader, SharedPreferences prefs) throws ReflectiveOperationException {
            this.prefs = prefs;
            Class<?> detector = Class.forName(
                    "com.oplus.systemui.navigationbar.gesture.sidegesture.SideGestureDetector",
                    false, loader);
            motion = Reflect.method(detector, "onMotionEventImpl", MotionEvent.class, Map.class);
            context = Reflect.field(detector, "mContext");
            mainHandler = Reflect.field(detector, "mMainHandler");
            displayId = Reflect.field(detector, "mDisplayId");
            side = Reflect.field(detector, "mIsOnLeftEdge");
            allowed = Reflect.field(detector, "mAllowGesture");
            thresholdCrossed = Reflect.field(detector, "mThresholdCrossed");
            displaySize = Reflect.field(detector, "mDisplaySize");
            statusBarHeight = Reflect.field(detector, "mStatusBarHeight");
            configuration = Reflect.field(detector, "mSideGestureConfiguration");
            bottomHeight = Reflect.method(configuration.getType(), "getBottomGestureAreaHeight");
            leftWidth = Reflect.method(configuration.getType(), "getSideGestureAreaWidthLeft");
            rightWidth = Reflect.method(configuration.getType(), "getSideGestureAreaWidthRight");
            responds = Reflect.method(detector, "shouldRespondToGesture");
            resetInjection = Reflect.method(detector, "resetEventInterceptInjectState");
            lastAction = Reflect.field(detector, "mLastMotionEventAction");
            misTouchUpEvent = Reflect.field(detector, "mIsMisTouchNeedInjectUpEvent");
            eventDisplay = Reflect.method(MotionEvent.class, "getDisplayId");
            Class<?> displayHandler = Class.forName(
                    "com.android.systemui.navigationbar.gestural.DisplayBackGestureHandlerImpl",
                    false, loader);
            monitorCompat = Reflect.field(displayHandler, "inputMonitorCompat");
            inputMonitor = Reflect.field(monitorCompat.getType(), "mInputMonitor");
            pilfer = Reflect.method(inputMonitor.getType(), "pilferPointers");
            setBatchingEnabled = Reflect.method(displayHandler, "setBatchingEnabled", boolean.class);
            Method injInst = null;
            Method injAll = null;
            try {
                Class<?> injector = Class.forName(
                        "com.oplus.systemui.navigationbar.gesture.OplusInputInjector",
                        false, loader);
                injInst = Reflect.method(injector, "getInstance");
                injAll = Reflect.method(injector, "injectAllEvent",
                        MotionEvent.class, MotionEvent.class, List.class);
            } catch (ReflectiveOperationException ignored) { }
            injectorInstance = injInst;
            injectAllEvent = injAll;
            actions = new SystemActions(loader);
        }

        private void installAnimationHooks(ClassLoader loader) {
            try {
                Class<?> navView = Class.forName(
                        "com.oplus.systemui.navigationbar.gesture.sidegesture.view.SideGestureNavView",
                        false, loader);
                Field position = Reflect.field(navView, "position");
                NativeSlantRenderer nativeSlant = NativeSlantRenderer.tryCreate(navView, loader);
                hook(Reflect.method(navView, "onDraw", Canvas.class))
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            View view = (View) chain.getThisObject();
                            var display = view.getDisplay();
                            if (display == null || display.getDisplayId() != 0) {
                                return chain.proceed();
                            }
                            int pos = position.getInt(view);
                            if (feedback.replacesNative(pos)) return null;
                            if (nativeSlant != null) {
                                SideSwipeFeedback.NativeSlantState slant = feedback.nativeSlantState(pos);
                                if (slant != null && nativeSlant.draw(view, (Canvas) chain.getArg(0), pos, slant)) {
                                    return null;
                                }
                            }
                            return chain.proceed();
                        });
            } catch (ReflectiveOperationException | RuntimeException error) {
                log(Log.WARN, TAG, "Cannot replace ColorOS swipe animation", error);
            }
        }

        private Object onMotion(Chain chain) throws Throwable {
            Object detector = chain.getThisObject();
            MotionEvent event = (MotionEvent) chain.getArg(0);
            int kind = event.getActionMasked();
            if (displayId.getInt(detector) != 0 || (int) eventDisplay.invoke(event) != 0) {
                return chain.proceed();
            }
            Context ui = (Context) context.get(detector);
            if (kind == MotionEvent.ACTION_DOWN) {
                return onDown(chain, detector, ui, event);
            }

            Gesture gesture = gestures.get(detector);
            if (gesture == null || gesture.downTime != event.getDownTime()) return chain.proceed();
            boolean terminal = kind == MotionEvent.ACTION_UP || kind == MotionEvent.ACTION_CANCEL;
            if (terminal) gestures.remove(detector);
            if (gesture.consumed) return null;
            if (kind == MotionEvent.ACTION_CANCEL || kind == MotionEvent.ACTION_POINTER_DOWN
                    || !prefs.getBoolean(Settings.ENABLED, false)) {
                feedback.finish(gesture, false);
                gesture.recycle();
                if (gesture.standalone) {
                    gesture.consumed = true;
                    return null;
                }
                gestures.remove(detector);
                return chain.proceed();
            }
            if (kind != MotionEvent.ACTION_MOVE && kind != MotionEvent.ACTION_UP) {
                return gesture.standalone ? null : chain.proceed();
            }

            boolean nativeTracking = !gesture.standalone && accepts(detector);
            Gesture.Selection selection = gesture.update(event);
            boolean custom = selection != null && selection.action() != Settings.Action.SYSTEM
                    && (selection.action() != Settings.Action.BACK || !nativeTracking);
            boolean changed = selection != gesture.preview;
            if (changed) {
                gesture.actionReady = selection != null && actions.canRun(ui, selection);
                gesture.preview = selection;
            }
            boolean canClaim = custom && gesture.actionReady;
            boolean hasAction = canClaim && selection.action() != Settings.Action.NONE;
            String label = !terminal && hasAction && prefs.getBoolean(Settings.PREVIEW, true)
                    ? selection.label() : null;
            feedback.move(ui, gesture, selection, label,
                    selection != null && changed && prefs.getBoolean(Settings.HAPTIC, true),
                    event.getEventTime(), terminal);
            boolean commit = canClaim && (terminal || !gesture.atReleaseOnly());
            if (gesture.standalone) {
                if (!terminal && !gesture.pilfered
                        && (gesture.isCorner()
                                ? gesture.movedInCorner(gesture.touchSlop / 2f)
                                : (canClaim || gesture.movedInward(gesture.touchSlop / 2f)))) {
                    gesture.pilfered = pilfer(chain);
                }
                if (terminal || (commit && gesture.pilfered)) {
                    boolean claimed = !gesture.isCorner() || gesture.pilfered;
                    boolean trigger = claimed && commit && hasAction;
                    if (!trigger && terminal && kind == MotionEvent.ACTION_UP
                            && !gesture.isCorner() && !gesture.pilfered
                            && gesture.downEvent != null) {
                        injectTap(gesture.downEvent, event);
                    }
                    finish(ui, gesture, selection, trigger, event.getY());
                }
                return null;
            }

            if (!terminal && canClaim && (commit || !nativeTracking) && !gesture.pilfered) {
                gesture.pilfered = pilfer(chain);
            }
            if (!commit || (!terminal && !gesture.pilfered)) {
                boolean nativeRelease = terminal && nativeTracking && selection != null
                        && thresholdCrossed.getBoolean(detector);
                Object result = chain.proceed();
                if (terminal) feedback.finish(gesture, nativeRelease);
                return result;
            }

            if (!allowed.getBoolean(detector)) {
                finish(ui, gesture, selection, hasAction, event.getY());
                return null;
            }
            try {
                resetInjection.invoke(detector);
                misTouchUpEvent.setBoolean(detector, false);
            } catch (ReflectiveOperationException error) {
                log(Log.WARN, TAG, "Cannot claim side gesture", error);
                if (terminal) feedback.finish(gesture, false);
                return chain.proceed();
            }
            Handler nativeMain = (Handler) mainHandler.get(detector);
            MotionEvent cancel = MotionEvent.obtain(event);
            try {
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                chain.proceed(new Object[]{cancel, chain.getArg(1)});
            } finally {
                if (!nativeMain.post(cancel::recycle)) cancel.recycle();
            }
            lastAction.setInt(detector, MotionEvent.ACTION_UP);
            finish(ui, gesture, selection, hasAction, event.getY());
            return null;
        }

        private Object onDown(Chain chain, Object detector, Context ui, MotionEvent event)
                throws Throwable {
            if (event.getEventTime() - event.getDownTime() == 1L) return chain.proceed();
            Gesture previous = gestures.remove(detector);
            if (previous != null) {
                feedback.finish(previous, false);
                previous.recycle();
            }
            if (event.getPointerCount() != 1 || !event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                    || !prefs.getBoolean(Settings.ENABLED, false)) return chain.proceed();

            Point size = (Point) displaySize.get(detector);
            float x = event.getX();
            float y = event.getY();
            if (x < 0 || x >= size.x || y < 0 || y >= size.y) return chain.proceed();

            Object config = configuration.get(detector);
            boolean left = x <= (int) leftWidth.invoke(config);
            boolean edge = left || x >= size.x - (int) rightWidth.invoke(config);
            float density = ui.getResources().getDisplayMetrics().density;
            float bottomGestureTop = size.y - Math.max((int) bottomHeight.invoke(config), 50 * density);
            boolean cornerLeft = x < size.x / 2f;
            boolean corner = isCornerTouch(ui, prefs, x, y, size.x, size.y, density);
            if ((!edge && !corner)
                    || ui.getSystemService(KeyguardManager.class).isKeyguardLocked()) {
                return chain.proceed();
            }
            Object handler = ((Map<?, ?>) chain.getArg(1)).get(0);
            if (corner && handler != null) {
                Gesture gesture = new Gesture(ui, prefs, event, cornerLeft, true, true);
                if (gesture.hasBindings()) {
                    setBatchingEnabled.invoke(handler, false);
                    begin(detector, gesture);
                    return null;
                }
            }
            if (!edge) return chain.proceed();
            boolean home = SystemActions.isHomeForeground(ui);
            boolean homeEnabled = prefs.getBoolean(Settings.HOME_GESTURES, false);
            if (home && !homeEnabled) return chain.proceed();
            boolean homeEdge = home && y > statusBarHeight.getInt(detector)
                    && y < bottomGestureTop && handler != null;
            if (homeEdge) {
                Gesture gesture = new Gesture(ui, prefs, event, left, false, true);
                if (gesture.hasBindings()) {
                    setBatchingEnabled.invoke(handler, false);
                    gesture.downEvent = MotionEvent.obtain(event);
                    begin(detector, gesture);
                    return null;
                }
            }
            Object result = chain.proceed();
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                if (accepts(detector)) {
                    begin(detector, new Gesture(ui, prefs, event, side.getBoolean(detector), false, false));
                }
            }
            return result;
        }

        private void injectTap(MotionEvent down, MotionEvent up) {
            if (injectorInstance == null || injectAllEvent == null) return;
            try {
                Object injector = injectorInstance.invoke(null);
                if (injector != null) {
                    injectAllEvent.invoke(injector, down, up, Collections.emptyList());
                }
            } catch (ReflectiveOperationException | RuntimeException error) {
                log(Log.WARN, TAG, "Cannot forward home edge tap", error);
            }
        }

        private void begin(Object detector, Gesture gesture) {
            gestures.put(detector, gesture);
            feedback.begin(gesture);
        }

        private boolean pilfer(Chain chain) {
            Object handler = ((Map<?, ?>) chain.getArg(1)).get(0);
            if (handler == null) return false;
            try {
                pilfer.invoke(inputMonitor.get(monitorCompat.get(handler)));
                return true;
            } catch (ReflectiveOperationException error) {
                log(Log.WARN, TAG, "Cannot claim side gesture", error);
                return false;
            }
        }

        private void finish(Context ui, Gesture gesture, Gesture.Selection selection, boolean hasAction,
                float y) {
            gesture.consumed = true;
            gesture.recycle();
            feedback.finish(gesture, hasAction);
            if (hasAction) {
                actions.run(ui, selection, gesture.isLeft(), gesture.anchorY(y));
            }
        }

        private boolean accepts(Object detector) throws ReflectiveOperationException {
            return allowed.getBoolean(detector) && (boolean) responds.invoke(detector);
        }
    }

    private static final class NativeSlantRenderer {
        private final Method getBezierCalculator;
        private final Field bezierPaint;
        private final Field borderPaint;
        private final Field iconPaint;
        private final Field backIcon;
        private final Field gestureState;
        private final Field exitAnimProcessing;
        private final Field currentPoint;
        private final Field screenWidth;
        private final Field screenHeight;
        private final Field viewOffsetX;
        private final Field viewOffsetY;
        private final Field configuration;
        private final Method getAnimRadius;
        private final Method getBezierControlOffset1;
        private final Method getBezierControlOffsetSwitch2;
        private final Method getIconSize;
        private final ThreadLocal<Path> scratchPath = ThreadLocal.withInitial(Path::new);
        private final ThreadLocal<Matrix> scratchMatrix = ThreadLocal.withInitial(Matrix::new);
        private final ThreadLocal<Paint> scratchFill = ThreadLocal.withInitial(() -> new Paint(Paint.ANTI_ALIAS_FLAG));
        private final ThreadLocal<Paint> scratchBorder = ThreadLocal.withInitial(() -> new Paint(Paint.ANTI_ALIAS_FLAG));
        private final ThreadLocal<Paint> scratchIcon = ThreadLocal.withInitial(() -> new Paint(Paint.ANTI_ALIAS_FLAG));
        private final ThreadLocal<Paint> scratchFlash = ThreadLocal.withInitial(() -> new Paint(Paint.ANTI_ALIAS_FLAG));

        private NativeSlantRenderer(Class<?> navView, ClassLoader loader) throws ReflectiveOperationException {
            getBezierCalculator = Reflect.method(navView, "getBezierCalculator");
            bezierPaint = Reflect.field(navView, "bezierPaint");
            borderPaint = Reflect.field(navView, "borderPaint");
            iconPaint = Reflect.field(navView, "iconPaint");
            backIcon = Reflect.field(navView, "backIcon");
            gestureState = Reflect.field(navView, "gestureState");
            Field exitField = null;
            try {
                exitField = Reflect.field(navView, "exitAnimProcessing");
            } catch (ReflectiveOperationException ignored) { }
            exitAnimProcessing = exitField;

            Class<?> calculator = Class.forName(
                    "com.oplus.systemui.navigationbar.gesture.sidegesture.view.animcalculator.BaseBezierCalculator",
                    false, loader);
            currentPoint = Reflect.field(calculator, "currentPoint");
            screenWidth = Reflect.field(calculator, "screenWidth");
            screenHeight = Reflect.field(calculator, "screenHeight");
            viewOffsetX = Reflect.field(calculator, "viewOffsetX");
            viewOffsetY = Reflect.field(calculator, "viewOffsetY");
            configuration = Reflect.field(calculator, "configuration");

            Class<?> configType = configuration.getType();
            getAnimRadius = Reflect.method(configType, "getAnimRadius");
            getBezierControlOffset1 = Reflect.method(configType, "getBezierControlOffset1");
            getBezierControlOffsetSwitch2 = Reflect.method(configType, "getBezierControlOffsetSwitch2");
            getIconSize = Reflect.method(configType, "getIconSize");
        }

        static NativeSlantRenderer tryCreate(Class<?> navView, ClassLoader loader) {
            try {
                return new NativeSlantRenderer(navView, loader);
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(TAG, "Cannot initialize native slant animation enhancer", error);
                return null;
            }
        }

        boolean draw(View view, Canvas canvas, int pos, SideSwipeFeedback.NativeSlantState state) {
            state.step(view);
            try {
                Object calc = getBezierCalculator.invoke(view);
                if (calc == null) return false;
                PointF point = (PointF) currentPoint.get(calc);
                Object config = configuration.get(calc);
                if (point == null || config == null) return false;

                float density = view.getResources().getDisplayMetrics().density;
                int width = screenWidth.getInt(calc);
                int height = screenHeight.getInt(calc);
                int offsetX = viewOffsetX.getInt(calc);
                int offsetY = viewOffsetY.getInt(calc);
                boolean exiting = exitAnimProcessing != null && exitAnimProcessing.getBoolean(view);

                float edgeX = pos == 0 ? 0f : width;
                float sign = pos == 0 ? 1f : -1f;
                float baseReach = Math.max(0f, pos == 0 ? point.x : width - point.x);
                float rawW = view.getWidth() > 0 ? view.getWidth() : 55f * density;
                float maxW = Math.max(1f, rawW - 1.5f * density);
                float reach = state.computeReach(baseReach, maxW, density, exiting);
                if (reach <= 0.5f) return true;

                float radiusScale = state.radiusScale();
                float animRadius = ((int) getAnimRadius.invoke(config)) * radiusScale;
                float offset1 = ((int) getBezierControlOffset1.invoke(config)) * radiusScale;
                float offset2 = ((int) getBezierControlOffsetSwitch2.invoke(config)) * radiusScale;

                float displayAngle = state.displayAngle;
                float clampedDeg = Math.max(-55f, Math.min(55f, displayAngle));
                double rad = Math.toRadians(clampedDeg);
                float cosA = (float) Math.cos(rad);
                float sinA = (float) Math.sin(rad);
                float baseShiftY = Math.max(-animRadius * 0.42f,
                        Math.min(animRadius * 0.42f, -reach * sinA * 0.9f));
                float maxBaseY = Math.max(animRadius, height - animRadius);
                float baseY = Math.max(animRadius, Math.min(maxBaseY, point.y + baseShiftY));
                float upperOffset2 = offset2 * (1f + 0.14f * sinA);
                float lowerOffset2 = offset2 * (1f - 0.14f * sinA);

                float localEdgeX = edgeX - offsetX;
                float localTipX = localEdgeX + sign * reach;
                float localTipY = point.y - offsetY;
                float localBaseY = baseY - offsetY;

                Path path = scratchPath.get();
                path.reset();
                path.moveTo(localEdgeX, localBaseY - animRadius);
                path.cubicTo(localEdgeX, localBaseY - (animRadius - offset1),
                        localTipX, localTipY - upperOffset2,
                        localTipX, localTipY);
                path.cubicTo(localTipX, localTipY + lowerOffset2,
                        localEdgeX, localBaseY + (animRadius - offset1),
                        localEdgeX, localBaseY + animRadius);

                Paint nativeFill = (Paint) bezierPaint.get(view);
                if (nativeFill != null) {
                    Paint fill = scratchFill.get();
                    fill.set(nativeFill);
                    fill.setColor(state.fillColor(nativeFill.getColor()));
                    fill.setAlpha(state.fillAlpha());
                    canvas.drawPath(path, fill);
                }

                int flashAlpha = state.flashAlpha();
                if (flashAlpha > 0) {
                    Paint flashPaint = scratchFlash.get();
                    flashPaint.setStyle(Paint.Style.FILL);
                    flashPaint.setColor(state.flashColor());
                    flashPaint.setAlpha(flashAlpha);
                    canvas.drawPath(path, flashPaint);
                }

                Paint nativeBorder = (Paint) borderPaint.get(view);
                if (nativeBorder != null) {
                    Paint border = scratchBorder.get();
                    border.set(nativeBorder);
                    border.setColor(state.borderColor());
                    border.setAlpha(state.borderAlpha());
                    border.setStrokeWidth(state.borderWidthDp() * density);
                    canvas.drawPath(path, border);
                }

                int gState = gestureState.getInt(view);
                Bitmap icon = (Bitmap) backIcon.get(view);
                if ((gState == 2 || gState == 1 || state.tier >= 0)
                        && icon != null && !icon.isRecycled()) {
                    Paint nativeIconPaint = (Paint) iconPaint.get(view);
                    if (nativeIconPaint != null && icon.getWidth() > 0 && icon.getHeight() > 0) {
                        float reachFade = Math.max(0f, Math.min(1f, (reach - 14f * density) / (10f * density)));
                        if (reachFade > 0.01f) {
                            float iconSize = (int) getIconSize.invoke(config);
                            float baseScaleX = iconSize / icon.getWidth();
                            float baseScaleY = iconSize / icon.getHeight();
                            float halfBw = icon.getWidth() * 0.5f;
                            float halfBh = icon.getHeight() * 0.5f;
                            float leadInset = Math.min(state.leadInsetDp() * density, reach * 0.52f);
                            float leadX = localTipX - sign * leadInset;
                            float leadY = localTipY;
                            float step = Math.min(7.2f * density, reach * 0.17f);
                            float dirX = sign * cosA;
                            float dirY = sinA;
                            float rotDeg = pos == 0 ? 180f + clampedDeg : -clampedDeg;

                            Paint iPaint = scratchIcon.get();
                            iPaint.set(nativeIconPaint);
                            Matrix matrix = scratchMatrix.get();
                            for (int i = 2; i >= 0; i--) {
                                float alphaFactor = state.chevronAlphaFactor(i) * reachFade;
                                if (alphaFactor <= 0.01f) continue;
                                float back = state.chevronBackSteps(i) * step;
                                float cx = leadX - dirX * back;
                                float cy = leadY - dirY * back;
                                float scale = state.chevronScale(i);
                                iPaint.setAlpha(Math.max(0, Math.min(255, Math.round(255f * alphaFactor))));
                                matrix.reset();
                                matrix.postTranslate(-halfBw, -halfBh);
                                matrix.postScale(baseScaleX * scale, baseScaleY * scale);
                                matrix.postRotate(rotDeg);
                                matrix.postTranslate(cx, cy);
                                canvas.drawBitmap(icon, matrix, iPaint);
                            }
                        }
                    }
                }
                return true;
            } catch (ReflectiveOperationException | RuntimeException error) {
                return false;
            }
        }
    }
}
