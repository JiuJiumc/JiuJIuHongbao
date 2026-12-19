package com.bSHongbao.manager;

import com.bSHongbao.manager.Ledger.Payload;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.Base64;
import java.util.LinkedHashMap;

/** Only called on the inventory owner, or with detached legacy stacks during startup. */
public final class ItemDelivery {
    private ItemDelivery() {}

    public static Payload snapshot(ItemStack stack) {
        if (stack == null || stack.isEmpty() || stack.getAmount() > stack.getMaxStackSize())
            throw new IllegalArgumentException("Invalid source stack");
        var payload = new Payload(stack.getType().name(), Base64.getEncoder().encodeToString(stack.serializeAsBytes()));
        if (!restore(payload, stack.getAmount()).equals(stack))
            throw new IllegalArgumentException("Lossy item serialization");
        return payload;
    }

    public static ItemStack restore(Payload item, long quantity) {
        ItemStack stack = ItemStack.deserializeBytes(Base64.getDecoder().decode(item.data()));
        if (stack.isEmpty() || !stack.getType().name().equals(item.material())
                || quantity < 1 || quantity > stack.getAmount() || quantity > stack.getMaxStackSize())
            throw new IllegalArgumentException("Invalid stored stack");
        stack.setAmount(Math.toIntExact(quantity));
        return stack;
    }

    public static Component label(ItemStack stack) {
        var meta = stack.getItemMeta();
        if (meta == null) return null;
        var custom = meta.hasCustomName() ? ItemLabel.from(meta.customName()) : null;
        if (custom != null) return custom;
        var named = ItemLabel.from(meta.itemName());
        if (named != null) return named;
        // Vanilla derives names for e.g. potions and tipped arrows from their components.
        var effective = ItemLabel.from(stack.effectiveName());
        if (effective instanceof net.kyori.adventure.text.TranslatableComponent t
                && t.key().equals(stack.getType().translationKey()) && t.arguments().isEmpty()
                && t.children().isEmpty() && t.fallback() == null) return null;
        return effective;
    }

    // Plain-text compatibility accessor. Chat must retain the translatable component.
    public static String name(ItemStack stack) {
        var label = label(stack);
        return label == null ? null : PlainTextComponentSerializer.plainText().serialize(label).strip();
    }

    public static boolean matches(int expectedSlot, ItemStack expected, int actualSlot, ItemStack actual) {
        return expectedSlot == actualSlot && expected != null && expected.equals(actual);
    }

    public static boolean take(PlayerInventory inventory, int slot, ItemStack expected) {
        if (!matches(slot, expected, inventory.getHeldItemSlot(), inventory.getItemInMainHand())) return false;
        inventory.setItemInMainHand(null);
        if (!inventory.getItemInMainHand().isEmpty()) throw new IllegalStateException("Unconfirmed debit");
        return true;
    }

    // Plan against storage only. A full inventory never receives a partial share.
    public static boolean give(Inventory inventory, ItemStack reward) {
        var contents = inventory.getStorageContents();
        int limit = Math.min(reward.getMaxStackSize(), inventory.getMaxStackSize());
        int left = reward.getAmount();
        if (left <= 0 || limit <= 0) throw new IllegalArgumentException("Invalid delivery");
        var writes = new LinkedHashMap<Integer, ItemStack>();
        for (int pass = 0; pass < 2 && left > 0; pass++) {
            for (int i = 0; i < contents.length && left > 0; i++) {
                ItemStack previous = contents[i];
                boolean empty = previous == null || previous.isEmpty();
                if (empty != (pass == 1) || (!empty && !reward.isSimilar(previous))) continue;
                int current = empty ? 0 : previous.getAmount();
                int increment = Math.min(left, limit - current);
                if (increment <= 0) continue;
                var next = reward.clone();
                next.setAmount(current + increment);
                writes.put(i, next);
                left -= increment;
            }
        }
        if (left > 0) return false;
        for (var entry : writes.entrySet()) {
            inventory.setItem(entry.getKey(), entry.getValue().clone());
            if (!entry.getValue().equals(inventory.getItem(entry.getKey())))
                throw new IllegalStateException("Unconfirmed inventory write");
        }
        return true;
    }
}
