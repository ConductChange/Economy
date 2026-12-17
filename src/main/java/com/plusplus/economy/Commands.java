package com.plusplus.economy;

import com.plusplus.api.Config;
import com.plusplus.vault.api.VaultApi;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.StringUtil;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Executor;

final class Commands implements TabExecutor {

    private static final int PAGE = 10;
    private static final List<String> ECO = Arrays.asList("give", "take", "set", "reset");

    private final Plugin plugin;
    private final Server server;
    private final VaultApi vault;
    private final Money money;
    private final Messages messages;
    private final History history;
    private final Cheques cheques;
    private final Excluded excluded;
    private final Executor async;
    private final Requests requests;
    private volatile boolean off;

    Commands(Plugin plugin, VaultApi vault, Config config, Messages messages, History history, Cheques cheques,
             Excluded excluded) {
        this.plugin = plugin;
        this.server = plugin.getServer();
        this.vault = vault;
        this.money = new Money(vault, config, messages);
        this.messages = messages;
        this.history = history;
        this.cheques = cheques;
        this.excluded = excluded;
        this.async = task -> server.getScheduler().runTaskAsynchronously(plugin, task);
        this.requests = new Requests(server, vault, config, messages, history, money);
    }

    void turnOff() {
        off = true;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (off) {
            messages.send(sender, "closed");
            return true;
        }
        if (sender instanceof Player) {
            excluded.check((Player) sender);
        }
        try {
            switch (command.getName()) {
                case "balance":
                    return balance(sender, args);
                case "balancetop":
                    return balancetop(sender, args);
                case "pay":
                    return pay(sender, args);
                case "request":
                    return request(sender, args);
                case "cheque":
                    return cheque(sender, args);
                case "exchange":
                    return exchange(sender, args);
                case "transactions":
                    return transactions(sender, args);
                default:
                    return eco(sender, args);
            }
        } catch (IllegalStateException e) {
            messages.send(sender, "closed");
            return true;
        }
    }

    private boolean balance(CommandSender sender, String[] args) {
        boolean own = args.length == 0 || (args.length == 1 && Money.currencyNamed(vault, args[0]) != null);
        if (own) {
            if (!(sender instanceof Player)) {
                return false;
            }
            UUID self = ((Player) sender).getUniqueId();
            List<String> currencies = args.length == 0
                    ? vault.currencies()
                    : Collections.singletonList(Money.currencyNamed(vault, args[0]));
            for (String currency : currencies) {
                messages.send(sender, "balance", "amount", vault.format(currency, vault.balance(self, currency)));
            }
            return true;
        }
        if (args.length > 2) {
            return false;
        }
        String currency = money.currencyArg(sender, args, 1);
        UUID target = currency == null ? null : player(sender, args[0]);
        if (target == null) {
            return true;
        }
        if (!self(sender, target) && !sender.hasPermission("economy.balance.others")) {
            messages.send(sender, "no-permission");
            return true;
        }
        messages.send(sender, "balance-other", "name", name(target, args[0]),
                "amount", vault.format(currency, vault.balance(target, currency)));
        return true;
    }

    private boolean balancetop(CommandSender sender, String[] args) {
        int page = 1;
        String chosen = vault.defaultCurrency();
        for (String arg : args) {
            if (arg.matches("\\d{1,6}")) {
                page = Math.max(1, Integer.parseInt(arg));
                continue;
            }
            chosen = Money.currencyNamed(vault, arg);
            if (chosen == null) {
                messages.send(sender, "unknown-currency", "currency", arg);
                return true;
            }
        }
        String currency = chosen;
        int wanted = page;
        UUID self = sender instanceof Player ? ((Player) sender).getUniqueId() : null;
        vault.top(currency).thenCombineAsync(vault.total(currency), (top, total) -> {
            List<UUID> ranked = new ArrayList<>(top.size());
            for (UUID player : top) {
                if (!excluded.contains(player)) {
                    ranked.add(player);
                }
            }
            int pages = Math.max(1, (ranked.size() + PAGE - 1) / PAGE);
            int shown = Math.min(wanted, pages);
            List<String> lines = new ArrayList<>();
            lines.add(messages.get("baltop-header", "currency", currency, "page", shown, "pages", pages,
                    "total", vault.format(currency, total)));
            for (int i = (shown - 1) * PAGE; i < Math.min(ranked.size(), shown * PAGE); i++) {
                UUID player = ranked.get(i);
                String name = server.getOfflinePlayer(player).getName();
                String label = name != null ? name : player.toString().substring(0, 8);
                lines.add(messages.get("baltop-line", "rank", i + 1, "name", label,
                        "amount", vault.format(currency, vault.balance(player, currency))));
            }
            if (self != null) {
                int rank = ranked.indexOf(self);
                lines.add(rank < 0 ? messages.get("baltop-unranked") : messages.get("baltop-you", "rank", rank + 1));
            }
            return lines;
        }, async).whenComplete((lines, error) -> server.getScheduler().runTask(plugin, () -> {
            if (error != null) {
                messages.send(sender, "closed");
                return;
            }
            for (String line : lines) {
                sender.sendMessage(line);
            }
        }));
        return true;
    }

    private boolean pay(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            messages.send(sender, "players-only");
            return true;
        }
        if (args.length < 2 || args.length > 3) {
            return false;
        }
        Player payer = (Player) sender;
        String currency = money.currencyArg(sender, args, 2);
        BigDecimal amount = currency == null ? null : money.amount(sender, args[1], currency, false);
        if (amount == null || !money.atLeastMinimum(sender, amount, currency)) {
            return true;
        }
        if (args[0].equals("*")) {
            payEveryone(payer, amount, currency);
            return true;
        }
        UUID target = player(sender, args[0]);
        if (target == null) {
            return true;
        }
        if (target.equals(payer.getUniqueId())) {
            messages.send(sender, "not-yourself");
            return true;
        }
        if (!vault.pay(payer.getUniqueId(), target, currency, amount)) {
            messages.send(sender, "not-enough", "amount", vault.format(currency, amount));
            return true;
        }
        String name = name(target, args[0]);
        paid(payer, target, amount, currency);
        history.add(payer.getUniqueId(), History.SENT, amount, currency, name);
        messages.send(sender, "paid", "amount", vault.format(currency, amount), "name", name);
        return true;
    }

    private void payEveryone(Player payer, BigDecimal amount, String currency) {
        if (!payer.hasPermission("economy.pay.all")) {
            messages.send(payer, "no-permission");
            return;
        }
        List<Player> targets = new ArrayList<>(server.getOnlinePlayers());
        targets.remove(payer);
        if (targets.isEmpty()) {
            messages.send(payer, "nobody-online");
            return;
        }
        BigDecimal total = amount.multiply(BigDecimal.valueOf(targets.size()));
        if (!vault.withdraw(payer.getUniqueId(), currency, total)) {
            messages.send(payer, "not-enough", "amount", vault.format(currency, total));
            return;
        }
        for (Player target : targets) {
            vault.deposit(target.getUniqueId(), currency, amount);
            paid(payer, target.getUniqueId(), amount, currency);
        }
        history.add(payer.getUniqueId(), History.SENT, total, currency, "everyone");
        messages.send(payer, "paid-everyone", "amount", vault.format(currency, amount), "count", targets.size());
    }

    private void paid(Player payer, UUID target, BigDecimal amount, String currency) {
        history.add(target, History.RECEIVED, amount, currency, payer.getName());
        Player online = server.getPlayer(target);
        if (online != null) {
            messages.send(online, "paid-by", "name", payer.getName(), "amount", vault.format(currency, amount));
        }
    }

    private boolean request(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            messages.send(sender, "players-only");
            return true;
        }
        return requests.handle((Player) sender, args);
    }

    void forget(UUID player) {
        requests.forget(player);
    }

    private boolean cheque(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            messages.send(sender, "players-only");
            return true;
        }
        if (args.length < 1 || args.length > 2) {
            return false;
        }
        String currency = money.currencyArg(sender, args, 1);
        BigDecimal amount = currency == null ? null : money.amount(sender, args[0], currency, false);
        if (amount != null && !cheques.write(((Player) sender).getUniqueId(), currency, amount)) {
            messages.send(sender, "not-enough", "amount", vault.format(currency, amount));
        }
        return true;
    }

    private boolean exchange(CommandSender sender, String[] args) {
        if (args.length == 0) {
            listRates(sender);
            return true;
        }
        if (!(sender instanceof Player)) {
            messages.send(sender, "players-only");
            return true;
        }
        if (args.length != 3) {
            return false;
        }
        String from = money.currencyArg(sender, args, 1);
        String to = from == null ? null : money.currencyArg(sender, args, 2);
        if (to == null) {
            return true;
        }
        if (from.equals(to)) {
            messages.send(sender, "exchange-same");
            return true;
        }
        BigDecimal fromRate = money.rate(from);
        BigDecimal toRate = money.rate(to);
        if (fromRate == null || toRate == null) {
            messages.send(sender, "exchange-closed", "currency", fromRate == null ? from : to);
            return true;
        }
        BigDecimal input = money.amount(sender, args[0], from, false);
        if (input == null) {
            return true;
        }
        BigDecimal output = input.multiply(fromRate).divide(toRate, 40, RoundingMode.DOWN)
                .setScale(vault.decimals(to), RoundingMode.DOWN);
        if (output.signum() == 0) {
            messages.send(sender, "too-small", "amount", vault.format(to, money.smallest(to)));
            return true;
        }
        UUID self = ((Player) sender).getUniqueId();
        if (!vault.withdraw(self, from, input)) {
            messages.send(sender, "not-enough", "amount", vault.format(from, input));
            return true;
        }
        vault.deposit(self, to, output);
        history.add(self, History.EXCHANGED, input, from, "-");
        history.add(self, History.EXCHANGED_INTO, output, to, "-");
        messages.send(sender, "exchanged", "from", vault.format(from, input), "to", vault.format(to, output));
        return true;
    }

    private void listRates(CommandSender sender) {
        List<String> lines = new ArrayList<>();
        for (String currency : vault.currencies()) {
            BigDecimal rate = money.rate(currency);
            if (rate != null) {
                lines.add(messages.get("exchange-rate", "currency", currency, "rate", rate.toPlainString()));
            }
        }
        if (lines.size() < 2) {
            messages.send(sender, "exchange-none");
            return;
        }
        messages.send(sender, "exchange-rates");
        for (String line : lines) {
            sender.sendMessage(line);
        }
    }

    private boolean transactions(CommandSender sender, String[] args) {
        int page = 1;
        String name = null;
        for (String arg : args) {
            if (arg.matches("\\d{1,6}")) {
                page = Math.max(1, Integer.parseInt(arg));
            } else {
                name = arg;
            }
        }
        if (name == null && !(sender instanceof Player)) {
            messages.send(sender, "players-only");
            return true;
        }
        UUID target = name == null ? ((Player) sender).getUniqueId() : player(sender, name);
        if (target == null) {
            return true;
        }
        if (!self(sender, target) && !sender.hasPermission("economy.transactions.others")) {
            messages.send(sender, "no-permission");
            return true;
        }
        String shown = name == null ? sender.getName() : name(target, name);
        int wanted = page;
        history.whenLoaded(target, () -> showHistory(sender, target, shown, wanted));
        return true;
    }

    private void showHistory(CommandSender sender, UUID target, String name, int page) {
        List<History.Entry> entries = history.entries(target);
        if (entries.isEmpty()) {
            messages.send(sender, "history-empty");
            return;
        }
        int pages = (entries.size() + PAGE - 1) / PAGE;
        int shown = Math.min(page, pages);
        messages.send(sender, "history-header", "name", name, "page", shown, "pages", pages);
        for (int i = (shown - 1) * PAGE; i < Math.min(entries.size(), shown * PAGE); i++) {
            sender.sendMessage(describe(entries.get(i)));
        }
    }

    String describe(History.Entry entry) {
        String currency = Money.currencyNamed(vault, entry.currency);
        String amount = entry.amount + " " + entry.currency;
        if (currency != null && entry.amount.indexOf('E') < 0) {
            amount = vault.format(currency, new BigDecimal(entry.amount));
        }
        String key = "history-" + Character.toUpperCase(entry.type);
        String what = messages.get(key, "amount", amount, "name", entry.other);
        return messages.get("history-line", "ago", ago(System.currentTimeMillis() / 1000 - entry.time), "what", what);
    }

    private boolean eco(CommandSender sender, String[] args) {
        if (args.length < 2 || !ECO.contains(args[0].toLowerCase(Locale.ROOT))) {
            return false;
        }
        String action = args[0].toLowerCase(Locale.ROOT);
        if (!sender.hasPermission("economy.eco." + action)) {
            messages.send(sender, "no-permission");
            return true;
        }
        boolean reset = action.equals("reset");
        int currencyAt = reset ? 2 : 3;
        if (args.length > currencyAt + 1 || !reset && args.length < 3) {
            return false;
        }
        String currency = money.currencyArg(sender, args, currencyAt);
        if (currency == null) {
            return true;
        }
        BigDecimal amount = reset
                ? vault.starting(currency)
                : money.amount(sender, args[2], currency, action.equals("set"));
        if (amount == null) {
            return true;
        }
        String by = sender instanceof Player ? sender.getName() : "Console";
        if (args[1].equals("*")) {
            Collection<? extends Player> online = server.getOnlinePlayers();
            int skipped = 0;
            for (Player player : online) {
                if (!apply(action, player.getUniqueId(), amount, currency, by)) {
                    skipped++;
                }
            }
            messages.send(sender, "eco-everyone", "count", online.size() - skipped);
            if (skipped > 0) {
                messages.send(sender, "eco-skipped-count", "count", skipped);
            }
            return true;
        }
        UUID target = player(sender, args[1]);
        if (target == null) {
            return true;
        }
        String name = name(target, args[1]);
        boolean done = apply(action, target, amount, currency, by);
        String balance = vault.format(currency, vault.balance(target, currency));
        messages.send(sender, done ? "eco-done" : "eco-skipped", "name", name, "amount", balance);
        return true;
    }

    private boolean apply(String action, UUID target, BigDecimal amount, String currency, String by) {
        char type;
        switch (action) {
            case "give":
                vault.deposit(target, currency, amount);
                type = History.GIVEN;
                break;
            case "take":
                if (!vault.withdraw(target, currency, amount)) {
                    return false;
                }
                type = History.TAKEN;
                break;
            case "set":
                vault.set(target, currency, amount);
                type = History.SET;
                break;
            default:
                vault.set(target, currency, amount);
                type = History.RESET;
        }
        history.add(target, type, amount, currency, by);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        String last = args[args.length - 1];
        switch (command.getName()) {
            case "balance":
                if (args.length == 1) {
                    List<String> options = new ArrayList<>(vault.currencies());
                    for (Player player : server.getOnlinePlayers()) {
                        options.add(player.getName());
                    }
                    return matching(options, last);
                }
                return args.length == 2 ? matching(vault.currencies(), last) : Collections.emptyList();
            case "balancetop":
                return args.length == 1 ? matching(vault.currencies(), last) : Collections.emptyList();
            case "pay":
                if (args.length == 1) {
                    List<String> options = new ArrayList<>();
                    if (sender.hasPermission("economy.pay.all")) {
                        options.add("*");
                    }
                    for (Player player : server.getOnlinePlayers()) {
                        options.add(player.getName());
                    }
                    return matching(options, last);
                }
                return args.length == 3 ? matching(vault.currencies(), last) : Collections.emptyList();
            case "cheque":
                return args.length == 2 ? matching(vault.currencies(), last) : Collections.emptyList();
            case "request":
                if (args.length == 1) {
                    List<String> options = new ArrayList<>(Requests.ANSWERS);
                    options.add("list");
                    for (Player player : server.getOnlinePlayers()) {
                        options.add(player.getName());
                    }
                    return matching(options, last);
                }
                if (args.length == 2 && Requests.ANSWERS.contains(args[0].toLowerCase(Locale.ROOT))) {
                    return null;
                }
                return args.length == 3 ? matching(vault.currencies(), last) : Collections.emptyList();
            case "exchange":
                boolean currency = args.length == 2 || args.length == 3;
                return currency ? matching(vault.currencies(), last) : Collections.emptyList();
            case "transactions":
                return args.length == 1 ? null : Collections.emptyList();
            default:
                if (args.length == 1) {
                    List<String> allowed = new ArrayList<>();
                    for (String action : ECO) {
                        if (sender.hasPermission("economy.eco." + action)) {
                            allowed.add(action);
                        }
                    }
                    return matching(allowed, last);
                }
                if (args.length == 2) {
                    return null;
                }
                int at = args[0].equalsIgnoreCase("reset") ? 3 : 4;
                return args.length == at ? matching(vault.currencies(), last) : Collections.emptyList();
        }
    }

    static String ago(long seconds) {
        if (seconds < 60) {
            return Math.max(0, seconds) + "s";
        }
        if (seconds < 3600) {
            return seconds / 60 + "m";
        }
        return seconds < 86400 ? seconds / 3600 + "h" : seconds / 86400 + "d";
    }

    private UUID player(CommandSender sender, String name) {
        Player online = server.getPlayerExact(name);
        UUID player = online != null ? online.getUniqueId() : vault.find(name);
        if (player == null) {
            messages.send(sender, "unknown-player", "name", name);
        }
        return player;
    }

    private String name(UUID player, String fallback) {
        Player online = server.getPlayer(player);
        return online != null ? online.getName() : fallback;
    }

    private static boolean self(CommandSender sender, UUID player) {
        return sender instanceof Player && ((Player) sender).getUniqueId().equals(player);
    }

    private static List<String> matching(List<String> options, String typed) {
        return StringUtil.copyPartialMatches(typed, options, new ArrayList<>());
    }

}
