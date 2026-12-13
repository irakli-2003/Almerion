# Almerion — Developer Guide

This guide covers building and running the app from source, the command-line version,
configuration, the project layout and releasing. **Using** the desktop app is covered in the
[README](README.md).

---

## Contents

1. [Prerequisites](#1-prerequisites)
2. [Build, test and run](#2-build-test-and-run)
3. [Command-line version](#3-command-line-version)
4. [Project structure](#4-project-structure)
5. [Data folders](#5-data-folders)
6. [Standard rules dataset](#6-standard-rules-dataset)
7. [Configuration](#7-configuration)
8. [Building the Windows installer](#8-building-the-windows-installer)
9. [Publishing a release and self-update](#9-publishing-a-release-and-self-update)
10. [Conventions](#10-conventions)
11. [Translations](#11-translations)
12. [Music](#12-music)

---

## 1. Prerequisites

- **JDK 21**, with `java` and `jpackage` on `PATH`.
- **Maven 3.8+**.
- **Git**.
- Windows is needed for the installer. The app itself runs anywhere JavaFX 21 does.

---

## 2. Build, test and run

```powershell
mvn test                          # run all tests
mvn package                       # build target\almerion-<version>.jar + target\libs\
mvn javafx:run                    # launch the desktop UI (com.dnd.ui.GuiApp)
java -jar target\almerion-<version>.jar   # launch through com.dnd.boot.Launcher
```

Handy variants:

```powershell
mvn -o test                                                         # offline, after one online build
mvn -o test "-Dtest=EntityFormTest" "-Dsurefire.failIfNoSpecifiedTests=false"   # one test class
mvn -o package -DskipTests
```

**Entry points**

| Class | Purpose |
|---|---|
| `com.dnd.ui.GuiApp` | JavaFX desktop app. Used by `mvn javafx:run`. |
| `com.dnd.boot.Launcher` | Jar manifest main class. Picks the newest verified downloaded update and starts the GUI. |
| `com.dnd.cli.CliApp` | Text-mode version (see below). |

---

## 3. Command-line version

The CLI is a minimal text front end over the same data. It's useful for quick checks and has no
accounts or maps.

```powershell
mvn -q compile
java -cp "target\classes;target\libs\*" com.dnd.cli.CliApp
```

(Run `mvn package` once first so `target\libs` exists.)

| Where | Command | Action |
|---|---|---|
| Landing page | `dm` / `player` | Choose a role |
| Campaign selection | `create` | Create a new campaign |
| Anywhere | `back` or `b` | Go back |
| Anywhere | `exit` | Quit |

---

## 4. Project structure

```
src/main/java/com/dnd/
├── boot/       Launcher: update selection and app start
├── update/     GitHub-release update checker and downloader
├── ui/         JavaFX app: GuiApp, SceneRouter, scenes/, components/, theme
├── cli/        Text-mode front end
├── auth/       Accounts, verification and reset codes, SMTP
├── cloud/      Firebase directory: accounts, memberships, join codes; CloudConfig
├── security/   Encryption for online sessions
├── lan/        Local-network session: LanSessionServer (JDK HttpServer + SSE), LanSheet (browser sheet JSON)
├── music/      MusicLibrary, cues, AudioSource/AudioFiles (import, download cache), Attribution
├── ui/music/   MusicPlayer: JavaFX Media engine (crossfading music deck, ambience, effects)
├── ui/i18n/    UiTranslator, TranslationService, LanguagePicker
├── data/       AppHome (data root), repositories, campaign seeding
└── model/      Entities: characters, classes, races, items, spells, maps...
src/main/resources/
├── data/       default-campaign, custom-campaigns, srd, campaign-modes
├── i18n/       shipped UI dictionaries, one <code>.json per language
├── music/      starter-library.json (starter-pack URLs and attribution)
├── lan/        sheet.html: the responsive, view-only player sheet served on the LAN
└── cloud.properties
tools/i18n/     extract_strings.py (catalogue of UI strings), translate.py (build-time translator)
packaging/      build-windows-installer.ps1, installer resources
Documentation/  rules, guides, catalogues, implementation notes
```

Useful components:

- `ui/components/EntityForm`: the generic entity editor. It is driven by reflection and draws
  ability grids, enum drop-downs, id-reference pickers and object lists.
- `ui/components/SearchPicker`: the searchable single- or multi-select picker.
- `ui/components/EntityHoverCard`: spell and item hover cards.
- `ui/print/CharacterSheetPdf`: PDF character sheets (PDFBox).

---

## 5. Data folders

`com.dnd.data.AppHome` resolves the data root:

| Situation | Data root |
|---|---|
| Installed app | `%APPDATA%\Almerion` |
| Running from source | The working directory (the repo root) |
| Overridden | `-Ddnd.home=<folder>` |

Under the root:

```
data\custom-campaigns\<campaign>\   catalogues (*.json), players.json, maps, storyline\, images\, music.json, notes.txt
data\auth\                          users.json, smtp-config.json, cloud.properties, directory-cache.json
data\player-profiles\               player-side portrait and appearance
data\joined-sessions\               last state of joined online sessions
images\                             image-picker library
app\                                downloaded update jars (installed app only)
```

On first start the installed app copies the bundled campaigns into `data\` without overwriting
anything. `data/auth/*` is git-ignored: never commit it.

The app was renamed from *DnD Campaign Manager*. `Launcher.userDataFolder()` moves an existing
`%APPDATA%\DnD Campaign Manager` to `%APPDATA%\Almerion` once (falling back to the old folder if
the move fails). The Java package (`com.dnd`), `-Ddnd.*` flags and the Firebase project id were kept unchanged.

The chosen UI language is kept in `data\settings.json`. Campaign audio is in
`<campaign>\music\` (imported files) and `<campaign>\music\cache\` (downloads, safe to delete).

### Personal campaigns are not shipped

`maven-jar-plugin` excludes `data/custom-campaigns/**` from the release jar: personal campaigns
contain images of unknown origin. Only `default-campaign` (original/SRD content) is seeded into
installs.

---

## 6. Standard rules dataset

Creating a campaign without **Start blank** seeds it from `src/main/resources/data/srd/`.

| Catalogue | Entries | Contents |
|---|---|---|
| `races.json` | 21 | Core ancestries plus their common subraces |
| `classes.json` | 12 | Hit die, primary abilities, saves, features and subclasses |
| `items.json` | 94 | 41 weapons (5 magic), 21 armours and shields, 12 potions and oils, 20 pieces of gear |
| `spells.json` | 67 | Cantrips to 9th level: school, components, range, cost |
| `monsters.json` | 59 | CR 0 to CR 24 |
| `beasts.json` | 26 | Animals and mounts by habitat |
| `npcs.json` | 22 | Townsfolk, patrons, villains |
| `places.json` | 18 | Most linked to a battle map |
| `maps.json` | 12 | Grid battle maps |
| `effects.json` | 34 | Conditions, including the six the damage engine looks up by id |
| `damage-types.json` | 15 | Physical and elemental |
| `languages.json` | 18 | Each with a primer book and study time |
| `books.json` | 26 | 18 primers plus 8 pieces of lore |
| `alchemy-ingredients.json` | 24 | Brewing reagents |
| `dice.json` | 7 | d4 to d100 |
| `players.json` | 6 | Pregenerated level 3 party |
| `id-registry.json` | — | Id bookkeeping |

New campaigns also get a starter `storyline/` with three session files. **Start blank** creates
empty versions of every catalogue.

The dataset is original text that describes rules concepts from the System Reference Document
(CC-BY-4.0). No SRD wording is reproduced verbatim.

Class features, the Artificer system and recipes are documented in
[`Documentation/implementation`](Documentation/implementation) and
[`Documentation/rules`](Documentation/rules).

---

## 7. Configuration

### JVM flags

| Flag | Effect |
|---|---|
| `-Ddnd.home=<folder>` | Use a different data root |
| `-Ddnd.update=off` | Disable the update check |
| `-Ddnd.cloud=off` | Keep accounts and memberships local, with no Firebase |
| `-Ddnd.cloud.<key>=<value>` | Override one `cloud.properties` key |

### Cloud directory (`cloud.properties`)

Defaults live in `src/main/resources/cloud.properties`. A per-machine override goes in
`<data root>\data\auth\cloud.properties`.

| Key | Default | Meaning |
|---|---|---|
| `enabled` | `true` | `false` keeps everything local |
| `databaseUrl` | project Firebase RTDB | Realtime Database URL |
| `rootPath` | `sessions/dnd-directory` | Legacy export location only; authenticated clients use the fixed `almerion-cloud` namespace |
| `apiKey` | Project Web API key | Public Firebase app identifier. With Email/Password sign-in enabled, Firebase sends verification and reset emails. Never put a service-account private key here. |
| `authUrl` | `https://identitytoolkit.googleapis.com/v1` | Identity Toolkit endpoint |

### Authenticated cloud and update-only cutover

Online login now verifies Firebase Email/Password before any shared directory access.
`almerion-cloud/profiles` contains only username, verified email and provider UID;
password hashes, salts and recovery/verification codes remain device-local. Immutable
`accountKeys/<uid>` bindings, not caller-supplied actor names, authorize rules. Username
login needs a cached email on a new device; otherwise use email. Provider tokens refresh
in memory and are cleared on logout. Offline login requires previously cached matching
credentials and opens only a UID-scoped, read-only membership cache. Refused authorization
never falls back to cached privileges. `-Ddnd.cloud=off` makes no Firebase auth requests.
Before the first successful provider enrollment, legacy cached credentials/memberships remain
usable only for read-only, device-offline access; they never authorize online requests.

`CampaignDirectory` uses atomic multi-location updates and sparse member/application edits;
accepting one player cannot overwrite another concurrent application. Rules check author-only
GM promotions, DM player acceptance/removal, self-only applications/leave, member-only campaign
reads and self-only indexes. Invitations reveal only campaign id/name/author to verified
users who know the code; applicants cannot fetch live tokens or the full campaign record.
Only the claimed campaign ID itself is readable by other verified accounts, so local
folder discovery can distinguish an inaccessible campaign from an unregistered one.

**Do not deploy the private-only or cloud-only rules file as the complete ruleset.**
The migration tool combines both. Existing public records cannot establish trustworthy
ownership: an administrator must independently review account emails and campaign roles.
No automatic "first claimant owns this legacy campaign" migration is supported.

Save exports/approvals outside repositories and campaign sync. Example approval shape:

```json
{
  "accounts": [
    { "username": "GM", "email": "owner@example.test" },
    { "username": "Player", "email": "player@example.test" }
  ],
  "campaigns": {
    "campaign-id": { "author": "GM", "members": { "GM": "DM", "Player": "PLAYER" } }
  }
}
```

Run `python tools\migrate_cloud.py --export <legacy-export.json> --approval <reviewed.json>
--output <directory-v2.json> --rules-output <cutover.rules.json>
--maintenance-rules-output <maintenance.rules.json>` as one command. It operates offline,
refuses overwrites, preserves campaign IDs and valid join codes, rebuilds indexes, strips
credentials/live tokens and resets pending applications (players reapply). Unreviewed legacy
usernames are reserved but cannot be claimed. Approved emails can enroll their existing name
after provider verification, without an administrator needing to know their password or UID.

Administrator deployment order:

1. Back up the database and rules, independently review the approval manifest, and keep all
   app clients closed during migration. Do not copy passwords/hashes into the approval file.
2. Publish the generated **maintenance** rules: both old and new shared-cloud clients are
   blocked, while `almerion-private` accounts, requests and encrypted keys remain protected.
3. Import the generated data into **only `/almerion-cloud`**, never the database root.
   Verify identities, authors, roles and IDs. Do not overwrite or migrate `almerion-private`.
4. Publish the generated complete **cutover** rules. All `sessions` legacy access is now
   permanently denied; every online device must update. No live rule changes are made by
   the application or migration tool. Old data remains stored but inaccessible to clients.
5. Enroll/verify Firebase accounts, log in with email, and restart online sessions with new
   tokens. Local campaign files are untouched. Reset reused passwords: closing old public
   rules cannot undo past exposure of credential hashes or previously downloaded copies.

Host snapshots live under `almerion-live/<256-bit-id>`. Verified campaign GMs create them;
only that session's host UID, while still a campaign GM, can replace/delete them. Player
tokens are v2, contain a separate random 256-bit decryption key, and grant no snapshot-write
or administration privilege. The separate guest-chat capability permits bounded mailbox
writes only; character passwords still authorize every guest chat command.
Ciphertext-only snapshot reads intentionally use a bearer capability; anyone holding a token
can decrypt it, including outside the app. Never promise membership revocation erases shared
tokens or cached plaintext. Snapshot access expires 12 hours after the last host push;
host-only metadata and directory records are not publicly readable. Legacy tokens are rejected.
Host demotion or campaign deletion also stops further snapshot reads immediately; previously
downloaded plaintext cannot be revoked.

Online projector publication and reads are disabled. The local projector still attempts to clear
previously published frames on open and close; older clients may still see an uncleared frame.
The Firebase projector publication API rejects writes; do not re-enable it until
cross-process map-write exclusivity and player visibility are addressed.

The shared draft has a JavaFX-thread visibility boundary for the GM editor's
one-shot sight preview. It invalidates that preview before covered sight-setting
and brush edits, editor and battle token placement/movement/removal, and battle
turn rewind; observed revision conflicts, saves, redraw notifications and draft
release also revoke it. Editor and battle startup grid repair also goes through
the boundary. Covered mutations, previews, saves, recovery copies, exports and
releases reject reentrant visibility operations; draft change notifications must
run on the JavaFX thread. The boundary serializes covered mutations and preview
calculations on its own lock, not the entire mutable map API.
Save preparation permits `Draft.mutateDuringSave` only during an active save
on the JavaFX thread; it does not permit a nested save or ordinary mutation operation.
World pin names are prepared before the final raw revision check, then checked
again at write time. If target names change in between, saving fails and retains
the draft. A save from another thread fails if it needs such a guarded update.

While a draft is open or retained, its `GameMap` guards grid replacement and
repair, dimension setters, and placement, movement and removal methods: callers
must use `Draft.mutateVisibility` on the JavaFX thread. A rejected direct call
revokes an active preview before throwing. The map ID cannot change while
attached. `MapActor.drop` checks the same guard before removing inventory;
independent loaded maps remain unguarded. The guard is removed only when a
clean draft leaves the registry. Guarded methods do not themselves notify the
other window; a caller must still invoke `Draft.changed` after a successful
mutation.

Cells in the attached grid guard sight, passability, terrain and effect
assignment, plus their occupant setter/add/remove methods. Guarded grid
replacement and repair attach new cells and detach removed cells; a cell
already owned by another live draft is rejected before replacement. All
built-in map objects and their positions are guarded while attached, including
actor instance IDs, entity IDs and player sight settings; duplicate references
are counted. Unknown `MapObject` implementations must derive from
`GuardedMapObject` or cannot be attached to a live draft. Actor inventories
and carried item-token positions are guarded too; their list edits require the
boundary. Layer list edits and layer properties also require the boundary;
editor add, delete, stacking, opacity, movement and resize operations use it.
Layer inputs are copied on attachment, and cross-draft ownership is rejected.
Drawing list edits, drawing properties and point-list edits also require the
boundary; editor creation, erasing, movement, resizing and style edits use it.
Drawing lists and point inputs are copied on attachment, and drawings cannot
belong to two live drafts. Group list edits, properties and member keys also
require the boundary; editor grouping, ungrouping and cascading deletion use it.
Group and member-list inputs are copied on attachment, and cross-draft group
ownership is rejected. Map-link lists and pin properties are guarded; editor
placement, movement and deletion and battle name refresh use the boundary.
The map's initiative position is guarded, including battle publication and its
save hook. Objects, layers, drawings, groups and pins removed during a
mutation remain guarded until it ends, so
movement and rewind cannot expose a temporarily unguarded token. Draft grid,
row and occupant list views reject direct edits, even inside the boundary;
use the guarded map/cell APIs instead. Inputs are copied when attached so an
old list reference cannot change the draft. Independently loaded maps retain
their ordinary mutable model behavior unless they alias an owned cell, object
or position; an object cannot be owned by two live drafts.

The current visibility calculation reads grid dimensions, sight classifications,
player identity, position and occupants, and sight settings. The UI's known
writes to these fields use the boundary, including `TurnHistory.restore`;
separate repository-loaded map forms and CLI pages do not share the draft and
their persistent writes are guarded. Passability, terrain and cell effects do
not currently change this coordinate calculation, although their assignments
are guarded for shared-draft consistency. Shared-save safety is broader:
party position, sheet/combat state and mutable nested
objects (including effect and item internals) can still bypass this boundary.
An unowned object or position is not guarded until inserted. Ownership here is
not a complete player-map mutation feed; future writers and other editor/battle
paths are not comprehensively wired or audited for player projections. History
undo and campaign restore are blocked while a
draft is open or retained rather than applied through it.
Do not treat this GM preview as a complete invalidation feed, queue its lifecycle
events, expose them to players, or enable map publication. External writers can
still race the revision check or final replacement.

`node src\test\firebase\cloud-rules.mjs` exercises the combined deployed rules against the
loopback emulator (same setup as below), including role spoofing, unsafe index writes,
concurrent applications, private applicant reads, host impersonation and expiry.
`python -m unittest discover -s tools -p test_migrate_cloud.py` checks the offline migration.

### Private storyline storage and Firebase deployment

`FirebasePrivateStore` authenticates separately with Firebase Email/Password, verifies
provider UID/email/verification, retains refresh credentials only in memory, and uses
`almerion-private` at the **database root**. It never uses `Cloud.store()`'s shared cache or
the shared session-token passphrase. An online profile alone does not unlock private keys. HTTPS is required; anonymous account reads and
conditional writes to absent key-record nonces are probed and rejected before use.
Older accounts must enroll/verify at login; the explicit **Set up / verify email**
action in the unlock dialog is also retained. This uses Firebase signup (or signs into an existing
provider account) and emails a verification link; it does not recreate the local
Almerion user or generate file keys. Unlock still requires the provider's verified
email/UID after the link has been opened. A missing provider account is not an
authorization grant or a reason to bypass verification.

The combined cutover above preserves `packaging\firebase-private.rules.json`. Never deploy
that standalone private-namespace ruleset in place of the complete combined rules. Remove permissive
`.read`/`.write` rules from the database root and every ancestor of `almerion-private`;
Firebase ancestor grants cannot be overridden by restrictive child rules. Deploying these
rules is not performed by the app. Test denial of anonymous access, cross-account key
reads/writes, identity-key replacement, forged request senders, and requester approval.
The dependency-free `node src\test\firebase\private-rules.mjs` check exercises those rules
against a dedicated Firebase Database emulator on `127.0.0.1:19190` (start its JAR with
`--host 127.0.0.1 --port 19190`, then stop it after testing). It accepts loopback only,
loads the actual rules file, and uses synthetic accounts in `demo-almerion-private`.

Each provider UID owns two RSA-3072 pairs: RSA-OAEP SHA-256/MGF1 SHA-256 for AES key grants,
and RSA-PSS SHA-256 (32-byte salt) for signatures. PKCS#8 bundles are password-encrypted by
`SessionCipher` and independently wrapped with a random 256-bit recovery key. Password
recovery rewraps the same keys; it never replaces them. Rules make public key identities
immutable, so verified public keys can be cached only for the unlocked login lifetime.
Recipient discovery uses provider-bound profiles and server-enforced campaign GM membership.
Owners should still verify the recipient's email before granting access.

`PrivateSessionFiles` uses a versioned envelope with owner-signed recipient grants,
writer-signed ciphertext, and AES-256-GCM AAD binding file/owner/writer/grant signature.
Text and roster share one encrypted payload. Access changes always rotate the AES key;
only the owner signs new grants. Recipients may sign content edits, but not grant changes.
`StorylineService` enforces these permissions for reads, saves, roster operations, moves,
recursive deletes, and reorder; ancestor operations preflight all private descendants.
Editors keep separate version baselines to reject stale saves after external edits or
permission changes. Saves use same-directory atomic replacement with ciphertext-only
temporary writes for private files. Direct `SessionRosterStore` access rejects private
sessions. Existing plaintext sessions are not migrated automatically.

Owner-only inboxes use sender-authenticated, per-file request records. Requesters can read
their own responses but cannot approve them. Approval checks the current campaign GM list
and actual local encrypted file owner/ID, grants locally, then persists the response.
Campaign sync distributes the ciphertext/grant update separately; an approved response is
not itself a decryption grant.

### Ephemeral session chat

`SessionChat` is an in-memory, host-mediated hub with reference-counted LAN/internet
hosting per normalized campaign path. Last-host shutdown clears it. Participants see only
their conversations; the current host sees all, with an explicit monitoring disclosure.
Host monitoring grants no send/impersonation permission. Membership is immutable, direct
threads deduplicate by participants, and each thread retains 500 messages. The last 500
accepted mutation IDs per actor make uncertain-delivery retries idempotent.

`SessionChatRelay` uses authenticated `almerion-chat/<sessionId>` mailboxes, independent
of snapshot encryption. Each connection leases one of 32 fixed slots per UID. Rules reject
lease replacement, unknown fields, oversized payloads, stale/non-matching replies, expired
sessions, removed membership, and demoted hosts. Fixed slots are required because RTDB
rules do not support `numChildren()`. AAD binds the session, authenticated UID, random
connection ID, request UUID and direction. Ephemeral RSA-3072/OAEP-SHA256 keys wrap fresh
AES-256-GCM keys for every request/reply; neither host nor client private keys are persisted.

The host binds the request's public profile to the mailbox UID before checking character
ownership/password; it never reads another user's private `accountKeys` entry or trusts
a payload actor ID. Assigned-character access requires verified campaign membership.
Account-free desktop guests use a domain-separated SHA-256 capability derived from the
256-bit session token secret; only its holders can reach the separate guest channel.
Its 32 fixed slots are shared across guests, its replies remain independently encrypted,
and character passwords are checked on every command. Guest payload usernames never
grant ownership. Brute-force throttling is per actual character (one bounded bucket for
unknown characters), independent of connection/key churn. Token holders share encrypted
guest transport access and can disrupt one another; the token is not an administration or
snapshot-write credential. Password rotation revokes a guest; restarting hosting revokes
the session token. Browser `/api/chat` derives its actor from the existing character bearer token
and uses safe text rendering. LAN HTTP is restricted operationally to trusted networks.
Normal stop deletes chat before live metadata, since permissions depend on the live record;
failed cleanup/crashes can leave undecryptable ciphertext. Read/copied messages cannot be
revoked. No chat enters campaign sync, local history, drafts, or restore points.

`SessionChatUi` and the browser sheet poll without marking hidden conversations read.
Uncertain mutations keep their UUID until successful retry or explicit discard. Poll errors,
logout, role/context changes and session shutdown clear displayed chat. Connection teardown
waits off the FX thread for an in-flight request before deleting its leased mailboxes.
Closing a player's chat transfers its connection to the current home-screen unread badge,
so token guests continue receiving notifications without saving their password to disk.
Reopening chat takes that connection back; navigation/context teardown closes it.
Coverage: `SessionChatTest`, `SessionChatRelayTest`, `SessionChatUiTest`,
`LanSessionServerTest`, and the actual-emulator `src/test/firebase/cloud-rules.mjs` suite.

### Email (`data\auth\smtp-config.json`)

This is used when Firebase email isn't configured. It is created disabled on first run,
with `almerion.d20@gmail.com` as the default service username and no password.
Older configurations using the previous service address are migrated without changing
credentials or custom provider addresses. To configure SMTP:

```json
{
  "host": "smtp.gmail.com",
  "port": 587,
  "username": "almerion.d20@gmail.com",
  "password": "an-app-password",
  "fromAddress": "almerion.d20@gmail.com",
  "useTls": true,
  "enabled": true
}
```

- `host` must be a server such as `smtp.gmail.com`, not an email address.
- Gmail needs an [App Password](https://myaccount.google.com/apppasswords) (with 2-Step
  Verification on). Spaces in the password are removed automatically.
- Port `465` switches to implicit SSL. Office, university and VPN networks often block 587, 465
  and 25. No app setting can work around that.
- For SMTP diagnostics, `EmailService.testConnection()` sends a test message to the configured
  sender. It is not exposed on the sign-in screen. Device-local accounts can show a code
  on screen when sending fails.

### Bug and suggestion reports

- `ui/ReportUi` follows Stage scenes (including modal dialogs) and adds a compact report
  button outside the content area. Dialogs use their existing button bar: keep the
  `DialogPane` as the scene root to avoid automatic-sizing feedback and flashing.
  Reporting consumes the button action so the original dialog stays open.
  It captures only the app scene, not the desktop.
- The report dialog previews an optional screenshot; inclusion is off by default.
  Successful sends are confirmed in the same form with an enabled Close button, not a
  second modal popup. Its action buttons keep their full preferred widths without
  uniform sizing, and the dialog cannot shrink below its preferred content width.
  Reports use `EmailService` over certificate-checked SMTP and a fixed support address.
  **Configure email** tests the sender by emailing that address (not support) before
  saving SMTP settings. In-app setup protects the password with Windows DPAPI and
  atomically replaces the local configuration. No Firebase changes are needed.
- PNG encoding uses `java.desktop` and JavaFX's PixelReader; no new runtime library or
  `javafx-swing` dependency is required, so installed apps can use the jar-only updater.

### Named maps and reusable layouts

- `MapEditorScene` uses map-link pins instead of creature tokens for world maps. Legacy
  occupants are preserved but not rendered or selectable there. `WorldMaps.saveLayout`
  persists editor artwork and pins while retaining the latest party position.
- Editor zoom transforms the canvas around its top-left corner inside a Group so the
  ScrollPane uses scaled bounds while all drawing and drag coordinates stay canvas-local.

- `data/MapTemplates` reads the bundled starter layouts as read-only templates, available
  in every campaign, and deep-copies them into independently named locations.
  `ui/scenes/MapCreationDialog` serves both the map catalogue and the session editor.
- `data/MapRepository` validates non-blank, campaign-unique names on add/save/update,
  normalizing case, Unicode compatibility characters and whitespace for comparison.
  Existing duplicate/blank names may still be saved unchanged to avoid breaking legacy
  battle state; new names must satisfy the rule.
- Renames keep IDs stable. `MapLink.refreshLabels` updates session markers' display labels
  on open/save, while missing-map markers remain untouched. Map pickers reload on opening,
  and world pins refresh names on window focus, never through per-frame disk reads.
- `GameMap.worldMap`, `mapLinks` and `partyPosition` are optional, backward-compatible
  world-map data. `MapRenderer` draws pins and the party flag wherever the map is shown.
- `data/WorldMaps` owns world state: `ensure()` guarantees at least one world map (upgrading
  1.2.4 maps with pins/party, else creating a blank one) and keeps the party on one map;
  `moveParty` clears the flag everywhere else. Only it writes world state, through
  `MapRepository.saveWorldState`; ordinary `save`/`update` keep the stored world fields so
  battle and terrain editors can't overwrite them. `MapRepository.delete` refuses the last
  world map and removes pins pointing at a deleted map.
- `LiveMapDrafts` holds one JavaFX-thread-owned mutable map per campaign/map ID, retains dirty
  drafts after navigation, shares a checked save baseline, and blocks supported in-process map
  writes (except recovery copies), joined-session hydration, sync, import, restore and action undo
  until drafts close. Battle registers a save hook
  for initiative and sheet sync. Either window saves the complete draft. Rewind keeps its normal
  creature snapshot semantics and explicitly warns about editor token changes.
  Drafts are memory-only. External processes and older app instances do not participate in the
  guard; revision checks reject observed changes, but cannot atomically exclude an uncooperative
  writer between the final check and replacement. Do not enable online map publication on the
  strength of this in-process guard.
- Every location map belongs to a world map: `MapCreationDialog` requires a world map and a
  free square and calls `WorldMaps.createLocation` (nothing is saved if pinning fails). When
  `ensure()` creates or promotes the first world map (the upgrade), it `autoPlace`s every
  `unplaced()` map in rows from the top-left, skipping pins and the party square and spilling
  onto other world maps. Maps unpinned later stay flagged instead (`homes()`/`unplaced()`,
  World Map panel ⚠ button, Maps list tags). `movePin` moves a pin to a free square.
- `ui/scenes/WorldMapScene` (GM page → 🧭 World Map) is the only UI that edits world state.
- `BattleMapWindow` uses a horizontal `SplitPane` for adjustable creature details. Secondary
  clicks relocate a selected token only for the GM, bypassing terrain/range but never
  occupancy; they leave the token's movement budget untouched. Manual effect controls
  replace matching catalog IDs and push changes into player sheets, including LAN viewers.
- `pocket_watch_rewind` is intercepted at the ability's normal cast entry point, not through
  a toolbar action. `TurnHistory.previousTurnOf(actor, turnInProgress)` chooses the previous
  turn when acting, or the latest recorded turn when acting out of order. Selective restore
  keeps successful player tokens' current combat state, position or absence (Arcana total
  >= GM-entered rabbit d20 + 5), restores other creatures and trims the undone history.
  Positions are preserved even when that means sharing a square with a restored token.
  The rewind's costs and cooldown remain spent; cancellation never mutates the battle.
- Battle HP controls commit their visible, editable amount (default 1) before changing vitals.
  Death-save successes and failures are independent. Three successes and manual Revive require
  an entered 1d4 result through `CombatState.revive(int)`; cancelling leaves state unchanged.
  Parameterless `revive()` is full recovery for long rests. `TokenSupport` persists both counters.
- `CastChecks` on spells/abilities configures attack rolls, arbitrary ability-ID saves, successful
  save damage (half/none), and optional bonus/DC overrides. The battle dialog copies defaults for
  per-cast overrides. `CastResolver` validates all targets and entered rolls before spending;
  misses/saves spend costs once, half damage precedes resistance, and saves suppress conditions.
- `world/stats.json` owns ability/skill definitions and explicit rule-role bindings. `StatSchemas`
  supplies unchanged defaults when absent and refuses unresolved catalog references on save.
  `JsonMappers.forCampaign` attaches the campaign schema to stats/skills, including map tokens.
  `CoreStats` preserves raw legacy fields plus custom values; engine getters use role bindings,
  while `score(id)` reads the visible field itself. Skills remain independent stored bonuses.
  Use the campaign definitions for forms, battle details, LAN output and PDF overflow pages.
  `SessionSnapshot` carries the schema to joined online sessions as well as the character data.
  Currency storage is retained only for backward compatibility; money is inventory, not UI fields.

### GitHub campaign sync

- Push rejection dialogs include both the ref rejection and `PushResult.getMessages()`:
  GitHub explains file-size limits and repository rules in the latter. A rejected upload keeps
  local commits (including chosen conflict resolutions); never suggest deleting the campaign.
- Uses JGit (EDL-1.0) over HTTPS. Code: `com.dnd.github` (OAuth device flow, REST API, token
  store) and `com.dnd.sync` (`CampaignRepo` engine, `CampaignSyncService` background scheduler).
  UI: `ui/scenes/GitHubSyncUi`.
- **Client ID (one-time setup by the app owner):** GitHub → Settings → Developer settings →
  OAuth Apps → New OAuth App (homepage/callback URL can be `https://github.com`), then tick
  **Enable Device Flow**. Put the Client ID (public, not a secret) in `github.clientId` in
  `src/main/resources/cloud.properties`. Overrides: `data/auth/cloud.properties`, the
  `ALMERION_GITHUB_CLIENT_ID` environment variable or `-Ddnd.github.clientId=…`. No client
  secret is needed. If it is empty, the app falls back to a pasted token (a classic token with the
  `repo` scope; a fine-grained token cannot push to repositories owned by someone else, which breaks
  collaborators). Scope: `repo`.
- The token is stored per OS user in `data/github/account.json` (DPAPI-encrypted on Windows;
  plain text with owner-only permissions elsewhere), is git-ignored and never written to
  campaign folders.
- Per-campaign settings live in the campaign's own `.git/config` (`remote.origin.url`,
  `almerion.sync`). Commits are authored as `<login> <id+login@users.noreply.github.com>`.
- Conflicts are resolved by the user, file by file, with author/computer/time metadata.
  Keep both saves the remote content as `<file>.remote-yyyyMMdd-HHmmss`.
- Staging failures show the deepest cause. Index locks are never removed based on age
  alone: another Git program may still own one. Failed staging aborts before merge/push,
  rather than silently omitting campaign files.
  The sync manager and index-lock error offer **Review index lock...**. Recovery requires
  confirmation that other Almerion/Git processes using this campaign have stopped. It runs
  on the sync executor, moves the lock into `.git/almerion-lock-backups/`, then retries a
  full sync. It does not delete the index or campaign files; a failed backup leaves the lock.
  The service also uses an OS-released per-repository guard to reject overlapping jobs
  from updated Almerion instances. This does not replace Git's own index lock or coordinate
  with external Git tools.
- Sync-manager actions live in a wrapping FlowPane instead of a crowded dialog button bar,
  so translated captions remain fully visible.
- `ManualFiles.prepare` runs before every staging pass. Files strictly larger than
  `100 * 1024 * 1024` bytes are removed from the index (cached only) and excluded in a managed
  `.git/info/exclude` section. Their relative paths, sizes and SHA-256 values travel in
  `.almerion-manual-files.json`. Three-way manifest merges use paths rather than JSON lines.
  Device-local hashes in `.git/almerion-manual-local.json` distinguish a real local edit from
  an unchanged stale asset when another device updates the manifest. Missing entries survive.
  Transfer-folder copies and imports verify checksums, reject traversal/link escapes and refuse
  conflicting local files. Temporary downloads/imports (`*.part`, `*.tmp`) are excluded.
- `LargeFileHistory` checks every unpublished commit tree before any push, including deleted
  files and merge parents. Explicit repair fetches first, saves the old HEAD under
  `refs/almerion/large-file-backups/<uuid>`, rebuilds only unpublished commits and updates the
  branch/index without checking out or deleting working files. The explicit current-branch
  push refspec does not publish backup refs and never uses force.
- `CampaignArchive` exports a versioned ZIP with per-file checksums, sizes and modification
  times, all campaign content (no size exclusion), and the stable `campaign-meta.json` ID.
  It excludes `.git`, not user assets. Imports validate/extract before applying anything,
  match existing campaigns by ID, preserve local-only/newer files and keep replaced files in
  `data/campaign-import-backups`. This is a file merge, not a JSON/entity merge.
  Archive and manual transfers run on `CampaignSyncService.localFiles`, serialized with sync.
  Notifications use one app-level listener and avoid repeating unchanged reports during a run.
- Running from source puts campaign repos (nested `.git`) under
  `src/main/resources/data/custom-campaigns`. Maven skips `.git`, but don't commit those folders
  to the app repo.
- JGit logs a harmless "No SLF4J providers" warning.

### Class upgrade progression

- `CharacterClass.upgradeTree` contains stable-ID branches and a DAG of `UpgradeTree.Node`
  choices. Classes without that property get editable starter paths; an explicitly empty
  tree stays empty. Untouched eight-node 1.3.0 and fourteen-node 1.3.1 starters are recognized conservatively
  (including rewards and links) and expanded; customized definitions are never replaced.
  Starters have 14 selectable nodes in a 2/4/8 topology under virtual `class-foundation`.
  The root is always selected, immutable, level one and never consumes a budget entry.
  Each node has a mandatory `parentId`, a reciprocal unlimited `children` index and
  optional additional `prerequisites`. Parent-only depth defines the required level
  (root 1, then 2/3/4); extra prerequisites affect eligibility, never layout tier.
  Old lists migrate their first prerequisite to the parent, retaining all other requirements.
  Only selected stronger starter leaves cross branches, leaving ordinary level-4 paths.
  This is independent of legacy class auto-grants.
  `validateBranching` enforces four tiers, eight leaves, two children per non-leaf and
  multi-prerequisite training on whole-tree GM saves; intermediate edits and legacy reads
  use the basic graph validator so an older custom design can be repaired incrementally.
- `UpgradeRules` validates graphs, all-prerequisite links and symmetric exclusivity
  (including contradictory ancestor sets), migrates existing training, and spends choices.
  `Progression.apply` awards one point only for a valid, non-stale next-level plan.
  Old sheets consume `level - 1` choices without granting rewards: known matching nodes are
  marked historical; `Node.existingTraining` associates equivalent class-feature names.
  Generic historical credits can be attached to matching low nodes without changing
  spent count or applying rewards. Unmatched history remains on the root. No free
  retroactive points, numeric double application, or guessed mechanics from feat prose.
- `PlayerCharacter.upgrades` stores the earned budget and original reward snapshots.
  HP/mana/ability increases and spell grants apply once. `FeatureRules` reads saved AC,
  weapon/unarmed hit/damage, Rage and speed bonuses; later definition edits never change
  earned rewards. Earned feats are available upon unlock without a second feature-level
  gate; normal class/personal feature progression retains its own level checks.
  Normal JSON repositories, online snapshots, LAN sheets and PDF rules
  retain these changes. Never recompute earned points from the character's current level.
- Spell rewards are class-agnostic. Only caster starters add primary spells and
  `Reward.spellAlternatives` by default. Alternatives are GM-defined per primary and
  must resolve to the same catalog spell level. `spellChoices` offers only unknown
  alternatives, excluding other primary rewards. Unlock revalidates the submitted map,
  rejects duplicate/unknown selections before applying rewards and requires explicit
  acknowledgment for exhausted lists. The UI warns before that acknowledgment, and
  snapshots record only spells actually learned, with no pending alternative lists.
  Existing spell ranks/activation states and casting resources are preserved.
- `UpgradeTreeWindow` is the GM editor and shared character viewer; `UpgradeTreeView`
  lays out fixed 48-pixel icons in adaptive vertical branch bands. Headers replace
  per-node branch names. All links use yellow orthogonal channels; same-row, backwards
  and skipped-tier dependencies route through outer gutters without crossing cards.
  Tier gaps and section widths grow with link/child counts. Parent/children edits use
  a cloned candidate graph, validated before replacing the draft. Minimum levels are
  derived, not independently editable. Ctrl+/Ctrl- work anywhere in either tree dialog,
  including numpad keys; one dialog-level handler follows the active slider on refresh.
  No separate history branch.
  Uploaded pictures use campaign-relative `images/upgrades` paths. The generic entity form
  intentionally hides tree definitions and earned ledgers to avoid bypassing validation.
  Player profiles are read-only; player level-up proposals require host validation and GM approval.
- Targeted tests: `UpgradeRulesTest`, `UpgradeTreeViewTest`, `BundledCampaignDataTest`,
  `RulesTest`, `FeatureRulesTest`, `SheetValuesTest`, `SessionSnapshotTest`.

### Personal features

Character-specific features live in `PlayerCharacter.personalFeatures`, not the class or
spell list. `FeatureRules.features` combines eligible class and personal features for
combat, PDF and LAN consumers. Recognised names use existing mechanical hooks; other
names remain passives. Historical upgrade migration also recognises personal training.
`Reward.features` holds earned feat snapshots, included by `FeatureRules.features`
alongside personal/class training. `ClassFeature.usesPerRest` enables a GM-resolved
counter for unknown feature names; `shortRestRecharge` selects short versus long rest.
Counter IDs use a name-derived UUID and recharge prefix; snapshots deep-copy the fields.
Recognized feature names retain their existing mechanical hooks. GM tree saves require
a feat or spell on every node, while older/custom numeric-only definitions remain readable.
`support-encore` and `pit-guardian` recharge on short rests; map confirmation delegates
unmodelled reaction/ally/success conditions to the GM. Inspiration effects record their
giver in `source`; a fresh grant replaces the old marker rather than stacking dice.
Encore consumes only its giver's marker, requires conscious participants and missing HP,
and heals proficiency without refunding Inspiration. Throws are manual counters, not
automated attacks or movement. Targeted coverage: `PersonalFeaturesTest`.

### Player level-up proposals

`UpgradeRequests` validates detached, campaign-schema-aware drafts against current class
trees. Ability allocation is +2 at standard ASI levels (including fighter 6/14 and rogue 10),
capped at 20; tree rewards still follow the GM's definitions. Proposals cannot set arbitrary
HP, resources, XP or spells. Existing manual skill bonuses are preserved.

LAN `/api/chat` and the existing encrypted Firebase chat relay carry `upgrade-options`,
`upgrade-submit`, `upgrade-accept` and `upgrade-decline` commands. Identity comes from the
authenticated connection, never the payload. Only the GM may decide requests.
No new public Firebase path or rules deployment is needed.

The host persists `upgrade-requests.json` outside player snapshots. Acceptance journals an
`applying` decision before saving the character; the new unlock's `sourceRequestId` is the
receipt used to recover interrupted approvals without granting rewards twice.
`JsonRepository.updateIfUnchanged` protects concurrent HP/XP changes, and normal saves
reject stale editors that would erase approval receipts. Character/class-tree revision
checks reject stale proposals; declined requests never write the roster.

`UpgradeRequestsUi` provides desktop proposals, editable GM review and inbox badges.
The mobile sheet uses the same server-calculated options and preserves its form while
chat/sheet polling continues. Approved changes reach LAN sheets through the existing
watcher; desktop GM approval also republishes a running internet session's player snapshot.
Coverage: `UpgradeRequestsTest`, `UpgradeRequestsUiTest`, `LanSessionServerTest`.

### Hosting sessions

- **📡 Host Session** (`ui/scenes/OnlineSessionScene`) has a local-network card and an
  internet (Firebase) card.
- Everything sent to players goes through `SessionSnapshot.capture`, which drops GM-only
  catalogues (NPCs, monsters, beasts, maps, places, books, ingredients). It sends items, spells
  and effects only when a character references them, and it strips password hashes.
- `com.dnd.lan.LanSessionServer` uses the JDK's `jdk.httpserver`, so it adds no new library.
  - It listens on port 8765, or the next free port.
  - A 1-second watcher fingerprints the campaign's player and world JSON files and pushes the
    new sheet over Server-Sent Events. Send SSE and JSON with a non-indenting writer.
  - Only characters with a password can sign in. Five wrong passwords lock that IP out for
    60 s. Session tokens live in memory and are cleared on stop.
  - The server is stopped when the app closes or the campaign changes
    (`CliSession.setCampaignContext`).
- Browser strings live in `LanSessionServer.LABELS`, a Java array, so `extract_strings.py`
  catalogues them. They are translated on the server with `UiTranslator.text` and served by
  `/api/info`. Keep visible text out of `sheet.html` and add it to `LABELS` instead.
- Tests: `LanSessionServerTest`, `SessionSnapshotTest`.

### Web companion (live maps for players)

- `com.dnd.web` holds an opt-in HTTP and SSE server. It has no JavaFX dependency, so a later headless `--host` mode can reuse it.
  - It binds to `127.0.0.1:8787` and is exposed through a user-run Cloudflare tunnel.
  - Players log in with a single-use nonce they write to `companionLogins` under their own Firebase sign-in; their ID token never reaches the host. The record's `hostUrl` must equal the live `companionHost/url`. It streams per-character, visible-only map projections.
  - It serves no pages or Firebase config: sign-in and the player client live on one fixed web origin (`CompanionHosting.webOrigin`: `webOrigin` in `cloud.properties`, currently `https://almerion-tabletop.web.app`, else `https://<projectId>.web.app`; override `-Ddnd.companion.webOrigin`), and CORS allows only that origin, without credentials.
- The UI is `ui/scenes/WebCompanionWindow`, reached from **DM menu → 🌐 Live maps on the web**.
  - Hosting is allowed only for app admins (`hostingAdmins`) or when `hostingPolicy/anyGm` is set. The Firebase rules enforce this.
  - The server stops when the app closes or the campaign changes (`CompanionHost.stopUnlessFor`).
- The contract, hosting setup and policies are in `Documentation/web-companion-server.md`.
- Tests: `CompanionServerTest`, `CompanionPartsTest`, and the emulator `cloud-rules.mjs`.
  - `SyntheticCompanionServer` (test scope) runs a synthetic server for web-client interop testing.

---

## 8. Building the Windows installer

```powershell
.\packaging\build-windows-installer.ps1              # tests + jar + EXE installer
.\packaging\build-windows-installer.ps1 -SkipTests
.\packaging\build-windows-installer.ps1 -Type app-image   # portable folder, no WiX needed
```

- Needs JDK 21 (`jpackage`) and Maven on `PATH`. WiX Toolset 3.14 is downloaded automatically to
  `%LOCALAPPDATA%\wix314` if it's missing.
- Output: `target\installer\Almerion-<version>.exe` and
  `almerion.jar` (the update payload).
- The installer bundles a Java runtime and runs `com.dnd.boot.Launcher` with up to 2 GB of heap.
  It uses `--win-per-user-install` without a directory chooser so the app, Start-menu entry and
  optional desktop shortcut stay in the installing account's profile.
- **Never change the installer's upgrade UUID.** Windows relies on it to upgrade in place within
  the same install scope. A per-user installer does not remove an older all-users installation.
  `InstallScope` detects a running copy under Program Files and `InstallScopePrompt` shows a
  startup notice with the switch steps until it is dismissed (`data/install-scope-notice-dismissed`).

---

## 9. Publishing a release and self-update

1. Bump `<version>` in `pom.xml`.
2. Write user-facing UTF-8 notes in `src/main/resources/patch-notes/<version>.txt` for
   that exact version. Describe only changes actually included in the release. Maven's
   validate phase rejects missing or blank notes, including when tests are skipped.
3. Build the installer (see above). Its version must match `pom.xml`.
4. Create a GitHub release tagged `v<version>` and attach **both** the `.exe` and
   `almerion.jar`.

Installed apps check the latest release on start and ignore drafts and pre-releases.
On the first launch of each packaged version, its bundled notes appear once; acknowledgement
is stored locally under the app data folder. Fresh installations also see the current notes.

- If only the jar is needed, they download it into `app\`, verify it, and switch on restart.
- Old installs look for the asset by its old name, find none, and are offered the installer.
  The installer replaces the old install in place only if both use the same install scope.
- If the release has no jar, or the new jar needs libraries the installed app doesn't have (from
  its manifest `Class-Path`), they ask the user to run the new installer instead.
- Running from source never updates.

---

## 10. Conventions

- Java 21, JUnit 4. Tests live in `src/test/java`, and UI tests start the JavaFX toolkit headless.
- Java sources use **CRLF** line endings.
- Keep entity JSON backwards-compatible: unknown or deleted ids are shown as `(missing)` and are
  never dropped.
- Never commit `data/auth/*`, personal campaigns or secrets.
- Product text says **Game Master (GM)**, never another publisher's trademarks. Bundled content
  must be SRD 5.1/5.2 (CC-BY-4.0) or original. Storyline notes use `[GM NOTE]`; `[DM NOTE]` is still
  read for older files.
- UI text is English in code. Mark user-authored text nodes with `UiTranslator.skip(node)` so
  they are never translated.
- Third-party material must be listed in `THIRD-PARTY-NOTICES.md`. Libraries must allow
  commercial use (Apache, MIT, BSD, EPL/EDL, GPL with Classpath Exception).

---

## 11. Translations

The UI is translated at runtime by `UiTranslator`, which walks every window and swaps displayed
text using the dictionaries in `src/main/resources/i18n/<code>.json`. There is no online
translation service. `Language` lists only languages whose dictionary is present.

Dictionary keys are the English text, in two forms:

- **Exact:** digits become `{0}`, `{1}`… (`"Level {0}": "Stufe {0}"`).
- **Patterns** for text built with `+` or `String.format`: each variable part is `{A}`, `{B}`…
  (`"Needs {A} XP (has {B})"`). Captured values are translated too when they are known strings.

Missing keys fall back to English, and a translation that drops a placeholder is ignored
(`TranslationServiceTest` checks every shipped file).

### How the dictionaries are made

Translation happens **at build time, never in the app**. `tools/i18n/translate.py` uses
[Argos Translate](https://github.com/argosopentech/argos-translate) (MIT licence, models
MIT/CC0), which runs fully offline on your machine. Only the finished JSON files ship; the
translator and its models are not part of the app or the installer.

- The installer script runs it automatically before Maven (skip with `-SkipTranslations`).
- It is incremental: existing translations are kept, only new strings are translated, and
  strings that no longer exist in the code are dropped. `--force` re-translates everything.
- Placeholders are protected. If the model still loses one, the string stays English. Such strings
  are listed in `tools/i18n/kept-english/<code>.json` and not retried until `--force`.
- **Fixes:** put corrected translations in `tools/i18n/overrides/<code>.json`
  (`{"Apply": "Anwenden"}`). Overrides always win and survive re-translation.
- **Georgian (`ka`)** has no Argos model, so its file is maintained by hand/AI. The tool never
  writes it; `--check` reports what it is missing.

```powershell
python -m venv tools\i18n\.venv                                  # first time only
tools\i18n\.venv\Scripts\pip install -r tools\i18n\requirements.txt
$env:PYTHONIOENCODING = "utf-8"
tools\i18n\.venv\Scripts\python tools\i18n\translate.py              # all languages (~3 min each first time)
tools\i18n\.venv\Scripts\python tools\i18n\translate.py --lang de,fr # only some
tools\i18n\.venv\Scripts\python tools\i18n\translate.py --check      # report missing strings
python tools\i18n\extract_strings.py --missing ka                     # keys Georgian still lacks
```

The first run downloads each language model (~100 MB) to `%USERPROFILE%\.local\share\argos-translate`.

**Adding a language:** add its row to `Language.build()` (code, English name, native name), add
its Argos code to `ARGOS` in `tools/i18n/translate.py` (or `MAINTAINED_BY_HAND` if Argos lacks
it), run the translator, and list it in `TranslationServiceTest.allPlannedLanguagesShip`.
Right-to-left languages also go in `Language.RIGHT_TO_LEFT`.

---

## 12. Music

`MusicPlayer` uses JavaFX Media (`javafx-media`), which plays MP3, WAV, AIFF and M4A/AAC (not
OGG/FLAC). Tracks are either files copied into the campaign or direct audio URLs downloaded once
to `music/cache/<sha256>.<ext>`. Web-page links (YouTube, Spotify, ...) are rejected by
`AudioSource`, and legacy YouTube entries load as "unsupported".

Starter-pack audio (`resources/music/starter-library.json`) must be **CC0 or CC BY** only, with
every attribution field filled in; `MusicTest` enforces the license allow-list. Never add
NC/ND-licensed audio, Pixabay, Tabletop Audio or YouTube Audio Library material. List new
credits in `THIRD-PARTY-NOTICES.md`. Before a commercial release, consider mirroring the
starter files on your own release assets so third-party links can't break.

The installer has no browser engine any more; jpackage picks up `javafx-media-*-win.jar` from
`target\libs`. The self-updater refuses jars needing new libraries, so this release must be
installed with the new installer once.
