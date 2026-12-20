# Quick Withdraw

Quick Withdraw adds a clickable tile to the bank layout for your active **Inventory Setups** setup. It guides you through withdrawing equipment and inventory items while you stay in the bank. It uses the existing setup and has no separate sidebar or setup editor.

# Example Usage

<img width="1070" height="668" alt="Dec-19-2026 02-47-34" src="https://github.com/user-attachments/assets/fdbffdb6-f1e1-4cae-a834-a61cb2fc2329" />
<img width="1070" height="668" alt="Dec-19-2026 02-47-11" src="https://github.com/user-attachments/assets/4714daf5-7bef-4c19-a82a-f655a17e7ae4" />

## Getting started

1. Enable **Inventory Setups**, **Bank Tags**, and **Quick Withdraw** in RuneLite.
2. In Inventory Setups, enable bank filtering and layouts for the setup you want to use.
3. Open the bank and select your setup in Inventory Setups.
4. Click the bordered Quick Withdraw tile in the bank using your normal bank withdrawal option.

Quick Withdraw guides you through equipment first. Once the required gear is confirmed equipped, it switches to inventory items. The countdown is a reminder and never confirms equipment on its own. If your bag is full, the tile shows **Full** until you make room. The plugin reserves space for pending clicks so you can click ahead without waiting for the bag to update.

## Things to know

- A red tile means the exact item could not be found in the bank.
- Inventory Setups shares item IDs by slot through its plugin API. Saved stack quantities and fuzzy matches are not available to Quick Withdraw, and additional filtered items are not included. Choose the appropriate withdrawal amount for stacks yourself.
- **Withdraw-X** asks for an amount after the click, so Quick Withdraw cannot reserve that amount in advance.
- Quick Withdraw checks the equipment container or the latest equipment update. If neither is available, it waits for equipment data rather than advancing. Reopen the equipment tab and bank if the tile shows No data.

## Troubleshooting

If no tile appears, check that Inventory Setups and Bank Tags are enabled, then reopen the bank and select a setup with filtering and layouts enabled. Quick Withdraw requires an Inventory Setups version that supports the `inventory-setups` plugin messages.

For a persistent issue, enable **Quick Withdraw → Enable debug logging**, reproduce it, and include the lines beginning with `Quick Withdraw debug:` in your report. These lines include item IDs and quantities. Turn logging off again when finished.

## Local development

With Java 11, run `./gradlew test` for the tests or `./gradlew runClient` to launch the development client. Enable Inventory Setups in that client to test the integration.

## Item variants

**Allow automatic variants** is enabled by default for new configurations. Quick Withdraw prefers the exact item after RuneLite canonicalization. If unavailable, it tries RuneLite item variations, then a unique exact-name match. The tile labels variants so you can inspect them before clicking.

By default, lower-dose potions are never substituted for the requested dose. If only a different dose is available, the tile shows **Dose mismatch** and a game message identifies the required and available potions. Decant the potion or obtain the required dose to continue. Enable **Allow different potion doses** to select the closest available dose of the same potion. Prefers higher doses. This setting works independently of automatic variants. Turn off **Quick Withdraw → Allow automatic variants** to require exact items for the entire flow. Other variations can have different charges. Existing configurations retain their saved setting. Name matches are skipped when multiple distinct available IDs share that name.

### Custom variants

In **Quick Withdraw → Custom item variants**, enter one `requested ID,variant ID` pair per line. For example, to allow four-dose Sanfew serum when four-dose Relicym's balm is requested, enter:

```text
4842,10925
```

For both directions, add `10925,4842` on the next line. Add a reverse pair if you also want Sanfew serum requests to accept the balm. Multiple variants for the same ID are supported and tried in list order. Exact items take priority. Explicit pairs can allow lower doses or different effects, so only add substitutes you intend to use. Turn off **Allow automatic variants** to disable automatic substitutions while keeping your custom exceptions. Clear the custom list as well to require exact items.
