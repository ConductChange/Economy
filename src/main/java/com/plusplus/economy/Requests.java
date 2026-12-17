package com.plusplus.economy;

import com.plusplus.api.Config;
import com.plusplus.vault.api.VaultApi;
import org.bukkit.Server;
import org.bukkit.entity.Player;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

final class Requests {

    static final List<String> ANSWERS = Arrays.asList("accept", "deny", "cancel");

    private final Server server;
    private final VaultApi vault;
    private final Config config;
    private final Messages messages;
    private final History history;
    private final Money money;
    private final Map<UUID, Map<UUID, Request>> requests = new HashMap<>();

    Requests(Server server, VaultApi vault, Config config, Messages messages, History history, Money money) {
        this.server = server;
        this.vault = vault;
        this.config = config;
        this.messages = messages;
        this.history = history;
        this.money = money;
    }

    boolean handle(Player player, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("list")) {
            list(player);
            return true;
        }
        String action = args.length == 2 ? args[0].toLowerCase(Locale.ROOT) : "";
        if (ANSWERS.contains(action)) {
            Player other = server.getPlayerExact(args[1]);
            if (other == null) {
                messages.send(player, "request-none", "name", args[1]);
            } else if (action.equals("cancel")) {
                cancel(player, other);
            } else {
                answer(player, other, action.equals("accept"));
            }
            return true;
        }
        if (args.length < 2 || args.length > 3) {
            return false;
        }
        ask(player, args);
        return true;
    }

    private void ask(Player player, String[] args) {
        Player target = server.getPlayerExact(args[0]);
        if (target == null) {
            messages.send(player, "offline", "name", args[0]);
            return;
        }
        if (target == player) {
            messages.send(player, "not-yourself");
            return;
        }
        String currency = money.currencyArg(player, args, 2);
        BigDecimal amount = currency == null ? null : money.amount(player, args[1], currency, false);
        if (amount == null || !money.atLeastMinimum(player, amount, currency)) {
            return;
        }
        int limit = Math.max(1, config.getInt("request-limit", 5));
        Map<UUID, Request> incoming = incoming(target.getUniqueId());
        if (incoming.containsKey(player.getUniqueId())) {
            messages.send(player, "request-exists", "name", target.getName());
        } else if (outgoing(player.getUniqueId()).size() >= limit) {
            messages.send(player, "request-too-many");
        } else if (incoming.size() >= limit) {
            messages.send(player, "request-full", "name", target.getName());
        } else {
            incoming.put(player.getUniqueId(), new Request(currency, amount));
            String formatted = vault.format(currency, amount);
            messages.send(player, "request-sent", "name", target.getName(), "amount", formatted);
            messages.send(target, "request-received", "name", player.getName(), "amount", formatted);
        }
    }

    private void answer(Player player, Player requester, boolean accept) {
        Map<UUID, Request> incoming = incoming(player.getUniqueId());
        Request request = incoming.get(requester.getUniqueId());
        if (request == null || request.cancelled) {
            messages.send(player, "request-none", "name", requester.getName());
            return;
        }
        String formatted = vault.format(request.currency, request.amount);
        if (!accept) {
            incoming.remove(requester.getUniqueId());
            messages.send(player, "request-denied", "name", requester.getName());
            messages.send(requester, "request-denied-by", "name", player.getName(), "amount", formatted);
            return;
        }
        if (!vault.pay(player.getUniqueId(), requester.getUniqueId(), request.currency, request.amount)) {
            messages.send(player, "not-enough", "amount", formatted);
            return;
        }
        incoming.remove(requester.getUniqueId());
        history.add(player.getUniqueId(), History.SENT, request.amount, request.currency, requester.getName());
        history.add(requester.getUniqueId(), History.RECEIVED, request.amount, request.currency, player.getName());
        messages.send(player, "request-accepted", "name", requester.getName(), "amount", formatted);
        messages.send(requester, "request-accepted-by", "name", player.getName(), "amount", formatted);
    }

    private void cancel(Player player, Player target) {
        Request request = incoming(target.getUniqueId()).get(player.getUniqueId());
        if (request == null || request.cancelled) {
            messages.send(player, "request-none", "name", target.getName());
            return;
        }
        request.cancelled = true;
        messages.send(player, "request-cancelled", "name", target.getName());
    }

    private void list(Player player) {
        List<String> lines = new ArrayList<>();
        for (Map.Entry<UUID, Request> entry : incoming(player.getUniqueId()).entrySet()) {
            line(lines, "request-list-in", entry.getKey(), entry.getValue());
        }
        for (Map.Entry<UUID, Request> entry : outgoing(player.getUniqueId()).entrySet()) {
            line(lines, "request-list-out", entry.getKey(), entry.getValue());
        }
        if (lines.isEmpty()) {
            messages.send(player, "request-list-empty");
        }
        for (String line : lines) {
            player.sendMessage(line);
        }
    }

    private void line(List<String> lines, String key, UUID other, Request request) {
        Player online = server.getPlayer(other);
        if (!request.cancelled && online != null) {
            String amount = vault.format(request.currency, request.amount);
            lines.add(messages.get(key, "name", online.getName(), "amount", amount));
        }
    }

    private Map<UUID, Request> incoming(UUID player) {
        Map<UUID, Request> incoming = requests.computeIfAbsent(player, key -> new HashMap<>());
        long expiry = Math.max(1, config.getLong("request-expiry-seconds", 120)) * 1000;
        incoming.values().removeIf(request -> System.currentTimeMillis() - request.made > expiry);
        return incoming;
    }

    private Map<UUID, Request> outgoing(UUID player) {
        Map<UUID, Request> outgoing = new HashMap<>();
        for (UUID target : new ArrayList<>(requests.keySet())) {
            Request request = incoming(target).get(player);
            if (request != null) {
                outgoing.put(target, request);
            }
        }
        return outgoing;
    }

    void forget(UUID player) {
        requests.remove(player);
        for (Iterator<Map<UUID, Request>> it = requests.values().iterator(); it.hasNext(); ) {
            Map<UUID, Request> incoming = it.next();
            incoming.remove(player);
            if (incoming.isEmpty()) {
                it.remove();
            }
        }
    }

    private static final class Request {

        final String currency;
        final BigDecimal amount;
        final long made = System.currentTimeMillis();
        boolean cancelled;

        Request(String currency, BigDecimal amount) {
            this.currency = currency;
            this.amount = amount;
        }
    }
}
