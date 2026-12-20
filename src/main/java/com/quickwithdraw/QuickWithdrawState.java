package com.quickwithdraw;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.IntUnaryOperator;

/** Tracks withdrawal progress and pending clicks across bank refreshes. */
final class QuickWithdrawState
{
	private static final int UNKNOWN_AMOUNT_RETRY_TICKS = 5;
	private static final long WITHDRAWAL_CONFIRMATION_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(3);

	enum Phase
	{
		GEAR, EQUIP_COOLDOWN, INVENTORY
	}

	private int withdrawalLockedUntilTick;
	private boolean isWaitingForTileUpdate;
	private final Set<Integer> bankItemIdsWithWithdrawAllClicks = new HashSet<>();
	private Phase currentWithdrawalPhase = Phase.GEAR;
	private long equipCooldownEndsAtNanos;
	private final Map<Integer, ExpectedWithdrawal> pendingWithdrawals = new LinkedHashMap<>();
	private boolean isWaitingForDeposit;
	private boolean hasShownInventoryFullNotice;

	boolean isWaitingForDeposit()
	{
		return isWaitingForDeposit;
	}

	void startWaitingForDeposit()
	{
		isWaitingForDeposit = true;
	}

	void finishWaitingForDeposit()
	{
		isWaitingForDeposit = false;
	}

	boolean hasShownInventoryFullNotice()
	{
		return hasShownInventoryFullNotice;
	}

	void markInventoryFullNoticeShown()
	{
		hasShownInventoryFullNotice = true;
	}

	void resetInventoryFullNotice()
	{
		hasShownInventoryFullNotice = false;
	}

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

	Set<Integer> getBankItemIdsWithWithdrawAllClicks()
	{
		return Set.copyOf(bankItemIdsWithWithdrawAllClicks);
	}

	void markWithdrawAllClicked(int bankItemId)
	{
		// The bank can report the old stack until the withdrawal arrives.
		bankItemIdsWithWithdrawAllClicks.add(bankItemId);
	}

	void recordWithdrawal(int withdrawalItemId, int withdrawalQuantity, int currentlyHeldQuantity, boolean isStackable, int freeInventorySlots)
	{
		final ExpectedWithdrawal previous = pendingWithdrawals.get(withdrawalItemId);
		if (previous != null)
		{
			previous.confirmReceivedQuantity(currentlyHeldQuantity);
		}
		final int pendingQuantity = withdrawalQuantity + (previous == null ? 0 : previous.pendingQuantity);
		final int reservedSlots = isStackable ? 1 : Math.min(pendingQuantity, freeInventorySlots);
		final ExpectedWithdrawal pending = new ExpectedWithdrawal(currentlyHeldQuantity, pendingQuantity, isStackable,
			reservedSlots, isInGearPhase());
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
			space.reserve(entry.getKey(), pending.isStackable, pending.reservedSlots);
		}
	}

	void applyOptimisticWithdrawalsToInventoryCounts(Map<Integer, Integer> inventoryCounts, Map<Integer, Integer> equipmentCounts,
		IntUnaryOperator canonicalizeItemId)
	{
		pendingWithdrawals.entrySet().removeIf(entry ->
		{
			final int withdrawalItemId = entry.getKey();
			final ExpectedWithdrawal pendingWithdrawal = entry.getValue();
			final int currentlyHeldQuantity = inventoryCounts.getOrDefault(withdrawalItemId, 0) + equipmentCounts.getOrDefault(withdrawalItemId, 0);
			pendingWithdrawal.confirmReceivedQuantity(currentlyHeldQuantity);
			if (pendingWithdrawal.pendingQuantity == 0)
			{
				return true;
			}
			if (System.nanoTime() - pendingWithdrawal.clickedAtNanos >= WITHDRAWAL_CONFIRMATION_TIMEOUT_NANOS)
			{
				resetAfterWithdrawalTimeout(withdrawalItemId, pendingWithdrawal, canonicalizeItemId);
				return true;
			}
			inventoryCounts.merge(withdrawalItemId, pendingWithdrawal.pendingQuantity, Integer::sum);
			return false;
		});
	}

	private void resetAfterWithdrawalTimeout(int withdrawalItemId, ExpectedWithdrawal pendingWithdrawal,
		IntUnaryOperator canonicalizeItemId)
	{
		if (pendingWithdrawal.isGearWithdrawal)
		{
			returnToGearPhase();
			equipCooldownEndsAtNanos = 0;
		}
		bankItemIdsWithWithdrawAllClicks.removeIf(bankItemId -> canonicalizeItemId.applyAsInt(bankItemId) == withdrawalItemId);
	}

	static final class ExpectedWithdrawal
	{
		private int previouslyHeldQuantity;
		int pendingQuantity;
		final boolean isStackable;
		int reservedSlots;
		final boolean isGearWithdrawal;
		final long clickedAtNanos = System.nanoTime();

		ExpectedWithdrawal(int previouslyHeldQuantity, int pendingQuantity, boolean isStackable,
			int reservedSlots, boolean isGearWithdrawal)
		{
			this.previouslyHeldQuantity = previouslyHeldQuantity;
			this.pendingQuantity = pendingQuantity;
			this.isStackable = isStackable;
			this.reservedSlots = reservedSlots;
			this.isGearWithdrawal = isGearWithdrawal;
		}

		void confirmReceivedQuantity(int currentlyHeldQuantity)
		{
			final int received = Math.max(0, currentlyHeldQuantity - previouslyHeldQuantity);
			pendingQuantity = Math.max(0, pendingQuantity - received);
			reservedSlots = Math.max(0, reservedSlots - received);
			previouslyHeldQuantity = currentlyHeldQuantity;
		}
	}

}
