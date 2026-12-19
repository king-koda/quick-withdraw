package com.quickwithdraw;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.IntUnaryOperator;

import com.quickwithdraw.QuickWithdrawOverlay.InventorySpace;

/** Tracks withdrawal progress and pending clicks across bank refreshes. */
final class QuickWithdrawState
{
	private static final int UNKNOWN_AMOUNT_RETRY_TICKS = 5;

	enum Phase
	{
		GEAR, EQUIP_COOLDOWN, INVENTORY
	}

	private int withdrawalLockedUntilTick;
	private boolean isWaitingForTileUpdate;
	final Set<Integer> bankItemIdsWithWithdrawAllClicks = new HashSet<>();
	private Phase currentWithdrawalPhase = Phase.GEAR;
	private long equipCooldownEndsAtNanos;
	private final Map<Integer, ExpectedWithdrawal> pendingWithdrawals = new LinkedHashMap<>();
	boolean waitingForDeposit;
	boolean capacityNoticeShown;

	boolean isInGearPhase()
	{
		return currentWithdrawalPhase == Phase.GEAR;
	}

	boolean isInInventoryPhase()
	{
		return currentWithdrawalPhase == Phase.INVENTORY;
	}

	boolean isInEquipCooldown()
	{
		return currentWithdrawalPhase == Phase.EQUIP_COOLDOWN;
	}

	Phase getWithdrawalPhase()
	{
		return currentWithdrawalPhase;
	}

	long getEquipCooldownEndsAtNanos()
	{
		return equipCooldownEndsAtNanos;
	}

	void startInventoryPhase()
	{
		currentWithdrawalPhase = Phase.INVENTORY;
	}

	void returnToGearPhase()
	{
		currentWithdrawalPhase = Phase.GEAR;
	}

	boolean isWithdrawalBlocked()
	{
		return isInEquipCooldown() || isWaitingForTileUpdate || withdrawalLockedUntilTick != 0;
	}

	void blockClicksUntilTileUpdated()
	{
		isWaitingForTileUpdate = true;
	}

	void allowClicksAfterTileUpdate()
	{
		isWaitingForTileUpdate = false;
	}

	void updateWithdrawalLock(boolean hasProgressed, int currentTick)
	{
		if (hasProgressed || currentTick >= withdrawalLockedUntilTick)
		{
			withdrawalLockedUntilTick = 0;
		}
	}

	void resetWithdrawals()
	{
		bankItemIdsWithWithdrawAllClicks.clear();
		withdrawalLockedUntilTick = 0;
		isWaitingForTileUpdate = false;
		pendingWithdrawals.clear();
		currentWithdrawalPhase = Phase.GEAR;
		equipCooldownEndsAtNanos = 0;
	}

	void startEquipCooldown(int seconds)
	{
		currentWithdrawalPhase = Phase.EQUIP_COOLDOWN;
		equipCooldownEndsAtNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
	}

	void lockUnknownAmount(int currentTick)
	{
		withdrawalLockedUntilTick = currentTick + UNKNOWN_AMOUNT_RETRY_TICKS;
	}

	void markWithdrawAllClicked(int bankItemId)
	{
		// The bank can report the old stack until the withdrawal arrives.
		bankItemIdsWithWithdrawAllClicks.add(bankItemId);
	}

	void recordWithdrawal(int withdrawalItemId, int quantity, int observed, boolean stackable, int freeSlots)
	{
		final ExpectedWithdrawal previous = pendingWithdrawals.get(withdrawalItemId);
		if (previous != null)
		{
			previous.confirm(observed);
		}
		final ExpectedWithdrawal pending = new ExpectedWithdrawal(observed, quantity + (previous == null ? 0 : previous.quantity));
		pending.stackable = stackable;
		pending.reservedSlots = stackable ? 1 : Math.min(pending.quantity, freeSlots);
		pending.gear = currentWithdrawalPhase == Phase.GEAR;
		pendingWithdrawals.put(withdrawalItemId, pending);
	}

	Set<Integer> getPendingWithdrawalItemIds()
	{
		return Set.copyOf(pendingWithdrawals.keySet());
	}

	void reserveSpaceForPendingWithdrawals(InventorySpace space)
	{
		for (Map.Entry<Integer, ExpectedWithdrawal> entry : pendingWithdrawals.entrySet())
		{
			final ExpectedWithdrawal pending = entry.getValue();
			space.reserve(entry.getKey(), pending.stackable, pending.reservedSlots);
		}
	}

	void applyOptimisticWithdrawals(Map<Integer, Integer> inventory, Map<Integer, Integer> equipment,
		IntUnaryOperator canonicalize)
	{
		pendingWithdrawals.entrySet().removeIf(entry ->
		{
			final int withdrawalItemId = entry.getKey();
			final ExpectedWithdrawal withdrawal = entry.getValue();
			final int observed = inventory.getOrDefault(withdrawalItemId, 0) + equipment.getOrDefault(withdrawalItemId, 0);
			withdrawal.confirm(observed);
			if (withdrawal.quantity == 0)
			{
				return true;
			}
			if (System.nanoTime() - withdrawal.clickedAt >= TimeUnit.SECONDS.toNanos(3))
			{
				if (withdrawal.gear)
				{
					returnToGearPhase();
					equipCooldownEndsAtNanos = 0;
				}
				bankItemIdsWithWithdrawAllClicks.removeIf(bankId -> canonicalize.applyAsInt(bankId) == withdrawalItemId);
				return true;
			}
			inventory.merge(withdrawalItemId, withdrawal.quantity, Integer::sum);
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

}
