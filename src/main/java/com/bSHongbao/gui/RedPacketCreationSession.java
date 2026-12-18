package com.bSHongbao.gui;

import com.bSHongbao.model.RedPacket;

import java.math.BigDecimal;
import org.bukkit.inventory.ItemStack;

/**
 * 红包创建会话
 * Red Packet Creation Session
 */
public class RedPacketCreationSession {
    private final RedPacket.RedPacketType type;
    private final ItemStack stack;
    private final int slot;
    private final long createTime;
    private volatile Step step;
    private BigDecimal amount;
    
    public RedPacketCreationSession(RedPacket.RedPacketType type) {
        this(type, -1, null);
    }

    private RedPacketCreationSession(RedPacket.RedPacketType type, int slot, ItemStack stack) {
        this.type = type;
        this.slot = slot;
        this.stack = stack == null ? null : stack.clone();
        this.createTime = System.currentTimeMillis();
        this.step = stack != null ? Step.WAITING_FOR_ITEM_COUNT : Step.WAITING_FOR_AMOUNT;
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
        COMPLETED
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
     * 检查会话是否过期（5分钟）
     */
    public boolean isExpired() {
        return System.currentTimeMillis() - createTime > 5 * 60 * 1000;
    }
}
