package io.github.cosidegesture;

import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.slider.LabelFormatter;
import com.google.android.material.slider.Slider;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.function.IntConsumer;

public final class MainActivity extends AppCompatActivity {
    private CoSideApplication app;
    private SharedPreferences prefs;
    private TextView status;
    private MaterialButton restartButton;
    private boolean restartingSystemUi;
    private SideGestureZoneOverlay overlay;
    private boolean cornerPage;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        app = (CoSideApplication) getApplication();
        prefs = app.preferences();
        app.setStatusListener(this::updateStatus);
        getOnBackPressedDispatcher().addCallback(this, new androidx.activity.OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (overlay != null) overlay.close(false);
                else if (cornerPage) render(false);
                else finish();
            }
        });
        render(state != null && state.getBoolean("cornerPage"));
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("cornerPage", cornerPage);
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        app.setStatusListener(null);
        super.onDestroy();
    }

    private void render(boolean corner) {
        cornerPage = corner;
        LinearLayout root = column();
        root.setBackgroundColor(backgroundColor());
        LinearLayout toolbar = row();
        toolbar.setPadding(dp(corner ? 8 : 20), 0, dp(16), 0);
        toolbar.setMinimumHeight(dp(56));
        if (corner) {
            ImageButton back = new ImageButton(this);
            back.setImageResource(R.drawable.ic_settings_back);
            back.setBackgroundColor(Color.TRANSPARENT);
            back.setContentDescription(getString(R.string.coside_back));
            back.setOnClickListener(view -> render(false));
            toolbar.addView(back, new LinearLayout.LayoutParams(dp(44), dp(48)));
        }
        TextView title = text(corner ? getString(R.string.card_corner_gesture_section_title)
                : getString(R.string.app_name), 22, textColor());
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        toolbar.addView(title, weighted());
        restartButton = null;
        if (!corner) {
            restartButton = filledButton(getString(R.string.coside_restart),
                    surfaceStrongColor(), textColor());
            restartButton.setEnabled(!restartingSystemUi);
            restartButton.setOnClickListener(view -> {
                performTapHaptic(view);
                confirmRestart();
            });
            toolbar.addView(restartButton, new LinearLayout.LayoutParams(-2, -2));
        }
        root.addView(toolbar, matchWrap());

        View scroll = getLayoutInflater().inflate(R.layout.page_side_gesture, root, false);
        LinearLayout content = scroll.findViewById(R.id.page_content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        if (corner) bindCornerPage(content);
        else bindSidePage(content);
        setContentView(root);
    }

    private void bindSidePage(LinearLayout page) {
        status = text("", 13, subtextColor());
        status.setPadding(dp(4), dp(4), dp(4), dp(12));
        page.addView(status, matchWrap());
        updateStatus();

        LinearLayout gestures = column();
        addSwitch(gestures, R.string.coside_enable, Settings.ENABLED, false, null);
        addSwitch(gestures, R.string.coside_home_gestures, Settings.HOME_GESTURES, false, null);
        boolean fan = prefs.getBoolean(Settings.FAN, false);
        addChoice(gestures, R.string.card_side_gesture_mode_title,
                fan ? R.string.card_side_gesture_mode_fan : R.string.card_side_gesture_mode_direction,
                new int[]{R.string.card_side_gesture_mode_direction, R.string.card_side_gesture_mode_fan},
                fan ? 1 : 0, index -> {
                    prefs.edit().putBoolean(Settings.FAN, index == 1).apply();
                    render(false);
                });
        addAction(gestures, R.string.card_common_trigger_zone_and_actions, R.string.core_action_edit,
                () -> openEditor(false));
        if (!fan) {
            boolean split = prefs.getBoolean(Settings.SPLIT, false);
            addSwitch(gestures, R.string.card_side_gesture_split_title, Settings.SPLIT, false,
                    () -> render(false));
            if (split) {
                addSwitch(gestures, R.string.card_side_gesture_far_title, Settings.FAR, false, null);
            } else {
                boolean release = prefs.getBoolean(Settings.RELEASE, true);
                addChoice(gestures, R.string.card_side_gesture_trigger_mode_title,
                        release ? R.string.card_side_gesture_trigger_on_release
                                : R.string.card_side_gesture_trigger_at_dist,
                        new int[]{R.string.card_side_gesture_trigger_at_dist,
                                R.string.card_side_gesture_trigger_on_release}, release ? 1 : 0,
                        index -> {
                            prefs.edit().putBoolean(Settings.RELEASE, index == 1).apply();
                            render(false);
                        });
            }
        }
        addSection(page, R.string.card_side_gesture_section_title, gestures);

        LinearLayout corners = column();
        addSwitch(corners, R.string.card_corner_gesture_custom_title, Settings.CORNERS, false,
                () -> render(false));
        View entry = addAction(corners, R.string.card_corner_gesture_entry_title,
                R.string.card_action_settings, () -> render(true));
        boolean cornersEnabled = prefs.getBoolean(Settings.CORNERS, false);
        entry.setEnabled(cornersEnabled);
        entry.setAlpha(cornersEnabled ? 1f : .45f);
        addSection(page, R.string.card_corner_gesture_section_title, corners);

        LinearLayout preview = column();
        int animation = prefs.getInt(Settings.ANIMATION, Settings.FLOATING_ARROW);
        int[] animations = {
                R.string.card_back_anim_ribbon,
                R.string.card_back_anim_floating_arrow,
                R.string.card_back_anim_native_slant
        };
        int selectedAnimation = (animation == Settings.RIBBON || animation == Settings.NATIVE_SLANT)
                ? animation : Settings.FLOATING_ARROW;
        addChoice(preview, R.string.card_back_anim_style_title, animations[selectedAnimation],
                animations, selectedAnimation, index -> {
                    prefs.edit().putInt(Settings.ANIMATION, index).apply();
                    render(false);
                });
        addSwitch(preview, R.string.card_swipe_preview_label_title, Settings.PREVIEW, true, null);
        addSwitch(preview, R.string.coside_haptics, Settings.HAPTIC, true, null);
        addSection(page, R.string.card_swipe_preview_section_title, preview);
    }

    private void bindCornerPage(LinearLayout page) {
        status = null;
        LinearLayout actions = column();
        addAction(actions, R.string.core_corner_actions_zones_title, R.string.core_action_edit,
                () -> openEditor(true));
        int width = CornerRegion.clampWidthDp(
                prefs.getInt(Settings.CORNER_WIDTH, Settings.DEFAULT_CORNER_WIDTH));
        int length = CornerRegion.clampLengthDp(
                prefs.getInt(Settings.CORNER_HEIGHT, Settings.DEFAULT_CORNER_HEIGHT));
        addAction(actions, R.string.coside_corner_region,
                getString(R.string.coside_corner_dimensions, width, length), this::editCornerRegion);
        addSection(page, R.string.core_corner_gesture_section, actions);
        LinearLayout distances = column();
        addSwitch(distances, R.string.core_corner_split_distance_title, Settings.CORNER_SPLIT, false,
                () -> render(true));
        if (prefs.getBoolean(Settings.CORNER_SPLIT, false)) {
            addSwitch(distances, R.string.core_corner_far_action_title, Settings.CORNER_FAR, false, null);
        }
        addSection(page, R.string.core_corner_distance_section, distances);
    }

    private void editCornerRegion() {
        LinearLayout editor = column();
        editor.setPadding(dp(24), dp(8), dp(24), dp(8));
        CornerRegionPreview preview = new CornerRegionPreview(this);
        preview.setBackground(roundRect(surfaceStrongColor(), 18));
        editor.addView(preview, new LinearLayout.LayoutParams(-1, dp(268)));

        Slider width = addCornerSlider(editor, R.string.coside_corner_width,
                CornerRegion.clampWidthDp(
                        prefs.getInt(Settings.CORNER_WIDTH, Settings.DEFAULT_CORNER_WIDTH)),
                Settings.MIN_CORNER_WIDTH, Settings.MAX_CORNER_WIDTH);
        Slider length = addCornerSlider(editor, R.string.coside_corner_height,
                CornerRegion.clampLengthDp(
                        prefs.getInt(Settings.CORNER_HEIGHT, Settings.DEFAULT_CORNER_HEIGHT)),
                Settings.MIN_CORNER_LENGTH, Settings.MAX_CORNER_LENGTH);
        Runnable updatePreview = () -> preview.setRegion((int) width.getValue(), (int) length.getValue());
        width.addOnChangeListener((slider, value, fromUser) -> updatePreview.run());
        length.addOnChangeListener((slider, value, fromUser) -> updatePreview.run());
        updatePreview.run();

        ScrollView scroll = new ScrollView(this);
        scroll.addView(editor);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.coside_corner_region)
                .setView(scroll).setNegativeButton(R.string.core_action_cancel, null)
                .setPositiveButton(R.string.core_action_save, (window, which) -> {
                    int widthDp = (int) width.getValue();
                    int lengthDp = (int) length.getValue();
                    prefs.edit().putInt(Settings.CORNER_WIDTH, widthDp)
                            .putInt(Settings.CORNER_HEIGHT, lengthDp).apply();
                    render(true);
                }).show();
        styleDialog(dialog);
        attachDialogButtonHaptics(dialog);
    }

    private Slider addCornerSlider(LinearLayout editor, int title, int value, int min, int max) {
        Slider slider = new Slider(this);
        slider.setId(View.generateViewId());
        slider.setValueFrom(min);
        slider.setValueTo(max);
        slider.setStepSize(1);
        slider.setValue(value);
        slider.setLabelBehavior(LabelFormatter.LABEL_GONE);

        LinearLayout header = row();
        header.setPadding(0, dp(12), 0, 0);
        TextView label = text(getString(title), 15, textColor());
        label.setLabelFor(slider.getId());
        header.addView(label, weighted());
        TextView reading = text(getString(R.string.coside_corner_value, value), 14, subtextColor());
        header.addView(reading);
        slider.addOnChangeListener((view, next, fromUser) ->
                reading.setText(getString(R.string.coside_corner_value, (int) next)));
        editor.addView(header, matchWrap());
        editor.addView(slider, matchWrap());
        return slider;
    }

    private void openEditor(boolean corner) {
        if (overlay != null) return;
        overlay = new SideGestureZoneOverlay(this, prefs, primaryColor(), corner,
                !corner && prefs.getBoolean(Settings.FAN, false), () -> overlay = null);
        if (!overlay.show()) overlay = null;
    }

    private void updateStatus() {
        if (status != null) status.setText(app.connected()
                ? R.string.coside_connected : R.string.coside_connect);
    }

    private void confirmRestart() {
        CharSequence[] items = {
                getString(R.string.coside_restart_system_ui),
                getString(R.string.coside_restart_launcher),
                getString(R.string.coside_restart_both)
        };
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.coside_restart)
                .setItems(items, (window, which) -> {
                    if (which == 0) {
                        restartProcesses("/system/bin/pkill -KILL -f -x 'com[.]android[.]systemui'",
                                R.string.coside_restart_requested);
                    } else if (which == 1) {
                        restartProcesses("/system/bin/pkill -KILL -f -x 'com[.]android[.]launcher'",
                                R.string.coside_restart_launcher_requested);
                    } else if (which == 2) {
                        restartProcesses(
                                "/system/bin/pkill -KILL -f -x 'com[.]android[.]launcher' ; "
                                        + "/system/bin/pkill -KILL -f -x 'com[.]android[.]systemui'",
                                R.string.coside_restart_both_requested);
                    }
                })
                .setNegativeButton(R.string.core_action_cancel, null)
                .show();
        styleDialog(dialog);
        attachDialogButtonHaptics(dialog);
    }

    private void restartProcesses(String command, int successMessage) {
        restartingSystemUi = true;
        if (restartButton != null) restartButton.setEnabled(false);
        new Thread(() -> {
            boolean success = false;
            try {
                Process process = new ProcessBuilder("su", "-c", command).start();
                success = process.waitFor() == 0;
            } catch (IOException error) {
                Log.w("CoSideGesture", "Could not run su to restart target process", error);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
            boolean signalSent = success;
            runOnUiThread(() -> {
                restartingSystemUi = false;
                if (restartButton != null) restartButton.setEnabled(true);
                Toast.makeText(this, signalSent ? successMessage : R.string.coside_restart_failed,
                        signalSent ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
            });
        }, "process-restart").start();
    }

    private void addSection(LinearLayout page, int titleId, LinearLayout options) {
        MaterialCardView card = new MaterialCardView(this);
        card.setCardElevation(0f);
        card.setStrokeWidth(0);
        card.setRadius(dp(20));
        card.setCardBackgroundColor(surfaceSoftColor());
        LinearLayout container = column();
        card.addView(container, matchWrap());

        LinearLayout header = row();
        header.setPadding(dp(16), dp(12), dp(16), dp(4));
        TextView title = text(getString(titleId), 16, textColor());
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        header.addView(title, weighted());
        ImageView arrow = new ImageView(this);
        arrow.setImageResource(R.drawable.ic_section_expand);
        arrow.setColorFilter(subtextColor());
        header.addView(arrow, new LinearLayout.LayoutParams(dp(20), dp(20)));
        container.addView(header, matchWrap());
        LinearLayout.LayoutParams body = matchWrap();
        body.setMargins(dp(16), 0, dp(16), dp(14));
        container.addView(options, body);
        header.setOnClickListener(view -> {
            performTapHaptic(view);
            boolean expand = options.getVisibility() == View.GONE;
            options.setVisibility(expand ? View.VISIBLE : View.GONE);
            arrow.setRotation(expand ? 0 : -90);
            header.setPadding(dp(16), dp(12), dp(16), dp(expand ? 4 : 12));
        });
        LinearLayout.LayoutParams margin = matchWrap();
        if (page.getChildCount() > 0) margin.topMargin = dp(8);
        page.addView(card, margin);
    }

    private MaterialButton addAction(LinearLayout group, int title, int label, Runnable action) {
        return addAction(group, title, getString(label), action);
    }

    private MaterialButton addAction(LinearLayout group, int title, String label, Runnable action) {
        LinearLayout row = settingRow(group, title);
        MaterialButton button = filledButton(label, primaryColor(), getColor(R.color.flyme_on_primary));
        button.setOnClickListener(view -> {
            performTapHaptic(view);
            action.run();
        });
        row.addView(button, new LinearLayout.LayoutParams(-2, -2));
        return button;
    }

    private void addChoice(LinearLayout group, int title, int label, int[] choices, int selected,
            IntConsumer onChoice) {
        addAction(group, title, label, () -> {
            var labels = Arrays.stream(choices).mapToObj(this::getString).toArray(String[]::new);
            AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title)
                    .setSingleChoiceItems(labels, selected, (which, index) -> {
                        which.dismiss();
                        onChoice.accept(index);
                    }).setNegativeButton(R.string.core_action_cancel, null).show();
            styleDialog(dialog);
        });
    }

    private void addSwitch(LinearLayout group, int title, String key, boolean fallback, Runnable changed) {
        LinearLayout row = settingRow(group, title);
        MaterialSwitch toggle = new MaterialSwitch(this);
        toggle.setContentDescription(getString(title));
        toggle.setChecked(prefs.getBoolean(key, fallback));
        toggle.setOnCheckedChangeListener((button, checked) -> {
            performTapHaptic(button);
            prefs.edit().putBoolean(key, checked).apply();
            if (changed != null) changed.run();
        });
        row.addView(toggle, new LinearLayout.LayoutParams(-2, -2));
        row.setOnClickListener(view -> toggle.toggle());
    }

    private LinearLayout settingRow(LinearLayout group, int title) {
        LinearLayout row = row();
        row.setMinimumHeight(dp(56));
        row.setPadding(0, dp(4), 0, dp(4));
        row.addView(text(getString(title), 15, textColor()), weighted());
        group.addView(row, matchWrap());
        return row;
    }

    void configureSideGestureTarget(int type, IntConsumer onSelected) {
        if (type == SettingsStore.SIDE_GESTURE_ACTION_OPEN_APP
                || type == SettingsStore.SIDE_GESTURE_ACTION_OPEN_ACTIVITY) {
            pickApp(type, onSelected);
        } else {
            targetForm(type, "", "", onSelected);
        }
    }

    private void pickApp(int type, IntConsumer onSelected) {
        var pm = getPackageManager();
        var launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        ArrayList<ResolveInfo> apps = new ArrayList<>(pm.queryIntentActivities(launcher, 0));
        apps.sort(new ResolveInfo.DisplayNameComparator(pm));
        String[] names = apps.stream().map(app -> app.loadLabel(pm).toString()).toArray(String[]::new);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.coside_choose_app)
                .setItems(names, (which, index) -> {
                    String pkg = apps.get(index).activityInfo.packageName;
                    if (type == SettingsStore.SIDE_GESTURE_ACTION_OPEN_APP) {
                        targetForm(type, names[index], pkg, onSelected);
                    } else {
                        pickActivity(type, names[index], pkg, onSelected);
                    }
                }).setNegativeButton(R.string.core_action_cancel, null).show();
        styleDialog(dialog);
    }

    private void pickActivity(int type, String appName, String pkg, IntConsumer onSelected) {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(pkg, PackageManager.GET_ACTIVITIES);
            String[] names = info.activities == null ? new String[0] : Arrays.stream(info.activities)
                    .filter(item -> item.enabled && item.exported)
                    .map(item -> item.name).sorted().toArray(String[]::new);
            if (names.length == 0) {
                Toast.makeText(this, R.string.coside_no_activity, Toast.LENGTH_SHORT).show();
                return;
            }
            AlertDialog dialog = new AlertDialog.Builder(this).setTitle(appName)
                    .setItems(names, (which, index) -> targetForm(type, appName + " / " + names[index],
                            new ComponentName(pkg, names[index]).flattenToShortString(), onSelected))
                    .setNegativeButton(R.string.core_action_cancel, null).show();
            styleDialog(dialog);
        } catch (PackageManager.NameNotFoundException error) {
            Toast.makeText(this, R.string.coside_no_activity, Toast.LENGTH_SHORT).show();
        }
    }

    private void targetForm(int type, String label, String value, IntConsumer onSelected) {
        LinearLayout form = column();
        form.setPadding(dp(20), dp(6), dp(20), 0);
        EditText target = new EditText(this);
        target.setSingleLine();
        target.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        target.setHint(type == SettingsStore.SIDE_GESTURE_ACTION_OPEN_INTENT_URI ? "Intent URI" : "Scheme URL");
        if (value.isEmpty()) form.addView(target, matchWrap());
        EditText name = new EditText(this);
        name.setSingleLine();
        name.setHint(R.string.ed_sg_action_name);
        name.setText(label);
        form.addView(name, matchWrap());
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.ed_sg_new_custom_action)
                .setView(form).setNegativeButton(R.string.core_action_cancel, null)
                .setPositiveButton(R.string.core_action_save, null).show();
        styleDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String targetValue = value.isEmpty() ? target.getText().toString().trim() : value;
            String customName = name.getText().toString().trim();
            if (targetValue.isEmpty()) {
                target.setError(getString(R.string.ed_sg_enter_target_content));
                return;
            }
            if (customName.isEmpty()) {
                name.setError(getString(R.string.ed_sg_enter_action_name));
                return;
            }
            var targets = SideGestureTargetStore.parse(SideGestureTargetStore.readRaw(prefs));
            int id = SideGestureTargetStore.nextId(targets);
            targets.add(new SideGestureTargetStore.Target(id, type,
                    label.isEmpty() ? targetValue : label, targetValue, customName));
            prefs.edit().putString(SettingsStore.KEY_SIDE_GESTURE_TARGETS_JSON,
                    SideGestureTargetStore.encode(targets)).apply();
            dialog.dismiss();
            onSelected.accept(id);
        });
    }

    void commitSideGestureAction(boolean corner, int tier, int slot, int action) {
        String key = corner ? SettingsStore.cornerGestureActionKey(tier, slot)
                : SettingsStore.sideGestureActionKey(tier, slot);
        prefs.edit().putInt(key, action).apply();
    }

    void showIntInputDialog(String title, int value, int min, int max, String suffix, IntConsumer save) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        input.setText(Integer.toString(value));
        input.selectAll();
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(input)
                .setNegativeButton(R.string.core_action_cancel, null)
                .setPositiveButton(R.string.core_action_save, null).show();
        styleDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                int entered = Integer.parseInt(input.getText().toString().trim());
                if (entered >= min && entered <= max) {
                    save.accept(entered);
                    dialog.dismiss();
                    return;
                }
            } catch (NumberFormatException ignored) { }
            input.setError(min + "–" + max + " " + suffix);
        });
    }

    void styleDialog(AlertDialog dialog) {
        dialog.getWindow().setBackgroundDrawable(roundRect(surfaceSoftColor(), 28));
        for (int button : new int[]{AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE,
                AlertDialog.BUTTON_NEUTRAL}) {
            TextView view = dialog.getButton(button);
            if (view != null) view.setTextColor(primaryColor());
        }
    }

    void attachDialogButtonHaptics(AlertDialog dialog) {
        for (int button : new int[]{AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE,
                AlertDialog.BUTTON_NEUTRAL}) {
            View view = dialog.getButton(button);
            if (view != null) view.setOnTouchListener((target, event) -> {
                if (event.getActionMasked() == android.view.MotionEvent.ACTION_UP) performTapHaptic(target);
                return false;
            });
        }
    }

    void performTapHaptic(View view) {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    }

    MaterialButton filledButton(String label, int background, int foreground) {
        MaterialButton button = new MaterialButton(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(foreground);
        button.setBackgroundTintList(ColorStateList.valueOf(background));
        button.setCornerRadius(dp(20));
        button.setInsetTop(0);
        button.setInsetBottom(0);
        button.setMinHeight(dp(40));
        button.setPadding(dp(16), dp(6), dp(16), dp(6));
        return button;
    }

    GradientDrawable roundRect(int color, int radius) {
        var background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        return background;
    }

    GradientDrawable outlinedRect(int color, int strokeColor, int strokeWidth, int radius) {
        var background = roundRect(color, radius);
        background.setStroke(dp(strokeWidth), strokeColor);
        return background;
    }

    int backgroundColor() { return getColor(R.color.flyme_background); }
    int surfaceColor() { return getColor(R.color.flyme_surface); }
    int surfaceSoftColor() { return getColor(R.color.flyme_surface_container); }
    int surfaceStrongColor() { return getColor(R.color.flyme_surface_container_high); }
    int primaryColor() { return getColor(R.color.flyme_primary); }
    int strokeColor() { return getColor(R.color.flyme_outline_variant); }
    int textColor() { return getColor(R.color.flyme_text); }
    int subtextColor() { return getColor(R.color.flyme_subtext); }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        LinearLayout view = new LinearLayout(this);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private LinearLayout.LayoutParams weighted() { return new LinearLayout.LayoutParams(0, -2, 1); }
    private LinearLayout.LayoutParams matchWrap() { return new LinearLayout.LayoutParams(-1, -2); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
