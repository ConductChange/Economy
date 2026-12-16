package com.plusplus.economy;

import com.plusplus.api.DataKey;
import com.plusplus.api.PluginData;
import org.bukkit.entity.Player;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

final class Excluded {

    private final PluginData data;
    private final DataKey<String> key;
    private volatile Set<UUID> players;

    Excluded(PluginData data) {
        this.data = data;
        this.key = data.key("excluded", "");
        Set<UUID> players = new HashSet<>();
        for (String part : data.get(key).split(",")) {
            if (!part.isEmpty()) {
                players.add(UUID.fromString(part));
            }
        }
        this.players = Collections.unmodifiableSet(players);
    }

    boolean contains(UUID player) {
        return players.contains(player);
    }

    void check(Player player) {
        UUID id = player.getUniqueId();
        boolean wanted = player.hasPermission("economy.balancetop.exclude");
        if (wanted == players.contains(id)) {
            return;
        }
        Set<UUID> changed = new HashSet<>(players);
        if (wanted) {
            changed.add(id);
        } else {
            changed.remove(id);
        }
        players = Collections.unmodifiableSet(changed);
        StringBuilder text = new StringBuilder();
        for (UUID uuid : changed) {
            text.append(text.length() == 0 ? "" : ",").append(uuid);
        }
        data.set(key, text.toString());
    }
}
