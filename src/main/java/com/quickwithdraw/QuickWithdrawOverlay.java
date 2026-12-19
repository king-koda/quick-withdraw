package com.quickwithdraw;

import java.awt.Color;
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
import java.util.concurrent.TimeUnit;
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
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.tooltip.Tooltip;
import net.runelite.client.ui.overlay.tooltip.TooltipManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


/** A temporary bank layout cell backed by RuneLite's normal withdraw menu. */
class QuickWithdrawOverlay extends Overlay
{
	private static final int COLUMNS = BankTagsPlugin.BANK_ITEMS_PER_ROW;
	private static final int STEP_Y = BankTagsPlugin.BANK_ITEM_HEIGHT + BankTagsPlugin.BANK_ITEM_Y_PADDING;
	private static final int UNKNOWN_AMOUNT_RETRY_TICKS = 5;
	private static final Color BORDER = new Color(136, 220, 115);
	private static final Color SHORTFALL_BORDER = new Color(240, 113, 100);
	private static final Color COOLDOWN_COLOR = new Color(255, 200, 107);

	private enum Phase
	{
		GEAR, EQUIP_COOLDOWN, INVENTORY
	}

	private final Client client;
	private final ClientThread clientThread;
	private final BankSearch bankSearch;
	private final ItemManager itemManager;
	private final QuickWithdrawConfig config;
	private final TooltipManager tooltipManager;
	private InventorySetup setup;
	private BankTagsPlugin overlayBankTags;
	private Layout original;
	private Layout temporaryBankLayout;
	private int originalOptions;
	private int quickWithdrawSlot;
	private int displayedItemId = -1;
	private int displayedRequestedId = -1;
	private int unequippedGearId = -1;
	private int itemQuantityNeeded;
	private int withdrawXLockedUntilTick;
	private boolean blockClicksUntilTileUpdates;
	private int displayedItemBankQuantity;
	private int displayedBankItemId;
	private final Set<Integer> bankItemIdsWithWithdrawAllClicks = new HashSet<>();
	private Phase currentWithdrawalPhase = Phase.GEAR;
	private long equipCooldownEndsAtNanos;
	private final Map<Integer, ExpectedWithdrawal> pendingWithdrawals = new LinkedHashMap<>();
	private boolean isMismatchedPotionDosage;
	private boolean isDisplayingDifferentDose;
	private String blockedReason = "";
	private boolean isDisplayingVariant;

	@Inject
	QuickWithdrawOverlay(Client client, ClientThread clientThread, BankSearch bankSearch,
						 ItemManager itemManager, QuickWithdrawConfig config, TooltipManager tooltipManager)
	{
		this.client = client;
		this.clientThread = clientThread;
		this.bankSearch = bankSearch;
		this.itemManager = itemManager;
		this.config = config;
		this.tooltipManager = tooltipManager;
		setPosition(OverlayPosition.DYNAMIC);
		setLayer(OverlayLayer.ABOVE_WIDGETS);
	}

	void refresh(InventorySetup selected, BankTagsPlugin tags)
	{
		final Widget bank = client.getWidget(InterfaceID.Bankmain.ITEMS);
		if (selected == null || !selected.isFilterBank()
			|| tags == null || bank == null || bank.isHidden()
			|| !selected.getTagName().equals(tags.getActiveTag())
			|| tags.getActiveLayout() == null)
		{
			clear();
			return;
		}
		if (setup != selected || overlayBankTags != tags)
		{
			clear();
		}
		if (!hasCurrentLayout())
		{
			temporaryBankLayout = null;
			setup = selected;
			overlayBankTags = tags;
			original = tags.getActiveLayout();
			originalOptions = tags.getOptions();
			quickWithdrawSlot = findFreeSlot(original, (bank.getHeight() + BankTagsPlugin.BANK_ITEM_Y_PADDING) / STEP_Y);
		}

		final int previousItemId = displayedItemId;
		final int previousItemQuantityNeeded = itemQuantityNeeded;
		findNextItem();
		if (displayedItemId != previousItemId || itemQuantityNeeded < previousItemQuantityNeeded || client.getTickCount() >= withdrawXLockedUntilTick)
		{
			withdrawXLockedUntilTick = 0;
		}
		if (currentWithdrawalPhase == Phase.EQUIP_COOLDOWN)
		{
			// A setup can be opened with all gear already in the bag.
			if (temporaryBankLayout == null)
			{
				temporaryBankLayout = new Layout(original);
				temporaryBankLayout.setItemAtPos(-1, quickWithdrawSlot);
				overlayBankTags.openTag(original.getTag(), temporaryBankLayout,
					originalOptions & ~BankTagsService.OPTION_ALLOW_MODIFICATIONS);
				bankSearch.layoutBank();
			}
			return;
		}
		if (displayedItemId < 0)
		{
			restoreLayout();
			return;
		}

		// Let Bank Tags resolve the requested item against potion storage as well as the bank.
		final int itemToShowOnTileId = currentWithdrawalPhase == Phase.INVENTORY && !isGearEquipped()
				? -1 : displayedItemId;

		if (temporaryBankLayout == null)
		{
			temporaryBankLayout = new Layout(original);
			temporaryBankLayout.setItemAtPos(itemToShowOnTileId, quickWithdrawSlot);
			overlayBankTags.openTag(original.getTag(), temporaryBankLayout,
					originalOptions & ~BankTagsService.OPTION_ALLOW_MODIFICATIONS);
			bankSearch.layoutBank();
		}
		else if (temporaryBankLayout.getItemAtPos(quickWithdrawSlot) != itemToShowOnTileId)
		{
			temporaryBankLayout.setItemAtPos(itemToShowOnTileId, quickWithdrawSlot);
			bankSearch.layoutBank();
		}
		if (itemToShowOnTileId > 0 && displayedItemBankQuantity == 0)
		{
			useCustomVariant(itemToShowOnTileId);
		}
	}

	// Bank Tags can show a potion from storage in this slot. Placeholder tiles
	// use Integer.MAX_VALUE as their displayed quantity.
	private void useCustomVariant(int requestedId)
	{
		final Widget bankItems = client.getWidget(InterfaceID.Bankmain.ITEMS);
		final Widget tile = bankItems == null ? null : bankItems.getChild(quickWithdrawSlot);
		if (tile == null || tile.isHidden() || tile.getItemQuantity() <= 0
			|| tile.getItemQuantity() == Integer.MAX_VALUE || tile.getItemId() <= 0)
		{
			return;
		}

		final int tileItemId = itemManager.canonicalize(tile.getItemId());
		final List<Integer> customVariants = getCustomVariants().getOrDefault(requestedId, List.of());
		final int allowedItemId = resolveItemId(requestedId, Set.of(tileItemId), config.fuzzyMatching(),
			ItemVariationMapping::map, id -> itemManager.getItemComposition(id).getName(),
			customVariants, config.allowDifferentPotionDoses());
		if (allowedItemId != tileItemId)
		{
			return;
		}

		displayedBankItemId = tile.getItemId();
		displayedItemId = tileItemId;
		displayedItemBankQuantity = tile.getItemQuantity();
		isMismatchedPotionDosage = false;
		isDisplayingVariant = tileItemId != requestedId;
		isDisplayingDifferentDose = isDifferentPotionDosage(requestedId, tileItemId);
		blockedReason = isDisplayingDifferentDose
			? "Using " + itemManager.getItemComposition(tileItemId).getName()
				+ " instead of " + itemManager.getItemComposition(requestedId).getName() + "."
			: "";
	}

	private void findNextItem()
	{
		isMismatchedPotionDosage = false;
		isDisplayingDifferentDose = false;
		blockedReason = "";
		isDisplayingVariant = false;

		final Map<Integer, Integer> inventory = counts(InventoryID.INV);
		final Map<Integer, Integer> equipment = counts(InventoryID.WORN);

		applyOptimisticWithdrawals(inventory, equipment);

		final ItemContainer bank = client.getItemContainer(InventoryID.BANK);
		displayedItemId = -1;
		displayedRequestedId = -1;
		itemQuantityNeeded = 0;
		final Item[] bankItems = getAvailableBankItems(bank);
		resolveSetupItems(bankItems, inventory, equipment);
		if (currentWithdrawalPhase == Phase.EQUIP_COOLDOWN)
		{
			// The timer is a reminder. Only confirmed equipment advances the guide.
			if (!isGearEquipped())
			{
				return;
			}
			currentWithdrawalPhase = Phase.INVENTORY;
		}
		if (currentWithdrawalPhase == Phase.INVENTORY && !"unavailable".equals(wornSource) && !isGearEquipped())
		{
			// A piece may have been deposited after the guide moved to inventory.
			final Map<Integer, Integer> bag = new HashMap<>(inventory);
			final Map<Integer, Integer> worn = new HashMap<>(equipment);
			for (InventorySetupsItem gear : setup.getEquipment())
			{
				if (countMissingQuantity(gear, bag, worn) > 0)
				{
					currentWithdrawalPhase = Phase.GEAR;
					break;
				}
			}
		}
		if (currentWithdrawalPhase == Phase.GEAR)
		{
			final NextItem nextGearItem = findNextItemToWithdraw(setup.getEquipment(), inventory, equipment, bankItems);
			if (nextGearItem != null)
			{
				setDisplayedItem(nextGearItem);
				return;
			}
			final int delay = 3;
			if (!isGearEquipped())
			{
				currentWithdrawalPhase = Phase.EQUIP_COOLDOWN;
				equipCooldownEndsAtNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(delay);
				return;
			}

			currentWithdrawalPhase = Phase.INVENTORY;
		}
		else
		{
			// Reserve gear carried in the bag before looking for inventory items.
			for (InventorySetupsItem gear : setup.getEquipment())
			{
				countMissingQuantity(gear, inventory, equipment);
			}
		}
		final NextItem nextInventoryItem = findNextItemToWithdraw(setup.getInventory(), inventory, null, bankItems);
		if (nextInventoryItem != null)
		{
			setDisplayedItem(nextInventoryItem);
		}
	}

	private void resolveSetupItems(Item[] bankItems, Map<Integer, Integer> inventory, Map<Integer, Integer> equipment)
	{
		final Set<Integer> available = new java.util.LinkedHashSet<>();
		for (Map<Integer, Integer> held : List.of(equipment, inventory))
		{
			held.forEach((id, quantity) -> { if (quantity > 0) available.add(id); });
		}
		for (Item item : bankItems)
		{
			if (item != null && item.getId() > 0 && item.getQuantity() > 0
				&& itemManager.getItemComposition(item.getId()).getPlaceholderTemplateId() == -1)
			{
				available.add(itemManager.canonicalize(item.getId()));
			}
		}
		final Set<Integer> availableBankItemIds = new HashSet<>();
		for (Item item : bankItems)
		{
			if (item != null && item.getId() > 0 && item.getQuantity() > 0
				&& !bankItemIdsWithWithdrawAllClicks.contains(item.getId())
				&& itemManager.getItemComposition(item.getId()).getPlaceholderTemplateId() == -1)
			{
				availableBankItemIds.add(itemManager.canonicalize(item.getId()));
			}
		}
		final Map<Integer, String> itemNamesById = new HashMap<>();
		final Map<Integer, Set<Integer>> matchingItemIdsByRequestedId = new HashMap<>();
		final Map<Integer, List<Integer>> customVariants = getCustomVariants();
		for (List<InventorySetupsItem> items : List.of(setup.getEquipment(), setup.getInventory()))
		{
			for (InventorySetupsItem item : items)
			{
				if (item.getId() > 0)
				{
					final List<Integer> customVariantIds = customVariants.getOrDefault(item.getId(), List.of());
					final java.util.function.IntFunction<String> getItemName = id -> itemNamesById.computeIfAbsent(id,
						key -> itemManager.getItemComposition(key).getName());
					item.nextBankItemId = resolveItemId(item.getId(), availableBankItemIds, item.isFuzzy(),
						ItemVariationMapping::map, getItemName, customVariantIds, config.allowDifferentPotionDoses());
					item.matchingItemIds = matchingItemIdsByRequestedId.computeIfAbsent(item.getId(), requested -> {
						final Set<Integer> matchingIds = new HashSet<>();
						for (int candidate : available)
						{
							if (resolveItemId(requested, Set.of(candidate), item.isFuzzy(),
								ItemVariationMapping::map, getItemName, customVariantIds, config.allowDifferentPotionDoses()) == candidate)
							{
								matchingIds.add(candidate);
							}
						}
						return matchingIds;
					});
				}
			}
		}
	}

	private Map<Integer, List<Integer>> getCustomVariants()
	{
		final Map<Integer, List<Integer>> customVariants = new LinkedHashMap<>();
		parseCustomVariants(config.customVariants()).forEach((requested, variants) -> {
			final List<Integer> customVariantCanonicalIds = customVariants.computeIfAbsent(itemManager.canonicalize(requested),
				key -> new ArrayList<>());
			for (int variant : variants)
			{
				customVariantCanonicalIds.add(itemManager.canonicalize(variant));
			}
		});
		return customVariants;
	}

	// Each pair is directional. Invalid entries are ignored independently.
	static Map<Integer, List<Integer>> parseCustomVariants(String customVariantsConfigValue)
	{
		final Map<Integer, List<Integer>> customVariants = new LinkedHashMap<>();
		if (customVariantsConfigValue == null || customVariantsConfigValue.isBlank()) {
			return customVariants;
		}
		for (String configuredPair : customVariantsConfigValue.split("[\\r\\n;]+")) {
			final String[] itemIdStrings = configuredPair.trim().split("[:,]", -1);
			if (itemIdStrings.length != 2) {
				continue;
			}
			try {
				final int requestedId = Integer.parseInt(itemIdStrings[0].trim());
				final int variantId = Integer.parseInt(itemIdStrings[1].trim());
				if (requestedId > 0 && variantId > 0 && requestedId != variantId) {
					customVariants.computeIfAbsent(requestedId, unusedRequestedId -> new ArrayList<>()).add(variantId);
				}
			} catch (NumberFormatException ignored) {
				// Skip malformed pairs.
			}
		}
		return customVariants;
	}

	// Only use a name when it identifies one distinct available item.
	static int resolveItemId(int requestedItemId, Set<Integer> availableItemIds, boolean shouldAllowVariants,
		IntUnaryOperator variation, java.util.function.IntFunction<String> getItemName)
	{
		return resolveItemId(requestedItemId, availableItemIds, shouldAllowVariants, variation, getItemName, List.of());
	}

	static int resolveItemId(int requestedItemId, Set<Integer> availableItemIds, boolean shouldAllowVariants,
		IntUnaryOperator variation, java.util.function.IntFunction<String> getItemName, List<Integer> customVariantIds)
	{
		return resolveItemId(requestedItemId, availableItemIds, shouldAllowVariants, variation, getItemName, customVariantIds, false);
	}

	static int resolveItemId(int requestedItemId, Set<Integer> availableItemIds, boolean shouldAllowVariants,
		IntUnaryOperator variation, java.util.function.IntFunction<String> getItemName, List<Integer> customVariantIds,
		boolean allowDifferentDoses)
	{
		if (availableItemIds.contains(requestedItemId))
		{
			return requestedItemId;
		}
		// Configured variants take precedence over automatic matching and dose restrictions.
		for (int id : customVariantIds)
		{
			if (availableItemIds.contains(id))
			{
				return id;
			}
		}
		// If the exact item and custom substitutes are unavailable, try another dose of
		// the same potion when enabled. Otherwise, look for an eligible RuneLite variant.
		if (allowDifferentDoses)
		{
			final String requestedName = getItemName.apply(requestedItemId);
			final int requestedDose = getNumberOfDoses(requestedName);
			int closest = -1;
			int distance = Integer.MAX_VALUE;
			int closestDose = -1;
			if (requestedDose > 0)
			{
				for (int id : availableItemIds)
				{
					final String candidateName = getItemName.apply(id);
					final int candidateDose = getNumberOfDoses(candidateName);
					if (candidateDose <= 0 || !potionNameWithoutDose(requestedName).equalsIgnoreCase(
						potionNameWithoutDose(candidateName)))
					{
						continue;
					}
					final int dosageDifference = Math.abs(requestedDose - candidateDose);
					if (dosageDifference < distance || dosageDifference == distance && candidateDose > closestDose
						|| dosageDifference == distance && candidateDose == closestDose && id < closest)
					{
						closest = id;
						distance = dosageDifference;
						closestDose = candidateDose;
					}
				}
			}
			if (closest != -1)
			{
				return closest;
			}
		}
		if (!shouldAllowVariants)
		{
			return requestedItemId;
		}
		int best = -1;	
		int bestDose = Integer.MAX_VALUE;
		final String requestedName = getItemName.apply(requestedItemId);
		for (int id : availableItemIds)
		{
			if (variation.applyAsInt(id) != variation.applyAsInt(requestedItemId))
			{
				continue;
			}
			final int requestedDose = getNumberOfDoses(requestedName);
			final String candidateName = getItemName.apply(id);
			final int candidateDose = getNumberOfDoses(candidateName);
			// Same-getItemName dose changes require the dose setting or a configured variant.
			if (requestedDose > 0 && candidateDose > 0 && requestedDose != candidateDose
				&& potionNameWithoutDose(requestedName).equalsIgnoreCase(potionNameWithoutDose(candidateName)))
			{
				continue;
			}
			if (requestedDose > 0 && candidateDose < requestedDose)
			{
				continue;
			}
			final int rank = candidateDose > 0 ? candidateDose : 0;
			if (best == -1 || rank < bestDose || rank == bestDose && id < best)
			{
				best = id;
				bestDose = rank;
			}
		}
		if (best != -1)
		{
			return best;
		}
		if (requestedName == null || requestedName.isBlank() || "null".equalsIgnoreCase(requestedName))
		{
			return requestedItemId;
		}
		int match = -1;
		for (int id : availableItemIds)
		{
			if (requestedName.trim().equalsIgnoreCase(getItemName.apply(id) == null ? "" : getItemName.apply(id).trim()))
			{
				if (match != -1 && match != id) return requestedItemId;
				match = id;
			}
		}
		return match == -1 ? requestedItemId : match;
	}

	// RuneLite potion names end in the dose count, for example "Prayer potion(4)".
	static int getNumberOfDoses(String name)
	{
		if (name == null)
		{
			return -1;
		}
		java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("\\(([1-4])\\)$").matcher(name.trim());
		return matcher.find() ? Integer.parseInt(matcher.group(1)) : -1;
	}

	static String potionNameWithoutDose(String name)
	{
		return name == null ? "" : name.trim().replaceFirst("\\([1-4]\\)$", "").trim();
	}

	private void setDisplayedItem(NextItem item)
	{
		displayedBankItemId = item.bankItem.getId();
		displayedItemId = itemManager.canonicalize(displayedBankItemId);
		itemQuantityNeeded = item.quantityNeeded;
		isDisplayingVariant = item.isVariant;
		displayedItemBankQuantity = item.bankItem.getQuantity();
	}

	private boolean isGearEquipped()
	{
		final Item[] equipment = readEquippedItems();
		return canAdvanceToInventory(setup.getEquipment(), !"unavailable".equals(wornSource),
			equipment, itemManager::canonicalize);
	}

	static boolean canAdvanceToInventory(List<InventorySetupsItem> gear, boolean equipmentAvailable,
		Item[] equipment, IntUnaryOperator canonicalize)
	{
		if (gear.stream().noneMatch(item -> item.getId() > 0))
		{
			return true;
		}
		return equipmentAvailable && equipment != null && hasAllGearEquipped(gear, equipment, canonicalize);
	}

	static boolean hasAllGearEquipped(List<InventorySetupsItem> gearToEquipList,
									  Item[] equippedGear, IntUnaryOperator canonicalize)
	{
		return findUnequippedGear(gearToEquipList, equippedGear, canonicalize) == -1;
	}

	static int findUnequippedGear(List<InventorySetupsItem> gearToEquipList, Item[] equippedGear, IntUnaryOperator canonicalize)
	{
		for (int x = 0; x < gearToEquipList.size(); x++)
		{
			final InventorySetupsItem gearToEquip = gearToEquipList.get(x);

			if (gearToEquip.getId() <= 0)
			{
				continue;
			}

			final Item item = x < equippedGear.length ? equippedGear[x] : null;

			if (item == null || item.getId() <= 0 || item.getQuantity() < Math.max(1, gearToEquip.getQuantity())
				|| !isMatchingItem(gearToEquip, canonicalize.applyAsInt(item.getId())))
			{
				return gearToEquip.getId();
			}
		}

		return -1;
	}

	private NextItem findNextItemToWithdraw(List<InventorySetupsItem> setupItems, Map<Integer, Integer> inventory,
		Map<Integer, Integer> equippedGear, Item[] bankItems)
	{
		return findNextItemToWithdraw(setupItems, inventory, equippedGear, bankItems, true);
	}

	private NextItem findNextItemToWithdraw(List<InventorySetupsItem> setupItems, Map<Integer, Integer> inventory,
		Map<Integer, Integer> equippedGear, Item[] bankItems, boolean checkPotionDosage)
	{
		final Item[] worn = readEquippedItems();
		unequippedGearId = setup == null || "unavailable".equals(wornSource) ? -1 : findUnequippedGear(
				setup.getEquipment(), worn, itemManager::canonicalize);

		for (InventorySetupsItem setupItem : setupItems)
		{
			final int itemQuantityStillMissing = countMissingQuantity(setupItem, inventory, equippedGear);
			if (itemQuantityStillMissing == 0)
			{
				continue;
			}
			displayedRequestedId = setupItem.getId();
			NextItem fuzzyMatch = null;
			for (Item bankItem : bankItems)
			{
				if (bankItem == null || bankItem.getId() <= 0 || bankItem.getQuantity() <= 0
					|| bankItemIdsWithWithdrawAllClicks.contains(bankItem.getId()))
				{
					continue;
				}
				final int bankItemId = itemManager.canonicalize(bankItem.getId());
				if (isMatchingItem(setupItem, bankItemId))
				{
					final ItemComposition composition = itemManager.getItemComposition(bankItem.getId());
					if (composition.getPlaceholderTemplateId() == -1)
					{
						if (bankItemId == setupItem.getId())
						{
							return new NextItem(bankItem, itemQuantityStillMissing);
						}
						if (bankItemId == setupItem.nextBankItemId)
						{
							fuzzyMatch = new NextItem(bankItem, itemQuantityStillMissing, true);
							continue;
						}
						if (fuzzyMatch == null)
						{
							fuzzyMatch = new NextItem(bankItem, itemQuantityStillMissing, true);
						}
					}
				}
			}

			if (fuzzyMatch != null)
			{
				final int chosenId = itemManager.canonicalize(fuzzyMatch.bankItem.getId());
				if (isDifferentPotionDosage(setupItem.getId(), chosenId))
				{
					isDisplayingDifferentDose = true;
					blockedReason = "Using " + itemManager.getItemComposition(chosenId).getName()
						+ " instead of " + itemManager.getItemComposition(setupItem.getId()).getName() + ".";
				}
				return fuzzyMatch;
			}

			for (int bankItemId : bankItemIdsWithWithdrawAllClicks)
			{
				if (isMatchingItem(setupItem, itemManager.canonicalize(bankItemId)))
				{
					// The clicked stack is spent, but the setup still needs more of this item.
					return new NextItem(new Item(bankItemId, 0), itemQuantityStillMissing);
				}
			}

			for (Item bankItem : bankItems)
			{
				if (checkPotionDosage && bankItem != null && bankItem.getId() > 0
						&& bankItem.getQuantity() > 0
						&& !bankItemIdsWithWithdrawAllClicks.contains(bankItem.getId())
						&& isDifferentPotionDosage(setupItem.getId(), bankItem.getId()))
				{
					isMismatchedPotionDosage = true;
					blockedReason = "Required " + itemManager.getItemComposition(setupItem.getId()).getName()
						+ "; available " + itemManager.getItemComposition(bankItem.getId()).getName()
						+ ". Enable Allow different potion doses, decant, or obtain the required dose.";
					break;
				}
			}

			if (blockedReason.isEmpty())
			{
				blockedReason = "Missing " + itemManager.getItemComposition(setupItem.getId()).getName()
					+ ". Check the bank or potion storage.";
			}
			// detects shortfall even if withdraw-all previously not clicked (or bank has been closed/reopened)
			return new NextItem(new Item(setupItem.getId(), 0), itemQuantityStillMissing);
		}
		return null;
	}

	private static final class NextItem
	{
		private final Item bankItem;
		private final int quantityNeeded;
		private final boolean isVariant;

		private NextItem(Item bankItem, int quantityNeeded)
		{
			this(bankItem, quantityNeeded, false);
		}

		private NextItem(Item bankItem, int quantityNeeded, boolean allowVariant)
		{
			this.bankItem = bankItem;
			this.quantityNeeded = quantityNeeded;
			this.isVariant = allowVariant;
		}
	}

	private static int countMissingQuantity(InventorySetupsItem setupItem, Map<Integer, Integer> inventory,
									 Map<Integer, Integer> equippedGear)
	{
		if (setupItem.getId() <= 0)
		{
			return 0;
		}
		int remainingNeededItemQuantity = Math.max(1, setupItem.getQuantity());
		if (equippedGear != null)
		{
			remainingNeededItemQuantity = subtractHeldQuantityFromNeeded(equippedGear, setupItem, remainingNeededItemQuantity);
		}
		return subtractHeldQuantityFromNeeded(inventory, setupItem, remainingNeededItemQuantity);
	}

	private void applyOptimisticWithdrawals(Map<Integer, Integer> inventory, Map<Integer, Integer> equipment)
	{
		pendingWithdrawals.entrySet().removeIf(entry ->
		{
			final int id = entry.getKey();
			final ExpectedWithdrawal withdrawal = entry.getValue();
			final int observed = inventory.getOrDefault(id, 0) + equipment.getOrDefault(id, 0);
			withdrawal.confirm(observed);
			if (withdrawal.quantity == 0)
			{
				return true;
			}
			if (System.nanoTime() - withdrawal.clickedAt >= TimeUnit.SECONDS.toNanos(3))
			{
				if (withdrawal.gear)
				{
					currentWithdrawalPhase = Phase.GEAR;
					equipCooldownEndsAtNanos = 0;
				}
				bankItemIdsWithWithdrawAllClicks.removeIf(bankId -> itemManager.canonicalize(bankId) == id);
				return true;
			}
			inventory.merge(id, withdrawal.quantity, Integer::sum);
			return false;
		});
	}

	static final class ExpectedWithdrawal
	{
		private int observed;
		int quantity;
		boolean stackable;
		int reservedSlots;
		boolean gear;
		long clickedAt = System.nanoTime();

		ExpectedWithdrawal(int observed, int quantity)
		{
			this.observed = observed;
			this.quantity = quantity;
		}

		void confirm(int held)
		{
			final int received = Math.max(0, held - observed);
			quantity = Math.max(0, quantity - received);
			reservedSlots = Math.max(0, reservedSlots - received);
			observed = held;
		}
	}

	private Map<Integer, Integer> counts(int containerId)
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

	private static int subtractHeldQuantityFromNeeded(Map<Integer, Integer> heldQuantities, InventorySetupsItem setupItem, int itemQuantityNeeded)
	{
		// Count the exact item first so a variant remains available for other slots.
		for (int pass = 0; pass < 2 && itemQuantityNeeded > 0; pass++)
		{
			for (Map.Entry<Integer, Integer> heldItem : heldQuantities.entrySet())
			{
				if (itemQuantityNeeded == 0)
				{
					break;
				}
				final boolean exact = setupItem.getId() == heldItem.getKey();
				if ((pass == 0 ? exact : !exact) && isMatchingItem(setupItem, heldItem.getKey()))
				{
					final int quantityReserved = Math.min(itemQuantityNeeded, heldItem.getValue());
					itemQuantityNeeded -= quantityReserved;
					heldItem.setValue(heldItem.getValue() - quantityReserved);
				}
			}
		}
		return itemQuantityNeeded;
	}

	private static boolean isMatchingItem(InventorySetupsItem setupItem, int id)
	{
		if (setupItem.matchingItemIds != null)
		{
			return setupItem.getId() == id || setupItem.matchingItemIds.contains(id);
		}
		return setupItem.getId() == id || setupItem.isFuzzy() && id > 0
			&& ItemVariationMapping.map(setupItem.getId()) == ItemVariationMapping.map(id);
	}

	// Used by the standalone capacity guard before forwarding a tile click.
	boolean isTileWithdrawal(MenuOptionClicked event)
	{
		if (!isActive() || event.getMenuOption() == null || !event.getMenuOption().startsWith("Withdraw-"))
		{
			return false;
		}
		final Widget widget = event.getWidget();
		final Rectangle bounds = tileBounds();
		return widget != null && widget.getBounds() != null && bounds != null
			&& (event.getParam1() == InterfaceID.Bankmain.ITEMS
				|| event.getParam1() == InterfaceID.Bankmain.BANKTAGS_DISPLAY_ITEMS)
			&& bounds.contains(widget.getBounds().getCenterX(), widget.getBounds().getCenterY());
	}

	void onWithdraw(MenuOptionClicked event)
	{
		if (!isActive() || event.isConsumed() || event.getMenuOption() == null || !event.getMenuOption().startsWith("Withdraw-"))
		{
			return;
		}
		final Widget widget = event.getWidget();
		final Rectangle bounds = tileBounds();
		if (widget == null || bounds == null || (event.getParam1() != InterfaceID.Bankmain.ITEMS
			&& event.getParam1() != InterfaceID.Bankmain.BANKTAGS_DISPLAY_ITEMS)
			|| !bounds.contains(widget.getBounds().getCenterX(), widget.getBounds().getCenterY()))
		{
			return;
		}
		if (currentWithdrawalPhase == Phase.EQUIP_COOLDOWN || blockClicksUntilTileUpdates || withdrawXLockedUntilTick != 0
			|| displayedItemBankQuantity == 0 || widget.getItemId() <= 0 || itemManager.canonicalize(widget.getItemId()) != displayedItemId)
		{
			event.consume();
			return;
		}
		if (currentWithdrawalPhase == Phase.INVENTORY && !isGearEquipped())
		{
			event.consume();
			return;
		}
		final int quantity = Math.min(withdrawQuantity(event.getMenuOption()), displayedItemBankQuantity);
		if (quantity <= 0)
		{
			withdrawXLockedUntilTick = client.getTickCount() + UNKNOWN_AMOUNT_RETRY_TICKS;
			return;
		}
		if ("Withdraw-All".equals(event.getMenuOption()))
		{
			// The bank can report the old stack until the withdrawal arrives.
			bankItemIdsWithWithdrawAllClicks.add(displayedBankItemId);
		}
		blockClicksUntilTileUpdates = true;
		final int id = displayedItemId;
		final int observed = counts(InventoryID.INV).getOrDefault(id, 0)
			+ counts(InventoryID.WORN).getOrDefault(id, 0);
		final ExpectedWithdrawal previous = pendingWithdrawals.get(id);
		if (previous != null)
		{
			previous.confirm(observed);
		}
		pendingWithdrawals.put(id, new ExpectedWithdrawal(
				observed,
				quantity + (previous == null ? 0 : previous.quantity)
		));
		final ExpectedWithdrawal pending = pendingWithdrawals.get(id);
		pending.stackable = itemManager.getItemComposition(displayedBankItemId).isStackable();
		pending.reservedSlots = pending.stackable ? 1 : Math.min(
			pending.quantity, new InventorySpace(readInventoryItems(), itemManager::canonicalize).freeSlots());
		pending.gear = currentWithdrawalPhase == Phase.GEAR;
		// Let the bank handle the click before we replace the item in the tile.
		final InventorySetup clickedSetup = setup;
		final BankTagsPlugin clickedBank = overlayBankTags;
		clientThread.invokeLater(() ->
		{
			if (setup == clickedSetup && overlayBankTags == clickedBank)
			{
				if (isActive())
				{
					refresh(clickedSetup, clickedBank);
				}
				// Consecutive copies can occupy the same tile with the same ID and quantity.
				// A completed optimistic refresh still makes the next click valid.
				blockClicksUntilTileUpdates = false;
			}
		});
	}

	private int withdrawQuantity(String option)
	{
		if ("Withdraw-All".equals(option))
		{
			return displayedItemBankQuantity;
		}
		if ("Withdraw-All-but-1".equals(option))
		{
			return Math.max(0, displayedItemBankQuantity - 1);
		}
		try
		{
			return Integer.parseInt(option.substring("Withdraw-".length()));
		}
		catch (NumberFormatException e)
		{
			return 0;
		}
	}

	private boolean isActive()
	{
		return temporaryBankLayout != null && overlayBankTags.getActiveLayout() == temporaryBankLayout;
	}

	private boolean hasCurrentLayout()
	{
		return overlayBankTags != null && (isActive() || (temporaryBankLayout == null && overlayBankTags.getActiveLayout() == original));
	}

	private void restoreLayout()
	{
		if (isActive())
		{
			overlayBankTags.openTag(original.getTag(), original, originalOptions);
			final Widget bank = client.getWidget(InterfaceID.Bankmain.ITEMS);
			if (bank != null && !bank.isHidden())
			{
				bankSearch.layoutBank();
			}
		}
		temporaryBankLayout = null;
	}

	void clear()
	{
		restoreLayout();
		original = null;
		setup = null;
		overlayBankTags = null;
		displayedItemId = -1;
		unequippedGearId = -1;
		itemQuantityNeeded = 0;
		displayedItemBankQuantity = 0;
		bankItemIdsWithWithdrawAllClicks.clear();
		withdrawXLockedUntilTick = 0;
		blockClicksUntilTileUpdates = false;
		pendingWithdrawals.clear();
		currentWithdrawalPhase = Phase.GEAR;
		equipCooldownEndsAtNanos = 0;
		isMismatchedPotionDosage = false;
		isDisplayingDifferentDose = false;
		blockedReason = "";
		isDisplayingVariant = false;
	}

	static int findFreeSlot(Layout layout, int visibleRows)
	{
		for (int index = visibleRows * COLUMNS - 1; index >= 0; index--)
		{
			if (layout.getItemAtPos(index) < 0)
			{
				return index;
			}
		}
		int last = layout.size() - 1;
		while (last >= 0 && layout.getItemAtPos(last) < 0)
		{
			last--;
		}
		return (last / COLUMNS + 2) * COLUMNS - 1;
	}

	private Rectangle tileBounds()
	{
		final Widget bank = client.getWidget(InterfaceID.Bankmain.ITEMS);
		if (bank == null || bank.isHidden())
		{
			return null;
		}
		final Rectangle area = bank.getBounds();
		final int x = area.x + BankTagsPlugin.BANK_ITEM_START_X
			+ quickWithdrawSlot % COLUMNS * (BankTagsPlugin.BANK_ITEM_WIDTH + BankTagsPlugin.BANK_ITEM_X_PADDING);
		final int y = area.y + BankTagsPlugin.BANK_ITEM_START_Y + quickWithdrawSlot / COLUMNS * STEP_Y - bank.getScrollY();
		final Rectangle cell = new Rectangle(x, y, BankTagsPlugin.BANK_ITEM_WIDTH, BankTagsPlugin.BANK_ITEM_HEIGHT);
		return area.contains(cell) ? cell : null;
	}

	static long cooldownSecondsRemaining(long deadline, long now)
	{
		final long nanosRemaining = Math.max(0, deadline - now);
		return (nanosRemaining + TimeUnit.SECONDS.toNanos(1) - 1) / TimeUnit.SECONDS.toNanos(1);
	}

	private void drawCooldown(Graphics2D graphics, Rectangle cell)
	{
		graphics.setColor(new Color(45, 37, 28));
		graphics.fillRect(cell.x, cell.y, cell.width, cell.height);
		graphics.setColor(COOLDOWN_COLOR);
		graphics.drawRect(cell.x, cell.y, cell.width - 1, cell.height - 1);
		graphics.setFont(FontManager.getRunescapeSmallFont());
		drawShadowedString(graphics, "Equip Gear!", cell.x + 5, cell.y + 12);
		final long seconds = cooldownSecondsRemaining(equipCooldownEndsAtNanos, System.nanoTime());
		final String status = seconds > 0 ? seconds + "s"
			: "unavailable".equals(wornSource) ? "No data" : "Waiting";
		drawShadowedString(graphics, status, cell.x + 5, cell.y + 25);
	}

	private void drawShadowedString(Graphics2D graphics, String text, int x, int y)
	{
		final Color foreground = graphics.getColor();

		graphics.setColor(Color.BLACK);

		for (int dx = -1; dx <= 1; dx++)
		{
			for (int dy = -1; dy <= 1; dy++)
			{
				graphics.drawString(text, x + dx, y + dy);
			}
		}

		graphics.setColor(foreground);
		graphics.drawString(text, x, y);
	}

	private Item[] getAvailableBankItems(ItemContainer bank)
	{
		// Layout widgets can also represent potion storage. Keep them out of
		// the bank search so real bank items always take priority.
		return bank == null ? new Item[0] : bank.getItems().clone();
	}

	private boolean isDifferentPotionDosage(int requiredId, int availableId)
	{
		if (requiredId == availableId)
		{
			return false;
		}

		final String requiredName = itemManager.getItemComposition(requiredId).getName();
		final String availableName = itemManager.getItemComposition(availableId).getName();
		final int requiredDose = getNumberOfDoses(requiredName);
		final int availableDose = getNumberOfDoses(availableName);
		return requiredDose > 0 && availableDose > 0 && requiredDose != availableDose
			&& potionNameWithoutDose(requiredName).equalsIgnoreCase(potionNameWithoutDose(availableName));
	}

	@Override
	public Dimension render(Graphics2D graphics)
	{
		final Rectangle cell = isActive() || (currentWithdrawalPhase == Phase.EQUIP_COOLDOWN && hasCurrentLayout())
			? tileBounds() : null;

		if (cell == null)
		{
			return null;
		}

		if ( currentWithdrawalPhase == Phase.EQUIP_COOLDOWN) {
			drawCooldown(graphics, cell);
		}
		else if ( displayedItemId > 0)
		{
			final net.runelite.api.Point mouse = client.getMouseCanvasPosition();
			if (mouse != null && cell.contains(mouse.getX(), mouse.getY()) && displayedRequestedId > 0)
			{
				final String requested = itemManager.getItemComposition(displayedRequestedId).getName();
				final String selected = itemManager.getItemComposition(displayedItemId).getName();
				tooltipManager.add(new Tooltip("Requested: " + requested + " (" + displayedRequestedId + ")"
					+ "<br>Selected: " + selected + " (" + displayedItemId + ")"
					+ "<br>Available: " + displayedItemBankQuantity));
			}
			final Item[] inventory = readInventoryItems();
			if (displayedItemBankQuantity > 0 && inventory != null
				&& !projectedSpace(inventory).canReceive(displayedItemId,
					itemManager.getItemComposition(displayedBankItemId).isStackable()))
			{
				graphics.setColor(new Color(45, 37, 28));
				graphics.fillRect(cell.x, cell.y, cell.width, cell.height);
				graphics.setColor(SHORTFALL_BORDER);
				graphics.drawRect(cell.x, cell.y, cell.width - 1, cell.height - 1);
				graphics.setFont(FontManager.getRunescapeSmallFont());
				drawShadowedString(graphics, "Full", cell.x + 5, cell.y + 19);
				return null;
			}
			final boolean shortfall = displayedItemBankQuantity == 0;
			final boolean blocked = currentWithdrawalPhase == Phase.INVENTORY && !isGearEquipped();

			if (shortfall || blocked)
			{
				final int imageId = blocked && unequippedGearId > 0
						? unequippedGearId : displayedItemId;

				graphics.setColor(new Color(45, 37, 28));
				graphics.fillRect(cell.x, cell.y, cell.width, cell.height);
				graphics.drawImage(itemManager.getImage(imageId), cell.x, cell.y, null);
			}

			graphics.setColor(shortfall || blocked ? SHORTFALL_BORDER : BORDER);
			graphics.drawRect(cell.x, cell.y, cell.width - 1, cell.height - 1);
			graphics.setFont(FontManager.getRunescapeSmallFont());

			// The setup API provides item IDs, so the tile does not display a withdrawal count.
			if (blocked || shortfall || isDisplayingVariant || isDisplayingDifferentDose)
			{
				final String warning = blocked ? "Equip Gear First!"
						: shortfall ? (isMismatchedPotionDosage ? "Dose mismatch" : "Insufficient Stock!")
						: isDisplayingDifferentDose ? "Dose variant" : "Variant";
				final int textWidth = graphics.getFontMetrics().stringWidth(warning);

				drawShadowedString(graphics, warning,
						cell.x + (cell.width - textWidth) / 2,
						cell.y + cell.height + 10);
			}
		}

		return null;
	}

	static final class InventorySpace
	{
		private int remainingSlots = 28;
		private final Set<Integer> occupiedItemIds = new HashSet<>();

		InventorySpace(Item[] inventoryItems, java.util.function.IntUnaryOperator canonicalize)
		{
			if (inventoryItems == null)
			{
				remainingSlots = 0;
				return;
			}
			for (Item item : inventoryItems)
			{
				if (item != null && item.getId() > 0 && item.getQuantity() > 0)
				{
					remainingSlots--;
					occupiedItemIds.add(canonicalize.applyAsInt(item.getId()));
				}
			}
		}

		int freeSlots()
		{
			return Math.max(0, remainingSlots);
		}

		boolean canReceive(int id, boolean stackable)
		{
			return remainingSlots > 0 || stackable && occupiedItemIds.contains(id);
		}

		void reserve(int id, boolean stackable, int amount)
		{
			if (amount <= 0)
			{
				return;
			}
			if (stackable)
			{
				if (occupiedItemIds.add(id))
				{
					remainingSlots--;
				}
			}
			else
			{
				remainingSlots -= amount;
			}
		}
	}

	// Standalone integration and bank layout handling.
	private static final Logger log = LoggerFactory.getLogger(QuickWithdrawOverlay.class);
	private static final int INVENTORY_SIZE = 28;
	private BankTagsPlugin bankTags;
	private InventorySetup originalSetup;
	private String setupName = "";
	private List<Integer> setupGear = List.of();
	private List<Integer> setupInventory = List.of();
	private boolean waitingForDeposit;
	private boolean capacityNoticeShown;
	private String currentStatus = "";
	private long statusSinceNanos;
	private Item[] lastWornItems;
	private String bagSource = "unavailable";
	private String wornSource = "unavailable";
	private String lastDebugState = "";
	private final Set<String> announcedProblems = new HashSet<>();

	void attachBankTags(BankTagsPlugin tags)
	{
		bankTags = tags;
	}

	void updateSetup(String name, List<Integer> gear, List<Integer> inventory)
	{
		if (!name.equals(setupName) || !gear.equals(setupGear) || !inventory.equals(setupInventory))
		{
			clearGuide();
			setupName = name;
			setupGear = gear;
			setupInventory = inventory;
		}
	}

	void cacheWornItems(ItemContainer container)
	{
		if (container != null)
		{
			lastWornItems = container.getItems().clone();
		}
	}

	void onInventoryUpdated(boolean depositCompleted)
	{
		if (waitingForDeposit && depositCompleted)
		{
			clearGuide();
		}
		refreshBankTiles();
	}

	void resetSession()
	{
		clearGuide();
		lastWornItems = null;
		bagSource = "unavailable";
		wornSource = "unavailable";
		lastDebugState = "";
		currentStatus = "";
		statusSinceNanos = 0;
		announcedProblems.clear();
		setupName = "";
		setupGear = List.of();
		setupInventory = List.of();
	}

	void refreshBankTiles()
	{
		if (bankTags == null)
		{
			return;
		}
		final Widget bank = client.getWidget(InterfaceID.Bankmain.ITEMS);
		if (bank == null || bank.isHidden())
		{
			clear();
			currentStatus = "";
			announcedProblems.clear();
			return;
		}
		final String tag = bankTags.getActiveTag();
		if (tag == null || !tag.startsWith("_invsetup_"))
		{
			// The regular bank and other bank tags do not need Quick Withdraw.
			clear();
			originalSetup = null;
			reportStatus("");
			return;
		}
		if (setupName.isEmpty() || bankTags.getActiveLayout() == null)
		{
			clear();
			originalSetup = null;
			reportStatus(setupName.isEmpty()
				? "Inventory Setups has not shared the active setup. Reopen the setup."
				: "Enable layouts in Inventory Setups, then reopen the setup.");
			return;
		}
		if (originalSetup == null || !tag.equals(originalSetup.getTagName()))
		{
			clear();
			originalSetup = new InventorySetup(tag,
				canonicalSetupItems(setupGear, itemManager::canonicalize),
				canonicalSetupItems(setupInventory, itemManager::canonicalize), config.fuzzyMatching());
		}
		if (readInventoryItems() == null)
		{
			restoreLayout();
			reportStatus("Waiting for current inventory data. Reopen the bank if this continues.");
			return;
		}
		refresh(originalSetup, bankTags);
		debugState(readEquippedItems(), readInventoryItems(), currentWithdrawalPhase.name(), unequippedGearId);
		reportStatus(blockedReason);
	}

	// Setup IDs can refer to worn versions, such as Boots of lightness (89).
	static List<Integer> canonicalSetupItems(List<Integer> items, IntUnaryOperator canonicalize)
	{
		return items.stream().map(id -> id > 0 ? canonicalize.applyAsInt(id) : id)
			.collect(Collectors.toList());
	}

	static final class InventorySetup
	{
		private final String tagName;
		private final List<InventorySetupsItem> equipment;
		private final List<InventorySetupsItem> inventory;

		InventorySetup(String tagName, List<Integer> equipment, List<Integer> inventory, boolean fuzzy)
		{
			this.tagName = tagName;
			this.equipment = equipment.stream().map(id -> new InventorySetupsItem(id, fuzzy)).collect(Collectors.toList());
			this.inventory = inventory.stream().map(id -> new InventorySetupsItem(id, fuzzy)).collect(Collectors.toList());
		}

		String getTagName() { return tagName; }
		boolean isFilterBank() { return true; }
		List<InventorySetupsItem> getEquipment() { return equipment; }
		List<InventorySetupsItem> getInventory() { return inventory; }
	}

	static final class InventorySetupsItem
	{
		private final int id;
		private final boolean fuzzy;
		private int nextBankItemId = -1;
		private Set<Integer> matchingItemIds;

		InventorySetupsItem(int id, boolean fuzzy)
		{
			this.id = id;
			this.fuzzy = fuzzy;
		}

		boolean isFuzzy() { return fuzzy; }
		int getId() { return id; }
		int getQuantity() { return 1; }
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
			bagSource = "container";
			return inventoryContainer.getItems().clone();
		}
		final Widget panel = client.getWidget(InterfaceID.Bankside.ITEMS);
		if (panel != null && !panel.isHidden())
		{
			final Item[] items = itemsFromBankSide(panel.getChildren());
			if (items != null)
			{
				bagSource = "bank widget";
				return items;
			}
		}
		// No live inventory source is available yet.
		bagSource = "unavailable";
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
			wornSource = "container";
			lastWornItems = equippedGear.getItems().clone();
			return lastWornItems;
		}
		if (lastWornItems != null)
		{
			wornSource = "cached";
			return lastWornItems;
		}
		// Unknown equipment is handled by the timed equip phase. All setup slots,
		// including ring and ammo, still participate in the withdrawal guide.
		wornSource = "unavailable";
		return new Item[14];
	}

	private void debugState(Item[] equippedGear, Item[] inventoryItems, String phase, int missingGear)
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
			: new InventorySpace(inventoryItems, itemManager::canonicalize).freeSlots();
		final int projectedFreeSlots = inventoryItems == null ? -1 : projectedSpace(inventoryItems).freeSlots();
		final String state = "game=" + client.getGameState()
			+ " containers=" + containers
			+ " bankSideVisible=" + (side != null && !side.isHidden())
			+ " bankSideChildren=" + (children == null ? -1 : children.length)
			+ " bagSource=" + bagSource + " wornSource=" + wornSource
				+ " freeSlots=" + freeSlots + " projectedFreeSlots=" + projectedFreeSlots
			+ " phase=" + phase + " missingGearId=" + missingGear
			+ " requestedId=" + displayedRequestedId + " selectedId=" + displayedItemId
			+ " selectedQuantity=" + displayedItemBankQuantity
			+ " allowDifferentDoses=" + config.allowDifferentPotionDoses()
			+ " status=" + blockedReason
			+ " setupGear=" + setupGear + " worn=" + itemIdsAsString(equippedGear)
			+ " bag=" + itemIdsAsString(inventoryItems) + " pending=" + pendingWithdrawals.keySet();
		if (!state.equals(lastDebugState))
		{
			log.info("Quick Withdraw debug: {}", state);
			lastDebugState = state;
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

	void handleMenuOptionClicked(MenuOptionClicked event)
	{
		if (event.isConsumed())
		{
			return;
		}
		if (isDepositOption(event.getMenuOption()) || event.getParam1() == InterfaceID.Bankmain.DEPOSITINV
			|| event.getParam1() == InterfaceID.Bankmain.DEPOSITWORN)
		{
			waitingForDeposit = true;
			return;
		}
		if (!isTileWithdrawal(event))
		{
			return;
		}
		final Widget widget = event.getWidget();
		if (widget == null || widget.getItemId() <= 0)
		{
			return;
		}
		final int widgetItemId = widget.getItemId();
		final ItemComposition composition = itemManager.getItemComposition(widgetItemId);
		if (composition == null)
		{
			event.consume();
			return;
		}
		final Item[] inventory = readInventoryItems();
		final int id = itemManager.canonicalize(widgetItemId);
		final boolean stackable = composition.isStackable();
		final InventorySpace space = inventory == null ? null : projectedSpace(inventory);
		if (space == null || !space.canReceive(id, stackable))
		{
			event.consume();
			if (space != null && !capacityNoticeShown)
			{
				client.addChatMessage(ChatMessageType.GAMEMESSAGE, "",
						"<col=ff981f>Quick Withdraw:</col> Make room in your inventory first.", null);
				capacityNoticeShown = true;
			}
			return;
		}
		capacityNoticeShown = false;
		onWithdraw(event);
	}

	static boolean isDepositOption(String option)
	{
		return option != null && option.toLowerCase(Locale.ROOT).startsWith("deposit");
	}

	private InventorySpace projectedSpace(Item[] inventory)
	{
		final InventorySpace space = new InventorySpace(inventory, itemManager::canonicalize);
		for (Map.Entry<Integer, ExpectedWithdrawal> entry : pendingWithdrawals.entrySet())
		{
			final ExpectedWithdrawal pending = entry.getValue();
			space.reserve(entry.getKey(), pending.stackable, pending.reservedSlots);
		}
		return space;
	}

	void clearGuide()
	{
		clear();
		originalSetup = null;
		capacityNoticeShown = false;
		waitingForDeposit = false;
	}

	private void reportStatus(String message)
	{
		if (!message.equals(currentStatus))
		{
			currentStatus = message;
			statusSinceNanos = System.nanoTime();
		}
		if (!message.isEmpty() && System.nanoTime() - statusSinceNanos >= 2_000_000_000L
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
