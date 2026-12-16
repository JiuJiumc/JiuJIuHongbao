package com.bSHongbao;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.*;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

public final class Coin {
    private static final Component GLYPH = Component.text("\ue000")
            .font(Key.key("jiujiu_mall_controls_20261124:coin"))
            .color(NamedTextColor.WHITE).decoration(TextDecoration.BOLD, false)
            .decoration(TextDecoration.ITALIC, false).shadowColor(ShadowColor.none());

    public static Component render(String legacy, boolean enabled) {
        return LegacyComponentSerializer.legacySection().deserialize(legacy)
                .replaceText(b -> b.matchLiteral("{coin}").replacement(enabled ? GLYPH : Component.text("J点")));
    }
}
