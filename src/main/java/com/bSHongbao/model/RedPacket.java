package com.bSHongbao.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * 红包数据模型
 * Red Packet Data Model
 */
public class RedPacket {
    private final String id;
    private final String senderId;
    private final String senderName;
    private final RedPacketType type;
    private final BigDecimal totalAmount;
    private final int totalCount;
    private final long createTime;
    private final long expireTime;
    private final Deque<BigDecimal> amounts;
    private final Map<String, BigDecimal> claimedPlayers;
    private boolean expired;
    
    public RedPacket(String senderId, String senderName, RedPacketType type, 
                    BigDecimal totalAmount, int totalCount, long expireTimeMinutes, int scale, BigDecimal minimum) {
        if (totalCount < 1 || totalCount > 500 || minimum.signum() <= 0 || scale < 0 || scale > 2)
            throw new IllegalArgumentException();
        this.id = UUID.randomUUID().toString();
        this.senderId = senderId;
        this.senderName = senderName;
        this.type = type;
        this.totalAmount = totalAmount.setScale(2, RoundingMode.HALF_UP);
        this.totalCount = totalCount;
        this.createTime = System.currentTimeMillis();
        this.expireTime = this.createTime + (expireTimeMinutes * 60 * 1000);
        List<BigDecimal> generated = new ArrayList<>();
        this.claimedPlayers = new HashMap<>();
        this.expired = false;
        
        long units = totalAmount.movePointRight(scale).longValueExact();
        long floor = minimum.movePointRight(scale).setScale(0, RoundingMode.UP).longValueExact();
        if (units < Math.multiplyExact(floor, totalCount)) throw new IllegalArgumentException();
        for (int left = totalCount; left > 0; left--) {
            long share = units / left;
            if (type == RedPacketType.LUCKY && left > 1) {
                long ceiling = Math.min(2 * share, units - floor * (left - 1));
                share = java.util.concurrent.ThreadLocalRandom.current().nextLong(floor, ceiling + 1);
            }
            generated.add(BigDecimal.valueOf(share, scale));
            units -= share;
        }
        if (type == RedPacketType.LUCKY) Collections.shuffle(generated);
        this.amounts = new ArrayDeque<>(generated);
    }

    private final Set<String> pending = new HashSet<>();
    public synchronized BigDecimal claim(String playerId) {
        if (isExpired() || senderId.equals(playerId) || claimedPlayers.containsKey(playerId)
                || (senderId.startsWith("system:") && !senderId.equals("system:" + playerId))
                || amounts.isEmpty()) return null;
        BigDecimal amount = amounts.removeFirst();
        claimedPlayers.put(playerId, amount);
        pending.add(playerId);
        return amount;
    }

    public record Winner(String name, BigDecimal amount) {}
    private Winner best;
    private Winner lowest;

    public synchronized Winner unluckiest() {
        if (uncertain || !isFullyClaimed() || lowest == null || lowest.amount().compareTo(best.amount()) == 0)
            return null;
        return lowest;
    }

    private boolean uncertain;

    // Only the ledger worker completes payouts. Return the result on the last confirmed share.
    public synchronized Winner finishClaim(String id, String name, Boolean paid) {
        settle(id, !Boolean.FALSE.equals(paid));
        if (type != RedPacketType.LUCKY) return null;
        if (paid == null) uncertain = true;
        if (uncertain || !Boolean.TRUE.equals(paid)) return null;
        BigDecimal amount = claimedPlayers.get(id);
        if (best == null || amount.compareTo(best.amount()) > 0) best = new Winner(name, amount);
        if (lowest == null || amount.compareTo(lowest.amount()) < 0) lowest = new Winner(name, amount);
        return isFullyClaimed() ? best : null;
    }

    public synchronized void settle(String playerId, boolean paid) {
        if (!pending.remove(playerId)) throw new IllegalStateException();
        if (!paid) {
            BigDecimal amount = claimedPlayers.remove(playerId);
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
    
    /**
     * 设置为过期
     */
    public synchronized void setExpired() {
        this.expired = true;
    }
    
    /**
     * 获取剩余金额
     */
    public synchronized BigDecimal getRemainingAmount() {
        BigDecimal claimedAmount = claimedPlayers.values().stream()
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return totalAmount.subtract(claimedAmount);
    }
    
    /**
     * 获取剩余份数
     */
    public synchronized int getRemainingCount() {
        return totalCount - claimedPlayers.size();
    }
    
    // A reserved last share may yet be returned if delivery fails.
    public synchronized boolean hasSettledClaim(String playerId) {
        return claimedPlayers.containsKey(playerId) && !pending.contains(playerId);
    }

    public synchronized boolean isFullyClaimed() {
        return pending.isEmpty() && amounts.isEmpty();
    }
    
    // Getters
    public String getId() { return id; }
    public String getSenderId() { return senderId; }
    public String getSenderName() { return senderName; }
    public RedPacketType getType() { return type; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public int getTotalCount() { return totalCount; }
    public long getCreateTime() { return createTime; }
    public long getExpireTime() { return expireTime; }
    public synchronized Map<String, BigDecimal> getClaimedPlayers() { return new HashMap<>(claimedPlayers); }
    
    /**
     * 红包类型枚举
     */
    public enum RedPacketType {
        NORMAL("普通红包"),
        LUCKY("拼手气红包");
        
        private final String displayName;
        
        RedPacketType(String displayName) {
            this.displayName = displayName;
        }
        
        public String getDisplayName() {
            return displayName;
        }
    }
}
