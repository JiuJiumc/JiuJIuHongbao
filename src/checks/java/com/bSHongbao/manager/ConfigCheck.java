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
        checkSenderRules(old, legacy);
        check(old.itemConfirmSeconds() == 60, "default timeout");
        legacy.set("messages.agreement.warning", "&c ");
        legacy.set("messages.agreement.accept", "");
        checkAgreement(old);
        legacy.set("redpacket.item-packets.confirm-seconds", 1);
        check(old.itemConfirmSeconds() == 10, "minimum timeout");
        legacy.set("redpacket.item-packets.confirm-seconds", 999);
        check(old.itemConfirmSeconds() == 300, "maximum timeout");
        legacy.set("redpacket.item-packets", null);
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

    private static void checkSenderRules(ConfigManager rules, YamlConfiguration legacy) {
        var item = new Ledger.Payload("PAPER", "sample");
        for (boolean op : new boolean[]{false, true}) {
            check(rules.canSendItems(op) == op, "item sender");
            for (long cents : new long[]{9999, 10000, 10001, 100000}) {
                var amount = java.math.BigDecimal.valueOf(cents, 2);
                check(rules.exceedsPlayerMax(op, amount) == (!op && cents > 10000), "amount " + cents);
                for (var kind : Ledger.Kind.values()) {
                    var money = new Ledger.Tx(kind, "packet", "owner", "actor", cents);
                    var stack = new Ledger.Tx(kind, "packet", "owner", "actor", 2, item);
                    boolean receiving = kind != Ledger.Kind.SEND;
                    check(RedPacketManager.allowedAtSettlement(rules, money, op)
                            == (receiving || op || cents <= 10000), "money " + kind);
                    check(RedPacketManager.allowedAtSettlement(rules, stack, op)
                            == (receiving || op), "items " + kind);
                }
            }
        }
        for (String key : new String[]{"help.open-player", "prompts.enter-player-amount",
                "errors.amount-too-high", "errors.amount-blocked"}) {
            String text = rules.getMessage("messages." + key);
            check(text.contains("100") && !text.contains("{playerMax}"), text);
        }
        check(rules.getMessage("messages.errors.item-op-only").contains("OP"), "item denial");
        legacy.set("redpacket.player-max-total-amount", 50.25);
        check(!rules.exceedsPlayerMax(false, new java.math.BigDecimal("50.25"))
                && rules.exceedsPlayerMax(false, new java.math.BigDecimal("50.26")), "custom cap");
        for (Object bad : new Object[]{0, -1, "bad", "1.005", ".inf"}) {
            legacy.set("redpacket.player-max-total-amount", bad);
            try {
                rules.playerMaxTotal();
                throw new AssertionError("accepted " + bad);
            } catch (IllegalArgumentException expected) { }
        }
        legacy.set("redpacket.player-max-total-amount", null);
        legacy.set("redpacket.item-packets.enabled", false);
        check(!rules.canSendItems(true), "global off");
        legacy.set("redpacket.item-packets", null);
        System.out.println("PASS OP and player limits, old config, messages, settlement, claims and refunds");
    }

    private static void checkAgreement(ConfigManager config) {
        String key = "item.kaleidoscopecookery.lettuce";
        var token = java.util.UUID.randomUUID().toString();
        var request = new com.bSHongbao.gui.RedPacketCreationSession.Confirmation(token, 3, 60);
        var font = net.kyori.adventure.key.Key.key("test:icon");
        var color = net.kyori.adventure.text.format.NamedTextColor.GREEN;
        var name = ItemLabel.from(Component.translatable(key).font(font).color(color)
                .clickEvent(ClickEvent.runCommand("/test")).insertion("test"));
        check(font.equals(name.font()) && color.equals(name.color()) && containsKey(name, key), "safe style");
        var message = ChatManager.itemAgreement(config, name, "PAPER", 17, request);
        var plain = PlainTextComponentSerializer.plainText();
        String text = plain.serialize(message);
        check(text.contains("17") && text.contains("3 份") && text.contains("60 秒")
                && text.contains("萌新") && text.contains("岛屿将被删除") && !text.contains("{"), text);
        var buttons = message.children().stream().filter(c -> c.clickEvent() != null).toList();
        check(buttons.size() == 2 && message.clickEvent() == null, "button count");
        for (var c : message.children()) if (c.clickEvent() == null) containsKey(c, "unused");
        for (int i = 0; i < 2; i++) {
            var button = buttons.get(i);
            check(button.hoverEvent() != null && plain.serialize(button).equals(i == 0 ? "[同意发出]" : "[取消发出]"),
                    "button text");
            check(ClickEvent.runCommand("/hongbao itemconfirm " + token + (i == 0 ? " accept" : " cancel"))
                    .equals(button.clickEvent()), "button action");
        }
        System.out.println("PASS agreement, fallback, quantity, button isolation, safe font and color");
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
