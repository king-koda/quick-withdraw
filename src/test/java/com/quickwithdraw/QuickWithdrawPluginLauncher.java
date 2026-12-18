package com.quickwithdraw;

import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;

public class QuickWithdrawPluginLauncher
{
	public static void main(String[] args) throws Exception
	{
		ExternalPluginManager.loadBuiltin(QuickWithdrawPlugin.class);
		RuneLite.main(args);
	}
}
