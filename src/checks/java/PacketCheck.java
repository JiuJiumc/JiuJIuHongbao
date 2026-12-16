import com.bSHongbao.model.RedPacket;
import java.math.BigDecimal;
import java.util.concurrent.*;
import java.util.*;

public class PacketCheck {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        var gift = new RedPacket("system:target", "system", RedPacket.RedPacketType.NORMAL,
                BigDecimal.TEN, 1, 5, 0, BigDecimal.ONE);
        check(gift.claim("other") == null);
        check(gift.claim("target").compareTo(BigDecimal.TEN) == 0);
        gift.settle("target", true);
        check(gift.claim("target") == null && gift.isFullyClaimed());
        var min = new BigDecimal("0.01");
        var total = new BigDecimal("1000.01");
        for (int i = 0; i < 20000; i++) {
            var p = new RedPacket("owner", "a", RedPacket.RedPacketType.values()[i%2],
                total, 1 + i%100, 5, 2, min);
            check(p.claim("owner") == null);
            check(p.claim("retry") != null && !p.closeIfIdle());
            p.settle("retry", false);
            for (int n = 0; n < p.getTotalCount(); n++) {
                String id = String.valueOf(n);
                check(p.claim(id).compareTo(min) >= 0 && p.claim(id) == null);
                p.settle(id, true);
            }
            check(p.isFullyClaimed() && p.getRemainingAmount().signum() == 0);
        }
        try (var pool = Executors.newFixedThreadPool(16)) {
            for (int i = 0; i < 500; i++) {
                var p = new RedPacket("owner", "a", RedPacket.RedPacketType.LUCKY, total, 50, 5, 2, min);
                var tasks = new ArrayList<Callable<BigDecimal>>();
                for (int n = 0; n < 200; n++) {
                    String id = String.valueOf(n%80);
                    boolean pay = n%3 != 0;
                    tasks.add(() -> {
                        var a = p.claim(id);
                        if (a == null) return BigDecimal.ZERO;
                        p.settle(id, pay);
                        return pay ? a : BigDecimal.ZERO;
                    });
                }
                BigDecimal paid = BigDecimal.ZERO;
                for (var f : pool.invokeAll(tasks)) paid = paid.add(f.get());
                check(paid.add(p.getRemainingAmount()).compareTo(total) == 0);
                int remaining = p.getRemainingCount();
                for (int n = 0; n < remaining; n++) {
                    String id = "retry-" + n;
                    paid = paid.add(Objects.requireNonNull(p.claim(id)));
                    p.settle(id, true);
                }
                check(paid.compareTo(total) == 0);
                check(p.closeIfIdle() && !p.closeIfIdle() && p.claim("late") == null);
                check(paid.add(p.getRemainingAmount()).compareTo(total) == 0);
                check(p.getClaimedPlayers().size() == 50);
            }
        }
        System.out.println("PASS 20000 distributions, 100000 concurrent attempts, 16 workers");
    }
}
