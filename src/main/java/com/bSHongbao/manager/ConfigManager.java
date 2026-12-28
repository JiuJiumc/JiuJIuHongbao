package com.bSHongbao.manager;

import com.bSHongbao.JiuJIuHongbao;
import org.bukkit.ChatColor;
import org.bukkit.configuration.file.FileConfiguration;

import java.math.BigDecimal;

/**
 * 配置管理器
 * Configuration Manager
 */
public class ConfigManager {
    private final JiuJIuHongbao plugin;
    private volatile FileConfiguration config;
    private static final String PLAYER_MAX = "redpacket.player-max-total-amount";

    private static final java.util.regex.Pattern AMOUNT =
            java.util.regex.Pattern.compile("[0-9]{1,10}(?:[.][0-9]{1,2})?");

    public BigDecimal playerMaxTotal() {
        String value = config.getString(PLAYER_MAX, "100");
        if (AMOUNT.matcher(value).matches()) {
            BigDecimal cap = new BigDecimal(value);
            if (cap.signum() > 0) return cap;
        }
        throw new IllegalArgumentException(PLAYER_MAX + " 应为正数，整数最多十位，小数最多两位");
    }

    public boolean exceedsPlayerMax(boolean op, BigDecimal total) {
        return !op && total.compareTo(playerMaxTotal()) > 0;
    }

    public boolean canSendItems(boolean op) {
        return op && itemPacketsEnabled();
    }

    public String itemDenial() {
        return itemPacketsEnabled() ? "item-op-only" : "item-disabled";
    }
    public net.kyori.adventure.text.Component render(String message) {
        return com.bSHongbao.Coin.render(message.replace("金币", "{coin}"), config.getBoolean("coin-icon", true));
    }

    public boolean broadcastUnluckiest() { return config.getBoolean("redpacket.broadcast-unluckiest", true); }
    public boolean broadcastWinner() { return config.getBoolean("redpacket.broadcast-winner", true); }
    public boolean broadcastClaims() { return config.getBoolean("redpacket.broadcast-claims", false); }
    public int capacity() { return Math.clamp(config.getInt("redpacket.capacity", 512), 1, 1024); }
    
    public ConfigManager(JiuJIuHongbao plugin) {
        this.plugin = plugin;
        loadConfig();
    }

    /**
     * 加载配置文件
     */
    public void loadConfig() {
        plugin.saveDefaultConfig();
        try {
            reloadConfig();
        } catch (Exception e) {
            // Bukkit reloadConfig() can silently fall back to permissive defaults on malformed YAML.
            throw new IllegalStateException("无法读取红包 config.yml，已停止启用，请检查配置。", e);
        }

        plugin.getLogger().info("Configuration loaded successfully");
    }
    
    /**
     * 重新加载配置
     */
    public synchronized void reloadConfig() throws Exception {
        var next = new org.bukkit.configuration.file.YamlConfiguration();
        next.load(new java.io.File(plugin.getDataFolder(), "config.yml"));
        if (config == null) {
            var defaults = new org.bukkit.configuration.file.YamlConfiguration();
            try (var in = new java.io.InputStreamReader(plugin.getResource("config.yml"), java.nio.charset.StandardCharsets.UTF_8)) {
                defaults.load(in);
            }
            next.setDefaults(defaults);
        } else next.setDefaults(config.getDefaults());
        var candidate = new ConfigManager(plugin, next);
        if (candidate.playerMaxTotal().compareTo(candidate.getMinTotalAmount()) < 0)
            plugin.getLogger().warning(PLAYER_MAX + " 低于红包最低金额，普通玩家将无法发送金额红包。");
        if (!candidate.validateConfig()) throw new IllegalArgumentException("Invalid configuration");
        if (candidate.itemFlag() == null)
            plugin.getLogger().warning("redpacket.item-packets.enabled 应为 true 或 false，本次已关闭物品红包发送。");
        config = next;
    }

    /** Keep one menu on one validated configuration throughout a concurrent reload. */
    public ConfigManager snapshot() {
        return new ConfigManager(plugin, config);
    }

    ConfigManager(JiuJIuHongbao plugin, FileConfiguration source) {
        this.plugin = plugin;
        this.config = source;
    }
    
    /**
     * 获取最小红包总金额
     */
    public BigDecimal getMinTotalAmount() {
        double amount = config.getDouble("redpacket.min-total-amount", 10.0);
        return BigDecimal.valueOf(amount);
    }
    
    /**
     * 获取最大红包份数
     */
    public int getMaxPacketCount() {
        return config.getInt("redpacket.max-packet-count", 50);
    }
    
    /**
     * 获取红包过期时间（分钟）
     */
    public long getExpirationMinutes() {
        return config.getLong("redpacket.expiration-minutes", 5);
    }
    
    /**
     * 获取最小单个红包金额
     */
    public BigDecimal getMinSingleAmount() {
        double amount = config.getDouble("redpacket.min-single-amount", 0.01);
        return BigDecimal.valueOf(amount);
    }
    
    /**
     * 获取消息前缀
     */
    public String getPrefix() {
        String prefix = config.getString("messages.prefix", "&6[红包] &r");
        return ChatColor.translateAlternateColorCodes('&', prefix);
    }

    public String getSimplePrefix() {
        return config.getString("messages.simple-prefix", "&6[红包] &r");
    }
    
    /**
     * 获取GUI标题
     */
    public String getGuiTitle() {
        String title = config.getString("messages.gui.main-title", "&c&l红包系统");
        return ChatColor.translateAlternateColorCodes('&', title);
    }
    
    /**
     * 获取消息并格式化
     */
    public String getMessage(String path) {
        String message = withDefault(path, defaultMessage(path));
        if (message.contains("{playerMax}"))
            message = message.replace("{playerMax}", playerMaxTotal().stripTrailingZeros().toPlainString());
        return getPrefix() + ChatColor.translateAlternateColorCodes('&', message)
                .replace("{min}", getMinTotalAmount().stripTrailingZeros().toPlainString())
                .replace("{max}", String.valueOf(getMaxPacketCount()));
    }
    
    /**
     * 获取消息并替换占位符
     */
    public String getMessage(String path, String... replacements) {
        String message = getMessage(path);
        
        // 替换占位符
        for (int i = 0; i < replacements.length; i += 2) {
            if (i + 1 < replacements.length) {
                message = message.replace(replacements[i], replacements[i + 1]);
            }
        }
        
        return message;
    }
    
    /**
     * 获取原始消息（不带前缀）
     */
    public String getRawMessage(String path) {
        String message = withDefault(path, defaultMessage(path));
        return ChatColor.translateAlternateColorCodes('&', message);
    }
    
    /**
     * 获取物品材质
     */
    public String getItemMaterial(String path) {
        return withDefault(path, "items.item-packet.material".equals(path) ? "CHEST" : "STONE");
    }
    
    /**
     * 获取物品名称
     */
    public String getItemName(String path) {
        String fallback = "items.item-packet.name".equals(path) ? "&b&l物品红包" : "Unknown Item";
        String name = withDefault(path, fallback);
        return ChatColor.translateAlternateColorCodes('&', name);
    }
    
    /**
     * 获取物品描述
     */
    public String[] getItemLore(String path) {
        java.util.List<String> loreList = config.getStringList(path);
        if (loreList.isEmpty() && "items.item-packet.lore".equals(path)) {
            loreList = java.util.List.of("&7发送当前主手的整组物品", "&7领取时直接放入背包", "", "&e点击选择");
        }
        String[] lore = new String[loreList.size()];
        
        for (int i = 0; i < loreList.size(); i++) {
            lore[i] = ChatColor.translateAlternateColorCodes('&', loreList.get(i));
        }
        
        return lore;
    }

    // The Bukkit overload with an explicit fallback skips the bundled defaults.
    private String withDefault(String path, String fallback) {
        String value = config.getString(path);
        if (path.startsWith("messages.agreement.") && (value == null || ChatColor.stripColor(
                ChatColor.translateAlternateColorCodes('&', value)).isBlank())) return fallback;
        return value == null ? fallback : value;
    }

    private String defaultMessage(String path) {
        return switch (path) {
            case "messages.chat.unluckiest" -> "&d非酋之王 {unluckiest} &7· {sender} 的拼手气红包 &f{amount} {coin}";
            case "messages.agreement.summary" -> "&e物品红包发送协议 &8· &f{item} &7× &e{amount} &7共 &e{count} &7份";
            case "messages.agreement.warning" -> "&c若发出的物品严重影响萌新的游戏进度，&c&l你的岛屿将被删除。";
            case "messages.agreement.timeout" -> "&7请在 &e{seconds} 秒&7内确认，超时自动取消。";
            case "messages.agreement.accept" -> "&a&l[同意发出]";
            case "messages.agreement.cancel" -> "&c&l[取消发出]";
            case "messages.agreement.accept-hover" -> "&a我已阅读并同意协议，发出主手整组物品。";
            case "messages.agreement.cancel-hover" -> "&7取消本次发送，保留主手物品。";
            case "messages.errors.item-confirm-expired" -> "&7此确认已失效。如需重新发送，请输入 &e/hb&7。";
            case "messages.success.item-cancelled" -> "&7已取消发送物品红包，未扣除物品。";
            case "messages.chat.item-packet-sent" -> "&f{player} &7发了物品红包 &f{item} × {amount} &7/ {count} 份  &e[拆红包]";
            case "messages.chat.item-hover" -> "&e点击领取 &f{player} &e的物品红包。每人限领一份。";
            case "messages.chat.item-packet-claimed" -> "&e{claimer} &7领取了 {sender} 的物品红包 &f{item} × {amount}";
            case "messages.chat.item-packet-expired" -> "&7未领取的物品红包已退回，共 &f{item} × {amount}。";
            case "messages.errors.item-changed" -> "&7主手物品、数量或栏位已变化，已取消发送。请重新输入 &e/hb&7。";
            case "messages.errors.item-invalid" -> "&7这组物品无法安全发放，已取消发送。";
            case "messages.errors.item-review" -> "&c物品状态待核对，请联系管理员，暂勿重复操作。";
            case "messages.errors.item-disabled" -> "&7物品红包功能暂未启用。";
            case "messages.errors.no-item" -> "&7请先把要发送的物品放在主手。";
            case "messages.errors.item-count" -> "&7请输入 &e1～{limit} &7之间的整数，或输入取消。";
            case "messages.errors.item-no-space" -> "&7领取失败，你的背包没有足够空间，物品未被扣除。";
            case "messages.success.item-packet-created" -> "&a物品红包已发出 &8· &f{item} &7× &e{amount} &7，共 &e{count} &7份。";
            case "messages.success.item-packet-claimed" -> "&7已领取 &f{item} &7× &e{amount}";
            case "messages.prompts.enter-item-count" -> "&f主手共 &e{amount} &f个，将整组发出。请输入份数 &e1～{limit}&f。";
            default -> "提示暂不可用，请联系管理员。";
        };
    }
    
    /**
     * 获取物品槽位
     */
    public int getItemSlot(String path) {
        var local = config;
        if (!"items.item-packet.slot".equals(path)) return local.getInt(path);
        if (local.contains(path, true)) return local.getInt(path, -1);
        // Old installations may use the centre slot for a money packet.
        int normal = local.getInt("items.normal-packet.slot", 11);
        int lucky = local.getInt("items.lucky-packet.slot", 15);
        for (int candidate : new int[]{13, 12, 14})
            if (candidate != normal && candidate != lucky) return candidate;
        throw new IllegalStateException("No item slot");
    }

    private Boolean itemFlag() {
        var local = config;
        // Configurations from before item packets have no such section.
        if (!local.contains("redpacket.item-packets", true)) return true;
        Object raw = local.get("redpacket.item-packets.enabled", null);
        if (raw instanceof Boolean enabled) return enabled;
        if (raw instanceof String value) {
            if (value.strip().equalsIgnoreCase("true")) return true;
            if (value.strip().equalsIgnoreCase("false")) return false;
        }
        return null;
    }

    public int itemConfirmSeconds() {
        return Math.clamp(config.getInt("redpacket.item-packets.confirm-seconds", 60), 10, 300);
    }

    public boolean itemPacketsEnabled() {
        return Boolean.TRUE.equals(itemFlag());
    }
    
    /**
     * 检查是否启用调试模式
     */
    public boolean isDebugEnabled() {
        return config.getBoolean("debug", false);
    }
    
    /**
     * 获取数据库类型
     */
    public String getDatabaseType() {
        return config.getString("database.type", "file");
    }
    
    /**
     * 获取文件数据库路径
     */
    public String getFileDatabasePath() {
        return config.getString("database.file.path", "data/redpackets.yml");
    }
    
    /**
     * 验证配置完整性
     */
    public boolean validateConfig() {
        boolean valid = true;
        
        // 检查必要的配置项
        if (getMinTotalAmount().compareTo(BigDecimal.ZERO) <= 0) {
            plugin.getLogger().warning("Invalid min-total-amount in config: " + getMinTotalAmount());
            valid = false;
        }
        
        if (getMaxPacketCount() <= 0) {
            plugin.getLogger().warning("Invalid max-packet-count in config: " + getMaxPacketCount());
            valid = false;
        }
        
        if (getExpirationMinutes() <= 0) {
            plugin.getLogger().warning("Invalid expiration-minutes in config: " + getExpirationMinutes());
            valid = false;
        }
        
        if (getMinSingleAmount().compareTo(BigDecimal.ZERO) <= 0) {
            plugin.getLogger().warning("Invalid min-single-amount in config: " + getMinSingleAmount());
            valid = false;
        }
        
        int normal = getItemSlot("items.normal-packet.slot");
        int lucky = getItemSlot("items.lucky-packet.slot");
        int item = getItemSlot("items.item-packet.slot");
        boolean itemValid = !itemPacketsEnabled() || (item >= 0 && item < 27 && normal != item && lucky != item);
        return valid && normal >= 0 && normal < 27 && lucky >= 0 && lucky < 27
            && normal != lucky && itemValid
            && getMaxPacketCount() <= 500 && getExpirationMinutes() <= 10080;
    }
}
