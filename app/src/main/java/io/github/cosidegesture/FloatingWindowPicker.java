package io.github.cosidegesture;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.icu.text.Transliterator;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.UserHandle;
import android.text.TextUtils;
import android.util.Log;
import android.util.LruCache;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONArray;
import org.json.JSONException;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Flyme-style radial floating window app picker with expandable all-apps & favorites editor. */
public final class FloatingWindowPicker {
    private static final String TAG = "CoSideFloatPicker";
    private static final String TITLE = "CoSideGesture:FloatPicker";
    private static final String PREFS_NAME = "cosidegesture_float_picker";
    private static final String KEY_PINNED_APPS = "pinned_apps";
    private static final int[] WINDOW_TYPES = {2041, 2017, 2040};
    private static final int ARC_APP_COUNT = 5;
    private static final int ARC_TOTAL_ITEMS = ARC_APP_COUNT + 1;
    private static final int ICON_CACHE_BYTES = 16 * 1024 * 1024;
    private static final long CACHE_REFRESH_DELAY_MS = 300L;
    private static final int ACCENT_BLUE_LIGHT = 0xFF2374FF;
    private static final int ACCENT_BLUE_DARK = 0xFF4C8FFF;
    private static final float SHEET_CORNER_DP = 28f;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Transliterator PINYIN = Transliterator.getInstance("Han-Latin; Latin-ASCII");

    private static ExecutorService worker(String name) {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    private static ExecutorService workerPool(String name, int threads) {
        java.util.concurrent.atomic.AtomicInteger seq = new java.util.concurrent.atomic.AtomicInteger(1);
        return Executors.newFixedThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable, name + "-" + seq.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
    }

    private static final ExecutorService INDEX_WORKER = worker("CoSideFloatIndex");
    private static final ExecutorService ICON_WORKER = workerPool("CoSideFloatIcons", 3);
    private static final ExecutorService LAUNCH_WORKER = worker("CoSideFloatLaunch");

    private static final Object CACHE_LOCK = new Object();
    private static volatile List<AppItem> cachedApps;
    private static boolean indexLoading;
    private static long cacheGeneration;
    private static int receiverUsers;
    private static BroadcastReceiver packageReceiver;
    private static Context packageReceiverContext;
    private static LauncherApps.Callback launcherAppsCallback;
    private static final List<Popup> pendingPopups = new ArrayList<>();
    private static final Runnable REFRESH_ACTIVE = FloatingWindowPicker::refreshActivePopup;
    private static Popup active;

    private FloatingWindowPicker() { }

    public static void dismissActivePopup() {
        Popup popup;
        synchronized (FloatingWindowPicker.class) { popup = active; }
        if (popup != null) popup.closeImmediately();
    }

    private static void ensurePackageReceiver(Context context) {
        synchronized (CACHE_LOCK) {
            if (receiverUsers++ > 0) return;
            Context appContext = context.getApplicationContext();
            if (appContext != null) context = appContext;
            packageReceiverContext = context;
            packageReceiver = new BroadcastReceiver() {
                @Override public void onReceive(Context receiverContext, Intent intent) {
                    invalidateCache();
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_PACKAGE_ADDED);
            filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
            filter.addAction(Intent.ACTION_PACKAGE_REPLACED);
            filter.addDataScheme("package");
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(packageReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                context.registerReceiver(packageReceiver, filter);
            }
            LauncherApps launcherApps = context.getSystemService(LauncherApps.class);
            if (launcherApps != null) {
                launcherAppsCallback = new LauncherApps.Callback() {
                    @Override public void onPackageRemoved(String packageName, UserHandle user) {
                        invalidateCache();
                    }
                    @Override public void onPackageAdded(String packageName, UserHandle user) {
                        invalidateCache();
                    }
                    @Override public void onPackageChanged(String packageName, UserHandle user) {
                        invalidateCache();
                    }
                    @Override public void onPackagesAvailable(String[] pkgs, UserHandle user, boolean replacing) {
                        invalidateCache();
                    }
                    @Override public void onPackagesUnavailable(String[] pkgs, UserHandle user, boolean replacing) {
                        invalidateCache();
                    }
                };
                launcherApps.registerCallback(launcherAppsCallback, MAIN);
            }
        }
    }

    private static void releasePackageReceiver() {
        synchronized (CACHE_LOCK) {
            if (--receiverUsers > 0) return;
            if (packageReceiverContext != null && packageReceiver != null) {
                try { packageReceiverContext.unregisterReceiver(packageReceiver); } catch (RuntimeException ignored) { }
            }
            if (packageReceiverContext != null && launcherAppsCallback != null) {
                LauncherApps launcherApps = packageReceiverContext.getSystemService(LauncherApps.class);
                if (launcherApps != null) {
                    try { launcherApps.unregisterCallback(launcherAppsCallback); } catch (RuntimeException ignored) { }
                }
            }
            packageReceiver = null;
            packageReceiverContext = null;
            launcherAppsCallback = null;
            cachedApps = null;
            cacheGeneration++;
        }
        MAIN.removeCallbacks(REFRESH_ACTIVE);
    }

    private static void invalidateCache() {
        synchronized (CACHE_LOCK) {
            cachedApps = null;
            cacheGeneration++;
        }
        MAIN.removeCallbacks(REFRESH_ACTIVE);
        MAIN.postDelayed(REFRESH_ACTIVE, CACHE_REFRESH_DELAY_MS);
    }

    private static void refreshActivePopup() {
        Popup popup;
        synchronized (FloatingWindowPicker.class) { popup = active; }
        if (popup != null) popup.onPackageListChanged();
    }

    private static final class AppItem {
        final String key;
        final String label;
        final String[] searchKeys;
        final ComponentName component;
        final LauncherActivityInfo activityInfo;
        final UserHandle user;
        final int userId;

        AppItem(String label, ComponentName component, LauncherActivityInfo activityInfo,
                UserHandle user, int userId, String pinyinFull, String pinyinInitials) {
            this.label = label;
            this.component = component;
            this.activityInfo = activityInfo;
            this.user = user;
            this.userId = userId;
            this.key = component.flattenToShortString() + "|" + userId;
            Set<String> keySet = new HashSet<>();
            if (!pinyinInitials.isEmpty()) keySet.add(pinyinInitials);
            if (!pinyinFull.isEmpty()) keySet.add(pinyinFull);
            String pkgAscii = normalizeAscii(component.getPackageName().toLowerCase(Locale.ROOT));
            if (!pkgAscii.isEmpty()) keySet.add(pkgAscii);
            this.searchKeys = keySet.toArray(new String[0]);
        }

        int matchScore(List<String> queryGroups) {
            int best = Integer.MAX_VALUE;
            int qSize = queryGroups.size();
            for (String candidate : searchKeys) {
                if (candidate.length() < qSize) continue;
                for (int start = 0; start <= candidate.length() - qSize; start++) {
                    boolean matched = true;
                    for (int i = 0; i < qSize; i++) {
                        if (queryGroups.get(i).indexOf(candidate.charAt(start + i)) < 0) {
                            matched = false;
                            break;
                        }
                    }
                    if (matched) {
                        int score = (start == 0 ? 0 : 1_000_000) + start * 1_000 + candidate.length();
                        best = Math.min(best, score);
                        break;
                    }
                }
            }
            return best;
        }

        private Drawable loadRawIcon(Context context) {
            int densityDpi = context.getResources().getDisplayMetrics().densityDpi;
            Drawable raw = null;
            try {
                raw = activityInfo.getIcon(densityDpi);
            } catch (Throwable error) {
                Log.w(TAG, "getIcon(densityDpi) failed for " + key, error);
            }
            if (raw == null) {
                try {
                    raw = activityInfo.getIcon(0);
                } catch (Throwable error) {
                    Log.w(TAG, "getIcon(0) failed for " + key, error);
                }
            }
            if (raw == null) {
                try {
                    raw = context.getPackageManager().getActivityIcon(component);
                } catch (Throwable ignored) { }
            }
            if (raw == null) {
                try {
                    raw = context.getPackageManager().getApplicationIcon(component.getPackageName());
                } catch (Throwable ignored) { }
            }
            if (raw == null) {
                raw = context.getDrawable(android.R.drawable.sym_def_app_icon);
            }
            return raw;
        }

        Bitmap renderIcon(Context context, Context moduleContext, int iconPx) {
            Drawable raw = loadRawIcon(context);
            if (raw == null) return null;

            Bitmap out = Bitmap.createBitmap(iconPx, iconPx, Bitmap.Config.ARGB_8888);
            out.setDensity(context.getResources().getDisplayMetrics().densityDpi);
            Canvas outCanvas = new Canvas(out);
            Drawable drawable = raw.mutate();
            drawable.setBounds(0, 0, iconPx, iconPx);
            drawable.draw(outCanvas);

            if (user != null && !Process.myUserHandle().equals(user)) {
                int badgeSize = Math.round(iconPx * 0.36f);
                try {
                    Drawable badge = moduleContext.getDrawable(R.drawable.ic_clone_badge).mutate();
                    badge.setBounds(iconPx - badgeSize, iconPx - badgeSize, iconPx, iconPx);
                    badge.draw(outCanvas);
                } catch (Resources.NotFoundException ignored) { }
            }
            return out;
        }
    }

    /** Draws three crisp centered white dots inside a ColorOS-style rounded-square tile. */
    private static final class MoreDotsView extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private int lastHeight;

        MoreDotsView(Context context) {
            super(context);
            bgPaint.setColor(ACCENT_BLUE_LIGHT);
            dotPaint.setColor(Color.WHITE);
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;
            if (lastHeight != getHeight()) {
                lastHeight = getHeight();
                bgPaint.setShader(new LinearGradient(
                        0f, 0f, 0f, h,
                        0xFF3D8CFF, 0xFF1B68F5, Shader.TileMode.CLAMP));
            }
            float corner = Math.min(w, h) * 0.28f;
            rect.set(0f, 0f, w, h);
            canvas.drawRoundRect(rect, corner, corner, bgPaint);
            float cx = w / 2f;
            float cy = h / 2f;
            float r = Math.min(w, h) / 2f;
            float dotR = r * 0.13f;
            float spacing = r * 0.42f;
            canvas.drawCircle(cx - spacing, cy, dotR, dotPaint);
            canvas.drawCircle(cx, cy, dotR, dotPaint);
            canvas.drawCircle(cx + spacing, cy, dotR, dotPaint);
        }
    }

    /** Crisp minimal magnifying glass icon for the ColorOS-style pill search bar. */
    private static final class SearchIconView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        SearchIconView(Context context, int color) {
            super(context);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(color);
        }

        void setIconColor(int color) {
            paint.setColor(color);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float size = Math.min(w, h);
            if (size <= 0f) return;
            float stroke = Math.max(1.5f, size * 0.11f);
            paint.setStrokeWidth(stroke);
            float cx = w * 0.44f;
            float cy = h * 0.44f;
            float radius = size * 0.27f;
            canvas.drawCircle(cx, cy, radius, paint);
            float offset = radius * 0.72f;
            float handleEnd = size * 0.28f;
            canvas.drawLine(cx + offset, cy + offset,
                    cx + offset + handleEnd, cy + offset + handleEnd, paint);
        }
    }

    static final class Popup {
        private final Context context;
        private final Context moduleContext;
        private final WindowManager windowManager;
        private final SharedPreferences prefs;
        private final ColorOsTasks tasks;

        private final FrameLayout root;
        private final View scrim;
        private final FrameLayout arcLayer;
        private final FrameLayout[] arcButtons = new FrameLayout[ARC_TOTAL_ITEMS];
        private final ImageView[] arcIcons = new ImageView[ARC_APP_COUNT];
        private final AppItem[] arcEntries = new AppItem[ARC_APP_COUNT];
        private final float[] arcTargetX = new float[ARC_TOTAL_ITEMS];
        private final float[] arcTargetY = new float[ARC_TOTAL_ITEMS];
        private float arcOriginX;
        private float arcOriginY;

        private final LinearLayout sheetPanel;
        private final AssistantPanelBlur sheetBlur;
        private final View dragHandle;
        private final TextView sheetTitle;
        private final TextView resetButton;
        private final TextView editButton;
        private final LinearLayout pinnedStripContainer;
        private final TextView pinnedHint;
        private final LinearLayout pinnedSlotsRow;
        private final FrameLayout[] pinnedSlotHolders = new FrameLayout[ARC_APP_COUNT];
        private final ImageView[] pinnedSlotIcons = new ImageView[ARC_APP_COUNT];
        private final TextView[] pinnedSlotNumbers = new TextView[ARC_APP_COUNT];
        private final TextView[] pinnedSlotRemove = new TextView[ARC_APP_COUNT];
        private final SearchIconView searchIcon;
        private final EditText searchInput;
        private final TextView clearSearch;
        private final TextView emptyMessage;
        private final RecyclerView appGrid;
        private final GridAdapter gridAdapter;
        private final FrameLayout keyboardContainer;
        private final LinearLayout keyboardPanel;
        private final List<TextView> keyboardKeys = new ArrayList<>();
        private final List<String> queryKeys = new ArrayList<>();
        private int keyboardGravity = Gravity.CENTER_HORIZONTAL;

        private final List<AppItem> allApps = new ArrayList<>();
        private final List<String> pinnedKeys = new ArrayList<>();
        private final List<String> recentPackageOrder = new ArrayList<>();
        private final LruCache<String, Bitmap> iconCache = new LruCache<>(ICON_CACHE_BYTES) {
            @Override protected int sizeOf(String key, Bitmap value) {
                return value.getAllocationByteCount();
            }
        };
        private final Set<String> iconsLoading = new HashSet<>();

        private WindowManager.LayoutParams windowParams;
        private boolean fromLeft;
        private boolean darkMode;
        private boolean attached;
        private boolean visible;
        private boolean closing;
        private boolean sheetOpen;
        private boolean editMode;
        private long iconCacheGeneration = -1;
        private boolean indexRequested;
        private int loadVersion;

        Popup(Context context, Context moduleContext) {
            this.context = context;
            this.moduleContext = moduleContext;
            this.windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            this.tasks = new ColorOsTasks(context);
            this.darkMode = isNightMode(context.getResources().getConfiguration());
            this.gridAdapter = new GridAdapter();
            ensurePackageReceiver(context);
            loadPinnedKeys();

            root = new FrameLayout(context) {
                @Override protected void onConfigurationChanged(Configuration newConfig) {
                    super.onConfigurationChanged(newConfig);
                    updateDarkMode(newConfig);
                }

                @Override public boolean dispatchKeyEvent(KeyEvent event) {
                    if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                        if (event.getAction() == KeyEvent.ACTION_UP) {
                            handleBackPressed();
                        }
                        return true;
                    }
                    return super.dispatchKeyEvent(event);
                }
            };
            root.setVisibility(View.GONE);
            root.setFocusableInTouchMode(true);

            scrim = new View(context);
            scrim.setBackgroundColor(scrimColor());
            scrim.setAlpha(0f);
            scrim.setOnClickListener(v -> close());
            root.addView(scrim, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            arcLayer = new FrameLayout(context);
            arcLayer.setClipChildren(false);
            arcLayer.setClipToPadding(false);
            root.addView(arcLayer, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            int arcBtnSize = dp(44);
            ViewOutlineProvider squircleOutline = new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline outline) {
                    float corner = Math.min(view.getWidth(), view.getHeight()) * 0.28f;
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), corner);
                    outline.setAlpha(1f);
                }
            };

            for (int i = 0; i < ARC_APP_COUNT; i++) {
                final int slot = i;
                FrameLayout holder = new FrameLayout(context);

                ImageView icon = new ImageView(context);
                icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
                holder.addView(icon, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                holder.setOnTouchListener((v, event) -> handleArcItemTouch(v, event, () -> {
                    AppItem item = arcEntries[slot];
                    if (item != null) launchFloating(item, v);
                }));

                arcButtons[i] = holder;
                arcIcons[i] = icon;
                arcLayer.addView(holder, new FrameLayout.LayoutParams(arcBtnSize, arcBtnSize));
            }

            // 6th item: ColorOS rounded-square blue tile with three white dots
            FrameLayout moreHolder = new FrameLayout(context);
            moreHolder.setElevation(dp(6));
            moreHolder.setOutlineProvider(squircleOutline);
            moreHolder.setClipToOutline(true);
            MoreDotsView dotsView = new MoreDotsView(context);
            moreHolder.addView(dotsView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            moreHolder.setContentDescription(moduleContext.getString(R.string.hk_fp_more_apps));
            moreHolder.setOnTouchListener((v, event) -> handleArcItemTouch(v, event, this::openAllAppsSheet));
            arcButtons[ARC_APP_COUNT] = moreHolder;
            arcLayer.addView(moreHolder, new FrameLayout.LayoutParams(arcBtnSize, arcBtnSize));

            // Expandable All-Apps + Favorites Editor Sheet (ColorOS frosted glass card)
            sheetPanel = new LinearLayout(context);
            sheetPanel.setOrientation(LinearLayout.VERTICAL);
            sheetPanel.setPadding(dp(18), dp(10), dp(18), dp(16));
            sheetPanel.setBackground(sheetBackground());
            sheetPanel.setElevation(0f);
            sheetPanel.setVisibility(View.GONE);
            sheetPanel.setOnClickListener(v -> { });

            // Top drag handle pill (ColorOS bottom sheet indicator)
            dragHandle = new View(context);
            dragHandle.setBackground(roundedRect(paletteColor(0x26000000, 0x33FFFFFF), dp(2)));
            LinearLayout.LayoutParams handleParams = new LinearLayout.LayoutParams(dp(36), dp(4));
            handleParams.gravity = Gravity.CENTER_HORIZONTAL;
            handleParams.bottomMargin = dp(10);
            sheetPanel.addView(dragHandle, handleParams);

            Typeface mediumTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL);

            // Header Row
            LinearLayout header = new LinearLayout(context);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);

            sheetTitle = new TextView(context);
            sheetTitle.setTextSize(17);
            sheetTitle.setTypeface(mediumTypeface);
            sheetTitle.setTextColor(textPrimary());
            sheetTitle.setText(moduleContext.getString(R.string.hk_fp_title));
            header.addView(sheetTitle, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            resetButton = new TextView(context);
            resetButton.setTextSize(12.5f);
            resetButton.setTypeface(mediumTypeface);
            resetButton.setTextColor(textSecondary());
            resetButton.setBackground(pillRipple(paletteColor(0x0E000000, 0x18FFFFFF)));
            resetButton.setText(moduleContext.getString(R.string.hk_fp_reset));
            resetButton.setPadding(dp(12), dp(5), dp(12), dp(5));
            resetButton.setVisibility(View.GONE);
            resetButton.setOnClickListener(v -> {
                HapticFeedbackUtils.perform(context, v, HapticFeedbackConstants.CONTEXT_CLICK);
                pinnedKeys.clear();
                savePinnedKeys();
                updatePinnedStrip();
                refreshHeader();
                gridAdapter.notifyDataSetChanged();
                refreshArcItems();
            });
            LinearLayout.LayoutParams resetParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            resetParams.rightMargin = dp(8);
            header.addView(resetButton, resetParams);

            editButton = new TextView(context);
            editButton.setTextSize(12.5f);
            editButton.setTypeface(mediumTypeface);
            editButton.setTextColor(accentBlue());
            editButton.setBackground(pillRipple(accentTint()));
            editButton.setText(moduleContext.getString(R.string.hk_fp_edit));
            editButton.setPadding(dp(13), dp(5), dp(13), dp(5));
            editButton.setOnClickListener(v -> {
                HapticFeedbackUtils.perform(context, v, HapticFeedbackConstants.CONTEXT_CLICK);
                setEditMode(!editMode);
            });
            header.addView(editButton, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            sheetPanel.addView(header, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // Pinned Strip (Edit mode only)
            pinnedStripContainer = new LinearLayout(context);
            pinnedStripContainer.setOrientation(LinearLayout.VERTICAL);
            pinnedStripContainer.setVisibility(View.GONE);
            pinnedStripContainer.setPadding(dp(12), dp(10), dp(12), dp(10));
            pinnedStripContainer.setBackground(roundedRect(paletteColor(0x0A000000, 0x12FFFFFF), dp(18)));

            pinnedHint = new TextView(context);
            pinnedHint.setTextSize(11.5f);
            pinnedHint.setTextColor(textSecondary());
            pinnedHint.setText(moduleContext.getString(R.string.hk_fp_edit_hint));
            pinnedStripContainer.addView(pinnedHint, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            pinnedSlotsRow = new LinearLayout(context);
            pinnedSlotsRow.setOrientation(LinearLayout.HORIZONTAL);
            pinnedSlotsRow.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams slotsRowParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slotsRowParams.topMargin = dp(8);
            pinnedStripContainer.addView(pinnedSlotsRow, slotsRowParams);

            int slotSize = dp(44);
            for (int i = 0; i < ARC_APP_COUNT; i++) {
                final int index = i;
                FrameLayout slotBox = new FrameLayout(context);
                slotBox.setClipChildren(false);
                LinearLayout.LayoutParams boxParams = new LinearLayout.LayoutParams(0, dp(50), 1f);
                pinnedSlotsRow.addView(slotBox, boxParams);

                FrameLayout slotHolder = new FrameLayout(context);
                slotHolder.setBackground(emptySlotDrawable());

                TextView num = new TextView(context);
                num.setText(String.valueOf(i + 1));
                num.setTextSize(13);
                num.setTypeface(mediumTypeface);
                num.setGravity(Gravity.CENTER);
                num.setTextColor(textSecondary());
                slotHolder.addView(num, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                ImageView icon = new ImageView(context);
                icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
                icon.setVisibility(View.GONE);
                slotHolder.addView(icon, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                FrameLayout.LayoutParams circleParams = new FrameLayout.LayoutParams(slotSize, slotSize, Gravity.CENTER);
                slotBox.addView(slotHolder, circleParams);

                TextView removeBadge = new TextView(context);
                removeBadge.setText("×");
                removeBadge.setTextSize(11);
                removeBadge.setTextColor(Color.WHITE);
                removeBadge.setGravity(Gravity.CENTER);
                removeBadge.setBackground(badgeDrawable(0xFFE5484D));
                removeBadge.setVisibility(View.GONE);
                FrameLayout.LayoutParams removeParams = new FrameLayout.LayoutParams(dp(17), dp(17),
                        Gravity.TOP | Gravity.END);
                removeParams.rightMargin = dp(3);
                slotBox.addView(removeBadge, removeParams);

                slotBox.setOnClickListener(v -> {
                    if (index < pinnedKeys.size()) {
                        HapticFeedbackUtils.perform(context, v, HapticFeedbackConstants.CONTEXT_CLICK);
                        pinnedKeys.remove(index);
                        savePinnedKeys();
                        updatePinnedStrip();
                        refreshHeader();
                        gridAdapter.notifyDataSetChanged();
                        refreshArcItems();
                    }
                });

                pinnedSlotHolders[i] = slotHolder;
                pinnedSlotIcons[i] = icon;
                pinnedSlotNumbers[i] = num;
                pinnedSlotRemove[i] = removeBadge;
            }

            LinearLayout.LayoutParams stripParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stripParams.topMargin = dp(12);
            sheetPanel.addView(pinnedStripContainer, stripParams);

            // Search Bar (ColorOS full pill style; tap clears input, uses built-in letter keyboard)
            FrameLayout searchContainer = new FrameLayout(context);
            searchInput = new EditText(context);
            searchInput.setSingleLine(true);
            searchInput.setTextSize(13.5f);
            searchInput.setHint(moduleContext.getString(R.string.hk_fp_search_hint));
            searchInput.setTextColor(textPrimary());
            searchInput.setHintTextColor(textSecondary());
            searchInput.setPadding(dp(38), 0, dp(36), 0);
            searchInput.setCursorVisible(false);
            searchInput.setFocusable(false);
            searchInput.setClickable(true);
            searchInput.setShowSoftInputOnFocus(false);
            searchInput.setBackground(roundedRect(paletteColor(0x0D000000, 0x16FFFFFF), dp(19)));
            searchInput.setOnClickListener(v -> {
                if (!queryKeys.isEmpty()) {
                    HapticFeedbackUtils.perform(context, v, HapticFeedbackConstants.CONTEXT_CLICK);
                    queryKeys.clear();
                    updateSearchDisplay();
                    applyFilter();
                }
            });
            searchContainer.addView(searchInput, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            searchIcon = new SearchIconView(context, textSecondary());
            FrameLayout.LayoutParams searchIconParams = new FrameLayout.LayoutParams(
                    dp(16), dp(16), Gravity.START | Gravity.CENTER_VERTICAL);
            searchIconParams.leftMargin = dp(14);
            searchContainer.addView(searchIcon, searchIconParams);

            clearSearch = new TextView(context);
            clearSearch.setText("×");
            clearSearch.setTextSize(17);
            clearSearch.setGravity(Gravity.CENTER);
            clearSearch.setTextColor(textSecondary());
            clearSearch.setVisibility(View.GONE);
            clearSearch.setOnClickListener(v -> searchInput.performClick());
            searchContainer.addView(clearSearch, new FrameLayout.LayoutParams(dp(36),
                    ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END));

            LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
            searchParams.topMargin = dp(12);
            sheetPanel.addView(searchContainer, searchParams);

            // Grid Area
            FrameLayout gridArea = new FrameLayout(context);
            emptyMessage = new TextView(context);
            emptyMessage.setTextSize(13);
            emptyMessage.setTextColor(textSecondary());
            emptyMessage.setGravity(Gravity.CENTER);
            emptyMessage.setVisibility(View.GONE);
            gridArea.addView(emptyMessage, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            appGrid = new RecyclerView(context);
            appGrid.setLayoutManager(new GridLayoutManager(context, 4));
            appGrid.setItemAnimator(null);
            appGrid.setClipToPadding(false);
            appGrid.setVerticalScrollBarEnabled(false);
            appGrid.setPadding(0, dp(8), 0, dp(6));
            appGrid.setAdapter(gridAdapter);
            gridArea.addView(appGrid, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            LinearLayout.LayoutParams gridParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            gridParams.topMargin = dp(6);
            sheetPanel.addView(gridArea, gridParams);

            // Built-in compact letter keyboard (centered by default; tap left/right blank area to shift)
            keyboardContainer = new FrameLayout(context);
            keyboardContainer.setOnTouchListener((v, event) -> {
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    int targetGravity = event.getX() < v.getWidth() / 2f
                            ? Gravity.LEFT : Gravity.RIGHT;
                    setKeyboardAlignment(targetGravity, true);
                }
                return true;
            });

            keyboardPanel = new LinearLayout(context);
            keyboardPanel.setOrientation(LinearLayout.VERTICAL);
            keyboardPanel.setOnClickListener(v -> { });
            addKeyboardRow(keyboardPanel, new String[]{"QW", "ER", "TY", "UI", "OP"});
            addKeyboardRow(keyboardPanel, new String[]{"AS", "DF", "GH", "JK", "L"});
            addKeyboardRow(keyboardPanel, new String[]{"ZX", "CV", "BN", "M"});
            keyboardContainer.addView(keyboardPanel, new FrameLayout.LayoutParams(
                    dp(232), ViewGroup.LayoutParams.WRAP_CONTENT, keyboardGravity));

            LinearLayout.LayoutParams kbParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            kbParams.topMargin = dp(8);
            sheetPanel.addView(keyboardContainer, kbParams);

            root.addView(sheetPanel, buildSheetLayoutParams());
            sheetBlur = new AssistantPanelBlur(sheetPanel,
                    context.getResources().getDisplayMetrics().density, SHEET_CORNER_DP);
        }

        void prepare() {
            if (attached) return;
            if (!attachWindow()) return;
            ensureAppsLoaded();
        }

        void show(boolean fromLeft) {
            RecentTaskSwitcher.dismissActivePopup();
            AppLauncherPanel.dismissActivePopup();
            this.fromLeft = fromLeft;
            if (!attachWindow()) return;
            synchronized (FloatingWindowPicker.class) {
                if (active != null && active != this) active.closeImmediately();
                active = this;
            }

            cancelAllAnimations();
            closing = false;
            visible = true;
            sheetOpen = false;
            editMode = false;

            windowParams.alpha = 1f;
            windowParams.flags &= ~(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            windowManager.updateViewLayout(root, windowParams);

            updateDarkMode(context.getResources().getConfiguration());
            loadPinnedKeys();

            sheetBlur.stop();
            sheetPanel.setVisibility(View.GONE);
            arcLayer.setVisibility(View.VISIBLE);
            root.setVisibility(View.VISIBLE);
            root.requestFocus();

            ensureAppsLoaded();
            refreshRecentOrderAsync();
            refreshArcItems();

            root.post(() -> {
                if (!isCurrent()) return;
                layoutArcPositions();
                animateArcIn();
            });
        }

        private void setKeyboardAlignment(int gravity, boolean animate) {
            if (keyboardGravity == gravity) return;
            float oldLeft = keyboardPanel.getLeft();
            keyboardGravity = gravity;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) keyboardPanel.getLayoutParams();
            lp.gravity = gravity;
            keyboardPanel.setLayoutParams(lp);
            if (animate && keyboardContainer.getWidth() > 0) {
                HapticFeedbackUtils.perform(context, keyboardContainer, HapticFeedbackConstants.CONTEXT_CLICK);
                keyboardPanel.post(() -> {
                    float delta = oldLeft - keyboardPanel.getLeft();
                    keyboardPanel.animate().cancel();
                    keyboardPanel.setTranslationX(delta);
                    keyboardPanel.animate()
                            .translationX(0f)
                            .setDuration(180L)
                            .setInterpolator(new PathInterpolator(0.2f, 0.9f, 0.25f, 1f))
                            .start();
                });
            }
        }

        private void addKeyboardRow(LinearLayout keyboard, String[] keys) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
            for (String key : keys) {
                TextView button = new TextView(context);
                button.setText(key);
                button.setTextSize(12);
                button.setTypeface(medium);
                button.setGravity(Gravity.CENTER);
                button.setTextColor(paletteColor(0xFF1D2229, 0xFFE8ECF2));
                button.setBackground(keycapBackground());
                keyboardKeys.add(button);
                button.setOnClickListener(view -> {
                    view.animate().cancel();
                    view.setScaleX(0.92f);
                    view.setScaleY(0.92f);
                    view.animate().scaleX(1f).scaleY(1f).setDuration(110L).start();
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    queryKeys.add(key.toLowerCase(Locale.ROOT));
                    updateSearchDisplay();
                    applyFilter();
                });
                LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(0, dp(34), 1f);
                buttonParams.setMargins(dp(2.5f), dp(2.5f), dp(2.5f), dp(2.5f));
                row.addView(button, buttonParams);
            }
            keyboard.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(39)));
        }

        private void updateSearchDisplay() {
            clearSearch.setVisibility(queryKeys.isEmpty() ? View.GONE : View.VISIBLE);
            if (queryKeys.isEmpty()) {
                searchInput.setText("");
                return;
            }
            StringBuilder text = new StringBuilder();
            for (String key : queryKeys) {
                if (text.length() > 0) text.append(' ');
                text.append(key.toUpperCase(Locale.ROOT));
            }
            searchInput.setText(text);
        }

        private void handleBackPressed() {
            if (sheetOpen) {
                if (editMode) {
                    setEditMode(false);
                } else {
                    returnToArc();
                }
            } else {
                close();
            }
        }

        private void openAllAppsSheet() {
            if (!isCurrent() || sheetOpen) return;
            sheetOpen = true;
            editMode = false;
            queryKeys.clear();
            updateSearchDisplay();
            setKeyboardAlignment(Gravity.CENTER_HORIZONTAL, false);
            keyboardContainer.setVisibility(View.VISIBLE);
            refreshHeader();
            updatePinnedStrip();
            pinnedStripContainer.setVisibility(View.GONE);
            applyFilter();

            // Animate arc out quickly and soften scrim so glass blur is clean and uniform
            scrim.animate().cancel();
            scrim.animate().alpha(0.32f).setDuration(200L).start();
            for (int i = 0; i < ARC_TOTAL_ITEMS; i++) {
                View btn = arcButtons[i];
                btn.animate().cancel();
                btn.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(140L).start();
            }
            arcLayer.postDelayed(() -> {
                if (isCurrent() && sheetOpen) arcLayer.setVisibility(View.GONE);
            }, 140L);

            sheetBlur.stop();
            sheetPanel.setLayoutParams(buildSheetLayoutParams());
            sheetPanel.setVisibility(View.VISIBLE);
            sheetPanel.setScaleX(1f);
            sheetPanel.setScaleY(1f);
            sheetPanel.setAlpha(0f);
            sheetPanel.setTranslationY(dp(24));
            sheetBlur.start();
            sheetPanel.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(220L)
                    .setInterpolator(new PathInterpolator(0.2f, 0.9f, 0.2f, 1f))
                    .start();
        }

        private void returnToArc() {
            if (!isCurrent() || !sheetOpen) return;
            sheetOpen = false;
            editMode = false;
            sheetPanel.animate().cancel();
            sheetPanel.animate()
                    .alpha(0f)
                    .translationY(dp(24))
                    .setDuration(160L)
                    .setInterpolator(new PathInterpolator(0.4f, 0f, 1f, 1f))
                    .withEndAction(() -> {
                        if (!sheetOpen) {
                            sheetBlur.stop();
                            sheetPanel.setVisibility(View.GONE);
                        }
                    })
                    .start();

            refreshArcItems();
            arcLayer.setVisibility(View.VISIBLE);
            layoutArcPositions();
            animateArcIn();
        }

        private void setEditMode(boolean enabled) {
            editMode = enabled;
            pinnedStripContainer.setVisibility(enabled ? View.VISIBLE : View.GONE);
            keyboardContainer.setVisibility(enabled ? View.GONE : View.VISIBLE);
            refreshHeader();
            updatePinnedStrip();
            gridAdapter.notifyDataSetChanged();
        }

        private void refreshHeader() {
            if (editMode) {
                sheetTitle.setText(moduleContext.getString(
                        R.string.hk_fp_edit_title, pinnedKeys.size(), ARC_APP_COUNT));
                editButton.setText(moduleContext.getString(R.string.hk_fp_done));
                resetButton.setVisibility(pinnedKeys.isEmpty() ? View.GONE : View.VISIBLE);
            } else {
                sheetTitle.setText(moduleContext.getString(R.string.hk_fp_title));
                editButton.setText(moduleContext.getString(R.string.hk_fp_edit));
                resetButton.setVisibility(View.GONE);
            }
        }

        private void updatePinnedStrip() {
            Map<String, AppItem> byKey = buildAppMap();
            for (int i = 0; i < ARC_APP_COUNT; i++) {
                if (i < pinnedKeys.size()) {
                    AppItem item = byKey.get(pinnedKeys.get(i));
                    if (item != null) {
                        pinnedSlotHolders[i].setBackground(null);
                        pinnedSlotNumbers[i].setVisibility(View.GONE);
                        pinnedSlotIcons[i].setVisibility(View.VISIBLE);
                        pinnedSlotRemove[i].setVisibility(View.VISIBLE);
                        bindIcon(pinnedSlotIcons[i], item, dp(44));
                        continue;
                    }
                }
                pinnedSlotHolders[i].setBackground(emptySlotDrawable());
                pinnedSlotNumbers[i].setVisibility(View.VISIBLE);
                pinnedSlotIcons[i].setVisibility(View.GONE);
                pinnedSlotIcons[i].setTag(null);
                pinnedSlotIcons[i].setImageDrawable(null);
                pinnedSlotRemove[i].setVisibility(View.GONE);
            }
        }

        private boolean handleArcItemTouch(View view, MotionEvent event, Runnable onClick) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().cancel();
                    view.animate().scaleX(0.88f).scaleY(0.88f).setDuration(90L).start();
                    return true;
                case MotionEvent.ACTION_UP:
                    view.animate().cancel();
                    view.animate().scaleX(1f).scaleY(1f).setDuration(110L).start();
                    if (event.getX() >= -dp(8) && event.getY() >= -dp(8)
                            && event.getX() <= view.getWidth() + dp(8)
                            && event.getY() <= view.getHeight() + dp(8)) {
                        HapticFeedbackUtils.perform(context, view, HapticFeedbackConstants.CONTEXT_CLICK);
                        onClick.run();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    view.animate().cancel();
                    view.animate().scaleX(1f).scaleY(1f).setDuration(110L).start();
                    return true;
                default:
                    return true;
            }
        }

        private void layoutArcPositions() {
            int width = root.getWidth() > 0 ? root.getWidth()
                    : context.getResources().getDisplayMetrics().widthPixels;
            int height = root.getHeight() > 0 ? root.getHeight()
                    : context.getResources().getDisplayMetrics().heightPixels;
            int bottomInset = navigationBarBottomInset();
            int btnSize = dp(44);
            float half = btnSize / 2f;

            float radius = Math.min(dp(174), Math.max(dp(146), width * 0.43f));
            arcOriginX = fromLeft ? dp(36) : (width - dp(36));
            arcOriginY = height - bottomInset - dp(34);

            // 6 icons along a 90-degree quarter-circle:
            // index 0 = top (90°), index 1..4 = middle arc, index 5 = bottom end (0°, blue "•••")
            for (int i = 0; i < ARC_TOTAL_ITEMS; i++) {
                double angleDeg = 90.0 - (90.0 * i / (ARC_TOTAL_ITEMS - 1));
                double rad = Math.toRadians(angleDeg);
                float cx = fromLeft
                        ? (float) (arcOriginX + radius * Math.cos(rad))
                        : (float) (arcOriginX - radius * Math.cos(rad));
                float cy = (float) (arcOriginY - radius * Math.sin(rad));
                arcTargetX[i] = cx - half;
                arcTargetY[i] = cy - half;
            }
        }

        private void animateArcIn() {
            scrim.animate().cancel();
            scrim.animate().alpha(1f).setDuration(200L).start();

            int btnSize = dp(44);
            float startX = arcOriginX - btnSize / 2f;
            float startY = arcOriginY - btnSize / 2f;
            PathInterpolator spring = new PathInterpolator(0.22f, 1.12f, 0.36f, 1f);

            for (int i = 0; i < ARC_TOTAL_ITEMS; i++) {
                View btn = arcButtons[i];
                btn.animate().cancel();
                btn.setX(startX);
                btn.setY(startY);
                btn.setScaleX(0.32f);
                btn.setScaleY(0.32f);
                btn.setAlpha(0f);
                btn.animate()
                        .x(arcTargetX[i])
                        .y(arcTargetY[i])
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setStartDelay(i * 18L)
                        .setDuration(260L)
                        .setInterpolator(spring)
                        .start();
            }
        }

        private void close() {
            if (!visible || closing) return;
            closing = true;

            scrim.animate().cancel();
            scrim.animate().alpha(0f).setDuration(170L).start();

            if (sheetOpen) {
                sheetPanel.animate().cancel();
                sheetPanel.animate()
                        .alpha(0f)
                        .translationY(dp(24))
                        .setDuration(170L)
                        .setInterpolator(new PathInterpolator(0.4f, 0f, 1f, 1f))
                        .withEndAction(this::finishClose)
                        .start();
            } else {
                sheetBlur.stop();
                int btnSize = dp(44);
                float endX = arcOriginX - btnSize / 2f;
                float endY = arcOriginY - btnSize / 2f;
                PathInterpolator out = new PathInterpolator(0.4f, 0f, 1f, 1f);
                for (int i = 0; i < ARC_TOTAL_ITEMS; i++) {
                    View btn = arcButtons[i];
                    btn.animate().cancel();
                    var anim = btn.animate()
                            .x(endX)
                            .y(endY)
                            .scaleX(0.35f)
                            .scaleY(0.35f)
                            .alpha(0f)
                            .setDuration(165L)
                            .setInterpolator(out);
                    if (i == ARC_TOTAL_ITEMS - 1) {
                        anim.withEndAction(this::finishClose);
                    }
                    anim.start();
                }
            }
        }

        private void closeImmediately() {
            cancelAllAnimations();
            if (attached) finishClose();
        }

        private void finishClose() {
            visible = false;
            closing = false;
            sheetOpen = false;
            editMode = false;
            keyboardPanel.animate().cancel();
            keyboardPanel.setTranslationX(0f);
            cancelAllAnimations();
            sheetBlur.stop();
            sheetPanel.setVisibility(View.GONE);
            arcLayer.setVisibility(View.GONE);
            scrim.setAlpha(0f);
            root.setVisibility(View.GONE);
            root.clearFocus();
            windowParams.alpha = 0f;
            windowParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            windowManager.updateViewLayout(root, windowParams);
            synchronized (FloatingWindowPicker.class) {
                if (active == this) active = null;
            }
        }

        void release() {
            closeImmediately();
            loadVersion++;
            sheetBlur.stop();
            synchronized (CACHE_LOCK) { pendingPopups.remove(this); }
            if (attached) {
                try { windowManager.removeViewImmediate(root); } catch (RuntimeException ignored) { }
                attached = false;
            }
            iconCache.evictAll();
            allApps.clear();
            releasePackageReceiver();
        }

        private void cancelAllAnimations() {
            scrim.animate().withEndAction(null).cancel();
            sheetPanel.animate().withEndAction(null).cancel();
            for (View btn : arcButtons) {
                btn.animate().withEndAction(null).cancel();
            }
        }

        private boolean attachWindow() {
            if (attached) return true;
            windowParams = buildLayoutParams();
            windowParams.alpha = 0f;
            windowParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            Throwable lastError = null;
            for (int type : WINDOW_TYPES) {
                windowParams.type = type;
                try {
                    windowManager.addView(root, windowParams);
                    attached = true;
                    return true;
                } catch (Throwable error) {
                    lastError = error;
                    try { windowManager.removeViewImmediate(root); } catch (Throwable ignored) { }
                }
            }
            if (lastError != null) Log.w(TAG, "Cannot attach floating picker", lastError);
            return false;
        }

        private WindowManager.LayoutParams buildLayoutParams() {
            int flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    WINDOW_TYPES[0], flags, PixelFormat.TRANSLUCENT);
            params.token = new Binder();
            params.gravity = Gravity.TOP | Gravity.START;
            params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING;
            if (Build.VERSION.SDK_INT >= 30) params.setFitInsetsTypes(0);
            params.setTitle(TITLE);
            params.packageName = context.getPackageName();
            if (Build.VERSION.SDK_INT >= 28) {
                params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            }
            try { WindowManager.LayoutParams.class.getMethod("setTrustedOverlay").invoke(params); }
            catch (Throwable ignored) { }
            return params;
        }

        private FrameLayout.LayoutParams buildSheetLayoutParams() {
            int screenWidth = context.getResources().getDisplayMetrics().widthPixels;
            int screenHeight = context.getResources().getDisplayMetrics().heightPixels;
            int width = Math.min(dp(360), Math.max(dp(280), screenWidth - dp(24)));
            int height = Math.min(dp(490), Math.round(screenHeight * 0.64f));
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    width, height, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            params.bottomMargin = navigationBarBottomInset() + dp(18);
            return params;
        }

        private int navigationBarBottomInset() {
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsets insets = root.getRootWindowInsets();
                if (insets != null) {
                    int bottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                    if (bottom > 0) return bottom;
                }
            }
            return dp(24);
        }

        private void loadPinnedKeys() {
            pinnedKeys.clear();
            String raw = prefs.getString(KEY_PINNED_APPS, "");
            if (raw == null || raw.isEmpty()) return;
            try {
                JSONArray array = new JSONArray(raw);
                for (int i = 0; i < array.length() && pinnedKeys.size() < ARC_APP_COUNT; i++) {
                    String key = array.optString(i, "");
                    if (!key.isEmpty() && !pinnedKeys.contains(key)) pinnedKeys.add(key);
                }
            } catch (JSONException ignored) { }
        }

        private void savePinnedKeys() {
            JSONArray array = new JSONArray();
            for (String key : pinnedKeys) array.put(key);
            prefs.edit().putString(KEY_PINNED_APPS, array.toString()).apply();
        }

        private void ensureAppsLoaded() {
            List<AppItem> existing;
            long generation;
            synchronized (CACHE_LOCK) {
                existing = cachedApps;
                generation = cacheGeneration;
                if (existing != null) {
                    indexRequested = true;
                } else {
                    if (!pendingPopups.contains(this)) pendingPopups.add(this);
                    if (indexLoading) {
                        indexRequested = true;
                        return;
                    }
                    indexLoading = true;
                    indexRequested = true;
                }
            }
            if (existing != null) {
                applyLoadedApps(existing, generation);
                return;
            }
            final int requestVersion = ++loadVersion;
            INDEX_WORKER.execute(() -> {
                List<AppItem> loaded = queryAllLauncherApps(context);
                List<Popup> waiting;
                long currentGen;
                synchronized (CACHE_LOCK) {
                    cachedApps = loaded;
                    indexLoading = false;
                    currentGen = cacheGeneration;
                    waiting = new ArrayList<>(pendingPopups);
                    pendingPopups.clear();
                }
                MAIN.post(() -> {
                    if (requestVersion != loadVersion) return;
                    for (Popup popup : waiting) {
                        popup.applyLoadedApps(loaded, currentGen);
                    }
                });
            });
        }

        private void onPackageListChanged() {
            indexRequested = false;
            ensureAppsLoaded();
        }

        private void applyLoadedApps(List<AppItem> loaded, long generation) {
            if (iconCacheGeneration != generation) {
                iconCache.evictAll();
                iconsLoading.clear();
                iconCacheGeneration = generation;
            }
            allApps.clear();
            allApps.addAll(loaded);
            refreshArcItems();
            if (sheetOpen) {
                updatePinnedStrip();
                applyFilter();
            }
        }

        private void refreshRecentOrderAsync() {
            INDEX_WORKER.execute(() -> {
                List<String> order = new ArrayList<>();
                try {
                    List<RecentTaskCard> recent = tasks.recentTasks();
                    for (RecentTaskCard card : recent) {
                        String pkg = card.lockPackageName;
                        if (pkg != null && !pkg.isEmpty() && !"com.android.launcher".equals(pkg)) {
                            String entry = pkg + "|" + card.userId;
                            if (!order.contains(entry)) order.add(entry);
                        }
                    }
                } catch (Throwable error) {
                    Log.w(TAG, "Cannot read recent tasks for float picker", error);
                }
                MAIN.post(() -> {
                    recentPackageOrder.clear();
                    recentPackageOrder.addAll(order);
                    if (visible) refreshArcItems();
                });
            });
        }

        private void refreshArcItems() {
            List<AppItem> resolved = resolveArcApps();
            for (int i = 0; i < ARC_APP_COUNT; i++) {
                AppItem item = i < resolved.size() ? resolved.get(i) : null;
                arcEntries[i] = item;
                if (item != null) {
                    arcButtons[i].setVisibility(View.VISIBLE);
                    arcButtons[i].setContentDescription(item.label);
                    bindIcon(arcIcons[i], item, dp(44));
                } else {
                    arcButtons[i].setVisibility(View.INVISIBLE);
                    arcIcons[i].setImageDrawable(null);
                }
            }
        }

        private List<AppItem> resolveArcApps() {
            List<AppItem> result = new ArrayList<>(ARC_APP_COUNT);
            Set<String> usedKeys = new HashSet<>();
            Map<String, AppItem> byKey = buildAppMap();
            Map<String, AppItem> byPkgUser = new HashMap<>();
            for (AppItem item : allApps) {
                String pk = item.component.getPackageName() + "|" + item.userId;
                byPkgUser.putIfAbsent(pk, item);
            }

            // 1. User-pinned favorites first
            for (String pinnedKey : pinnedKeys) {
                if (result.size() >= ARC_APP_COUNT) break;
                AppItem match = byKey.get(pinnedKey);
                if (match == null) {
                    int sep = pinnedKey.lastIndexOf('|');
                    if (sep > 0) {
                        String compPart = pinnedKey.substring(0, sep);
                        int slash = compPart.indexOf('/');
                        String pkg = slash > 0 ? compPart.substring(0, slash) : compPart;
                        match = byPkgUser.get(pkg + pinnedKey.substring(sep));
                    }
                }
                if (match != null && usedKeys.add(match.key)) {
                    result.add(match);
                }
            }

            // 2. Fill remaining slots with recent tasks
            for (String recentPkgUser : recentPackageOrder) {
                if (result.size() >= ARC_APP_COUNT) break;
                AppItem match = byPkgUser.get(recentPkgUser);
                if (match != null && usedKeys.add(match.key)) {
                    result.add(match);
                }
            }

            // 3. Fallback to installed apps
            for (AppItem item : allApps) {
                if (result.size() >= ARC_APP_COUNT) break;
                if (usedKeys.add(item.key)) {
                    result.add(item);
                }
            }
            return result;
        }

        private Map<String, AppItem> buildAppMap() {
            Map<String, AppItem> map = new HashMap<>(allApps.size());
            for (AppItem item : allApps) map.put(item.key, item);
            return map;
        }

        private void applyFilter() {
            List<AppItem> filtered;
            if (queryKeys.isEmpty()) {
                filtered = new ArrayList<>(allApps);
            } else {
                List<long[]> scored = new ArrayList<>();
                for (int i = 0; i < allApps.size(); i++) {
                    int score = allApps.get(i).matchScore(queryKeys);
                    if (score != Integer.MAX_VALUE) {
                        scored.add(new long[]{score, i});
                    }
                }
                scored.sort((a, b) -> {
                    int cmp = Long.compare(a[0], b[0]);
                    return cmp != 0 ? cmp : Long.compare(a[1], b[1]);
                });
                filtered = new ArrayList<>(scored.size());
                for (long[] pair : scored) {
                    filtered.add(allApps.get((int) pair[1]));
                }
            }
            gridAdapter.setItems(filtered);
            if (filtered.isEmpty()) {
                emptyMessage.setText(allApps.isEmpty()
                        ? moduleContext.getString(R.string.hk_app_launcher_preparing)
                        : moduleContext.getString(R.string.hk_app_launcher_no_matches));
                emptyMessage.setVisibility(View.VISIBLE);
            } else {
                emptyMessage.setVisibility(View.GONE);
            }
        }

        private void togglePinned(AppItem item, View view) {
            int existing = pinnedKeys.indexOf(item.key);
            if (existing >= 0) {
                pinnedKeys.remove(existing);
            } else {
                if (pinnedKeys.size() >= ARC_APP_COUNT) {
                    Toast.makeText(context,
                            moduleContext.getString(R.string.hk_fp_max_pinned, ARC_APP_COUNT),
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                pinnedKeys.add(item.key);
            }
            HapticFeedbackUtils.perform(context, view, HapticFeedbackConstants.CONTEXT_CLICK);
            savePinnedKeys();
            updatePinnedStrip();
            refreshHeader();
            gridAdapter.notifyDataSetChanged();
            refreshArcItems();
        }

        private void launchFloating(AppItem item, View target) {
            HapticFeedbackUtils.perform(context, target, HapticFeedbackConstants.CONTEXT_CLICK);
            closeImmediately();
            LAUNCH_WORKER.execute(() -> {
                try {
                    SystemActions.launchFloatingComponent(context, item.component, item.user);
                } catch (Throwable error) {
                    Log.w(TAG, "Cannot launch floating window for " + item.component, error);
                    MAIN.post(() -> Toast.makeText(context,
                            moduleContext.getString(R.string.hk_cannot_open_floating_window),
                            Toast.LENGTH_SHORT).show());
                }
            });
        }

        private void bindIcon(ImageView target, AppItem item, int sizePx) {
            target.setTag(item.key);
            Bitmap cached = iconCache.get(item.key);
            if (cached != null) {
                target.setImageBitmap(cached);
                return;
            }
            target.setImageDrawable(null);
            if (!iconsLoading.add(item.key)) return;
            final long reqGen = iconCacheGeneration;
            ICON_WORKER.execute(() -> {
                Bitmap bitmap = null;
                try {
                    bitmap = item.renderIcon(context, moduleContext, sizePx);
                } catch (Throwable error) {
                    Log.w(TAG, "renderIcon failed for " + item.key, error);
                }
                Bitmap finalBitmap = bitmap;
                MAIN.post(() -> {
                    iconsLoading.remove(item.key);
                    if (finalBitmap == null || reqGen != iconCacheGeneration) return;
                    iconCache.put(item.key, finalBitmap);
                    if (!visible) return;
                    for (int i = 0; i < ARC_APP_COUNT; i++) {
                        if (arcEntries[i] != null && item.key.equals(arcIcons[i].getTag())) {
                            arcIcons[i].setImageBitmap(finalBitmap);
                        }
                    }
                    for (int i = 0; i < ARC_APP_COUNT; i++) {
                        if (item.key.equals(pinnedSlotIcons[i].getTag())) {
                            pinnedSlotIcons[i].setImageBitmap(finalBitmap);
                        }
                    }
                    for (int i = 0, count = appGrid.getChildCount(); i < count; i++) {
                        RecyclerView.ViewHolder vh = appGrid.getChildViewHolder(appGrid.getChildAt(i));
                        if (vh instanceof GridHolder gh && item.key.equals(gh.icon.getTag())) {
                            gh.icon.setImageBitmap(finalBitmap);
                        }
                    }
                });
            });
        }

        private final class GridAdapter extends RecyclerView.Adapter<GridHolder> {
            private final List<AppItem> items = new ArrayList<>();

            @Override public GridHolder onCreateViewHolder(ViewGroup parent, int viewType) {
                LinearLayout cell = new LinearLayout(context);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                cell.setPadding(dp(4), dp(8), dp(4), dp(8));
                cell.setBackground(cellRipple());

                FrameLayout iconWrap = new FrameLayout(context);
                iconWrap.setClipChildren(false);
                int iconSize = dp(48);

                ImageView icon = new ImageView(context);
                icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iconWrap.addView(icon, new FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER));

                TextView badge = new TextView(context);
                badge.setTextSize(10);
                badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                badge.setTextColor(Color.WHITE);
                badge.setGravity(Gravity.CENTER);
                badge.setBackground(badgeDrawable(accentBlue()));
                badge.setVisibility(View.GONE);
                FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(
                        dp(19), dp(19), Gravity.TOP | Gravity.END);
                iconWrap.addView(badge, badgeParams);

                cell.addView(iconWrap, new LinearLayout.LayoutParams(dp(58), dp(54)));

                TextView label = new TextView(context);
                label.setTextSize(11.5f);
                label.setSingleLine(true);
                label.setEllipsize(TextUtils.TruncateAt.END);
                label.setGravity(Gravity.CENTER);
                label.setTextColor(labelTextColor());
                LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                labelParams.topMargin = dp(5);
                cell.addView(label, labelParams);

                cell.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                return new GridHolder(cell, icon, badge, label);
            }

            @Override public void onBindViewHolder(GridHolder holder, int position) {
                AppItem item = items.get(position);
                holder.item = item;
                holder.label.setText(item.label);
                holder.label.setTextColor(labelTextColor());
                holder.itemView.setBackground(cellRipple());
                int pinnedIdx = pinnedKeys.indexOf(item.key);
                if (editMode && pinnedIdx >= 0) {
                    holder.badge.setText(String.valueOf(pinnedIdx + 1));
                    holder.badge.setBackground(badgeDrawable(accentBlue()));
                    holder.badge.setVisibility(View.VISIBLE);
                } else {
                    holder.badge.setVisibility(View.GONE);
                }
                bindIcon(holder.icon, item, dp(48));
                holder.itemView.setOnClickListener(v -> {
                    if (editMode) {
                        togglePinned(item, v);
                    } else {
                        launchFloating(item, v);
                    }
                });
            }

            @Override public void onViewAttachedToWindow(GridHolder holder) {
                super.onViewAttachedToWindow(holder);
                if (holder.item != null && holder.icon.getDrawable() == null) {
                    bindIcon(holder.icon, holder.item, dp(48));
                }
            }

            @Override public void onViewRecycled(GridHolder holder) {
                super.onViewRecycled(holder);
                holder.item = null;
                holder.icon.setTag(null);
                holder.icon.setImageDrawable(null);
            }

            @Override public int getItemCount() {
                return items.size();
            }

            void setItems(List<AppItem> next) {
                items.clear();
                items.addAll(next);
                notifyDataSetChanged();
            }
        }

        private static final class GridHolder extends RecyclerView.ViewHolder {
            final ImageView icon;
            final TextView badge;
            final TextView label;
            AppItem item;

            GridHolder(View itemView, ImageView icon, TextView badge, TextView label) {
                super(itemView);
                this.icon = icon;
                this.badge = badge;
                this.label = label;
            }
        }

        private boolean isCurrent() {
            synchronized (FloatingWindowPicker.class) {
                return active == this && attached && visible && !closing;
            }
        }

        private boolean isNightMode(Configuration config) {
            return (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        }

        private void updateDarkMode(Configuration config) {
            boolean next = isNightMode(config);
            if (darkMode == next) return;
            darkMode = next;
            scrim.setBackgroundColor(scrimColor());
            sheetPanel.setBackground(sheetBackground());
            dragHandle.setBackground(roundedRect(paletteColor(0x26000000, 0x33FFFFFF), dp(2)));
            sheetTitle.setTextColor(textPrimary());
            resetButton.setTextColor(textSecondary());
            resetButton.setBackground(pillRipple(paletteColor(0x0E000000, 0x18FFFFFF)));
            editButton.setTextColor(accentBlue());
            editButton.setBackground(pillRipple(accentTint()));
            pinnedHint.setTextColor(textSecondary());
            pinnedStripContainer.setBackground(roundedRect(paletteColor(0x0A000000, 0x12FFFFFF), dp(18)));
            for (int i = 0; i < ARC_APP_COUNT; i++) {
                if (pinnedSlotIcons[i].getVisibility() != View.VISIBLE) {
                    pinnedSlotHolders[i].setBackground(emptySlotDrawable());
                }
                pinnedSlotNumbers[i].setTextColor(textSecondary());
                pinnedSlotRemove[i].setBackground(badgeDrawable(0xFFE5484D));
            }
            searchIcon.setIconColor(textSecondary());
            searchInput.setTextColor(textPrimary());
            searchInput.setHintTextColor(textSecondary());
            searchInput.setBackground(roundedRect(paletteColor(0x0D000000, 0x16FFFFFF), dp(19)));
            clearSearch.setTextColor(textSecondary());
            for (TextView key : keyboardKeys) {
                key.setTextColor(paletteColor(0xFF1D2229, 0xFFE8ECF2));
                key.setBackground(keycapBackground());
            }
            emptyMessage.setTextColor(textSecondary());
            gridAdapter.notifyDataSetChanged();
        }

        private int scrimColor() {
            return darkMode ? 0x7A000000 : 0x5E000000;
        }

        private int textPrimary() {
            return paletteColor(0xFF1A1D24, 0xFFF2F4F8);
        }

        private int labelTextColor() {
            return paletteColor(0xE61A1D24, 0xE6F2F4F8);
        }

        private int textSecondary() {
            return paletteColor(0xFF7A828E, 0xFF9EA6B2);
        }

        private int accentBlue() {
            return paletteColor(ACCENT_BLUE_LIGHT, ACCENT_BLUE_DARK);
        }

        private int accentTint() {
            return paletteColor(0x162374FF, 0x264C8FFF);
        }

        private int paletteColor(int light, int dark) {
            return darkMode ? dark : light;
        }

        private Drawable sheetBackground() {
            int alpha = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? 0xC2 : 0xF5;
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(paletteColor(0xF7F9FC | (alpha << 24), 0x1E2126 | (alpha << 24)));
            bg.setCornerRadius(dp(SHEET_CORNER_DP));
            bg.setStroke(dp(1), paletteColor(0x18000000, 0x24FFFFFF));
            return bg;
        }

        private Drawable emptySlotDrawable() {
            GradientDrawable d = new GradientDrawable();
            d.setColor(paletteColor(0x12000000, 0x1AFFFFFF));
            d.setCornerRadius(dp(12));
            return d;
        }

        private Drawable badgeDrawable(int fillColor) {
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(fillColor);
            d.setStroke(dp(1.5f), paletteColor(0xFFF7F9FC, 0xFF1E2126));
            return d;
        }

        private Drawable keycapBackground() {
            return roundedRipple(paletteColor(0x0F000000, 0x18FFFFFF), dp(10));
        }

        private Drawable pillRipple(int fillColor) {
            return roundedRipple(fillColor, dp(16));
        }

        private Drawable cellRipple() {
            GradientDrawable mask = new GradientDrawable();
            mask.setColor(Color.WHITE);
            mask.setCornerRadius(dp(16));
            return new RippleDrawable(
                    ColorStateList.valueOf(paletteColor(0x14000000, 0x1FFFFFFF)),
                    null, mask);
        }

        private Drawable roundedRipple(int fillColor, float radius) {
            GradientDrawable content = new GradientDrawable();
            content.setColor(fillColor);
            content.setCornerRadius(radius);
            return new RippleDrawable(
                    ColorStateList.valueOf(paletteColor(0x18000000, 0x24FFFFFF)),
                    content, content);
        }

        private Drawable roundedRect(int color, float radius) {
            GradientDrawable d = new GradientDrawable();
            d.setColor(color);
            d.setCornerRadius(radius);
            return d;
        }

        private int dp(float value) {
            return Math.round(value * context.getResources().getDisplayMetrics().density);
        }
    }

    private static List<AppItem> queryAllLauncherApps(Context context) {
        List<AppItem> result = new ArrayList<>();
        LauncherApps launcherApps = context.getSystemService(LauncherApps.class);
        if (launcherApps == null) return result;
        List<UserHandle> profiles = launcherApps.getProfiles();
        Set<String> seen = new HashSet<>();
        for (UserHandle profile : profiles) {
            int userId = 0;
            try {
                userId = (int) Reflect.call(profile, "getIdentifier");
            } catch (ReflectiveOperationException ignored) { }
            List<LauncherActivityInfo> activities;
            try {
                activities = launcherApps.getActivityList(null, profile);
            } catch (RuntimeException ignored) {
                continue;
            }
            for (LauncherActivityInfo info : activities) {
                ComponentName component = info.getComponentName();
                if (component == null) continue;
                String dedupe = component.flattenToShortString() + "|" + userId;
                if (!seen.add(dedupe)) continue;
                CharSequence rawLabel = info.getLabel();
                String label = rawLabel != null && rawLabel.length() > 0
                        ? rawLabel.toString() : component.getPackageName();
                String latin = PINYIN.transliterate(label).toLowerCase(Locale.ROOT);
                result.add(new AppItem(label, component, info, profile, userId,
                        normalizeAscii(latin), initials(latin)));
            }
        }
        Collator collator = Collator.getInstance(Locale.CHINA);
        Collections.sort(result, (a, b) -> {
            int cmp = collator.compare(a.label, b.label);
            if (cmp != 0) return cmp;
            return Integer.compare(a.userId, b.userId);
        });
        return result;
    }

    private static String normalizeAscii(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) sb.append(c);
        }
        return sb.toString();
    }

    private static String initials(String latin) {
        StringBuilder sb = new StringBuilder();
        boolean wordStart = true;
        for (int i = 0; i < latin.length(); i++) {
            char c = latin.charAt(i);
            if (c >= 'a' && c <= 'z') {
                if (wordStart) sb.append(c);
                wordStart = false;
            } else {
                wordStart = true;
            }
        }
        return sb.toString();
    }
}
