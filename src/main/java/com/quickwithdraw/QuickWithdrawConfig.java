package com.quickwithdraw;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

@ConfigGroup("quickwithdraw")
public interface QuickWithdrawConfig extends Config
{
	@ConfigItem(
		keyName = "fuzzyMatching",
		name = "Allow variations of items",
		description = "If the exact item is unavailable, withdraw a variant of that item instead, such as a different potion dose. Exact matches are always preferred."
	)
	default boolean fuzzyMatching()
	{
		return true;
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
