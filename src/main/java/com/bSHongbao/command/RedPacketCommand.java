package com.bSHongbao.command;

import com.bSHongbao.JiuJIuHongbao;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * 红包命令处理器
 * Red Packet Command Handler
 */
public class RedPacketCommand implements CommandExecutor, TabCompleter {
    private final JiuJIuHongbao plugin;
    
    public RedPacketCommand(JiuJIuHongbao plugin) {
        this.plugin = plugin;
    }
    
    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, String[] args) {
        if ((sender instanceof org.bukkit.command.ConsoleCommandSender ||
                sender instanceof org.bukkit.command.RemoteConsoleCommandSender)
                && args.length > 0 && args[0].equalsIgnoreCase("review")) {
            plugin.getRedPacketManager().reconcile(args, sender::sendMessage);
            return true;
        }
        if ((sender instanceof org.bukkit.command.ConsoleCommandSender ||
                sender instanceof org.bukkit.command.RemoteConsoleCommandSender)
                && args.length > 0 && args[0].equalsIgnoreCase("system")) {
            Player target = args.length == 2 ? org.bukkit.Bukkit.getPlayerExact(args[1]) : null;
            if (target == null) {
                sender.sendMessage("请使用 hb system <在线玩家名>");
                return true;
            }
            com.bSHongbao.util.SchedulerCompat.runEntityTask(plugin, target,
                    () -> plugin.getRedPacketManager().gift(target),
                    () -> plugin.getLogger().warning("玩家已离线，系统红包未发放。"));
            sender.sendMessage("系统红包已排队，请查看日志。");
            return true;
        }
        // 检查是否为玩家
        if (!(sender instanceof Player)) {
            sender.sendMessage(plugin.getConfigManager().getMessage("messages.help.console"));
            return true;
        }
        
        Player player = (Player) sender;
        
        // 检查权限
        if (!player.hasPermission("bshongbao.use")) {
            player.sendMessage(plugin.getConfigManager().getMessage("messages.errors.no-permission"));
            return true;
        }
        
        // The confirmation belongs to an existing item session, including when cancelling.
        if (args.length == 3 && args[0].equalsIgnoreCase("itemconfirm")
                && ("accept".equals(args[2]) || "cancel".equals(args[2]))) {
            plugin.getRedPacketGUI().confirmItem(player, args[1], "accept".equals(args[2]));
            return true;
        }

        // 检查经济系统
        if (!plugin.getEconomyManager().isEconomyEnabled()) {
            player.sendMessage(plugin.getConfigManager().getMessage("messages.errors.economy"));
            return true;
        }
        
        // 处理命令参数
        if (args.length == 0) {
            handleOpenCommand(player);
            return true;
        }
        
        String subCommand = args[0].toLowerCase();
        
        switch (subCommand) {
            case "open":
                handleOpenCommand(player);
                break;
            case "reload":
                handleReloadCommand(player);
                break;
            case "info":
                handleInfoCommand(player);
                break;
            case "help":
                sendHelpMessage(player);
                break;
            default:
                player.sendMessage(plugin.getConfigManager().getMessage("messages.errors.command"));
                break;
        }
        
        return true;
    }
    
    /**
     * 处理open命令
     */
    private void handleOpenCommand(Player player) {
        plugin.getRedPacketGUI().openMainGUI(player);
        
        if (plugin.getConfigManager().isDebugEnabled()) {
            plugin.getLogger().info("Player " + player.getName() + " opened red packet GUI");
        }
    }
    
    /**
     * 处理reload命令
     */
    private void handleReloadCommand(Player player) {
        if (!player.hasPermission("bshongbao.admin")) {
            player.sendMessage(plugin.getConfigManager().getMessage("messages.errors.no-permission"));
            return;
        }
        
        var id = player.getUniqueId();
        com.bSHongbao.util.SchedulerCompat.async(plugin, () -> {
            String key;
            try {
                plugin.getConfigManager().reloadConfig();
                plugin.getRedPacketGUI().clearAllSessions();
                key = "messages.success.reload-success";
            } catch (Exception e) {
                plugin.getLogger().warning(e.toString());
                key = "messages.errors.reload-error";
            }
            var target = org.bukkit.Bukkit.getPlayer(id);
            String message = plugin.getConfigManager().getMessage(key);
            if (target != null && plugin.isEnabled())
                com.bSHongbao.util.SchedulerCompat.runEntityTask(plugin, target,
                    () -> target.sendMessage(message), null);
        });
    }
    
    /**
     * 处理info命令
     */
    private void handleInfoCommand(Player player) {
        if (!player.hasPermission("bshongbao.admin")) {
            player.sendMessage(plugin.getConfigManager().getMessage("messages.errors.no-permission"));
            return;
        }
        
        int activePackets = plugin.getRedPacketManager().getActivePacketCount();
        int pendingRefunds = plugin.getRedPacketManager().getPendingRefundCount(player.getUniqueId().toString());
        
        player.sendMessage(plugin.getConfigManager().getMessage("messages.help.info",
                "{active}", String.valueOf(activePackets), "{refunds}", String.valueOf(pendingRefunds),
                "{version}", plugin.getPluginMeta().getVersion(), "{economy}", plugin.getEconomy().getName()));
    }

    private void sendHelpMessage(Player player) {
        var c = plugin.getConfigManager();
        player.sendMessage(c.getMessage(player.isOp() ? "messages.help.open" : "messages.help.open-player"));
        player.sendMessage(c.getMessage("messages.help.claim"));
        if (player.hasPermission("bshongbao.admin")) player.sendMessage(c.getMessage("messages.help.admin"));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1 || !sender.hasPermission("bshongbao.use")) return List.of();
        boolean console = sender instanceof org.bukkit.command.ConsoleCommandSender
                || sender instanceof org.bukkit.command.RemoteConsoleCommandSender;
        return suggestions(args[0], sender.hasPermission("bshongbao.admin"), console);
    }

    static List<String> suggestions(String input, boolean admin, boolean console) {
        List<String> names = console ? List.of("review") : admin
                ? List.of("open", "help", "reload", "info") : List.of("open", "help");
        String prefix = input.toLowerCase(java.util.Locale.ROOT);
        return names.stream().filter(name -> name.startsWith(prefix))
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
    }
}
