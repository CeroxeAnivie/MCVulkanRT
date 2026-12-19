package top.ceroxe.mcvulkanrt.ui.visual;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import top.ceroxe.mcvulkanrt.internal.ui.pane.core.Rect;
import top.ceroxe.mcvulkanrt.internal.ui.pane.core.layout.Flex;
import top.ceroxe.mcvulkanrt.internal.ui.pane.core.layout.FlexLayout;
import top.ceroxe.mcvulkanrt.ui.UiTheme;

/**
 * Flat, minimal graphics settings view: dark glass panels, hairline borders, shadow-free text and a
 * single cool gradient accent. The preview window is a real cut-out of whatever the screen draws
 * behind the view; nothing is painted over it except its frame and two small tags.
 *
 * <p>The view owns no settings state. It reads {@link SettingRow} values, reports edits through
 * {@link SettingRow#set(int)} / {@link SettingRow#reset()} and forwards menu commands as element ids
 * ({@code apply}, {@code undo}, {@code reset}, {@code resetAll}, {@code vanilla}, {@code done}) to the
 * action consumer, which resolves them through the PML.
 *
 * <p>Layout is rebuilt into a display list on every render and on every input event, so the hit
 * rectangles used for clicks and reported by {@link #bounds(String)} are exactly the ones drawn. The
 * row order and the search filter are cached and only recomputed when the row list, the page or the
 * query changes; colours and sizes are read from the stylesheet on each rebuild, which makes hot
 * reload free.
 *
 * <p>Three layouts, picked from the logical screen size:
 * <ul>
 *   <li>wide (at least 640x300): title block, live preview and option info on the left, console right;
 *   <li>compact (left column of at least 120 px): small preview when it fits, then the stacked info;
 *   <li>narrow: console only, with a floating info card for the hovered or keyboard-focused row.
 * </ul>
 */
public final class McvSettingsView {
    private static final int CANVAS_W = 640, CANVAS_H = 400;
    private static final int LEFT_W = 292, CONSOLE_W = 324, CONSOLE_MIN = 280, LEFT_MIN = 120;
    private static final int MARGIN = 8;
    /** Minimum height of the stacked info card: title, pills, reason, five description lines and the facts. */
    private static final int INFO_MIN = 140;
    private static final int WHITE = 0xFFFFFFFF, TEXT2 = 0xFFA3ADB8, TEXT3 = 0xFF7C8794;
    /** Arrow of a stepper that cannot move further in that direction. */
    private static final int FAINT = 0x30FFFFFF;
    private static final int ACCENT_A = 0xFF4FE3FF, ACCENT_B = 0xFF6C8CFF, ACCENT_C = 0xFFA47BFF;
    private static final int ROW = 0, SECTION = 1, HERO = 2;
    private static final int MAX_QUERY = 32;
    private static final String CLOSING = "。，、；：！？）】》」』…·%";
    private static final String OPENING = "（【《「『";
    private static final String[] BUTTONS = {"apply", "undo", "reset", "vanilla", "done"};

    private static final String[] SEARCH = {".##..", "#..#.", "#..#.", ".##..", "...#."};
    private static final String[] LOCK = {".###.", "#...#", "#####", "##.##", "#####", "#####"};
    private static final String[] CHEVRON_LEFT = {"..#", ".#.", "#..", ".#.", "..#"};
    private static final String[] CHEVRON_RIGHT = {"#..", ".#.", "..#", ".#.", "#.."};
    private static final String[] BANG = {".#.", ".#.", ".#.", "...", ".#."};
    private static final String[] CHECK = {"....#", "...#.", "#.#..", ".#..."};
    private static final String[] SPLIT = {"#.#", "#.#", "#.#", "#.#", "#.#"};
    private static final String[] PLUS = {"..#..", "..#..", "#####", "..#..", "..#.."};
    private static final int CHIP_H = 12;

    private final UiTheme theme;
    private final Consumer<String> actions;
    private final Font font = Minecraft.getInstance().font;
    private final List<Op> ops = new ArrayList<>();
    private final List<Hit> hits = new ArrayList<>();
    private final Map<String, Rect> regions = new LinkedHashMap<>();
    private final Map<String, int[]> sliders = new HashMap<>();

    private List<SettingRow> rows = List.of();
    private int page;
    private int scroll;
    private String focusId;
    private String query = "";
    private boolean searchFocused;
    private boolean altHeld;
    private boolean peekHeld;
    private boolean dragging;
    private String dragRow;
    private Component hostMessage;
    private Notice hostKind = Notice.INFO;
    private Component notice;
    private int noticeTicks;
    private int keyboardTicks;
    private boolean compareHeld;
    private boolean compareKey;
    private boolean previewActive = true;
    private boolean windowFocused = true;
    private boolean expanded;
    private String expandedId;
    private String shownId;
    private SettingRow infoRow;
    private SettingRow tipRow;
    private Rect tipAnchor;
    private Rect infoRect = new Rect(0, 0, 0, 0);
    private Rect tipRect = new Rect(0, 0, 0, 0);
    private Rect consoleRect = new Rect(0, 0, 0, 0);
    private boolean messageExpanded;
    private String expandedMessage = "";
    private Rect listView = new Rect(0, 0, 0, 0);
    private int contentHeight;

    private int hoverX, hoverY;
    private SettingRow hoverRow;
    private Rect hoverRect;
    private Rect focusRect;

    private List<SettingRow> cacheRows;
    private int cachePage = -1;
    private String cacheQuery = "";
    private List<Entry> cacheEntries = List.of();
    private Map<String, SettingRow> byId = Map.of();
    private boolean pendingDirty = true;
    private int pendingCache;

    public McvSettingsView(UiTheme theme, List<SettingRow> rows, Consumer<String> actions) {
        this.theme = theme;
        this.actions = actions;
        this.rows = List.copyOf(rows);
    }

    // ------------------------------------------------------------------ api --

    /** Swaps the row list (hot reload) while keeping page, focus, scroll and search state. */
    public void setRows(List<SettingRow> updated) {
        rows = List.copyOf(updated);
        infoRow = null;
        tipRow = null;
        expanded = false;
        messageExpanded = false;
        invalidatePending();
    }

    /**
     * Marks the "unapplied edits" count stale. The view invalidates it itself for every edit it makes
     * and for every menu action; call this when row values change outside the view (for example the
     * host applying or discarding drafts).
     */
    public void invalidatePending() {
        pendingDirty = true;
    }

    public void render(GuiGraphicsExtractor g, int width, int height, int mouseX, int mouseY) {
        releaseStaleHolds();
        build(width, height, mouseX, mouseY);
        if (peeking() || comparing()) return;
        for (Op op : ops) draw(g, op);
    }

    /**
     * Drops a key hold whose key is no longer physically down, and every hold when the window has just
     * lost focus, so a preview or compare never sticks after the release happened outside the game.
     * Focus is compared with the previous frame, so a window that never had focus is left alone.
     */
    private void releaseStaleHolds() {
        var window = Minecraft.getInstance().getWindow();
        boolean focused = GLFW.glfwGetWindowAttrib(window.handle(), GLFW.GLFW_FOCUSED) != GLFW.GLFW_FALSE;
        if (windowFocused && !focused) {
            peekHeld = false;
            compareHeld = false;
            altHeld = false;
            compareKey = false;
        }
        windowFocused = focused;
        if (altHeld && !altDown()) altHeld = false;
        if (compareKey && !InputConstants.isKeyDown(window, GLFW.GLFW_KEY_C)) compareKey = false;
    }

    public boolean mouseClicked(double x, double y, int button) {
        if (peekHeld || compareHeld) {
            // a hold whose release never arrived (the button came up outside the window): this click ends it
            peekHeld = false;
            compareHeld = false;
            return true;
        }
        if (button != 0 || peeking() || comparing()) return false;
        build(guiWidth(), guiHeight(), (int) x, (int) y);
        for (int i = hits.size() - 1; i >= 0; i--) {
            Hit hit = hits.get(i);
            if (hit.rect.contains(x, y)) {
                hit.click.run(x, y);
                return true;
            }
        }
        searchFocused = false;
        return false;
    }

    public boolean mouseDragged(double x, double y, int button) {
        if (!dragging || button != 0) return false;
        build(guiWidth(), guiHeight(), (int) x, (int) y);
        var geometry = sliders.get(dragRow);
        var row = row(dragRow);
        if (geometry == null || row == null || !row.enabled()) {
            dragging = false;
            return true;
        }
        slide(row, geometry[0], geometry[1], x);
        return true;
    }

    public boolean mouseReleased(double x, double y, int button) {
        boolean consumed = peekHeld || compareHeld || dragging;
        peekHeld = false;
        compareHeld = false;
        dragging = false;
        return consumed;
    }

    public boolean mouseScrolled(double x, double y, double vertical) {
        build(guiWidth(), guiHeight(), (int) x, (int) y);
        if (vertical == 0 || !listView.contains(x, y)) return false;
        int before = scroll;
        scroll -= (int) Math.signum(vertical) * size(".row", "height", 22);
        clampScroll();
        return scroll != before;
    }

    public boolean keyPressed(int key, int scancode, int modifiers) {
        boolean shift = (modifiers & GLFW.GLFW_MOD_SHIFT) != 0;
        if (key == GLFW.GLFW_KEY_LEFT_ALT || key == GLFW.GLFW_KEY_RIGHT_ALT) {
            altHeld = true;
            return true;
        }
        if (key == GLFW.GLFW_KEY_C && !searchFocused && previewActive) {
            compareKey = true;
            return true;
        }
        if (key == GLFW.GLFW_KEY_H && !searchFocused) {
            if (shownId != null) toggle(shownId);
            return true;
        }
        if (key == GLFW.GLFW_KEY_TAB) {
            searchFocused = false;
            cyclePage(shift ? -1 : 1);
            return true;
        }
        if (searchFocused) {
            switch (key) {
                case GLFW.GLFW_KEY_BACKSPACE -> {
                    if (!query.isEmpty()) {
                        query = query.substring(0, query.length() - 1);
                        resetView();
                    }
                    return true;
                }
                case GLFW.GLFW_KEY_ESCAPE -> {
                    searchFocused = false;
                    query = "";
                    resetView();
                    return true;
                }
                case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                    searchFocused = false;
                    return true;
                }
                case GLFW.GLFW_KEY_UP -> {
                    moveFocus(-1);
                    return true;
                }
                case GLFW.GLFW_KEY_DOWN -> {
                    moveFocus(1);
                    return true;
                }
                default -> {
                    return false;
                }
            }
        }
        if ((modifiers & GLFW.GLFW_MOD_CONTROL) != 0 && key == GLFW.GLFW_KEY_F) {
            searchFocused = true;
            return true;
        }
        switch (key) {
            case GLFW.GLFW_KEY_UP -> {
                moveFocus(-1);
                return true;
            }
            case GLFW.GLFW_KEY_DOWN -> {
                moveFocus(1);
                return true;
            }
            case GLFW.GLFW_KEY_LEFT -> {
                adjust(-1);
                return true;
            }
            case GLFW.GLFW_KEY_RIGHT -> {
                adjust(1);
                return true;
            }
            case GLFW.GLFW_KEY_PAGE_UP -> {
                setPage(page - 1);
                return true;
            }
            case GLFW.GLFW_KEY_PAGE_DOWN -> {
                setPage(page + 1);
                return true;
            }
            case GLFW.GLFW_KEY_R -> {
                resetFocused();
                return true;
            }
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER, GLFW.GLFW_KEY_SPACE -> {
                activate();
                return true;
            }
            case GLFW.GLFW_KEY_ESCAPE -> {
                if (query.isEmpty()) return false;
                query = "";
                resetView();
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    public boolean keyReleased(int key, int scancode, int modifiers) {
        if (key == GLFW.GLFW_KEY_C) {
            boolean consumed = compareKey;
            compareKey = false;
            return consumed;
        }
        if (key != GLFW.GLFW_KEY_LEFT_ALT && key != GLFW.GLFW_KEY_RIGHT_ALT) return false;
        boolean consumed = altHeld;
        altHeld = false;
        return consumed;
    }

    public boolean charTyped(char c, int modifiers) {
        if (!searchFocused || c < ' ' || c == 127) return false;
        if (query.length() < MAX_QUERY) {
            query += c;
            resetView();
        }
        return true;
    }

    public void tick() {
        if (noticeTicks > 0 && --noticeTicks == 0) notice = null;
        if (keyboardTicks > 0) keyboardTicks--;
    }

    /** Severity of the footer status line; it picks the colour and the leading mark. */
    public enum Notice {
        INFO, SUCCESS, WARNING, ERROR
    }

    /** Persistent status line from the host (restart notice, save failure). {@code null} clears it. */
    public void message(Component text) {
        message(text, Notice.INFO);
    }

    /** Same as {@link #message(Component)} but picks the error colour. */
    public void message(Component text, boolean error) {
        message(text, error ? Notice.ERROR : Notice.INFO);
    }

    /** Same as {@link #message(Component)}; {@code SUCCESS} is for save feedback, {@code WARNING} for hints that need attention. */
    public void message(Component text, Notice kind) {
        hostMessage = text;
        hostKind = kind == null ? Notice.INFO : kind;
    }

    public String focusedId() {
        return focusId;
    }

    public String searchQuery() {
        return query;
    }

    public boolean peeking() {
        return altHeld || peekHeld;
    }

    /**
     * {@code true} while the player holds the compare control (the "对比原画" button or the C key):
     * the interface is hidden and the host should show the original image. Holding "按住查看" or Alt
     * instead is {@link #peeking()}, which hides the interface and shows the new image.
     */
    public boolean comparing() {
        return previewActive && (compareHeld || compareKey);
    }

    /** {@code true} while a slider is being dragged, so the host can keep its preview in step. */
    public boolean dragging() {
        return dragging;
    }

    /**
     * Tells the view whether the original image can be compared against. When it cannot, only the
     * compare control (the "对比原画" button and the C key) is hidden and {@link #comparing()} stays
     * {@code false}; the preview window, "按住查看" and Alt are untouched and nothing moves, so the
     * layout is the same before and after.
     */
    public void previewActive(boolean active) {
        previewActive = active;
        if (!active) {
            compareHeld = false;
            compareKey = false;
        }
    }

    public int pageIndex() {
        return page;
    }

    public void setPage(int index) {
        var pages = theme.pages();
        if (pages.isEmpty()) return;
        page = Math.clamp(index, 0, pages.size() - 1);
        query = "";
        searchFocused = false;
        focusId = null;
        scroll = 0;
    }

    public void setPage(String id) {
        int index = theme.pages().indexOf(id);
        if (index >= 0) setPage(index);
    }

    /**
     * Rectangle {@code {x, y, w, h}} in GUI-scaled pixels of a visible element, or {@code null} when it
     * is not on screen. Ids: menu buttons ({@code apply}, {@code undo}, {@code reset}, {@code vanilla},
     * {@code done}, {@code resetAll}, {@code language}), page ids for tabs, setting ids for row controls,
     * {@code peek}, {@code compare}, {@code search}, {@code preview}, {@code info}, {@code list},
     * {@code console}, {@code tip} and {@code reset:<setting id>} for the per-row reset label. These are
     * the rectangles click handling uses.
     */
    public int[] bounds(String id) {
        build(guiWidth(), guiHeight(), Integer.MIN_VALUE, Integer.MIN_VALUE);
        Rect rect = regions.get(id);
        return rect == null ? null : new int[] {rect.x(), rect.y(), rect.w(), rect.h()};
    }

    // ------------------------------------------------------------- display list --

    private sealed interface Op {
    }

    private record Fill(Rect r, int argb) implements Op {
    }

    private record Frame(Rect r, int argb) implements Op {
    }

    private record Band(Rect r, int a, int b, int c) implements Op {
    }

    private record Fall(Rect r, int top, int bottom) implements Op {
    }

    private record Text(int x, int y, Component text, int argb, int scale) implements Op {
    }

    private record Icon(int x, int y, String[] map, char[] keys, int[] colors) implements Op {
    }

    private record Clip(Rect r) implements Op {
    }

    private record Unclip() implements Op {
    }

    private record Hit(Rect rect, String region, Click click) implements Op {
    }

    private record Entry(int kind, SettingRow row, String category, String group, boolean search) {
    }

    @FunctionalInterface
    private interface Click {
        void run(double x, double y);
    }

    private void draw(GuiGraphicsExtractor g, Op op) {
        switch (op) {
            case Fill f -> {
                if (f.r.w() > 0 && f.r.h() > 0) g.fill(f.r.x(), f.r.y(), f.r.right(), f.r.bottom(), f.argb);
            }
            case Frame f -> {
                if (f.r.w() > 0 && f.r.h() > 0) {
                    g.fill(f.r.x(), f.r.y(), f.r.right(), f.r.y() + 1, f.argb);
                    g.fill(f.r.x(), f.r.bottom() - 1, f.r.right(), f.r.bottom(), f.argb);
                    g.fill(f.r.x(), f.r.y() + 1, f.r.x() + 1, f.r.bottom() - 1, f.argb);
                    g.fill(f.r.right() - 1, f.r.y() + 1, f.r.right(), f.r.bottom() - 1, f.argb);
                }
            }
            case Band b -> {
                int bands = Math.clamp(b.r.w() / 4, 1, 8);
                for (int i = 0; i < bands; i++) {
                    int x0 = b.r.x() + b.r.w() * i / bands;
                    int x1 = b.r.x() + b.r.w() * (i + 1) / bands;
                    g.fill(x0, b.r.y(), x1, b.r.bottom(), blend(b.a, b.b, b.c, (i + 0.5) / bands));
                }
            }
            case Fall f -> g.fillGradient(f.r.x(), f.r.y(), f.r.right(), f.r.bottom(), f.top, f.bottom);
            case Text t -> {
                if (t.scale == 1) {
                    g.text(font, t.text, t.x, t.y, t.argb, false);
                } else {
                    g.pose().pushMatrix();
                    g.pose().translate(t.x, t.y);
                    g.pose().scale(t.scale, t.scale);
                    g.text(font, t.text, 0, 0, t.argb, false);
                    g.pose().popMatrix();
                }
            }
            case Icon i -> {
                for (int py = 0; py < i.map.length; py++) {
                    String line = i.map[py];
                    for (int px = 0; px < line.length(); px++) {
                        char ch = line.charAt(px);
                        if (ch == '.') continue;
                        for (int k = 0; k < i.keys.length; k++) {
                            if (i.keys[k] == ch) {
                                g.fill(i.x + px, i.y + py, i.x + px + 1, i.y + py + 1, i.colors[k]);
                                break;
                            }
                        }
                    }
                }
            }
            case Clip c -> g.enableScissor(c.r.x(), c.r.y(), c.r.right(), c.r.bottom());
            case Unclip ignored -> g.disableScissor();
            case Hit ignored -> {
            }
        }
    }

    // ----------------------------------------------------------------- build --

    private void build(int width, int height, int mouseX, int mouseY) {
        ops.clear();
        hits.clear();
        regions.clear();
        sliders.clear();
        hoverX = mouseX;
        hoverY = mouseY;
        hoverRow = null;
        hoverRect = null;
        focusRect = null;
        var pages = theme.pages();
        if (page >= pages.size()) page = Math.max(0, pages.size() - 1);

        boolean wide = width >= CANVAS_W && height >= 300;
        int consoleW = wide ? CONSOLE_W : Math.clamp(width - 3 * MARGIN - LEFT_MIN, CONSOLE_MIN, CONSOLE_W);
        int leftW = wide ? LEFT_W : width - 3 * MARGIN - consoleW;
        boolean left = leftW >= LEFT_MIN && height >= 200;
        if (!left) {
            consoleW = Math.min(CONSOLE_W, Math.max(160, width - 2 * MARGIN));
            leftW = 0;
        }
        int consoleH = Math.min(CANVAS_H, Math.max(120, height - 2 * MARGIN));
        int ox = wide ? (width - CANVAS_W) / 2 : 0;
        int oy = Math.max(0, (height - consoleH - 2 * MARGIN) / 2);
        Rect console = new Rect(left ? ox + 2 * MARGIN + leftW : (width - consoleW) / 2, oy + MARGIN, consoleW, consoleH);
        consoleRect = console;

        Rect hole = null;
        Rect info = null;
        if (left) {
            int x = ox + MARGIN, y = console.y(), bottom = console.bottom();
            int infoH = size(".info", "height", 104);
            if (wide) {
                int titleH = size(".brand", "height", 32);
                int previewH = Math.clamp(size(".preview", "height", 200), 60,
                        Math.max(60, bottom - y - titleH - MARGIN - infoH));
                hole = new Rect(x, y + titleH, leftW, previewH);
                info = new Rect(x, hole.bottom() + MARGIN, leftW, infoH);
            } else {
                int top = y;
                int previewH = Math.clamp(bottom - y - INFO_MIN - 6, 0, 220);
                if (previewH >= 70) {
                    hole = new Rect(x, top, leftW, previewH);
                    top = hole.bottom() + 6;
                }
                info = new Rect(x, top, leftW, Math.max(60, bottom - top));
            }
        }
        buildDim(width, height, hole);
        if (left) {
            if (wide) buildTitle(ox + MARGIN, console.y(), leftW);
            if (hole != null) buildPreview(hole);
        }
        buildConsole(console, pages, mouseX, mouseY);
        if (left) buildInfo(info);
        else buildTip(console);
    }

    private void buildDim(int width, int height, Rect hole) {
        int color = col(".screen", "bg", 0x8C000000);
        if (hole == null) {
            ops.add(new Fill(new Rect(0, 0, width, height), color));
            return;
        }
        ops.add(new Fill(new Rect(0, 0, width, hole.y()), color));
        ops.add(new Fill(new Rect(0, hole.bottom(), width, height - hole.bottom()), color));
        ops.add(new Fill(new Rect(0, hole.y(), hole.x(), hole.h()), color));
        ops.add(new Fill(new Rect(hole.right(), hole.y(), width - hole.right(), hole.h()), color));
    }

    /** Title block of the wide layout: screen name, version and the number of unapplied edits. */
    private void buildTitle(int x, int y, int width) {
        String screen = theme.text("brandScreen");
        ops.add(new Text(x, y + 2, Component.literal(screen), text1(), 2));
        int tx = x + font.width(screen) * 2 + 8;
        String version = theme.text("brandVersion");
        if (tx + font.width(version) <= x + width) {
            ops.add(new Text(tx, y + 10, Component.literal(version), text3(), 1));
        }
        int pending = pending();
        if (pending > 0) {
            ops.add(new Fill(new Rect(x + 2, y + 25, 3, 3), amber()));
            ops.add(new Text(x + 10, y + 22, Component.literal(pending + " " + theme.text("pendingSuffix")), amber(), 1));
        }
    }

    private void buildPreview(Rect r) {
        ops.add(new Frame(r, col(".preview", "border-color", 0x40FFFFFF)));
        regions.put("preview", r);
        if (r.w() >= 180) {
            String tag = theme.text("previewTag");
            int tw = font.width(tag);
            ops.add(new Fill(new Rect(r.x() + 6, r.y() + 6, tw + 8, 12), col(".preview", "bg", 0x98000000)));
            ops.add(new Text(r.x() + 10, r.y() + 8, Component.literal(tag), text1(), 1));
        }
        if (r.h() < 40) return;
        String hold = theme.text("peek");
        String key = theme.text("peekKey");
        String compare = theme.text("compare");
        // the hold button leads with the key name (Alt) instead of an icon, so it needs a little more room
        int peekW = font.width(key) + 4 + font.width(hold) + 8;
        int compareFull = font.width(compare) + 16, compareTight = font.width(compare) + 8;
        if (previewActive && r.w() >= peekW + compareFull + 12) {
            holdButton(new Rect(r.x() + 4, r.bottom() - 18, compareFull, 12), SPLIT, null, compare, true);
        } else if (previewActive && r.w() >= peekW + compareTight + 6) {
            // a narrow window: the compare button keeps its text and click area and drops only its mark
            holdButton(new Rect(r.x() + 4, r.bottom() - 18, compareTight, 12), null, null, compare, true);
        }
        if (r.w() >= peekW + 8) {
            holdButton(new Rect(r.right() - peekW - 4, r.bottom() - 18, peekW, 12), null, key, hold, false);
        }
    }

    /**
     * One of the two hold buttons in the preview window: pressed means held, released restores the
     * interface. A button leads with either a small icon or a key name.
     */
    private void holdButton(Rect b, String[] icon, String prefix, String label, boolean compare) {
        ops.add(new Fill(b, col("#peek", "bg", 0xA8000000)));
        ops.add(new Frame(b, col("#peek", "border-color", 0x38FFFFFF)));
        int px = b.x() + 4;
        if (icon != null) {
            ops.add(new Icon(px, b.y() + (b.h() - icon.length) / 2, icon, new char[] {'#'}, new int[] {text2()}));
            px += icon[0].length() + 4;
        } else if (prefix != null) {
            ops.add(new Text(px, b.y() + 2, Component.literal(prefix), text2(), 1));
            px += font.width(prefix) + 4;
        }
        ops.add(new Text(px, b.y() + 2, Component.literal(label), text1(), 1));
        hit(b, compare ? "compare" : "peek", (x, y) -> {
            if (compare) compareHeld = true;
            else peekHeld = true;
        });
    }

    private void buildInfo(Rect r) {
        boolean overCard = infoRect.w() > 0 && infoRect.contains(hoverX, hoverY);
        SettingRow row = overCard ? infoRow : hoverRow != null ? hoverRow : row(focusId);
        if (row == null) row = infoRow;
        if (row == null) return;
        infoRow = row;
        if (expanded && !row.id().equals(expandedId)) expanded = false;
        shownId = row.id();
        final String rowId = row.id();

        boolean split = r.w() >= 270;
        int pad = 10;
        int descW = split ? 176 : r.w() - pad * 2;
        var description = row.description() == null ? List.<String>of() : wrapPlain(row.description().getString(), descW);
        Component reason = row.enabled() ? null : row.disabledReason();
        var reasonLines = reason == null ? List.<String>of() : wrapPlain(reason.getString(), descW);
        // a long English title is cut to the card (the left half of it in the wide layout), never past it
        String title = fit(row.label().getString(), split ? 178 : r.w() - pad * 2);
        String state = row.changed() ? theme.text("infoStaged") : row.modified() ? theme.text("infoModified") : null;
        int titleEnd = r.x() + pad + font.width(title) + 6;
        boolean stateFits = state != null && titleEnd + font.width(state) <= r.right() - pad;
        int firstX = stateFits ? titleEnd + font.width(state) + 6 : titleEnd;
        int chipH = chips(r.x() + pad, r.y() + 21, descW, row, false, firstX, 13);

        Rect card = r;
        if (expanded) {
            int need = 8 + 13 + chipH + reasonLines.size() * 10 + (reasonLines.isEmpty() ? 0 : 2)
                    + description.size() * 10 + (split ? 8 : 54) + 8;
            int h = Math.max(r.h(), Math.min(need, consoleRect.h()));
            card = new Rect(r.x(), r.bottom() - h, r.w(), h);
        }
        infoRect = card;
        ops.add(new Fill(card, col(".well", "bg", expanded ? 0xF2000000 : 0xD0000000)));
        ops.add(new Frame(card, col(".well", "border-color", 0x1CFFFFFF)));
        regions.put("info", card);
        hit(card, "info", (x, y) -> toggle(rowId));

        int bottom = card.bottom() - 8;
        int y = card.y() + 8;
        ops.add(new Text(card.x() + pad, y, Component.literal(title), text1(), 1));
        int tx = card.x() + pad + font.width(title) + 6;
        if (stateFits) {
            ops.add(new Text(tx, y, Component.literal(state), amber(), 1));
        } else if (row.modified()) {
            ops.add(new Fill(new Rect(card.right() - 13, y + 3, 3, 3), amber()));
        }
        // order of importance: impact and status pills, then why the row is locked, then the prose
        y += 13;
        y += chips(card.x() + pad, y, descW, row, true, tx + (stateFits ? font.width(state) + 6 : 0), 13);
        if (!reasonLines.isEmpty()) {
            int lines = Math.min(reasonLines.size(), Math.max(1, (bottom - y) / 10));
            y += drawLines(card.x() + pad, y, descW, reasonLines, lines, amber()) * 10 + 2;
        }
        int reserve = split ? 0 : 48;
        int descMax = Math.min(Math.max(0, (bottom - reserve - y) / 10), expanded ? 16 : 5);
        int shown = drawLines(card.x() + pad, y, descW, description, descMax, text2());
        y += shown * 10;
        int factsTop = split ? card.y() + 9 : Math.min(y + 6, card.bottom() - 48);
        int splitX = card.x() + 192;
        if (split) {
            ops.add(new Fill(new Rect(splitX, card.y() + 9, 1, card.h() - 18), hairSoft()));
            if (expanded || description.size() > shown) {
                String hint = theme.text(expanded ? "infoCollapse" : "infoExpand");
                if (splitX + 10 + font.width(hint) <= card.right() - pad) {
                    ops.add(new Text(splitX + 10, card.bottom() - 16, Component.literal(hint), text3(), 1));
                }
            }
        }
        int areaX = split ? splitX + 10 : card.x() + pad;
        int areaW = split ? card.right() - splitX - 20 : card.w() - pad * 2;
        int pitch = split ? Math.min(13, (card.h() - 14) / 4) : 11;
        String[] labels = {theme.text("infoValue"), theme.text("infoDefault"), theme.text("infoRange"), theme.text("infoDepends")};
        SettingRow parent = row.parentId() == null ? null : row(row.parentId());
        String[] values = {row.valueText().getString(), row.defaultText().getString(), range(row),
                parent == null ? theme.text("infoNone") : parent.label().getString()};
        int labelW = 0;
        for (String label : labels) labelW = Math.max(labelW, font.width(label));
        var items = new ArrayList<FlexLayout.Item>();
        for (int i = 0; i < labels.length; i++) items.add(new FlexLayout.Item(pitch, areaW, 0));
        var cells = FlexLayout.layout(new Rect(areaX, factsTop, areaW, pitch * labels.length),
                Flex.Direction.COLUMN, Flex.Justify.START, Flex.Align.START, 0, items);
        for (int i = 0; i < labels.length; i++) {
            Rect cell = cells.get(i);
            ops.add(new Text(cell.x(), cell.y(), Component.literal(labels[i]), text3(), 1));
            ops.add(new Text(cell.x() + labelW + 6, cell.y(), Component.literal(fit(values[i], cell.w() - labelW - 6)),
                    i == 0 ? text1() : text2(), 1));
        }
    }

    /**
     * Impact and status pills, in that order. The first one sits beside the title when it fits there
     * on one line; otherwise, and for a pill that does not fit beside the previous one, it starts on
     * the next line. A pill is never cut: text that does not fit wraps inside it. Returns the height
     * used, including the gap below.
     */
    private int chips(int x, int y, int width, SettingRow row, boolean draw, int firstX, int lift) {
        Component[] items = {row.impactText(), row.statusText()};
        if (items[0] == null && items[1] == null) return 0;
        int level = Math.clamp(row.impactLevel(), 0, 3);
        int cx = Math.max(x, Math.min(firstX, x + width)), cy = y, bottom = y, lineW = x + width - cx;
        for (int i = 0; i < items.length; i++) {
            if (items[i] == null) continue;
            String text = items[i].getString();
            int[] size = chipSize(text, Math.max(8, lineW - 8));
            if (size[1] != CHIP_H || cx + size[0] > x + width) {
                cx = x;
                cy = bottom + 2;
                lineW = width;
                size = chipSize(text, Math.max(8, width - 8));
            }
            boolean besideTitle = cx > x && cx == firstX;
            // the performance impact line carries the level colour; the pill frame stays neutral
            int fg = i == 0 ? (level > 0 ? impactColor(level) : text2()) : text1();
            if (draw) chip(cx, besideTitle ? cy - lift : cy, size[0], size[1], text, fg,
                    Math.max(8, lineW - 8), col(".chip", "border-color", 0x2AFFFFFF));
            cx += size[0] + 4;
            bottom = Math.max(bottom, cy + size[1]);
            lineW = x + width - cx;
        }
        return bottom - y + 3;
    }

    private int[] chipSize(String text, int textW) {
        var lines = wrapPlain(text, textW);
        int widest = 0;
        for (String line : lines) widest = Math.max(widest, font.width(line));
        return new int[] {widest + 8, lines.size() * 10 + 2};
    }

    private void chip(int x, int y, int w, int h, String text, int fg, int textW, int border) {
        ops.add(new Fill(new Rect(x, y, w, h), col(".chip", "bg", 0x14FFFFFF)));
        ops.add(new Frame(new Rect(x, y, w, h), border));
        var lines = wrapPlain(text, textW);
        for (int i = 0; i < lines.size(); i++) {
            ops.add(new Text(x + 4, y + 2 + i * 10, Component.literal(lines.get(i)), fg, 1));
        }
    }

    /**
     * Draws at most {@code maxLines} of already wrapped lines. A block that was cut ends with an
     * ellipsis and a small plus, the sign that clicking the card shows the rest.
     */
    private int drawLines(int x, int y, int width, List<String> all, int maxLines, int color) {
        if (maxLines <= 0 || all.isEmpty()) return 0;
        int count = Math.min(all.size(), maxLines);
        String last = all.get(0);
        for (int i = 0; i < count; i++) {
            boolean cut = i == count - 1 && all.size() > count;
            last = cut ? clipped(all.get(i), all.get(count), width - 7) : all.get(i);
            ops.add(new Text(x, y + i * 10, Component.literal(last), color, 1));
        }
        if (all.size() > count) {
            ops.add(new Icon(x + font.width(last) + 3, y + (count - 1) * 10 + 2, PLUS, new char[] {'#'}, new int[] {accent(0)}));
        }
        return count;
    }

    /** Folds or unfolds the full text of the row currently shown in the info card or the floating tip. */
    private void toggle(String id) {
        expanded = !expanded || !id.equals(expandedId);
        expandedId = expanded ? id : null;
    }

    /** Last line of a block that was cut short: drops a word split in half and marks the cut with an ellipsis. */
    private String clipped(String line, String next, int width) {
        String out = line;
        if (!out.isEmpty() && next != null && !next.isEmpty()
                && latin(out.charAt(out.length() - 1)) && latin(next.charAt(0))) {
            int cut = out.lastIndexOf(' ');
            if (cut > 0) out = out.substring(0, cut);
        }
        return fit(out + "…", width);
    }

    /**
     * Wraps plain text by measured width. Closing punctuation never starts a line, opening
     * punctuation never ends one, and Latin words break at a space, so Chinese sentences do not
     * leave a lone full stop on the last line and English words are not cut in half.
     */
    private List<String> wrapPlain(String text, int width) {
        var out = new ArrayList<String>();
        int start = 0;
        while (start < text.length()) {
            int end = start;
            int overflow = 0;
            while (end < text.length()) {
                char c = text.charAt(end);
                if (c == '\n') {
                    end++;
                    break;
                }
                if (end > start && font.width(text.substring(start, end + 1)) > width) {
                    if (CLOSING.indexOf(c) >= 0 && overflow < 2) {
                        overflow++;
                        end++;
                        continue;
                    }
                    if (end - 1 > start && OPENING.indexOf(text.charAt(end - 1)) >= 0) {
                        end--;
                    } else if (latin(text.charAt(end - 1)) && latin(c)) {
                        int space = end - 1;
                        while (space > start && text.charAt(space) != ' ') space--;
                        if (space > start) end = space + 1;
                    }
                    break;
                }
                end++;
            }
            out.add(text.substring(start, end).stripTrailing());
            start = end;
            while (start < text.length() && text.charAt(start) == ' ') start++;
        }
        if (out.size() > 1 && out.getLast().isEmpty()) out.removeLast();
        return out;
    }

    private static boolean latin(char c) {
        return c < 0x2E80 && !Character.isWhitespace(c);
    }

    private String range(SettingRow row) {
        Component text = row.rangeText();
        return text == null ? "" : text.getString();
    }

    private void buildConsole(Rect c, List<String> pages, int mouseX, int mouseY) {
        ops.add(new Fill(c, col(".panel", "bg", 0xDC000000)));
        ops.add(new Frame(c, col(".panel", "border-color", 0x1CFFFFFF)));
        regions.put("console", c);
        int pad = size(".panel", "padding", 12);
        int headH = size(".header", "height", 37);
        int tabH = size(".tab", "height", 20);
        int footH = size(".footer", "height", 44);
        String pageId = pages.isEmpty() ? "" : pages.get(page);

        // header: 2x page title, section subtitle and the search field on the right
        String title = query.isBlank() ? theme.text(pageId) : theme.text("searchResults");
        ops.add(new Text(c.x() + pad, c.y() + 10, Component.literal(title), text1(), 2));
        int subtitleX = c.x() + pad + font.width(title) * 2 + 8;
        int fieldW = size(".field", "width", 96), fieldH = size(".field", "height", 14);
        int langW = size(".language", "width", 26);
        var header = FlexLayout.layout(new Rect(c.x() + pad, c.y() + 12, c.w() - pad * 2, fieldH), Flex.Direction.ROW,
                Flex.Justify.START, Flex.Align.CENTER, 6,
                List.of(new FlexLayout.Item(0, fieldH, 1), new FlexLayout.Item(langW, fieldH, 0),
                        new FlexLayout.Item(fieldW, fieldH, 0)));
        Rect language = header.get(1);
        Rect field = header.get(2);
        String subtitle = subtitle();
        if (!subtitle.isEmpty() && subtitleX + font.width(subtitle) <= language.x() - 6) {
            ops.add(new Text(subtitleX, c.y() + 18, Component.literal(subtitle), text2(), 1));
        }
        String langLabel = theme.text("language");
        boolean langHover = language.contains(mouseX, mouseY);
        ops.add(new Fill(language, langHover ? col(".button:hover", "bg", 0x1AFFFFFF) : col(".button", "bg", 0x0CFFFFFF)));
        ops.add(new Frame(language, langHover ? col(".button:hover", "border-color", 0x40FFFFFF) : col(".button", "border-color", 0x24FFFFFF)));
        ops.add(new Text(language.x() + (language.w() - font.width(langLabel)) / 2, language.y() + (fieldH - 8) / 2,
                Component.literal(langLabel), col(".button", "fg", WHITE), 1));
        hit(language, "language", (x, y) -> {
            searchFocused = false;
            invalidatePending();
            actions.accept("language");
        });
        ops.add(new Fill(field, col(".field", "bg", 0x50000000)));
        ops.add(new Frame(field, searchFocused ? col(".field:focus", "border-color", 0x60FFFFFF) : col(".field", "border-color", 0x2AFFFFFF)));
        ops.add(new Icon(field.x() + 5, field.y() + (fieldH - 5) / 2, SEARCH, new char[] {'#'}, new int[] {text3()}));
        String shown = query.isEmpty() ? theme.text("search") : query;
        ops.add(new Text(field.x() + 14, field.y() + (fieldH - 8) / 2, Component.literal(fit(shown, fieldW - 18)),
                query.isEmpty() ? text3() : text1(), 1));
        hit(field, "search", (x, y) -> searchFocused = true);
        ops.add(new Fill(new Rect(c.x() + 1, c.y() + headH + 1, c.w() - 2, 1), hairSoft()));

        // tabs: text only, the active one carries the gradient underline. Spacing is squeezed before
        // any label is cut, so longer languages keep readable tabs.
        int tabY = c.y() + headH + 3;
        int gap = size(".tab", "gap", 16);
        int tabPad = size(".tab", "padding", 4);
        int avail = c.w() - pad * 2 + tabPad * 2;
        int textTotal = 0;
        for (String id : pages) textTotal += font.width(theme.text(id));
        while (gap > 4 && textTotal + tabPad * 2 * pages.size() + gap * (pages.size() - 1) > avail) gap -= 2;
        while (tabPad > 2 && textTotal + tabPad * 2 * pages.size() + gap * (pages.size() - 1) > avail) tabPad--;
        var widths = new ArrayList<FlexLayout.Item>();
        for (String id : pages) widths.add(new FlexLayout.Item(font.width(theme.text(id)) + tabPad * 2, tabH, 0));
        boolean shared = !pages.isEmpty() && textTotal + tabPad * 2 * pages.size() + gap * (pages.size() - 1) > avail;
        if (shared) {
            widths.clear();
            for (int i = 0; i < pages.size(); i++) widths.add(new FlexLayout.Item(0, tabH, 1));
            gap = 2;
        }
        var tabs = FlexLayout.layout(new Rect(c.x() + pad - tabPad, tabY, avail, tabH), Flex.Direction.ROW,
                Flex.Justify.START, Flex.Align.START, gap, widths);
        for (int i = 0; i < pages.size(); i++) {
            Rect tab = tabs.get(i);
            int inset = shared ? 1 : tabPad;
            String label = fit(theme.text(pages.get(i)), tab.w() - inset * 2);
            boolean active = i == page && query.isBlank();
            boolean hover = tab.contains(mouseX, mouseY);
            int color = active ? col(".tab.active", "fg", WHITE) : hover ? col(".tab:hover", "fg", WHITE) : col(".tab", "fg", TEXT2);
            ops.add(new Text(tab.x() + inset, tabY + 3, Component.literal(label), color, 1));
            if (active) ops.add(new Band(new Rect(tab.x(), tabY + tabH - 5, tab.w(), 2), accent(0), accent(1), accent(2)));
            int index = i;
            hit(new Rect(tab.x(), tabY, tab.w(), tabH), pages.get(i), (x, y) -> setPage(index));
        }
        ops.add(new Fill(new Rect(c.x() + 1, tabY + tabH - 3, c.w() - 2, 1), hairSoft()));

        // list
        int listTop = tabY + tabH + 4;
        int listBottom = c.bottom() - footH - 2;
        Rect view = new Rect(c.x() + 4, listTop, c.w() - 8, Math.max(20, listBottom - listTop));
        buildList(view, mouseX, mouseY);

        // footer
        buildFooter(c, footH, pad, mouseX, mouseY);
        buildMessageCard(c, footH);
    }

    private void buildList(Rect view, int mouseX, int mouseY) {
        listView = view;
        var entries = entries();
        int total = 6;
        for (Entry entry : entries) total += heightOf(entry);
        contentHeight = total;
        clampScroll();
        ensureFocus(entries);
        ops.add(new Clip(view));
        int y = view.y() + 3 - scroll;
        for (Entry entry : entries) {
            int h = heightOf(entry);
            if (y + h > view.y() && y < view.bottom()) {
                Rect rect = new Rect(view.x(), y, view.w() - 4, h);
                if (entry.kind == SECTION) {
                    buildSection(rect, entryTitle(entry));
                } else {
                    boolean focused = entry.row.id().equals(focusId);
                    boolean hover = rect.contains(mouseX, mouseY) && view.contains(mouseX, mouseY);
                    if (hover) {
                        hoverRow = entry.row;
                        hoverRect = rect;
                    }
                    if (focused) focusRect = rect;
                    if (entry.kind == HERO) buildHero(rect, entry.row, hover, view);
                    else buildRow(rect, entry.row, focused, hover, view);
                }
            }
            y += h;
        }
        ops.add(new Unclip());
        regions.put("list", view);
        if (total > view.h()) {
            int thumb = Math.max(20, view.h() * view.h() / total);
            int ty = view.y() + (view.h() - thumb) * scroll / (total - view.h());
            ops.add(new Fill(new Rect(view.right() - 3, ty, 2, thumb), col(".scroll", "bg", 0x30FFFFFF)));
        }
    }

    private void buildSection(Rect r, String title) {
        ops.add(new Text(r.x() + 16, r.y() + 4, Component.literal(title), col(".section", "fg", TEXT2), 1));
        int tx = r.x() + 16 + font.width(title) + 8;
        ops.add(new Fill(new Rect(tx, r.y() + 8, r.right() - 8 - tx, 1), hairSoft()));
    }

    private void buildHero(Rect r, SettingRow row, boolean hover, Rect view) {
        ops.add(new Fill(r, col(".hero", "bg", 0x0AFFFFFF)));
        ops.add(new Frame(r, col(".hero", "border-color", 0x1CFFFFFF)));
        ops.add(new Fall(new Rect(r.x(), r.y(), 2, r.h()), accent(0), accent(2)));
        int tw = size(".hero", "width", 38), th = size(".toggle", "height", 10) + 2;
        Rect track = new Rect(r.right() - tw - 10, r.y() + (r.h() - th) / 2, tw, th);
        boolean on = row.value() > row.min();
        String state = row.valueText().getString();
        int taglineRoom = track.x() - 5 - font.width(state) - 6 - (r.x() + 12);
        ops.add(new Text(r.x() + 12, r.y() + 6, Component.literal(fit(row.label().getString(), taglineRoom)), text1(), 1));
        ops.add(new Text(r.x() + 12, r.y() + 19, Component.literal(fit(theme.text("heroTagline"), taglineRoom)), text2(), 1));
        if (row.modified()) ops.add(new Fill(new Rect(r.x() + 5, r.y() + 8, 3, 3), amber()));
        drawToggle(track, on, hover);
        ops.add(new Text(track.x() - 5 - font.width(state), r.y() + (r.h() - 8) / 2, Component.literal(state), on ? text1() : text3(), 1));
        hit(grow(track, 3), row.id(), (x, y) -> {
            focus(row);
            if (row.enabled()) {
                row.set(on ? row.min() : row.max());
                pendingDirty = true;
            } else disabled(row);
        }, view);
    }

    private void buildRow(Rect r, SettingRow row, boolean focused, boolean hover, Rect view) {
        if (focused) ops.add(new Fill(r, col(".row:focus", "bg", 0x12FFFFFF)));
        else if (hover) ops.add(new Fill(r, col(".row:hover", "bg", 0x08FFFFFF)));
        if (focused) ops.add(new Fall(new Rect(r.x(), r.y(), 2, r.h()), accent(0), accent(2)));
        int indent = 0;
        if (row.parentId() != null && row(row.parentId()) != null) {
            indent = 8;
            int tree = col(".row", "border-color", 0x22FFFFFF);
            ops.add(new Fill(new Rect(r.x() + 9, r.y(), 1, r.h() / 2 + 1), tree));
            ops.add(new Fill(new Rect(r.x() + 9, r.y() + r.h() / 2, 5, 1), tree));
        }
        int textY = r.y() + (r.h() - 8) / 2;
        if (row.modified()) ops.add(new Fill(new Rect(r.x() + 5, textY + 3, 3, 3), amber()));
        // the reset label of the focused row always has its room, in every language, so no control
        // moves when the focus changes: 中文「重置」keeps the previous 26 px, English needs more
        int right = r.right() - font.width(theme.text("resetLabel")) - 8;
        int labelX = r.x() + size(".row", "padding", 16) + indent;
        // the control keeps the width it needs at the very least (toggle state text, slider value and
        // its track, readable segments), and only a label that would run into it is cut
        int need = switch (row.kind()) {
            case TOGGLE -> size(".toggle", "width", 24) + 5 + font.width(row.valueText().getString());
            case SEGMENTED -> Math.max(1, row.options().size()) * 16;
            case STEPPER -> 30;
            case SLIDER -> Math.max(34, font.width(row.valueText().getString())) + 6 + 24;
        };
        String title = fit(row.label().getString(), Math.max(24, right - 8 - need - labelX));
        int labelW = font.width(title);
        ops.add(new Text(labelX, textY, Component.literal(title), row.enabled() ? col(".row", "fg", WHITE) : col(".row:disabled", "fg", TEXT3), 1));
        hit(new Rect(r.x(), r.y(), labelX + labelW - r.x() + 4, r.h()), null, (x, y) -> focus(row), view);

        int avail = right - (labelX + labelW + 8);
        int valueColor = row.changed() ? amber() : text1();
        switch (row.kind()) {
            case TOGGLE -> {
                int tw = size(".toggle", "width", 24), th = size(".toggle", "height", 10);
                Rect track = new Rect(right - tw, r.y() + (r.h() - th) / 2, tw, th);
                boolean on = row.value() > row.min();
                drawToggle(track, on, hover && track.contains(hoverX, hoverY));
                String state = row.valueText().getString();
                ops.add(new Text(track.x() - 5 - font.width(state), textY, Component.literal(state), on ? valueColor : text3(), 1));
                hit(grow(track, 3), row.id(), (x, y) -> {
                    focus(row);
                    if (row.enabled()) {
                        row.set(on ? row.min() : row.max());
                        pendingDirty = true;
                    } else disabled(row);
                }, view);
            }
            case SEGMENTED -> {
                var options = row.options();
                int n = Math.max(1, options.size());
                int widest = 0;
                for (var option : options) widest = Math.max(widest, font.width(option));
                int segW = Math.min(Math.max(size(".segment", "width", 22), widest + 4), Math.max(10, avail / n));
                int sh = size(".segment", "height", 12);
                Rect whole = new Rect(right - n * segW, r.y() + (r.h() - sh) / 2, n * segW, sh);
                var items = new ArrayList<FlexLayout.Item>();
                for (int i = 0; i < n; i++) items.add(new FlexLayout.Item(segW, sh, 0));
                var cells = FlexLayout.layout(whole, Flex.Direction.ROW, Flex.Justify.START, Flex.Align.STRETCH, 0, items);
                int index = row.value() - row.min();
                boolean flip = mirrored(row);
                for (int p = 0; p < options.size(); p++) {
                    // screen position p shows option i; the shadow scale is laid out the other way round
                    int i = flip ? options.size() - 1 - p : p;
                    Rect cell = cells.get(p);
                    boolean active = i == index;
                    if (active) ops.add(new Band(cell, accent(0), accent(1), accent(2)));
                    else ops.add(new Fill(cell, hover && cell.contains(hoverX, hoverY)
                            ? col(".segment:hover", "bg", 0x1CFFFFFF) : col(".segment", "bg", 0x0CFFFFFF)));
                    if (p > 0) ops.add(new Fill(new Rect(cell.x(), cell.y(), 1, cell.h()), 0x80000000));
                    String label = fit(options.get(i).getString(), segW - 2);
                    ops.add(new Text(cell.x() + (segW - font.width(label)) / 2, cell.y() + (sh - 8) / 2,
                            Component.literal(label), active ? onAccent() : col(".segment", "fg", TEXT2), 1));
                    int choice = i;
                    hit(cell, row.id(), (x, y) -> {
                        focus(row);
                        if (row.enabled()) {
                            row.set(row.min() + choice);
                            pendingDirty = true;
                        } else disabled(row);
                    }, view);
                }
                ops.add(new Frame(whole, col(".segment", "border-color", 0x24FFFFFF)));
            }
            case STEPPER -> {
                int w = Math.max(30, Math.min(size(".stepper", "width", 100), avail)), h = size(".stepper", "height", 14);
                Rect box = new Rect(right - w, r.y() + (r.h() - h) / 2, w, h);
                int zone = Math.min(16, w / 3);
                Rect down = new Rect(box.x(), box.y(), zone, h);
                Rect up = new Rect(box.right() - zone, box.y(), zone, h);
                Rect mid = new Rect(box.x() + zone, box.y(), w - zone * 2, h);
                boolean inside = hover && box.contains(hoverX, hoverY);
                boolean canDown = row.enabled() && row.value() > row.min();
                boolean canUp = row.enabled() && row.value() < row.max();
                ops.add(new Fill(box, col(".stepper", "bg", 0x0CFFFFFF)));
                if (inside && mid.contains(hoverX, hoverY)) {
                    ops.add(new Fill(mid, col(".stepper:hover", "bg", 0x16FFFFFF)));
                }
                ops.add(new Frame(box, inside
                        ? col(".stepper:hover", "border-color", 0x40FFFFFF) : col(".stepper", "border-color", 0x24FFFFFF)));
                int idle = col(".stepper", "fg", TEXT3);
                int live = col(".stepper:hover", "fg", WHITE);
                ops.add(new Icon(down.x() + (zone - 3) / 2, box.y() + (h - 5) / 2, CHEVRON_LEFT, new char[] {'#'},
                        new int[] {canDown ? (inside && down.contains(hoverX, hoverY) ? live : idle) : FAINT}));
                ops.add(new Icon(up.x() + (zone - 3) / 2, box.y() + (h - 5) / 2, CHEVRON_RIGHT, new char[] {'#'},
                        new int[] {canUp ? (inside && up.contains(hoverX, hoverY) ? live : idle) : FAINT}));
                String label = fit(row.valueText().getString(), mid.w() - 4);
                ops.add(new Text(mid.x() + (mid.w() - font.width(label)) / 2, box.y() + (h - 8) / 2,
                        Component.literal(label), valueColor, 1));
                hit(down, row.id(), (x, y) -> step(row, -1), view);
                hit(up, row.id(), (x, y) -> step(row, 1), view);
                hit(mid, row.id(), (x, y) -> cycle(row), view);
            }
            case SLIDER -> {
                String value = row.valueText().getString();
                int valueBox = Math.max(34, font.width(value));
                ops.add(new Text(right - font.width(value), textY, Component.literal(value), valueColor, 1));
                int trackW = Math.min(size(".slider", "width", 76), Math.max(24, avail - valueBox - 6));
                int tx = right - valueBox - 6 - trackW;
                int ty = r.y() + (r.h() - 10) / 2;
                Rect zone = new Rect(tx - 3, r.y() + 2, trackW + 6, r.h() - 4);
                boolean over = hover && zone.contains(hoverX, hoverY);
                ops.add(new Fill(new Rect(tx, ty + 4, trackW, 2),
                        over ? col(".slider:hover", "bg", 0x38FFFFFF) : col(".slider", "bg", 0x22FFFFFF)));
                int span = Math.max(1, row.max() - row.min());
                int filled = Math.round(trackW * (row.value() - row.min()) / (float) span);
                if (filled > 0) ops.add(new Band(new Rect(tx, ty + 4, filled, 2), accent(0), accent(1), accent(2)));
                ops.add(new Fill(new Rect(tx + Math.clamp(filled - 1, 0, trackW - 2), ty, 2, 10), col(".slider", "fg", WHITE)));
                sliders.put(row.id(), new int[] {tx, trackW});
                hit(zone, row.id(), (x, y) -> {
                    focus(row);
                    if (!row.enabled()) {
                        disabled(row);
                        return;
                    }
                    dragging = true;
                    dragRow = row.id();
                    slide(row, tx, trackW, x);
                }, view);
            }
        }
        if (!row.enabled()) {
            ops.add(new Icon(right + 8, r.y() + (r.h() - 6) / 2, LOCK, new char[] {'#'}, new int[] {text3()}));
        } else if (focused) {
            String reset = theme.text("resetLabel");
            int rw = font.width(reset);
            ops.add(new Text(r.right() - rw - 3, textY, Component.literal(reset), text2(), 1));
            Rect zone = new Rect(r.right() - rw - 5, r.y(), rw + 6, r.h());
            hit(zone, "reset:" + row.id(), (x, y) -> {
                focus(row);
                row.reset();
                pendingDirty = true;
            }, view);
        }
    }

    private void drawToggle(Rect track, boolean on, boolean hover) {
        if (on) {
            ops.add(new Band(track, accent(0), accent(1), accent(2)));
        } else {
            ops.add(new Fill(track, col(".toggle", "bg", 0x0CFFFFFF)));
            ops.add(new Frame(track, hover ? col(".toggle:hover", "border-color", 0x40FFFFFF) : col(".toggle", "border-color", 0x2AFFFFFF)));
        }
        int knob = 6;
        int kx = on ? track.right() - knob - 2 : track.x() + 2;
        ops.add(new Fill(new Rect(kx, track.y() + (track.h() - knob) / 2, knob, knob),
                on ? col(".toggle.on", "fg", WHITE) : col(".toggle", "fg", 0x58FFFFFF)));
    }

    private void buildFooter(Rect c, int footH, int pad, int mouseX, int mouseY) {
        int y = c.bottom() - footH;
        ops.add(new Fill(new Rect(c.x() + 1, y, c.w() - 2, 1), hairSoft()));
        Component line = notice != null ? notice : hostMessage;
        Notice kind = notice != null ? Notice.WARNING : hostKind;
        if (line == null) {
            SettingRow focused = row(focusId);
            if (focused != null && !focused.enabled() && focused.disabledReason() != null) {
                line = focused.disabledReason();
                kind = Notice.WARNING;
            }
        }
        if (line != null) {
            Component shown = line;
            int color = switch (kind) {
                case ERROR -> danger();
                case WARNING -> amber();
                case SUCCESS -> accent(0);
                default -> text2();
            };
            String[] mark = switch (kind) {
                case ERROR, WARNING -> BANG;
                case SUCCESS -> CHECK;
                default -> null;
            };
            int lx = c.x() + pad;
            if (mark != null) {
                ops.add(new Icon(lx, y + 6, mark, new char[] {'#'}, new int[] {color}));
                lx += mark[0].length() + 4;
            }
            ops.add(new Text(lx, y + 5, Component.literal(fit(line.getString(), c.right() - pad - lx)), color, 1));
            hit(new Rect(c.x() + pad - 2, y + 1, c.w() - pad * 2 + 4, 12), "message",
                    (x, yy) -> toggleMessage(shown.getString()));
        } else {
            ops.add(new Text(c.x() + pad, y + 5, Component.literal(theme.text("resetAllHint")), text3(), 1));
        }
        int h = size(".button", "height", 18);
        int gap = size(".button", "gap", 6);
        int bp = size(".button", "padding", 8);
        int avail = c.w() - pad * 2;
        String[] labels = new String[BUTTONS.length];
        int total = gap * BUTTONS.length;
        for (int i = 0; i < BUTTONS.length; i++) {
            labels[i] = theme.text(BUTTONS[i]);
            total += font.width(labels[i]) + bp * 2;
        }
        while (total > avail && bp > 3) {
            bp--;
            total = gap * BUTTONS.length;
            for (String label : labels) total += font.width(label) + bp * 2;
        }
        var items = new ArrayList<FlexLayout.Item>();
        for (int i = 0; i < 4; i++) items.add(new FlexLayout.Item(font.width(labels[i]) + bp * 2, h, 0));
        items.add(new FlexLayout.Item(0, h, 1));
        items.add(new FlexLayout.Item(font.width(labels[4]) + bp * 2, h, 0));
        var rects = FlexLayout.layout(new Rect(c.x() + pad, y + footH - h - 9, avail, h), Flex.Direction.ROW,
                Flex.Justify.START, Flex.Align.START, gap, items);
        int pending = pending();
        for (int i = 0; i < BUTTONS.length; i++) {
            Rect b = rects.get(i == 4 ? 5 : i);
            boolean enabled = switch (BUTTONS[i]) {
                case "apply", "undo" -> pending > 0;
                default -> true;
            };
            boolean primary = BUTTONS[i].equals("apply") && enabled;
            boolean hover = b.contains(mouseX, mouseY);
            if (primary) {
                ops.add(new Band(b, accent(0), accent(1), accent(2)));
                ops.add(new Text(b.x() + (b.w() - font.width(labels[i])) / 2, b.y() + (h - 8) / 2,
                        Component.literal(labels[i]), onAccent(), 1));
            } else {
                ops.add(new Fill(b, !enabled ? col(".button:disabled", "bg", 0x06FFFFFF)
                        : hover ? col(".button:hover", "bg", 0x1AFFFFFF) : col(".button", "bg", 0x0CFFFFFF)));
                ops.add(new Frame(b, !enabled ? col(".button:disabled", "border-color", 0x14FFFFFF)
                        : hover ? col(".button:hover", "border-color", 0x40FFFFFF) : col(".button", "border-color", 0x24FFFFFF)));
                int color = enabled ? col(".button", "fg", WHITE) : col(".button:disabled", "fg", TEXT3);
                ops.add(new Text(b.x() + (b.w() - font.width(labels[i])) / 2, b.y() + (h - 8) / 2,
                        Component.literal(labels[i]), color, 1));
            }
            String id = BUTTONS[i];
            hit(b, id, (x, yy) -> {
                if (!enabled) return;
                searchFocused = false;
                pendingDirty = true;
                actions.accept(id.equals("reset") && shift() ? "resetAll" : id);
            });
            if (id.equals("reset")) regions.put("resetAll", b);
        }
    }

    /** Folds or unfolds the full text of the footer message. */
    private void toggleMessage(String text) {
        messageExpanded = !messageExpanded || !text.equals(expandedMessage);
        expandedMessage = messageExpanded ? text : "";
    }

    /** The footer message in full, opened by clicking the status line when it is too long to fit. */
    private void buildMessageCard(Rect c, int footH) {
        if (!messageExpanded) return;
        Component line = notice != null ? notice : hostMessage;
        String text = line == null ? null : line.getString();
        if (text == null || !text.equals(expandedMessage)) {
            messageExpanded = false;
            return;
        }
        Notice kind = notice != null ? Notice.WARNING : hostKind;
        int color = switch (kind) {
            case ERROR -> danger();
            case WARNING -> amber();
            case SUCCESS -> accent(0);
            default -> text2();
        };
        String[] mark = switch (kind) {
            case ERROR, WARNING -> BANG;
            case SUCCESS -> CHECK;
            default -> null;
        };
        int w = c.w() - 12, textW = w - 26;
        var lines = wrapPlain(text, textW);
        int shown = Math.min(lines.size(), 10);
        Rect card = new Rect(c.x() + 6, c.bottom() - footH - shown * 10 - 13, w, shown * 10 + 10);
        ops.add(new Fill(card, col(".tip", "bg", 0xF2000000)));
        ops.add(new Frame(card, col(".tip", "border-color", 0x38FFFFFF)));
        regions.put("messageCard", card);
        if (mark != null) ops.add(new Icon(card.x() + 8, card.y() + 7, mark, new char[] {'#'}, new int[] {color}));
        for (int i = 0; i < shown; i++) {
            boolean cut = i == shown - 1 && lines.size() > shown;
            ops.add(new Text(card.x() + 18, card.y() + 6 + i * 10,
                    Component.literal(cut ? clipped(lines.get(i), lines.get(shown), textW) : lines.get(i)), color, 1));
        }
        hit(card, "messageCard", (x, y) -> messageExpanded = false);
    }

    /** Floating info card for layouts without an info panel: hovered row, or the focused row after keyboard use. */
    private void buildTip(Rect console) {
        SettingRow row;
        Rect anchor;
        if (tipRect.w() > 0 && tipRect.contains(hoverX, hoverY) && tipRow != null) {
            // the pointer is on the card itself: keep showing the row it was opened for
            row = tipRow;
            anchor = tipAnchor;
        } else {
            row = hoverRow;
            anchor = hoverRect;
            if (row == null && keyboardTicks > 0) {
                row = row(focusId);
                anchor = focusRect;
            }
            if (row == null) {
                row = tipRow;
                anchor = tipAnchor;
            }
        }
        if (row == null || anchor == null) return;
        tipRow = row;
        tipAnchor = anchor;
        if (expanded && !row.id().equals(expandedId)) expanded = false;
        shownId = row.id();
        final String rowId = row.id();

        int w = Math.min(console.w() - 12, 260);
        int textW = w - 16;
        var description = row.description() == null ? List.<String>of() : wrapPlain(row.description().getString(), textW);
        var reason = row.enabled() || row.disabledReason() == null ? List.<String>of()
                : wrapPlain(row.disabledReason().getString(), textW);
        String title = fit(row.label().getString(), textW);
        int firstX = font.width(title) + 6;
        int chipH = chips(0, 0, textW, row, false, firstX, 11);
        int descLines = Math.min(description.size(), expanded ? 16 : 4);
        int reasonLines = Math.min(reason.size(), expanded ? 8 : 2);
        boolean hint = expanded || description.size() > descLines || reason.size() > reasonLines;
        int h = 8 + 10 + chipH + reasonLines * 10 + (reasonLines > 0 ? 2 : 0) + descLines * 10 + (hint ? 11 : 0) + 6;
        while (h > listView.h() && (descLines > 1 || reasonLines > 1)) {
            if (descLines >= reasonLines) descLines--;
            else reasonLines--;
            h = 8 + 10 + chipH + reasonLines * 10 + (reasonLines > 0 ? 2 : 0) + descLines * 10 + (hint ? 11 : 0) + 6;
        }
        int y = anchor.bottom() + 4;
        if (y + h > listView.bottom()) y = anchor.y() - h - 4;
        y = Math.clamp(y, listView.y(), Math.max(listView.y(), listView.bottom() - h));
        Rect card = new Rect(console.x() + 6, y, w, h);
        tipRect = card;
        ops.add(new Fill(card, col(".tip", "bg", 0xF2000000)));
        ops.add(new Frame(card, col(".tip", "border-color", 0x38FFFFFF)));
        regions.put("tip", card);
        hit(card, "tip", (x, yy) -> toggle(rowId));
        ops.add(new Text(card.x() + 8, card.y() + 6, Component.literal(title), text1(), 1));
        int ly = card.y() + 17;
        ly += chips(card.x() + 8, ly, textW, row, true, card.x() + 8 + firstX, 11);
        if (reasonLines > 0) {
            ly += drawLines(card.x() + 8, ly, textW, reason, reasonLines, amber()) * 10 + 2;
        }
        ly += drawLines(card.x() + 8, ly, textW, description, descLines, text2()) * 10;
        if (hint) {
            ops.add(new Text(card.x() + 8, card.bottom() - 14,
                    Component.literal(theme.text(expanded ? "infoCollapse" : "infoExpand")), text3(), 1));
        }
    }

    // ------------------------------------------------------------- behaviour --

    private void hit(Rect rect, String region, Click click) {
        hits.add(new Hit(rect, region, click));
        if (region != null) regions.putIfAbsent(region, rect);
    }

    private void hit(Rect rect, String region, Click click, Rect view) {
        int x0 = Math.max(rect.x(), view.x()), y0 = Math.max(rect.y(), view.y());
        int x1 = Math.min(rect.right(), view.right()), y1 = Math.min(rect.bottom(), view.bottom());
        if (x1 <= x0 || y1 <= y0) return;
        hit(new Rect(x0, y0, x1 - x0, y1 - y0), region, click);
    }

    private static Rect grow(Rect r, int amount) {
        return new Rect(r.x() - amount, r.y() - amount, r.w() + amount * 2, r.h() + amount * 2);
    }

    /**
     * Rows whose options are laid out right-to-left on screen: the shadow scale reads 1/5 … 1× from
     * left to right while its stored options stay 1× … 1/5. Clicking and the arrow keys follow what
     * is on screen, so the right arrow raises quality (smaller denominator).
     */
    private static boolean mirrored(SettingRow row) {
        return "shadowScale".equals(row.id()) && row.kind() == RowKind.SEGMENTED;
    }

    private void focus(SettingRow row) {
        focusId = row.id();
        searchFocused = false;
    }

    private void disabled(SettingRow row) {
        if (row.disabledReason() != null) {
            notice = row.disabledReason();
            noticeTicks = 100;
        }
    }

    private void step(SettingRow row, int delta) {
        focus(row);
        keyboardTicks = 100;
        if (!row.enabled()) {
            disabled(row);
            return;
        }
        row.set(Math.clamp(row.value() + delta, row.min(), row.max()));
        pendingDirty = true;
    }

    private void slide(SettingRow row, int tx, int trackW, double x) {
        double fraction = Math.clamp((x - tx) / Math.max(1, trackW - 1), 0, 1);
        row.set(row.min() + (int) Math.round(fraction * (row.max() - row.min())));
        pendingDirty = true;
    }

    private void adjust(int delta) {
        SettingRow row = row(focusId);
        keyboardTicks = 100;
        if (row == null) return;
        if (!row.enabled()) {
            disabled(row);
            return;
        }
        if (row.kind() == RowKind.TOGGLE) row.set(delta < 0 ? row.min() : row.max());
        else row.set(Math.clamp(row.value() + (mirrored(row) ? -delta : delta), row.min(), row.max()));
        pendingDirty = true;
        reveal(row.id());
    }

    private void activate() {
        SettingRow row = row(focusId);
        keyboardTicks = 100;
        if (row == null) return;
        if (row.kind() == RowKind.TOGGLE) {
            if (!row.enabled()) {
                disabled(row);
                return;
            }
            row.set(row.value() > row.min() ? row.min() : row.max());
            pendingDirty = true;
        } else if (row.kind() != RowKind.SLIDER) {
            cycle(row);
        }
    }

    /**
     * Middle click on a stepper, and Enter or Space on any enumerated row: one cell to the right on
     * screen, wrapping from the last cell back to the first. The arrows step without wrapping and dim
     * when they cannot move.
     */
    private void cycle(SettingRow row) {
        focus(row);
        keyboardTicks = 100;
        if (!row.enabled()) {
            disabled(row);
            return;
        }
        // Enter and Space move one cell to the right on screen and wrap from the last cell to the
        // first; a mirrored row has its options laid out the other way round, so its index steps down
        int next = row.value() + (mirrored(row) ? -1 : 1);
        if (next > row.max()) next = row.min();
        else if (next < row.min()) next = row.max();
        row.set(next);
        pendingDirty = true;
    }

    private void resetFocused() {
        SettingRow row = row(focusId);
        keyboardTicks = 100;
        if (row == null) return;
        row.reset();
        pendingDirty = true;
    }

    private void cyclePage(int delta) {
        var pages = theme.pages();
        if (pages.isEmpty()) return;
        setPage(Math.floorMod(page + delta, pages.size()));
    }

    private void moveFocus(int delta) {
        keyboardTicks = 100;
        var ids = new ArrayList<String>();
        for (Entry entry : entries()) {
            if (entry.kind != SECTION) ids.add(entry.row.id());
        }
        if (ids.isEmpty()) return;
        int index = ids.indexOf(focusId);
        focusId = ids.get(Math.clamp(index < 0 ? 0 : index + delta, 0, ids.size() - 1));
        reveal(focusId);
    }

    private void reveal(String id) {
        int y = 3;
        for (Entry entry : entries()) {
            int h = heightOf(entry);
            if (entry.kind != SECTION && entry.row.id().equals(id)) {
                if (y < scroll) scroll = y;
                else if (y + h > scroll + listView.h()) scroll = y + h - listView.h();
                clampScroll();
                return;
            }
            y += h;
        }
    }

    private void ensureFocus(List<Entry> entries) {
        for (Entry entry : entries) {
            if (entry.kind != SECTION && entry.row.id().equals(focusId)) return;
        }
        focusId = null;
        for (Entry entry : entries) {
            if (entry.kind != SECTION) {
                focusId = entry.row.id();
                return;
            }
        }
    }

    private void resetView() {
        scroll = 0;
        focusId = null;
    }

    private void clampScroll() {
        scroll = Math.clamp(scroll, 0, Math.max(0, contentHeight - listView.h()));
    }

    // ----------------------------------------------------------------- cache --

    /** Entries of the current page (or of the search), rebuilt only when rows, page or query change. */
    private List<Entry> entries() {
        if (cacheRows == rows && cachePage == page && cacheQuery.equals(query)) return cacheEntries;
        if (cacheRows != rows) {
            var map = new HashMap<String, SettingRow>();
            for (SettingRow row : rows) map.putIfAbsent(row.id(), row);
            byId = map;
        }
        cacheRows = rows;
        cachePage = page;
        cacheQuery = query;
        boolean search = !query.isBlank();
        String pageId = currentPage();
        var out = new ArrayList<Entry>();
        var seen = new HashSet<String>();
        String last = null;
        for (SettingRow row : rows) {
            if (search) {
                if (!matches(row) || !seen.add(row.id())) continue;
            } else if (!row.category().equals(pageId)) {
                continue;
            }
            if (row.hero() && !search) {
                out.add(new Entry(HERO, row, row.category(), row.group(), false));
                continue;
            }
            String key = row.category() + '/' + row.group();
            if (!key.equals(last)) {
                last = key;
                out.add(new Entry(SECTION, null, row.category(), row.group(), search));
            }
            out.add(new Entry(ROW, row, row.category(), row.group(), search));
        }
        cacheEntries = List.copyOf(out);
        return cacheEntries;
    }

    /** Group names of the current page, read from the cached entries so nothing scans the row list per frame. */
    private String subtitle() {
        if (!query.isBlank()) return "";
        var names = new ArrayList<String>();
        for (Entry entry : entries()) {
            if (entry.kind == SECTION) continue;
            String name = theme.text(entry.group);
            if (!names.contains(name)) names.add(name);
        }
        return String.join(" · ", names);
    }

    private String entryTitle(Entry entry) {
        return entry.search ? theme.text(entry.category) + " · " + theme.text(entry.group) : theme.text(entry.group);
    }

    private int heightOf(Entry entry) {
        return switch (entry.kind) {
            case SECTION -> size(".section", "height", 16);
            case HERO -> size(".hero", "height", 34) + 6;
            default -> size(".row", "height", 22);
        };
    }

    private boolean matches(SettingRow row) {
        String needle = query.toLowerCase(Locale.ROOT);
        return row.id().toLowerCase(Locale.ROOT).contains(needle) || row.label().getString().toLowerCase(Locale.ROOT).contains(needle);
    }

    private String currentPage() {
        var pages = theme.pages();
        return pages.isEmpty() ? "" : pages.get(Math.clamp(page, 0, pages.size() - 1));
    }

    private SettingRow row(String id) {
        if (id == null) return null;
        if (byId.isEmpty() && !rows.isEmpty()) entries();
        return byId.get(id);
    }

    /** Settings with unapplied edits; aliases of the same setting count once. */
    private int pending() {
        if (pendingDirty) {
            var seen = new HashSet<String>();
            int count = 0;
            for (SettingRow row : rows) {
                if (row.changed() && seen.add(row.id())) count++;
            }
            pendingCache = count;
            pendingDirty = false;
        }
        return pendingCache;
    }

    private String fit(String text, int width) {
        if (width <= 0 || font.width(text) <= width) return text;
        String ellipsis = "…";
        int room = width - font.width(ellipsis);
        if (room <= 0) return "";
        return font.plainSubstrByWidth(text, room) + ellipsis;
    }

    // ---------------------------------------------------------------- colours --

    private int col(String selector, String property, int fallback) {
        return theme.color(selector, property, fallback);
    }

    private int size(String selector, String property, int fallback) {
        return theme.size(selector, property, fallback);
    }

    private int text1() {
        return col(".label", "fg", WHITE);
    }

    private int text2() {
        return col(".label.dim", "fg", TEXT2);
    }

    private int text3() {
        return col(".label.faint", "fg", TEXT3);
    }

    private int amber() {
        return col(".label.warn", "fg", 0xFFFFB454);
    }

    private int danger() {
        return col(".label.danger", "fg", 0xFFFF6B6B);
    }

    /** Colour of the performance impact text: 3 large red, 2 medium yellow, 1 small green, 0 none. */
    private int impactColor(int level) {
        return switch (level) {
            case 3 -> col(".impact.high", "fg", 0xFFFF6B6B);
            case 2 -> col(".impact.mid", "fg", 0xFFFFD84A);
            case 1 -> col(".impact.low", "fg", 0xFF5FE08A);
            default -> 0;
        };
    }

    private int hairSoft() {
        return col(".hairline", "bg", 0x10FFFFFF);
    }

    private int onAccent() {
        return col(".button.primary", "fg", 0xFF061018);
    }

    /** Accent stop {@code 0..4}: cyan, cyan-blue, blue, blue-violet, violet. */
    private int accent(int stop) {
        int a = col(".accent.a", "bg", ACCENT_A), b = col(".accent.b", "bg", ACCENT_B), c = col(".accent.c", "bg", ACCENT_C);
        return blend(a, b, c, stop / 4.0);
    }

    private static int blend(int a, int b, int c, double t) {
        t = Math.clamp(t, 0, 1);
        int from = t < 0.5 ? a : b, to = t < 0.5 ? b : c;
        double k = t < 0.5 ? t * 2 : (t - 0.5) * 2;
        int out = 0;
        for (int shift = 24; shift >= 0; shift -= 8) {
            int x = (from >>> shift) & 0xFF, y = (to >>> shift) & 0xFF;
            out |= (int) Math.round(x + (y - x) * k) << shift;
        }
        return out;
    }

    private static boolean shift() {
        var window = Minecraft.getInstance().getWindow();
        return InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_SHIFT) || InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_SHIFT);
    }

    private static boolean altDown() {
        var window = Minecraft.getInstance().getWindow();
        return InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_ALT) || InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_ALT);
    }

    private static int guiWidth() {
        return Minecraft.getInstance().getWindow().getGuiScaledWidth();
    }

    private static int guiHeight() {
        return Minecraft.getInstance().getWindow().getGuiScaledHeight();
    }
}
