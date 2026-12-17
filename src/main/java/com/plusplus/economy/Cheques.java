package com.plusplus.economy;

import com.plusplus.api.DataFile;
import com.plusplus.vault.api.VaultApi;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class Cheques implements Listener {

    private static final int ISSUE = 1;
    private static final int CASH = 2;

    private final Plugin plugin;
    private final VaultApi vault;
    private final Messages messages;
    private final History history;
    private final DataFile file;
    private final NamespacedKey idKey;
    private final Map<UUID, Cheque> outstanding = new ConcurrentHashMap<>();
    private final Set<Pending> pending = new LinkedHashSet<>();

    Cheques(Plugin plugin, VaultApi vault, Messages messages, History history, DataFile file) {
        this.plugin = plugin;
        this.vault = vault;
        this.messages = messages;
        this.history = history;
        this.file = file;
        this.idKey = new NamespacedKey(plugin, "cheque");
    }

    void load() throws IOException {
        try (InputStream in = file.read()) {
            if (in != null) {
                read(new DataInputStream(in));
            }
        }
        Map<UUID, Cheque> copy = new HashMap<>(outstanding);
        file.write(out -> {
            DataOutputStream data = new DataOutputStream(out);
            for (Map.Entry<UUID, Cheque> entry : copy.entrySet()) {
                issue(data, entry.getKey(), entry.getValue());
            }
            data.flush();
        });
    }

    boolean write(UUID owner, String currency, BigDecimal amount) {
        if (!vault.withdraw(owner, currency, amount)) {
            return false;
        }
        UUID id = UUID.randomUUID();
        Cheque cheque = new Cheque(currency, amount);
        outstanding.put(id, cheque);
        after(file.append(record(data -> issue(data, id, cheque))), () -> {
            Player online = plugin.getServer().getPlayer(owner);
            if (online == null) {
                outstanding.remove(id);
                file.append(record(data -> cash(data, id)));
                vault.deposit(owner, currency, amount);
                return;
            }
            give(online, item(id, cheque));
            history.add(owner, History.WROTE, amount, currency, "-");
            messages.send(online, "cheque-written", "amount", vault.format(currency, amount));
        }, () -> {
            outstanding.remove(id);
            vault.deposit(owner, currency, amount);
            Player online = plugin.getServer().getPlayer(owner);
            if (online != null) {
                messages.send(online, "cheque-failed");
            }
        });
        return true;
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND
                || event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        UUID id = id(event.getItem());
        if (id == null) {
            return;
        }
        event.setCancelled(true);
        Player player = event.getPlayer();
        if (!player.hasPermission("economy.cheque.redeem")) {
            messages.send(player, "no-permission");
            return;
        }
        Cheque cheque = outstanding.get(id);
        if (cheque != null && Money.currencyNamed(vault, cheque.currency) == null) {
            messages.send(player, "cheque-gone");
            return;
        }
        ItemStack held = player.getInventory().getItemInMainHand();
        ItemStack paper = held.clone();
        paper.setAmount(1);
        UUID owner = player.getUniqueId();
        boolean cashing = cash(owner, id, () -> {
            Player online = plugin.getServer().getPlayer(owner);
            if (online != null) {
                give(online, paper);
                messages.send(online, "cheque-failed");
            }
        });
        if (!cashing) {
            messages.send(player, "cheque-invalid");
            return;
        }
        held.setAmount(held.getAmount() - 1);
        player.getInventory().setItemInMainHand(held.getAmount() > 0 ? held : null);
    }

    boolean cash(UUID owner, UUID id, Runnable undo) {
        Cheque cheque = outstanding.remove(id);
        if (cheque == null) {
            return false;
        }
        after(file.append(record(data -> cash(data, id))), () -> {
            vault.deposit(owner, cheque.currency, cheque.amount);
            history.add(owner, History.CASHED, cheque.amount, cheque.currency, "-");
            Player online = plugin.getServer().getPlayer(owner);
            if (online != null) {
                messages.send(online, "cheque-cashed", "amount", vault.format(cheque.currency, cheque.amount));
            }
        }, () -> {
            outstanding.put(id, cheque);
            undo.run();
        });
        return true;
    }

    BigDecimal value(ItemStack item) {
        UUID id = id(item);
        Cheque cheque = id == null ? null : outstanding.get(id);
        return cheque == null ? null : cheque.amount;
    }

    void close() {
        for (Pending task : pending.toArray(new Pending[0])) {
            try {
                task.write.get(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (ExecutionException e) {
                plugin.getLogger().warning("A cheque couldn't be saved and was undone");
            } catch (TimeoutException e) {
                plugin.getLogger().severe("Gave up waiting for a cheque to save");
                continue;
            }
            task.finish();
        }
    }

    private void after(CompletableFuture<Void> write, Runnable done, Runnable failed) {
        Pending task = new Pending(write, done, failed);
        pending.add(task);
        write.whenComplete((ignored, error) -> {
            if (plugin.isEnabled()) {
                plugin.getServer().getScheduler().runTask(plugin, task::finish);
            }
        });
    }

    private ItemStack item(UUID id, Cheque cheque) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        String amount = vault.format(cheque.currency, cheque.amount);
        meta.setDisplayName(messages.get("cheque-name", "amount", amount));
        meta.setLore(messages.list("cheque-lore", "amount", amount));
        meta.getPersistentDataContainer().set(idKey, PersistentDataType.STRING, id.toString());
        item.setItemMeta(meta);
        return item;
    }

    private UUID id(ItemStack item) {
        if (item == null || item.getType() != Material.PAPER || !item.hasItemMeta()) {
            return null;
        }
        String id = item.getItemMeta().getPersistentDataContainer().get(idKey, PersistentDataType.STRING);
        try {
            return id == null ? null : UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private void read(DataInputStream data) throws IOException {
        try {
            int type;
            while ((type = data.read()) >= 0) {
                UUID id = new UUID(data.readLong(), data.readLong());
                if (type == ISSUE) {
                    outstanding.put(id, new Cheque(data.readUTF(), new BigDecimal(data.readUTF())));
                } else {
                    outstanding.remove(id);
                }
            }
        } catch (EOFException e) {
            plugin.getLogger().warning("The end of cheques.dat was cut off and skipped");
        }
    }

    private static void give(Player player, ItemStack item) {
        for (ItemStack left : player.getInventory().addItem(item).values()) {
            player.getWorld().dropItem(player.getLocation(), left);
        }
    }

    private static byte[] record(Writer writer) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(64);
        try (DataOutputStream data = new DataOutputStream(bytes)) {
            writer.write(data);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    private static void issue(DataOutputStream data, UUID id, Cheque cheque) throws IOException {
        data.writeByte(ISSUE);
        data.writeLong(id.getMostSignificantBits());
        data.writeLong(id.getLeastSignificantBits());
        data.writeUTF(cheque.currency);
        data.writeUTF(cheque.amount.toPlainString());
    }

    private static void cash(DataOutputStream data, UUID id) throws IOException {
        data.writeByte(CASH);
        data.writeLong(id.getMostSignificantBits());
        data.writeLong(id.getLeastSignificantBits());
    }

    private interface Writer {

        void write(DataOutputStream data) throws IOException;
    }

    private static final class Cheque {

        final String currency;
        final BigDecimal amount;

        Cheque(String currency, BigDecimal amount) {
            this.currency = currency;
            this.amount = amount;
        }
    }

    private final class Pending {

        final CompletableFuture<Void> write;
        final Runnable done;
        final Runnable failed;
        boolean finished;

        Pending(CompletableFuture<Void> write, Runnable done, Runnable failed) {
            this.write = write;
            this.done = done;
            this.failed = failed;
        }

        void finish() {
            if (finished) {
                return;
            }
            finished = true;
            pending.remove(this);
            if (write.isCompletedExceptionally()) {
                failed.run();
            } else {
                done.run();
            }
        }
    }
}
