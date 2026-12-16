package com.plusplus.economy.api;

import org.bukkit.inventory.ItemStack;

import java.math.BigDecimal;

public interface EconomyApi {

    BigDecimal chequeValue(ItemStack item);
}
