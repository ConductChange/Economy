package com.plusplus.economy;

import com.plusplus.api.Config;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;

import java.util.ArrayList;
import java.util.List;

final class Messages {

    private final Config config;

    Messages(Config config) {
        this.config = config;
    }

    String get(String key, Object... pairs) {
        return fill(config.getString(key, key), pairs);
    }

    List<String> list(String key, Object... pairs) {
        List<String> lines = new ArrayList<>();
        for (String line : config.getStringList(key)) {
            lines.add(fill(line, pairs));
        }
        return lines;
    }

    void send(CommandSender to, String key, Object... pairs) {
        String text = get(key, pairs);
        if (!text.isEmpty()) {
            to.sendMessage(text);
        }
    }

    private static String fill(String text, Object[] pairs) {
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            text = text.replace("{" + pairs[i] + "}", String.valueOf(pairs[i + 1]));
        }
        return ChatColor.translateAlternateColorCodes('&', text);
    }
}
