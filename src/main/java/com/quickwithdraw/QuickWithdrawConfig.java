package com.quickwithdraw;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

@ConfigGroup("quickwithdraw")
public interface QuickWithdrawConfig extends Config
{
	@ConfigItem(
		keyName = "fuzzyMatching",
		name = "Allow automatic variants",
		description = "If the exact item is unavailable, withdraw a variant of that item instead. Exact matches are always preferred. Changes to potion doses require Allow different potion doses. Variants listed in Custom Variants can still be withdrawn when automatic variants are disabled.."
	)
	default boolean fuzzyMatching()
	{
		return true;
	}

	@ConfigItem(
		keyName = "allowDifferentPotionDoses",
		name = "Allow different potion doses",
		description = "When the requested potion is unavailable, use the closest available dose of the same potion. Prefers higher doses."
	)
	default boolean allowDifferentPotionDoses()
	{
		return false;
	}

	@ConfigItem(
		keyName = "customVariants",
		name = "Custom item variants",
		description = "Enter one requested ID,variant ID pair per line (e.g. 2434,139). Each line permits the second item for the first. These exceptions apply even when automatic variants are off, and can be used to also override any potion dosage restrictions."
	)
	default String customVariants()
	{
		return "";
	}

	@ConfigItem(
		keyName = "debugLogging",
		name = "Enable debug logging",
		description = "Log Quick Withdraw's data sources and phase decisions for troubleshooting."
	)
	default boolean debugLogging()
	{
		return false;
	}
}
