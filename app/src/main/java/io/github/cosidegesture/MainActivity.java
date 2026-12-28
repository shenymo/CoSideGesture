package io.github.cosidegesture;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.function.IntConsumer;

public final class MainActivity extends Activity {
    private static final String[] TIERS = {"近", "中", "远"};
    private static final String[] DIRECTIONS = {"水平", "斜向上", "斜向下"};
    private CoSideApplication app;
    private SharedPreferences prefs;
    private ScrollView scroll;
    private LinearLayout content;
    private TextView status;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        app = (CoSideApplication) getApplication();
        prefs = app.preferences();
        app.setStatusListener(this::showStatus);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(16), dp(20), dp(28));
        scroll.addView(content);
        setContentView(scroll);
        render();
    }

    @Override protected void onDestroy() {
        app.setStatusListener(null);
        super.onDestroy();
    }

    private void render() {
        int position = scroll.getScrollY();
        content.removeAllViews();
        heading("CoSideGesture", 28);
        status = new TextView(this);
        status.setPadding(0, 0, 0, dp(12));
        content.addView(status);
        showStatus();

        toggle("启用侧边手势", Settings.ENABLED, false, false);
        toggle("动作预览", Settings.PREVIEW, true, false);
        toggle("触觉反馈", Settings.HAPTIC, true, false);
        boolean fan = prefs.getBoolean(Settings.FAN, false);
        boolean split = prefs.getBoolean(Settings.SPLIT, false);
        boolean far = split && prefs.getBoolean(Settings.FAR, false);
        boolean corners = prefs.getBoolean(Settings.CORNERS, false);
        button("侧边模式 · " + (fan ? "扇区" : "方向"), () -> new AlertDialog.Builder(this)
                .setTitle("侧边模式")
                .setSingleChoiceItems(new String[]{"方向", "扇区"}, fan ? 1 : 0, (dialog, index) -> {
                    prefs.edit().putBoolean(Settings.FAN, index == 1).apply();
                    dialog.dismiss();
                    render();
                }).show());
        toggle("区分近、中距离", Settings.SPLIT, false, true);
        if (split) toggle("启用远距离", Settings.FAR, false, true);
        if (!fan && !split) toggle("松手触发", Settings.RELEASE, true, false);
        toggle("侧边下端的底角手势", Settings.CORNERS, false, true);

        heading("侧边", 20);
        distances(false, fan || split, !fan && far);
        if (fan) {
            int outer = prefs.getInt(Settings.FAN_OUTER, 80);
            number("外圈相对中圈的距离", outer, 1, 400, " dp", value ->
                    prefs.edit().putInt(Settings.FAN_OUTER, value).apply());
        } else {
            angle("斜向上角度", Settings.UP_ANGLE);
            angle("斜向下角度", Settings.DOWN_ANGLE);
        }
        int sideTiers = fan || far ? 3 : split ? 2 : 1;
        bindingGroup(true, fan, false, sideTiers);
        bindingGroup(false, fan, false, sideTiers);

        if (corners) {
            heading("底角", 20);
            distances(true, split, far);
            int cornerTiers = far ? 3 : split ? 2 : 1;
            bindingGroup(true, false, true, cornerTiers);
            bindingGroup(false, false, true, cornerTiers);
        }
        scroll.post(() -> scroll.scrollTo(0, position));
    }

    private void showStatus() {
        if (status == null) return;
        status.setText(app.connected() ? "LSPosed 已连接"
                : "请在 LSPosed 启用模块，勾选系统界面并重启手机");
    }

    private void toggle(String label, String key, boolean fallback, boolean rebuild) {
        Switch toggle = new Switch(this);
        toggle.setText(label);
        toggle.setMinHeight(dp(48));
        toggle.setChecked(prefs.getBoolean(key, fallback));
        toggle.setOnCheckedChangeListener((view, checked) -> {
            prefs.edit().putBoolean(key, checked).apply();
            if (rebuild) render();
        });
        content.addView(toggle);
    }

    private void heading(String title, int size) {
        TextView heading = new TextView(this);
        heading.setText(title);
        heading.setTextSize(size);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setPadding(0, dp(14), 0, dp(8));
        content.addView(heading);
    }

    private void button(String title, Runnable action) {
        Button button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        button.setAllCaps(false);
        button.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        button.setText(title);
        button.setOnClickListener(view -> action.run());
        content.addView(button);
    }

    private void distances(boolean corner, boolean split, boolean far) {
        int[] values = Settings.distances(prefs, corner);
        String[] keys = corner ? Settings.CORNER_DISTANCE : Settings.SIDE_DISTANCE;
        int count = far ? 3 : split ? 2 : 1;
        for (int tier = 0; tier < count; tier++) {
            int min = tier == 0 ? 10 : values[tier - 1] + 1;
            int max = tier == count - 1 ? 700 : values[tier + 1] - 1;
            String key = keys[tier];
            number(TIERS[tier] + "距离", values[tier], min, max, " dp",
                    value -> prefs.edit().putInt(key, value).apply());
        }
    }

    private void angle(String title, String key) {
        number(title, prefs.getInt(key, 24), 5, 80, "°",
                value -> prefs.edit().putInt(key, value).apply());
    }

    private void number(String title, int value, int min, int max, String unit, IntConsumer save) {
        button(title + " · " + value + unit, () -> {
            EditText input = new EditText(this);
            input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
            input.setText(Integer.toString(value));
            input.selectAll();
            AlertDialog dialog = new AlertDialog.Builder(this)
                    .setTitle(title).setView(input).setNegativeButton("取消", null)
                    .setPositiveButton("保存", null).show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                int number;
                try {
                    number = Integer.parseInt(input.getText().toString());
                } catch (NumberFormatException error) {
                    number = min - 1;
                }
                if (number < min || number > max) {
                    input.setError(min + "–" + max + unit);
                    return;
                }
                save.accept(number);
                dialog.dismiss();
                render();
            });
        });
    }

    private void bindingGroup(boolean left, boolean fan, boolean corner, int count) {
        String side = left ? "左" : "右";
        button(side + (corner ? "底角动作" : "侧动作"), () -> {
            ArrayList<String> titles = new ArrayList<>();
            ArrayList<String> slots = new ArrayList<>();
            for (int tier = 0; tier < count; tier++) {
                if (corner) {
                    titles.add(TIERS[tier]);
                    slots.add(Settings.slot(left, false, true, tier, 0));
                } else if (fan) {
                    int[] boundaries = Settings.fanBoundaries(prefs, left, tier);
                    for (int zone = 0; zone <= boundaries.length; zone++) {
                        int start = zone == 0 ? -90 : boundaries[zone - 1];
                        int end = zone == boundaries.length ? 90 : boundaries[zone];
                        titles.add(TIERS[tier] + " · " + start + "° 至 " + end + "°");
                        slots.add(Settings.slot(left, true, false, tier, zone));
                    }
                } else {
                    for (int direction = 0; direction < DIRECTIONS.length; direction++) {
                        titles.add(TIERS[tier] + " · " + DIRECTIONS[direction]);
                        slots.add(Settings.slot(left, false, false, tier, direction));
                    }
                }
            }
            String[] rows = new String[titles.size()];
            for (int i = 0; i < rows.length; i++) {
                rows[i] = titles.get(i) + " · " + Settings.action(prefs, slots.get(i)).label;
            }
            new AlertDialog.Builder(this).setTitle(side + (corner ? "底角" : "侧"))
                    .setItems(rows, (dialog, index) -> chooseAction(titles.get(index), slots.get(index)))
                    .setNegativeButton("关闭", null).show();
        });
        if (fan) {
            for (int tier = 0; tier < 2; tier++) {
                int[] boundaries = Settings.fanBoundaries(prefs, left, tier);
                for (int index = 0; index < boundaries.length; index++) {
                    int min = index == 0 ? -85 : boundaries[index - 1] + 1;
                    int max = index == boundaries.length - 1 ? 85 : boundaries[index + 1] - 1;
                    String key = Settings.boundaryKey(left, tier, index);
                    number(side + "侧" + TIERS[tier] + "圈分界 " + (index + 1),
                            boundaries[index], min, max, "°", value -> prefs.edit().putInt(key, value).apply());
                }
            }
        }
    }

    private void chooseAction(String title, String slot) {
        Settings.Action[] actions = Settings.Action.values();
        String[] labels = Arrays.stream(actions).map(action -> action.label).toArray(String[]::new);
        new AlertDialog.Builder(this).setTitle(title)
                .setSingleChoiceItems(labels, Settings.action(prefs, slot).ordinal(), (dialog, index) -> {
                    dialog.dismiss();
                    Settings.Action action = actions[index];
                    if (action == Settings.Action.OPEN_APP) chooseApp(slot);
                    else if (action.hasTarget()) editTarget(slot, action);
                    else saveAction(slot, action, "");
                }).setNegativeButton("取消", null).show();
    }

    private void chooseApp(String slot) {
        var pm = getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        var apps = new ArrayList<>(pm.queryIntentActivities(launcher, 0));
        apps.sort(new ResolveInfo.DisplayNameComparator(pm));
        CharSequence[] labels = apps.stream().map(item -> item.loadLabel(pm)).toArray(CharSequence[]::new);
        new AlertDialog.Builder(this).setTitle("打开应用")
                .setItems(labels, (dialog, index) -> saveAction(slot, Settings.Action.OPEN_APP,
                        apps.get(index).activityInfo.packageName))
                .setNegativeButton("取消", null).show();
    }

    private void editTarget(String slot, Settings.Action action) {
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        if (Settings.action(prefs, slot) == action) input.setText(Settings.target(prefs, slot));
        input.setHint(action == Settings.Action.OPEN_ACTIVITY ? "包名/类名" : action.label);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(action.label).setView(input)
                .setPositiveButton("保存", null).setNegativeButton("取消", null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = input.getText().toString().trim();
            boolean valid = !value.isEmpty() && (action != Settings.Action.OPEN_ACTIVITY
                    || android.content.ComponentName.unflattenFromString(value) != null);
            if (!valid) {
                input.setError("请输入有效目标");
                return;
            }
            saveAction(slot, action, value);
            dialog.dismiss();
        });
    }

    private void saveAction(String slot, Settings.Action action, String target) {
        prefs.edit().putString(slot, action.name()).putString(slot + "_target", target).apply();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
