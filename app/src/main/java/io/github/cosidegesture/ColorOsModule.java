package io.github.cosidegesture;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Point;
import android.os.Handler;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

public final class ColorOsModule extends XposedModule {
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String TAG = "CoSideGesture";

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!param.isFirstPackage() || !SYSTEM_UI.equals(param.getPackageName())) return;
        try {
            var edge = new EdgeHandler(param.getClassLoader(), getRemotePreferences(Settings.PREFS));
            hook(edge.motion).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(edge::onMotion);
            log(Log.INFO, TAG, "Installed ColorOS SideGestureDetector");
        } catch (ReflectiveOperationException | RuntimeException error) {
            log(Log.ERROR, TAG, "Cannot install ColorOS side gestures", error);
        }
    }

    private final class EdgeHandler {
        final Method motion;
        private final Field context;
        private final Field displayId;
        private final Field side;
        private final Field allowed;
        private final Field displaySize;
        private final Field configuration;
        private final Field monitorCompat;
        private final Field mainHandler;
        private final Field inputMonitor;
        private final Method bottomHeight;
        private final Method responds;
        private final Method pilfer;
        private final Method resetInjection;
        private final Method eventDisplay;
        private final Field lastAction;
        private final Field misTouchUpEvent;
        private final SharedPreferences prefs;
        private final Map<Object, Gesture> gestures = new WeakHashMap<>();
        private final SystemActions actions;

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
            displaySize = Reflect.field(detector, "mDisplaySize");
            configuration = Reflect.field(detector, "mSideGestureConfiguration");
            bottomHeight = Reflect.method(configuration.getType(), "getBottomGestureAreaHeight");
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
            actions = new SystemActions(loader);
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
                Gesture previous = gestures.remove(detector);
                if (previous != null) actions.clearPreview(previous);
                Object result = chain.proceed();
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                        && event.getPointerCount() == 1
                        && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                        && prefs.getBoolean(Settings.ENABLED, false)
                        && accepts(detector)
                        && !ui.getSystemService(KeyguardManager.class).isKeyguardLocked()) {
                    float density = ui.getResources().getDisplayMetrics().density;
                    int bottom = (int) bottomHeight.invoke(configuration.get(detector));
                    int height = ((Point) displaySize.get(detector)).y;
                    boolean corner = prefs.getBoolean(Settings.CORNERS, false)
                            && event.getY() >= height - Math.max(bottom, 50 * density) - 96 * density;
                    boolean left = side.getBoolean(detector);
                    Gesture gesture = new Gesture(prefs, event, density, left, corner);
                    if (corner && !gesture.hasBindings()) {
                        gesture = new Gesture(prefs, event, density, left, false);
                    }
                    if (gesture.hasBindings()) gestures.put(detector, gesture);
                }
                return result;
            }

            Gesture gesture = gestures.get(detector);
            if (gesture == null || gesture.downTime != event.getDownTime()) return chain.proceed();
            boolean terminal = kind == MotionEvent.ACTION_UP || kind == MotionEvent.ACTION_CANCEL;
            if (terminal) gestures.remove(detector);
            if (gesture.consumed) return null;
            if (kind == MotionEvent.ACTION_CANCEL || kind == MotionEvent.ACTION_POINTER_DOWN
                    || !accepts(detector) || !prefs.getBoolean(Settings.ENABLED, false)) {
                gestures.remove(detector);
                actions.clearPreview(gesture);
                return chain.proceed();
            }
            if (kind != MotionEvent.ACTION_MOVE && kind != MotionEvent.ACTION_UP) return chain.proceed();

            Gesture.Selection selection = gesture.update(event);
            boolean custom = selection != null && selection.action() != Settings.Action.SYSTEM
                    && (selection.action() != Settings.Action.BACK || gesture.isCorner());
            boolean changed = selection != gesture.preview;
            if (changed) {
                gesture.actionReady = custom && actions.canRun(ui, selection);
                gesture.preview = selection;
            }
            boolean canClaim = custom && gesture.actionReady;
            if (terminal || (changed && (!canClaim || selection.action() == Settings.Action.NONE))) {
                actions.clearPreview(gesture);
            }
            else if (canClaim && selection.action() != Settings.Action.NONE) {
                actions.preview(ui, gesture, selection, event.getY(),
                        prefs.getBoolean(Settings.PREVIEW, true),
                        changed && prefs.getBoolean(Settings.HAPTIC, true));
            }
            if (!canClaim || (!terminal && gesture.atReleaseOnly())) return chain.proceed();

            Map<?, ?> handlers = (Map<?, ?>) chain.getArg(1);
            Object handler = handlers.get(0);
            if (handler == null) return chain.proceed();
            try {
                if (!terminal) pilfer.invoke(inputMonitor.get(monitorCompat.get(handler)));
                resetInjection.invoke(detector);
                misTouchUpEvent.setBoolean(detector, false);
            } catch (ReflectiveOperationException error) {
                log(Log.WARN, TAG, "Cannot claim side gesture", error);
                return chain.proceed();
            }
            Handler nativeMain = (Handler) mainHandler.get(detector);
            MotionEvent cancel = MotionEvent.obtain(event);
            try {
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                chain.proceed(new Object[]{cancel, handlers});
            } finally {
                if (!nativeMain.post(cancel::recycle)) cancel.recycle();
            }
            lastAction.setInt(detector, MotionEvent.ACTION_UP);
            gesture.consumed = true;
            actions.clearPreview(gesture);
            if (selection.action() != Settings.Action.NONE) {
                actions.run(ui, selection, gesture.isLeft(), gesture.anchorY(event.getY()));
            }
            return null;
        }

        private boolean accepts(Object detector) throws ReflectiveOperationException {
            return allowed.getBoolean(detector) && (boolean) responds.invoke(detector);
        }
    }
}
