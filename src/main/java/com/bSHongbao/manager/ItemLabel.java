package com.bSHongbao.manager;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.TranslatableComponent;

import net.kyori.adventure.text.format.TextDecoration;
import java.util.ArrayList;
import java.util.regex.Pattern;

/** Copy only inert name content. The enclosing announcement owns all chat interactions. */
final class ItemLabel {
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}§]");
    private int characters = 64;
    private int nodes = 64;

    static Component from(Component source) {
        if (source == null) return null;
        Component safe = new ItemLabel().copy(source, 0).compact();
        if (safe instanceof TextComponent text && text.content().isBlank() && text.children().isEmpty()) return null;
        return safe;
    }

    private String text(String raw) {
        String clean = CONTROL.matcher(raw).replaceAll("");
        int count = Math.min(characters, clean.codePointCount(0, clean.length()));
        characters -= count;
        return clean.substring(0, clean.offsetByCodePoints(0, count));
    }

    private Component copy(Component source, int depth) {
        if (depth > 12 || nodes-- <= 0 || characters == 0) return Component.empty();
        Component result = Component.empty();
        if (source instanceof TextComponent literal) {
            result = Component.text(text(literal.content()));
        } else if (source instanceof TranslatableComponent translated) {
            String key = translated.key();
            if (key.isBlank() || key.length() > 256 || CONTROL.matcher(key).find()) return Component.empty();
            var label = Component.translatable(key);
            if (translated.fallback() != null) label = label.fallback(text(translated.fallback()));
            var args = new ArrayList<Component>();
            for (var arg : translated.arguments()) {
                if (nodes <= 0 || characters == 0 || depth >= 12) break;
                Object value = arg.value();
                args.add(copy(value instanceof Component c ? c : Component.text(String.valueOf(value)), depth + 1));
            }
            result = label.arguments(args);
        }
        result = result.color(source.color()).font(source.font())
                .decoration(TextDecoration.BOLD, source.decoration(TextDecoration.BOLD))
                .decoration(TextDecoration.ITALIC, source.decoration(TextDecoration.ITALIC));
        if (depth < 12) for (Component child : source.children()) {
            if (nodes <= 0 || characters == 0) break;
            result = result.append(copy(child, depth + 1));
        }
        return result;
    }
}
