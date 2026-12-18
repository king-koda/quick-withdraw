package com.quickwithdraw;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

@ConfigGroup("quickwithdraw")
public interface QuickWithdrawConfig extends Config
{
	enum Layout
	{
		SINGLE("Single tile"),
		ZIGZAG_VERTICAL("Zigzag vertical"),
		ZIGZAG_HORIZONTAL("Zigzag horizontal");

		private final String label;

		Layout(String label)
		{
			this.label = label;
		}

		@Override
		public String toString()
		{
			return label;
		}
	}

	@ConfigItem(
		keyName = "layout",
		name = "Tile layout",
		description = "Choose one tile or four tiles in a vertical or horizontal zigzag."
	)
	default Layout layout()
	{
		return Layout.SINGLE;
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
