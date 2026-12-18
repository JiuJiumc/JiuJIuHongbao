package com.bSHongbao.gui;

import com.bSHongbao.model.RedPacket;

import java.math.BigDecimal;

/**
 * 红包创建会话
 * Red Packet Creation Session
 */
public class RedPacketCreationSession {
    private final RedPacket.RedPacketType type;
    private final boolean item;
    private final long createTime;
    private volatile Step step;
    private BigDecimal amount;
    
    public RedPacketCreationSession(RedPacket.RedPacketType type) {
        this(type, false);
    }

    private RedPacketCreationSession(RedPacket.RedPacketType type, boolean item) {
        this.type = type;
        this.item = item;
        this.createTime = System.currentTimeMillis();
        this.step = item ? Step.WAITING_FOR_ITEM_COUNT : Step.WAITING_FOR_AMOUNT;
    }

    public static RedPacketCreationSession item() {
        return new RedPacketCreationSession(null, true);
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

    public boolean isItem() {
        return item;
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
