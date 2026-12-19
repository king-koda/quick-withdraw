package com.quickwithdraw;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import net.runelite.client.game.ItemVariationMapping;

final class QuickWithdrawItem
{
	private final int requestedItemId;
	private final boolean fuzzy;
	private MatchCache matchCache;

	// Shared by items with the same requested ID and matching settings.
	static final class MatchCache
	{
		final Map<Integer, Boolean> matchesByCandidateId = new HashMap<>();
		Set<Integer> matchingItemIds;
		Set<Integer> matchingBankItemIds;
		int preferredCandidateId = -1;
	}

	QuickWithdrawItem(int requestedItemId, boolean fuzzy)
	{
		this.requestedItemId = requestedItemId;
		this.fuzzy = fuzzy;
	}

	boolean matches(int candidateItemId)
	{
		if (requestedItemId == candidateItemId)
		{
			return true;
		}
		final Set<Integer> matchingItemIds = getMatchingItemIds();
		if (matchingItemIds != null)
		{
			return matchingItemIds.contains(candidateItemId);
		}
		return fuzzy && candidateItemId > 0
			&& ItemVariationMapping.map(requestedItemId) == ItemVariationMapping.map(candidateItemId);
	}

	void useMatchCache(MatchCache matchCache) { this.matchCache = matchCache; }
	Set<Integer> getMatchingItemIds() { return matchCache == null ? null : matchCache.matchingItemIds; }
	int getPreferredCandidateId() { return matchCache == null ? -1 : matchCache.preferredCandidateId; }
	boolean isFuzzy() { return fuzzy; }
	int getId() { return requestedItemId; }
	int getQuantity() { return 1; }
}
