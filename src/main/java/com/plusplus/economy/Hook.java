package com.plusplus.economy;

import com.plusplus.api.Config;
import com.plusplus.api.PluginData;
import com.plusplus.api.PlusPlusApi;
import com.plusplus.economy.api.EconomyApi;
import com.plusplus.vault.api.VaultApi;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.ServicePriority;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;

final class Hook implements Listener, EconomyApi {

    private static final int AWAY_LINES = 5;

    private final EconomyPlugin plugin;
    private final Messages messages;
    private final History history;
    private final Cheques cheques;
    private final Commands commands;
    private final Excluded excluded;
    private boolean closed;

    Hook(EconomyPlugin plugin, VaultApi vault) throws IOException {
        this.plugin = plugin;
        Server server = plugin.getServer();
        PlusPlusApi api = server.getServicesManager().load(PlusPlusApi.class);
        Config config = api.config(plugin);
        messages = new Messages(api.config(plugin, "messages.yml"));
        PluginData data = api.data(plugin);
        excluded = new Excluded(data);
        history = new History(data, server, config.getInt("history-size", 10));
        cheques = new Cheques(plugin, vault, messages, history, api.file(plugin, "cheques.dat"));
        cheques.load();
        commands = new Commands(plugin, vault, config, messages, history, cheques, excluded);

        command(api, "balance", "economy.balance", "/balance [player] [currency]", "bal", "money");
        command(api, "balancetop", "economy.balancetop", "/balancetop [currency] [page]", "baltop");
        command(api, "pay", "economy.pay", "/pay <player|*> <amount> [currency]");
        command(api, "request", "economy.request",
                "/request <player> <amount> [currency]\n"
                        + "/request <accept|deny|cancel> <player>\n/request list", "payrequest");
        command(api, "cheque", "economy.cheque", "/cheque <amount> [currency]", "note");
        command(api, "exchange", "economy.exchange", "/exchange <amount> <from> <to>");
        command(api, "transactions", "economy.transactions", "/transactions [player] [page]", "history");
        command(api, "eco", "economy.eco.give;economy.eco.take;economy.eco.set;economy.eco.reset",
                "/eco <give|take|set> <player|*> <amount> [currency]\n/eco reset <player|*> [currency]", "economy");

        api.bus().on(plugin, "plusplus:reload", String.class, target -> {
            if (target.isEmpty() || target.equalsIgnoreCase(plugin.getName())) {
                history.resize(config.getInt("history-size", 10));
            }
        });
        server.getPluginManager().registerEvents(this, plugin);
        server.getPluginManager().registerEvents(cheques, plugin);
        server.getServicesManager().register(EconomyApi.class, this, plugin, ServicePriority.Normal);
    }

    void close() {
        if (closed) {
            return;
        }
        closed = true;
        commands.turnOff();
        cheques.close();
        HandlerList.unregisterAll(this);
        HandlerList.unregisterAll(cheques);
        plugin.getServer().getServicesManager().unregister(EconomyApi.class, this);
    }

    @Override
    public BigDecimal chequeValue(ItemStack item) {
        return cheques.value(item);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPluginDisable(PluginDisableEvent event) {
        String name = event.getPlugin().getName();
        if (name.equals("Vault") || name.equals("PlusPlus")) {
            close();
            plugin.problem(name + " was disabled, the economy commands are off");
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        excluded.check(player);
        List<History.Entry> away = history.unseen(player.getUniqueId());
        if (away.isEmpty()) {
            return;
        }
        messages.send(player, "history-away");
        for (History.Entry entry : away.subList(0, Math.min(AWAY_LINES, away.size()))) {
            player.sendMessage(commands.describe(entry));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        commands.forget(event.getPlayer().getUniqueId());
    }

    private void command(PlusPlusApi api, String name, String permission, String usage, String... aliases) {
        Command command = api.command(plugin, name, commands, aliases);
        command.setPermission(permission);
        command.setUsage(usage);
    }
}
