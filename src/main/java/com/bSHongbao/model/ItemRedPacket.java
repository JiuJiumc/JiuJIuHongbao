package com.bSHongbao.model;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 物品红包。每份至少包含一个物品，所有状态变更均在对象锁内完成。
 */
public final class ItemRedPacket {
    private final String id = UUID.randomUUID().toString();
    private final String senderId;
    private final String senderName;
    private final ItemStack template;
    private final int totalItems;
    private final int totalCount;
    private final long createTime = System.currentTimeMillis();
    private final long expireTime;
    private final Deque<Integer> amounts;
    private final Map<String, Integer> claimedPlayers = new HashMap<>();
    private final Set<String> pending = new HashSet<>();
    private boolean expired;

    public ItemRedPacket(String senderId, String senderName, ItemStack source,
                         int totalCount, long expireTimeMinutes) {
        if (source == null || source.getType() == Material.AIR || source.getAmount() <= 0
                || totalCount < 1 || totalCount > source.getAmount() || expireTimeMinutes <= 0) {
            throw new IllegalArgumentException("Invalid item packet");
        }
        this.senderId = senderId;
        this.senderName = senderName;
        this.template = source.clone();
        this.totalItems = source.getAmount();
        this.totalCount = totalCount;
        this.expireTime = createTime + Math.multiplyExact(expireTimeMinutes, 60_000L);

        List<Integer> generated = new ArrayList<>(totalCount);
        int base = totalItems / totalCount;
        int remainder = totalItems % totalCount;
        for (int i = 0; i < totalCount; i++) generated.add(base + (i < remainder ? 1 : 0));
        this.amounts = new ArrayDeque<>(generated);
    }

    public synchronized ItemStack claim(String playerId) {
        if (isExpired() || senderId.equals(playerId) || claimedPlayers.containsKey(playerId)
                || amounts.isEmpty()) return null;
        int amount = amounts.removeFirst();
        claimedPlayers.put(playerId, amount);
        pending.add(playerId);
        ItemStack result = template.clone();
        result.setAmount(amount);
        return result;
    }

    public synchronized void settle(String playerId, boolean delivered) {
        if (!pending.remove(playerId)) throw new IllegalStateException("Unknown item claim");
        if (!delivered) {
            Integer amount = claimedPlayers.remove(playerId);
            if (amount != null) amounts.addLast(amount);
        }
    }

    public synchronized boolean closeIfIdle() {
        if (!pending.isEmpty() || expired) return false;
        expired = true;
        return true;
    }

    public synchronized boolean isExpired() {
        return expired || System.currentTimeMillis() > expireTime;
    }

    public synchronized ItemStack getRemainingStack() {
        int amount = amounts.stream().mapToInt(Integer::intValue).sum();
        if (amount <= 0) return null;
        ItemStack result = template.clone();
        result.setAmount(amount);
        return result;
    }

    public synchronized boolean isFullyClaimed() {
        return pending.isEmpty() && amounts.isEmpty();
    }

    public synchronized int getRemainingCount() {
        return amounts.size();
    }

    public synchronized int getRemainingItems() {
        return amounts.stream().mapToInt(Integer::intValue).sum();
    }

    public synchronized Map<String, Integer> getClaimedPlayers() {
        return new HashMap<>(claimedPlayers);
    }

    public String getItemDisplayName() {
        ItemMeta meta = template.getItemMeta();
        if (meta != null && meta.hasDisplayName() && meta.getDisplayName() != null
                && !meta.getDisplayName().isBlank()) return meta.getDisplayName();
        return template.getType().name();
    }

    public String getId() { return id; }
    public String getSenderId() { return senderId; }
    public String getSenderName() { return senderName; }
    public ItemStack getTemplate() { return template.clone(); }
    public int getTotalItems() { return totalItems; }
    public int getTotalCount() { return totalCount; }
    public long getCreateTime() { return createTime; }
    public long getExpireTime() { return expireTime; }
}
