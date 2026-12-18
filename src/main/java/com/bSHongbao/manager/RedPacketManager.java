package com.bSHongbao.manager;

import com.bSHongbao.JiuJIuHongbao;
import com.bSHongbao.model.ItemRedPacket;
import com.bSHongbao.model.RedPacket;
import com.bSHongbao.util.SchedulerCompat;
import com.bSHongbao.manager.Ledger.*;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.configuration.file.YamlConfiguration;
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
    private final LinkedHashMap<String, ItemRefund> itemRefunds = new LinkedHashMap<>();
    private final Map<String, Tx> review = Collections.synchronizedMap(new LinkedHashMap<>());
    private final Set<String> busy = ConcurrentHashMap.newKeySet();
    private final Ledger ledger;
    private final ThreadPoolExecutor io = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1024), Thread.ofPlatform().daemon().name("Hongbao-ledger").factory());
    private final Map<String, Operation> waiting = new HashMap<>();
    private final Path itemRefundFile;
    private volatile boolean stopping, broken;
    private int running, creating;

    private record ItemRefund(String owner, ItemStack stack) {
        private ItemRefund {
            stack = stack.clone();
        }
    }

    public enum ItemClaimResult { SUCCESS, NOT_AVAILABLE, NO_SPACE }

    public RedPacketManager(JiuJIuHongbao plugin) {
        this.plugin = plugin;
        try {
            ledger = new Ledger(plugin.getDataFolder().toPath());
            for (Tx row : ledger.balances()) refunds.put(row.packet(), row);
            review.putAll(ledger.pending());
            itemRefundFile = plugin.getDataFolder().toPath().resolve("item-refunds.yml");
            loadItemRefunds();
            plugin.getLogger().info("Ledger refunds=" + refunds.size() + " review=" + review.size());
            if (plugin.getDataFolder().toPath().resolve("refunds.loaded").toFile().exists())
                plugin.getLogger().warning("Legacy refunds.loaded requires manual verification. Do not replay.");
        } catch (Exception e) { throw new IllegalStateException("Cannot open ledger", e); }
    }

    private synchronized void loadItemRefunds() {
        if (!Files.isRegularFile(itemRefundFile)) return;
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(itemRefundFile.toFile());
            var section = yaml.getConfigurationSection("refunds");
            if (section == null) return;
            for (String id : section.getKeys(false)) {
                String owner = section.getString(id + ".owner");
                ItemStack stack = section.getItemStack(id + ".item");
                if (owner != null && stack != null && !stack.getType().isAir() && stack.getAmount() > 0)
                    itemRefunds.put(id, new ItemRefund(owner, stack));
            }
            if (!itemRefunds.isEmpty()) plugin.getLogger().info("Item refunds=" + itemRefunds.size());
        } catch (Exception e) {
            plugin.getLogger().severe("无法读取物品红包退款文件: " + e);
        }
    }

    private void persistItemRefundsAsync() {
        Map<String, ItemRefund> snapshot;
        synchronized (this) { snapshot = new LinkedHashMap<>(itemRefunds); }
        try {
            io.execute(() -> {
                try {
                    YamlConfiguration yaml = new YamlConfiguration();
                    for (var entry : snapshot.entrySet()) {
                        String path = "refunds." + entry.getKey();
                        yaml.set(path + ".owner", entry.getValue().owner());
                        yaml.set(path + ".item", entry.getValue().stack());
                    }
                    Files.createDirectories(itemRefundFile.getParent());
                    yaml.save(itemRefundFile.toFile());
                } catch (Exception e) {
                    plugin.getLogger().severe("无法保存物品红包退款文件: " + e);
                }
            });
        } catch (RejectedExecutionException ignored) {
            plugin.getLogger().warning("物品红包退款文件未能排队保存，重启前请检查运行状态。");
        }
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

    public synchronized void sendItem(Player player, int count) {
        var config = plugin.getConfigManager();
        if (!config.itemPacketsEnabled()) {
            player.sendMessage(config.render(config.getMessage("messages.errors.item-disabled")));
            return;
        }
        ItemStack held = player.getInventory().getItemInMainHand();
        if (held == null || held.getType().isAir() || held.getAmount() <= 0) {
            player.sendMessage(config.render(config.getMessage("messages.errors.no-item")));
            return;
        }
        if (count < 1 || count > held.getAmount() || count > config.getMaxPacketCount()) {
            player.sendMessage(config.render(config.getMessage("messages.errors.item-count")));
            return;
        }
        if (active.size() + itemActive.size() >= config.capacity() || review.size() >= 10000) {
            player.sendMessage(config.render(config.getMessage("messages.errors.busy")));
            return;
        }
        ItemRedPacket packet;
        try {
            packet = new ItemRedPacket(player.getUniqueId().toString(), player.getName(), held,
                    count, config.getExpirationMinutes());
        } catch (RuntimeException e) {
            player.sendMessage(config.render(config.getMessage("messages.errors.item-count")));
            return;
        }
        player.getInventory().setItemInMainHand(new ItemStack(org.bukkit.Material.AIR));
        itemActive.put(packet.getId(), packet);
        SchedulerCompat.runGlobal(plugin, () -> plugin.getChatManager().broadcastItemRedPacket(packet));
        player.sendMessage(config.render(config.getMessage("messages.success.item-packet-created",
                "{item}", packet.getItemDisplayName(), "{amount}", String.valueOf(packet.getTotalItems()),
                "{count}", String.valueOf(packet.getTotalCount()))));
    }

    public RedPacket getRedPacket(String id) { return active.get(id); }
    public ItemRedPacket getItemRedPacket(String id) { return itemActive.get(id); }
    public int getActivePacketCount() { return active.size() + itemActive.size(); }
    public synchronized int getPendingRefundCount(String id) {
        return (int) refunds.values().stream().filter(t -> t.owner().equals(id)).count()
                + (int) itemRefunds.values().stream().filter(t -> t.owner().equals(id)).count();
    }

    public synchronized ItemClaimResult claimItem(Player player, ItemRedPacket packet, String actor) {
        ItemStack reward = packet.claim(actor);
        if (reward == null) return ItemClaimResult.NOT_AVAILABLE;
        ItemStack[] before = cloneContents(player.getInventory());
        try {
            Map<Integer, ItemStack> leftovers = player.getInventory().addItem(reward);
            if (!leftovers.isEmpty()) {
                player.getInventory().setContents(before);
                packet.settle(actor, false);
                return ItemClaimResult.NO_SPACE;
            }
        } catch (RuntimeException e) {
            player.getInventory().setContents(before);
            packet.settle(actor, false);
            plugin.getLogger().warning("Item claim failed for " + actor + ": " + e);
            return ItemClaimResult.NO_SPACE;
        }
        packet.settle(actor, true);
        if (packet.isFullyClaimed()) itemActive.remove(packet.getId(), packet);
        plugin.getChatManager().itemClaimed(player, packet, reward.getAmount());
        if (plugin.getConfigManager().broadcastClaims())
            SchedulerCompat.runGlobal(plugin, () -> plugin.getChatManager().announceItemClaim(player.getName(), packet, reward.getAmount()));
        return ItemClaimResult.SUCCESS;
    }

    private static ItemStack[] cloneContents(Inventory inventory) {
        ItemStack[] contents = inventory.getContents();
        for (int i = 0; i < contents.length; i++)
            if (contents[i] != null) contents[i] = contents[i].clone();
        return contents;
    }

    public void claim(Player player, RedPacket packet, String actor, BigDecimal amount) {
        var tx = new Tx(Kind.CLAIM, packet.getId(), packet.getSenderId(), actor, amount.movePointRight(2).longValueExact());
        if (!submit(new Operation(tx, packet, player.getName()))) {
            packet.settle(actor, false);
            player.sendMessage(plugin.getConfigManager().render(plugin.getConfigManager().getMessage("messages.errors.wait")));
        }
    }

    private record Operation(Tx tx, RedPacket packet, String claimer) {
        Operation(Tx tx, RedPacket packet) { this(tx, packet, null); }
    }
    private synchronized boolean submit(Operation op) {
        Tx t = op.tx;
        if (broken || stopping || busy.size() >= 256 || review.size() >= 10000) return false;
        if (t.kind() == Kind.SEND && (active.size() + itemActive.size() + creating >= plugin.getConfigManager().capacity()
                || active.size() + itemActive.size() + refunds.size() + itemRefunds.size() + creating >= 10000)) return false;
        if (t.kind() == Kind.REFUND && refunds.get(t.packet()) != t) return false;
        if (!busy.add(t.actor())) return false;
        // Only rotate accepted work. A failed payout keeps its place at the tail.
        if (t.kind() == Kind.REFUND) refunds.putLast(t.packet(), t);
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
        RedPacket.Winner result = null;
        try {
            if (paid == null) review.put(t.id(), t);
            else ledger.finish(t, paid, false);
            switch (t.kind()) {
                case SEND -> {
                    if (Boolean.TRUE.equals(paid)) active.put(t.packet(), op.packet);
                }
                case CLAIM -> {
                    result = op.packet.finishClaim(t.actor(), op.claimer(), paid);
                    if (op.packet.isFullyClaimed()) active.remove(t.packet(), op.packet);
                }
                case REFUND -> {
                    synchronized (this) { if (!Boolean.FALSE.equals(paid)) refunds.remove(t.packet(), t); }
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
            if (paid && t.kind() == Kind.CLAIM) {
                var winner = result;
                SchedulerCompat.runGlobal(plugin, () -> plugin.getChatManager()
                        .announceClaim(op.claimer(), op.packet(), t.amount(), winner));
            }
            if (paid && t.kind() == Kind.SEND)
                SchedulerCompat.runGlobal(plugin, () -> plugin.getChatManager().broadcastRedPacket(op.packet));
            dispatch(t.actor(), p -> {
                if (!paid) {
                    if (t.kind() != Kind.REFUND) p.sendMessage(plugin.getConfigManager().render(plugin.getConfigManager().getMessage("messages.errors.failed")));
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
                ItemStack rest = p.getRemainingStack();
                itemActive.remove(p.getId(), p);
                if (rest != null) enqueueItemRefund(p.getId(), p.getSenderId(), rest);
            }
        });
        processOnlineItemRefunds();
        for (Tx t : heads()) {
            if (!busy.contains(t.actor()) && Bukkit.getPlayer(UUID.fromString(t.actor())) != null)
                submit(new Operation(t, null));
        }
    }

    private synchronized void enqueue(Tx t) {
        refunds.put(t.packet(), t);
    }

    private synchronized void enqueueItemRefund(String packetId, String owner, ItemStack stack) {
        itemRefunds.put(packetId, new ItemRefund(owner, stack));
        persistItemRefundsAsync();
    }

    private void processOnlineItemRefunds() {
        if (stopping) return;
        List<String> owners;
        synchronized (this) {
            owners = itemRefunds.values().stream().map(ItemRefund::owner).distinct().toList();
        }
        for (String owner : owners) {
            Player player;
            try { player = Bukkit.getPlayer(UUID.fromString(owner)); }
            catch (IllegalArgumentException ignored) { continue; }
            if (player != null) {
                SchedulerCompat.runEntityTask(plugin, player, () -> processItemRefund(player), null);
            }
        }
    }

    public synchronized void processItemRefund(Player player) {
        if (stopping) return;
        String owner = player.getUniqueId().toString();
        String packetId;
        ItemRefund refund;
        var entry = itemRefunds.entrySet().stream()
                .filter(e -> e.getValue().owner().equals(owner)).findFirst().orElse(null);
        if (entry == null) return;
        packetId = entry.getKey();
        refund = entry.getValue();
        ItemStack[] before = cloneContents(player.getInventory());
        try {
            if (!player.getInventory().addItem(refund.stack().clone()).isEmpty()) {
                player.getInventory().setContents(before);
                return;
            }
        } catch (RuntimeException e) {
            player.getInventory().setContents(before);
            return;
        }
        if (itemRefunds.remove(packetId, refund)) persistItemRefundsAsync();
        plugin.getChatManager().sendItemExpirationNotice(player, refund.stack());
    }

    private synchronized Collection<Tx> heads() {
        var first = new LinkedHashMap<String, Tx>();
        for (Tx t : refunds.values()) first.putIfAbsent(t.actor(), t);
        return first.values();
    }

    public void processRefund(Player player) {
        String id = player.getUniqueId().toString();
        Tx first;
        synchronized (this) {
            first = refunds.values().stream().filter(t -> t.actor().equals(id)).findFirst().orElse(null);
        }
        if (first != null) submit(new Operation(first, null));
        processItemRefund(player);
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
                case SEND -> "发包扣款";
                case CLAIM -> "领取入账";
                case REFUND -> "退款入账";
            } + " " + t.amount().toPlainString() + " J点 · 账户 " + t.actor()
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
                ledger.finish(t, applied, true);
                if (!t.systemGift() && (t.kind() == Kind.SEND) == applied)
                    enqueue(new Tx(Kind.REFUND, t.id(), t.owner(), t.owner(), t.cents()));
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
        synchronized (this) { stopping = true; }
        closeItemPacketsForShutdown();
        synchronized (this) {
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

    private synchronized void closeItemPacketsForShutdown() {
        for (ItemRedPacket packet : List.copyOf(itemActive.values())) {
            if (!packet.closeIfIdle()) continue;
            ItemStack rest = packet.getRemainingStack();
            itemActive.remove(packet.getId(), packet);
            if (rest != null) enqueueItemRefund(packet.getId(), packet.getSenderId(), rest);
        }
    }
}
