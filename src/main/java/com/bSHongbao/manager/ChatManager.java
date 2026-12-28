package com.bSHongbao.manager;

import com.bSHongbao.JiuJIuHongbao;
import com.bSHongbao.model.ItemRedPacket;
import com.bSHongbao.model.RedPacket;
import java.math.BigDecimal;
import org.bukkit.entity.Player;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import net.kyori.adventure.text.event.ClickEvent;
import com.bSHongbao.gui.RedPacketCreationSession.Confirmation;
import org.bukkit.inventory.ItemStack;

public class ChatManager {
    private final JiuJIuHongbao plugin;
    public ChatManager(JiuJIuHongbao plugin) { this.plugin = plugin; }

    public void broadcastRedPacket(RedPacket packet) {
        plugin.getServer().sendMessage(announcement(packet));
    }

    public void broadcastItemRedPacket(ItemRedPacket packet) {
        plugin.getServer().sendMessage(itemAnnouncement(packet));
    }

    public net.kyori.adventure.text.Component announcement(RedPacket packet) {
        var config = plugin.getConfigManager();
        String msg = plugin.getConfigManager().getMessage("messages.chat.packet-sent",
            "{player}", packet.getSenderName(), "{amount}", packet.getTotalAmount().toPlainString(), "{count}", String.valueOf(packet.getTotalCount()), "{type}", packet.getType().getDisplayName());
        return plugin.getConfigManager().render(msg)
            .hoverEvent(config.render(config.getRawMessage("messages.chat.hover")
                    .replace("{player}", packet.getSenderName()).replace("{type}", packet.getType().getDisplayName())
                    .replace("{amount}", packet.getTotalAmount().toPlainString())
                    .replace("{count}", String.valueOf(packet.getTotalCount()))))
            .clickEvent(ClickEvent.runCommand("/jiujiuhongbao_claim " + packet.getId()));
    }

    public net.kyori.adventure.text.Component itemAnnouncement(ItemRedPacket packet) {
        var config = plugin.getConfigManager();
        Component hover = config.render(config.getRawMessage("messages.chat.item-hover")
                .replace("{player}", packet.getSenderName())
                .replace("{amount}", String.valueOf(packet.getTotalItems()))
                .replace("{count}", String.valueOf(packet.getTotalCount())));
        return itemMessage("messages.chat.item-packet-sent", packet.getItemLabel(), packet.getTemplate(),
                "{player}", packet.getSenderName(), "{amount}", String.valueOf(packet.getTotalItems()),
                "{count}", String.valueOf(packet.getTotalCount()))
                .hoverEvent(insertLabel(hover, packet.getItemLabel(), packet.getTemplate().material()))
                .clickEvent(ClickEvent.runCommand("/jiujiuhongbao_claim " + packet.getId()));
    }

    public boolean handleClaimCommand(Player player, String id) {
        var config = plugin.getConfigManager();
        var manager = plugin.getRedPacketManager();
        var packet = manager.getRedPacket(id);
        var itemPacket = manager.getItemRedPacket(id);
        String uuid = player.getUniqueId().toString();
        if (packet == null && itemPacket != null) {
            if (itemPacket.isExpired() || uuid.equals(itemPacket.getSenderId())) {
                player.sendMessage(plugin.getConfigManager().render(
                        uuid.equals(itemPacket.getSenderId()) ? config.getMessage("messages.errors.self")
                                : config.getMessage("messages.errors.packet-not-found")));
                return true;
            }
            var result = manager.claimItem(player, itemPacket, uuid);
            switch (result) {
                case QUEUED -> { }
                case BUSY -> player.sendMessage(plugin.getConfigManager().render(
                        config.getMessage("messages.errors.wait")));
                case NOT_AVAILABLE -> player.sendMessage(plugin.getConfigManager().render(
                        config.getMessage(itemPacket.isExpired() || itemPacket.isFullyClaimed()
                                ? "messages.errors.packet-not-found"
                                : itemPacket.hasSettledClaim(uuid) ? "messages.errors.already-claimed" : "messages.errors.wait")));
            }
            return true;
        }
        if (packet == null || packet.isExpired()
                || (packet.getSenderId().startsWith("system:") && !packet.getSenderId().equals("system:" + uuid))) {
            player.sendMessage(plugin.getConfigManager().render(config.getMessage("messages.errors.packet-not-found")));
            return true;
        }
        if (uuid.equals(packet.getSenderId())) {
            player.sendMessage(plugin.getConfigManager().render(plugin.getConfigManager().getMessage("messages.errors.self")));
            return true;
        }
        BigDecimal amount = packet.claim(uuid);
        if (amount == null) {
            player.sendMessage(plugin.getConfigManager().render(config.getMessage(
                    packet.isExpired() || packet.isFullyClaimed() ? "messages.errors.packet-not-found"
                            : packet.hasSettledClaim(uuid) ? "messages.errors.already-claimed" : "messages.errors.wait")));
            return true;
        }
        manager.claim(player, packet, uuid, amount);
        return true;
    }

    public void claimed(Player player, RedPacket packet, BigDecimal amount) {
        var config = plugin.getConfigManager();
        player.sendMessage(plugin.getConfigManager().render(config.getMessage("messages.success.packet-claimed", "{sender}", packet.getSenderName(), "{amount}", amount.toPlainString())));
    }

    private Component itemMessage(String path, Component name, Ledger.Payload item, String... values) {
        return renderItem(plugin.getConfigManager(), path, name, item, values);
    }

    static Component renderItem(ConfigManager config, String path, Component name, Ledger.Payload item, String... values) {
        return insertLabel(config.render(config.getMessage(path, values)), name, item.material());
    }

    private static Component insertLabel(Component message, Component name, String material) {
        Component label = name == null ? Component.translatable(Material.valueOf(material).translationKey()) : name;
        // Insert names last so they cannot replace amounts or currency icons.
        return message.replaceText(b -> b.matchLiteral("{item}").replacement(label));
    }

    public static Component itemAgreement(ConfigManager config, ItemStack held, Confirmation request) {
        return itemAgreement(config, ItemDelivery.label(held), held.getType().name(), held.getAmount(), request);
    }

    static Component itemAgreement(ConfigManager config, Component name, String material, int amount, Confirmation request) {
        Component summary = config.render(config.getMessage("messages.agreement.summary",
                "{amount}", String.valueOf(amount), "{count}", String.valueOf(request.count())));
        String command = "/hongbao itemconfirm " + request.token() + " ";
        return Component.empty().append(insertLabel(summary, name, material))
                .appendNewline().append(config.render(config.getRawMessage("messages.agreement.warning")))
                .appendNewline().append(config.render(config.getRawMessage("messages.agreement.timeout")
                        .replace("{seconds}", String.valueOf(request.seconds()))))
                .appendNewline().append(button(config, command, "accept"))
                .append(Component.text("    ")).append(button(config, command, "cancel"));
    }

    private static Component button(ConfigManager config, String command, String action) {
        String path = "messages.agreement." + action;
        return config.render(config.getRawMessage(path))
                .hoverEvent(config.render(config.getRawMessage(path + "-hover")))
                .clickEvent(ClickEvent.runCommand(command + action));
    }

    public void itemCreated(Player player, ItemRedPacket packet) {
        player.sendMessage(itemMessage("messages.success.item-packet-created", packet.getItemLabel(),
                packet.getTemplate(), "{amount}", String.valueOf(packet.getTotalItems()),
                "{count}", String.valueOf(packet.getTotalCount())));
    }

    public void itemClaimed(Player player, ItemRedPacket packet, long amount) {
        player.sendMessage(itemMessage("messages.success.item-packet-claimed", packet.getItemLabel(),
                packet.getTemplate(), "{sender}", packet.getSenderName(), "{amount}", String.valueOf(amount)));
    }

    public void announceItemClaim(String claimer, ItemRedPacket packet, long amount) {
        plugin.getServer().sendMessage(itemMessage("messages.chat.item-packet-claimed", packet.getItemLabel(),
                packet.getTemplate(), "{claimer}", claimer, "{sender}", packet.getSenderName(),
                "{amount}", String.valueOf(amount)));
    }

    public void announceClaim(String name, RedPacket packet, BigDecimal amount, RedPacket.Winner winner) {
        var config = plugin.getConfigManager();
        if (!config.broadcastClaims()) return;
        plugin.getServer().sendMessage(config.render(config.getMessage("messages.chat.packet-claimed",
                "{claimer}", name, "{sender}", packet.getSenderName(), "{type}", packet.getType().getDisplayName(),
                "{amount}", amount.toPlainString())));
        if (winner != null && config.broadcastWinner()) {
            plugin.getServer().sendMessage(config.render(config.getMessage("messages.chat.winner",
                    "{winner}", winner.name(), "{sender}", packet.getSenderName(),
                    "{amount}", winner.amount().toPlainString())));
        }
        if (winner != null && config.broadcastUnluckiest()) {
            var lowest = packet.unluckiest();
            if (lowest != null) {
                plugin.getServer().sendMessage(config.render(config.getMessage("messages.chat.unluckiest",
                        "{unluckiest}", lowest.name(), "{sender}", packet.getSenderName(),
                        "{amount}", lowest.amount().toPlainString())));
            }
        }
    }

    public void sendExpirationNotice(Player player, BigDecimal refund) {
        player.sendMessage(plugin.getConfigManager().render(plugin.getConfigManager().getMessage("messages.chat.packet-expired",
            "{amount}", refund.toPlainString())));
    }

    public void sendItemExpirationNotice(Player player, Ledger.Tx refund) {
        Component name = ItemDelivery.label(ItemDelivery.restore(refund.item(), refund.units()));
        player.sendMessage(itemMessage("messages.chat.item-packet-expired", name, refund.item(),
                "{amount}", String.valueOf(refund.units())));
    }
}
