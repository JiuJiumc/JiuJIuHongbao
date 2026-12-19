package com.bSHongbao.gui;

import com.bSHongbao.model.RedPacket;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.ConcurrentMap;
import org.bukkit.inventory.ItemStack;

/**
 * 红包创建会话
 * Red Packet Creation Session
 */
public class RedPacketCreationSession {
    private final RedPacket.RedPacketType type;
    private final ItemStack stack;
    private final int slot;
    private final long createTime = System.currentTimeMillis();
    private final Confirmation confirmation;

    public record Confirmation(String token, int count, int seconds) {}
    private volatile Step step;
    private BigDecimal amount;
    
    public RedPacketCreationSession(RedPacket.RedPacketType type) {
        this(type, -1, null);
    }

    private RedPacketCreationSession(RedPacket.RedPacketType type, int slot, ItemStack stack) {
        this.type = type;
        this.slot = slot;
        this.stack = stack == null ? null : stack.clone();
        this.confirmation = null;
        this.step = stack != null ? Step.WAITING_FOR_ITEM_COUNT : Step.WAITING_FOR_AMOUNT;
    }

    private RedPacketCreationSession(RedPacketCreationSession selection, int count, int seconds) {
        if (selection.step != Step.WAITING_FOR_ITEM_COUNT || count < 1 || count > selection.stack.getAmount())
            throw new IllegalArgumentException("Invalid item selection");
        this.type = null;
        this.slot = selection.slot;
        this.stack = selection.stack; // Private snapshot, never mutated or exposed.
        this.confirmation = new Confirmation(UUID.randomUUID().toString(), count, seconds);
        this.step = Step.WAITING_FOR_ITEM_CONFIRM;
    }

    public RedPacketCreationSession pending(int count, int seconds) {
        return new RedPacketCreationSession(this, count, seconds);
    }

    public Confirmation confirmation() { return confirmation; }

    /** Consume exactly the displayed request. A stale button cannot remove its replacement. */
    public static RedPacketCreationSession consume(ConcurrentMap<UUID, RedPacketCreationSession> sessions,
                                                    UUID owner, String token) {
        var current = sessions.get(owner);
        if (current == null || current.confirmation == null || !current.confirmation.token().equals(token)
                || !sessions.remove(owner, current) || current.isExpired()) return null;
        return current;
    }

    public static RedPacketCreationSession item(int slot, ItemStack stack) {
        return new RedPacketCreationSession(null, slot, stack);
    }
    
    /**
     * 会话步骤枚举
     */
    public enum Step {
        WAITING_FOR_AMOUNT,
        WAITING_FOR_COUNT,
        WAITING_FOR_ITEM_COUNT,
        WAITING_FOR_ITEM_CONFIRM
    }
    
    // Getters and Setters
    public RedPacket.RedPacketType getType() {
        return type;
    }

    public boolean matches(int currentSlot, ItemStack held) {
        return com.bSHongbao.manager.ItemDelivery.matches(slot, stack, currentSlot, held);
    }
    
    public long getCreateTime() {
        return createTime;
    }
    
    public Step getStep() {
        return step;
    }
    
    public void setStep(Step step) {
        this.step = step;
    }
    
    public BigDecimal getAmount() {
        return amount;
    }
    
    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }
    
    /**
     * 输入限时 5 分钟，待确认阶段单独计时
     */
    public boolean isExpired() {
        long seconds = confirmation == null ? 300 : confirmation.seconds();
        return System.currentTimeMillis() - createTime >= seconds * 1000L;
    }
}
