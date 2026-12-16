package com.bSHongbao;

import com.bSHongbao.command.RedPacketCommand;
import com.bSHongbao.listener.PlayerListener;
import com.bSHongbao.manager.*;
import com.bSHongbao.gui.RedPacketGUI;
import com.bSHongbao.task.RedPacketTask;
import com.bSHongbao.util.PlgColor;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

public final class JiuJIuHongbao extends JavaPlugin {
    
    // 管理器实例
    private ConfigManager configManager;
    private EconomyManager economyManager;
    private RedPacketManager redPacketManager;
    private ChatManager chatManager;
    private RedPacketGUI redPacketGUI;
    
    // 任务实例
    private RedPacketTask redPacketTask;
    
    // Vault Economy
    private Economy economy;
    private AutoCloseable bridge;
    private volatile boolean unloading;
    private final java.util.Set<java.util.UUID> viewers = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public synchronized boolean opening(java.util.UUID id) {
        if (unloading) return false;
        viewers.add(id);
        return true;
    }
    public void closed(java.util.UUID id) { viewers.remove(id); }
    public boolean unloading() { return unloading; }

    private synchronized boolean canUnload() {
        if (unloading) return true;
        redPacketGUI.expireSessions();
        if (!viewers.isEmpty() || redPacketGUI.hasSessions() || !redPacketManager.pauseIfIdle()) {
            getLogger().warning("请先关闭红包界面、取消输入，等红包领完或过期且交易结束后再重载。");
            return false;
        }
        unloading = true;
        return true;
    }

    private void installBridge() {
        var hook = new PlugManBridge(this, this::canUnload);
        hook.install();
        bridge = hook;
        getLogger().info("PlugManX 3.2.1 安全卸载检查已注册");
    }

    @Override
    public void onEnable() {
        // 检查Vault插件
        getLogger().info("Folia=" + com.bSHongbao.util.SchedulerCompat.folia());
        if (!setupEconomy()) {
            getLogger().severe("未找到Vault插件或经济插件！插件将被禁用。");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        
        // 初始化配置管理器
        configManager = new ConfigManager(this);
        if (!configManager.validateConfig()) {
            getLogger().severe("配置文件验证失败！插件将被禁用。");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        PlgColor.init(this);

        // 初始化其他管理器
        economyManager = new EconomyManager(this);
        redPacketManager = new RedPacketManager(this);
        chatManager = new ChatManager(this);
        redPacketGUI = new RedPacketGUI(this);
        
        // 注册命令
        RedPacketCommand commandExecutor = new RedPacketCommand(this);
        getCommand("hongbao").setExecutor(commandExecutor);
        getCommand("jiujiuhongbao_claim").setExecutor((sender, command, label, args) -> {
            if (sender instanceof org.bukkit.entity.Player player && args.length == 1
                    && player.hasPermission("bshongbao.use"))
                return chatManager.handleClaimCommand(player, args[0]);
            return true;
        });
        getCommand("hongbao").setTabCompleter(commandExecutor);
        getCommand("jiujiuhongbao_claim").setTabCompleter((s, c, a, args) -> java.util.List.of());
        
        // 注册事件监听器
        getServer().getPluginManager().registerEvents(new PlayerListener(this), this);
        
        // 启动定时任务
        redPacketTask = new RedPacketTask(this);
        redPacketTask.start();
        if (getServer().getPluginManager().isPluginEnabled("PlugManX")) installBridge();
        
        getLogger().info("JiuJIuHongbao 插件已启用！版本: " + getDescription().getVersion());
        
        if (configManager.isDebugEnabled()) {
            getLogger().info("调试模式已启用");
        }
    }

    @Override
    public void onDisable() {
        unloading = true;
        if (bridge != null) {
            try { bridge.close(); } catch (Exception e) { getLogger().warning(e.toString()); }
            bridge = null;
        }
        viewers.clear();
        org.bukkit.event.HandlerList.unregisterAll(this);
        getServer().getAsyncScheduler().cancelTasks(this);
        getServer().getGlobalRegionScheduler().cancelTasks(this);
        // 停止定时任务
        if (redPacketTask != null) {
            redPacketTask.stop();
        }
        
        // 处理所有过期红包的退款
        if (redPacketManager != null) {
            redPacketManager.processAllRefunds();
        }
        
        // 清理GUI会话
        if (redPacketGUI != null) {
            redPacketGUI.clearAllSessions();
        }
        
        getLogger().info("JiuJIuHongbao 插件已禁用！");
    }
    
    /**
     * 设置Vault经济系统
     */
    private boolean setupEconomy() {
        if (getServer().getPluginManager().getPlugin("Vault") == null) {
            return false;
        }
        
        RegisteredServiceProvider<Economy> rsp = getServer().getServicesManager().getRegistration(Economy.class);
        if (rsp == null) {
            return false;
        }
        
        economy = rsp.getProvider();
        if (economy != null) getLogger().info("Vault provider=" + economy.getName());
        return economy != null;
    }
    
    // Getter方法
    public ConfigManager getConfigManager() {
        return configManager;
    }
    
    public EconomyManager getEconomyManager() {
        return economyManager;
    }
    
    public RedPacketManager getRedPacketManager() {
        return redPacketManager;
    }
    
    public ChatManager getChatManager() {
        return chatManager;
    }
    
    public RedPacketGUI getRedPacketGUI() {
        return redPacketGUI;
    }
    
    public Economy getEconomy() {
        return economy;
    }
}
