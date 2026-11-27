# Character map visibility foundation

## Status and next steps

1. **Foundation implemented:** the GM map editor can classify sight per cell;
   the underlying calculation produces a separate current view for a placed
   player token, accepts per-view GM overrides, and compares views as coordinate
   deltas. Classification survives map JSON saves.
2. **Still needed:** GM controls for per-character sight range and overrides,
   persistent override lifecycle, and change notifications from map, token,
   scene and GM actions. Existing desktop and CLI player renderers are unchanged
   and are not secure player views.
3. **Before any web release:** establish authenticated session-to-character
   authorization and scene lifecycle; implement a GM-side, visibility-filtered
   player projection and a secure asset pipeline; then connect ordered,
   event-driven updates with reconnection and revocation tests. Nothing here
   publishes data, authorizes a player, or secures Firebase.

## GM-side contract

Each cell's `sightBlocking` is independent of movement passability. `false`
means transparent, `true` means an opaque cell whose near face is visible, and
`null` means unclassified: it is hidden and blocks sight. Existing maps and
new cells default to unclassified; they must be deliberately classified.
An editor must make classification explicit and must not infer it from
impassability, artwork, terrain, or layer opacity. Incorrectly marking a wall
transparent can reveal what is behind it.

In the map editor, select **Sight Classification**, choose **Unclassified**,
**Transparent**, or **Opaque**, and click or drag over cells. The overlay appears
only while that tool is selected: `?` is unclassified, `T` transparent and `O`
opaque. Select another tool to return to the ordinary editor view. Use **Save
Map** to persist the classifications; the overlay is a GM editing aid, not fog
of war. New and legacy cells start unclassified. Review the map carefully before
marking cells transparent; neither the artwork nor impassable cells are
automatically classified.

`CharacterVisibility.calculate` takes the current map, the actual placed
`PlayerToken`, a Chebyshev radius from 0 to 64 cells, scene generation ID, and
the GM's per-character reveal/hide sets. It rejects missing IDs, invalid
grids, an absent or ambiguous token, a blocked or unclassified origin, and
invalid overrides. It returns immutable coordinates only. Visibility uses
center-to-center supercover rays: an opaque or unknown cell stops a ray, and
either side cell at an exact corner stops it. A GM reveal can intentionally
include any in-bounds cell, even outside the radius or unclassified; hide wins
over automatic sight, and conflicting explicit overrides are rejected.
No previously explored visibility is retained. GM overrides are inputs, not
stored in the map, so callers must isolate and manage their lifetime.

`difference` produces only newly visible and newly hidden coordinates for the
same scene, map and token. On a changed scene, map or token it returns a reset
and the new visible set; the consumer must discard its old view first. Supply a
fresh unique scene generation ID for each scene instance, including when
reopening the same map. Changes to blockers, position, radius or overrides
require recomputation. On any failure, revoke the existing view instead of
continuing to serve a stale snapshot. Mutable maps must be accessed under the
same lock or on the same thread for the entire calculation and publication;
never apply a result after the underlying state or authorization changes.

The computation validates the whole grid and token identity, then casts rays
within the bounded radius. Deltas are small when visibility changes little,
but computation is not incremental; assess performance for large maps before
deployment. Coordinates alone are not a complete player-facing representation.

## Security boundaries for future integration

Do not send `GameMap`, grid cells, occupants, map files, layers, links,
drawings, full-resolution images, or object metadata to clients and rely on
masking. A filtered projection must allowlist only data currently authorized
for that character, including imagery clipped or generated on the GM side
without hidden pixels, paths, or reusable URLs. Visibility of a cell alone is
not authorization to expose every object or attribute on it. Specify asset
revocation and browser caching behavior before shipping.

Deliver deltas only to the authorized character, in order, with scene generation
and monotonic revision; reject stale events and clear all old data on reset,
disconnect, authorization loss or calculation failure. A reconnect must start
from a newly authorized full filtered snapshot, not replay an old view.
Recalculate and publish atomically with respect to changes, and address
out-of-order asynchronous work. These are integration requirements, not
features supplied by the foundation.
