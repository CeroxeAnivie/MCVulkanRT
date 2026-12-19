package top.ceroxe.mcvulkanrt.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.minecraft.server.packs.PackType;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.w3c.dom.Element;
import top.ceroxe.mcvulkanrt.internal.ui.pane.core.style.Style;
import top.ceroxe.mcvulkanrt.internal.ui.pane.markup.*;
import top.ceroxe.mcvulkanrt.ui.visual.SettingRow;

/** Resource-driven page composition. Replacements are parsed and validated before publication. */
public final class UiTheme {
    private static final String SCREEN = "ui/screens/graphics.pml", STYLES = "ui/styles/theme.pss";
    private static final int MAX_BYTES = 512 * 1024;
    private static final Set<String> ACTIONS = Set.of("apply", "undo", "done", "reset", "vanilla", "resetAll", "language");
    private static final Pattern VARIABLES = Pattern.compile("(?s):root\\s*\\{([^{}]*)}");
    private static final Pattern REFERENCE = Pattern.compile("var\\(\\s*(--[\\w-]+)\\s*\\)");
    private record Design(List<String> pages, Map<String,String> labels, Map<String,String> actions,
                          Map<Pss.Selector,Style> styles, List<SettingRow> rows) {}
    private final PmlContext context = new PmlContext();
    private final Map<String,Style> resolved = new HashMap<>();
    private final Path devRoot;
    private Design design;
    private boolean chinese;
    public boolean chinese() { return chinese; }
    private long lastChange;
    private static volatile long resourceGeneration;
    private long generation;

    public UiTheme(Consumer<String> actions) {
        for (String name : ACTIONS) context.action(name, () -> actions.accept(name));
        String root = System.getProperty("mcvulkanrt.ui.devRoot");
        devRoot = FabricLoader.getInstance().isDevelopmentEnvironment() && root != null ? Path.of(root) : null;
    }

    public static void register() {
        ResourceLoader.get(PackType.CLIENT_RESOURCES).registerReloadListener(
                Identifier.fromNamespaceAndPath("mcvulkanrt", "graphics_ui"), (state, preparation, barrier, apply) ->
                barrier.wait(null).thenRunAsync(UiTheme::resourcesReloaded, apply));
    }

    public static void resourcesReloaded() { resourceGeneration++; }
    public boolean stale() { return resourceGeneration != generation || modified() != lastChange; }
    private long modified() {
        if (devRoot == null) return 0;
        return 31 * devRoot.resolve(SCREEN).toFile().lastModified() + devRoot.resolve(STYLES).toFile().lastModified();
    }

    private String source(String path) throws IOException {
        try (var stream = devRoot != null ? Files.newInputStream(devRoot.resolve(path)) : Minecraft.getInstance()
                .getResourceManager().open(Identifier.fromNamespaceAndPath("mcvulkanrt", path))) {
            byte[] data = stream.readNBytes(MAX_BYTES + 1);
            if (data.length > MAX_BYTES) throw new IOException("Oversize UI resource: " + path);
            return new String(data, StandardCharsets.UTF_8);
        }
    }

    public void reload(List<SettingRow> catalog, boolean chinese) throws IOException {
        generation = resourceGeneration;
        lastChange = modified();
        try { design = compile(source(SCREEN), source(STYLES), chinese, catalog); }
        catch (RuntimeException error) { throw new IOException("Invalid " + SCREEN + " or " + STYLES, error); }
        this.chinese = chinese;
        resolved.clear();
    }

    static Map<Pss.Selector,Style> styles(String css) {
        Map<String,String> variables = new HashMap<>();
        var declarations = VARIABLES.matcher(css.replaceAll("(?s)/\\*.*?\\*/", ""));
        while (declarations.find()) for (String declaration : declarations.group(1).split(";")) {
            if (declaration.isBlank()) continue;
            var fields = declaration.split(":", 2);
            if (fields.length != 2 || !fields[0].trim().matches("--[\\w-]+")) throw new PssException("Invalid variable: " + declaration);
            variables.put(fields[0].trim(), fields[1].trim());
        }
        String expanded = REFERENCE.matcher(declarations.replaceAll("")).replaceAll(match -> {
            var value = variables.get(match.group(1));
            if (value == null) throw new PssException("Unknown variable: " + match.group(1));
            return java.util.regex.Matcher.quoteReplacement(value);
        });
        var styles = new HashMap<Pss.Selector,Style>();
        for (var rule : Pss.parse(expanded)) styles.merge(rule.selector(), rule.style(), (old, next) -> next.mergedOver(old));
        return styles;
    }

    private static Design compile(String xml, String css, boolean chinese, List<SettingRow> catalog) {
        Element screen = Pml.parse(xml);
        if (!screen.getTagName().equals("screen")) throw new PmlException("Expected <screen>");
        Map<String,String> texts = new HashMap<>(), actions = new HashMap<>();
        var pages = new ArrayList<String>();
        var ordered = new ArrayList<SettingRow>();
        var primary = new HashSet<SettingRow>();
        var nodes = screen.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            var node = (Element)nodes.item(i);
            String id = node.getAttribute("id");
            if (id.isEmpty()) continue;
            String text = node.getAttribute(chinese || !node.hasAttribute("en") ? "text" : "en");
            if (texts.putIfAbsent(id, text) != null) throw new PmlException("Duplicate id: " + id);
            if (node.hasAttribute("action")) {
                String action = node.getAttribute("action");
                if (!ACTIONS.contains(action) || !action.equals(id)) throw new PmlException("Invalid action for " + id);
                actions.put(id, action);
            }
            if (!node.getTagName().equals("page")) continue;
            pages.add(id);
            var seen = new HashSet<String>();
            for (var group : Pml.children(node)) {
                String key = group.getAttribute("id");
                if (!group.getTagName().equals("group")) throw new PmlException("Expected group in " + id);
                var items = catalog.stream().filter(r -> r.category().equals(id) && r.group().equals(key)).toList();
                if (items.isEmpty()) throw new PmlException("Unknown group " + id + "/" + key);
                // Optional explicit row bindings let a pack reorder controls without executable callbacks.
                var children = Pml.children(group);
                var controls = children.isEmpty() ? items : children.stream().map(item -> {
                    String binding = item.getAttribute("setting");
                    if (!item.getTagName().equals("row")) throw new PmlException("Expected <row> in " + key);
                    return catalog.stream().filter(r -> r.id().equals(binding)).findFirst()
                            .orElseThrow(() -> new PmlException("Unknown binding: " + binding));
                }).toList();
                for (var control : controls) {
                    if (!seen.add(control.id())) throw new PmlException("Duplicate control in " + id + ": " + control.id());
                    if (items.contains(control)) {
                        primary.add(control);
                        ordered.add(control);
                    } else ordered.add(new SettingShortcut(control, id, key));
                }
            }
        }
        if (!actions.keySet().containsAll(ACTIONS) || !actions.values().containsAll(ACTIONS)) throw new PmlException("Missing menu action");
        if (!primary.containsAll(catalog)) throw new PmlException("Missing graphics setting");
        return new Design(List.copyOf(pages), texts, actions, styles(css), List.copyOf(ordered));
    }

    public List<SettingRow> rows() { return design.rows; }
    public List<String> pages() { return design.pages; }
    public String text(String id) { return design.labels.getOrDefault(id, id); }
    public void activate(String id) { context.action(design.actions.get(id), id).run(); }

    private Style resolve(String selector) {
        return resolved.computeIfAbsent(selector, name -> {
            var style = design.styles.getOrDefault(Pss.Selector.parse(name), Style.empty());
            int state = Math.max(name.lastIndexOf(':'), name.lastIndexOf('.'));
            if (state > 0) {
                var base = design.styles.get(Pss.Selector.parse(name.substring(0,state)));
                if (base != null) style = style.mergedOver(base);
            }
            return style;
        });
    }

    public int size(String selector, String property, int fallback) {
        var style = resolve(selector);
        Integer result = switch (property) {
            case "width" -> style.width;
            case "height" -> style.height;
            case "gap" -> style.gap;
            case "padding" -> style.padding;
            case "grow" -> style.grow;
            case "border-width" -> style.borderWidth;
            default -> null;
        };
        return result == null ? fallback : result;
    }

    public int color(String selector, String property, int fallback) {
        var style = resolve(selector);
        Integer result = switch (property) {
            case "fg" -> style.fg;
            case "bg" -> style.bg;
            case "border-color" -> style.borderColor;
            default -> null;
        };
        return result == null ? fallback : result;
    }
}
