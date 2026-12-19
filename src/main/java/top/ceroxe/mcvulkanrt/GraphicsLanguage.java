package top.ceroxe.mcvulkanrt;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;

/** Resolve vanilla captions and nested arguments locally. Never replace MC's global Language. */
final class GraphicsLanguage {
    private static final Pattern VARIABLE = Pattern.compile("%%|%(?:(\\d+)\\$)?s");
    private final Language translations;
    final boolean chinese;

    GraphicsLanguage(Minecraft client, boolean chinese) {
        this.chinese = chinese;
        String requested = chinese ? "zh_cn" : "en_us";
        translations = client.getLanguageManager().getSelected().equals(requested) ? Language.getInstance()
                : ClientLanguage.loadFrom(client.getResourceManager(), chinese ? List.of("en_us", "zh_cn") : List.of("en_us"), false);
    }

    Component local(Component original) { return original == null ? null : Component.literal(string(original)); }
    private String string(Component text) {
        String body = switch (text.getContents()) {
            case TranslatableContents t -> translate(t);
            case PlainTextContents p -> p.text();
            default -> text.plainCopy().getString();
        };
        if (text.getSiblings().isEmpty()) return body;
        var out = new StringBuilder(body);
        for (var next : text.getSiblings()) out.append(string(next));
        return out.toString();
    }

    private String translate(TranslatableContents t) {
        String template = translations.getOrDefault(t.getKey(), t.getFallback() == null ? t.getKey() : t.getFallback());
        if (template.indexOf('%') == -1) return template;
        var matcher = VARIABLE.matcher(template);
        var out = new StringBuilder();
        int next = 0;
        while (matcher.find()) {
            if (matcher.group().equals("%%")) { matcher.appendReplacement(out, "%"); continue; }
            int index;
            try { index = matcher.group(1) == null ? next++ : Integer.parseInt(matcher.group(1)) - 1; }
            catch (NumberFormatException invalid) { return template; }
            if (index < 0 || index >= t.getArgs().length) return template;
            Object arg = t.getArgs()[index];
            matcher.appendReplacement(out, Matcher.quoteReplacement(arg instanceof Component child ? string(child) : String.valueOf(arg)));
        }
        return matcher.appendTail(out).toString();
    }
}
