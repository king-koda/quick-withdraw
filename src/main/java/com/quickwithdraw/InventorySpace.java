package com.quickwithdraw;

import java.util.HashSet;
import java.util.Set;
import java.util.function.IntUnaryOperator;
import net.runelite.api.Item;

final class InventorySpace
{
	private int remainingInventorySlots = 28;
	private final Set<Integer> occupiedItemIds = new HashSet<>();

	InventorySpace(Item[] inventoryItems, IntUnaryOperator canonicalizeItemId)
	{
		if (inventoryItems == null)
		{
			remainingInventorySlots = 0;
			return;
		}
		for (Item item : inventoryItems)
		{
			if (item != null && item.getId() > 0 && item.getQuantity() > 0)
			{
				remainingInventorySlots--;
				occupiedItemIds.add(canonicalizeItemId.applyAsInt(item.getId()));
			}
		}
	}

	int getFreeInventorySlots()
	{
		return Math.max(0, remainingInventorySlots);
	}

	boolean canReceive(int itemId, boolean isStackable)
	{
		return remainingInventorySlots > 0 || isStackable && occupiedItemIds.contains(itemId);
	}

	void reserve(int itemId, boolean isStackable, int quantityToReserve)
	{
		if (quantityToReserve <= 0)
		{
			return;
		}
		if (!isStackable)
		{
			remainingInventorySlots -= quantityToReserve;
			return;
		}
		if (occupiedItemIds.add(itemId))
		{
			remainingInventorySlots--;
		}
	}
}
