package com.bSHongbao.manager;

import java.math.BigDecimal;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

// Single writer. Each Vault operation has a committed reservation before the entity callback.
public final class Ledger implements AutoCloseable {
    public enum Kind { SEND, CLAIM, REFUND }
    public record Tx(String id, Kind kind, String packet, String owner, String actor, long cents) {
        public Tx(Kind kind, String packet, String owner, String actor, long cents) {
            this(UUID.randomUUID().toString(), kind, packet, owner, actor, cents);
        }
        public boolean systemGift() {
            return kind == Kind.CLAIM && owner.equals("system:" + actor) && cents == 1000;
        }
        public BigDecimal amount() { return BigDecimal.valueOf(cents, 2); }
    }
    private final Connection db;

    public Ledger(Path folder) throws Exception {
        Class.forName("org.sqlite.JDBC");
        db = DriverManager.getConnection("jdbc:sqlite:" + folder.resolve("ledger.db"));
        try (Statement s = db.createStatement()) {
            s.execute("PRAGMA synchronous=FULL");
            s.execute("PRAGMA busy_timeout=2000");
            s.execute("CREATE TABLE IF NOT EXISTS funds(packet TEXT PRIMARY KEY, owner TEXT NOT NULL, cents INTEGER NOT NULL CHECK(cents>=0 AND typeof(cents)='integer'))");
            s.execute("CREATE TABLE IF NOT EXISTS pending(id TEXT PRIMARY KEY, kind TEXT, packet TEXT, owner TEXT, actor TEXT, cents INTEGER CHECK(cents>0), created TEXT DEFAULT CURRENT_TIMESTAMP)");
            s.execute("CREATE TABLE IF NOT EXISTS reviewed(id TEXT PRIMARY KEY, result TEXT, reviewed TEXT DEFAULT CURRENT_TIMESTAMP)");
            s.execute("CREATE TABLE IF NOT EXISTS migration(name TEXT PRIMARY KEY)");
            Path old = folder.resolve("refunds.txt");
            if (Files.exists(old)) {
                if (Files.size(old) > 1000000) throw new IllegalStateException("Oversized refunds.txt");
                var lines = Files.readAllLines(old);
                atomic(() -> {
                    if (update("INSERT OR IGNORE INTO migration VALUES('2.1.0')") == 0) return;
                    for (String line : lines) {
                        String[] parts = line.split(" ");
                        if (parts.length != 2 || !parts[1].matches("[0-9]{1,16}([.][0-9]{1,2})?"))
                            throw new SQLException("Invalid refunds.txt");
                        long cents = new BigDecimal(parts[1]).movePointRight(2).longValueExact();
                        if (cents > 0) credit(UUID.randomUUID().toString(), UUID.fromString(parts[0]).toString(), cents);
                    }
                });
                Files.move(old, folder.resolve("refunds.210.imported"), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            db.close();
            throw e;
        }
    }

    private interface Action { void run() throws SQLException; }
    private void atomic(Action action) throws SQLException {
        db.setAutoCommit(false);
        try {
            action.run();
            db.commit();
        } catch (SQLException | RuntimeException e) {
            db.rollback();
            db.setAutoCommit(true);
            throw e;
        }
        db.setAutoCommit(true);
    }

    private int update(String sql, Object... values) throws SQLException {
        try (var ps = db.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) ps.setObject(i + 1, values[i]);
            return ps.executeUpdate();
        }
    }

    private void credit(String packet, String owner, long cents) throws SQLException {
        update("INSERT INTO funds VALUES(?,?,?) ON CONFLICT(packet) DO UPDATE SET cents=cents+excluded.cents",
                packet, owner, cents);
    }

    public void reserve(Tx t) throws SQLException {
        atomic(() -> {
            if (!t.systemGift() && t.kind != Kind.SEND && update("UPDATE funds SET cents=cents-? WHERE packet=? AND owner=? AND cents>=?",
                    t.cents, t.packet, t.owner, t.cents) != 1) throw new SQLException("Insufficient packet balance");
            update("DELETE FROM funds WHERE packet=? AND cents=0", t.packet);
            update("INSERT INTO pending(id,kind,packet,owner,actor,cents) VALUES(?,?,?,?,?,?)",
                    t.id, t.kind.name(), t.packet, t.owner, t.actor, t.cents);
        });
    }

    // Uncertain claims are never put back into a live packet after review.
    public void finish(Tx t, boolean applied, boolean manual) throws SQLException {
        atomic(() -> {
            if (update("DELETE FROM pending WHERE id=? AND kind=? AND packet=? AND owner=? AND actor=? AND cents=?",
                    t.id, t.kind.name(), t.packet, t.owner, t.actor, t.cents) != 1)
                throw new SQLException("Missing reservation " + t.id);
            if (!t.systemGift() && (t.kind == Kind.SEND) == applied)
                credit(manual ? t.id : t.packet, t.owner, t.cents);
            if (manual) update("INSERT INTO reviewed(id,result) VALUES(?,?)", t.id, applied ? "applied" : "failed");
        });
    }

    public List<Tx> balances() throws SQLException {
        var rows = new ArrayList<Tx>();
        try (var s = db.createStatement(); var r = s.executeQuery("SELECT packet,owner,cents FROM funds")) {
            while (r.next()) rows.add(new Tx(Kind.REFUND, r.getString(1), r.getString(2), r.getString(2), r.getLong(3)));
        }
        return rows;
    }

    public Map<String, Tx> pending() throws SQLException {
        var rows = new LinkedHashMap<String, Tx>();
        try (var s = db.createStatement(); var r = s.executeQuery("SELECT id,kind,packet,owner,actor,cents FROM pending ORDER BY rowid")) {
            while (r.next()) rows.put(r.getString(1), new Tx(r.getString(1), Kind.valueOf(r.getString(2)),
                    r.getString(3), r.getString(4), r.getString(5), r.getLong(6)));
        }
        return rows;
    }

    public void close() throws SQLException { db.close(); }
}
