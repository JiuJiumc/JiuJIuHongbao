import com.bSHongbao.manager.Ledger;
import com.bSHongbao.manager.Ledger.*;
import com.bSHongbao.model.ItemRedPacket;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

public class ItemCheck {
    static final Payload ITEM = new Payload("DIAMOND", "opaque-items");
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    static ItemRedPacket packet(int size, int count) {
        return new ItemRedPacket("owner", "Sender", ITEM, null, size, count, 1);
    }
    public static void main(String[] args) throws Exception {
        for (int size = 1; size <= 64; size++) {
            for (int count = 1; count <= size; count++) {
                var p = packet(size, count);
                check(p.claim("owner") == null);
                int sum = 0;
                for (int i = 0; i < count; i++) {
                    String actor = "p" + i;
                    int share = p.claim(actor);
                    check(share == size / count + (i < size % count ? 1 : 0));
                    check(p.claim(actor) == null && !p.closeIfIdle() && !p.hasSettledClaim(actor));
                    p.settle(actor, false);
                    check(p.claim(actor) == share);
                    p.settle(actor, true);
                    check(p.claim(actor) == null && p.hasSettledClaim(actor));
                    sum += share;
                    check(sum + p.getRemainingItems() == size);
                }
                check(p.isFullyClaimed() && p.getRemainingCount() == 0 && sum == size);
            }
        }
        for (int invalid : new int[]{0, -1, 6, Integer.MAX_VALUE}) {
            try { packet(5, invalid); throw new AssertionError(); }
            catch (IllegalArgumentException expected) {}
        }
        var p = packet(64, 40);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var tasks = new ArrayList<Future<Integer>>();
            for (int i = 0; i < 512; i++) {
                String actor = "actor" + (i % 64);
                tasks.add(pool.submit(() -> {
                    Integer qty = p.claim(actor);
                    if (qty == null) return 0;
                    p.settle(actor, true);
                    return qty;
                }));
            }
            int sum = 0;
            for (var task : tasks) sum += task.get();
            check(sum == 64 && p.isFullyClaimed() && p.getClaimedPlayers().size() == 40);
        }
        var last = packet(1, 1);
        check(last.claim("a") == 1 && last.claim("b") == null && !last.isFullyClaimed());
        check(!last.hasSettledClaim("a") && !last.hasSettledClaim("b"));
        last.settle("a", false);
        check(last.claim("b") == 1);
        last.settle("b", true);
        check(last.hasSettledClaim("b") && last.isFullyClaimed() && !last.hasSettledClaim("a"));
        var expiring = packet(7, 3);
        check(expiring.claim("p") == 3 && !expiring.closeIfIdle());
        expiring.settle("p", true);
        check(expiring.closeIfIdle() && !expiring.closeIfIdle() && expiring.getRemainingItems() == 4);
        check(expiring.claim("q") == null);
        System.out.println("PASS 2080 splits, invalid count, retry, self, expiry, 512 concurrent attempts");

        var dir = Files.createTempDirectory(Path.of("build"), "items");
        Tx send = new Tx(Kind.SEND, "packet", "owner", "owner", 17, ITEM);
        Tx uncertain = new Tx(Kind.CLAIM, "packet", "owner", "second", 5, ITEM);
        try (var db = new Ledger(dir)) {
            db.reserve(send);
            db.finish(send, false, false);
            check(db.balances().isEmpty());
            db.reserve(send);
            db.finish(send, true, false);
            var money = new Tx(Kind.SEND, "currency", "owner", "owner", 1000);
            db.reserve(money);
            db.finish(money, true, false);
            for (Tx bad : List.of(new Tx(Kind.CLAIM,"packet","owner","q",18,ITEM),
                    new Tx(Kind.CLAIM,"packet","owner","q",1,new Payload("DIAMOND","other")),
                    new Tx(Kind.CLAIM,"packet","other","q",1,ITEM))) {
                try { db.reserve(bad); throw new AssertionError(); }
                catch (java.sql.SQLException expected) {}
            }
            Tx claim = new Tx(Kind.CLAIM, "packet", "owner", "first", 6, ITEM);
            db.reserve(claim);
            db.finish(claim, false, false);
            db.reserve(claim);
            db.finish(claim, true, false);
            db.reserve(uncertain);
        }
        try (var db = new Ledger(dir)) {
            check(db.pending().get(uncertain.id()).equals(uncertain));
            check(db.balances().getFirst().cents() == 1000 && db.balances().getLast().units() == 6);
            db.finish(uncertain, false, true);
            try { db.finish(uncertain, false, true); throw new AssertionError(); }
            catch (java.sql.SQLException expected) {}
            var rows = db.balances();
            check(rows.size() == 3 && rows.getLast().units() == 5);
            for (Tx refund : rows) {
                db.reserve(refund);
                db.finish(refund, false, false);
                db.reserve(refund);
                db.finish(refund, true, false);
            }
            check(db.balances().isEmpty() && db.pending().isEmpty());
            var legacy = send.refund("legacy");
            try { db.importItems(List.of(legacy, legacy)); throw new AssertionError(); }
            catch (java.sql.SQLException expected) {}
            check(!db.legacyItemsImported() && db.balances().isEmpty());
            db.importItems(List.of(legacy));
            db.importItems(List.of(legacy));
            check(db.balances().size() == 1 && db.balances().getFirst().item().equals(ITEM));
        }
        System.out.println("PASS debit, rollback, mixed ledger, partial restart, review, migration");
        queueRecovery();
    }

    static void queueRecovery() throws Exception {
        var dir = Files.createTempDirectory(Path.of("build"), "queue");
        Tx send = new Tx(Kind.SEND, "id", "owner", "owner", 10, ITEM);
        Tx first = new Tx(Kind.CLAIM, "id", "owner", "first", 4, ITEM);
        Tx second = new Tx(Kind.CLAIM, "id", "owner", "second", 3, ITEM);
        try (var db = new Ledger(dir)) {
            db.reserve(send);
            try { db.reserve(new Tx(Kind.SEND, "id", "owner", "owner", 10, ITEM)); throw new AssertionError(); }
            catch (java.sql.SQLException expected) {}
            db.finish(send, true, false);
            for (Tx bad : List.of(send, new Tx(Kind.CLAIM, "id", "owner", "owner", 1, ITEM),
                    new Tx(Kind.REFUND, "id", "owner", "other", 10, ITEM))) {
                try { db.reserve(bad); throw new AssertionError(); }
                catch (java.sql.SQLException expected) {}
            }
            db.reserve(first);
            db.reserve(second);
            db.finish(first, true, false);
            try { db.finish(first, true, false); throw new AssertionError(); }
            catch (java.sql.SQLException expected) {}
        }
        try (var db = new Ledger(dir)) {
            Tx pending = db.reviewQueue().get(second.id());
            check(pending.item().data() == null && db.loadPending(pending).equals(second));
            db.finish(db.loadPending(pending), false, true);
            check(db.reviewQueue().isEmpty());
            long returned = 0;
            for (Tx header : db.refundQueue()) {
                check(header.item().data() == null && header.units() == 3);
                for (int i = 0; i < 5; i++) {
                    Tx full = db.loadRefund(header);
                    check(full.summary().equals(header) && ITEM.equals(full.item()));
                    db.reserve(full);
                    db.finish(full, false, false);
                }
                Tx full = db.loadRefund(header);
                db.reserve(full);
                db.finish(full, true, false);
                returned += full.units();
                try { db.loadRefund(header); throw new AssertionError(); }
                catch (java.sql.SQLException expected) {}
            }
            check(returned + first.units() == send.units());
            check(db.refundQueue().isEmpty() && db.reviewQueue().isEmpty());
        }
        for (Kind kind : Kind.values()) {
            for (boolean applied : new boolean[]{true, false}) {
                var sample = Files.createTempDirectory(Path.of("build"), "recovery");
                try (var db = new Ledger(sample)) {
                    db.reserve(send);
                    if (kind != Kind.SEND) {
                        db.finish(send, true, false);
                        db.reserve(kind == Kind.REFUND ? send.refund(send.packet()) : first);
                    }
                }
                try (var db = new Ledger(sample)) {
                    var header = db.reviewQueue().values().iterator().next();
                    check(header.item().data() == null);
                    var full = db.loadPending(header);
                    db.finish(full, applied, true);
                    try { db.finish(full, applied, true); throw new AssertionError(); }
                    catch (java.sql.SQLException expected) {}
                    long expected = switch (kind) {
                        case SEND -> applied ? 10 : 0;
                        case CLAIM -> applied ? 6 : 10;
                        case REFUND -> applied ? 0 : 10;
                    };
                    check(db.refundQueue().stream().mapToLong(Tx::units).sum() == expected);
                    check(db.reviewQueue().isEmpty());
                }
            }
        }
        System.out.println("PASS duplicate debit/credit, invalid actors, retry/partial claim and 6 restart outcomes");
    }
}
