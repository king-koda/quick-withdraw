package com.quickwithdraw;

import com.google.inject.Provides;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.inject.Inject;
import net.runelite.api.Client;
import net.runelite.api.ChatMessageType;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.GameState;
import net.runelite.api.Player;
import net.runelite.api.PlayerComposition;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.kit.KitType;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.PluginMessage;
import net.runelite.client.game.ItemManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDependency;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.bank.BankSearch;
import net.runelite.client.plugins.banktags.BankTag;
import net.runelite.client.plugins.banktags.BankTagsPlugin;
import net.runelite.client.plugins.banktags.BankTagsService;
import net.runelite.client.plugins.banktags.TagManager;
import net.runelite.client.plugins.banktags.tabs.Layout;
import net.runelite.client.plugins.banktags.tabs.LayoutManager;
import net.runelite.client.ui.overlay.OverlayManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@PluginDescriptor(
	name = "Quick Withdraw",
	description = "Bank tiles for withdrawing the active Inventory Setup",
	tags = {"bank", "inventory setups", "withdraw", "gear"}
)
@PluginDependency(BankTagsPlugin.class)
public class QuickWithdrawPlugin extends Plugin
{
	private static final Logger log = LoggerFactory.getLogger(QuickWithdrawPlugin.class);
	private static final String NAMESPACE = "inventory-setups";
	private static final String TEMP_TAG = "_invsetup_quickwithdraw_overlay";
	private static final long EQUIP_DELAY_NANOS = 3_000_000_000L;
	private static final long CONFIRMATION_TIMEOUT_NANOS = 3_000_000_000L;
	private static final int INVENTORY_SIZE = 28;

	@Inject private Client client;
	@Inject private ClientThread clientThread;
	@Inject private EventBus eventBus;
	@Inject private PluginManager pluginManager;

	private BankTagsPlugin bankTags;
	@Inject private TagManager tagManager;
	@Inject private LayoutManager layoutManager;
	@Inject private BankSearch bankSearch;
	@Inject private ItemManager itemManager;
	@Inject private OverlayManager overlayManager;
	@Inject private QuickWithdrawTile tile;
	@Inject private QuickWithdrawConfig config;

	private String setupName = "";
	private String selectedSetup = "";
	private List<Integer> setupGear = List.of();
	private List<Integer> setupInventory = List.of();
	private Layout originalBankLayout;
	private Layout temporaryBankLayout;
	private int originalBankTagOptions;
	private QuickWithdrawConfig.Layout tileLayout;
	private int[] tileSlots = new int[0];
	private final int[] displayedItemIds = {-1, -1, -1, -1};
	private final int[] displayedBankItemIds = {-1, -1, -1, -1};
	private final boolean[] tilesBlockedByFullInventory = new boolean[4];
	private long equipCooldownEndsAtNanos;
	private boolean waitingForWithdrawals;
	private boolean withdrawingInventory;
	private boolean temporaryTagRegistered;
	private boolean updatingBankLayout;
	private boolean withdrawalFinished;
	private boolean updatingTileAfterClick;
	private boolean waitingForDeposit;
	private boolean capacityNoticeShown;
	private String currentStatus = "";
	private long statusSinceNanos;
	private Item[] lastWornItems;
	private String bagSource = "unavailable";
	private String wornSource = "unavailable";
	private String lastDebugState = "";
	private final Set<String> announcedProblems = new HashSet<>();
	private final Map<Integer, PendingWithdrawal> pendingWithdrawals = new HashMap<>();

	private static final class PendingWithdrawal
	{
		private int lastObservedQuantity;
		private int pendingQuantity;
		private int reservedInventorySlots;
		private final boolean stackable;
		private long lastClickAtNanos;
		private final boolean forGear;

		private PendingWithdrawal(int observed, boolean gear, boolean stackable, int reservedSlots)
		{
			this.stackable = stackable;
			this.reservedInventorySlots = reservedSlots;
			this.lastObservedQuantity = observed;
			this.forGear = gear;
			this.pendingQuantity = 1;
			this.lastClickAtNanos = System.nanoTime();
		}
	}

	@Provides
	QuickWithdrawConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(QuickWithdrawConfig.class);
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if ("quickwithdraw".equals(event.getGroup()) && "layout".equals(event.getKey()))
		{
			clientThread.invokeLater(this::refreshBankTiles);
		}
	}

	@Override
	protected void startUp()
	{
		bankTags = pluginManager.getPlugins().stream()
			.filter(BankTagsPlugin.class::isInstance)
			.map(BankTagsPlugin.class::cast)
			.findFirst()
			.orElseThrow(() -> new IllegalStateException("Bank Tags plugin is unavailable"));
		tile.attach(this);
		overlayManager.add(tile);
		clientThread.invokeLater(() ->
		{
			readSetup();
			refreshBankTiles();
		});
	}

	@Override
	protected void shutDown()
	{
		overlayManager.remove(tile);
		clientThread.invokeLater(this::clear);
	}

	private void readSetup()
	{
		final Map<String, Object> data = new HashMap<>();
		final List<Integer> gear = new ArrayList<>();
		final List<Integer> inventoryItems = new ArrayList<>();
		data.put("equipmentItemIds", gear);
		data.put("inventoryItemIds", inventoryItems);
		data.put("additionalItemIds", new ArrayList<Integer>());
		eventBus.post(new PluginMessage(NAMESPACE, "get-active-setup-contents", data));
		final String name = data.get("activeSetup") instanceof String ? (String) data.get("activeSetup") : "";
		if (!name.equals(setupName) || !gear.equals(setupGear) || !inventoryItems.equals(setupInventory))
		{
			clear();
			setupName = name;
			setupGear = gear;
			setupInventory = inventoryItems;
		}
	}

	@Subscribe
	public void onPluginMessage(PluginMessage message)
	{
		if (NAMESPACE.equals(message.getNamespace()) && "active-setup-changed".equals(message.getName()))
		{
			final Object name = message.getData().get("activeSetup");
			selectedSetup = name instanceof String ? (String) name : "";
			clientThread.invokeLater(() ->
			{
				readSetup();
				refreshBankTiles();
			});
		}
	}

	@Subscribe
	public void onGameTick(GameTick event)
	{
		readSetup();
		refreshBankTiles();
	}

	@Subscribe
	public void onItemContainerChanged(ItemContainerChanged event)
	{
		final int id = event.getContainerId();
		if (id == InventoryID.WORN && event.getItemContainer() != null)
		{
			lastWornItems = event.getItemContainer().getItems().clone();
		}
		if (id == InventoryID.INV || id == InventoryID.WORN || id == InventoryID.BANK)
		{
			clientThread.invokeLater(() ->
			{
				if (waitingForDeposit && (id == InventoryID.INV || id == InventoryID.WORN))
				{
					waitingForDeposit = false;
					clear();
				}
				refreshBankTiles();
			});
		}
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		// Start each login with no predictions or equipment from the previous session.
		clear();
		lastWornItems = null;
		bagSource = "unavailable";
		wornSource = "unavailable";
		lastDebugState = "";
		currentStatus = "";
		statusSinceNanos = 0;
		announcedProblems.clear();
		setupName = "";
		selectedSetup = "";
		setupGear = List.of();
		setupInventory = List.of();
	}

	private boolean hasActiveBankLayout()
	{
		return temporaryBankLayout != null && bankTags.getActiveLayout() == temporaryBankLayout;
	}

	private void refreshBankTiles()
	{
		if (updatingBankLayout)
		{
			return;
		}
		final Widget bank = client.getWidget(InterfaceID.Bankmain.ITEMS);
		if (bank == null || bank.isHidden())
		{
			reportStatus("");
			announcedProblems.clear();
			clear();
			return;
		}
		if (hasActiveBankLayout() && tileLayout != config.layout())
		{
			restoreBankLayout();
		}
		final String tag = bankTags.getActiveTag();
		if (withdrawalFinished)
		{
			reportStatus("");
			return;
		}
		if (setupName.isEmpty() || tag == null
			|| (!hasActiveBankLayout() && (!tag.startsWith("_invsetup_") || TEMP_TAG.equals(tag)))
			|| bankTags.getActiveLayout() == null)
		{
			if (setupName.isEmpty() && !selectedSetup.isEmpty())
			{
				reportStatus("Open a setup with bank filtering enabled in Inventory Setups.");
			}
			else if (setupName.isEmpty() && tag != null && tag.startsWith("_invsetup_"))
			{
				reportStatus("Inventory Setups did not share the active setup. Check its bank filtering setting.");
			}
			else if (!setupName.isEmpty() && (tag == null || bankTags.getActiveLayout() == null))
			{
				reportStatus("Enable Bank Tags and layouts in Inventory Setups, then reopen the setup.");
			}
			else
			{
				reportStatus("");
			}
			restoreBankLayout();
			return;
		}
		if (!hasActiveBankLayout())
		{
			restoreBankLayout();
			originalBankLayout = bankTags.getActiveLayout();
			originalBankTagOptions = bankTags.getOptions();
			final BankTag originalTag = bankTags.getActiveBankTag();
			if (originalTag == null)
			{
				reportStatus("Bank Tags could not read the setup layout. Reopen the setup and check Bank Tags is enabled.");
				originalBankLayout = null;
				return;
			}
			tagManager.registerTag(TEMP_TAG, originalTag);
			tagManager.setHidden(TEMP_TAG, true);
			temporaryTagRegistered = true;
			tileLayout = config.layout();
			tileSlots = findFreeTileSlots(originalBankLayout, Math.max(1, (bank.getHeight() + BankTagsPlugin.BANK_ITEM_Y_PADDING)
				/ (BankTagsPlugin.BANK_ITEM_HEIGHT + BankTagsPlugin.BANK_ITEM_Y_PADDING)), tileLayout);
			temporaryBankLayout = new Layout(TEMP_TAG, originalBankLayout.getLayout().clone());
			for (int slot : tileSlots)
			{
				temporaryBankLayout.setItemAtPos(-1, slot);
			}
			updatingBankLayout = true;
			try
			{
				bankTags.openTag(TEMP_TAG, temporaryBankLayout, originalBankTagOptions & ~BankTagsService.OPTION_ALLOW_MODIFICATIONS);
			}
			finally
			{
				updatingBankLayout = false;
			}
		}

		final Item[] equippedGear = readEquippedItems();
		final Item[] inventoryItems = readInventoryItems();
		final ItemContainer stock = client.getItemContainer(InventoryID.BANK);
		if (inventoryItems == null)
		{
			debugState(equippedGear, null, "NO_CURRENT_INVENTORY", -1);
			// A cached bag can be out of date. Hide old tiles until a live source is available.
			waitingForWithdrawals = true;
			updateTileItems(List.of(), new Item[0], new Item[0]);
			reportStatus("Waiting for current inventory data. Reopen the bank if this continues.");
			return;
		}
		final Item[] bankItems = readBankItems(stock);
		if (bankItems == null)
		{
			reportStatus("Bank items could not be read. Reopen the bank and setup.");
			return;
		}
		final List<Integer> missing = itemsToWithdraw(equippedGear, inventoryItems);
		if (withdrawingInventory && missing.isEmpty() && pendingWithdrawals.isEmpty())
		{
			withdrawalFinished = true;
			restoreBankLayout();
			return;
		}
		reportStatus("");
		updateTileItems(missing, inventoryItems, bankItems);
	}

	private void updateTileItems(List<Integer> missing, Item[] inventoryItems, Item[] bankItems)
	{
		final int[] targets = assignItemsToTiles(missing, displayedItemIds, tileSlots.length);
		final InventorySpace space = projectedSpace(inventoryItems);
		Arrays.fill(tilesBlockedByFullInventory, false);
		boolean layoutChanged = false;
		boolean anyBlocked = false;
		boolean anyAvailable = false;
		for (int i = 0; i < tileSlots.length; i++)
		{
			displayedItemIds[i] = targets[i];
			displayedBankItemIds[i] = targets[i] < 0 ? -1 : findBankItemId(targets[i], bankItems);
			if (displayedBankItemIds[i] > 0)
			{
				final boolean stackable = itemManager.getItemComposition(displayedBankItemIds[i]).isStackable();
				tilesBlockedByFullInventory[i] = !space.canReceive(targets[i], stackable);
				anyBlocked |= tilesBlockedByFullInventory[i];
				anyAvailable |= !tilesBlockedByFullInventory[i];
			}
			final int layoutId = equipCooldownEndsAtNanos != 0 || waitingForWithdrawals || tilesBlockedByFullInventory[i] || displayedBankItemIds[i] < 0
				? -1 : displayedBankItemIds[i];
			if (temporaryBankLayout.getItemAtPos(tileSlots[i]) != layoutId)
			{
				temporaryBankLayout.setItemAtPos(layoutId, tileSlots[i]);
				layoutChanged = true;
			}
		}
		if (layoutChanged)
		{
			bankSearch.layoutBank();
		}
		if (anyBlocked && !anyAvailable && equipCooldownEndsAtNanos == 0 && !waitingForWithdrawals)
		{
			if (!capacityNoticeShown)
			{
				final int actualFree = new InventorySpace(inventoryItems, itemManager::canonicalize).freeSlots();
				final String message = "Inventory reports " + actualFree + " free slots, "
					+ space.freeSlots() + " after pending clicks (source: " + bagSource + ").";
				client.addChatMessage(ChatMessageType.GAMEMESSAGE, "",
					"<col=ff981f>Quick Withdraw:</col> " + message, null);
				log.info("Quick Withdraw capacity: {}", message);
				capacityNoticeShown = true;
			}
		}
		else
		{
			capacityNoticeShown = false;
		}
	}

	private List<Integer> itemsToWithdraw(Item[] equippedGear, Item[] inventoryItems)
	{
		final boolean equipped = hasAllGearEquipped(setupGear, equippedGear, itemManager::canonicalize);
		final Map<Integer, Integer> availableItems = countItemsById(inventoryItems);
		final Map<Integer, Integer> equippedItemCounts = countItemsById(equippedGear);
		// Check actual holdings before adding any optimistic clicks.
		final int missingGearBeforePendingClicks = findNextMissingItemId(setupGear, availableItems, equippedGear, itemManager::canonicalize);
		final GearPhase gearPhase = gearPhase(equipped, missingGearBeforePendingClicks < 0);
		debugState(equippedGear, inventoryItems, gearPhase.name(), missingGearBeforePendingClicks);
		if (withdrawingInventory != (gearPhase == GearPhase.INVENTORY))
		{
			withdrawingInventory = gearPhase == GearPhase.INVENTORY;
			Arrays.fill(displayedItemIds, -1);
		}
		if (gearPhase != GearPhase.EQUIP)
		{
			equipCooldownEndsAtNanos = 0;
		}
		else if (equipCooldownEndsAtNanos == 0)
		{
			// The timer is a visual reminder. Only confirmed equipment advances the phase.
			equipCooldownEndsAtNanos = System.nanoTime() + EQUIP_DELAY_NANOS;
		}
		reconcilePendingWithdrawals(availableItems, equippedItemCounts);
		final int missingGearAfterPendingClicks = findNextMissingItemId(setupGear, availableItems, equippedGear, itemManager::canonicalize);
		waitingForWithdrawals = false;
		if (!withdrawingInventory && missingGearAfterPendingClicks < 0 && missingGearBeforePendingClicks >= 0)
		{
			waitingForWithdrawals = true;
		}
		List<Integer> missing = List.of();
		if (!withdrawingInventory && equipCooldownEndsAtNanos == 0 && !waitingForWithdrawals)
		{
			missing = findMissingItemIds(setupGear, availableItems, equippedGear, itemManager::canonicalize);
		}
		else if (withdrawingInventory)
		{
			excludeGearFromCounts(setupGear, availableItems, equippedGear, itemManager::canonicalize);
			missing = findMissingItemIds(setupInventory, availableItems, null, itemManager::canonicalize);
			waitingForWithdrawals = missing.isEmpty() && !pendingWithdrawals.isEmpty();
		}
		return missing;
	}

	private void reconcilePendingWithdrawals(Map<Integer, Integer> availableItems, Map<Integer, Integer> equippedItemCounts)
	{
		final long now = System.nanoTime();
		boolean withdrawalExpired = false;
		boolean gearWithdrawalExpired = false;
		final java.util.Iterator<Map.Entry<Integer, PendingWithdrawal>> withdrawals =
			pendingWithdrawals.entrySet().iterator();
		while (withdrawals.hasNext())
		{
			final Map.Entry<Integer, PendingWithdrawal> entry = withdrawals.next();
			final int itemId = entry.getKey();
			final PendingWithdrawal withdrawal = entry.getValue();
			final int observedQuantity = availableItems.getOrDefault(itemId, 0) + equippedItemCounts.getOrDefault(itemId, 0);
			final int receivedQuantity = Math.max(0, observedQuantity - withdrawal.lastObservedQuantity);
			withdrawal.pendingQuantity = Math.max(0, withdrawal.pendingQuantity - receivedQuantity);
			withdrawal.reservedInventorySlots = Math.max(0, withdrawal.reservedInventorySlots - receivedQuantity);
			withdrawal.lastObservedQuantity = observedQuantity;
			if (withdrawal.pendingQuantity == 0)
			{
				withdrawals.remove();
				continue;
			}
			if (now - withdrawal.lastClickAtNanos >= CONFIRMATION_TIMEOUT_NANOS)
			{
				withdrawalExpired = true;
				gearWithdrawalExpired |= withdrawal.forGear;
				withdrawals.remove();
				continue;
			}
			availableItems.merge(itemId, withdrawal.pendingQuantity, Integer::sum);
		}
		if (withdrawalExpired)
		{
			Arrays.fill(displayedItemIds, -1);
		}
		if (gearWithdrawalExpired)
		{
			withdrawingInventory = false;
			equipCooldownEndsAtNanos = 0;
		}
	}

	// Inventory Setups provides slot IDs, so each populated slot counts as one.
	static List<Integer> findMissingItemIds(List<Integer> items, Map<Integer, Integer> availableItems, Item[] equippedGear,
		java.util.function.IntUnaryOperator canonicalize)
	{
		final List<Integer> missing = new ArrayList<>();
		final Map<Integer, Integer> available = new HashMap<>(availableItems);
		for (int i = 0; i < items.size(); i++)
		{
			final int setupItemId = items.get(i);
			if (setupItemId <= 0)
			{
				continue;
			}
			final int id = canonicalize.applyAsInt(setupItemId);
			if (equippedGear != null && i < equippedGear.length && equippedGear[i] != null && equippedGear[i].getId() > 0
				&& canonicalize.applyAsInt(equippedGear[i].getId()) == id)
			{
				continue;
			}
			final int count = available.getOrDefault(id, 0);
			if (count > 0)
			{
				available.put(id, count - 1);
			}
			else
			{
				missing.add(id);
			}
		}
		return missing;
	}

	// Keep the other tiles in place when one is clicked, including for repeated item IDs.
	static int[] assignItemsToTiles(List<Integer> missing, int[] previous, int count)
	{
		final int[] targets = new int[4];
		Arrays.fill(targets, -1);
		final List<Integer> remaining = new ArrayList<>(missing);
		for (int i = 0; i < count; i++)
		{
			final int index = remaining.indexOf(previous[i]);
			if (index >= 0)
			{
				targets[i] = remaining.remove(index);
			}
		}
		for (int i = 0; i < count && !remaining.isEmpty(); i++)
		{
			if (targets[i] < 0)
			{
				targets[i] = remaining.remove(0);
			}
		}
		return targets;
	}

	static int[] findFreeTileSlots(Layout layout, int rows, QuickWithdrawConfig.Layout mode)
	{
		if (mode == QuickWithdrawConfig.Layout.SINGLE)
		{
			return new int[]{findFreeTileSlot(layout, rows)};
		}
		final int columns = BankTagsPlugin.BANK_ITEMS_PER_ROW;
		int base = -1;
		for (int row = rows - 2; row >= 0 && base < 0; row--)
		{
			for (int col = columns - 2; col >= 0; col--)
			{
				final int pos = row * columns + col;
				if (layout.getItemAtPos(pos) < 0 && layout.getItemAtPos(pos + 1) < 0
					&& layout.getItemAtPos(pos + columns) < 0 && layout.getItemAtPos(pos + columns + 1) < 0)
				{
					base = pos;
					break;
				}
			}
		}
		if (base < 0)
		{
			int last = layout.size() - 1;
			while (last >= 0 && layout.getItemAtPos(last) < 0)
			{
				last--;
			}
			base = Math.max(rows, (last + columns) / columns) * columns + columns - 2;
		}
		return mode == QuickWithdrawConfig.Layout.ZIGZAG_VERTICAL
			? new int[]{base, base + columns, base + 1, base + columns + 1}
			: new int[]{base, base + 1, base + columns, base + columns + 1};
	}

	static int findFreeTileSlot(Layout layout, int rows)
	{
		final int columns = BankTagsPlugin.BANK_ITEMS_PER_ROW;
		for (int i = rows * columns - 1; i >= 0; i--)
		{
			if (layout.getItemAtPos(i) < 0)
			{
				return i;
			}
		}
		return Math.max(rows, (layout.size() + columns - 1) / columns) * columns + columns - 1;
	}

	enum GearPhase
	{
		WITHDRAW, EQUIP, INVENTORY
	}

	static GearPhase gearPhase(boolean equipped, boolean allGearHeld)
	{
		if (equipped)
		{
			return GearPhase.INVENTORY;
		}
		return allGearHeld ? GearPhase.EQUIP : GearPhase.WITHDRAW;
	}

	static boolean hasAllGearEquipped(List<Integer> gear, Item[] equippedGear, java.util.function.IntUnaryOperator canonicalize)
	{
		for (int i = 0; i < gear.size(); i++)
		{
			final int id = gear.get(i);
			if (id > 0 && (i >= equippedGear.length || equippedGear[i] == null || equippedGear[i].getId() <= 0
				|| canonicalize.applyAsInt(equippedGear[i].getId()) != canonicalize.applyAsInt(id)))
			{
				return false;
			}
		}
		return true;
	}

	private Map<Integer, Integer> countItemsById(Item[] items)
	{
		final Map<Integer, Integer> itemCounts = new HashMap<>();
		for (Item item : items)
		{
			if (item != null && item.getId() > 0 && item.getQuantity() > 0)
			{
				itemCounts.merge(itemManager.canonicalize(item.getId()), item.getQuantity(), Integer::sum);
			}
		}
		return itemCounts;
	}

	static int findNextMissingItemId(List<Integer> items, Map<Integer, Integer> availableItems, Item[] equippedGear,
		java.util.function.IntUnaryOperator canonicalize)
	{
		final List<Integer> missing = findMissingItemIds(items, availableItems, equippedGear, canonicalize);
		return missing.isEmpty() ? -1 : missing.get(0);
	}

	static void excludeGearFromCounts(List<Integer> gear, Map<Integer, Integer> availableItems, Item[] equippedGear,
		java.util.function.IntUnaryOperator canonicalize)
	{
		for (int i = 0; i < gear.size(); i++)
		{
			final int setupItemId = gear.get(i);
			if (setupItemId <= 0)
			{
				continue;
			}
			final int id = canonicalize.applyAsInt(setupItemId);
			if (i < equippedGear.length && equippedGear[i] != null && equippedGear[i].getId() > 0
				&& canonicalize.applyAsInt(equippedGear[i].getId()) == id)
			{
				continue;
			}
			final int count = availableItems.getOrDefault(id, 0);
			if (count > 0)
			{
				availableItems.put(id, count - 1);
			}
		}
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
		// Appearance exposes visible equipment only. Ring and ammo slots remain unknown.
		wornSource = "appearance (partial)";
		final Item[] items = new Item[14];
		final Player player = client.getLocalPlayer();
		final PlayerComposition composition = player == null ? null : player.getPlayerComposition();
		if (composition == null || composition.getEquipmentIds() == null)
		{
			return items;
		}
		final int[] appearance = composition.getEquipmentIds();
		final KitType[] visible = {KitType.HEAD, KitType.CAPE, KitType.AMULET, KitType.WEAPON,
			KitType.TORSO, KitType.SHIELD, KitType.LEGS, KitType.HANDS, KitType.BOOTS};
		final int[] tileSlots = {0, 1, 2, 3, 4, 5, 7, 9, 10};
		for (int i = 0; i < visible.length; i++)
		{
			final int index = visible[i].getIndex();
			if (index < appearance.length && appearance[index] >= PlayerComposition.ITEM_OFFSET)
			{
				items[tileSlots[i]] = new Item(appearance[index] - PlayerComposition.ITEM_OFFSET, 1);
			}
		}
		return items;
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
			+ " setupGear=" + setupGear + " worn=" + itemIds(equippedGear)
			+ " bag=" + itemIds(inventoryItems) + " pending=" + pendingWithdrawals.keySet();
		if (!state.equals(lastDebugState))
		{
			log.info("Quick Withdraw debug: {}", state);
			lastDebugState = state;
		}
	}

	private static String itemIds(Item[] items)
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

	// Some bank views expose items through Bank Tags widgets before the bank container is available.
	private Item[] readBankItems(ItemContainer stock)
	{
		if (stock != null)
		{
			return stock.getItems();
		}
		final List<Item> items = new ArrayList<>();
		final Widget[] containers = {
			client.getWidget(InterfaceID.Bankmain.ITEMS),
			client.getWidget(InterfaceID.Bankmain.BANKTAGS_DISPLAY_ITEMS)
		};
		for (Widget container : containers)
		{
			if (container == null || container.isHidden() || container.getChildren() == null)
			{
				continue;
			}
			for (Widget child : container.getChildren())
			{
				if (child != null && !child.isHidden() && child.getItemId() > 0 && child.getItemQuantity() > 0)
				{
					items.add(new Item(child.getItemId(), child.getItemQuantity()));
				}
			}
		}
		return items.isEmpty() ? null : items.toArray(new Item[0]);
	}

	private int findBankItemId(int id, Item[] stock)
	{
		for (Item item : stock)
		{
			if (item != null && item.getId() > 0 && item.getQuantity() > 0
				&& itemManager.canonicalize(item.getId()) == id
				&& itemManager.getItemComposition(item.getId()).getPlaceholderTemplateId() == -1)
			{
				return item.getId();
			}
		}
		return -1;
	}

	@Subscribe(priority = 100)
	public void onMenuOptionClicked(MenuOptionClicked event)
	{
		if (event.isConsumed())
		{
			return;
		}
		final Widget bank = client.getWidget(InterfaceID.Bankmain.ITEMS);
		if (!setupName.isEmpty() && bank != null && !bank.isHidden()
			&& (isDepositOption(event.getMenuOption())
				|| event.getParam1() == InterfaceID.Bankmain.DEPOSITINV
				|| event.getParam1() == InterfaceID.Bankmain.DEPOSITWORN))
		{
			// The game updates the containers after the click. Re-arm on that update.
			waitingForDeposit = true;
			return;
		}
		if (!hasActiveBankLayout())
		{
			return;
		}
		if (!event.getMenuOption().startsWith("Withdraw-"))
		{
			return;
		}
		final Widget widget = event.getWidget();
		final int target = tile.tileAt(widget);
		if (target >= 0 && displayedBankItemIds[target] > 0 && widget.getItemId() == displayedBankItemIds[target])
		{
			if (updatingTileAfterClick)
			{
				event.consume();
				return;
			}
			final int bankItemId = displayedBankItemIds[target];
			final int id = itemManager.canonicalize(bankItemId);
			final Item[] inventoryItems = readInventoryItems();
			final boolean stackable = itemManager.getItemComposition(bankItemId).isStackable();
			final InventorySpace space = inventoryItems == null ? null : projectedSpace(inventoryItems);
			if (space == null || !space.canReceive(id, stackable))
			{
				// Prevent a stale tile from dispatching another withdrawal into a full bag.
				event.consume();
				return;
			}
			if ("Withdraw-X".equals(event.getMenuOption()))
			{
				// The amount is unknown until the player enters it.
				return;
			}
			final int reservedSlots = stackable ? 1 : Math.min(space.freeSlots(),
				withdrawalQuantity(event.getMenuOption(), widget.getItemQuantity()));
			final int observed = countItemsById(inventoryItems).getOrDefault(id, 0)
				+ countItemsById(readEquippedItems()).getOrDefault(id, 0);
			final PendingWithdrawal click = pendingWithdrawals.get(id);
			if (click == null)
			{
				pendingWithdrawals.put(id, new PendingWithdrawal(observed, !withdrawingInventory, stackable, reservedSlots));
			}
			else
			{
				click.pendingQuantity++;
				if (!stackable)
				{
					click.reservedInventorySlots += reservedSlots;
				}
				click.lastClickAtNanos = System.nanoTime();
			}
			displayedItemIds[target] = -1;
			// Wait until the normal bank action has been dispatched before relaying out.
			updatingTileAfterClick = true;
			clientThread.invokeLater(() ->
			{
				try
				{
					refreshBankTiles();
				}
				finally
				{
					updatingTileAfterClick = false;
				}
			});
		}
	}

	// Reserve space as soon as a click is accepted, before the game updates the bag.
	private InventorySpace projectedSpace(Item[] inventoryItems)
	{
		final InventorySpace space = new InventorySpace(inventoryItems, itemManager::canonicalize);
		for (Map.Entry<Integer, PendingWithdrawal> entry : pendingWithdrawals.entrySet())
		{
			final PendingWithdrawal click = entry.getValue();
			space.reserve(entry.getKey(), click.stackable, click.reservedInventorySlots);
		}
		return space;
	}

	static final class InventorySpace
	{
		private int remainingSlots = INVENTORY_SIZE;
		private final Set<Integer> occupiedItemIds = new HashSet<>();

		InventorySpace(Item[] inventoryItems, java.util.function.IntUnaryOperator canonicalize)
		{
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

	static int withdrawalQuantity(String option, int bankQuantity)
	{
		if ("Withdraw-All".equals(option))
		{
			return Math.max(1, bankQuantity);
		}
		if ("Withdraw-All-but-1".equals(option))
		{
			return Math.max(1, bankQuantity - 1);
		}
		try
		{
			return Math.min(Math.max(1, bankQuantity), Math.max(1, Integer.parseInt(option.substring("Withdraw-".length()))));
		}
		catch (NumberFormatException | IndexOutOfBoundsException e)
		{
			return 1;
		}
	}

	boolean slotBlocked(int index)
	{
		return tilesBlockedByFullInventory[index];
	}


	boolean waitingForWithdrawals()
	{
		return waitingForWithdrawals;
	}

	static boolean isDepositOption(String option)
	{
		return option != null && option.toLowerCase(Locale.ROOT).startsWith("deposit");
	}

	private void restoreBankLayout()
	{
		updatingBankLayout = true;
		try
		{
			if (hasActiveBankLayout() && originalBankLayout != null && client.getGameState() == GameState.LOGGED_IN)
			{
				bankTags.openTag(originalBankLayout.getTag(), originalBankLayout, originalBankTagOptions);
				final Widget bank = client.getWidget(InterfaceID.Bankmain.ITEMS);
				if (bank != null && !bank.isHidden())
				{
					bankSearch.layoutBank();
				}
			}
			temporaryBankLayout = null;
			originalBankLayout = null;
			tileSlots = new int[0];
			tileLayout = null;
			Arrays.fill(displayedItemIds, -1);
			Arrays.fill(displayedBankItemIds, -1);
			Arrays.fill(tilesBlockedByFullInventory, false);
			if (temporaryTagRegistered)
			{
				tagManager.unregisterTag(TEMP_TAG);
				tagManager.setHidden(TEMP_TAG, false);
				layoutManager.removeLayout(TEMP_TAG);
				temporaryTagRegistered = false;
			}
		}
		finally
		{
			updatingBankLayout = false;
		}
	}

	private void clear()
	{
		restoreBankLayout();
		pendingWithdrawals.clear();
		capacityNoticeShown = false;
		updatingTileAfterClick = false;
		waitingForDeposit = false;
		withdrawalFinished = false;
		equipCooldownEndsAtNanos = 0;
		waitingForWithdrawals = false;
		withdrawingInventory = false;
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

	int tileCount()
	{
		return hasActiveBankLayout() ? tileSlots.length : 0;
	}

	int tileSlot(int index)
	{
		return index >= 0 && index < tileCount() ? tileSlots[index] : -1;
	}

	boolean hasBankItem(int index)
	{
		return displayedBankItemIds[index] > 0;
	}

	int tileItem(int index)
	{
		return displayedItemIds[index];
	}

	long equipCooldownSecondsRemaining()
	{
		final long remaining = Math.max(0, equipCooldownEndsAtNanos - System.nanoTime());
		return (remaining + 999_999_999L) / 1_000_000_000L;
	}

	boolean waitingForGearToBeEquipped()
	{
		return equipCooldownEndsAtNanos != 0;
	}
}
