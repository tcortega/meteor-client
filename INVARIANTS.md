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
