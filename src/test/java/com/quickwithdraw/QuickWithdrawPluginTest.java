package com.quickwithdraw;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.Item;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.plugins.banktags.tabs.Layout;
import org.junit.Test;

import static org.junit.Assert.*;

public class QuickWithdrawPluginTest
{





	@Test
	public void unavailableEquipmentUsesTimedFallback()
	{
		assertEquals(QuickWithdrawPlugin.GearPhase.WITHDRAW,
			QuickWithdrawPlugin.chooseGearPhase(false, false, false, false, 0, 100));
		assertEquals(QuickWithdrawPlugin.GearPhase.EQUIP,
			QuickWithdrawPlugin.chooseGearPhase(false, false, true, false, 0, 100));
		assertEquals(QuickWithdrawPlugin.GearPhase.EQUIP,
			QuickWithdrawPlugin.chooseGearPhase(false, false, false, false, 200, 100));
		assertEquals(QuickWithdrawPlugin.GearPhase.INVENTORY,
			QuickWithdrawPlugin.chooseGearPhase(false, false, false, false, 200, 201));
		assertEquals(QuickWithdrawPlugin.GearPhase.INVENTORY,
			QuickWithdrawPlugin.chooseGearPhase(false, false, false, true, 0, 201));
	}

	@Test
	public void ringAndAmmoSlotsAreVerifiedWhenEquipmentIsAvailable()
	{
		List<Integer> gear = new java.util.ArrayList<>(java.util.Collections.nCopies(14, -1));
			gear.set(12, 10);
			gear.set(13, 20);
			Item[] equipped = new Item[14];
			assertFalse(QuickWithdrawPlugin.hasAllGearEquipped(gear, equipped, id -> id));
			equipped[12] = new Item(10, 1);
			equipped[13] = new Item(20, 1);
			assertTrue(QuickWithdrawPlugin.hasAllGearEquipped(gear, equipped, id -> id));
	}

	@Test
	public void bankSideBlankObjectsDoNotOccupyInventorySlots()
	{
		Widget[] widgets = new Widget[28];
		for (int i = 0; i < widgets.length; i++)
		{
			widgets[i] = bankSideSlot(i, ItemID.BLANKOBJECT, 1);
		}
		Item[] empty = QuickWithdrawPlugin.itemsFromBankSide(widgets);
		assertEquals(28, new QuickWithdrawPlugin.InventorySpace(empty, id -> id).freeSlots());

		widgets[5] = bankSideSlot(5, 2657, 1);
		Item[] inventory = QuickWithdrawPlugin.itemsFromBankSide(widgets);
		assertEquals(2657, inventory[5].getId());
		assertEquals(27, new QuickWithdrawPlugin.InventorySpace(inventory, id -> id).freeSlots());
	}

	private Widget bankSideSlot(int index, int itemId, int quantity)
	{
		return (Widget) java.lang.reflect.Proxy.newProxyInstance(
			Widget.class.getClassLoader(), new Class<?>[]{Widget.class}, (proxy, method, args) ->
			{
				switch (method.getName())
				{
					case "getIndex": return index;
					case "getItemId": return itemId;
					case "getItemQuantity": return quantity;
					default: throw new UnsupportedOperationException(method.getName());
				}
			});
	}

	@Test
	public void pendingGearReservesTheLastInventorySlotImmediately()
	{
		Item[] inventoryItems = new Item[28];
		for (int i = 0; i < 27; i++)
		{
			inventoryItems[i] = new Item(100 + i, 1);
		}
		QuickWithdrawPlugin.InventorySpace space = new QuickWithdrawPlugin.InventorySpace(inventoryItems, id -> id);
		assertTrue(space.canReceive(10, false));
		space.reserve(10, false, 1);
		assertEquals(0, space.freeSlots());
		assertFalse(space.canReceive(20, false));
	}

	@Test
	public void pendingStacksShareOneSlotAndExistingStacksNeedNoSpace()
	{
		Item[] inventoryItems = new Item[28];
		for (int i = 0; i < 27; i++)
		{
			inventoryItems[i] = new Item(100 + i, 1);
		}
		QuickWithdrawPlugin.InventorySpace space = new QuickWithdrawPlugin.InventorySpace(inventoryItems, id -> id);
		space.reserve(10, true, 1);
		assertTrue(space.canReceive(10, true));
		assertFalse(space.canReceive(20, true));
		space.reserve(10, true, 1);
		assertEquals(0, space.freeSlots());
	}

	@Test
	public void bulkWithdrawReservesItsExpectedSlots()
	{
		QuickWithdrawPlugin.InventorySpace space = new QuickWithdrawPlugin.InventorySpace(new Item[28], id -> id);
		assertEquals(5, QuickWithdrawPlugin.withdrawalQuantity("Withdraw-5", 100));
		assertEquals(3, QuickWithdrawPlugin.withdrawalQuantity("Withdraw-All", 3));
		assertEquals(2, QuickWithdrawPlugin.withdrawalQuantity("Withdraw-5", 2));
		space.reserve(10, false, 5);
		assertEquals(23, space.freeSlots());
	}

	@Test
	public void gearPhaseRequiresConfirmedEquipment()
	{
		assertEquals(QuickWithdrawPlugin.GearPhase.WITHDRAW, QuickWithdrawPlugin.gearPhase(false, false));
		assertEquals(QuickWithdrawPlugin.GearPhase.EQUIP, QuickWithdrawPlugin.gearPhase(false, true));
		assertEquals(QuickWithdrawPlugin.GearPhase.INVENTORY, QuickWithdrawPlugin.gearPhase(true, true));
		// Losing a piece after entering inventory must return to the gear phase.
		assertEquals(QuickWithdrawPlugin.GearPhase.WITHDRAW, QuickWithdrawPlugin.gearPhase(false, false));
	}

	@Test
	public void missingOrUnequippedGearDoesNotCountAsEquipped()
	{
		List<Integer> gear = List.of(10, 20, 30);
		Item[] equippedGear = {new Item(10, 1), new Item(-1, 0), new Item(30, 1)};
		assertFalse(QuickWithdrawPlugin.hasAllGearEquipped(gear, equippedGear, id -> id));
		assertEquals(20, QuickWithdrawPlugin.findNextMissingItemId(gear, new HashMap<>(), equippedGear, id -> id));
		assertEquals(-1, QuickWithdrawPlugin.findNextMissingItemId(gear, new HashMap<>(Map.of(20, 1)), equippedGear, id -> id));
		assertFalse(QuickWithdrawPlugin.hasAllGearEquipped(gear, equippedGear, id -> id));
		equippedGear[1] = new Item(20, 1);
		assertTrue(QuickWithdrawPlugin.hasAllGearEquipped(gear, equippedGear, id -> id));
	}

	@Test
	public void zigzagsUseFourFreeCellsInTheSelectedOrder()
	{
		Layout layout = new Layout("test");
		layout.setItemAtPos(10, 15);
		assertArrayEquals(new int[]{13, 21, 14, 22},
			QuickWithdrawPlugin.findFreeTileSlots(layout, 3, QuickWithdrawConfig.Layout.ZIGZAG_VERTICAL));
		assertArrayEquals(new int[]{13, 14, 21, 22},
			QuickWithdrawPlugin.findFreeTileSlots(layout, 3, QuickWithdrawConfig.Layout.ZIGZAG_HORIZONTAL));
		assertEquals(10, layout.getItemAtPos(15));
		assertEquals(1, QuickWithdrawPlugin.findFreeTileSlots(layout, 3, QuickWithdrawConfig.Layout.SINGLE).length);
	}

	@Test
	public void tilesStayInPlaceWhenAnotherTileIsClicked()
	{
		assertArrayEquals(new int[]{50, 20, 30, 40}, QuickWithdrawPlugin.assignItemsToTiles(
			List.of(20, 30, 40, 50, 60), new int[]{-1, 20, 30, 40}, 4));
	}

	@Test
	public void repeatedItemsCanOccupyMultipleTiles()
	{
		assertArrayEquals(new int[]{10, 10, 20, 30}, QuickWithdrawPlugin.assignItemsToTiles(
			List.of(10, 10, 20, 30), new int[]{-1, 10, 20, 30}, 4));
		assertEquals(List.of(10, 20), QuickWithdrawPlugin.findMissingItemIds(
			List.of(10, 10, 20), new HashMap<>(Map.of(10, 1)), null, id -> id));
	}

	@Test
	public void denseLayoutsUseFreeRowsWithoutOverwritingItems()
	{
		Layout layout = new Layout("test");
		for (int i = 0; i < 16; i++)
		{
			layout.setItemAtPos(i + 1, i);
		}
		assertArrayEquals(new int[]{22, 30, 23, 31},
			QuickWithdrawPlugin.findFreeTileSlots(layout, 2, QuickWithdrawConfig.Layout.ZIGZAG_VERTICAL));
		assertEquals(16, layout.getItemAtPos(15));
	}

	@Test
	public void fullInventoryOnlyAcceptsAnExistingStack()
	{
		Item[] inventoryItems = new Item[28];
		java.util.Arrays.fill(inventoryItems, new Item(10, 1));
		QuickWithdrawPlugin.InventorySpace space = new QuickWithdrawPlugin.InventorySpace(inventoryItems, id -> id);
		assertFalse(space.canReceive(10, false));
		assertFalse(space.canReceive(20, true));
		assertTrue(space.canReceive(10, true));
		inventoryItems[27] = null;
		assertTrue(new QuickWithdrawPlugin.InventorySpace(inventoryItems, id -> id).canReceive(20, false));
	}

	@Test
	public void gearMustBeInTheBagOrWornBeforeEquipping()
	{
		Item[] equippedGear = {new Item(10, 1), new Item(-1, 0)};
		Map<Integer, Integer> inventoryItems = new HashMap<>(Map.of(20, 1));
		assertEquals(30, QuickWithdrawPlugin.findNextMissingItemId(List.of(10, 20, 30), inventoryItems, equippedGear, id -> id));
	}

	@Test
	public void recognizesBankDepositButtonsAndItemActions()
	{
		assertTrue(QuickWithdrawPlugin.isDepositOption("Deposit inventory"));
		assertTrue(QuickWithdrawPlugin.isDepositOption("Deposit worn items"));
		assertTrue(QuickWithdrawPlugin.isDepositOption("Deposit-All"));
		assertFalse(QuickWithdrawPlugin.isDepositOption("Withdraw-All"));
		assertFalse(QuickWithdrawPlugin.isDepositOption(null));
	}

	@Test
	public void findingMissingItemsDoesNotChangeAvailableCounts()
	{
		Map<Integer, Integer> availableItems = new HashMap<>(Map.of(10, 2, 20, 1));
		assertEquals(10, QuickWithdrawPlugin.findNextMissingItemId(List.of(10, 10, 10, 20), availableItems, null, id -> id));
		assertEquals(Integer.valueOf(2), availableItems.get(10));
	}

	@Test
	public void gearInBagCannotAlsoCountAsInventory()
	{
		Map<Integer, Integer> availableItems = new HashMap<>(Map.of(10, 2));
		Item[] equippedGear = {new Item(-1, 0), new Item(20, 1)};
		QuickWithdrawPlugin.excludeGearFromCounts(List.of(10, 20, 10), availableItems, equippedGear, id -> id);
		assertEquals(10, QuickWithdrawPlugin.findNextMissingItemId(List.of(10), availableItems, null, id -> id));
	}

	@Test
	public void equippedGearDoesNotConsumeBagCopies()
	{
		Map<Integer, Integer> availableItems = new HashMap<>(Map.of(10, 1));
		Item[] equippedGear = {new Item(10, 1)};
		assertTrue(QuickWithdrawPlugin.hasAllGearEquipped(List.of(10), equippedGear, id -> id));
		QuickWithdrawPlugin.excludeGearFromCounts(List.of(10), availableItems, equippedGear, id -> id);
		assertEquals(-1, QuickWithdrawPlugin.findNextMissingItemId(List.of(10), availableItems, null, id -> id));
	}

	@Test
	public void picksAnEmptyVisibleSlotWithoutChangingLayout()
	{
		Layout layout = new Layout("test");
		layout.setItemAtPos(10, 7);
		int slot = QuickWithdrawPlugin.findFreeTileSlot(layout, 2);
		assertEquals(15, slot);
		assertEquals(10, layout.getItemAtPos(7));
		assertEquals(-1, layout.getItemAtPos(slot));
	}
}
