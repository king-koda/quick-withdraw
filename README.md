# Quick Withdraw

Quick Withdraw adds clickable tiles to the bank layout for your active **Inventory Setups** setup. It guides you through withdrawing equipment and inventory items while you stay in the bank. It uses the existing setup and has no separate sidebar or setup editor.

## Getting started

1. Enable **Inventory Setups**, **Bank Tags**, and **Quick Withdraw** in RuneLite.
2. In Inventory Setups, enable bank filtering and layouts for the setup you want to use.
3. Open the bank and select your setup in Inventory Setups.
4. Click the bordered Quick Withdraw tile in the bank using your normal bank withdrawal option.

Quick Withdraw guides you through equipment first. Once the required gear is equipped, or the fallback cooldown ends when equipment data is unavailable, it switches to inventory items. If your bag is full, the tile shows **Full** until you make room. The plugin reserves space for pending clicks so you can click ahead without waiting for the bag to update.

## Tile layouts

In **Quick Withdraw → Tile layout**, choose one of the following.

- **Single tile** (default) shows one item at a time.
- **Zigzag vertical** shows up to four items, ordered down then across.

  ```text
  1 3
  2 4
  ```

- **Zigzag horizontal** shows up to four items, ordered across then down.

  ```text
  1 2
  3 4
  ```

Other tiles stay in place as you click. Quick Withdraw restores the original bank layout when the guide finishes or closes. Your saved setup is unchanged.

## Things to know

- A red tile means the exact item could not be found in the bank.
- Inventory Setups shares item IDs by slot through its plugin API. Saved stack quantities and fuzzy matches are not available to Quick Withdraw, and additional filtered items are not included. Choose the appropriate withdrawal amount for stacks yourself.
- **Withdraw-X** asks for an amount after the click, so Quick Withdraw cannot reserve that amount in advance.
- Quick Withdraw checks the equipment container when available. If it is unavailable, the guide uses the equip cooldown before continuing. In that case, it cannot confirm which slots were equipped.

## Troubleshooting

If no tile appears, check that Inventory Setups and Bank Tags are enabled, then reopen the bank and select a setup with filtering and layouts enabled. Quick Withdraw requires an Inventory Setups version that supports the `inventory-setups` plugin messages.

For a persistent issue, enable **Quick Withdraw → Enable debug logging**, reproduce it, and include the lines beginning with `Quick Withdraw debug:` in your report. These lines include item IDs and quantities. Turn logging off again when finished.

## Local development

With Java 11, run `./gradlew test` for the tests or `./gradlew runClient` to launch the development client. Enable Inventory Setups in that client to test the integration.
