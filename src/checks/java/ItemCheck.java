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
    }
}
