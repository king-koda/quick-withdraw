package com.quickwithdraw;

import com.google.inject.Provides;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.gameval.InventoryID;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.plugins.PluginManager;
import javax.inject.Inject;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.PluginMessage;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDependency;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.banktags.BankTagsPlugin;
import net.runelite.client.ui.overlay.OverlayManager;

@PluginDescriptor(
	name = "Quick Withdraw",
	description = "Bank tiles for withdrawing the active Inventory Setup",
	tags = {"bank", "inventory setups", "withdraw", "gear"}
)
@PluginDependency(BankTagsPlugin.class)
public class QuickWithdrawPlugin extends Plugin
{
	@Inject private QuickWithdrawOverlay overlay;
	@Inject private OverlayManager overlayManager;
	@Inject private ClientThread clientThread;
	@Inject private EventBus eventBus;
	@Inject private PluginManager pluginManager;

	private static final String SETUP_NAMESPACE = "inventory-setups";

	@Provides
	QuickWithdrawConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(QuickWithdrawConfig.class);
	}

	@Override
	protected void startUp()
	{
		final BankTagsPlugin bankTags = pluginManager.getPlugins().stream()
			.filter(BankTagsPlugin.class::isInstance)
			.map(BankTagsPlugin.class::cast)
			.findFirst()
			.orElseThrow(() -> new IllegalStateException("Bank Tags plugin is unavailable"));
		overlay.attachBankTags(bankTags);
		overlayManager.add(overlay);
		clientThread.invokeLater(this::refreshGuide);
	}

	@Override
	protected void shutDown()
	{
		overlayManager.remove(overlay);
		clientThread.invokeLater(overlay::resetSession);
	}

	private void refreshGuide()
	{
		final Map<String, Object> data = new HashMap<>();
		final List<Integer> setupEquipmentItemIds = new ArrayList<>();
		final List<Integer> setupInventoryItemIds = new ArrayList<>();
		data.put("equipmentItemIds", setupEquipmentItemIds);
		data.put("inventoryItemIds", setupInventoryItemIds);
		data.put("additionalItemIds", new ArrayList<Integer>());
		eventBus.post(new PluginMessage(SETUP_NAMESPACE, "get-active-setup-contents", data));
		final String inventorySetupName = data.get("activeSetup") instanceof String ? (String) data.get("activeSetup") : "";
		overlay.updateInventorySetup(inventorySetupName, setupEquipmentItemIds, setupInventoryItemIds);
		overlay.refreshBankTiles();
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if ("quickwithdraw".equals(event.getGroup()) && ("fuzzyMatching".equals(event.getKey()) || "customVariants".equals(event.getKey())
			|| "allowDifferentPotionDoses".equals(event.getKey())))
		{
			clientThread.invokeLater(() ->
			{
				if ("customVariants".equals(event.getKey()))
				{
					overlay.reloadItemResolver();
				}
				overlay.clearGuide();
				refreshGuide();
			});
		}
	}

	@Subscribe
	public void onPluginMessage(PluginMessage event)
	{
		if (SETUP_NAMESPACE.equals(event.getNamespace()) && "active-setup-changed".equals(event.getName()))
		{
			clientThread.invokeLater(this::refreshGuide);
		}
	}

	@Subscribe
	public void onGameTick(GameTick event)
	{
		refreshGuide();
	}

	@Subscribe
	public void onItemContainerChanged(ItemContainerChanged event)
	{
		final int containerId = event.getContainerId();
		if (containerId == InventoryID.WORN)
		{
			overlay.cacheWornItems(event.getItemContainer());
		}
		if (containerId == InventoryID.INV || containerId == InventoryID.WORN || containerId == InventoryID.BANK)
		{
			clientThread.invokeLater(() -> overlay.onInventoryUpdated(containerId == InventoryID.INV || containerId == InventoryID.WORN));
		}
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		overlay.resetSession();
	}

	@Subscribe(priority = 100)
	public void onMenuOptionClicked(MenuOptionClicked event)
	{
		overlay.handleMenuOptionClicked(event);
	}
}
