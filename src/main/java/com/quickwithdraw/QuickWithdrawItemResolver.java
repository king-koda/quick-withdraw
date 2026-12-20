package com.quickwithdraw;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.function.IntUnaryOperator;
import net.runelite.api.Item;
import net.runelite.api.ItemComposition;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemVariationMapping;

/** Resolves requested items against available IDs using the configured variant rules. */
final class QuickWithdrawItemResolver
{
	private final Map<Integer, List<Integer>> customVariants;
	private final Map<MatchCacheKey, QuickWithdrawItem.MatchCache> matchCaches = new HashMap<>();

	QuickWithdrawItemResolver(String customVariantsConfigValue, IntUnaryOperator canonicalize)
	{
		this.customVariants = parseCanonicalCustomVariants(customVariantsConfigValue, canonicalize);
	}

	int resolveItemId(int requestedItemId, Set<Integer> candidateItemIds, boolean shouldAllowVariants,
		IntUnaryOperator variation, IntFunction<String> getItemName, boolean allowDifferentDoses)
	{
		return resolveItemId(requestedItemId, candidateItemIds, shouldAllowVariants, variation, getItemName,
			customVariants.getOrDefault(requestedItemId, List.of()), allowDifferentDoses);
	}

	void clearCachedMatches()
	{
		matchCaches.clear();
	}

	private static final class MatchCacheKey
	{
		private final int requestedItemId;
		private final boolean shouldAllowVariants;
		private final boolean allowDifferentDoses;

		private MatchCacheKey(int requestedItemId, boolean shouldAllowVariants, boolean allowDifferentDoses)
		{
			this.requestedItemId = requestedItemId;
			this.shouldAllowVariants = shouldAllowVariants;
			this.allowDifferentDoses = allowDifferentDoses;
		}

		@Override
		public boolean equals(Object other)
		{
			if (!(other instanceof MatchCacheKey))
			{
				return false;
			}
			final MatchCacheKey key = (MatchCacheKey) other;
			return requestedItemId == key.requestedItemId && shouldAllowVariants == key.shouldAllowVariants
				&& allowDifferentDoses == key.allowDifferentDoses;
		}

		@Override
		public int hashCode()
		{
			return Objects.hash(requestedItemId, shouldAllowVariants, allowDifferentDoses);
		}
	}

	private QuickWithdrawItem.MatchCache getMatchCache(int requestedItemId, boolean shouldAllowVariants, boolean allowDifferentDoses)
	{
		return matchCaches.computeIfAbsent(new MatchCacheKey(requestedItemId, shouldAllowVariants, allowDifferentDoses),
			key -> new QuickWithdrawItem.MatchCache());
	}

	void resolveSetupItems(Item[] bankItems, Map<Integer, Integer> inventory, Map<Integer, Integer> equipment,
		List<QuickWithdrawItem> setupEquipment, List<QuickWithdrawItem> setupInventory,
		Set<Integer> bankItemIdsWithWithdrawAllClicks, ItemManager itemManager, boolean allowDifferentDoses)
	{
		final Set<Integer> available = new LinkedHashSet<>();
		for (Map<Integer, Integer> held : List.of(equipment, inventory))
		{
			held.forEach((heldItemId, quantity) -> { if (quantity > 0) available.add(heldItemId); });
		}
		final Set<Integer> availableBankItemIds = new HashSet<>();
		for (Item item : bankItems)
		{
			if (item == null || item.getId() <= 0 || item.getQuantity() <= 0
				|| itemManager.getItemComposition(item.getId()).getPlaceholderTemplateId() != -1)
			{
				continue;
			}
			final int canonicalItemId = itemManager.canonicalize(item.getId());
			available.add(canonicalItemId);
			if (!bankItemIdsWithWithdrawAllClicks.contains(item.getId()))
			{
				availableBankItemIds.add(canonicalItemId);
			}
		}
		final Map<Integer, String> itemNamesById = new HashMap<>();
		for (List<QuickWithdrawItem> items : List.of(setupEquipment, setupInventory))
		{
			for (QuickWithdrawItem requestedItem : items)
			{
				if (requestedItem.getId() <= 0)
				{
					continue;
				}
				final IntFunction<String> getItemName = itemId -> itemNamesById.computeIfAbsent(itemId,
					key -> itemManager.getItemComposition(key).getName());
				final QuickWithdrawItem.MatchCache cache = getMatchCache(requestedItem.getId(), requestedItem.isFuzzy(), allowDifferentDoses);
				requestedItem.useMatchCache(cache);
				cache.matchingItemIds = findMatchingItemIds(requestedItem.getId(), available, requestedItem.isFuzzy(),
					ItemVariationMapping::map, getItemName, allowDifferentDoses);
				final Set<Integer> matchingBankItemIds = new HashSet<>(cache.matchingItemIds);
				matchingBankItemIds.retainAll(availableBankItemIds);
				if (!matchingBankItemIds.equals(cache.matchingBankItemIds))
				{
					cache.preferredCandidateId = resolveItemId(requestedItem.getId(), availableBankItemIds, requestedItem.isFuzzy(),
						ItemVariationMapping::map, getItemName, allowDifferentDoses);
					cache.matchingBankItemIds = matchingBankItemIds;
				}
			}
		}
	}

	CurrentItemToWithdraw findNextItemToWithdraw(List<QuickWithdrawItem> requestedItems,
		Map<Integer, Integer> inventory, Map<Integer, Integer> equippedGear, Item[] bankItems,
		Set<Integer> bankItemIdsWithWithdrawAllClicks, ItemManager itemManager)
	{
		for (QuickWithdrawItem requestedItem : requestedItems)
		{
			final int itemQuantityStillMissing = countMissingQuantity(requestedItem, inventory, equippedGear);
			if (itemQuantityStillMissing == 0)
			{
				continue;
			}
			final int requestedId = requestedItem.getId();
			CurrentItemToWithdraw fuzzyMatch = null;
			for (Item bankItem : bankItems)
			{
				if (bankItem == null || bankItem.getId() <= 0 || bankItem.getQuantity() <= 0
					|| bankItemIdsWithWithdrawAllClicks.contains(bankItem.getId()))
				{
					continue;
				}
				final int bankItemId = itemManager.canonicalize(bankItem.getId());
				if (requestedItem.matches(bankItemId))
				{
					final ItemComposition composition = itemManager.getItemComposition(bankItem.getId());
					if (composition.getPlaceholderTemplateId() == -1)
					{
						if (bankItemId == requestedId)
						{
							return new CurrentItemToWithdraw(requestedId, bankItem, itemQuantityStillMissing, false, false, false, "");
						}
						if (bankItemId == requestedItem.getPreferredCandidateId() || fuzzyMatch == null)
						{
							fuzzyMatch = new CurrentItemToWithdraw(requestedId, bankItem, itemQuantityStillMissing, true, false, false, "");
						}
					}
				}
			}
			if (fuzzyMatch != null)
			{
				final int chosenId = itemManager.canonicalize(fuzzyMatch.bankItem.getId());
				if (isDifferentPotionDosage(requestedId, chosenId, itemId -> itemManager.getItemComposition(itemId).getName()))
				{
					final String warning = "Using " + itemManager.getItemComposition(chosenId).getName()
						+ " instead of " + itemManager.getItemComposition(requestedId).getName() + ".";
					return new CurrentItemToWithdraw(requestedId, fuzzyMatch.bankItem, itemQuantityStillMissing, true, true, false, warning);
				}
				return fuzzyMatch;
			}
			for (int bankItemId : bankItemIdsWithWithdrawAllClicks)
			{
				if (requestedItem.matches(itemManager.canonicalize(bankItemId)))
				{
					return new CurrentItemToWithdraw(requestedId, new Item(bankItemId, 0), itemQuantityStillMissing, false, false, false, "");
				}
			}
			for (Item bankItem : bankItems)
			{
				if (bankItem != null && bankItem.getId() > 0 && bankItem.getQuantity() > 0
					&& !bankItemIdsWithWithdrawAllClicks.contains(bankItem.getId())
					&& isDifferentPotionDosage(requestedId, bankItem.getId(), itemId -> itemManager.getItemComposition(itemId).getName()))
				{
					final String warning = "Required " + itemManager.getItemComposition(requestedId).getName()
						+ "; available " + itemManager.getItemComposition(bankItem.getId()).getName()
						+ ". Enable Allow different potion doses, decant, or obtain the required dose.";
					return new CurrentItemToWithdraw(requestedId, new Item(requestedId, 0), itemQuantityStillMissing, false, false, true, warning);
				}
			}
			final String warning = "Missing " + itemManager.getItemComposition(requestedId).getName()
				+ ". Check the bank or potion storage.";
			return new CurrentItemToWithdraw(requestedId, new Item(requestedId, 0), itemQuantityStillMissing, false, false, false, warning);
		}
		return null;
	}

	static final class CurrentItemToWithdraw
	{
		final int requestedItemId;
		final Item bankItem;
		final int quantityNeeded;
		final boolean isVariant;
		final boolean isDifferentDose;
		final boolean isMismatchedDose;
		final String warning;

		CurrentItemToWithdraw(int requestedItemId, Item bankItem, int quantityNeeded, boolean isVariant,
			boolean isDifferentDose, boolean isMismatchedDose, String warning)
		{
			this.requestedItemId = requestedItemId;
			this.bankItem = bankItem;
			this.quantityNeeded = quantityNeeded;
			this.isVariant = isVariant;
			this.isDifferentDose = isDifferentDose;
			this.isMismatchedDose = isMismatchedDose;
			this.warning = warning;
		}
	}

	static int countMissingQuantity(QuickWithdrawItem requestedItem, Map<Integer, Integer> inventory,
									 Map<Integer, Integer> equippedGear)
	{
		if (requestedItem.getId() <= 0)
		{
			return 0;
		}
		int remainingNeededItemQuantity = Math.max(1, requestedItem.getQuantity());
		if (equippedGear != null)
		{
			remainingNeededItemQuantity = subtractHeldQuantityFromNeeded(equippedGear, requestedItem, remainingNeededItemQuantity);
		}
		return subtractHeldQuantityFromNeeded(inventory, requestedItem, remainingNeededItemQuantity);
	}

	private static int subtractHeldQuantityFromNeeded(Map<Integer, Integer> heldQuantities, QuickWithdrawItem requestedItem, int itemQuantityNeeded)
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
				final boolean exact = requestedItem.getId() == heldItem.getKey();
				if ((pass == 0 ? exact : !exact) && requestedItem.matches(heldItem.getKey()))
				{
					final int quantityReserved = Math.min(itemQuantityNeeded, heldItem.getValue());
					itemQuantityNeeded -= quantityReserved;
					heldItem.setValue(heldItem.getValue() - quantityReserved);
				}
			}
		}
		return itemQuantityNeeded;
	}


	private static Map<Integer, List<Integer>> parseCanonicalCustomVariants(String customVariantsConfigValue, IntUnaryOperator canonicalize)
	{
		final Map<Integer, List<Integer>> customVariants = new LinkedHashMap<>();
		parseCustomVariants(customVariantsConfigValue).forEach((requested, variants) -> {
			final List<Integer> customVariantCanonicalIds = customVariants.computeIfAbsent(canonicalize.applyAsInt(requested),
				key -> new ArrayList<>());
			for (int variant : variants)
			{
				customVariantCanonicalIds.add(canonicalize.applyAsInt(variant));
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

	Set<Integer> findMatchingItemIds(int requestedItemId, Set<Integer> candidateItemIds,
		boolean shouldAllowVariants, IntUnaryOperator variation, IntFunction<String> getItemName,
		boolean allowDifferentDoses)
	{
		final QuickWithdrawItem.MatchCache cache = getMatchCache(requestedItemId, shouldAllowVariants, allowDifferentDoses);
		final Set<Integer> matchingItemIds = new HashSet<>();
		for (int candidateId : candidateItemIds)
		{
			// Variant rules are stable until the resolver is reloaded. Only evaluate new IDs.
			final boolean matches = cache.matchesByCandidateId.computeIfAbsent(candidateId,
				candidateIdForLookup -> resolveItemId(requestedItemId, Set.of(candidateIdForLookup), shouldAllowVariants,
					variation, getItemName, allowDifferentDoses) == candidateIdForLookup);
			if (matches)
			{
				matchingItemIds.add(candidateId);
			}
		}
		return matchingItemIds;
	}

	static int resolveItemId(int requestedItemId, Set<Integer> candidateItemIds, boolean shouldAllowVariants,
		IntUnaryOperator variation, IntFunction<String> getItemName)
	{
		return resolveItemId(requestedItemId, candidateItemIds, shouldAllowVariants, variation, getItemName, List.of());
	}

	static int resolveItemId(int requestedItemId, Set<Integer> candidateItemIds, boolean shouldAllowVariants,
		IntUnaryOperator variation, IntFunction<String> getItemName, List<Integer> customVariantIds)
	{
		return resolveItemId(requestedItemId, candidateItemIds, shouldAllowVariants, variation, getItemName, customVariantIds, false);
	}

	static int resolveItemId(int requestedItemId, Set<Integer> candidateItemIds, boolean shouldAllowVariants,
		IntUnaryOperator variation, IntFunction<String> getItemName, List<Integer> customVariantIds,
		boolean allowDifferentDoses)
	{
		if (candidateItemIds.contains(requestedItemId))
		{
			return requestedItemId;
		}
		// Configured variants take precedence over automatic matching and dose restrictions.
		for (int customVariantId : customVariantIds)
		{
			if (candidateItemIds.contains(customVariantId))
			{
				return customVariantId;
			}
		}
		// If the exact item and custom substitutes are unavailable, try another dose of
		// the same potion when enabled. Otherwise, look for an eligible RuneLite variant.
		if (!allowDifferentDoses && !shouldAllowVariants)
		{
			return requestedItemId;
		}
		final String requestedItemName = getItemName.apply(requestedItemId);
		final int requestedDose = getNumberOfDoses(requestedItemName);
		final boolean isPotion = requestedDose > 0;
		if (isPotion && allowDifferentDoses)
		{
			int closest = -1;
			int distance = Integer.MAX_VALUE;
			int closestDose = -1;
			for (int candidateItemId : candidateItemIds)
			{
				final String candidateName = getItemName.apply(candidateItemId);
				final int candidateDose = getNumberOfDoses(candidateName);
				if (candidateDose <= 0 || !potionNameWithoutDose(requestedItemName).equalsIgnoreCase(
					potionNameWithoutDose(candidateName)))
				{
					continue;
				}
				final int dosageDifference = Math.abs(requestedDose - candidateDose);
				if (dosageDifference < distance || dosageDifference == distance && candidateDose > closestDose
					|| dosageDifference == distance && candidateDose == closestDose && candidateItemId < closest)
				{
					closest = candidateItemId;
					distance = dosageDifference;
					closestDose = candidateDose;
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
		final int bestMatchingVariantId = isPotion
			? findBestPotionVariantId(requestedItemId, requestedItemName, requestedDose, candidateItemIds, variation, getItemName)
			: findAutomaticVariantId(requestedItemId, candidateItemIds, variation);
		if (bestMatchingVariantId != -1)
		{
			return bestMatchingVariantId;
		}
		if (requestedItemName == null || requestedItemName.isBlank() || "null".equalsIgnoreCase(requestedItemName))
		{
			return requestedItemId;
		}
		int match = -1;
		for (int candidateItemId : candidateItemIds)
		{
			if (requestedItemName.trim().equalsIgnoreCase(getItemName.apply(candidateItemId) == null ? "" : getItemName.apply(candidateItemId).trim()))
			{
				if (match != -1 && match != candidateItemId) return requestedItemId;
				match = candidateItemId;
			}
		}
		return match == -1 ? requestedItemId : match;
	}

	private static int findAutomaticVariantId(int requestedItemId, Set<Integer> candidateItemIds, IntUnaryOperator variation)
	{
		int bestMatchingItemId = -1;
		for (int candidateId : candidateItemIds)
		{
			if (variation.applyAsInt(candidateId) == variation.applyAsInt(requestedItemId)
				&& (bestMatchingItemId == -1 || candidateId < bestMatchingItemId))
			{
				bestMatchingItemId = candidateId;
			}
		}
		return bestMatchingItemId;
	}

	private static int findBestPotionVariantId(int requestedItemId, String requestedName, int requestedDose,
		Set<Integer> candidateItemIds, IntUnaryOperator variation, IntFunction<String> getItemName)
	{
		int bestMatchingItemId = -1;
		int lowestMatchingDose = Integer.MAX_VALUE;
		for (int candidateId : candidateItemIds)
		{
			if (variation.applyAsInt(candidateId) != variation.applyAsInt(requestedItemId))
			{
				continue;
			}
			final int candidateDose = getEligiblePotionVariantDose(requestedName, requestedDose, getItemName.apply(candidateId));
			if (candidateDose < 0)
			{
				continue;
			}
			if (candidateDose < lowestMatchingDose || candidateDose == lowestMatchingDose && candidateId < bestMatchingItemId)
			{
				bestMatchingItemId = candidateId;
				lowestMatchingDose = candidateDose;
			}
		}
		return bestMatchingItemId;
	}

	// A negative dose means the potion variant is not eligible.
	private static int getEligiblePotionVariantDose(String requestedName, int requestedDose, String candidateName)
	{
		final int candidateDose = getNumberOfDoses(candidateName);
		// Same-name dose changes require the dose setting or a configured variant.
		if (candidateDose > 0 && requestedDose != candidateDose
			&& potionNameWithoutDose(requestedName).equalsIgnoreCase(potionNameWithoutDose(candidateName)))
		{
			return -1;
		}
		return candidateDose < requestedDose ? -1 : candidateDose;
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

	static boolean isDifferentPotionDosage(int requiredId, int availableId, IntFunction<String> getItemName)
	{
		if (requiredId == availableId)
		{
			return false;
		}

		final String requiredName = getItemName.apply(requiredId);
		final String availableName = getItemName.apply(availableId);
		final int requiredDose = getNumberOfDoses(requiredName);
		final int availableDose = getNumberOfDoses(availableName);
		return requiredDose > 0 && availableDose > 0 && requiredDose != availableDose
			&& potionNameWithoutDose(requiredName).equalsIgnoreCase(potionNameWithoutDose(availableName));
	}
}
