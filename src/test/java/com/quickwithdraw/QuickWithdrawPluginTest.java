package com.quickwithdraw;

import com.quickwithdraw.QuickWithdrawOverlay.InventorySetup;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.runelite.api.Item;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.plugins.banktags.tabs.Layout;
import org.junit.Test;

import static org.junit.Assert.*;

public class QuickWithdrawPluginTest
{
	@Test
	public void inventoryRequiresConfirmedEquipment()
	{
		List<QuickWithdrawItem> gear = List.of(new QuickWithdrawItem(10, false),
			new QuickWithdrawItem(20, false));
		assertFalse(QuickWithdrawOverlay.canAdvanceToInventory(gear, false, new Item[2], id -> id));
		assertFalse(QuickWithdrawOverlay.canAdvanceToInventory(gear, true,
			new Item[]{new Item(10, 1), null}, id -> id));
		assertTrue(QuickWithdrawOverlay.canAdvanceToInventory(gear, true,
			new Item[]{new Item(10, 1), new Item(20, 1)}, id -> id));
		assertTrue(QuickWithdrawOverlay.canAdvanceToInventory(List.of(), false, null, id -> id));
	}

	@Test
	public void prefersExactThenVariationThenUniqueName()
	{
		java.util.Set<Integer> available = new java.util.LinkedHashSet<>(List.of(30, 20, 10));
		java.util.function.IntUnaryOperator variation = id -> id == 20 ? 10 : id;
		java.util.function.IntFunction<String> name = id -> "Boots";
		assertEquals(10, QuickWithdrawItemResolver.resolveItemId(10, available, true, variation, name));
		available.remove(10);
		assertEquals(20, QuickWithdrawItemResolver.resolveItemId(10, available, true, variation, name));
		available.remove(20);
		assertEquals(30, QuickWithdrawItemResolver.resolveItemId(10, available, true, variation, name));
		available.add(40);
		assertEquals(10, QuickWithdrawItemResolver.resolveItemId(10, available, true, variation, name));
		assertEquals(10, QuickWithdrawItemResolver.resolveItemId(10, java.util.Set.of(20), false, variation, name));
	}

	@Test
	public void configuredVariantsAreDirectionalAndOptional()
	{
		java.util.Map<Integer, List<Integer>> allowed = QuickWithdrawItemResolver.parseCustomVariants(
			"10,20\n10,30\r\n40:50\ninvalid\n-1,2");
		assertEquals(List.of(20, 30), allowed.get(10));
		assertEquals(List.of(50), allowed.get(40));
		assertFalse(allowed.containsKey(20));
		assertEquals(20, QuickWithdrawItemResolver.resolveItemId(10, java.util.Set.of(20), true,
			id -> id, id -> "Item", allowed.get(10)));
		assertEquals(20, QuickWithdrawItemResolver.resolveItemId(10, java.util.Set.of(20), false,
			id -> id, id -> "Potion(1)", allowed.get(10)));
		assertEquals(10, QuickWithdrawItemResolver.resolveItemId(10, java.util.Set.of(20), false,
			id -> id, id -> "Item", List.of()));
		assertEquals(10, QuickWithdrawItemResolver.resolveItemId(10, java.util.Set.of(10, 20), true,
			id -> id, id -> "Item", allowed.get(10)));
	}

	@Test
	public void cachesMatchingCandidatesUntilCleared()
	{
		QuickWithdrawItemResolver resolver = new QuickWithdrawItemResolver("", id -> id);
		java.util.concurrent.atomic.AtomicInteger variationLookups = new java.util.concurrent.atomic.AtomicInteger();
		java.util.function.IntUnaryOperator variation = id -> {
			variationLookups.incrementAndGet();
			return 10;
		};
		java.util.function.IntFunction<String> name = id -> "Boots";
		assertEquals(java.util.Set.of(20), resolver.findMatchingItemIds(10, java.util.Set.of(20), true, variation, name, false));
		int firstLookups = variationLookups.get();
		assertTrue(firstLookups > 0);
		assertEquals(java.util.Set.of(20), resolver.findMatchingItemIds(10, java.util.Set.of(20), true, variation, name, false));
		assertEquals(firstLookups, variationLookups.get());
		assertEquals(java.util.Set.of(20, 30), resolver.findMatchingItemIds(10, java.util.Set.of(20, 30), true, variation, name, false));
		int expandedLookups = variationLookups.get();
		assertTrue(expandedLookups > firstLookups);
		resolver.clearCachedMatches();
		resolver.findMatchingItemIds(10, java.util.Set.of(20, 30), true, variation, name, false);
		assertTrue(variationLookups.get() > expandedLookups);
	}

	@Test
	public void nonPotionVariantsDoNotReadCandidateDoses()
	{
		java.util.function.IntFunction<String> name = id -> {
			if (id != 10)
			{
				throw new AssertionError("Non-potion variant should not need a dose lookup");
			}
			return "Boots";
		};
		assertEquals(20, QuickWithdrawItemResolver.resolveItemId(10, java.util.Set.of(20), true,
			id -> 10, name));
	}

	@Test
	public void rejectsLowerDoseVariantsAndPrefersSufficientDose()
	{
		java.util.function.IntFunction<String> name = id -> {
			switch (id)
			{
				case 10: return "Prayer potion(4)";
				case 20: return "Prayer potion(1)";
				case 30: return "Prayer potion(3)";
				default: return "Prayer potion(4)";
			}
		};
		java.util.function.IntUnaryOperator variation = id -> 10;
		assertEquals(10, QuickWithdrawItemResolver.resolveItemId(10, java.util.Set.of(20, 30), true, variation, name));
		assertEquals(40, QuickWithdrawItemResolver.resolveItemId(10, java.util.Set.of(20, 30, 40), true, variation, name));
		assertEquals(10, QuickWithdrawItemResolver.resolveItemId(10, java.util.Set.of(40), false, variation, name));
		assertEquals(4, QuickWithdrawItemResolver.getNumberOfDoses("Prayer potion(4)"));
		assertEquals(-1, QuickWithdrawItemResolver.getNumberOfDoses("Boots"));
	}

	@Test
	public void wornBootsOfLightnessMatchTheBankVersion()
	{
		List<Integer> ids = QuickWithdrawOverlay.canonicalSetupItems(
			List.of(89, -1, 88), id -> id == 89 ? 88 : id);
		assertEquals(List.of(88, -1, 88), ids);
		InventorySetup setup = new InventorySetup("_invsetup_test", ids, List.of(), false);
		Item[] worn = {new Item(88, 1), null, new Item(88, 1)};
		assertTrue(QuickWithdrawOverlay.hasAllGearEquipped(setup.getEquipment(), worn, id -> id));
	}

	@Test
	public void checksEveryEquipmentSlot()
	{
		List<Integer> ids = new ArrayList<>(Collections.nCopies(14, -1));
		ids.set(12, 10);
		ids.set(13, 20);
		InventorySetup setup = new InventorySetup("_invsetup_test", ids, List.of(), false);
		Item[] worn = new Item[14];
		worn[12] = new Item(10, 1);
		assertEquals(20, QuickWithdrawOverlay.findUnequippedGear(setup.getEquipment(), worn, id -> id));
		worn[13] = new Item(20, 1);
		assertTrue(QuickWithdrawOverlay.hasAllGearEquipped(setup.getEquipment(), worn, id -> id));
	}

	@Test
	public void fuzzyMatchingIsOptional()
	{
		List<QuickWithdrawItem> gear = List.of(new QuickWithdrawItem(2434, true));
		Item[] worn = {new Item(139, 1)};
		assertTrue(QuickWithdrawOverlay.hasAllGearEquipped(gear, worn, id -> id));
		assertFalse(QuickWithdrawOverlay.hasAllGearEquipped(
			List.of(new QuickWithdrawItem(2434, false)), worn, id -> id));
	}

	@Test
	public void missingGearCheckLeavesCountsUnchanged()
	{
		List<QuickWithdrawItem> gear = List.of(new QuickWithdrawItem(10, false), new QuickWithdrawItem(20, false));
		Map<Integer, Integer> inventoryCounts = new HashMap<>(Map.of(10, 1));
		Map<Integer, Integer> equipmentCounts = new HashMap<>();

		assertTrue(QuickWithdrawOverlay.hasMissingGear(gear, inventoryCounts, equipmentCounts));
		assertEquals(Map.of(10, 1), inventoryCounts);
		assertTrue(equipmentCounts.isEmpty());
	}

	@Test
	public void carriedGearIsReservedBeforeInventoryWithdrawal()
	{
		List<QuickWithdrawItem> gear = List.of(new QuickWithdrawItem(10, false));
		Map<Integer, Integer> inventoryCounts = new HashMap<>(Map.of(10, 1));
		Map<Integer, Integer> equipmentCounts = new HashMap<>();

		assertFalse(QuickWithdrawOverlay.hasMissingGear(gear, inventoryCounts, equipmentCounts));
		QuickWithdrawOverlay.reserveGearBeforeInventoryWithdrawal(gear, inventoryCounts, equipmentCounts);
		assertEquals(Integer.valueOf(0), inventoryCounts.get(10));
	}

	@Test
	public void blocksWithdrawalsDuringCooldownAndTileUpdates()
	{
		QuickWithdrawState state = new QuickWithdrawState();
		assertFalse(state.isWithdrawalBlocked());

		state.startEquipCooldown(3);
		assertTrue(state.isInEquipCooldown());
		assertTrue(state.isWithdrawalBlocked());

		state.startInventoryPhase();
		assertTrue(state.isInInventoryPhase());
		state.blockClicksUntilTileUpdated();
		assertTrue(state.isWithdrawalBlocked());
		state.allowClicksAfterTileUpdate();
		assertFalse(state.isWithdrawalBlocked());
	}

	@Test
	public void unlocksUnknownWithdrawalAfterRetryOrProgress()
	{
		QuickWithdrawState state = new QuickWithdrawState();
		state.lockUnknownAmount(100);
		state.updateWithdrawalLock(false, 104);
		assertTrue(state.isWithdrawalBlocked());
		state.updateWithdrawalLock(false, 105);
		assertFalse(state.isWithdrawalBlocked());

		state.lockUnknownAmount(200);
		state.updateWithdrawalLock(true, 201);
		assertFalse(state.isWithdrawalBlocked());
	}

	@Test
	public void pendingWithdrawalsAreProjectedUntilConfirmed()
	{
		QuickWithdrawState state = new QuickWithdrawState();
		state.recordWithdrawal(100, 5, 10, false, 18);

		Map<Integer, Integer> inventoryCounts = new HashMap<>(Map.of(100, 12));
		state.applyOptimisticWithdrawalsToInventoryCounts(inventoryCounts, Map.of(), id -> id);
		assertEquals(Integer.valueOf(15), inventoryCounts.get(100));
		assertEquals(Set.of(100), state.getPendingWithdrawalItemIds());

		inventoryCounts = new HashMap<>(Map.of(100, 15));
		state.applyOptimisticWithdrawalsToInventoryCounts(inventoryCounts, Map.of(), id -> id);
		assertEquals(Integer.valueOf(15), inventoryCounts.get(100));
		assertTrue(state.getPendingWithdrawalItemIds().isEmpty());
	}

	@Test
	public void pendingWithdrawalConfirmsOnlyReceivedQuantity()
	{
		QuickWithdrawState.ExpectedWithdrawal pending = new QuickWithdrawState.ExpectedWithdrawal(10, 5, false, 5, false);
		pending.confirmReceivedQuantity(12);
		assertEquals(3, pending.pendingQuantity);
		assertEquals(3, pending.reservedSlots);
		pending.confirmReceivedQuantity(12);
		assertEquals(3, pending.pendingQuantity);
		pending.confirmReceivedQuantity(15);
		assertEquals(0, pending.pendingQuantity);
	}

	@Test
	public void pendingStacksShareAnInventorySlot()
	{
		Item[] items = new Item[28];
		for (int i = 0; i < 27; i++) items[i] = new Item(100 + i, 1);
		InventorySpace space = new InventorySpace(items, id -> id);
		space.reserve(10, true, 1);
		assertEquals(0, space.getFreeInventorySlots());
		assertTrue(space.canReceive(10, true));
		assertFalse(space.canReceive(20, false));
		space.reserve(10, true, 1);
		assertEquals(0, space.getFreeInventorySlots());
	}

	@Test
	public void blankBankSideWidgetsDoNotOccupySlots()
	{
		Widget[] widgets = new Widget[28];
		for (int i = 0; i < widgets.length; i++) widgets[i] = bankSideSlot(i, ItemID.BLANKOBJECT);
		assertEquals(28, new InventorySpace(QuickWithdrawOverlay.itemsFromBankSide(widgets), id -> id).getFreeInventorySlots());
		widgets[5] = bankSideSlot(5, 2657);
		assertEquals(27, new InventorySpace(QuickWithdrawOverlay.itemsFromBankSide(widgets), id -> id).getFreeInventorySlots());
		assertNull(QuickWithdrawOverlay.itemsFromBankSide(new Widget[0]));
	}

	private Widget bankSideSlot(int index, int itemId)
	{
		return (Widget) java.lang.reflect.Proxy.newProxyInstance(
			Widget.class.getClassLoader(), new Class<?>[]{Widget.class}, (proxy, method, args) -> {
				switch (method.getName())
				{
					case "getIndex": return index;
					case "getItemId": return itemId;
					case "getItemQuantity": return 1;
					default: throw new UnsupportedOperationException(method.getName());
				}
			});
	}

	@Test
	public void picksAnEmptyVisibleSlotWithoutChangingLayout()
	{
		Layout layout = new Layout("test");
		layout.setItemAtPos(10, 7);
		assertEquals(15, QuickWithdrawTile.findFreeSlot(layout, 2));
		assertEquals(10, layout.getItemAtPos(7));
	}

	@Test
	public void recognizesDeposits()
	{
		assertTrue(QuickWithdrawOverlay.isDepositOption("Deposit inventory"));
		assertTrue(QuickWithdrawOverlay.isDepositOption("Deposit-All"));
		assertFalse(QuickWithdrawOverlay.isDepositOption("Withdraw-All"));
		assertFalse(QuickWithdrawOverlay.isDepositOption(null));
	}
}
