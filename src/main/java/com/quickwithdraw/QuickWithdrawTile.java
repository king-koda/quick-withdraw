package com.quickwithdraw;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.util.concurrent.TimeUnit;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.game.ItemManager;
import net.runelite.client.plugins.banktags.BankTagsPlugin;
import net.runelite.client.plugins.banktags.tabs.Layout;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.tooltip.Tooltip;
import net.runelite.client.ui.overlay.tooltip.TooltipManager;

/** Positions and draws the Quick Withdraw bank tile. */
final class QuickWithdrawTile
{
	private static final int COLUMNS = BankTagsPlugin.BANK_ITEMS_PER_ROW;
	static final int STEP_Y = BankTagsPlugin.BANK_ITEM_HEIGHT + BankTagsPlugin.BANK_ITEM_Y_PADDING;
	private static final Color BORDER = new Color(136, 220, 115);
	private static final Color SHORTFALL_BORDER = new Color(240, 113, 100);
	private static final Color COOLDOWN_COLOR = new Color(255, 200, 107);

	private final Client client;
	private final ItemManager itemManager;
	private final TooltipManager tooltipManager;

	QuickWithdrawTile(Client client, ItemManager itemManager, TooltipManager tooltipManager)
	{
		this.client = client;
		this.itemManager = itemManager;
		this.tooltipManager = tooltipManager;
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

	Rectangle bounds(int quickWithdrawSlot)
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

	void drawCooldown(Graphics2D graphics, Rectangle cell, long equipCooldownEndsAtNanos, boolean wornUnavailable)
	{
		graphics.setColor(new Color(45, 37, 28));
		graphics.fillRect(cell.x, cell.y, cell.width, cell.height);
		graphics.setColor(COOLDOWN_COLOR);
		graphics.drawRect(cell.x, cell.y, cell.width - 1, cell.height - 1);
		graphics.setFont(FontManager.getRunescapeSmallFont());
		drawShadowedString(graphics, "Equip Gear!", cell.x + 5, cell.y + 12);
		final long seconds = cooldownSecondsRemaining(equipCooldownEndsAtNanos, System.nanoTime());
		final String status = seconds > 0 ? seconds + "s"
			: wornUnavailable ? "No data" : "Waiting";
		drawShadowedString(graphics, status, cell.x + 5, cell.y + 25);
	}

	private static void drawShadowedString(Graphics2D graphics, String text, int x, int y)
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

	void drawTooltip(Rectangle cell, int displayedRequestedId, int displayedItemId, int displayedItemBankQuantity)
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
	}

	void drawFull(Graphics2D graphics, Rectangle cell)
	{
		graphics.setColor(new Color(45, 37, 28));
		graphics.fillRect(cell.x, cell.y, cell.width, cell.height);
		graphics.setColor(SHORTFALL_BORDER);
		graphics.drawRect(cell.x, cell.y, cell.width - 1, cell.height - 1);
		graphics.setFont(FontManager.getRunescapeSmallFont());
		drawShadowedString(graphics, "Full", cell.x + 5, cell.y + 19);
	}

	void drawItem(Graphics2D graphics, Rectangle cell, int displayedItemId, int unequippedGearId,
		boolean shortfall, boolean blocked, boolean isMismatchedPotionDosage,
		boolean isDisplayingVariant, boolean isDisplayingDifferentDose)
	{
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
}
