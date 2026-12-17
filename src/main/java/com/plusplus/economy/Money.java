package com.plusplus.economy;

import com.plusplus.api.Config;
import com.plusplus.vault.api.VaultApi;
import org.bukkit.command.CommandSender;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Money {

    private static final Pattern AMOUNT =
            Pattern.compile("(\\d[\\d,]{0,40}(?:\\.\\d{1,40})?)([kmbt]?)", Pattern.CASE_INSENSITIVE);
    private static final String SUFFIXES = "kmbt";

    private final VaultApi vault;
    private final Config config;
    private final Messages messages;

    Money(VaultApi vault, Config config, Messages messages) {
        this.vault = vault;
        this.config = config;
        this.messages = messages;
    }

    String currencyArg(CommandSender sender, String[] args, int index) {
        if (args.length <= index) {
            return vault.defaultCurrency();
        }
        String currency = currencyNamed(vault, args[index]);
        if (currency == null) {
            messages.send(sender, "unknown-currency", "currency", args[index]);
        }
        return currency;
    }

    BigDecimal amount(CommandSender sender, String text, String currency, boolean zero) {
        BigDecimal value = parse(text);
        if (value == null) {
            messages.send(sender, "not-a-number", "amount", text);
            return null;
        }
        value = value.setScale(vault.decimals(currency), RoundingMode.DOWN);
        if (value.signum() == 0 && !zero) {
            messages.send(sender, "too-small", "amount", vault.format(currency, smallest(currency)));
            return null;
        }
        return value;
    }

    boolean atLeastMinimum(CommandSender sender, BigDecimal amount, String currency) {
        BigDecimal minimum = smallest(currency);
        for (String key : config.keys("min-pay")) {
            if (key.equalsIgnoreCase(currency)) {
                BigDecimal configured = parse(config.getString("min-pay." + key, ""));
                minimum = configured != null ? configured.max(minimum) : minimum;
            }
        }
        if (amount.compareTo(minimum) < 0) {
            messages.send(sender, "too-small", "amount", vault.format(currency, minimum));
            return false;
        }
        return true;
    }

    BigDecimal rate(String currency) {
        for (String key : config.keys("exchange")) {
            if (key.equalsIgnoreCase(currency)) {
                BigDecimal rate = parse(config.getString("exchange." + key, ""));
                return rate != null && rate.signum() > 0 ? rate : null;
            }
        }
        return null;
    }

    BigDecimal smallest(String currency) {
        return BigDecimal.ONE.movePointLeft(vault.decimals(currency));
    }

    static String currencyNamed(VaultApi vault, String name) {
        for (String currency : vault.currencies()) {
            if (currency.equalsIgnoreCase(name)) {
                return currency;
            }
        }
        return null;
    }

    static BigDecimal parse(String text) {
        Matcher matcher = AMOUNT.matcher(text);
        if (!matcher.matches()) {
            return null;
        }
        BigDecimal value = new BigDecimal(matcher.group(1).replace(",", ""));
        String suffix = matcher.group(2).toLowerCase(Locale.ROOT);
        return suffix.isEmpty() ? value : value.scaleByPowerOfTen(3 * (SUFFIXES.indexOf(suffix) + 1));
    }
}
