package com.bSHongbao.model;

import com.bSHongbao.manager.Ledger.Payload;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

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
    private final Payload template;
    private final Component displayName;
    private final int totalItems;
    private final int totalCount;
    private final long createTime = System.currentTimeMillis();
    private final long expireTime;
    private final Deque<Integer> amounts;
    private final Map<String, Integer> claimedPlayers = new HashMap<>();
    private final Set<String> pending = new HashSet<>();
    private boolean expired;

    public ItemRedPacket(String senderId, String senderName, Payload template, String displayName,
                         int totalItems, int totalCount, long expireTimeMinutes) {
        this(senderId, senderName, template, totalItems, totalCount, expireTimeMinutes,
                displayName == null ? null : Component.text(displayName));
    }

    public ItemRedPacket(String senderId, String senderName, Payload template, int totalItems,
                         int totalCount, long expireTimeMinutes, Component displayName) {
        if (template == null || totalCount < 1 || totalCount > totalItems || totalCount > 500
                || expireTimeMinutes <= 0 || expireTimeMinutes > 10080) {
            throw new IllegalArgumentException("Invalid item packet");
        }
        this.senderId = senderId;
        this.senderName = senderName;
        this.template = template;
        this.displayName = displayName;
        this.totalItems = totalItems;
        this.totalCount = totalCount;
        this.expireTime = createTime + Math.multiplyExact(expireTimeMinutes, 60_000L);

        List<Integer> generated = new ArrayList<>(totalCount);
        int base = totalItems / totalCount;
        int remainder = totalItems % totalCount;
        for (int i = 0; i < totalCount; i++) generated.add(base + (i < remainder ? 1 : 0));
        this.amounts = new ArrayDeque<>(generated);
    }

    public synchronized Integer claim(String playerId) {
        if (isExpired() || senderId.equals(playerId) || claimedPlayers.containsKey(playerId)
                || amounts.isEmpty()) return null;
        int amount = amounts.removeFirst();
        claimedPlayers.put(playerId, amount);
        pending.add(playerId);
        return amount;
    }

    public synchronized void settle(String playerId, boolean delivered) {
        if (!pending.remove(playerId)) throw new IllegalStateException("Unknown item claim");
        if (!delivered) {
            Integer amount = claimedPlayers.remove(playerId);
            if (amount != null) amounts.addFirst(amount);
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

    // A reserved last share may yet be returned if delivery fails.
    public synchronized boolean hasSettledClaim(String playerId) {
        return claimedPlayers.containsKey(playerId) && !pending.contains(playerId);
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

    public Component getItemLabel() { return displayName; }
    public String getItemDisplayName() {
        return displayName == null ? null : PlainTextComponentSerializer.plainText().serialize(displayName);
    }

    public String getId() { return id; }
    public String getSenderId() { return senderId; }
    public String getSenderName() { return senderName; }
    public Payload getTemplate() { return template; }
    public int getTotalItems() { return totalItems; }
    public int getTotalCount() { return totalCount; }
    public long getCreateTime() { return createTime; }
    public long getExpireTime() { return expireTime; }
}
