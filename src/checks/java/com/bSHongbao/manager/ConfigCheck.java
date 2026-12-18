package com.bSHongbao.manager;

import org.bukkit.configuration.file.YamlConfiguration;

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
}
