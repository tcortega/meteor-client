# Domain invariants

## I1: Luck belongs to one item in one equipment slot

Luck Marker must use the current stack's luck modifiers for its equipment slot, not tooltip text or the player's total.
A rod with 1.5 luck in either hand must show 1.5, not 3.

## I2: Points and percentages are different units

Luck Marker must add each distinct additive modifier once and keep multipliers separate.
A helmet with one point and a 5% multiplier must show both, not 6 or 1.05.

## I3: Only nonzero bonuses and penalties get a marker

Luck Marker must keep negative signs and leave items without luck unmarked.
A rod with only Luck of the Sea must not get a number.

## I4: Personal Lootr marks

Loot ESP must use the current player's synchronized mark, not the lid, a click, another player's mark or the contents.
A block without opener data must not appear.
Clearing a mark makes the container eligible again, not necessarily full.
For example, a denied click must not hide a chest.

## I5: Received range

Loot ESP must only consider loaded block entities and tracked carts, without requesting data.
The three dimensional distance from the player to the center must be at most the configured block radius.
For example, a center exactly 128 blocks away qualifies, but one 128 blocks away horizontally and one block higher does not.
