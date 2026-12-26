package com.bSHongbao.manager;

import com.bSHongbao.JiuJIuHongbao;
import com.bSHongbao.model.ItemRedPacket;
import com.bSHongbao.model.RedPacket;
import com.bSHongbao.util.SchedulerCompat;
import com.bSHongbao.manager.Ledger.*;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.configuration.file.YamlConfiguration;
import java.lang.ref.WeakReference;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public final class RedPacketManager {
    private final JiuJIuHongbao plugin;
    private final Map<String, RedPacket> active = new ConcurrentHashMap<>();
    private final Map<String, ItemRedPacket> itemActive = new ConcurrentHashMap<>();
    private final LinkedHashMap<String, Tx> refunds = new LinkedHashMap<>();
    private final Map<String, Tx> review = Collections.synchronizedMap(new LinkedHashMap<>());
    private final Set<String> busy = ConcurrentHashMap.newKeySet();
    private final Ledger ledger;
    private final ThreadPoolExecutor io = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1024), Thread.ofPlatform().daemon().name("Hongbao-ledger").factory());
    private final Map<String, Operation> waiting = new HashMap<>();
    private volatile boolean stopping, broken;
    private int running, creating;

    public enum ItemClaimResult { QUEUED, NOT_AVAILABLE, BUSY }

    public RedPacketManager(JiuJIuHongbao plugin) {
        this.plugin = plugin;
        try {
            ledger = new Ledger(plugin.getDataFolder().toPath());
            try {
                migrateItems(ledger, plugin.getDataFolder().toPath().resolve("item-refunds.yml"));
                for (Tx row : ledger.refundQueue()) {
                    if (refunds.putIfAbsent(row.packet(), row) != null)
                        throw new IllegalStateException("Conflicting packet IDs");
                }
                review.putAll(ledger.reviewQueue());
            } catch (Exception e) {
                ledger.close();
                throw e;
            }
            plugin.getLogger().info("Ledger refunds=" + refunds.size() + " review=" + review.size());
            if (plugin.getDataFolder().toPath().resolve("refunds.loaded").toFile().exists())
                plugin.getLogger().warning("Legacy refunds.loaded requires manual verification. Do not replay.");
        } catch (Exception e) { throw new IllegalStateException("Cannot open ledger", e); }
    }

    static void migrateItems(Ledger ledger, Path file) throws Exception {
        if (ledger.legacyItemsImported() || Files.notExists(file)) return;
        var yaml = new YamlConfiguration();
        yaml.load(file.toFile());
        var section = yaml.getConfigurationSection("refunds");
        if (section == null && !yaml.getKeys(false).isEmpty())
            throw new IllegalArgumentException("Invalid item-refunds.yml");
        List<Tx> rows = new ArrayList<>();
        if (section != null) for (String id : section.getKeys(false)) {
            String owner = section.getString(id + ".owner");
            ItemStack stack = section.getItemStack(id + ".item");
            if (owner == null || !UUID.fromString(owner).toString().equalsIgnoreCase(owner)
                    || !UUID.fromString(id).toString().equalsIgnoreCase(id) || stack == null)
                throw new IllegalArgumentException("Invalid refund " + id);
            rows.add(new Tx(Kind.REFUND, id, owner, owner, stack.getAmount(), ItemDelivery.snapshot(stack)));
        }
        ledger.importItems(rows);
    }

    public synchronized void gift(Player target) {
        var config = plugin.getConfigManager();
        String owner = "system:" + target.getUniqueId();
        if (broken || stopping || !target.isOnline() || !target.hasPermission("bshongbao.use")
                || !plugin.getEconomyManager().isEconomyEnabled()
                || active.size() + itemActive.size() + creating >= config.capacity() || review.size() >= 10000
                || active.values().stream().anyMatch(p -> owner.equals(p.getSenderId()))) {
            plugin.getLogger().warning("未发放，请检查玩家状态、权限、经济及已有系统红包。");
            return;
        }
        var packet = new RedPacket(owner, "啾啾系统", RedPacket.RedPacketType.NORMAL,
                BigDecimal.TEN, 1, config.getExpirationMinutes(), 0, BigDecimal.ONE);
        active.put(packet.getId(), packet);
        target.sendMessage(plugin.getChatManager().announcement(packet));
        plugin.getLogger().info("已向 " + target.getName() + " 发送系统红包 10 J点 " + packet.getId());
    }

    public void send(Player player, RedPacket.RedPacketType type, BigDecimal amount, int count) {
        var config = plugin.getConfigManager();
        if (config.exceedsPlayerMax(player.isOp(), amount)) {
            player.sendMessage(config.render(config.getMessage("messages.errors.amount-blocked")));
            return;
        }
        int digits = plugin.getEconomy().fractionalDigits();
        RedPacket packet;
        try {
            if (amount.compareTo(config.getMinTotalAmount()) < 0 || count > config.getMaxPacketCount())
                throw new IllegalArgumentException();
            packet = new RedPacket(player.getUniqueId().toString(), player.getName(), type,
                amount, count, config.getExpirationMinutes(), digits < 0 ? 2 : Math.min(2, digits),
                config.getMinSingleAmount());
        } catch (ArithmeticException | IllegalArgumentException e) {
            player.sendMessage(plugin.getConfigManager().render(plugin.getConfigManager().getMessage("messages.errors.split")));
            return;
        }
        String owner = packet.getSenderId();
        Tx tx = new Tx(Kind.SEND, packet.getId(), owner, owner, amount.movePointRight(2).longValueExact());
        if (!submit(new Operation(tx, packet)))
            player.sendMessage(plugin.getConfigManager().render(plugin.getConfigManager().getMessage("messages.errors.busy")));
    }

    public void sendItem(Player player, int count) {
        var config = plugin.getConfigManager();
        if (broken || stopping) {
            player.sendMessage(config.render(config.getMessage("messages.errors.busy")));
            return;
        }
        if (!config.canSendItems(player.isOp())) {
            player.sendMessage(config.render(config.getMessage("messages.errors." + config.itemDenial())));
            return;
        }
        ItemStack held = player.getInventory().getItemInMainHand();
        if (held == null || held.getType().isAir() || held.getAmount() <= 0) {
            player.sendMessage(config.render(config.getMessage("messages.errors.no-item")));
            return;
        }
        if (count < 1 || count > held.getAmount() || count > config.getMaxPacketCount()) {
            player.sendMessage(config.render(config.getMessage("messages.errors.item-count",
                    "{limit}", String.valueOf(Math.min(held.getAmount(), config.getMaxPacketCount())))));
            return;
        }
        // Avoid serializing a possibly large container when the request is already blocked.
        if (!canStartSend(player.getUniqueId().toString())) {
            player.sendMessage(config.render(config.getMessage("messages.errors.busy")));
            return;
        }
        ItemRedPacket packet;
        try {
            packet = new ItemRedPacket(player.getUniqueId().toString(), player.getName(),
                    ItemDelivery.snapshot(held), held.getAmount(), count, config.getExpirationMinutes(),
                    ItemDelivery.label(held));
        } catch (RuntimeException e) {
            player.sendMessage(config.render(config.getMessage("messages.errors.item-invalid")));
            return;
        }
        String owner = packet.getSenderId();
        Tx tx = new Tx(Kind.SEND, packet.getId(), owner, owner, packet.getTotalItems(), packet.getTemplate());
        if (!submit(new Operation(tx, null, null, packet, player.getInventory().getHeldItemSlot(), new WeakReference<>(player))))
            player.sendMessage(config.render(config.getMessage("messages.errors.busy")));
    }

    public RedPacket getRedPacket(String id) { return active.get(id); }
    public ItemRedPacket getItemRedPacket(String id) { return itemActive.get(id); }
    public int getActivePacketCount() { return active.size() + itemActive.size(); }
    public synchronized int getPendingRefundCount(String id) {
        return (int) refunds.values().stream().filter(t -> t.owner().equals(id)).count();
    }

    public ItemClaimResult claimItem(Player player, ItemRedPacket packet, String actor) {
        Integer amount = packet.claim(actor);
        if (amount == null) return ItemClaimResult.NOT_AVAILABLE;
        Tx tx = new Tx(Kind.CLAIM, packet.getId(), packet.getSenderId(), actor, amount, packet.getTemplate());
        if (submit(new Operation(tx, null, player.getName(), packet, -1, new WeakReference<>(player))))
            return ItemClaimResult.QUEUED;
        packet.settle(actor, false);
        return ItemClaimResult.BUSY;
    }

    public void claim(Player player, RedPacket packet, String actor, BigDecimal amount) {
        var tx = new Tx(Kind.CLAIM, packet.getId(), packet.getSenderId(), actor, amount.movePointRight(2).longValueExact());
        if (!submit(new Operation(tx, packet, player.getName()))) {
            packet.settle(actor, false);
            player.sendMessage(plugin.getConfigManager().render(plugin.getConfigManager().getMessage("messages.errors.wait")));
        }
    }

    private record Operation(Tx tx, RedPacket packet, String claimer, ItemRedPacket itemPacket,
                             int slot, WeakReference<Player> session) {
        boolean sameSession(Player player) { return session == null || session.get() == player; }
        Operation(Tx tx, RedPacket packet, String claimer) { this(tx, packet, claimer, null, -1, null); }
        Operation(Tx tx, RedPacket packet) { this(tx, packet, null); }
    }
    private synchronized boolean canStartSend(String owner) {
        int packets = active.size() + itemActive.size() + creating;
        return !broken && !stopping && !busy.contains(owner) && busy.size() < 256 && review.size() < 10000
                && packets < plugin.getConfigManager().capacity() && packets + refunds.size() < 10000;
    }

    private synchronized boolean submit(Operation op) {
        Tx t = op.tx;
        if (broken || stopping || busy.size() >= 256 || review.size() >= 10000) return false;
        if (t.kind() == Kind.SEND && !canStartSend(t.actor())) return false;
        if (t.kind() == Kind.REFUND && refunds.get(t.packet()) != t) return false;
        if (!busy.add(t.actor())) return false;
        // Only rotate accepted work. A failed payout keeps its place at the tail.
        if (t.kind() == Kind.REFUND) refunds.putLast(t.packet(), t);
        if (t.kind() == Kind.SEND) creating++;
        io.execute(() -> prepare(op));
        return true;
    }

    private void prepare(Operation request) {
        Tx t = request.tx;
        Operation op;
        try {
            op = t.kind() == Kind.REFUND && t.item() != null
                    ? new Operation(ledger.loadRefund(t), null) : request;
            ledger.reserve(op.tx);
        } catch (Exception e) {
            fail(t, e);
            // No entity callback ran. Release only the in-memory hold, never replay a failed write.
            try {
                if (t.kind() == Kind.CLAIM) {
                    if (t.item() == null) request.packet.settle(t.actor(), false);
                    else request.itemPacket.settle(t.actor(), false);
                }
            } finally {
                release(t);
            }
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

    // A failed refund may reuse the same transaction ID. Only its exact attempt owns the callback.
    private synchronized boolean takeWaiting(Operation op) {
        if (waiting.get(op.tx.id()) != op) return false;
        waiting.remove(op.tx.id());
        return true;
    }

    private synchronized void cancel(Operation op) {
        if (takeWaiting(op)) io.execute(() -> complete(op, false));
    }

    // A sender may lose OP while the reservation is being written. Claims and returns are independent.
    static boolean allowedAtSettlement(ConfigManager config, Tx tx, boolean op) {
        if (tx.kind() != Kind.SEND) return true;
        return tx.item() == null ? !config.exceedsPlayerMax(op, tx.amount()) : config.canSendItems(op);
    }

    private void execute(Operation op, Player player) {
        Tx t = op.tx;
        synchronized (this) {
            if (!takeWaiting(op)) return;
            if (stopping || broken) {
                io.execute(() -> complete(op, false));
                return;
            }
            running++;
        }
        Boolean result = false;
        try {
            if (player.isOnline() && (t.kind() == Kind.REFUND || player.hasPermission("bshongbao.use"))) {
                var config = plugin.getConfigManager().snapshot();
                if (!allowedAtSettlement(config, t, player.isOp())) return; // finally releases the reservation as unpaid
                if (t.item() == null) {
                    result = null;
                    result = t.kind() == Kind.SEND
                            ? plugin.getEconomyManager().withdraw(player, t.amount())
                            : plugin.getEconomyManager().deposit(player, t.amount());
                } else if (!player.isDead() && op.sameSession(player)) {
                    if (t.kind() != Kind.SEND || op.itemPacket.getTotalCount() <= config.getMaxPacketCount()) {
                        result = null;
                        ItemStack stack = ItemDelivery.restore(t.item(), t.units());
                        result = t.kind() == Kind.SEND
                                ? ItemDelivery.take(player.getInventory(), op.slot, stack)
                                : ItemDelivery.give(player.getInventory(), stack);
                    }
                }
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
        RedPacket.Winner result = null;
        try {
            if (paid == null) review.put(t.id(), t.summary());
            else ledger.finish(t, paid, false);
            switch (t.kind()) {
                case SEND -> {
                    if (Boolean.TRUE.equals(paid)) {
                        if (t.item() == null) active.put(t.packet(), op.packet);
                        else itemActive.put(t.packet(), op.itemPacket);
                    }
                }
                case CLAIM -> {
                    if (t.item() == null) {
                        result = op.packet.finishClaim(t.actor(), op.claimer(), paid);
                        if (op.packet.isFullyClaimed()) active.remove(t.packet(), op.packet);
                    } else {
                        op.itemPacket.settle(t.actor(), !Boolean.FALSE.equals(paid));
                        if (op.itemPacket.isFullyClaimed()) itemActive.remove(t.packet(), op.itemPacket);
                    }
                }
                case REFUND -> {
                    synchronized (this) {
                        if (!Boolean.FALSE.equals(paid)) refunds.remove(t.packet(), t.summary());
                    }
                }
            }
        } catch (Exception e) {
            fail(t, e);
            return;
        } finally {
            release(t);
        }
        if (stopping) return;
        try {
            if (t.item() != null) {
                notifyItem(op, paid);
                return;
            }
            if (paid == null) return;
            if (paid && t.kind() == Kind.CLAIM) {
                var winner = result;
                SchedulerCompat.runGlobal(plugin, () -> plugin.getChatManager()
                        .announceClaim(op.claimer(), op.packet(), t.amount(), winner));
            }
            if (paid && t.kind() == Kind.SEND)
                SchedulerCompat.runGlobal(plugin, () -> plugin.getChatManager().broadcastRedPacket(op.packet));
            dispatch(t.actor(), p -> {
                if (!paid) {
                    if (t.kind() == Kind.REFUND) return;
                    var config = plugin.getConfigManager().snapshot();
                    String reason = allowedAtSettlement(config, t, p.isOp()) ? "failed" : "amount-blocked";
                    p.sendMessage(config.render(config.getMessage("messages.errors." + reason)));
                    return;
                }
                switch (t.kind()) {
                    case SEND -> p.sendMessage(plugin.getConfigManager().render(plugin.getConfigManager().getMessage("messages.success.packet-created",
                            "{amount}", t.amount().toPlainString(), "{count}", String.valueOf(op.packet.getTotalCount()))));
                    case CLAIM -> {
                        if (t.systemGift()) plugin.getLogger().info("系统红包到账 " + t.packet() + " " + p.getName() + " 10 J点");
                        plugin.getChatManager().claimed(p, op.packet, t.amount());
                    }
                    case REFUND -> plugin.getChatManager().sendExpirationNotice(p, t.amount());
                }
            }, () -> {});
        } catch (RuntimeException e) { plugin.getLogger().warning("Notification failed " + e); }
    }

    private synchronized void release(Tx t) {
        if (t.kind() == Kind.SEND) creating--;
        busy.remove(t.actor());
    }

    private void notifyItem(Operation op, Boolean paid) {
        Tx t = op.tx;
        var config = plugin.getConfigManager();
        var chat = plugin.getChatManager();
        if (Boolean.TRUE.equals(paid)) {
            if (t.kind() == Kind.SEND)
                SchedulerCompat.runGlobal(plugin, () -> chat.broadcastItemRedPacket(op.itemPacket));
            if (t.kind() == Kind.CLAIM && config.broadcastClaims())
                SchedulerCompat.runGlobal(plugin, () -> chat.announceItemClaim(op.claimer, op.itemPacket, t.units()));
        } else if (Boolean.FALSE.equals(paid) && t.kind() == Kind.REFUND) return;
        dispatch(t.actor(), player -> {
            if (stopping || !player.isOnline() || !op.sameSession(player)) return;
            if (paid == null) {
                player.sendMessage(config.render(config.getMessage("messages.errors.item-review")));
            } else if (!paid) {
                String reason = player.isDead() || !player.hasPermission("bshongbao.use")
                        ? "failed" : t.kind() == Kind.CLAIM ? "item-no-space"
                        : !config.canSendItems(player.isOp()) ? config.itemDenial()
                        : op.itemPacket.getTotalCount() > config.getMaxPacketCount() ? "busy" : "item-changed";
                player.sendMessage(config.render(config.getMessage("messages.errors." + reason)));
            } else switch (t.kind()) {
                case SEND -> chat.itemCreated(player, op.itemPacket);
                case CLAIM -> chat.itemClaimed(player, op.itemPacket, t.units());
                case REFUND -> chat.sendItemExpirationNotice(player, t);
            }
        }, () -> {});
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
                if (rest > 0 && !p.getSenderId().startsWith("system:")) enqueue(new Tx(Kind.REFUND, p.getId(), p.getSenderId(), p.getSenderId(), rest));
                active.remove(p.getId(), p);
            }
        });
        itemActive.values().forEach(p -> {
            if (p.isExpired() && p.closeIfIdle()) {
                int rest = p.getRemainingItems();
                if (rest > 0) enqueue(new Tx(Kind.REFUND, p.getId(), p.getSenderId(), p.getSenderId(), rest, p.getTemplate()));
                itemActive.remove(p.getId(), p);
            }
        });
        synchronized (this) { if (refunds.isEmpty()) return; }
        // No player lookups or UUID parsing for offline owners in a large refund backlog.
        Set<String> online = new HashSet<>();
        for (Player player : Bukkit.getOnlinePlayers()) online.add(player.getUniqueId().toString());
        if (!online.isEmpty()) for (Tx t : heads(online)) submit(new Operation(t, null));
    }

    private synchronized void enqueue(Tx t) {
        if (!stopping) refunds.put(t.packet(), t.summary());
    }

    private synchronized List<Tx> heads(Set<String> online) {
        var first = new ArrayList<Tx>();
        for (Tx t : refunds.values()) {
            if (online.remove(t.actor()) && !busy.contains(t.actor())) first.add(t);
            if (online.isEmpty() || first.size() == 256) break;
        }
        return first;
    }

    public void processRefund(Player player) {
        String id = player.getUniqueId().toString();
        Tx first;
        synchronized (this) {
            first = refunds.values().stream().filter(t -> t.actor().equals(id)).findFirst().orElse(null);
        }
        if (first != null) submit(new Operation(first, null));
    }

    public void reconcile(String[] args, Consumer<String> log) {
        if (args.length <= 2) {
            int page;
            try { page = args.length == 2 ? Integer.parseInt(args[1]) : 1; }
            catch (NumberFormatException e) { page = 0; }
            int size = 10;
            int count, pages, queued;
            List<Tx> rows;
            synchronized (this) { queued = refunds.size(); }
            synchronized (review) {
                count = review.size();
                pages = Math.max(1, (count + size - 1) / size);
                rows = page < 1 || page > pages ? null :
                        review.values().stream().skip((long)(page - 1) * size).limit(size).toList();
            }
            if (rows == null) {
                log.accept("用法 hb review <页码>，有效范围 1–" + pages);
                return;
            }
            log.accept("啾啾红包 · 待核账 " + count + " 笔，待退款 " + queued + " 笔，状态 " + (broken ? "暂停" : review.size() >= 10000 ? "已达核账上限" : "运行中")
                    + " | " + page + "/" + pages + " | hb review <页码>");
            rows.forEach(t -> log.accept("交易 " + t.id() + " · " + switch (t.kind()) {
                case SEND -> t.item() == null ? "发包扣款" : "发包扣物";
                case CLAIM -> "领取入账";
                case REFUND -> "退款入账";
            } + " " + (t.item() == null ? t.amount().toPlainString() + " J点"
                    : t.item().material() + " × " + t.units()) + " · 账户 " + t.actor()
                + " · 发件人 " + t.owner() + " · 红包 " + t.packet()));
            return;
        }
        resolve(args, log);
    }

    private synchronized void resolve(String[] args, Consumer<String> log) {
        if (stopping || broken || args.length != 3 || !Set.of("applied", "failed").contains(args[2])
                ||  io.getQueue().size() >= 400) {
            log.accept("未执行操作。核实流水后使用 hb review <交易ID> applied 或 failed。");
            return;
        }
        Tx t = review.get(args[1]);
        if (t == null) { log.accept("未找到该笔待核账交易。"); return; }
        boolean applied = args[2].equals("applied");
        io.execute(() -> {
            if (!review.containsKey(t.id()) || broken) return;
            try {
                ledger.finish(ledger.loadPending(t), applied, true);
                if (!t.systemGift() && (t.kind() == Kind.SEND) == applied)
                    enqueue(t.refund(t.id()));
                review.remove(t.id());
                plugin.getLogger().info("Reviewed " + t + " applied=" + applied);
            } catch (Exception e) { fail(t, e); }
        });
        log.accept("核账已排队，请稍后刷新列表。交易 " + t.id());
    }

    public synchronized boolean pauseIfIdle() {
        if (!busy.isEmpty() || !active.isEmpty() || !itemActive.isEmpty() || running != 0 || creating != 0
                || !waiting.isEmpty() || !io.getQueue().isEmpty() || io.getActiveCount() != 0) return false;
        stopping = true;
        return true;
    }

    public void processAllRefunds() {
        // Remaining balances are already durable. Never issue a second refund at shutdown.
        synchronized (this) {
            stopping = true;
            for (Operation op : List.copyOf(waiting.values())) cancel(op);
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (running > 0 && System.nanoTime() < end) {
                try { wait(50); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
            if (running > 0) plugin.getLogger().severe("Unfinished transactions retained for review");
            io.execute(() -> {
                try { ledger.close(); }
                catch (Exception e) { plugin.getLogger().severe(e.toString()); }
            });
            io.shutdown();
        }
        try {
            if (!io.awaitTermination(5, TimeUnit.SECONDS)) {
                plugin.getLogger().severe("Ledger still draining. Verify pending transactions on restart.");
            } else synchronized (this) {
                // All durable balances and unresolved operations will be loaded from SQLite on enable.
                active.clear();
                itemActive.clear();
                refunds.clear();
                review.clear();
                waiting.clear();
                busy.clear();
            }
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
