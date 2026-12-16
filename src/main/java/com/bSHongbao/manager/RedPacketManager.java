package com.bSHongbao.manager;

import com.bSHongbao.JiuJIuHongbao;
import com.bSHongbao.model.RedPacket;
import com.bSHongbao.util.SchedulerCompat;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import java.math.BigDecimal;
import java.util.*;
import java.nio.file.*;
import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;

public final class RedPacketManager {
    private final JiuJIuHongbao plugin;
    private final Map<String, RedPacket> active = new ConcurrentHashMap<>();
    private final Map<UUID, BigDecimal> refunds = new ConcurrentHashMap<>();
    private final Set<UUID> paying = ConcurrentHashMap.newKeySet();
    private final Path ledger;
    private int creating;

    public RedPacketManager(JiuJIuHongbao plugin) {
        this.plugin = plugin;
        ledger = plugin.getDataFolder().toPath().resolve("refunds.txt");
        try {
            if (Files.exists(ledger)) {
                if (Files.size(ledger) > 1000000) throw new IOException("Oversized ledger");
                for (String line : Files.readAllLines(ledger)) {
                    String[] pair = line.split(" ");
                    if (pair.length != 2 || !pair[1].matches("[0-9]{1,16}([.][0-9]{1,2})?"))
                        throw new IOException("Invalid refund");
                    refunds.merge(UUID.fromString(pair[0]), new BigDecimal(pair[1]), BigDecimal::add);
                }
                Files.move(ledger, ledger.resolveSibling("refunds.loaded"), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) { throw new IllegalStateException(e); }
    }

    public RedPacket send(Player player, RedPacket.RedPacketType type, BigDecimal amount, int count) {
        var config = plugin.getConfigManager();
        int digits = plugin.getEconomy().fractionalDigits();
        RedPacket packet;
        try {
            if (amount.compareTo(config.getMinTotalAmount()) < 0 || count > config.getMaxPacketCount())
                throw new IllegalArgumentException();
            packet = new RedPacket(player.getUniqueId().toString(), player.getName(), type,
                amount, count, config.getExpirationMinutes(), digits < 0 ? 2 : Math.min(2, digits),
                config.getMinSingleAmount());
        } catch (ArithmeticException | IllegalArgumentException e) {
            player.sendMessage("§c请检查金额精度、份数和每份最低金额。");
            return null;
        }
        synchronized (this) {
            if (active.size() + creating >= config.capacity() ||
                active.size() + refunds.size() + creating + paying.size() >= 10000) {
                player.sendMessage("§e红包已达上限，请稍后再试。");
                return null;
            }
            creating++;
        }
        try {
            if (!plugin.getEconomyManager().withdraw(player, amount)) {
                player.sendMessage(config.getMessage("messages.errors.insufficient-funds", "{amount}", amount.toPlainString()));
                return null;
            }
            active.put(packet.getId(), packet);
            return packet;
        } finally { synchronized (this) { creating--; } }
    }

    public RedPacket getRedPacket(String id) { return active.get(id); }
    public int getActivePacketCount() { return active.size(); }
    public int getPendingRefundCount(String id) { return refunds.containsKey(UUID.fromString(id)) ? 1 : 0; }

    public void finish(RedPacket packet, String player, boolean paid) {
        packet.settle(player, paid);
        if (packet.isFullyClaimed()) active.remove(packet.getId(), packet);
    }

    private void close(RedPacket packet) {
        if (!packet.closeIfIdle()) return;
        BigDecimal rest = packet.getRemainingAmount();
        if (rest.signum() > 0)
            refunds.merge(UUID.fromString(packet.getSenderId()), rest, BigDecimal::add);
        active.remove(packet.getId(), packet);
    }

    public void tick() {
        active.values().forEach(p -> { if (p.isExpired()) close(p); });
        refunds.keySet().forEach(id -> {
            Player player = Bukkit.getPlayer(id);
            if (player != null) SchedulerCompat.runEntityTask(plugin, player, () -> processRefund(player), null);
        });
    }

    public void processRefund(Player player) {
        UUID id = player.getUniqueId();
        if (!paying.add(id)) return;
        try {
            BigDecimal sum = refunds.remove(id);
            if (sum == null) return;
            // Vault exceptions have unknown outcome. Quarantine instead of paying twice.
            boolean paid = true;
            try {
                paid = plugin.getEconomyManager().deposit(player, sum);
            } finally {
                if (!paid) refunds.merge(id, sum, BigDecimal::add);
            }
            if (paid) plugin.getChatManager().sendExpirationNotice(player, sum);
        } finally { paying.remove(id); }
    }

    public void processAllRefunds() {
        active.values().forEach(this::close);
        if (!active.isEmpty() || !paying.isEmpty() || creating != 0)
            plugin.getLogger().severe("Transactions still in flight at shutdown. Check Vault ledger.");
        Path temp = ledger.resolveSibling("refunds.tmp");
        try {
            Files.write(temp, refunds.entrySet().stream()
                .map(e -> e.getKey() + " " + e.getValue().toPlainString()).toList());
            Files.move(temp, ledger, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            plugin.getLogger().severe("Refund save failed " + e + " " + refunds);
        }
    }
}
