package com.quickwithdraw;

import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.IntUnaryOperator;
import java.util.stream.Collectors;
import javax.inject.Inject;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.Item;
import net.runelite.api.ItemComposition;
import net.runelite.api.ItemContainer;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemVariationMapping;
import net.runelite.client.plugins.bank.BankSearch;
import net.runelite.client.plugins.banktags.BankTagsPlugin;
import net.runelite.client.plugins.banktags.BankTagsService;
import net.runelite.client.plugins.banktags.tabs.Layout;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.tooltip.TooltipManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


/** A temporary bank layout cell backed by RuneLite's normal withdraw menu. */
class QuickWithdrawOverlay extends Overlay
{
	private static final int EQUIP_COOLDOWN_SECONDS = 3;

	private final QuickWithdrawState withdrawalState = new QuickWithdrawState();


	private final Client client;
	private final ClientThread clientThread;
	private final BankSearch bankSearch;
	private final ItemManager itemManager;
	private final QuickWithdrawConfig config;
	private QuickWithdrawItemResolver quickWithdrawItemResolver;
	private final QuickWithdrawTile quickWithdrawTile;
	private InventorySetup activeInventorySetup;
	private BankTagsPlugin activeBankTags;
	private Layout originalBankLayout;
	private Layout temporaryBankLayout;
	private int originalBankTagsOptions;
	private int withdrawalTileSlot;
	private static final QuickWithdrawItemResolver.CurrentItemToWithdraw NO_ITEM_TO_WITHDRAW =
		new QuickWithdrawItemResolver.CurrentItemToWithdraw(-1, new Item(-1, 0), 0, false, false, false, "");
	private QuickWithdrawItemResolver.CurrentItemToWithdraw currentItemToWithdraw = NO_ITEM_TO_WITHDRAW;
	private int displayedItemId = -1;
	private int unequippedGearItemId = -1;

	@Inject
	QuickWithdrawOverlay(Client client, ClientThread clientThread, BankSearch bankSearch,
						 ItemManager itemManager, QuickWithdrawConfig config, TooltipManager tooltipManager)
	{
		this.client = client;
		this.clientThread = clientThread;
		this.bankSearch = bankSearch;
		this.itemManager = itemManager;
		this.config = config;
		reloadItemResolver();
		this.quickWithdrawTile = new QuickWithdrawTile(client, itemManager, tooltipManager);
		setPosition(OverlayPosition.DYNAMIC);
		setLayer(OverlayLayer.ABOVE_WIDGETS);
	}

	void reloadItemResolver()
	{
		quickWithdrawItemResolver = new QuickWithdrawItemResolver(config.customVariants(), itemManager::canonicalize);
	}

	void refresh(InventorySetup selectedInventorySetup, BankTagsPlugin bankTagsPlugin)
	{
		final Widget bank = client.getWidget(InterfaceID.Bankmain.ITEMS);
		if (selectedInventorySetup == null || !selectedInventorySetup.isFilterBank()
			|| bankTagsPlugin == null || bank == null || bank.isHidden()
			|| !selectedInventorySetup.getTagName().equals(bankTagsPlugin.getActiveTag())
			|| bankTagsPlugin.getActiveLayout() == null)
		{
			clearWithdrawalOverlay();
			return;
		}
		if (activeInventorySetup != selectedInventorySetup || activeBankTags != bankTagsPlugin)
		{
			clearWithdrawalOverlay();
		}
		if (!isUsingExpectedBankLayout())
		{
			temporaryBankLayout = null;
			activeInventorySetup = selectedInventorySetup;
			activeBankTags = bankTagsPlugin;
			originalBankLayout = bankTagsPlugin.getActiveLayout();
			originalBankTagsOptions = bankTagsPlugin.getOptions();
			withdrawalTileSlot = QuickWithdrawTile.findFreeSlot(originalBankLayout, (bank.getHeight() + BankTagsPlugin.BANK_ITEM_Y_PADDING) / QuickWithdrawTile.STEP_Y);
		}

		final int previouslyDisplayedItemId = displayedItemId;
		final int quantityNeededBeforeRefresh = currentItemToWithdraw.quantityNeeded;
		updateCurrentItemToWithdraw();
		withdrawalState.updateWithdrawalLock(displayedItemId != previouslyDisplayedItemId || currentItemToWithdraw.quantityNeeded < quantityNeededBeforeRefresh,
			client.getTickCount());
		if (withdrawalState.isInEquipCooldown())
		{
			// A setup can be opened with all gear already in the bag.
			if (temporaryBankLayout == null)
			{
				temporaryBankLayout = new Layout(originalBankLayout);
				temporaryBankLayout.setItemAtPos(-1, withdrawalTileSlot);
				activeBankTags.openTag(originalBankLayout.getTag(), temporaryBankLayout,
					originalBankTagsOptions & ~BankTagsService.OPTION_ALLOW_MODIFICATIONS);
				bankSearch.layoutBank();
			}
			return;
		}
		if (displayedItemId < 0)
		{
			restoreOriginalBankLayout();
			return;
		}

		// Let Bank Tags resolve the requested item against potion storage as well as the bank.
		final int itemToShowOnTileId = withdrawalState.isInInventoryPhase() && !isGearEquipped()
				? -1 : displayedItemId;

		if (temporaryBankLayout == null)
		{
			temporaryBankLayout = new Layout(originalBankLayout);
			temporaryBankLayout.setItemAtPos(itemToShowOnTileId, withdrawalTileSlot);
			activeBankTags.openTag(originalBankLayout.getTag(), temporaryBankLayout,
					originalBankTagsOptions & ~BankTagsService.OPTION_ALLOW_MODIFICATIONS);
			bankSearch.layoutBank();
		}
		else if (temporaryBankLayout.getItemAtPos(withdrawalTileSlot) != itemToShowOnTileId)
		{
			temporaryBankLayout.setItemAtPos(itemToShowOnTileId, withdrawalTileSlot);
			bankSearch.layoutBank();
		}
		if (itemToShowOnTileId > 0 && currentItemToWithdraw.bankItem.getQuantity() == 0)
		{
			useBankTagsTileItemIfAllowed(itemToShowOnTileId);
		}
	}

	// Bank Tags can show a potion from storage in this slot. Placeholder tiles
	// use Integer.MAX_VALUE as their displayed quantity.
	private void useBankTagsTileItemIfAllowed(int itemIdToShowOnTile)
	{
		final Widget bankItems = client.getWidget(InterfaceID.Bankmain.ITEMS);
		final Widget withdrawalTileWidget = bankItems == null ? null : bankItems.getChild(withdrawalTileSlot);
		if (withdrawalTileWidget == null || withdrawalTileWidget.isHidden() || withdrawalTileWidget.getItemQuantity() <= 0
			|| withdrawalTileWidget.getItemQuantity() == Integer.MAX_VALUE || withdrawalTileWidget.getItemId() <= 0)
		{
			return;
		}

		final int tileItemId = itemManager.canonicalize(withdrawalTileWidget.getItemId());
		final int resolvedItemId = quickWithdrawItemResolver.resolveItemId(itemIdToShowOnTile, Set.of(tileItemId), config.fuzzyMatching(),
			ItemVariationMapping::map, itemId -> itemManager.getItemComposition(itemId).getName(), config.allowDifferentPotionDoses());
		if (resolvedItemId != tileItemId)
		{
			return;
		}

		final boolean isDifferentDose = QuickWithdrawItemResolver.isDifferentPotionDosage(itemIdToShowOnTile, tileItemId,
			itemId -> itemManager.getItemComposition(itemId).getName());
		final String warning = isDifferentDose
			? "Using " + itemManager.getItemComposition(tileItemId).getName()
				+ " instead of " + itemManager.getItemComposition(itemIdToShowOnTile).getName() + "."
			: "";
		currentItemToWithdraw = new QuickWithdrawItemResolver.CurrentItemToWithdraw(currentItemToWithdraw.requestedItemId,
			new Item(withdrawalTileWidget.getItemId(), withdrawalTileWidget.getItemQuantity()), currentItemToWithdraw.quantityNeeded,
			tileItemId != itemIdToShowOnTile, isDifferentDose, false, warning);
		displayedItemId = tileItemId;
	}

	private void updateCurrentItemToWithdraw()
	{
		currentItemToWithdraw = NO_ITEM_TO_WITHDRAW;

		final Map<Integer, Integer> inventoryCounts = countItemsInContainer(InventoryID.INV);
		final Map<Integer, Integer> equipmentCounts = countItemsInContainer(InventoryID.WORN);

		withdrawalState.applyOptimisticWithdrawalsToInventoryCounts(inventoryCounts, equipmentCounts, itemManager::canonicalize);

		final ItemContainer bank = client.getItemContainer(InventoryID.BANK);
		displayedItemId = -1;
		final Item[] bankItems = getBankItems(bank);
		quickWithdrawItemResolver.resolveSetupItems(bankItems, inventoryCounts, equipmentCounts, activeInventorySetup.getEquipment(), activeInventorySetup.getInventory(),
			withdrawalState.getBankItemIdsWithWithdrawAllClicks(), itemManager, config.allowDifferentPotionDoses());
		if (withdrawalState.isInEquipCooldown())
		{
			// The timer is a reminder. Only confirmed equipment advances the guide.
			if (!isGearEquipped())
			{
				return;
			}
			withdrawalState.startInventoryPhase();
		}
		if (shouldReturnToGearPhase(inventoryCounts, equipmentCounts))
		{
			withdrawalState.returnToGearPhase();
		}
		if (withdrawalState.isInGearPhase())
		{
			updateUnequippedGearId();
			final QuickWithdrawItemResolver.CurrentItemToWithdraw currentGearItemToWithdraw = findNextGearItemToWithdraw(inventoryCounts, equipmentCounts, bankItems);
			if (currentGearItemToWithdraw != null)
			{
				setCurrentItemToWithdraw(currentGearItemToWithdraw);
				return;
			}
			if (!isGearEquipped())
			{
				withdrawalState.startEquipCooldown(EQUIP_COOLDOWN_SECONDS);
				return;
			}

			withdrawalState.startInventoryPhase();
		}
		else
		{
			reserveGearBeforeInventoryWithdrawal(activeInventorySetup.getEquipment(), inventoryCounts, equipmentCounts);
		}
		updateUnequippedGearId();
		final QuickWithdrawItemResolver.CurrentItemToWithdraw currentInventoryItemToWithdraw = quickWithdrawItemResolver.findNextItemToWithdraw(
			activeInventorySetup.getInventory(), inventoryCounts, null, bankItems, withdrawalState.getBankItemIdsWithWithdrawAllClicks(), itemManager);
		if (currentInventoryItemToWithdraw != null)
		{
			setCurrentItemToWithdraw(currentInventoryItemToWithdraw);
		}
	}


	private boolean shouldReturnToGearPhase(Map<Integer, Integer> inventoryCounts, Map<Integer, Integer> equipmentCounts)
	{
		if (!withdrawalState.isInInventoryPhase() || "unavailable".equals(equipmentDataSource) || isGearEquipped())
		{
			return false;
		}
		return hasMissingGear(activeInventorySetup.getEquipment(), inventoryCounts, equipmentCounts);
	}

	static boolean hasMissingGear(List<QuickWithdrawItem> gearItems, Map<Integer, Integer> inventoryCounts,
		Map<Integer, Integer> equipmentCounts)
	{
		// Check copies so this check does not reserve gear for the next withdrawal.
		final Map<Integer, Integer> inventoryCountCopy = new HashMap<>(inventoryCounts);
		final Map<Integer, Integer> equipmentCountCopy = new HashMap<>(equipmentCounts);
		for (QuickWithdrawItem gear : gearItems)
		{
			if (QuickWithdrawItemResolver.countMissingQuantity(gear, inventoryCountCopy, equipmentCountCopy) > 0)
			{
				return true;
			}
		}
		return false;
	}

	private QuickWithdrawItemResolver.CurrentItemToWithdraw findNextGearItemToWithdraw(
		Map<Integer, Integer> inventoryCounts, Map<Integer, Integer> equipmentCounts, Item[] bankItems)
	{
		return quickWithdrawItemResolver.findNextItemToWithdraw(activeInventorySetup.getEquipment(), inventoryCounts, equipmentCounts,
			bankItems, withdrawalState.getBankItemIdsWithWithdrawAllClicks(), itemManager);
	}

	static void reserveGearBeforeInventoryWithdrawal(List<QuickWithdrawItem> gearItems,
		Map<Integer, Integer> inventoryCounts, Map<Integer, Integer> equipmentCounts)
	{
		for (QuickWithdrawItem gear : gearItems)
		{
			QuickWithdrawItemResolver.countMissingQuantity(gear, inventoryCounts, equipmentCounts);
		}
	}

	private void updateUnequippedGearId()
	{
		final Item[] worn = readEquippedItems();
		unequippedGearItemId = activeInventorySetup == null || "unavailable".equals(equipmentDataSource) ? -1 : findUnequippedGear(
			activeInventorySetup.getEquipment(), worn, itemManager::canonicalize);
	}

	private void setCurrentItemToWithdraw(QuickWithdrawItemResolver.CurrentItemToWithdraw currentItem)
	{
		currentItemToWithdraw = currentItem;
		displayedItemId = itemManager.canonicalize(currentItem.bankItem.getId());
	}

	private boolean isGearEquipped()
	{
		final Item[] equipment = readEquippedItems();
		return canAdvanceToInventory(activeInventorySetup.getEquipment(), !"unavailable".equals(equipmentDataSource),
			equipment, itemManager::canonicalize);
	}

	static boolean canAdvanceToInventory(List<QuickWithdrawItem> gear, boolean equipmentAvailable,
		Item[] equipment, IntUnaryOperator canonicalize)
	{
		if (gear.stream().noneMatch(item -> item.getId() > 0))
		{
			return true;
		}
		return equipmentAvailable && equipment != null && hasAllGearEquipped(gear, equipment, canonicalize);
	}

	static boolean hasAllGearEquipped(List<QuickWithdrawItem> gearToEquipList,
									  Item[] equippedGear, IntUnaryOperator canonicalize)
	{
		return findUnequippedGear(gearToEquipList, equippedGear, canonicalize) == -1;
	}

	static int findUnequippedGear(List<QuickWithdrawItem> gearToEquipList, Item[] equippedGear, IntUnaryOperator canonicalize)
	{
		for (int equipmentSlotIndex = 0; equipmentSlotIndex < gearToEquipList.size(); equipmentSlotIndex++)
		{
			final QuickWithdrawItem gearToEquip = gearToEquipList.get(equipmentSlotIndex);

			if (gearToEquip.getId() <= 0)
			{
				continue;
			}

			final Item item = equipmentSlotIndex < equippedGear.length ? equippedGear[equipmentSlotIndex] : null;

			if (item == null || item.getId() <= 0 || item.getQuantity() < Math.max(1, gearToEquip.getQuantity())
				|| !gearToEquip.matches(canonicalize.applyAsInt(item.getId())))
			{
				return gearToEquip.getId();
			}
		}

		return -1;
	}


	private Map<Integer, Integer> countItemsInContainer(int containerId)
	{
		final Map<Integer, Integer> result = new LinkedHashMap<>();
		final ItemContainer container = client.getItemContainer(containerId);
		if (containerId == InventoryID.WORN)
		{
			return countItemsById(readEquippedItems());
		}
		if (containerId == InventoryID.INV)
		{
			final Item[] inventory = readInventoryItems();
			return inventory == null ? result : countItemsById(inventory);
		}
		if (container != null)
		{
			for (Item item : container.getItems())
			{
				if (item.getId() > 0 && item.getQuantity() > 0)
				{
					result.merge(itemManager.canonicalize(item.getId()), item.getQuantity(), Integer::sum);
				}
			}
		}
		return result;
	}

	// Used by the standalone capacity guard before forwarding a tile click.
	boolean isTileWithdrawal(MenuOptionClicked menuClick)
	{
		if (!isTemporaryBankLayoutActive() || menuClick.getMenuOption() == null || !menuClick.getMenuOption().startsWith("Withdraw-"))
		{
			return false;
		}
		final Widget widget = menuClick.getWidget();
		final Rectangle bounds = quickWithdrawTile.bounds(withdrawalTileSlot);
		return widget != null && widget.getBounds() != null && bounds != null
			&& (menuClick.getParam1() == InterfaceID.Bankmain.ITEMS
				|| menuClick.getParam1() == InterfaceID.Bankmain.BANKTAGS_DISPLAY_ITEMS)
			&& bounds.contains(widget.getBounds().getCenterX(), widget.getBounds().getCenterY());
	}

	void onWithdraw(MenuOptionClicked menuClick)
	{
		if (!isTemporaryBankLayoutActive() || menuClick.isConsumed() || menuClick.getMenuOption() == null || !menuClick.getMenuOption().startsWith("Withdraw-"))
		{
			return;
		}
		final Widget widget = menuClick.getWidget();
		final Rectangle bounds = quickWithdrawTile.bounds(withdrawalTileSlot);
		if (widget == null || bounds == null || (menuClick.getParam1() != InterfaceID.Bankmain.ITEMS
			&& menuClick.getParam1() != InterfaceID.Bankmain.BANKTAGS_DISPLAY_ITEMS)
			|| !bounds.contains(widget.getBounds().getCenterX(), widget.getBounds().getCenterY()))
		{
			return;
		}
		if (withdrawalState.isWithdrawalBlocked()
			|| currentItemToWithdraw.bankItem.getQuantity() == 0 || widget.getItemId() <= 0 || itemManager.canonicalize(widget.getItemId()) != displayedItemId)
		{
			menuClick.consume();
			return;
		}
		if (withdrawalState.isInInventoryPhase() && !isGearEquipped())
		{
			menuClick.consume();
			return;
		}
		final int quantity = Math.min(getQuantityFromWithdrawOption(menuClick.getMenuOption()), currentItemToWithdraw.bankItem.getQuantity());
		if (quantity <= 0)
		{
			withdrawalState.lockUnknownAmount(client.getTickCount());
			return;
		}
		if ("Withdraw-All".equals(menuClick.getMenuOption()))
		{
			withdrawalState.markWithdrawAllClicked(currentItemToWithdraw.bankItem.getId());
		}
		withdrawalState.blockClicksUntilTileUpdated();
		final int withdrawalItemId = displayedItemId;
		final int currentlyHeldQuantity = countItemsInContainer(InventoryID.INV).getOrDefault(withdrawalItemId, 0)
			+ countItemsInContainer(InventoryID.WORN).getOrDefault(withdrawalItemId, 0);
		final boolean isStackable = itemManager.getItemComposition(currentItemToWithdraw.bankItem.getId()).isStackable();
		final int freeSlots = isStackable ? 0 : new InventorySpace(readInventoryItems(), itemManager::canonicalize).getFreeInventorySlots();
		withdrawalState.recordWithdrawal(withdrawalItemId, quantity, currentlyHeldQuantity, isStackable, freeSlots);
		// Let the bank handle the click before we replace the item in the tile.
		final InventorySetup clickedSetup = activeInventorySetup;
		final BankTagsPlugin clickedBank = activeBankTags;
		clientThread.invokeLater(() ->
		{
			if (activeInventorySetup == clickedSetup && activeBankTags == clickedBank)
			{
				if (isTemporaryBankLayoutActive())
				{
					refresh(clickedSetup, clickedBank);
				}
				// Consecutive copies can occupy the same tile with the same ID and quantity.
				// A completed optimistic refresh still makes the next click valid.
				withdrawalState.allowClicksAfterTileUpdate();
			}
		});
	}

	private int getQuantityFromWithdrawOption(String menuOption)
	{
		if ("Withdraw-All".equals(menuOption))
		{
			return currentItemToWithdraw.bankItem.getQuantity();
		}
		if ("Withdraw-All-but-1".equals(menuOption))
		{
			return Math.max(0, currentItemToWithdraw.bankItem.getQuantity() - 1);
		}
		try
		{
			return Integer.parseInt(menuOption.substring("Withdraw-".length()));
		}
		catch (NumberFormatException e)
		{
			return 0;
		}
	}

	private boolean isTemporaryBankLayoutActive()
	{
		return temporaryBankLayout != null && activeBankTags.getActiveLayout() == temporaryBankLayout;
	}

	private boolean isUsingExpectedBankLayout()
	{
		return activeBankTags != null && (isTemporaryBankLayoutActive() || (temporaryBankLayout == null && activeBankTags.getActiveLayout() == originalBankLayout));
	}

	private void restoreOriginalBankLayout()
	{
		if (isTemporaryBankLayoutActive())
		{
			activeBankTags.openTag(originalBankLayout.getTag(), originalBankLayout, originalBankTagsOptions);
			final Widget bank = client.getWidget(InterfaceID.Bankmain.ITEMS);
			if (bank != null && !bank.isHidden())
			{
				bankSearch.layoutBank();
			}
		}
		temporaryBankLayout = null;
	}

	void clearWithdrawalOverlay()
	{
		restoreOriginalBankLayout();
		originalBankLayout = null;
		activeInventorySetup = null;
		activeBankTags = null;
		displayedItemId = -1;
		unequippedGearItemId = -1;
		withdrawalState.resetWithdrawals();
		currentItemToWithdraw = NO_ITEM_TO_WITHDRAW;
	}

	private Item[] getBankItems(ItemContainer bank)
	{
		// Layout widgets can also represent potion storage. Keep them out of
		// the bank search so real bank items always take priority.
		return bank == null ? new Item[0] : bank.getItems().clone();
	}

	@Override
	public Dimension render(Graphics2D graphics)
	{
		final Rectangle cell = isTemporaryBankLayoutActive() || (withdrawalState.isInEquipCooldown() && isUsingExpectedBankLayout())
			? quickWithdrawTile.bounds(withdrawalTileSlot) : null;
		if (cell == null)
		{
			return null;
		}
		if (withdrawalState.isInEquipCooldown())
		{
			quickWithdrawTile.drawCooldown(graphics, cell, withdrawalState.getEquipCooldownEndsAtNanos(), "unavailable".equals(equipmentDataSource));
		}
		else if (displayedItemId > 0)
		{
			quickWithdrawTile.drawTooltip(cell, currentItemToWithdraw.requestedItemId, displayedItemId, currentItemToWithdraw.bankItem.getQuantity());
			final Item[] inventory = readInventoryItems();
			if (currentItemToWithdraw.bankItem.getQuantity() > 0 && inventory != null
				&& !projectedSpace(inventory).canReceive(displayedItemId,
					itemManager.getItemComposition(currentItemToWithdraw.bankItem.getId()).isStackable()))
			{
				quickWithdrawTile.drawFull(graphics, cell);
				return null;
			}
			final boolean isItemUnavailableForWithdrawal = currentItemToWithdraw.bankItem.getQuantity() == 0;
			final boolean isBlockedByUnequippedGear = withdrawalState.isInInventoryPhase() && !isGearEquipped();
			quickWithdrawTile.drawItem(graphics, cell, displayedItemId, unequippedGearItemId, isItemUnavailableForWithdrawal, isBlockedByUnequippedGear,
				currentItemToWithdraw.isMismatchedDose, currentItemToWithdraw.isVariant, currentItemToWithdraw.isDifferentDose);
		}
		return null;
	}

	// Standalone integration and bank layout handling.
	private static final Logger log = LoggerFactory.getLogger(QuickWithdrawOverlay.class);
	private static final int INVENTORY_SIZE = 28;
	private BankTagsPlugin connectedBankTags;
	private InventorySetup cachedInventorySetup;
	private String inventorySetupName = "";
	private List<Integer> setupEquipmentItemIds = List.of();
	private List<Integer> setupInventoryItemIds = List.of();
	private String currentStatusMessage = "";
	private long statusMessageChangedAtNanos;
	private Item[] cachedEquippedItems;
	private String inventoryDataSource = "unavailable";
	private String equipmentDataSource = "unavailable";
	private String lastDebugState = "";
	private final Set<String> announcedProblems = new HashSet<>();

	void attachBankTags(BankTagsPlugin bankTagsPlugin)
	{
		connectedBankTags = bankTagsPlugin;
	}

	void updateInventorySetup(String inventorySetupName, List<Integer> newSetupEquipmentItemIds, List<Integer> newSetupInventoryItemIds)
	{
		if (!this.inventorySetupName.equals(inventorySetupName)
			|| !this.setupEquipmentItemIds.equals(newSetupEquipmentItemIds)
			|| !this.setupInventoryItemIds.equals(newSetupInventoryItemIds))
		{
			quickWithdrawItemResolver.clearCachedMatches();
			clearGuide();
			this.inventorySetupName = inventorySetupName;
			this.setupEquipmentItemIds = newSetupEquipmentItemIds;
			this.setupInventoryItemIds = newSetupInventoryItemIds;
		}
	}

	void cacheWornItems(ItemContainer container)
	{
		if (container != null)
		{
			cachedEquippedItems = container.getItems().clone();
		}
	}

	void onInventoryUpdated(boolean depositCompleted)
	{
		if (withdrawalState.isWaitingForDeposit() && depositCompleted)
		{
			clearGuide();
		}
		refreshBankTiles();
	}

	void resetSession()
	{
		quickWithdrawItemResolver.clearCachedMatches();
		clearGuide();
		cachedEquippedItems = null;
		inventoryDataSource = "unavailable";
		equipmentDataSource = "unavailable";
		lastDebugState = "";
		currentStatusMessage = "";
		statusMessageChangedAtNanos = 0;
		announcedProblems.clear();
		inventorySetupName = "";
		setupEquipmentItemIds = List.of();
		setupInventoryItemIds = List.of();
	}

	void refreshBankTiles()
	{
		if (connectedBankTags == null)
		{
			return;
		}
		final Widget bank = client.getWidget(InterfaceID.Bankmain.ITEMS);
		if (bank == null || bank.isHidden())
		{
			clearWithdrawalOverlay();
			currentStatusMessage = "";
			announcedProblems.clear();
			return;
		}
		final String tag = connectedBankTags.getActiveTag();
		if (tag == null || !tag.startsWith("_invsetup_"))
		{
			// The regular bank and other bank tags do not need Quick Withdraw.
			clearWithdrawalOverlay();
			cachedInventorySetup = null;
			announceStatusInChat("");
			return;
		}
		if (inventorySetupName.isEmpty() || connectedBankTags.getActiveLayout() == null)
		{
			clearWithdrawalOverlay();
			cachedInventorySetup = null;
			announceStatusInChat(inventorySetupName.isEmpty()
				? "Inventory Setups has not shared the active setup. Reopen the setup."
				: "Enable layouts in Inventory Setups, then reopen the setup.");
			return;
		}
		if (cachedInventorySetup == null || !tag.equals(cachedInventorySetup.getTagName()))
		{
			clearWithdrawalOverlay();
			cachedInventorySetup = new InventorySetup(tag,
				canonicalSetupItems(setupEquipmentItemIds, itemManager::canonicalize),
				canonicalSetupItems(setupInventoryItemIds, itemManager::canonicalize), config.fuzzyMatching());
		}
		if (readInventoryItems() == null)
		{
			restoreOriginalBankLayout();
			announceStatusInChat("Waiting for current inventory data. Reopen the bank if this continues.");
			return;
		}
		refresh(cachedInventorySetup, connectedBankTags);
		debugState(readEquippedItems(), readInventoryItems(), withdrawalState.getWithdrawalPhase().name(), unequippedGearItemId);
		announceStatusInChat(currentItemToWithdraw.warning);
	}

	// Setup IDs can refer to worn versions, such as Boots of lightness (89).
	static List<Integer> canonicalSetupItems(List<Integer> items, IntUnaryOperator canonicalize)
	{
		return items.stream().map(itemId -> itemId > 0 ? canonicalize.applyAsInt(itemId) : itemId)
			.collect(Collectors.toList());
	}

	static final class InventorySetup
	{
		private final String tagName;
		private final List<QuickWithdrawItem> equipment;
		private final List<QuickWithdrawItem> inventory;

		InventorySetup(String tagName, List<Integer> equipment, List<Integer> inventory, boolean fuzzy)
		{
			this.tagName = tagName;
			this.equipment = equipment.stream().map(itemId -> new QuickWithdrawItem(itemId, fuzzy)).collect(Collectors.toList());
			this.inventory = inventory.stream().map(itemId -> new QuickWithdrawItem(itemId, fuzzy)).collect(Collectors.toList());
		}

		String getTagName() { return tagName; }
		boolean isFilterBank() { return true; }
		List<QuickWithdrawItem> getEquipment() { return equipment; }
		List<QuickWithdrawItem> getInventory() { return inventory; }
	}


	private Map<Integer, Integer> countItemsById(Item[] items)
	{
		final Map<Integer, Integer> itemCounts = new HashMap<>();
		if (items == null) return itemCounts;
		for (Item item : items)
		{
			if (item != null && item.getId() > 0 && item.getQuantity() > 0)
			{
				itemCounts.merge(itemManager.canonicalize(item.getId()), item.getQuantity(), Integer::sum);
			}
		}
		return itemCounts;
	}

	// The bank side panel can remain available when the inventory container is missing.
	private Item[] readInventoryItems()
	{
		final ItemContainer inventoryContainer = client.getItemContainer(InventoryID.INV);
		if (inventoryContainer != null)
		{
			inventoryDataSource = "container";
			return inventoryContainer.getItems().clone();
		}
		final Widget panel = client.getWidget(InterfaceID.Bankside.ITEMS);
		if (panel != null && !panel.isHidden())
		{
			final Item[] items = itemsFromBankSide(panel.getChildren());
			if (items != null)
			{
				inventoryDataSource = "bank widget";
				return items;
			}
		}
		// No live inventory source is available yet.
		inventoryDataSource = "unavailable";
		return null;
	}

	static Item[] itemsFromBankSide(Widget[] children)
	{
		if (children == null || children.length < INVENTORY_SIZE)
		{
			return null;
		}
		final Item[] items = new Item[INVENTORY_SIZE];
		for (Widget child : children)
		{
			if (child == null)
			{
				continue;
			}
			final int slot = child.getIndex();
			// Bank-side widgets use BLANKOBJECT for empty slots.
			if (slot >= 0 && slot < items.length && child.getItemId() > 0
				&& child.getItemId() != ItemID.BLANKOBJECT && child.getItemQuantity() > 0)
			{
				items[slot] = new Item(child.getItemId(), child.getItemQuantity());
			}
		}
		return items;
	}

	private Item[] readEquippedItems()
	{
		final ItemContainer equippedGear = client.getItemContainer(InventoryID.WORN);
		if (equippedGear != null)
		{
			equipmentDataSource = "container";
			cachedEquippedItems = equippedGear.getItems().clone();
			return cachedEquippedItems;
		}
		if (cachedEquippedItems != null)
		{
			equipmentDataSource = "cached";
			return cachedEquippedItems;
		}
		// Unknown equipment is handled by the timed equip phase. All setup slots,
		// including ring and ammo, still participate in the withdrawal guide.
		equipmentDataSource = "unavailable";
		return new Item[14];
	}

	private void debugState(Item[] equippedGear, Item[] inventoryItems, String phase, int missingGearItemId)
	{
		if (!config.debugLogging())
		{
			lastDebugState = "";
			return;
		}
		final List<Integer> containers = new ArrayList<>();
		for (ItemContainer container : client.getItemContainers())
		{
			containers.add(container.getId());
		}
		java.util.Collections.sort(containers);
		final Widget side = client.getWidget(InterfaceID.Bankside.ITEMS);
		final Widget[] children = side == null ? null : side.getChildren();
		final int freeSlots = inventoryItems == null ? -1
			: new InventorySpace(inventoryItems, itemManager::canonicalize).getFreeInventorySlots();
		final int projectedFreeSlots = inventoryItems == null ? -1 : projectedSpace(inventoryItems).getFreeInventorySlots();
		final String debugSnapshot = "game=" + client.getGameState()
			+ " containers=" + containers
			+ " bankSideVisible=" + (side != null && !side.isHidden())
			+ " bankSideChildren=" + (children == null ? -1 : children.length)
			+ " bagSource=" + inventoryDataSource + " wornSource=" + equipmentDataSource
				+ " freeSlots=" + freeSlots + " projectedFreeSlots=" + projectedFreeSlots
			+ " phase=" + phase + " missingGearId=" + missingGearItemId
			+ " requestedId=" + currentItemToWithdraw.requestedItemId + " selectedId=" + displayedItemId
			+ " selectedQuantity=" + currentItemToWithdraw.bankItem.getQuantity()
			+ " allowDifferentDoses=" + config.allowDifferentPotionDoses()
			+ " status=" + currentItemToWithdraw.warning
			+ " setupGear=" + setupEquipmentItemIds + " worn=" + itemIdsAsString(equippedGear)
			+ " bag=" + itemIdsAsString(inventoryItems) + " pending=" + withdrawalState.getPendingWithdrawalItemIds();
		if (!debugSnapshot.equals(lastDebugState))
		{
			log.info("Quick Withdraw debug: {}", debugSnapshot);
			lastDebugState = debugSnapshot;
		}
	}

	private static String itemIdsAsString(Item[] items)
	{
		if (items == null)
		{
			return "unavailable";
		}
		final List<String> ids = new ArrayList<>();
		for (Item item : items)
		{
			ids.add(item == null || item.getId() <= 0 ? "-" : item.getId() + "x" + item.getQuantity());
		}
		return ids.toString();
	}

	void handleMenuOptionClicked(MenuOptionClicked menuClick)
	{
		if (menuClick.isConsumed())
		{
			return;
		}
		if (isDepositOption(menuClick.getMenuOption()) || menuClick.getParam1() == InterfaceID.Bankmain.DEPOSITINV
			|| menuClick.getParam1() == InterfaceID.Bankmain.DEPOSITWORN)
		{
			withdrawalState.startWaitingForDeposit();
			return;
		}
		if (!isTileWithdrawal(menuClick))
		{
			return;
		}
		final Widget widget = menuClick.getWidget();
		if (widget == null || widget.getItemId() <= 0)
		{
			return;
		}
		final int widgetItemId = widget.getItemId();
		final ItemComposition composition = itemManager.getItemComposition(widgetItemId);
		if (composition == null)
		{
			menuClick.consume();
			return;
		}
		final Item[] inventory = readInventoryItems();
		final int canonicalItemId = itemManager.canonicalize(widgetItemId);
		final boolean stackable = composition.isStackable();
		final InventorySpace space = inventory == null ? null : projectedSpace(inventory);
		if (space == null || !space.canReceive(canonicalItemId, stackable))
		{
			menuClick.consume();
			if (space != null && !withdrawalState.hasShownInventoryFullNotice())
			{
				client.addChatMessage(ChatMessageType.GAMEMESSAGE, "",
						"<col=ff981f>Quick Withdraw:</col> Make room in your inventory first.", null);
				withdrawalState.markInventoryFullNoticeShown();
			}
			return;
		}
		withdrawalState.resetInventoryFullNotice();
		onWithdraw(menuClick);
	}

	static boolean isDepositOption(String menuOption)
	{
		return menuOption != null && menuOption.toLowerCase(Locale.ROOT).startsWith("deposit");
	}

	private InventorySpace projectedSpace(Item[] inventory)
	{
		final InventorySpace space = new InventorySpace(inventory, itemManager::canonicalize);
		withdrawalState.reserveSpaceForPendingWithdrawals(space);
		return space;
	}

	void clearGuide()
	{
		clearWithdrawalOverlay();
		cachedInventorySetup = null;
		withdrawalState.resetInventoryFullNotice();
		withdrawalState.finishWaitingForDeposit();
	}

	private void announceStatusInChat(String message)
	{
		if (!message.equals(currentStatusMessage))
		{
			currentStatusMessage = message;
			statusMessageChangedAtNanos = System.nanoTime();
		}
		if (!message.isEmpty() && System.nanoTime() - statusMessageChangedAtNanos >= 2_000_000_000L
			&& announcedProblems.add(message))
		{
			if (config.debugLogging())
			{
				log.info("Quick Withdraw status: {}", message);
			}
			client.addChatMessage(ChatMessageType.GAMEMESSAGE, "",
				"<col=ff981f>Quick Withdraw:</col> " + message, null);
		}
	}


}
