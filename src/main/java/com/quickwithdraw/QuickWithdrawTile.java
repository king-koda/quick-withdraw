package com.quickwithdraw;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import javax.inject.Inject;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.game.ItemManager;
import net.runelite.client.plugins.banktags.BankTagsPlugin;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;

final class QuickWithdrawTile extends Overlay
{
	private final Client client;
	private final ItemManager itemManager;
	private QuickWithdrawPlugin plugin;

	@Inject
	QuickWithdrawTile(Client client, ItemManager items)
	{
		this.client = client;
		this.itemManager = items;
		setPosition(OverlayPosition.DYNAMIC);
		setLayer(OverlayLayer.ABOVE_WIDGETS);
	}

	void attach(QuickWithdrawPlugin plugin)
	{
		this.plugin = plugin;
	}

	private Rectangle getTileBounds(int index)
	{
		if (plugin == null)
		{
			return null;
		}
		final int slot = plugin.tileSlot(index);
		final Widget bank = client.getWidget(InterfaceID.Bankmain.ITEMS);
		if (slot < 0 || bank == null || bank.isHidden())
		{
			return null;
		}
		final Rectangle area = bank.getBounds();
		final int x = area.x + BankTagsPlugin.BANK_ITEM_START_X + slot % BankTagsPlugin.BANK_ITEMS_PER_ROW
			* (BankTagsPlugin.BANK_ITEM_WIDTH + BankTagsPlugin.BANK_ITEM_X_PADDING);
		final int y = area.y + BankTagsPlugin.BANK_ITEM_START_Y + slot / BankTagsPlugin.BANK_ITEMS_PER_ROW
			* (BankTagsPlugin.BANK_ITEM_HEIGHT + BankTagsPlugin.BANK_ITEM_Y_PADDING) - bank.getScrollY();
		final Rectangle tileBounds = new Rectangle(x, y, BankTagsPlugin.BANK_ITEM_WIDTH, BankTagsPlugin.BANK_ITEM_HEIGHT);
		return area.contains(tileBounds) ? tileBounds : null;
	}

	int tileAt(Widget widget)
	{
		if (widget == null || plugin == null || widget.getBounds() == null)
		{
			return -1;
		}
		for (int i = 0; i < plugin.tileCount(); i++)
		{
			final Rectangle tileBounds = getTileBounds(i);
			if (tileBounds != null && tileBounds.contains(widget.getBounds().getCenterX(), widget.getBounds().getCenterY()))
			{
				return i;
			}
		}
		return -1;
	}

	@Override
	public Dimension render(Graphics2D graphics)
	{
		if (plugin == null)
		{
			return null;
		}
		for (int i = 0; i < plugin.tileCount(); i++)
		{
			final Rectangle tileBounds = getTileBounds(i);
			if (tileBounds == null)
			{
				continue;
			}
			if (i == 0 && (plugin.waitingForWithdrawals() || plugin.waitingForGearToBeEquipped()))
			{
				graphics.setColor(new Color(45, 37, 28));
				graphics.fillRect(tileBounds.x, tileBounds.y, tileBounds.width, tileBounds.height);
				graphics.setColor(new Color(255, 200, 107));
				graphics.drawRect(tileBounds.x, tileBounds.y, tileBounds.width - 1, tileBounds.height - 1);
				graphics.setFont(FontManager.getRunescapeSmallFont());
				if (plugin.waitingForWithdrawals())
				{
					graphics.drawString("Wait", tileBounds.x + 5, tileBounds.y + 19);
				}
				else
				{
					final long seconds = plugin.equipCooldownSecondsRemaining();
					graphics.drawString("Equip", tileBounds.x + 3, tileBounds.y + (seconds > 0 ? 12 : 19));
					if (seconds > 0)
					{
						graphics.drawString(seconds + "s", tileBounds.x + 11, tileBounds.y + 25);
					}
				}
			}
			else if (plugin.slotBlocked(i))
			{
				graphics.setColor(new Color(45, 37, 28));
				graphics.fillRect(tileBounds.x, tileBounds.y, tileBounds.width, tileBounds.height);
				graphics.setColor(new Color(240, 113, 100));
				graphics.drawRect(tileBounds.x, tileBounds.y, tileBounds.width - 1, tileBounds.height - 1);
				graphics.setFont(FontManager.getRunescapeSmallFont());
				graphics.drawString("Full", tileBounds.x + 5, tileBounds.y + 19);
			}
			else if (plugin.tileItem(i) > 0)
			{
				final boolean missing = !plugin.hasBankItem(i);
				if (missing)
				{
					graphics.setColor(new Color(45, 37, 28));
					graphics.fillRect(tileBounds.x, tileBounds.y, tileBounds.width, tileBounds.height);
					graphics.drawImage(itemManager.getImage(plugin.tileItem(i)), tileBounds.x, tileBounds.y, null);
				}
				graphics.setColor(missing ? new Color(240, 113, 100) : new Color(136, 220, 115));
				graphics.drawRect(tileBounds.x, tileBounds.y, tileBounds.width - 1, tileBounds.height - 1);
			}
		}
		return null;
	}
}
