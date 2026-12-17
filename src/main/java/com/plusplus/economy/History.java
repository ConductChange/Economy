package com.plusplus.economy;

import com.plusplus.api.DataKey;
import com.plusplus.api.PluginData;
import org.bukkit.Server;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class History {

    static final char SENT = 'p';
    static final char RECEIVED = 'r';
    static final char WROTE = 'c';
    static final char CASHED = 'd';
    static final char EXCHANGED = 'x';
    static final char EXCHANGED_INTO = 'y';
    static final char GIVEN = 'g';
    static final char TAKEN = 't';
    static final char SET = 's';
    static final char RESET = 'z';

    private static final int LONGEST = 24;

    private final PluginData data;
    private final DataKey<String> key;
    private final Server server;
    private volatile int size;

    History(PluginData data, Server server, int size) {
        this.data = data;
        this.server = server;
        this.key = data.key("history", "");
        resize(size);
    }

    void resize(int size) {
        this.size = Math.max(1, size);
    }

    void add(UUID player, char type, BigDecimal amount, String currency, String other) {
        String time = Long.toString(System.currentTimeMillis() / 1000, 36);
        String entry = time + ' ' + type + ' ' + compact(amount) + ' ' + currency.replace(' ', '_') + ' ' + other;
        String unseen = time + ' ' + Character.toUpperCase(type) + entry.substring(time.length() + 2);
        whenLoaded(player, () -> {
            String added = server.getPlayer(player) != null ? entry : unseen;
            data.update(player, key, old -> push(old, added));
        });
    }

    void whenLoaded(UUID player, Runnable task) {
        if (data.isLoaded(player)) {
            task.run();
        } else {
            data.load(player).thenRun(task);
        }
    }

    List<Entry> entries(UUID player) {
        return parse(data.get(player, key));
    }

    List<Entry> unseen(UUID player) {
        List<Entry> unseen = new ArrayList<>();
        for (Entry entry : entries(player)) {
            if (entry.unseen) {
                unseen.add(entry);
            }
        }
        if (!unseen.isEmpty()) {
            data.update(player, key, History::seen);
        }
        return unseen;
    }

    static String compact(BigDecimal amount) {
        String plain = amount.stripTrailingZeros().toPlainString();
        return plain.length() <= LONGEST ? plain : amount.round(new MathContext(6)).toString();
    }

    private String push(String old, String entry) {
        String all = old.isEmpty() ? entry : entry + ';' + old;
        int at = -1;
        for (int i = 0; i < size; i++) {
            at = all.indexOf(';', at + 1);
            if (at < 0) {
                return all;
            }
        }
        return all.substring(0, at);
    }

    private static String seen(String all) {
        StringBuilder out = new StringBuilder(all.length());
        for (String entry : all.split(";")) {
            int type = entry.indexOf(' ') + 1;
            if (out.length() > 0) {
                out.append(';');
            }
            out.append(entry, 0, type)
                    .append(Character.toLowerCase(entry.charAt(type)))
                    .append(entry, type + 1, entry.length());
        }
        return out.toString();
    }

    private static List<Entry> parse(String all) {
        List<Entry> entries = new ArrayList<>();
        if (all.isEmpty()) {
            return entries;
        }
        for (String text : all.split(";")) {
            String[] parts = text.split(" ", 5);
            if (parts.length == 5 && parts[1].length() == 1) {
                long time = Long.parseLong(parts[0], 36);
                entries.add(new Entry(time, parts[1].charAt(0), parts[2], parts[3].replace('_', ' '), parts[4]));
            }
        }
        return entries;
    }

    static final class Entry {

        final long time;
        final char type;
        final boolean unseen;
        final String amount;
        final String currency;
        final String other;

        Entry(long time, char type, String amount, String currency, String other) {
            this.time = time;
            this.type = Character.toLowerCase(type);
            this.unseen = Character.isUpperCase(type);
            this.amount = amount;
            this.currency = currency;
            this.other = other;
        }
    }
}
