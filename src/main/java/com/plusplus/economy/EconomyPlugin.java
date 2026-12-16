package com.plusplus.economy;

import com.plusplus.vault.api.VaultApi;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class EconomyPlugin extends JavaPlugin implements Listener {

    private final List<String> problems = new CopyOnWriteArrayList<>();
    private Hook hook;

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        Plugin vault = getServer().getPluginManager().getPlugin("Vault");
        if (vault == null || !vault.isEnabled() || !vault.getDescription().getAuthors().contains("PlusPlus")) {
            problem("Economy needs the PlusPlus Vault, the economy commands are off");
            return;
        }
        if (older(vault.getDescription().getVersion(), 1, 7, 4)) {
            problem("Economy needs Vault 1.7.4 or newer, the economy commands are off");
            return;
        }
        VaultApi api = getServer().getServicesManager().load(VaultApi.class);
        if (api == null) {
            problem("Vault's economy is off, so Economy is too");
            return;
        }
        try {
            hook = new Hook(this, api);
        } catch (IOException | RuntimeException e) {
            getLogger().log(Level.SEVERE, "Couldn't start", e);
            problem("Economy failed to start, see the console");
        }
    }

    @Override
    public void onDisable() {
        if (hook != null) {
            hook.close();
            hook = null;
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (player.isOp()) {
            for (String problem : problems) {
                player.sendMessage(ChatColor.RED + "[Economy] " + problem);
            }
        }
    }

    void problem(String message) {
        problems.add(message);
        getServer().getConsoleSender().sendMessage(ChatColor.RED + "[Economy] " + message);
    }

    static boolean older(String version, int... wanted) {
        Matcher numbers = Pattern.compile("\\d{1,9}").matcher(version);
        for (int number : wanted) {
            int part = numbers.find() ? Integer.parseInt(numbers.group()) : 0;
            if (part != number) {
                return part < number;
            }
        }
        return false;
    }
}
