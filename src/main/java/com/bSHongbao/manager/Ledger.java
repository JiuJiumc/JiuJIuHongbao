package com.bSHongbao.manager;

import java.math.BigDecimal;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

// Single writer. Each inventory or Vault operation has a committed reservation before the entity callback.
public final class Ledger implements AutoCloseable {
    public enum Kind { SEND, CLAIM, REFUND }
    // Payload contains an immutable snapshot of a single source stack. Never print its NBT.
    public record Payload(String material, String data) {
        @Override public String toString() { return material; }
    }
    public record Tx(String id, Kind kind, String packet, String owner, String actor, long units, Payload item) {
        public Tx(Kind kind, String packet, String owner, String actor, long cents) {
            this(kind, packet, owner, actor, cents, null);
        }
        public Tx(Kind kind, String packet, String owner, String actor, long units, Payload item) {
            this(UUID.randomUUID().toString(), kind, packet, owner, actor, units, item);
        }
        public boolean systemGift() {
            return item == null && kind == Kind.CLAIM && owner.equals("system:" + actor) && units == 1000;
        }
        public long cents() {
            if (item != null) throw new IllegalStateException("Not a money transfer");
            return units;
        }
        public BigDecimal amount() { return BigDecimal.valueOf(cents(), 2); }
        // Queued entries only refer to the durable row. Never treat a missing item body as money.
        public Tx summary() {
            return item == null || item.data == null ? this : withData(null);
        }
        private Tx withData(String data) {
            return new Tx(id, kind, packet, owner, actor, units, new Payload(item.material, data));
        }
        public Tx refund(String key) { return new Tx(Kind.REFUND, key, owner, owner, units, item); }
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
            s.execute("CREATE TABLE IF NOT EXISTS item_funds(packet TEXT PRIMARY KEY, owner TEXT NOT NULL, quantity INTEGER NOT NULL CHECK(quantity>=0), material TEXT NOT NULL, data TEXT NOT NULL)");
            s.execute("CREATE TABLE IF NOT EXISTS item_pending(id TEXT PRIMARY KEY, kind TEXT NOT NULL, packet TEXT NOT NULL, owner TEXT NOT NULL, actor TEXT NOT NULL, quantity INTEGER NOT NULL CHECK(quantity>0), material TEXT NOT NULL, data TEXT NOT NULL, created TEXT DEFAULT CURRENT_TIMESTAMP)");
            s.execute("CREATE INDEX IF NOT EXISTS item_pending_packet ON item_pending(packet)");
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

    public boolean legacyItemsImported() throws SQLException {
        try (var s = db.createStatement(); var rows = s.executeQuery("SELECT 1 FROM migration WHERE name='item-refunds.yml'")) {
            return rows.next();
        }
    }

    public void importItems(List<Tx> rows) throws SQLException {
        atomic(() -> {
            if (update("INSERT OR IGNORE INTO migration VALUES('item-refunds.yml')") == 0) return;
            for (Tx t : rows) {
                if (t.item == null || t.kind != Kind.REFUND || t.units <= 0) throw new SQLException("Invalid legacy refund");
                update("INSERT INTO item_funds VALUES(?,?,?,?,?)", t.packet, t.owner, t.units, t.item.material, t.item.data);
            }
        });
    }

    // Called only on the ledger worker. The subsequent reserve/finish verifies every field again.
    public Tx loadRefund(Tx t) throws SQLException {
        if (t.kind != Kind.REFUND || !t.actor.equals(t.owner)) throw new SQLException("Not an owner refund");
        if (t.item == null || t.item.data != null) return t;
        try (var ps = db.prepareStatement("SELECT data FROM item_funds WHERE packet=? AND owner=? AND quantity=? AND material=?")) {
            ps.setString(1, t.packet);
            ps.setString(2, t.owner);
            ps.setLong(3, t.units);
            ps.setString(4, t.item.material);
            try (var row = ps.executeQuery()) {
                if (!row.next()) throw new SQLException("Missing or mismatched refund " + t.packet);
                return t.withData(row.getString(1));
            }
        }
    }

    public Tx loadPending(Tx t) throws SQLException {
        if (t.item == null || t.item.data != null) return t;
        try (var ps = db.prepareStatement("SELECT data FROM item_pending WHERE id=?")) {
            ps.setString(1, t.id);
            try (var row = ps.executeQuery()) {
                if (!row.next()) throw new SQLException("Missing review " + t.id);
                return t.withData(row.getString(1));
            }
        }
    }

    public void reserve(Tx t) throws SQLException {
        if (t.item != null) {
            atomic(() -> {
                if (t.item.data == null || t.units <= 0) throw new SQLException("Invalid item reservation");
                if (t.kind == Kind.SEND) {
                    if (!t.owner.equals(t.actor)) throw new SQLException("Mismatched sender");
                    try (var ps = db.prepareStatement("""
                            SELECT 1 FROM item_funds WHERE packet=?
                            UNION ALL SELECT 1 FROM item_pending WHERE packet=? LIMIT 1
                            """)) {
                        ps.setString(1, t.packet);
                        ps.setString(2, t.packet);
                        try (var row = ps.executeQuery()) {
                            if (row.next()) throw new SQLException("Duplicate item packet " + t.packet);
                        }
                    }
                } else if (t.kind == Kind.REFUND && !t.owner.equals(t.actor)
                        || t.kind == Kind.CLAIM && t.owner.equals(t.actor)) {
                    throw new SQLException("Invalid item recipient");
                }
                if (t.kind != Kind.SEND && update("UPDATE item_funds SET quantity=quantity-? WHERE packet=? AND owner=? AND quantity>=? AND material=? AND data=?",
                        t.units, t.packet, t.owner, t.units, t.item.material, t.item.data) != 1)
                    throw new SQLException("Insufficient or mismatched item balance");
                update("DELETE FROM item_funds WHERE packet=? AND quantity=0", t.packet);
                update("INSERT INTO item_pending(id,kind,packet,owner,actor,quantity,material,data) VALUES(?,?,?,?,?,?,?,?)",
                        t.id, t.kind.name(), t.packet, t.owner, t.actor, t.units, t.item.material, t.item.data);
            });
            return;
        }
        atomic(() -> {
            if (!t.systemGift() && t.kind != Kind.SEND && update("UPDATE funds SET cents=cents-? WHERE packet=? AND owner=? AND cents>=?",
                    t.units, t.packet, t.owner, t.units) != 1) throw new SQLException("Insufficient packet balance");
            update("DELETE FROM funds WHERE packet=? AND cents=0", t.packet);
            update("INSERT INTO pending(id,kind,packet,owner,actor,cents) VALUES(?,?,?,?,?,?)",
                    t.id, t.kind.name(), t.packet, t.owner, t.actor, t.units);
        });
    }

    // Uncertain claims are never put back into a live packet after review.
    public void finish(Tx t, boolean applied, boolean manual) throws SQLException {
        if (t.item != null) {
            atomic(() -> {
                if (update("DELETE FROM item_pending WHERE id=? AND kind=? AND packet=? AND owner=? AND actor=? AND quantity=? AND material=? AND data=?",
                        t.id, t.kind.name(), t.packet, t.owner, t.actor, t.units, t.item.material, t.item.data) != 1)
                    throw new SQLException("Missing item reservation " + t.id);
                if (t.kind == Kind.SEND && applied) {
                    // A confirmed debit creates exactly one new balance. Never add it to an existing one.
                    update("INSERT INTO item_funds VALUES(?,?,?,?,?)", manual ? t.id : t.packet,
                            t.owner, t.units, t.item.material, t.item.data);
                } else if (t.kind != Kind.SEND && !applied && update("""
                        INSERT INTO item_funds VALUES(?,?,?,?,?) ON CONFLICT(packet)
                        DO UPDATE SET quantity=quantity+excluded.quantity
                        WHERE owner=excluded.owner AND material=excluded.material AND data=excluded.data
                        """, manual ? t.id : t.packet, t.owner, t.units, t.item.material, t.item.data) != 1)
                    throw new SQLException("Mismatched item refund");
                if (manual) update("INSERT INTO reviewed(id,result) VALUES(?,?)", t.id, applied ? "applied" : "failed");
            });
            return;
        }
        atomic(() -> {
            if (update("DELETE FROM pending WHERE id=? AND kind=? AND packet=? AND owner=? AND actor=? AND cents=?",
                    t.id, t.kind.name(), t.packet, t.owner, t.actor, t.units) != 1)
                throw new SQLException("Missing reservation " + t.id);
            if (!t.systemGift() && (t.kind == Kind.SEND) == applied)
                credit(manual ? t.id : t.packet, t.owner, t.units);
            if (manual) update("INSERT INTO reviewed(id,result) VALUES(?,?)", t.id, applied ? "applied" : "failed");
        });
    }

    public List<Tx> balances() throws SQLException { return balances(true); }
    public List<Tx> refundQueue() throws SQLException { return balances(false); }

    private List<Tx> balances(boolean full) throws SQLException {
        var rows = new ArrayList<Tx>();
        try (var s = db.createStatement(); var r = s.executeQuery("SELECT packet,owner,cents FROM funds")) {
            while (r.next()) rows.add(new Tx(Kind.REFUND, r.getString(1), r.getString(2), r.getString(2), r.getLong(3)));
        }
        try (var s = db.createStatement(); var r = s.executeQuery(
                "SELECT packet,owner,quantity,material," + (full ? "data" : "NULL") + " FROM item_funds ORDER BY rowid")) {
            while (r.next()) rows.add(new Tx(Kind.REFUND, r.getString(1), r.getString(2), r.getString(2), r.getLong(3),
                    new Payload(r.getString(4), r.getString(5))));
        }
        return rows;
    }

    public Map<String, Tx> pending() throws SQLException { return pending(true); }
    public Map<String, Tx> reviewQueue() throws SQLException { return pending(false); }

    private Map<String, Tx> pending(boolean full) throws SQLException {
        var rows = new LinkedHashMap<String, Tx>();
        try (var s = db.createStatement(); var r = s.executeQuery("SELECT id,kind,packet,owner,actor,cents FROM pending ORDER BY rowid")) {
            while (r.next()) rows.put(r.getString(1), new Tx(r.getString(1), Kind.valueOf(r.getString(2)),
                    r.getString(3), r.getString(4), r.getString(5), r.getLong(6), null));
        }
        try (var s = db.createStatement(); var r = s.executeQuery(
                "SELECT id,kind,packet,owner,actor,quantity,material," + (full ? "data" : "NULL") + " FROM item_pending ORDER BY rowid")) {
            while (r.next()) rows.put(r.getString(1), new Tx(r.getString(1), Kind.valueOf(r.getString(2)), r.getString(3), r.getString(4),
                    r.getString(5), r.getLong(6), new Payload(r.getString(7), r.getString(8))));
        }
        return rows;
    }

    public void close() throws SQLException { db.close(); }
}
