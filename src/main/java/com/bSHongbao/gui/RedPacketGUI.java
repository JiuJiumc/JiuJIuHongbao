package com.bSHongbao.gui;

import com.bSHongbao.JiuJIuHongbao;
import com.bSHongbao.manager.ConfigManager;
import com.bSHongbao.model.RedPacket;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.Arrays;
import java.util.concurrent.ConcurrentMap;
import java.util.UUID;

/**
 * 红包GUI界面
 * Red Packet GUI Interface
 */
public class RedPacketGUI {
    private final JiuJIuHongbao plugin;
    private final ConcurrentMap<UUID, RedPacketCreationSession> creationSessions;
    
    public RedPacketGUI(JiuJIuHongbao plugin) {
        this.plugin = plugin;
        this.creationSessions = new java.util.concurrent.ConcurrentHashMap<>();
    }
    
    /**
     * 打开主界面
     */
    public static final class Menu implements org.bukkit.inventory.InventoryHolder {
        private Inventory inventory;
        public Inventory getInventory() { return inventory; }
        public boolean clicked;
        private int normal, lucky, item = -1;

        public boolean isItemButton(int slot) { return slot >= 0 && slot == item; }

        public boolean isButton(int slot) {
            return slot >= 0 && (slot == normal || slot == lucky || slot == item);
        }
    }

    public boolean hasSessions() { return !creationSessions.isEmpty(); }

    public void expireSessions() {
        creationSessions.values().removeIf(RedPacketCreationSession::isExpired);
    }

    public void openMainGUI(Player player) {
        creationSessions.remove(player.getUniqueId());
        Menu menu = new Menu();
        var config = plugin.getConfigManager().snapshot();
        String title = config.getGuiTitle();
        Inventory inventory = menu.inventory = Bukkit.createInventory(menu, 27, title); // 9x3 = 27 slots
        
        // 填充装饰物品
        fillDecorationItems(inventory, config);
        
        // 添加普通红包选项
        ItemStack normalPacket = createNormalPacketItem(config);
        int normalSlot = config.getItemSlot("items.normal-packet.slot");
        menu.normal = normalSlot;
        inventory.setItem(normalSlot, normalPacket);
        
        // 添加拼手气红包选项
        ItemStack luckyPacket = createLuckyPacketItem(config);
        int luckySlot = config.getItemSlot("items.lucky-packet.slot");
        menu.lucky = luckySlot;
        inventory.setItem(luckySlot, luckyPacket);

        if (config.canSendItems(player.isOp())) {
            ItemStack itemPacket = createItemPacketItem(config);
            int itemSlot = config.getItemSlot("items.item-packet.slot");
            menu.item = itemSlot;
            inventory.setItem(itemSlot, itemPacket);
        }
        
        if (!plugin.opening(player.getUniqueId())) return;
        try {
            player.openInventory(inventory);
        } finally {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu)
                plugin.opening(player.getUniqueId());
            else plugin.closed(player.getUniqueId());
        }
        
        if (config.isDebugEnabled()) {
            plugin.getLogger().info("Opened red packet GUI for player: " + player.getName());
        }
    }
    
    /**
     * 填充装饰物品
     */
    private void fillDecorationItems(Inventory inventory, ConfigManager config) {
        String materialName = config.getItemMaterial("items.decoration.material");
        Material material;
        
        try {
            material = Material.valueOf(materialName.toUpperCase());
        } catch (IllegalArgumentException e) {
            material = Material.BLACK_STAINED_GLASS_PANE;
        }
        
        ItemStack decoration = new ItemStack(material);
        ItemMeta meta = decoration.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(config.getItemName("items.decoration.name"));
            decoration.setItemMeta(meta);
        }
        
        // Visible buttons replace their panes. Hidden buttons never register a clickable slot.
        for (int i = 0; i < inventory.getSize(); i++) inventory.setItem(i, decoration);
    }
    
    /**
     * 创建普通红包物品
     */
    private ItemStack createNormalPacketItem(ConfigManager config) {
        String materialName = config.getItemMaterial("items.normal-packet.material");
        Material material;
        
        try {
            material = Material.valueOf(materialName.toUpperCase());
        } catch (IllegalArgumentException e) {
            material = Material.RED_WOOL;
        }
        
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        
        if (meta != null) {
            meta.setDisplayName(config.getItemName("items.normal-packet.name"));
            String[] lore = config.getItemLore("items.normal-packet.lore");
            meta.setLore(Arrays.asList(lore));
            item.setItemMeta(meta);
        }
        
        return item;
    }
    
    /**
     * 创建拼手气红包物品
     */
    private ItemStack createLuckyPacketItem(ConfigManager config) {
        String materialName = config.getItemMaterial("items.lucky-packet.material");
        Material material;
        
        try {
            material = Material.valueOf(materialName.toUpperCase());
        } catch (IllegalArgumentException e) {
            material = Material.GOLD_INGOT;
        }
        
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        
        if (meta != null) {
            meta.setDisplayName(config.getItemName("items.lucky-packet.name"));
            String[] lore = config.getItemLore("items.lucky-packet.lore");
            meta.setLore(Arrays.asList(lore));
            item.setItemMeta(meta);
        }
        
        return item;
    }

    private ItemStack createItemPacketItem(ConfigManager config) {
        String materialName = config.getItemMaterial("items.item-packet.material");
        Material material;
        try {
            material = Material.valueOf(materialName.toUpperCase());
        } catch (IllegalArgumentException e) {
            material = Material.CHEST;
        }
        if (material.isAir() || !material.isItem()) material = Material.CHEST;
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(config.getItemName("items.item-packet.name"));
            meta.setLore(Arrays.asList(config.getItemLore("items.item-packet.lore")));
            item.setItemMeta(meta);
        }
        return item;
    }
    
    /**
     * 处理GUI点击事件
     */
    public void handleClick(Player player, Menu menu, int slot, RedPacketCreationSession selection) {
        // Bind actions to the layout this player saw, even across a configuration reload.
        if (!menu.isButton(slot) || !player.hasPermission("bshongbao.use")) {
            player.closeInventory();
            return;
        }
        if (slot == menu.normal) startRedPacketCreation(player, RedPacket.RedPacketType.NORMAL);
        else if (slot == menu.lucky) startRedPacketCreation(player, RedPacket.RedPacketType.LUCKY);
        else startItemPacketCreation(player, selection);
        player.closeInventory();
    }

    /**
     * 开始红包创建流程
     */
    private void startRedPacketCreation(Player player, RedPacket.RedPacketType type) {
        UUID playerId = player.getUniqueId();
        
        // 创建会话
        RedPacketCreationSession session = new RedPacketCreationSession(type);
        creationSessions.put(playerId, session);
        
        // 提示输入金额
        String message = plugin.getConfigManager().getMessage(player.isOp()
                ? "messages.prompts.enter-amount" : "messages.prompts.enter-player-amount", "{type}", type.getDisplayName());
        String cancelHint = plugin.getConfigManager().getRawMessage("messages.prompts.cancel-hint");
        
        player.sendMessage(plugin.getConfigManager().render(message));
        player.sendMessage(plugin.getConfigManager().render(cancelHint));
        
        if (plugin.getConfigManager().isDebugEnabled()) {
            plugin.getLogger().info("Started " + type.name() + " red packet creation for player: " + player.getName());
        }
    }

    private void startItemPacketCreation(Player player, RedPacketCreationSession selection) {
        var settings = plugin.getConfigManager().snapshot();
        if (!settings.canSendItems(player.isOp())) {
            player.sendMessage(settings.render(settings.getMessage("messages.errors." + settings.itemDenial())));
            return;
        }
        ItemStack held = player.getInventory().getItemInMainHand();
        if (selection == null || !selection.matches(player.getInventory().getHeldItemSlot(), held)) {
            var config = plugin.getConfigManager();
            player.sendMessage(config.render(config.getMessage("messages.errors.item-changed")));
            return;
        }
        if (held == null || held.isEmpty()) {
            player.sendMessage(plugin.getConfigManager().render(
                    plugin.getConfigManager().getMessage("messages.errors.no-item")));
            return;
        }
        UUID playerId = player.getUniqueId();
        creationSessions.put(playerId, selection);
        player.sendMessage(plugin.getConfigManager().render(
                plugin.getConfigManager().getMessage("messages.prompts.enter-item-count",
                        "{amount}", String.valueOf(held.getAmount()),
                        "{limit}", String.valueOf(Math.min(held.getAmount(), plugin.getConfigManager().getMaxPacketCount())))));
        player.sendMessage(plugin.getConfigManager().render(
                plugin.getConfigManager().getRawMessage("messages.prompts.cancel-hint")));
    }
    
    /**
     * 处理聊天输入
     */
    public boolean handleChatInput(Player player, String message) {
        UUID playerId = player.getUniqueId();
        RedPacketCreationSession session = creationSessions.get(playerId);
        
        if (session == null) {
            return false; // 没有活跃的创建会话
        }
        
        // 检查是否取消
        if ("cancel".equalsIgnoreCase(message.trim()) || "取消".equals(message.trim())) {
            if (!creationSessions.remove(playerId, session)) return true;
            var config = plugin.getConfigManager();
            player.sendMessage(config.render(config.getMessage(session.getType() == null
                    ? "messages.success.item-cancelled" : "messages.success.cancelled")));
            return true;
        }
        
        if (session.getStep() == RedPacketCreationSession.Step.WAITING_FOR_AMOUNT) {
            return handleAmountInput(player, session, message);
        } else if (session.getStep() == RedPacketCreationSession.Step.WAITING_FOR_COUNT) {
            return handleCountInput(player, session, message);
        } else if (session.getStep() == RedPacketCreationSession.Step.WAITING_FOR_ITEM_COUNT) {
            return handleItemCountInput(player, session, message);
        }
        
        return false;
    }
    
    /**
     * 处理金额输入
     */
    private boolean handleAmountInput(Player player, RedPacketCreationSession session, String message) {
        java.math.BigDecimal amount = plugin.getEconomyManager().parseAmount(message.trim());
        
        if (amount == null) {
            player.sendMessage(plugin.getConfigManager().render(plugin.getConfigManager().getMessage("messages.errors.invalid-amount")));
            return true;
        }
        
        // 检查最小金额
        java.math.BigDecimal minAmount = plugin.getConfigManager().getMinTotalAmount();
        if (amount.compareTo(minAmount) < 0) {
            String errorMsg = plugin.getConfigManager().getMessage("messages.errors.amount-too-low", "{min}", minAmount.toString());
            player.sendMessage(plugin.getConfigManager().render(errorMsg));
            return true;
        }
        
        var settings = plugin.getConfigManager().snapshot();
        if (settings.exceedsPlayerMax(player.isOp(), amount)) {
            player.sendMessage(settings.render(settings.getMessage("messages.errors.amount-too-high")));
            return true;
        }

        // 检查余额
        if (!plugin.getEconomyManager().hasEnough(player, amount)) {
            String errorMsg = plugin.getConfigManager().getMessage("messages.errors.insufficient-funds", "{amount}", amount.toString());
            player.sendMessage(plugin.getConfigManager().render(errorMsg));
            return true;
        }
        
        session.setAmount(amount);
        session.setStep(RedPacketCreationSession.Step.WAITING_FOR_COUNT);
        
        // 提示输入份数
        String promptMsg = plugin.getConfigManager().getMessage("messages.prompts.enter-count", "{amount}", amount.toPlainString());
        String cancelHint = plugin.getConfigManager().getRawMessage("messages.prompts.cancel-hint");
        
        player.sendMessage(plugin.getConfigManager().render(promptMsg));
        player.sendMessage(plugin.getConfigManager().render(cancelHint));
        
        return true;
    }
    
    /**
     * 处理份数输入
     */
    private boolean handleCountInput(Player player, RedPacketCreationSession session, String message) {
        Integer count = plugin.getEconomyManager().parseCount(message.trim());
        
        if (count == null) {
            player.sendMessage(plugin.getConfigManager().render(plugin.getConfigManager().getMessage("messages.errors.invalid-count")));
            return true;
        }
        
        // 检查最大份数
        int maxCount = plugin.getConfigManager().getMaxPacketCount();
        if (count > maxCount) {
            String errorMsg = plugin.getConfigManager().getMessage("messages.errors.count-too-high", "{max}", String.valueOf(maxCount));
            player.sendMessage(plugin.getConfigManager().render(errorMsg));
            return true;
        }
        
        // 完成红包创建
        try {
            if (creationSessions.get(player.getUniqueId()) == session)
                completeRedPacketCreation(player, session, count);
        } finally { creationSessions.remove(player.getUniqueId(), session); }
        
        return true;
    }

    private boolean handleItemCountInput(Player player, RedPacketCreationSession session, String message) {
        Integer count = plugin.getEconomyManager().parseCount(message.trim());
        ItemStack held = player.getInventory().getItemInMainHand();
        var config = plugin.getConfigManager();
        if (!session.matches(player.getInventory().getHeldItemSlot(), held)) {
            creationSessions.remove(player.getUniqueId(), session);
            player.sendMessage(config.render(config.getMessage("messages.errors.item-changed")));
            return true;
        }
        if (count == null || count > held.getAmount() || count > config.getMaxPacketCount()) {
            player.sendMessage(config.render(config.getMessage("messages.errors.item-count",
                    "{limit}", String.valueOf(Math.min(held.getAmount(), config.getMaxPacketCount())))));
            return true;
        }
        var settings = config.snapshot();
        boolean allowed = settings.canSendItems(player.isOp());
        if (!allowed || player.isDead() || !player.hasPermission("bshongbao.use")) {
            creationSessions.remove(player.getUniqueId(), session);
            player.sendMessage(settings.render(settings.getMessage("messages.errors." +
                    (allowed ? "item-confirm-expired" : settings.itemDenial()))));
            return true;
        }
        var pending = session.pending(count, settings.itemConfirmSeconds());
        var prompt = com.bSHongbao.manager.ChatManager.itemAgreement(settings, held, pending.confirmation());
        if (creationSessions.replace(player.getUniqueId(), session, pending)) player.sendMessage(prompt);
        return true;
    }

    /**
     * 完成红包创建
     */
    private void completeRedPacketCreation(Player player, RedPacketCreationSession session, int count) {
        java.math.BigDecimal amount = session.getAmount();
        RedPacket.RedPacketType type = session.getType();
        
        if (!player.hasPermission("bshongbao.use")) return;
        plugin.getRedPacketManager().send(player, type, amount, count);
    }

    public void confirmItem(Player player, String token, boolean accept) {
        var config = plugin.getConfigManager();
        var pending = RedPacketCreationSession.consume(creationSessions, player.getUniqueId(), token);
        if (pending == null || !player.isOnline() || player.isDead()) {
            player.sendMessage(config.render(config.getMessage("messages.errors.item-confirm-expired")));
        } else if (!accept) {
            player.sendMessage(config.render(config.getMessage("messages.success.item-cancelled")));
        } else if (!player.hasPermission("bshongbao.use")) {
            player.sendMessage(config.render(config.getMessage("messages.errors.no-permission")));
        } else if (!config.canSendItems(player.isOp())) {
            player.sendMessage(config.render(config.getMessage("messages.errors." + config.itemDenial())));
        } else if (!pending.matches(player.getInventory().getHeldItemSlot(), player.getInventory().getItemInMainHand())) {
            player.sendMessage(config.render(config.getMessage("messages.errors.item-changed")));
        } else {
            plugin.getRedPacketManager().sendItem(player, pending.confirmation().count());
        }
    }

    public void cancelItemSession(UUID id) {
        creationSessions.computeIfPresent(id, (key, session) -> session.getType() == null ? null : session);
    }
    
    /**
     * 获取创建会话
     */
    public RedPacketCreationSession getCreationSession(UUID playerId) {
        return creationSessions.get(playerId);
    }
    
    /**
     * 移除创建会话
     */
    public void removeCreationSession(UUID playerId) {
        creationSessions.remove(playerId);
    }
    
    /**
     * 清理所有会话
     */
    public void clearAllSessions() {
        creationSessions.clear();
        
        if (plugin.getConfigManager().isDebugEnabled()) {
            plugin.getLogger().info("Cleared all GUI sessions");
        }
    }
    
    /**
     * 清理所有会话
     */
    public void cleanup() {
        creationSessions.clear();
    }
}
