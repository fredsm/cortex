package app.cortex.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.net.Uri;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.FileProvider;
import app.cortex.android.maps.GpsTool;

import java.io.File;
import java.net.URI;
import android.view.DragEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

public final class MainActivity extends Activity {
    private static final int BACKGROUND = 0xFF0F1514;
    private static final int SURFACE = 0xFF19221F;
    private static final int BORDER = 0xFF34423C;
    private static final int TEXT = 0xFFF2F6EF;
    private static final int MUTED = 0xFFB4C1B9;
    private static final int ACCENT = 0xFFCEF57A;
    private static final int ACCENT_SURFACE = 0xFF202C21;
    private static final int MATCH = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;

    private static final String HOME = "home";
    private static final String SETTINGS = "settings";
    private static final String POWER = "power";
    private static final String ADD_ONS = "add-ons";
    private static final String UPDATES = "updates";
    private static final String ACTIONS = "actions";
    private static final int INSTALL_REQUEST = 1;

    private final FeatureCatalog catalog = new FeatureCatalog();
    private final ActionRegistry actions = new ActionRegistry();
    private final Runnable updateObserver = this::onUpdateChanged;
    private ScrollView scroll;
    private LinearLayout content;
    private String screen;
    private String powerParent;
    private PowerProfile powerProfile;
    private UpdateState updates;
    private boolean installerOpen;
    private boolean resumed;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        updates = UpdateState.get(this);
        updates.attach(updateObserver);
        installerOpen = state != null && state.getBoolean("installer_open");
        powerProfile = PowerProfile.load(this);
        screen = state == null ? HOME : state.getString("screen", HOME);
        powerParent = state == null ? SETTINGS : state.getString("power_parent", SETTINGS);
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0, this::navigateBack);
        }
        render();
        if (state != null) {
            scroll.post(() -> scroll.scrollTo(0, state.getInt("scroll")));
        } else if (shouldCheckOnLaunch()) {
            updates.check(false);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        onUpdateChanged();
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        updates.detach(updateObserver);
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("screen", screen);
        state.putString("power_parent", powerParent);
        state.putBoolean("installer_open", installerOpen);
        state.putInt("scroll", scroll.getScrollY());
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        navigateBack();
    }

    private void navigateBack() {
        switch (screen) {
            case HOME -> finish();
            case POWER -> open(powerParent);
            case ADD_ONS, UPDATES -> open(SETTINGS);
            default -> open(HOME);
        }
    }

    private void open(String destination) {
        if (POWER.equals(destination)) {
            powerParent = screen;
        }
        screen = destination;
        render();
    }

    private void render() {
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BACKGROUND);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOnApplyWindowInsetsListener(this::applyInsets);

        content = column();
        int screenWidth = getResources().getConfiguration().screenWidthDp;
        int side = dp(Math.max(20, (screenWidth - 600) / 2));
        content.setPadding(side, dp(18), side, dp(24));
        scroll.addView(content, new ScrollView.LayoutParams(MATCH, WRAP));
        setContentView(scroll);

        switch (screen) {
            case HOME -> showHome();
            case SETTINGS -> showSettings();
            case POWER -> showPowerProfiles();
            case ADD_ONS -> showAddOns();
            case UPDATES -> showUpdates();
            case "maps" -> showGpsTools();
            case ACTIONS -> showActions();
            default -> {
                FeatureCatalog.Feature feature = catalog.find(screen).orElse(null);
                if (feature == null) {
                    showHome();
                } else {
                    showFeature(feature);
                }
            }
        }
    }

    @SuppressWarnings("deprecation")
    private WindowInsets applyInsets(View view, WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= 30) {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
        } else {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
        }
        return insets;
    }

    private void showHome() {
        LinearLayout header = row();
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(logo, new LinearLayout.LayoutParams(dp(42), dp(42)));
        TextView name = label("CORTEX", 17, TEXT, "sans-serif-medium");
        name.setLetterSpacing(0.16f);
        LinearLayout.LayoutParams nameSize = new LinearLayout.LayoutParams(0, WRAP, 1);
        nameSize.setMarginStart(dp(12));
        header.addView(name, nameSize);
        header.addView(iconButton(GlyphView.Glyph.SETTINGS, "Settings", () -> open(SETTINGS)));
        add(header, 0);

        UpdateClient.Release availableRelease = updates.release();
        if (availableRelease != null) {
            add(actionRow(GlyphView.Glyph.UPDATE, 0xFFB7D6FF, "Cortex update available",
                availableRelease.versionName(), SURFACE, () -> open(UPDATES)), 10);
        }

        List<View> tiles = new ArrayList<>();
        for (FeatureCatalog.Feature feature : catalog.all()) {
            tiles.add(featureCard(feature));
        }
        addTileGrid(tiles, 2, 5, dp(80), 10);
    }

    private View featureCard(FeatureCatalog.Feature feature) {
        LinearLayout card = column();
        card.setGravity(Gravity.CENTER);
        card.setPadding(dp(8), dp(6), dp(8), dp(6));
        card.addView(iconTile(feature.glyph(), feature.accent(), 38));
        TextView title = label(feature.title(), 16, TEXT, "sans-serif-medium");
        title.setGravity(Gravity.CENTER);
        append(card, title, 6);
        makeButton(card, feature.title(), SURFACE, BORDER, 17, () -> open(feature.id()));
        return card;
    }

    private void addTileGrid(List<View> tiles, int columns, int rows, int minimumHeight, int gapDp) {
        LinearLayout grid = column();
        int gap = dp(gapDp);
        for (int start = 0; start < tiles.size(); start += columns) {
            LinearLayout tileRow = row();
            for (int col = 0; col < columns; col++) {
                int index = start + col;
                var size = new LinearLayout.LayoutParams(0, MATCH, 1);
                if (col != 0) size.setMarginStart(gap);
                tileRow.addView(index < tiles.size() ? tiles.get(index) : new View(this), size);
            }
            append(grid, tileRow, start == 0 ? 0 : gapDp);
            tileRow.getLayoutParams().height = minimumHeight;
        }
        add(grid, gapDp);
        ScrollView viewport = scroll;
        viewport.getViewTreeObserver().addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() {
                viewport.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                int bottom = viewport.getHeight() - viewport.getPaddingTop() - viewport.getPaddingBottom();
                int height = Math.max(minimumHeight, (bottom - grid.getTop()
                    - dp(12) - gap * (rows - 1)) / rows);
                for (int i = 0; i < grid.getChildCount(); i++) {
                    View child = grid.getChildAt(i);
                    child.getLayoutParams().height = height;
                    child.requestLayout();
                }
            }
        });
    }

    private void showActions() {
        LinearLayout header = row();
        header.addView(iconButton(GlyphView.Glyph.BACK, "Back", this::navigateBack));
        TextView title = label("Actions", 23, TEXT, "sans-serif-medium");
        var titleSize = new LinearLayout.LayoutParams(0, WRAP, 1);
        titleSize.setMarginStart(dp(12));
        header.addView(title, titleSize);
        header.addView(iconButton(GlyphView.Glyph.ADD, "Add or remove actions", this::chooseActions));
        add(header, 0);

        List<View> tiles = new ArrayList<>();
        for (ActionRegistry.Action action : actions.visible(actions.selected(this))) {
            LinearLayout tile = column();
            tile.setGravity(Gravity.CENTER);
            tile.setPadding(dp(5), 0, dp(5), 0);
            TextView text = label(action.title(), 12, TEXT, "sans-serif-medium");
            text.setGravity(Gravity.CENTER);
            text.setMaxLines(2);
            text.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tile.addView(text, new LinearLayout.LayoutParams(MATCH, WRAP));
            makeButton(tile, action.title(), SURFACE, BORDER, 9, () -> action.run().accept(this));
            tile.setOnLongClickListener(view ->
                view.startDragAndDrop(null, new View.DragShadowBuilder(view), action, 0));
            tile.setOnDragListener((view, event) -> {
                if (!(event.getLocalState() instanceof ActionRegistry.Action moving)) return false;
                switch (event.getAction()) {
                    case DragEvent.ACTION_DRAG_ENTERED -> view.setAlpha(0.56f);
                    case DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> view.setAlpha(1f);
                    case DragEvent.ACTION_DROP -> moveAction(moving.id(), action.id());
                    default -> { }
                }
                return true;
            });
            tiles.add(tile);
        }
        if (tiles.isEmpty()) {
            add(label("Use + to add shortcuts.", 15, MUTED, "sans-serif"), 16);
        } else {
            addTileGrid(tiles, 3, 15, dp(34), 3);
        }
    }

    private void moveAction(String from, String to) {
        if (from.equals(to)) return;
        List<String> order = actions.selected(this);
        int oldIndex = order.indexOf(from);
        int newIndex = order.indexOf(to);
        if (oldIndex < 0 || newIndex < 0) return;
        order.remove(oldIndex);
        order.add(newIndex, from);
        actions.save(this, order);
        int position = scroll.getScrollY();
        scroll.post(() -> {
            render();
            scroll.post(() -> scroll.scrollTo(0, position));
        });
    }

    private void showGpsTools() {
        pageHeader("Maps & GPS");
        for (GpsTool tool : GpsTool.values()) {
            add(actionRow(GlyphView.Glyph.MAP, 0xFFB7D6FF, tool.title, tool.description,
                SURFACE, () -> tool.open(this)), 10);
        }
    }

    private void chooseActions() {
        List<ActionRegistry.Action> choices = actions.all();
        List<String> order = actions.selected(this);
        var selected = new HashSet<>(order);
        String[] names = new String[choices.size()];
        boolean[] checked = new boolean[choices.size()];
        for (int index = 0; index < choices.size(); index++) {
            ActionRegistry.Action action = choices.get(index);
            FeatureCatalog.Feature feature = catalog.find(action.feature()).orElse(null);
            names[index] = feature == null ? action.title() : action.title() + " · " + feature.title();
            checked[index] = selected.contains(action.id());
        }
        new AlertDialog.Builder(this).setTitle("Choose actions")
            .setMultiChoiceItems(names, checked, (dialog, index, enabled) -> {
                String id = choices.get(index).id();
                if (enabled) {
                    selected.add(id);
                } else {
                    selected.remove(id);
                }
            }).setNegativeButton("Cancel", null)
            .setPositiveButton("Apply", (dialog, button) -> {
                order.removeIf(id -> !selected.contains(id));
                for (ActionRegistry.Action choice : choices) {
                    if (selected.contains(choice.id()) && !order.contains(choice.id())) {
                        order.add(choice.id());
                    }
                }
                actions.save(this, order);
                render();
            }).show();
    }

    private void showFeature(FeatureCatalog.Feature feature) {
        pageHeader("Workspace");
        add(iconTile(feature.glyph(), feature.accent(), 52), 22);
        heading(feature.title(), 34, 12);
        add(label(feature.description(), 16, MUTED, "sans-serif"), 6);
        heading("Planned tools", 20, 26);
        for (FeatureCatalog.Tool tool : feature.tools()) {
            add(infoCard(tool.title(), tool.description()), 9);
        }
    }

    private void showSettings() {
        pageHeader("Workspace");
        heading("Settings", 34, 21);
        add(actionRow(GlyphView.Glyph.BOLT, ACCENT, "Power Profile", powerProfile.label,
            SURFACE, () -> open(POWER)), 20);
        add(actionRow(GlyphView.Glyph.ADD_ONS, 0xFFE1CFFF, "Add-ons", null,
            SURFACE, () -> open(ADD_ONS)), 10);
        add(actionRow(GlyphView.Glyph.UPDATE, 0xFFB7D6FF, "App Updates", installedVersion(),
            SURFACE, () -> open(UPDATES)), 10);
    }

    private void showPowerProfiles() {
        pageHeader(HOME.equals(powerParent) ? "Workspace" : "Settings");
        heading("Power Profile", 34, 21);
        add(label("Choose how Cortex should run as tools become available.", 16, MUTED, "sans-serif"), 8);
        LinearLayout options = column();
        for (PowerProfile profile : PowerProfile.values()) {
            LinearLayout option = row();
            option.setPadding(dp(16), dp(12), dp(16), dp(12));
            option.addView(textBlock(profile.label, profile.description), new LinearLayout.LayoutParams(0, WRAP, 1));
            option.addView(glyph(GlyphView.Glyph.CHECK, ACCENT, 22));
            option.setTag(profile);
            option.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override
                public void onInitializeAccessibilityNodeInfo(View view, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(view, info);
                    info.setClassName("android.widget.RadioButton");
                    info.setCheckable(true);
                    info.setChecked(powerProfile == profile);
                }
            });
            option.setContentDescription(profile.label + ". " + profile.description);
            option.setFocusable(true);
            option.setOnClickListener(view -> {
                profile.save(this);
                powerProfile = profile;
                refreshPowerOptions(options);
            });
            stripChildAccessibility(option);
            append(options, option, 10);
        }
        refreshPowerOptions(options);
        add(options, 12);
    }

    private void refreshPowerOptions(LinearLayout options) {
        for (int index = 0; index < options.getChildCount(); index++) {
            LinearLayout option = (LinearLayout) options.getChildAt(index);
            boolean selected = option.getTag() == powerProfile;
            option.setSelected(selected);
            option.setBackground(ripple(selected ? ACCENT_SURFACE : SURFACE, selected ? ACCENT : BORDER, 16));
            option.getChildAt(1).setVisibility(selected ? View.VISIBLE : View.INVISIBLE);
        }
    }

    private void showAddOns() {
        pageHeader("Settings");
        heading("Add-ons", 34, 21);
        add(infoCard("Add-on catalog pending", "Feature and data packages will appear here when a catalog is available."), 20);
    }

    private void showUpdates() {
        pageHeader("Settings");
        heading("App Updates", 34, 21);
        add(infoCard("Installed version", installedVersion()), 20);
        String source = updates.source();
        String host = source.isEmpty() ? "Set an HTTPS release manifest URL" : URI.create(source).getHost();
        boolean unavailable = updates.busy() || installerOpen;
        View sourceItem = unavailable
            ? infoCard("Update source", host)
            : actionRow(GlyphView.Glyph.SETTINGS, MUTED, "Update source",
                host, SURFACE, this::editUpdateSource);
        add(sourceItem, 10);
        if (!source.isEmpty() && !unavailable) {
            add(actionRow(GlyphView.Glyph.UPDATE, 0xFFB7D6FF, "Check for updates", null,
                SURFACE, () -> updates.check(true)), 10);
        }
        UpdateClient.Release availableRelease = updates.release();
        if (availableRelease != null) {
            add(infoCard("Cortex " + availableRelease.versionName(),
                availableRelease.notes().trim().isEmpty() ? "An update is available." : availableRelease.notes()), 10);
            if (!unavailable) {
                add(actionRow(GlyphView.Glyph.UPDATE, ACCENT,
                    updates.hasDownload() ? "Install downloaded update" : "Download update", null,
                    ACCENT_SURFACE, updates.hasDownload() ? this::prepareUpdateInstall : updates::download), 10);
            }
        }
        if (updates.status() != null) {
            TextView status = label(updates.status(), 14, MUTED, "sans-serif");
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            add(status, 14);
        }
    }

    private boolean shouldCheckOnLaunch() {
        if (!updates.checkDue() || powerProfile == PowerProfile.POWER_SAVING) {
            return false;
        }
        PowerManager power = getSystemService(PowerManager.class);
        return power == null || !power.isPowerSaveMode();
    }

    private void editUpdateSource() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setSingleLine(true);
        input.setHint("https://…/cortex-update.json");
        input.setText(updates.source());
        LinearLayout field = column();
        field.setPadding(dp(24), dp(10), dp(24), 0);
        field.addView(input, new LinearLayout.LayoutParams(MATCH, WRAP));
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("Update source")
            .setMessage("Use a GitHub release manifest URL or an HTTPS URL on your local CDN.")
            .setView(field)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Clear source", (ignored, button) -> updates.changeSource(""))
            .setPositiveButton("Save", null)
            .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                updates.changeSource(UpdateClient.parseSource(input.getText().toString()).toString());
                dialog.dismiss();
            } catch (IllegalArgumentException error) {
                input.setError("Enter a valid HTTPS manifest URL.");
            }
        }));
        dialog.show();
    }

    private void prepareUpdateInstall() {
        if (!getPackageManager().canRequestPackageInstalls()) {
            try {
                Intent permission = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName()));
                startActivity(permission);
                updates.report("Allow Cortex to install updates in Android Settings, then tap Install downloaded update.");
            } catch (ActivityNotFoundException | SecurityException error) {
                updates.report("Android could not open install permissions. Enable Cortex in the phone’s install settings.");
            }
            return;
        }
        updates.prepareInstallation();
    }

    private void onUpdateChanged() {
        if (resumed && UPDATES.equals(screen) && !installerOpen) {
            File verified = updates.takeInstall();
            if (verified != null) {
                openInstaller(verified);
            }
        }
        refreshUpdateScreens();
    }

    @SuppressWarnings("deprecation")
    private void openInstaller(File verified) {
        if (!updates.recordInstallAttempt()) {
            updates.report("Cortex could not save the install state. Try again.");
            return;
        }
        try {
            Uri apk = FileProvider.getUriForFile(this, getPackageName() + ".updates", verified);
            Intent install = new Intent(Intent.ACTION_INSTALL_PACKAGE, apk)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra(Intent.EXTRA_RETURN_RESULT, true);
            installerOpen = true;
            startActivityForResult(install, INSTALL_REQUEST);
        } catch (ActivityNotFoundException | SecurityException error) {
            installerOpen = false;
            updates.report("Android could not open the installer. Check this phone’s installation settings.");
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == INSTALL_REQUEST) {
            installerOpen = false;
            updates.installerReturned();
        }
    }

    private void refreshUpdateScreens() {
        if (UPDATES.equals(screen) || HOME.equals(screen)) {
            int position = scroll.getScrollY();
            render();
            scroll.post(() -> scroll.scrollTo(0, position));
        }
    }

    private String installedVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
            return "Unavailable";
        }
    }

    private void pageHeader(String parent) {
        LinearLayout bar = row();
        bar.addView(iconButton(GlyphView.Glyph.BACK, "Back to " + parent, this::navigateBack));
        TextView title = label(parent, 15, MUTED, "sans-serif-medium");
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(WRAP, WRAP);
        size.setMarginStart(dp(11));
        bar.addView(title, size);
        add(bar, 0);
    }

    private LinearLayout actionRow(GlyphView.Glyph symbol, int color, String title, String description,
                                   int fill, Runnable action) {
        LinearLayout button = row();
        button.setPadding(dp(12), dp(12), dp(14), dp(12));
        button.addView(iconTile(symbol, color, 42));
        LinearLayout.LayoutParams name = new LinearLayout.LayoutParams(0, WRAP, 1);
        name.setMarginStart(dp(12));
        name.setMarginEnd(dp(8));
        button.addView(textBlock(title, description), name);
        button.addView(glyph(GlyphView.Glyph.NEXT, MUTED, 17));
        String accessible = description == null ? title : title + ". " + description;
        makeButton(button, accessible, fill, BORDER, 17, action);
        return button;
    }

    private View infoCard(String title, String description) {
        LinearLayout block = textBlock(title, description);
        block.setPadding(dp(16), dp(13), dp(16), dp(13));
        block.setBackground(shape(SURFACE, BORDER, 14));
        return block;
    }

    private LinearLayout textBlock(String title, String description) {
        LinearLayout block = column();
        append(block, label(title, 16, TEXT, "sans-serif-medium"), 0);
        if (description != null) {
            append(block, label(description, 14, MUTED, "sans-serif"), 3);
        }
        return block;
    }

    private LinearLayout iconTile(GlyphView.Glyph symbol, int color, int size) {
        LinearLayout tile = row();
        tile.setGravity(Gravity.CENTER);
        tile.setMinimumWidth(dp(size));
        tile.setMinimumHeight(dp(size));
        tile.setBackground(shape((color & 0x00FFFFFF) | 0x22000000, 0, 12));
        tile.addView(glyph(symbol, color, size / 2));
        return tile;
    }

    private View iconButton(GlyphView.Glyph symbol, String name, Runnable action) {
        LinearLayout button = row();
        button.setGravity(Gravity.CENTER);
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        button.addView(glyph(symbol, TEXT, 22));
        makeButton(button, name, SURFACE, BORDER, 16, action);
        return button;
    }

    private GlyphView glyph(GlyphView.Glyph symbol, int color, int size) {
        GlyphView icon = new GlyphView(this, symbol, color);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        return icon;
    }

    private void makeButton(LinearLayout button, String name, int fill, int border, int radius, Runnable action) {
        button.setBackground(ripple(fill, border, radius));
        button.setContentDescription(name);
        button.setFocusable(true);
        button.setOnClickListener(view -> action.run());
        button.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View view, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(view, info);
                info.setClassName(Button.class.getName());
            }
        });
        stripChildAccessibility(button);
    }

    private void stripChildAccessibility(LinearLayout parent) {
        for (int index = 0; index < parent.getChildCount(); index++) {
            parent.getChildAt(index).setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
    }

    private GradientDrawable shape(int fill, int border, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radius));
        if (border != 0) {
            drawable.setStroke(dp(1), border);
        }
        return drawable;
    }

    private RippleDrawable ripple(int fill, int border, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x29FFFFFF), shape(fill, border, radius), null);
    }

    private void heading(String text, int size, int top) {
        TextView heading = label(text, size, TEXT, "sans-serif-medium");
        heading.setAccessibilityHeading(true);
        add(heading, top);
    }

    private TextView label(String value, int size, int color, String face) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setTypeface(Typeface.create(face, Typeface.NORMAL));
        label.setIncludeFontPadding(false);
        label.setLineSpacing(dp(2), 1f);
        return label;
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private void add(View view, int top) {
        append(content, view, top);
    }

    private void append(LinearLayout parent, View view, int top) {
        int width = view instanceof LinearLayout layout && layout.getMinimumWidth() > 0 ? WRAP : MATCH;
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(width, WRAP);
        size.topMargin = dp(top);
        parent.addView(view, size);
    }

    private int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }
}
