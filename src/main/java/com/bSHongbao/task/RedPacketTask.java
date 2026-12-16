package com.bSHongbao.task;

import com.bSHongbao.JiuJIuHongbao;
import com.bSHongbao.model.RedPacket;
import com.bSHongbao.util.SchedulerCompat;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.List;

/**
 * 红包定时任务
 * Red Packet Scheduled Task
 */
public class RedPacketTask {
    private final JiuJIuHongbao plugin;
    private SchedulerCompat.CancellableTask repeatingTask;

    public RedPacketTask(JiuJIuHongbao plugin) {
        this.plugin = plugin;
    }

    public void run() {
        plugin.getRedPacketManager().tick();
        plugin.getRedPacketGUI().expireSessions();
    }

    public void start() {
        // 每30秒运行一次（30 * 20 ticks）
        this.repeatingTask = SchedulerCompat.runAtFixedRateGlobal(plugin, this::run, 20L, 600L);

        if (plugin.getConfigManager().isDebugEnabled()) {
            plugin.getLogger().info("RedPacketTask started with 30-second interval");
        }
    }

    /**
     * 停止定时任务
     */
    public void stop() {
        if (this.repeatingTask != null) {
            try {
                this.repeatingTask.cancel();
            } finally {
                this.repeatingTask = null;
            }

            if (plugin.getConfigManager().isDebugEnabled()) {
                plugin.getLogger().info("RedPacketTask stopped");
            }
        }
    }
}