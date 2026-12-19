package com.bSHongbao.listener;

import com.bSHongbao.JiuJIuHongbao;
import com.bSHongbao.gui.RedPacketCreationSession;
import com.bSHongbao.util.SchedulerCompat;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;

/**
 * 玩家事件监听器
 * Player Event Listener
 */
public class PlayerListener implements Listener {
    private final JiuJIuHongbao plugin;

    public PlayerListener(JiuJIuHongbao plugin) {
        this.plugin = plugin;
    }

    /**
     * 处理GUI点击事件
     */
    @EventHandler(priority = EventPriority.HIGH)
    public void click(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof com.bSHongbao.gui.RedPacketGUI.Menu menu)) return;
        event.setCancelled(true);
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= top.getSize() || menu.clicked || !menu.isButton(slot) || !event.isLeftClick() ||
                event.isShiftClick() || !(event.getWhoClicked() instanceof Player player)) return;
        menu.clicked = true;
        // Capture at the click, before the one-tick delay required to close an inventory safely.
        var selection = menu.isItemButton(slot)
                ? RedPacketCreationSession.item(player.getInventory().getHeldItemSlot(), player.getInventory().getItemInMainHand())
                : null;
        SchedulerCompat.runEntityTask(plugin, player, () -> {
            if (player.getOpenInventory().getTopInventory().getHolder() == menu)
                plugin.getRedPacketGUI().handleClick(player, menu, slot, selection);
        }, null);
    }

    @EventHandler
    public void drag(org.bukkit.event.inventory.InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof com.bSHongbao.gui.RedPacketGUI.Menu)
            event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void chat(io.papermc.paper.event.player.AsyncChatEvent event) {
        Player player = event.getPlayer();
        var id = player.getUniqueId();
        var gui = plugin.getRedPacketGUI();
        var session = gui.getCreationSession(id);
        if (session == null) return;
        String message = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
                .plainText().serialize(event.originalMessage());
        var step = session.getStep();
        if (step == RedPacketCreationSession.Step.WAITING_FOR_ITEM_CONFIRM
                && !"取消".equals(message.trim()) && !"cancel".equalsIgnoreCase(message.trim())) return;
        event.setCancelled(true);
        SchedulerCompat.runEntityTask(plugin, player, () -> {
            if (gui.getCreationSession(id) != session || step != session.getStep()) return;
            if (session.isExpired()) {
                gui.removeCreationSession(id);
                player.sendMessage(plugin.getConfigManager().getMessage("messages.errors.timeout"));
            } else gui.handleChatInput(player, message);
        }, null);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var player = event.getPlayer();
        SchedulerCompat.runEntityTask(plugin, player, () -> plugin.getRedPacketManager().processRefund(player), null);
    }

    @EventHandler
    public void close(org.bukkit.event.inventory.InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof com.bSHongbao.gui.RedPacketGUI.Menu)
            plugin.closed(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void death(PlayerDeathEvent event) {
        plugin.getRedPacketGUI().cancelItemSession(event.getEntity().getUniqueId());
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        plugin.closed(event.getPlayer().getUniqueId());
        plugin.getRedPacketGUI().removeCreationSession(event.getPlayer().getUniqueId());
    }
}
