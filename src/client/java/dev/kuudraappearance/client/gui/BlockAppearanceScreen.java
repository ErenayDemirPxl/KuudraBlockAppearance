package dev.kuudraappearance.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import dev.kuudraappearance.client.BlockAppearanceManager;
import dev.kuudraappearance.client.BlockCatalog;
import dev.kuudraappearance.client.KuudraAppearanceClient;
import dev.kuudraappearance.client.config.BlockAppearanceConfig;
import dev.kuudraappearance.client.config.PresetManager;
import dev.kuudraappearance.client.config.SaveManager;
import dev.kuudraappearance.client.kuudra.KuudraDetector;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Main KBA screen. This screen intentionally owns its visual styling rather than
 * using vanilla button skins so the whole mod has one consistent compact UI.
 */
public final class BlockAppearanceScreen extends Screen {
    private enum Tab { EDITOR, CHANGED, KUUDRA_BLOCKS, PRESETS, SAVES, CONFIG }

    // KBA palette (ARGB)
    private static final int BG = 0xFF0D0E11;
    private static final int PANEL = 0xFF191B21;
    private static final int PANEL_BORDER = 0xFF353841;
    private static final int PANEL_TOP_ACCENT = 0xFF24252B;
    private static final int SOURCE_ACCENT = 0xFFE05D65;
    private static final int APPEARANCE_ACCENT = 0xFFBE7880;
    private static final int TEXT = 0xFFF4F3F4;
    private static final int MUTED = 0xFFA3A4AE;
    private static final int DANGER = 0xFF82383E;
    private static final int HOVER = 0x0DFFFFFF;
    private static final int SELECTED = 0x553D2227;
    private static final int SUCCESS = 0xFF69D38B;
    private static final int DARK_TEXT = 0xFFF5ECEF;

    private static final int GAP = 10;
    private static final int ROW_H = 20;
    private static final int FOOTER_H = 30;
    private static final int SIDE_WIDTH = 136;
    private static final int TAB_TOP = 88;
    private static final int TAB_STEP = 32;
    private static final int TAB_HEIGHT = 28;
    // Even 18px action buttons are drawn every frame: cache every radius,
    // not only the larger panel corners.
    private static final CornerCurve[] CURVES = new CornerCurve[13];
    static {
        for (int radius = 2; radius < CURVES.length; radius++) {
            CURVES[radius] = CornerCurve.create(radius);
        }
    }

    // Precalculate the circle equation once at class loading, not every frame.
    private record CornerCurve(int[] solid, int[] fringeAlpha) {
        private static CornerCurve create(int r) {
            int[] solid = new int[r];
            int[] fringeAlpha = new int[r];
            for (int row = 0; row < r; row++) {
                double dy = r - row - 0.5;
                double offset = r - Math.sqrt(r * r - dy * dy);
                solid[row] = (int) Math.ceil(offset);
                // Tight coverage transition: crisp curved borders without a wide fuzzy fringe.
                double coverage = solid[row] - offset;
                double crisp = Math.max(0.0, Math.min(1.0, (coverage - 0.30) / 0.40));
                fringeAlpha[row] = (int) Math.round(crisp * 255);
            }
            return new CornerCurve(solid, fringeAlpha);
        }
    }

    private final Screen parent;
    private Tab tab = Tab.EDITOR;
    private EditBox search;
    private EditBox source;
    private EditBox replacement;
    private EditBox saveName;
    private String status = "Choose a block and customize its appearance";
    private String toastMessage = "";
    private long toastUntil;
    private long resetAllArmedUntil;
    private boolean listeningForKey;
    private boolean listSetsReplacement;
    private String searchText = "";
    private String editorSourceText = "";
    private String editorReplacementText = "";
    private String saveNameText = "";
    private double editorScroll;
    private double changedScroll;
    private double kuudraScroll;
    private double saveScroll;
    // The source and appearance selectors use the same immutable vanilla block catalog.
    private final List<String> sourceBlocks = BlockCatalog.allSourceBlockIds();
    private final List<String> appearanceBlocks = sourceBlocks;
    private List<String> saveNames = List.of();
    private String previousSearchQuery;
    private boolean previousSearchAppearance;
    private List<String> previousFilteredBlocks = List.of();
    // Bound the icon cache so repeated browsing doesn't grow retained memory without limit.
    private static final FontDescription.Resource UI_FONT = new FontDescription.Resource(
            Identifier.fromNamespaceAndPath("kuudraappearance", "ui"));

    // Cache UI text components so the dedicated font has no per-frame component churn.
    private final Map<String, Component> uiTextCache = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Component> eldest) {
            return size() > 512;
        }
    };

    private Component uiText(String value) {
        String safe = value == null ? "" : value;
        return uiTextCache.computeIfAbsent(safe,
                text -> Component.literal(text).withStyle(style -> style.withFont(UI_FONT)));
    }

    private final java.util.Map<String, ItemStack> iconCache = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(java.util.Map.Entry<String, ItemStack> eldest) {
            return size() > 512;
        }
    };

    public BlockAppearanceScreen(Screen parent) {
        super(Component.literal("Kuudra Block Appearance"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        captureValues();
        clearWidgets();
        switch (tab) {
            case EDITOR -> buildEditor();
            case CHANGED -> buildChanged();
            case KUUDRA_BLOCKS -> buildKuudraBlocks();
            case PRESETS -> buildPresets();
            case SAVES -> buildSaves();
            case CONFIG -> buildConfig();
        }
    }

    private void captureValues() {
        if (source != null) editorSourceText = source.getValue();
        if (replacement != null) editorReplacementText = replacement.getValue();
        if (search != null) searchText = search.getValue();
        if (saveName != null) saveNameText = saveName.getValue();
    }

    private void setTab(Tab next) {
        captureValues();
        tab = next;
        listeningForKey = false;
        clearStaleRefs();
        init();
    }

    private int windowWidth() { return Math.min(642, Math.max(0, this.width - 28)); }
    private int windowHeight() { return Math.min(394, Math.max(0, this.height - 28)); }
    private int windowX() { return (this.width - windowWidth()) / 2; }
    private int windowY() { return (this.height - windowHeight()) / 2; }
    private int windowRight() { return windowX() + windowWidth(); }
    private int windowBottom() { return windowY() + windowHeight(); }
    private int outer() { return windowX() + SIDE_WIDTH + 14; }
    private int bodyTop() { return windowY() + 14; }
    private int bodyBottom() { return windowBottom() - FOOTER_H - 8; }
    private int bodyHeight() { return bodyBottom() - bodyTop(); }
    private int usableWidth() { return windowRight() - outer() - 14; }
    private int editorLeftWidth() { return (usableWidth() - GAP) / 2; }
    private int editorRightX() { return outer() + editorLeftWidth() + GAP; }
    private int editorRightWidth() { return usableWidth() - GAP - editorLeftWidth(); }
    private int editorToggleY() { return bodyTop() + 58; }
    private int editorToggleWidth() { return (editorLeftWidth() - 30) / 2; }
    private int editorListY() { return bodyTop() + 90; }
    private int editorListHeight() { return Math.max(0, bodyBottom() - editorListY() - 12); }
    private int editorPreviewY() { return bodyTop() + 126; }
    private int editorPreviewHeight() { return 64; }
    private int editorButtonY() { return editorPreviewY() + editorPreviewHeight() + 10; }
    private int savesButtonX() { return outer() + usableWidth() - 12 - 108 - 8 - 104; }

    private void buildEditor() {
        int leftX = outer();
        int leftW = editorLeftWidth();
        int rightX = editorRightX();
        int rightW = editorRightWidth();

        search = new EditBox(this.font, leftX + 20, bodyTop() + 32, leftW - 40, 20, Component.literal("Search blocks"));
        search.setBordered(false);
        search.setMaxLength(128);
        search.setHint(Component.literal("Search blocks..."));
        search.setValue(searchText);
        search.setResponder(v -> { searchText = v; editorScroll = 0; });
        addRenderableWidget(search);

        source = new EditBox(this.font, rightX + 20, bodyTop() + 36, rightW - 40, 20, Component.literal("Source block"));
        source.setBordered(false);
        source.setMaxLength(128);
        source.setHint(Component.literal("minecraft:cyan_terracotta"));
        source.setValue(editorSourceText);
        source.setResponder(v -> editorSourceText = v);
        addRenderableWidget(source);

        replacement = new EditBox(this.font, rightX + 20, bodyTop() + 88, rightW - 40, 20, Component.literal("Appearance"));
        replacement.setBordered(false);
        replacement.setMaxLength(128);
        replacement.setHint(Component.literal("minecraft:moss_block"));
        replacement.setValue(editorReplacementText);
        replacement.setResponder(v -> editorReplacementText = v);
        addRenderableWidget(replacement);

        editorScroll = clampScroll(editorScroll, filteredBlocks(searchText).size(), editorListHeight());
    }

    private List<String> filteredBlocks(String query) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (q.equals(previousSearchQuery) && listSetsReplacement == previousSearchAppearance) {
            return previousFilteredBlocks;
        }
        List<String> base = listSetsReplacement ? appearanceBlocks : sourceBlocks;
        List<String> result;
        if (q.isEmpty()) {
            result = base;
        } else {
            List<String> matches = new ArrayList<>();
            for (String id : base) {
                if (id.contains(q) || BlockCatalog.displayName(id).toLowerCase(Locale.ROOT).contains(q)) {
                    matches.add(id);
                }
            }
            result = matches;
        }
        previousSearchQuery = q;
        previousSearchAppearance = listSetsReplacement;
        previousFilteredBlocks = result;
        return result;
    }

    private void buildChanged() {
        BlockAppearanceConfig.load();
        changedScroll = clampScroll(changedScroll, sortedRules().size(), genericListHeight());
    }

    private void buildKuudraBlocks() {
        kuudraScroll = clampScroll(kuudraScroll, availableKuudraBlocks().size(), genericListHeight());
    }

    private void buildPresets() {
        // Built-ins are immutable. Applying one copies it into the editable config.
    }

    private void buildSaves() {
        int panelX = outer();
        int panelW = usableWidth();
        saveName = new EditBox(this.font, panelX + 20, bodyTop() + 36, Math.max(74, savesButtonX() - panelX - 40), 22, Component.literal("Save name"));
        saveName.setBordered(false);
        saveName.setMaxLength(96);
        saveName.setHint(Component.literal("My Kuudra setup"));
        saveName.setValue(saveNameText);
        saveName.setResponder(v -> saveNameText = v);
        addRenderableWidget(saveName);
        // Refresh on tab initialization and after save/import/rename/delete actions,
        // never as part of normal frame rendering.
        saveNames = SaveManager.names();
        saveScroll = clampScroll(saveScroll, saveNames.size(), savesListHeight());
    }

    private void buildConfig() {
        // Config buttons are drawn/handled manually to keep KBA styling consistent.
    }

    private List<Map.Entry<String, BlockAppearanceConfig.Rule>> sortedRules() {
        List<Map.Entry<String, BlockAppearanceConfig.Rule>> rules = new ArrayList<>(BlockAppearanceConfig.rules().entrySet());
        rules.sort(Map.Entry.comparingByKey());
        return rules;
    }

    private List<String> availableKuudraBlocks() {
        List<String> out = new ArrayList<>();
        for (String id : BlockAppearanceManager.observedKuudraBlocks()) {
            if (!BlockAppearanceConfig.rules().containsKey(id)) out.add(id);
        }
        return out;
    }

    private void openEditorForSource(String sourceId) {
        editorSourceText = sourceId;
        editorReplacementText = "";
        clearStaleRefs();
        tab = Tab.EDITOR;
        listeningForKey = false;
        init();
    }

    private void openEditorForRule(String sourceId, BlockAppearanceConfig.Rule rule) {
        editorSourceText = sourceId;
        editorReplacementText = rule.replacement();
        clearStaleRefs();
        tab = Tab.EDITOR;
        listeningForKey = false;
        init();
    }

    private void clearStaleRefs() {
        source = null;
        replacement = null;
        search = null;
        saveName = null;
    }

    private void showToast(String message) {
        toastMessage = message;
        toastUntil = System.currentTimeMillis() + 2000L;
    }

    private void apply() {
        String from = BlockAppearanceManager.normalize(source == null ? editorSourceText : source.getValue());
        String to = BlockAppearanceManager.normalize(replacement == null ? editorReplacementText : replacement.getValue());
        if (!BlockAppearanceManager.isValidSourceId(from)) { status = "Invalid source block"; return; }
        if (!BlockAppearanceManager.isValidAppearanceId(to)) { status = "Invalid appearance block"; return; }
        BlockAppearanceConfig.put(from, to);
        editorSourceText = from;
        editorReplacementText = to;
        if (source != null) source.setValue(from);
        if (replacement != null) replacement.setValue(to);
        status = "Applied " + BlockCatalog.displayName(from) + " -> " + BlockCatalog.displayName(to);
        showToast("Mapping applied");
        refreshWorld();
    }

    private void reset() {
        String from = BlockAppearanceManager.normalize(source == null ? editorSourceText : source.getValue());
        BlockAppearanceConfig.remove(from);
        status = "Reset " + BlockCatalog.displayName(from);
        refreshWorld();
    }

    private void resetAll() {
        long now = System.currentTimeMillis();
        if (now > resetAllArmedUntil) {
            resetAllArmedUntil = now + 3000L;
            status = "Click Reset all again to confirm";
            return;
        }
        resetAllArmedUntil = 0;
        BlockAppearanceConfig.clear();
        status = "All replacements cleared";
        refreshWorld();
    }

    private void saveCurrent() {
        try {
            String name = saveName == null ? saveNameText : saveName.getValue();
            SaveManager.save(name);
            saveNameText = name;
            status = "Saved current setup as " + saveNameText;
            showToast("Save created");
            init();
        } catch (Exception e) { status = e.getMessage(); }
    }

    private void applyPreset(PresetManager.Preset preset) {
        BlockAppearanceConfig.replaceAll(preset.rules());
        status = "Loaded preset: " + preset.name() + " (still editable)";
        showToast("Preset loaded");
        refreshWorld();
    }

    private void loadSave(String name) {
        try {
            BlockAppearanceConfig.replaceAll(SaveManager.load(name));
            status = "Loaded save: " + name;
            showToast("Save loaded");
            refreshWorld();
        } catch (Exception e) { status = e.getMessage(); }
    }

    private void deleteSave(String name) {
        try {
            SaveManager.delete(name);
            status = "Deleted save: " + name;
            init();
        } catch (Exception e) { status = e.getMessage(); }
    }

    private void renameSave(String name) {
        try {
            String newName = saveName == null ? saveNameText : saveName.getValue();
            SaveManager.rename(name, newName);
            saveNameText = newName;
            status = "Renamed " + name + " to " + newName;
            init();
        } catch (Exception e) { status = e.getMessage(); }
    }

    private void exportSave(String name) {
        try {
            var path = SaveManager.exportSave(name);
            status = "Exported " + name + " to " + path;
            showToast("Save exported");
        } catch (Exception e) { status = e.getMessage(); }
    }

    private void importSaves() {
        try {
            int count = SaveManager.importExports();
            var path = SaveManager.exportDirectory();
            status = count > 0
                    ? "Imported " + count + " save" + (count == 1 ? "" : "s") + " from " + path
                    : "No JSONs found. Put shared saves in " + path;
            if (count > 0) showToast("Imported " + count + " save" + (count == 1 ? "" : "s"));
            init();
        } catch (Exception e) { status = e.getMessage(); }
    }

    private void refreshWorld() {
        if (minecraft.levelExtractor != null) minecraft.levelExtractor.allChanged();
    }

    private ItemStack blockIcon(String id) {
        if (id == null || id.isBlank()) return ItemStack.EMPTY;
        String actual = BlockAppearanceManager.normalize(id);
        ItemStack cached = iconCache.get(actual);
        if (cached != null) return cached;
        ItemStack resolved = ItemStack.EMPTY;
        try {
            Identifier key = Identifier.parse(actual);
            if (BuiltInRegistries.BLOCK.containsKey(key)) {
                Block block = BuiltInRegistries.BLOCK.getValue(key);
                if (block != null) resolved = new ItemStack(block.asItem());
            }
        } catch (Exception ignored) {
            // An incomplete or invalid ID while typing has no icon.
        }
        iconCache.put(actual, resolved);
        return resolved;
    }

    private double clampScroll(double scroll, int itemCount, int viewportHeight) {
        double max = Math.max(0, itemCount * ROW_H - viewportHeight);
        return Math.max(0, Math.min(scroll, max));
    }

    private int firstVisibleRow(double scroll) { return Math.max(0, (int) (scroll / ROW_H)); }
    private int rowYOffset(double scroll) { return -((int) scroll % ROW_H); }
    private boolean inside(double mx, double my, int x, int y, int w, int h) { return mx >= x && mx < x + w && my >= y && my < y + h; }
    private int genericListY() { return bodyTop() + 40; }
    private int genericListHeight() { return Math.max(50, bodyBottom() - genericListY() - 12); }
    private int savesListY() { return bodyTop() + 74; }
    private int savesListHeight() { return Math.max(50, bodyBottom() - savesListY() - 12); }

    // Pixel-coverage rounded rectangles. The curved boundary gets fractional
    // alpha, rather than a stack of opaque pixel-step rectangles.
    private void roundedFill(GuiGraphicsExtractor g, int x, int y, int w, int h, int color) {
        roundedFill(g, x, y, w, h, 10, color);
    }

    private void roundedFill(GuiGraphicsExtractor g, int x, int y, int w, int h, int radius, int color) {
        if (w <= 0 || h <= 0) return;
        int r = Math.min(radius, Math.min(w, h) / 2);
        if (r <= 1) {
            g.fill(x, y, x + w, y + h, color);
            return;
        }
        g.fill(x, y + r, x + w, y + h - r, color);
        CornerCurve curve = CURVES[r];
        for (int row = 0; row < r; row++) {
            int inset = curve.solid()[row];
            // Solid horizontal interior; two subpixel edge cells with alpha coverage.
            g.fill(x + inset, y + row, x + w - inset, y + row + 1, color);
            g.fill(x + inset, y + h - row - 1, x + w - inset, y + h - row, color);
            if (inset > 0) {
                int edge = alphaCoverage(color, curve.fringeAlpha()[row]);
                if ((edge >>> 24) != 0) {
                    g.fill(x + inset - 1, y + row, x + inset, y + row + 1, edge);
                    g.fill(x + w - inset, y + row, x + w - inset + 1, y + row + 1, edge);
                    g.fill(x + inset - 1, y + h - row - 1, x + inset, y + h - row, edge);
                    g.fill(x + w - inset, y + h - row - 1, x + w - inset + 1, y + h - row, edge);
                }
            }
        }
    }

    private static int alphaCoverage(int color, int coverage256) {
        int alpha = ((color >>> 24) * coverage256 + 127) / 255;
        return (alpha << 24) | (color & 0x00FFFFFF);
    }

    // Border and fill use concentric 12px / 11px curves with a narrow antialiasing edge.
    private void roundedFrame(GuiGraphicsExtractor g, int x, int y, int w, int h, int fill, int border) {
        roundedFill(g, x, y, w, h, 12, border);
        roundedFill(g, x + 1, y + 1, w - 2, h - 2, 11, fill);
    }

    private void panel(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        roundedFrame(g, x, y, w, h, PANEL, PANEL_BORDER);
    }

    private void outline(GuiGraphicsExtractor g, int x, int y, int w, int h, int color) {
        g.fill(x, y, x + w, y + 1, color);
        g.fill(x, y + h - 1, x + w, y + h, color);
        g.fill(x, y, x + 1, y + h, color);
        g.fill(x + w - 1, y, x + w, y + h, color);
    }

    private void centeredShadow(GuiGraphicsExtractor g, String text, int centerX, int y, int color) {
        g.text(this.font, uiText(text), centerX - this.font.width(uiText(text)) / 2, y, color, false);
    }

    private void renderButton(GuiGraphicsExtractor g, int mouseX, int mouseY, int x, int y, int w, int h, String label, int fill, int border, int textColor) {
        boolean hover = inside(mouseX, mouseY, x, y, w, h);
        roundedFrame(g, x, y, w, h, hover ? lighten(fill) : fill, border);
        centeredShadow(g, fitText(label, w - 10), x + w / 2, y + (h - 8) / 2, textColor);
    }

    private int lighten(int color) {
        int a = (color >>> 24) & 0xFF;
        int r = Math.min(255, ((color >>> 16) & 0xFF) + 14);
        int gr = Math.min(255, ((color >>> 8) & 0xFF) + 14);
        int b = Math.min(255, (color & 0xFF) + 14);
        return (a << 24) | (r << 16) | (gr << 8) | b;
    }

    private static final String[] TAB_LABELS = {"Editor", "Changed", "Kuudra Blocks", "Presets", "Saves", "Config"};

    private void renderHeaderAndTabs(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        int wx = windowX(), wy = windowY(), ww = windowWidth(), wh = windowHeight();
        roundedFrame(g, wx, wy, ww, wh, BG, PANEL_BORDER);

        // Separate, rounded navigation rail. Both title lines fit its available width.
        roundedFill(g, wx + 9, wy + 9, SIDE_WIDTH - 9, wh - 18, PANEL);
        g.fill(wx + SIDE_WIDTH, wy + 18, wx + SIDE_WIDTH + 1, wy + wh - 18, PANEL_BORDER);
        roundedFill(g, wx + 20, wy + 20, 38, 29, 0xFF492329);
        g.text(this.font, uiText("KBA"), wx + 28, wy + 30, TEXT, true);
        g.text(this.font, uiText("KUUDRA BLOCK"), wx + 20, wy + 57, TEXT, false);
        g.text(this.font, uiText("APPEARANCE"), wx + 20, wy + 69, MUTED, false);

        for (int i = 0; i < TAB_LABELS.length; i++) {
            int y = wy + TAB_TOP + i * TAB_STEP;
            int x = wx + 15;
            int w = SIDE_WIDTH - 24;
            boolean active = tab.ordinal() == i;
            boolean hover = inside(mouseX, mouseY, x, y, w, TAB_HEIGHT);
            if (active || hover) {
                roundedFill(g, x, y, w, TAB_HEIGHT, active ? 0xFF48252B : 0xFF2A2C33);
            }
            if (active) g.fill(x + 2, y + 7, x + 5, y + TAB_HEIGHT - 7, SOURCE_ACCENT);
            g.text(this.font, uiText(TAB_LABELS[i]), x + 16, y + 10, active ? TEXT : MUTED, false);
        }
        // Keep sidebar footer clear to preserve the compact layout.
    }

    private Tab tabAt(double mx, double my) {
        int wx = windowX(), wy = windowY();
        int x = wx + 15, w = SIDE_WIDTH - 24;
        if (mx < x || mx >= x + w || my < wy + TAB_TOP) return null;
        int index = (int) ((my - wy - TAB_TOP) / TAB_STEP);
        if (index < 0 || index >= Tab.values().length) return null;
        int y = wy + TAB_TOP + index * TAB_STEP;
        return my < y + TAB_HEIGHT ? Tab.values()[index] : null;
    }

    private void renderFooter(GuiGraphicsExtractor g) {
        int y = windowBottom() - FOOTER_H;
        g.fill(outer(), y, windowRight() - 14, y + 1, PANEL_BORDER);
        String scope = KuudraDetector.isInKuudra()
                ? "KUUDRA ACTIVE  |  " + KuudraDetector.detectionSource()
                : "OUTSIDE KUUDRA  |  Replacements paused";
        g.text(this.font, uiText(scope), outer() + 4, y + 11,
                KuudraDetector.isInKuudra() ? SUCCESS : MUTED, false);
    }

    private void renderScrollBar(GuiGraphicsExtractor g, int x, int y, int h, int itemCount, double scroll) {
        int content = itemCount * ROW_H;
        if (content <= h || h <= 0) return;
        g.fill(x, y, x + 2, y + h, 0x442C2433);
        int thumbH = Math.max(14, h * h / content);
        int maxTravel = h - thumbH;
        int maxScroll = content - h;
        int thumbY = y + (int) Math.round((scroll / maxScroll) * maxTravel);
        g.fill(x, thumbY, x + 2, thumbY + thumbH, MUTED);
    }

    private void renderEditorBackground(GuiGraphicsExtractor g) {
        panel(g, outer(), bodyTop(), editorLeftWidth(), bodyHeight());
        panel(g, editorRightX(), bodyTop(), editorRightWidth(), bodyHeight());
        roundedFrame(g, outer() + 12, bodyTop() + 30,
                editorLeftWidth() - 24, 24, 0xFF131519, PANEL_BORDER);
        // Framed text fields use transparent EditBoxes so only their rounded wells show.
        roundedFrame(g, editorRightX() + 12, bodyTop() + 34, editorRightWidth() - 24, 24, 0xFF131519, SOURCE_ACCENT);
        roundedFrame(g, editorRightX() + 12, bodyTop() + 86, editorRightWidth() - 24, 24, 0xFF131519, APPEARANCE_ACCENT);
    }

    private void renderEditorForeground(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        int leftX = outer(), leftW = editorLeftWidth();
        int rightX = editorRightX(), rightW = editorRightWidth();
        g.text(this.font, uiText("BLOCK LIBRARY"), leftX + 12, bodyTop() + 13, TEXT, true);

        int toggleY = editorToggleY();
        int toggleX = leftX + 12;
        int toggleW = editorToggleWidth();
        renderToggle(g, mouseX, mouseY, toggleX, toggleY, toggleW, "Source", !listSetsReplacement, SOURCE_ACCENT);
        renderToggle(g, mouseX, mouseY, toggleX + toggleW + 6, toggleY, toggleW, "Appearance", listSetsReplacement, APPEARANCE_ACCENT);

        renderEditorList(g, mouseX, mouseY);

        g.text(this.font, uiText("SOURCE BLOCK"), rightX + 12, bodyTop() + 20, SOURCE_ACCENT, true);
        g.text(this.font, uiText("REPLACEMENT"), rightX + 12, bodyTop() + 72, APPEARANCE_ACCENT, true);

        int previewY = editorPreviewY();
        int previewH = editorPreviewHeight();
        roundedFrame(g, rightX + 12, previewY, rightW - 24, previewH, 0xFF121318, PANEL_BORDER);
        g.text(this.font, uiText("LIVE PREVIEW"), rightX + 22, previewY + 9, MUTED, false);

        String from = source == null ? editorSourceText : source.getValue();
        String to = replacement == null ? editorReplacementText : replacement.getValue();
        ItemStack fromIcon = blockIcon(from), toIcon = blockIcon(to);
        int centerY = previewY + 40;
        int sourceX = rightX + rightW / 2 - 58;
        int targetX = rightX + rightW / 2 + 42;
        if (!fromIcon.isEmpty()) g.item(fromIcon, sourceX, centerY - 8);
        g.text(this.font, uiText("→"), rightX + rightW / 2 - 3, centerY - 4, MUTED, true);
        if (!toIcon.isEmpty()) g.item(toIcon, targetX, centerY - 8);

        int buttonY = editorButtonY();
        renderButton(g, mouseX, mouseY, rightX + 12, buttonY, rightW - 24, 22, "Apply", SOURCE_ACCENT, SOURCE_ACCENT, DARK_TEXT);
        int half = (rightW - 30) / 2;
        renderButton(g, mouseX, mouseY, rightX + 12, buttonY + 26, half, 22, "Reset block", PANEL, PANEL_BORDER, TEXT);
        String resetAllText = System.currentTimeMillis() < resetAllArmedUntil ? "Confirm reset all" : "Reset all";
        renderButton(g, mouseX, mouseY, rightX + 18 + half, buttonY + 26, half, 22, resetAllText, PANEL, DANGER, TEXT);

        if (!status.isBlank()) g.text(this.font, uiText(fitText(status, rightW - 24)),
                rightX + 12, bodyBottom() - 17, MUTED, false);
    }

    private void renderToggle(GuiGraphicsExtractor g, int mouseX, int mouseY, int x, int y, int w, String label, boolean active, int accent) {
        roundedFrame(g, x, y, w, 22, active ? 0xFF32232A : 0xFF23252B, active ? accent : PANEL_BORDER);
        centeredShadow(g, label, x + w / 2, y + 6, active ? TEXT : MUTED);
    }

    private String fitText(String value, int maxWidth) {
        if (value == null || maxWidth <= 0) return "";
        if (font.width(uiText(value)) <= maxWidth) return value;
        String suffix = "...";
        if (font.width(uiText(suffix)) > maxWidth) return "";
        // Binary search avoids linear repeated substring allocations on long labels.
        int low = 0, high = value.length();
        while (low < high) {
            int mid = (low + high + 1) / 2;
            if (font.width(uiText(value.substring(0, mid) + suffix)) <= maxWidth) low = mid;
            else high = mid - 1;
        }
        return value.substring(0, low) + suffix;
    }

    private void renderEditorList(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        int x = outer() + 12;
        int y = editorListY();
        int w = editorLeftWidth() - 24;
        int h = editorListHeight();
        List<String> ids = filteredBlocks(search == null ? searchText : search.getValue());
        editorScroll = clampScroll(editorScroll, ids.size(), h);
        String selectedId = BlockAppearanceManager.normalize(listSetsReplacement
                ? (replacement == null ? editorReplacementText : replacement.getValue())
                : (source == null ? editorSourceText : source.getValue()));

        g.enableScissor(x, y, x + w, y + h);
        int first = firstVisibleRow(editorScroll), yy = y + rowYOffset(editorScroll);
        for (int i = first; i < ids.size() && yy < y + h; i++, yy += ROW_H) {
            String id = ids.get(i);
            boolean hover = inside(mouseX, mouseY, x, yy, w - 5, ROW_H);
            boolean selected = id.equals(selectedId);
            if (selected) {
                g.fill(x, yy, x + w - 5, yy + ROW_H - 1, SELECTED);
                g.fill(x, yy, x + 3, yy + ROW_H - 1, listSetsReplacement ? APPEARANCE_ACCENT : SOURCE_ACCENT);
            } else if (hover) {
                g.fill(x, yy, x + w - 5, yy + ROW_H - 1, HOVER);
            }
            ItemStack icon = blockIcon(id);
            if (!icon.isEmpty()) g.item(icon, x + 5, yy + 2);
            String name = BlockCatalog.displayName(id);
            g.text(this.font, uiText(fitText(name, w - 40)), x + 26, yy + 6, TEXT, false);
        }
        g.disableScissor();
        renderScrollBar(g, x + w - 2, y, h, ids.size(), editorScroll);
    }

    private void renderGenericPanel(GuiGraphicsExtractor g) {
        panel(g, outer(), bodyTop(), usableWidth(), bodyHeight());
        if (tab == Tab.SAVES) {
            roundedFrame(g, outer() + 12, bodyTop() + 34,
                    Math.max(90, savesButtonX() - outer() - 24), 26,
                    0xFF131519, PANEL_BORDER);
        }
    }

    private void renderChangedList(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        List<Map.Entry<String, BlockAppearanceConfig.Rule>> rules = sortedRules();
        int x = outer() + 12, y = genericListY(), w = usableWidth() - 24, h = genericListHeight();
        changedScroll = clampScroll(changedScroll, rules.size(), h);
        g.enableScissor(x, y, x + w, y + h);
        int first = firstVisibleRow(changedScroll), yy = y + rowYOffset(changedScroll);
        for (int i = first; i < rules.size() && yy < y + h; i++, yy += ROW_H) {
            var entry = rules.get(i);
            String from = entry.getKey(), to = entry.getValue().replacement();
            boolean hover = inside(mouseX, mouseY, x, yy, w - 4, ROW_H);
            if ((i & 1) == 1) g.fill(x, yy, x + w - 4, yy + ROW_H - 1, 0x10000000);
            if (hover) g.fill(x, yy, x + w - 4, yy + ROW_H - 1, HOVER);
            ItemStack fromIcon = blockIcon(from), toIcon = blockIcon(to);
            if (!fromIcon.isEmpty()) g.item(fromIcon, x + 4, yy + 2);
            int removeW = 58, removeX = x + w - removeW - 6;
            int columnWidth = (removeX - x - 40) / 2;
            g.text(this.font, uiText(fitText(from, columnWidth - 24)),
                    x + 26, yy + 6, TEXT, false);
            int arrowX = x + 24 + columnWidth;
            g.text(this.font, uiText(">"), arrowX, yy + 6, MUTED, false);
            int targetX = arrowX + 14;
            if (!toIcon.isEmpty()) g.item(toIcon, targetX, yy + 2);
            g.text(this.font, uiText(fitText(to, removeX - targetX - 30)),
                    targetX + 22, yy + 6, TEXT, false);
            renderButton(g, mouseX, mouseY, removeX, yy + 1, removeW, 18, "Remove", PANEL, DANGER, TEXT);
        }
        g.disableScissor();
        renderScrollBar(g, x + w - 2, y, h, rules.size(), changedScroll);
    }

    private void renderKuudraList(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        List<String> blocks = availableKuudraBlocks();
        int x = outer() + 12, y = genericListY(), w = usableWidth() - 24, h = genericListHeight();
        kuudraScroll = clampScroll(kuudraScroll, blocks.size(), h);
        if (blocks.isEmpty()) {
            g.text(this.font, uiText("No unmodified Kuudra blocks recorded yet"), x, y + 8, MUTED, true);
            return;
        }
        g.enableScissor(x, y, x + w, y + h);
        int first = firstVisibleRow(kuudraScroll), yy = y + rowYOffset(kuudraScroll);
        for (int i = first; i < blocks.size() && yy < y + h; i++, yy += ROW_H) {
            String id = blocks.get(i);
            boolean hover = inside(mouseX, mouseY, x, yy, w - 4, ROW_H);
            if (hover) g.fill(x, yy, x + w - 4, yy + ROW_H - 1, HOVER);
            ItemStack icon = blockIcon(id);
            if (!icon.isEmpty()) g.item(icon, x + 4, yy + 2);
            String name = BlockCatalog.displayName(id);
            g.text(this.font, uiText(fitText(name, w - 44)), x + 26, yy + 6, TEXT, false);
        }
        g.disableScissor();
        renderScrollBar(g, x + w - 2, y, h, blocks.size(), kuudraScroll);
    }

    private void renderPresets(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        int x = outer() + 12, y = bodyTop() + 42, w = usableWidth() - 24;
        List<PresetManager.Preset> presets = PresetManager.builtIns();
        int yy = y;
        for (PresetManager.Preset preset : presets) {
            int cardH = 48;
            roundedFrame(g, x, yy, w, cardH, 0xFF202127, PANEL_BORDER);
            g.text(this.font, uiText(fitText(preset.name(), w - 90)), x + 12, yy + 9, TEXT, true);
            g.text(this.font, uiText(fitText(preset.description(), w - 96)), x + 12, yy + 28, MUTED, false);
            int bx = x + w - 66;
            renderButton(g, mouseX, mouseY, bx, yy + 13, 54, 22, "Load", SOURCE_ACCENT, SOURCE_ACCENT, DARK_TEXT);
            yy += 56;
        }
    }

    private void renderSaves(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        int x = outer() + 12, w = usableWidth() - 24;
        int saveButtonX = savesButtonX();
        renderButton(g, mouseX, mouseY, saveButtonX, bodyTop() + 36, 108, 22, "Save current", SOURCE_ACCENT, SOURCE_ACCENT, DARK_TEXT);
        renderButton(g, mouseX, mouseY, saveButtonX + 116, bodyTop() + 36, 104, 22, "Import JSONs", PANEL, APPEARANCE_ACCENT, TEXT);

        List<String> names = saveNames;
        int y = savesListY(), h = savesListHeight();
        saveScroll = clampScroll(saveScroll, names.size(), h);
        if (names.isEmpty()) {
            g.text(this.font, uiText("No user saves yet"), x, y + 8, MUTED, true);
            return;
        }
        g.enableScissor(x, y, x + w, y + h);
        int first = firstVisibleRow(saveScroll), yy = y + rowYOffset(saveScroll);
        for (int i = first; i < names.size() && yy < y + h; i++, yy += ROW_H) {
            String name = names.get(i);
            if ((i & 1) == 1) g.fill(x, yy, x + w - 4, yy + ROW_H - 1, 0x10000000);
            if (inside(mouseX, mouseY, x, yy, w - 4, ROW_H)) g.fill(x, yy, x + w - 4, yy + ROW_H - 1, HOVER);
            int deleteX = x + w - 54, renameX = deleteX - 62, exportX = renameX - 60, loadX = exportX - 50;
            g.text(this.font, uiText(fitText(name, loadX - x - 12)), x + 6, yy + 6, TEXT, false);
            renderMiniButton(g, mouseX, mouseY, loadX, yy + 1, 44, "Load", SOURCE_ACCENT);
            renderMiniButton(g, mouseX, mouseY, exportX, yy + 1, 54, "Export", APPEARANCE_ACCENT);
            renderMiniButton(g, mouseX, mouseY, renameX, yy + 1, 56, "Rename", PANEL_BORDER);
            renderMiniButton(g, mouseX, mouseY, deleteX, yy + 1, 48, "Delete", DANGER);
        }
        g.disableScissor();
        renderScrollBar(g, x + w - 2, y, h, names.size(), saveScroll);
    }

    private void renderMiniButton(GuiGraphicsExtractor g, int mouseX, int mouseY, int x, int y, int w, String text, int border) {
        roundedFrame(g, x, y, w, 18, PANEL, border);
        centeredShadow(g, fitText(text, w - 8), x + w / 2, y + 5, TEXT);
    }

    private void renderConfig(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        int x = outer() + 12;
        int y = bodyTop() + 42;
        int w = Math.min(300, usableWidth() - 24);
        KeyMapping key = KuudraAppearanceClient.openMenuKey();
        String label = listeningForKey ? "Press a key..." : "Open menu: " + key.getTranslatedKeyMessage().getString();
        renderButton(g, mouseX, mouseY, x, y, w, 24, label, PANEL, listeningForKey ? SOURCE_ACCENT : PANEL_BORDER, TEXT);
        renderButton(g, mouseX, mouseY, x, y + 34, w, 24, "Reset key to default", PANEL, PANEL_BORDER, TEXT);
        g.text(this.font, uiText("/kba also opens this menu"), x, y + 70, MUTED, true);
        if (listeningForKey) g.text(this.font, uiText("Press any keyboard key. Esc cancels."), x, y + 88, SOURCE_ACCENT, true);
    }

    private void renderToast(GuiGraphicsExtractor g) {
        if (System.currentTimeMillis() >= toastUntil || toastMessage.isBlank()) return;
        int w = this.font.width(uiText(toastMessage)) + 20;
        int x = windowX() + windowWidth() / 2 - w / 2;
        int y = bodyTop() + 8;
        roundedFrame(g, x, y, w, 22, 0xEE17301F, SUCCESS);
        centeredShadow(g, toastMessage, windowX() + windowWidth() / 2, y + 7, SUCCESS);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        double amount = -scrollY * ROW_H * 2.0;
        if (tab == Tab.EDITOR) {
            int x = outer() + 12, y = editorListY(), w = editorLeftWidth() - 24, h = editorListHeight();
            if (inside(mouseX, mouseY, x, y, w, h)) {
                editorScroll = clampScroll(editorScroll + amount, filteredBlocks(search == null ? searchText : search.getValue()).size(), h);
                return true;
            }
        } else if (tab == Tab.CHANGED) {
            changedScroll = clampScroll(changedScroll + amount, sortedRules().size(), genericListHeight());
            return true;
        } else if (tab == Tab.KUUDRA_BLOCKS) {
            kuudraScroll = clampScroll(kuudraScroll + amount, availableKuudraBlocks().size(), genericListHeight());
            return true;
        } else if (tab == Tab.SAVES) {
            saveScroll = clampScroll(saveScroll + amount, saveNames.size(), savesListHeight());
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == 0) {
            double mx = event.x(), my = event.y();
            Tab clickedTab = tabAt(mx, my);
            if (clickedTab != null) { setTab(clickedTab); return true; }

            if (tab == Tab.EDITOR) {
                int leftX = outer(), leftW = editorLeftWidth();
                int toggleY = editorToggleY();
                int toggleX = leftX + 12;
                int toggleW = editorToggleWidth();
                if (inside(mx, my, toggleX, toggleY, toggleW, 22)) { listSetsReplacement = false; return true; }
                if (inside(mx, my, toggleX + toggleW + 6, toggleY, toggleW, 22)) { listSetsReplacement = true; return true; }

                int x = outer() + 12, y = editorListY(), w = editorLeftWidth() - 24, h = editorListHeight();
                if (inside(mx, my, x, y, w, h)) {
                    List<String> ids = filteredBlocks(search == null ? searchText : search.getValue());
                    int index = (int) ((my - y + editorScroll) / ROW_H);
                    if (index >= 0 && index < ids.size()) {
                        String id = ids.get(index);
                        if (listSetsReplacement) {
                            editorReplacementText = id;
                            if (replacement != null) replacement.setValue(id);
                        } else {
                            editorSourceText = id;
                            if (source != null) source.setValue(id);
                        }
                        status = "Selected " + BlockCatalog.displayName(id) + (listSetsReplacement ? " as appearance" : " as source");
                        return true;
                    }
                }

                int rightX = editorRightX(), rightW = editorRightWidth();
                int buttonY = editorButtonY();
                if (inside(mx, my, rightX + 12, buttonY, rightW - 24, 22)) { apply(); return true; }
                int half = (rightW - 30) / 2;
                if (inside(mx, my, rightX + 12, buttonY + 26, half, 22)) { reset(); return true; }
                if (inside(mx, my, rightX + 18 + half, buttonY + 26, half, 22)) { resetAll(); return true; }
            } else if (tab == Tab.CHANGED) {
                List<Map.Entry<String, BlockAppearanceConfig.Rule>> rules = sortedRules();
                int x = outer() + 12, y = genericListY(), w = usableWidth() - 24, h = genericListHeight();
                if (inside(mx, my, x, y, w, h)) {
                    int index = (int) ((my - y + changedScroll) / ROW_H);
                    if (index >= 0 && index < rules.size()) {
                        var entry = rules.get(index);
                        int rowY = y + rowYOffset(changedScroll) + (index - firstVisibleRow(changedScroll)) * ROW_H;
                        int removeW = 58, removeX = x + w - removeW - 6;
                        if (inside(mx, my, removeX, rowY + 1, removeW, 18)) {
                            BlockAppearanceConfig.remove(entry.getKey());
                            status = "Removed " + BlockCatalog.displayName(entry.getKey());
                            refreshWorld();
                            init();
                            return true;
                        }
                        openEditorForRule(entry.getKey(), entry.getValue());
                        return true;
                    }
                }
            } else if (tab == Tab.KUUDRA_BLOCKS) {
                List<String> blocks = availableKuudraBlocks();
                int x = outer() + 12, y = genericListY(), w = usableWidth() - 24, h = genericListHeight();
                if (inside(mx, my, x, y, w, h)) {
                    int index = (int) ((my - y + kuudraScroll) / ROW_H);
                    if (index >= 0 && index < blocks.size()) { openEditorForSource(blocks.get(index)); return true; }
                }
                int clearW = 128;
                if (inside(mx, my, windowRight() - 16 - clearW - 12, bodyTop() + 10, clearW, 20)) {
                    BlockAppearanceManager.clearObservedKuudraBlocks();
                    kuudraScroll = 0;
                    status = "Recorded Kuudra block list cleared";
                    init();
                    return true;
                }
            } else if (tab == Tab.PRESETS) {
                int x = outer() + 12, y = bodyTop() + 42, w = usableWidth() - 24, yy = y;
                for (PresetManager.Preset preset : PresetManager.builtIns()) {
                    int bx = x + w - 66;
                    if (inside(mx, my, bx, yy + 13, 54, 22)) { applyPreset(preset); return true; }
                    yy += 56;
                }
            } else if (tab == Tab.SAVES) {
                int x = outer() + 12, w = usableWidth() - 24;
                int saveButtonX = savesButtonX();
                if (inside(mx, my, saveButtonX, bodyTop() + 36, 108, 22)) { saveCurrent(); return true; }
                if (inside(mx, my, saveButtonX + 116, bodyTop() + 36, 104, 22)) { importSaves(); return true; }

                List<String> names = saveNames;
                int y = savesListY(), h = savesListHeight();
                if (inside(mx, my, x, y, w, h)) {
                    int index = (int) ((my - y + saveScroll) / ROW_H);
                    if (index >= 0 && index < names.size()) {
                        String name = names.get(index);
                        int rowY = y + rowYOffset(saveScroll) + (index - firstVisibleRow(saveScroll)) * ROW_H;
                        int deleteX = x + w - 54, renameX = deleteX - 62, exportX = renameX - 60, loadX = exportX - 50;
                        if (inside(mx, my, loadX, rowY + 1, 44, 18)) { loadSave(name); return true; }
                        if (inside(mx, my, exportX, rowY + 1, 54, 18)) { exportSave(name); return true; }
                        if (inside(mx, my, renameX, rowY + 1, 56, 18)) { renameSave(name); return true; }
                        if (inside(mx, my, deleteX, rowY + 1, 48, 18)) { deleteSave(name); return true; }
                    }
                }
            } else if (tab == Tab.CONFIG) {
                int x = outer() + 12, y = bodyTop() + 42, w = Math.min(300, usableWidth() - 24);
                if (inside(mx, my, x, y, w, 24)) {
                    listeningForKey = true;
                    return true;
                }
                if (inside(mx, my, x, y + 34, w, 24)) {
                    KeyMapping key = KuudraAppearanceClient.openMenuKey();
                    key.setKey(key.getDefaultKey());
                    KeyMapping.resetMapping();
                    minecraft.options.save();
                    listeningForKey = false;
                    status = "Menu key reset to default";
                    return true;
                }
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (tab == Tab.CONFIG && listeningForKey) {
            if (event.key() == InputConstants.KEY_ESCAPE) {
                listeningForKey = false;
                return true;
            }
            KeyMapping key = KuudraAppearanceClient.openMenuKey();
            key.setKey(InputConstants.getKey(event));
            KeyMapping.resetMapping();
            minecraft.options.save();
            listeningForKey = false;
            status = "Menu key updated";
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        // Background and panel chrome first, then vanilla text fields/widgets, then KBA foreground.
        graphics.fill(0, 0, this.width, this.height, 0xB0000000);
        renderHeaderAndTabs(graphics, mouseX, mouseY);
        if (tab == Tab.EDITOR) renderEditorBackground(graphics);
        else renderGenericPanel(graphics);

        super.extractRenderState(graphics, mouseX, mouseY, delta);

        if (tab == Tab.EDITOR) {
            renderEditorForeground(graphics, mouseX, mouseY);
        } else if (tab == Tab.CHANGED) {
            graphics.text(this.font, uiText("CHANGED MAPPINGS  (" + BlockAppearanceConfig.rules().size() + ")"),
                    outer() + 12, bodyTop() + 14, TEXT, true);
            renderChangedList(graphics, mouseX, mouseY);
        } else if (tab == Tab.KUUDRA_BLOCKS) {
            String detail = KuudraDetector.isInKuudra()
                    ? "Blocks learned from the current Kuudra arena. Changed blocks are hidden."
                    : "Enter Kuudra once to populate this list.";
            graphics.text(this.font, uiText(fitText(detail, usableWidth() - 166)),
                    outer() + 12, bodyTop() + 15, MUTED, false);
            int clearW = 128;
            renderButton(graphics, mouseX, mouseY, windowRight() - 16 - clearW - 12, bodyTop() + 10, clearW, 20, "Clear recorded list", PANEL, PANEL_BORDER, TEXT);
            renderKuudraList(graphics, mouseX, mouseY);
        } else if (tab == Tab.PRESETS) {
            graphics.text(this.font, uiText("BUILT-IN PRESETS"), outer() + 12, bodyTop() + 14, TEXT, true);
            renderPresets(graphics, mouseX, mouseY);
        } else if (tab == Tab.SAVES) {
            graphics.text(this.font, uiText("YOUR SAVES"), outer() + 12, bodyTop() + 14, TEXT, true);
            renderSaves(graphics, mouseX, mouseY);
        } else if (tab == Tab.CONFIG) {
            graphics.text(this.font, uiText("SETTINGS"), outer() + 12, bodyTop() + 14, TEXT, true);
            renderConfig(graphics, mouseX, mouseY);
        }

        renderToast(graphics);
        renderFooter(graphics);
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(parent);
    }
}
