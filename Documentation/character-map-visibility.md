# Character map visibility

> **Superseded design (current behaviour).** Vision is automatic. Cells are
> transparent unless impassable or toggled with the **Transparency Toggle**;
> tokens do not block sight but dim what is behind them (first cell behind = dim 1,
> growing to 8). `PlayerCharacter.sightRange` (default 8, 1–32) plus
> race/class/item/effect `sightBonus` gives the day range; night (per-map flag)
> halves it, or three quarters with a `lightSource` item/effect. Cells beyond
> the range get a dim level 0–8 (black at twice the range). `CharacterVisibility`
> also returns shadow polygons (cell units) for visible opaque cells only (never tokens). The web
> stream sends cell `d` and a `shadows` list. There are no per-token sight
> settings, overrides, or "unclassified" cells; the sections below describe the
> earlier foundation and are historical.

# Character map visibility foundation

## Status and next steps

1. **Foundation implemented:** the GM map editor can classify sight per cell and
   configure a placed player token's range and reveal/hide overrides. The
   calculation produces a separate current view and coordinate deltas. An
   in-memory lifecycle powers the GM-only editor preview and invalidates it
   for covered shared-draft mutations; it is not connected to any player view.
2. **Still needed:** wiring change notifications from map, token, scene and GM
   actions; player views and a secure live integration for both desktop and web.
   The desktop LOS foundation does not publish or consume safe views. Existing
   desktop and CLI player renderers are not secure views.
3. **Before any online map release:** establish authenticated session-to-character
   authorization and scene lifecycle; implement a GM-side, visibility-filtered
   player projection and a secure asset pipeline; then connect ordered,
   event-driven updates with reconnection and revocation tests. Nothing here
   publishes data, authorizes a player, or secures Firebase.

The released desktop online projector repeatedly shares whole rendered images;
it does not use small change updates. The unreleased desktop privacy safeguard
disables that unsafe sharing. The replacement is intended to give both desktop
and web players an authorized initial view and subsequent small, event-driven
updates, without resending the complete image for every movement. A local
renderer may still redraw its canvas; that is separate from network transfer.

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

For a battle map, choose **Select/Move** and click a placed player token. Under
**Character sight**, enable sight and choose a range from 0 to 64 grid cells;
newly enabled sight starts at 0 and with no overrides. Select **Character Sight
Overrides** and paint **Hide** (`H`), **Reveal** (`R`), or **Automatic** (remove
the override). This overlay shows overrides, not the calculated view. **Clear
overrides** removes both kinds after confirmation; disabling sight removes the
range and overrides after confirmation. Neither action takes effect on disk
until **Save Map**. They never affect the projector or share a map with players.

**Preview calculated sight** darkens cells outside the selected token's
calculated view in the GM editor, including unsaved edits. The preview clears
on redraw and reports invalid configuration instead of showing an old result.
It is a visual aid only: hidden map content remains in the editor and it must
not be shown or sent to players as a secure view.

Settings are stored with that particular placed token in the GM's map file,
not on the character sheet: moving the token retains them; removing it and
placing a new token starts unconfigured. Other tokens and maps are independent.
Saved settings, including reveals, persist across editor restarts and later
scenes on that map until explicitly cleared or disabled. Review them before
each scene; persistence is not permission to publish them to a player. Campaign
backups and GM campaign sync can contain these settings, so map files remain
GM-sensitive. The current player session snapshot excludes maps. If a map is
resized and an override is outside its new bounds, calculation fails until the
GM clears or fixes it. Legacy tokens without settings remain disabled.

The desktop editor and battle window share one draft and the same complete raw
saved-map revision. Saving either window saves the whole draft, including sight
and other edits from both. The generic map form and CLI map pages use separate
checked revisions. If the stored map changed or was deleted, saving is refused
and the shared draft is retained. **Save Copy...** creates a separate GM map
when the catalogue is available; it does not merge into the newer original.
The conflict dialog can also export a non-overwriting JSON recovery copy. Review
both versions and reapply wanted changes deliberately. A world-map copy does
not copy the active party marker. Battle windows prevent ordinary closing on a
failed save, and navigation retains unsaved shared drafts in memory. The generic map form also offers a recovery copy
after applying the form fields. In the GM CLI, `recover` saves a separate copy;
the player CLI retains a failed action in memory, displays an unsaved warning,
and requires explicit discard on ordinary exit or navigation. The player should
tell the GM about the unsaved action; the player CLI cannot merge or recover it
to a separate map.

World-map mutations and renames reload current data while holding the same
in-process map lock; stale auto-placement selections are rechecked. Multi-map
world operations still write more than once, so an I/O failure can leave a
partially completed operation. Review the map after an error.

The guard is not a cross-process transaction or a merge system. Low-level
`MapRepository.save` and `update` remain unchecked and must not be used for
long-lived copies. Supported in-process map writes, sync, import and restore
are blocked while drafts are open or retained, apart from explicit recovery
copies. External tools and older app instances do not participate, and can race
the final replacement after a revision check. Do not edit the same campaign
concurrently in another process. Unsaved drafts are memory-only; force-quitting
can lose them. Map copies contain
GM-sensitive map data. Future live integration must resolve all writers and
use authoritative current state; saved settings alone are not a safe live
publication mechanism.

`CharacterVisibility.calculateConfigured` takes the current map, the actual
placed `PlayerToken`, and a scene generation ID; it requires configured
settings and delegates to `calculate` with the saved radius and overrides.
`calculate` also accepts explicit inputs for low-level use. It rejects missing IDs, invalid
grids, an absent or ambiguous token, a blocked or unclassified origin, and
invalid overrides. It returns immutable coordinates only. Visibility uses
center-to-center supercover rays: an opaque or unknown cell stops a ray, and
either side cell at an exact corner stops it. A GM reveal can intentionally
include any in-bounds cell, even outside the radius or unclassified; hide wins
over automatic sight, and conflicting explicit overrides are rejected.
No previously explored visibility is retained. Saved overrides are scoped to
one token in one map, not to an authenticated user or an active scene.

`difference` produces only newly visible and newly hidden coordinates for the
same scene, map and token. On a changed scene, map or token it returns a reset
and the new visible set; the consumer must discard its old view first. Supply a
fresh unique scene generation ID for each scene instance, including when
reopening the same map and after disabling or re-enabling a view. Changes to blockers, position, radius or overrides
require recomputation. On any failure, revoke the existing view instead of
continuing to serve a stale snapshot. Mutable maps must be accessed under the
same lock or on the same thread for the entire calculation and publication;
never apply a result after the underlying state or authorization changes.

`CharacterVisibilityLifecycle` provides that GM-side bookkeeping for one
selected token. `activate` always emits a scoped full reset, even when reselecting
the same IDs; `refresh` recomputes after an explicit notification and emits only
changed coordinates, or nothing when visibility is unchanged. Calculation
errors produce an explicit invalidation, discard the previous view, and require
a full reset after repair. `invalidate` closes the view for scene closure or
external errors. Events contain scope, a lifecycle-local monotonic sequence,
coordinates or an invalidation reason; they contain no map or token objects.

The caller supplies the shared map lock. Every mutation, lifecycle call, and
synchronous consumption of its result must occur under that same lock; the
lifecycle locks its own calls, but cannot protect writers or consumers that do
not cooperate. Notify every affected lifecycle for map-wide changes, and the
relevant lifecycle for token movement, settings or overrides. Replacing a map,
changing scenes or selecting a different view requires `activate`; merely
reusing IDs is not enough to identify a new scene. A failed external mutation
must explicitly invalidate affected views before releasing the lock. The
lifecycle does not observe mutations automatically, dispatch events, preserve
exploration, authorize recipients, or make queued/asynchronous results safe.
Do not treat its sequence as a transport protocol or send these events to
players without the additional security and ordering work below.

### Current mutation-wiring blocker

The desktop editor and battle share one draft. A JavaFX-thread mutation boundary
revokes the GM-only preview for covered sight, grid, token, inventory, terrain,
layer, drawing, group, map-link and initiative mutations, rewind, observed
conflicts, save and release. It is not a complete mutation feed or a player-safe
projection.

The coordinate calculation uses grid dimensions and sight classifications,
player identity, position and occupants, and sight settings. Drawings, groups,
links, initiative, effects, combat and character internals are not inputs to
that calculation, but matter to shared saves and future projections. Party
position, nested effects, item, character and combat data and other setters
remain unguarded. CLI paths and external writes also lack a unified visibility
invalidation boundary.

Before live wiring, route every relevant mutation and failure through one
serialized boundary that atomically refreshes or invalidates affected views,
including scene replacement, release, undo, restore, sync and external changes.
The in-process draft cannot exclude an external writer racing the revision
check or final replacement. No transport or player access should consume the
current lifecycle as a live source until those gaps are addressed.

For an emulator-only example, the test-source `SyntheticVisibilityFixture`
generates fixed 4×4 synthetic data using this lifecycle. Its JSON has `initial`
and `moved` snapshots plus actual initial and movement coordinate deltas. It
contains no tiles, artwork, campaign data, or publishing code. The movement
reveals cell `2_0` and moves the synthetic `hero-a` token; an emulator may
apply that cell and then the token as individual ordered updates. This fixture
is not authorization, a production projection, or a transport contract.

From the repository root in PowerShell, generate it with cached Maven
dependencies. Compilation and the classpath file go to a new temporary folder,
not the repository; the generator writes only JSON to standard output:

```powershell
$scratch = Join-Path $env:TEMP ("almerion-visibility-" + [guid]::NewGuid().ToString())
New-Item -ItemType Directory -Path $scratch | Out-Null
mvn -q -o dependency:build-classpath "-Dmdep.outputFile=$scratch\classpath.txt" '-Dmdep.includeScope=test'
if ($LASTEXITCODE -ne 0) { throw "Could not build the cached dependency classpath." }
$deps = (Get-Content -Raw "$scratch\classpath.txt").Trim()
javac -encoding UTF-8 -cp $deps -sourcepath 'src\main\java;src\test\java' -d $scratch 'src\test\java\com\dnd\model\world\map\SyntheticVisibilityFixture.java'
if ($LASTEXITCODE -ne 0) { throw "Could not compile the fixture." }
java -cp "$scratch;$deps" com.dnd.model.world.map.SyntheticVisibilityFixture
```

For a separate two-recipient emulator fixture, compile and run
`com.dnd.model.world.map.SyntheticCharacterProjectionFixture` using the same
commands above, but replace the `javac` source with
`src\test\java\com\dnd\model\world\map\SyntheticCharacterProjectionFixture.java`
and the final Java class with
`com.dnd.model.world.map.SyntheticCharacterProjectionFixture`. It writes only
JSON to stdout and does not access campaign files or a publisher.

The top-level `recipients` object contains `hero-a` and `hero-b`; each has
`initial`, `moved`, and `rehidden` snapshots with `sceneName`, `cells`, and
`tokens`, and the actual `moveDelta` and `rehideDelta` coordinate changes.
A delta is `null` when the lifecycle emitted no coordinate change. Hero A
moves twice; the second move hides a previously visible cell and token. Hero B
remains separate. The entire combined output is a local test fixture, **not**
a payload to send to either recipient.

Fixture assumptions, not product rules: it includes a synthetic token exactly
when its cell is currently visible and only allows `id`, `label`, `x`, and `y`;
cells and tokens disappear immediately when no longer visible (no explored
memory). Hidden synthetic cell and token markers and GM-only metadata are
present in the fixture input but omitted from output. This does not decide token
authorization, exploration policy, asset access or how a real client removes
previously delivered data. It has no images and is not production projection,
authorization, event wiring, or transport.

The computation validates the whole grid and token identity, then casts rays
within the bounded radius. Deltas are small when visibility changes little,
but computation is not incremental. Cell hashing is mixed to avoid clustering
dense visible grids. In one local synthetic 128-by-128 transparent map with
radius 64, three warm calculations took roughly 12–18 ms after this change
versus 591–644 ms before; this is not an end-to-end or production benchmark.
Validate multiple viewers, large maps, rendering and network traffic before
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
