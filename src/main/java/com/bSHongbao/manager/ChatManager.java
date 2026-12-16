package com.bSHongbao.manager;

import com.bSHongbao.JiuJIuHongbao;
import com.bSHongbao.model.RedPacket;
import java.math.BigDecimal;
import org.bukkit.entity.Player;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

public class ChatManager {
    private final JiuJIuHongbao plugin;
    public ChatManager(JiuJIuHongbao plugin) { this.plugin = plugin; }

    public void broadcastRedPacket(RedPacket packet) {
        plugin.getServer().sendMessage(announcement(packet));
    }

    public net.kyori.adventure.text.Component announcement(RedPacket packet) {
        var text = LegacyComponentSerializer.legacySection();
        String msg = plugin.getConfigManager().getMessage("messages.chat.packet-sent",
            "{player}", packet.getSenderName(), "{amount}", packet.getTotalAmount().toPlainString(), "{count}", String.valueOf(packet.getTotalCount()), "{type}", packet.getType().getDisplayName());
        return plugin.getConfigManager().render(msg)
            .hoverEvent(text.deserialize(plugin.getConfigManager().getRawMessage("messages.chat.hover").replace("{player}", packet.getSenderName()).replace("{type}", packet.getType().getDisplayName())))
            .clickEvent(ClickEvent.runCommand("/jiujiuhongbao_claim " + packet.getId()));
    }

    public boolean handleClaimCommand(Player player, String id) {
        var config = plugin.getConfigManager();
        var manager = plugin.getRedPacketManager();
        var packet = manager.getRedPacket(id);
        String uuid = player.getUniqueId().toString();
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
            player.sendMessage(plugin.getConfigManager().render(config.getMessage(packet.getRemainingCount() == 0 ?
                "messages.errors.packet-not-found" : "messages.errors.already-claimed")));
            return true;
        }
        manager.claim(player, packet, uuid, amount);
        return true;
    }

    public void claimed(Player player, RedPacket packet, BigDecimal amount) {
        var config = plugin.getConfigManager();
        player.sendMessage(plugin.getConfigManager().render(config.getMessage("messages.success.packet-claimed", "{sender}", packet.getSenderName(), "{amount}", amount.toPlainString())));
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
    }

    public void sendExpirationNotice(Player player, BigDecimal refund) {
        player.sendMessage(plugin.getConfigManager().render(plugin.getConfigManager().getMessage("messages.chat.packet-expired",
            "{amount}", refund.toPlainString())));
    }
}
