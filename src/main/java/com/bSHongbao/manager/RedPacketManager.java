package com.bSHongbao.manager;

import com.bSHongbao.JiuJIuHongbao;
import com.bSHongbao.model.RedPacket;
import com.bSHongbao.util.SchedulerCompat;
import com.bSHongbao.manager.Ledger.*;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public final class RedPacketManager {
    private final JiuJIuHongbao plugin;
    private final Map<String, RedPacket> active = new ConcurrentHashMap<>();
    private final Map<String, Tx> refunds = new ConcurrentHashMap<>();
    private final Map<String, Tx> review = new ConcurrentHashMap<>();
    private final Set<String> busy = ConcurrentHashMap.newKeySet();
    private final Ledger ledger;
    private final ThreadPoolExecutor io = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1024), Thread.ofPlatform().daemon().name("Hongbao-ledger").factory());
    private final Map<String, Operation> waiting = new HashMap<>();
    private volatile boolean stopping, broken;
    private int running, creating;

    public RedPacketManager(JiuJIuHongbao plugin) {
        this.plugin = plugin;
        try {
            ledger = new Ledger(plugin.getDataFolder().toPath());
            for (Tx row : ledger.balances()) refunds.put(row.packet(), row);
            review.putAll(ledger.pending());
            plugin.getLogger().info("Ledger refunds=" + refunds.size() + " review=" + review.size());
            if (plugin.getDataFolder().toPath().resolve("refunds.loaded").toFile().exists())
                plugin.getLogger().warning("Legacy refunds.loaded requires manual verification. Do not replay.");
        } catch (Exception e) { throw new IllegalStateException("Cannot open ledger", e); }
    }

    public void send(Player player, RedPacket.RedPacketType type, BigDecimal amount, int count) {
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
            return;
        }
        String owner = packet.getSenderId();
        Tx tx = new Tx(Kind.SEND, packet.getId(), owner, owner, amount.movePointRight(2).longValueExact());
        if (!submit(new Operation(tx, packet)))
            player.sendMessage("§e交易处理中或红包已达上限，请稍后再试。");
    }

    public RedPacket getRedPacket(String id) { return active.get(id); }
    public int getActivePacketCount() { return active.size(); }
    public int getPendingRefundCount(String id) {
        return (int) refunds.values().stream().filter(t -> t.owner().equals(id)).count();
    }

    public void claim(Player player, RedPacket packet, String actor, BigDecimal amount) {
        var tx = new Tx(Kind.CLAIM, packet.getId(), packet.getSenderId(), actor, amount.movePointRight(2).longValueExact());
        if (!submit(new Operation(tx, packet))) {
            packet.settle(actor, false);
            player.sendMessage("§e交易处理中，请稍后再试。");
        }
    }

    private record Operation(Tx tx, RedPacket packet) {}
    private synchronized boolean submit(Operation op) {
        Tx t = op.tx;
        if (broken || stopping || busy.size() >= 256 || review.size() >= 10000) return false;
        if (t.kind() == Kind.SEND && (active.size() + creating >= plugin.getConfigManager().capacity()
                || active.size() + refunds.size() + creating >= 10000)) return false;
        if (t.kind() == Kind.REFUND && refunds.get(t.packet()) != t) return false;
        if (!busy.add(t.actor())) return false;
        if (t.kind() == Kind.SEND) creating++;
        io.execute(() -> prepare(op));
        return true;
    }

    private void prepare(Operation op) {
        Tx t = op.tx;
        try {
            ledger.reserve(t);
        } catch (Exception e) {
            fail(t, e);
            return;
        }
        boolean abort;
        synchronized (this) {
            abort = stopping || broken;
            if (!abort) waiting.put(t.id(), op);
        }
        if (abort) {
            complete(op, false);
            return;
        }
        try {
            dispatch(t.actor(), p -> execute(op, p), () -> cancel(op));
        } catch (RuntimeException e) { cancel(op); }
    }

    private void dispatch(String id, Consumer<Player> action, Runnable retired) {
        Player player = Bukkit.getPlayer(UUID.fromString(id));
        if (player == null) retired.run();
        else SchedulerCompat.runEntityTask(plugin, player, () -> action.accept(player), retired);
    }

    private synchronized void cancel(Operation op) {
        if (waiting.remove(op.tx.id()) != null) io.execute(() -> complete(op, false));
    }

    private void execute(Operation op, Player player) {
        Tx t = op.tx;
        synchronized (this) {
            if (waiting.remove(t.id()) == null) return;
            if (stopping || broken) {
                io.execute(() -> complete(op, false));
                return;
            }
            running++;
        }
        Boolean result = false;
        try {
            if (player.isOnline() && (t.kind() == Kind.REFUND || player.hasPermission("bshongbao.use"))) {
                result = null;
                result = t.kind() == Kind.SEND
                        ? plugin.getEconomyManager().withdraw(player, t.amount())
                        : plugin.getEconomyManager().deposit(player, t.amount());
            }
        } catch (RuntimeException e) {
            plugin.getLogger().severe("RECONCILE " + t + " " + e);
        } finally {
            Boolean outcome = result;
            synchronized (this) {
                if (!io.isShutdown()) io.execute(() -> complete(op, outcome));
                running--;
                notifyAll();
            }
        }
    }

    // Only the ledger worker updates durable outcomes. Null stays reserved until reviewed.
    private void complete(Operation op, Boolean paid) {
        Tx t = op.tx;
        try {
            if (paid == null) review.put(t.id(), t);
            else ledger.finish(t, paid, false);
            switch (t.kind()) {
                case SEND -> {
                    if (Boolean.TRUE.equals(paid)) active.put(t.packet(), op.packet);
                }
                case CLAIM -> {
                    op.packet.settle(t.actor(), !Boolean.FALSE.equals(paid));
                    if (op.packet.isFullyClaimed()) active.remove(t.packet(), op.packet);
                }
                case REFUND -> {
                    if (!Boolean.FALSE.equals(paid)) refunds.remove(t.packet(), t);
                }
            }
        } catch (Exception e) {
            fail(t, e);
            return;
        } finally {
            synchronized (this) {
                if (t.kind() == Kind.SEND) creating--;
                busy.remove(t.actor());
            }
        }
        if (stopping || paid == null) return;
        try {
            if (paid && t.kind() == Kind.SEND)
                SchedulerCompat.runGlobal(plugin, () -> plugin.getChatManager().broadcastRedPacket(op.packet));
            dispatch(t.actor(), p -> {
                if (!paid) {
                    if (t.kind() != Kind.REFUND) p.sendMessage("§c交易未完成，请检查余额或稍后重试。");
                    return;
                }
                switch (t.kind()) {
                    case SEND -> p.sendMessage(plugin.getConfigManager().getMessage("messages.success.packet-created",
                            "{amount}", t.amount().toPlainString(), "{count}", String.valueOf(op.packet.getTotalCount())));
                    case CLAIM -> plugin.getChatManager().claimed(p, op.packet, t.amount());
                    case REFUND -> plugin.getChatManager().sendExpirationNotice(p, t.amount());
                }
            }, () -> {});
        } catch (RuntimeException e) { plugin.getLogger().warning("Notification failed " + e); }
    }

    private void fail(Tx tx, Exception e) {
        broken = true;
        plugin.getLogger().severe("Ledger paused, reconcile after restart " + tx + " " + e);
    }

    public void tick() {
        if (stopping || broken) return;
        active.values().forEach(p -> {
            if (p.isExpired() && p.closeIfIdle()) {
                long rest = p.getRemainingAmount().movePointRight(2).longValueExact();
                if (rest > 0) refunds.put(p.getId(), new Tx(Kind.REFUND, p.getId(), p.getSenderId(), p.getSenderId(), rest));
                active.remove(p.getId(), p);
            }
        });
        for (Tx t : refunds.values()) {
            if (!busy.contains(t.actor()) && Bukkit.getPlayer(UUID.fromString(t.actor())) != null)
                submit(new Operation(t, null));
        }
    }

    public void processRefund(Player player) {
        String id = player.getUniqueId().toString();
        for (Tx t : refunds.values())
            if (t.actor().equals(id) && submit(new Operation(t, null))) return;
    }

    public synchronized void reconcile(String[] args, Consumer<String> log) {
        if (args.length == 1) {
            log.accept("Pending review: " + review.size() + ", refunds: " + refunds.size() + ", paused: " + broken);
            review.values().stream().limit(50).forEach(t -> log.accept(t.toString()));
            return;
        }
        if (stopping || broken || args.length != 3 || !Set.of("applied", "failed").contains(args[2])
                || !review.containsKey(args[1]) || io.getQueue().size() >= 400) {
            log.accept("Check transaction ID and applied/failed. No action taken.");
            return;
        }
        Tx t = review.get(args[1]);
        boolean applied = args[2].equals("applied");
        io.execute(() -> {
            if (!review.containsKey(t.id()) || broken) return;
            try {
                ledger.finish(t, applied, true);
                if ((t.kind() == Kind.SEND) == applied)
                    refunds.put(t.id(), new Tx(Kind.REFUND, t.id(), t.owner(), t.owner(), t.cents()));
                review.remove(t.id());
                plugin.getLogger().info("Reviewed " + t + " applied=" + applied);
            } catch (Exception e) { fail(t, e); }
        });
        log.accept("Queued " + t.id());
    }

    public void processAllRefunds() {
        synchronized (this) {
            stopping = true;
            for (Operation op : List.copyOf(waiting.values())) cancel(op);
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (running > 0 && System.nanoTime() < end) {
                try { wait(50); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
            if (running > 0) plugin.getLogger().severe("Unfinished Vault calls retained for review");
            io.execute(() -> {
                try { ledger.close(); }
                catch (Exception e) { plugin.getLogger().severe(e.toString()); }
            });
            io.shutdown();
        }
        try {
            if (!io.awaitTermination(5, TimeUnit.SECONDS))
                plugin.getLogger().severe("Ledger still draining. Verify pending transactions on restart.");
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
