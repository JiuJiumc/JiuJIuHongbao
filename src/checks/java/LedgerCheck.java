import com.bSHongbao.manager.Ledger;
import com.bSHongbao.manager.Ledger.*;
import java.nio.file.*;
import java.util.UUID;

public class LedgerCheck {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory(Path.of("build"), "ledger");
        String owner = UUID.randomUUID().toString();
        Files.writeString(dir.resolve("refunds.txt"), owner + " 1000.00");
        try (var l = new Ledger(dir)) {
            for (boolean paid : new boolean[]{true, false}) {
                Tx gift = new Tx(Kind.CLAIM, UUID.randomUUID().toString(), "system:" + owner, owner, 1000);
                l.reserve(gift);
                l.finish(gift, paid, false);
                check(l.pending().isEmpty() && l.balances().size() == 1);
            }
            var refund = l.balances().getFirst();
            l.reserve(refund);
            l.finish(refund, false, false);
            check(l.balances().getFirst().cents() == 100000);
        }
        Files.writeString(dir.resolve("refunds.txt"), owner + " 1000.00");
        try (var l = new Ledger(dir)) {
            check(l.balances().size() == 1);
            l.reserve(l.balances().getFirst());
        }
        try (var l = new Ledger(dir)) {
            check(l.balances().isEmpty() && l.pending().size() == 1);
            Tx tx = l.pending().values().iterator().next();
            l.finish(tx, false, true);
            try { l.finish(tx, false, true); throw new AssertionError(); }
            catch (java.sql.SQLException expected) {}
            Tx refund = l.balances().getFirst();
            l.reserve(refund);
            l.finish(refund, true, false);
            Tx send = new Tx(Kind.SEND, "p", owner, owner, 100001);
            l.reserve(send);
            l.finish(send, true, false);
            Tx claim = new Tx(Kind.CLAIM, "p", owner, "claimant", 40000);
            l.reserve(claim);
            Tx other = new Tx(Kind.CLAIM, "p", owner, "other", 20000);
            l.reserve(other);
            l.finish(other, false, false);
        }
        try (var l = new Ledger(dir)) {
            check(l.balances().getFirst().cents() == 60001 && l.pending().size() == 1);
            l.finish(l.pending().values().iterator().next(), true, true);
            check(l.pending().isEmpty() && l.balances().getFirst().cents() == 60001);
        }
        System.out.println("PASS migration, retry, uncertain refund, duplicate review, partial claim restart");
    }
}
