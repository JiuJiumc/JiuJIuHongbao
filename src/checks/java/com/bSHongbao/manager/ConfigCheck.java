package com.bSHongbao.manager;

import org.bukkit.configuration.file.YamlConfiguration;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

public class ConfigCheck {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        var defaults = new YamlConfiguration();
        try (var reader = new InputStreamReader(ConfigCheck.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)) {
            defaults.load(reader);
        }
        checkLabels(new ConfigManager(null, defaults));
        var legacy = new YamlConfiguration();
        legacy.loadFromString("items:\n  normal-packet:\n    slot: 13\n  lucky-packet:\n    slot: 15\n");
        legacy.setDefaults(defaults);
        var old = new ConfigManager(null, legacy);
        check(old.itemPacketsEnabled() && old.validateConfig(), "legacy defaults");
        check(old.getItemSlot("items.item-packet.slot") == 12, "legacy slot conflict");
        for (String value : new String[]{"true", "'TRUE'", "false", "'false'", "' False '", "typo", "0", "null", "[]"}) {
            var yaml = new YamlConfiguration();
            yaml.loadFromString("redpacket:\n  item-packets:\n    enabled: " + value + "\n");
            yaml.setDefaults(defaults);
            var config = new ConfigManager(null, yaml);
            boolean expected = value.equals("true") || value.equals("'TRUE'");
            check(config.itemPacketsEnabled() == expected && config.snapshot().itemPacketsEnabled() == expected, value);
            check(config.validateConfig(), "valid layout " + value);
            check(config.getItemSlot("items.normal-packet.slot") == 11
                    && config.getItemSlot("items.lucky-packet.slot") == 15
                    && config.getItemSlot("items.item-packet.slot") == 13, "default slots");
            check(config.getItemMaterial("items.normal-packet.material").equals("RED_WOOL"), "default icon");
            yaml.set("items.item-packet.slot", 11);
            check(config.validateConfig() != expected, "slot conflict " + value);
        }
        System.out.println("PASS 9 item flag variants, bundled defaults, legacy fallback and slot collisions");
    }

    private static boolean containsKey(Component component, String key) {
        check(component.clickEvent() == null && component.hoverEvent() == null && component.insertion() == null,
                "Unexpected interaction");
        if (component instanceof TranslatableComponent t && key.equals(t.key())) return true;
        return component.children().stream().anyMatch(child -> containsKey(child, key));
    }

    private static void checkLabels(ConfigManager config) {
        String key = "item.kaleidoscopecookery.lettuce";
        Component raw = Component.empty().append(Component.translatable(key).fallback("Lettuce")
                .clickEvent(ClickEvent.runCommand("/test")).hoverEvent(Component.text("test")).insertion("test"));
        Component label = ItemLabel.from(raw);
        check(containsKey(label, key), "translated item");
        var data = new Ledger.Payload("PAPER", "unused");
        for (String path : new String[]{"chat.item-packet-sent", "chat.item-packet-claimed",
                "success.item-packet-created", "success.item-packet-claimed", "chat.item-packet-expired"}) {
            Component result = ChatManager.renderItem(config, "messages." + path, label, data,
                    "{player}", "A", "{sender}", "A", "{claimer}", "B", "{count}", "1", "{amount}", "3");
            check(containsKey(result, key), path);
            check(PlainTextComponentSerializer.plainText().serialize(result).contains("3"), "quantity");
        }
        var wrapped = ItemLabel.from(Component.text("★").append(Component.translatable(key)));
        check(containsKey(wrapped, key), "decorated label");
        var nested = (TranslatableComponent) ItemLabel.from(Component.translatable("test.name")
                .arguments(Component.translatable(key).clickEvent(ClickEvent.runCommand("/test"))));
        check(containsKey((Component) nested.arguments().getFirst().value(), key), "translation argument");
        var plain = ItemLabel.from(Component.text("金币 {amount} " + key));
        var message = ChatManager.renderItem(config, "messages.success.item-packet-claimed", plain, data, "{amount}", "3");
        check(PlainTextComponentSerializer.plainText().serialize(message).contains("金币 {amount} " + key),
                "literal rename and placeholders");
        check(!containsKey(message, key), "literal name must stay literal");
        check(ItemLabel.from(Component.text("  ")) == null, "blank");
        System.out.println("PASS translated labels in five messages, wrapped names, nested args, safe renames");
    }
}
