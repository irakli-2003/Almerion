# Web companion server (live maps for players)

Status: **pilot, off by default.** Nothing in this document is deployed. During the pilot only an app admin can host.

A GM hosting a campaign in the desktop app can let players watch a **read-only live map** in a browser. Each player sees only what their assigned character can see.

```mermaid
flowchart LR
  P[Player browser] -- HTTPS --> CF[Cloudflare tunnel]
  CF -- http 127.0.0.1:8787 --> S[CompanionServer in the GM's desktop app]
  S -- verify ID token: Google JWKS --> G[(Google public keys)]
  S -- members, epochs, admin gate --> F[(Firebase RTDB directory)]
  P -- sign-in only --> A[Firebase Auth]
  P -. optional discovery .-> F
```

- Firebase is used only for **sign-in identity** and the existing **campaign directory**.
- Map data never goes to Firebase. It is computed in the desktop app (`CharacterVisibility`) and streamed directly from the GM's laptop.
- The code lives in `com.dnd.web`, which has no JavaFX dependency. A later headless mode (`--host`, not built yet) can reuse it unchanged.

## Who may do what

| Actor | Can |
|---|---|
| App admin, and DM of the campaign | Turn hosting on. Publishes `campaigns/<id>/companionHost`. |
| Any DM of the campaign | Assign or revoke characters for members, in the desktop window. |
| Assigned member, signed in with a verified email | Read the stream and tiles of the characters assigned to them. |
| Anyone else | Read `/api/v1/info` and the static bundle only. |

### The admin gate (enforced by the rules, not the UI)

The gate is in `packaging/firebase-cloud.rules.json` under `almerion-cloud`:

- **`hostingAdmins/<accountKey>: true`**
  - Writable by nobody through the client. Set it in the Firebase console.
  - Readable only by that account.
- **`hostingPolicy/anyGm: true`**
  - Console-only. It relaxes the gate so that any DM can host *their own* campaign.
  - There is no peer or community hosting of other people's campaigns.
- **`campaigns/<id>/companionHost {url, hostKey, startedAtMillis}`**
  - Only a DM of that campaign can write it, and only if they are an admin or `anyGm` is set. Any DM may delete it.
  - `hostKey` must be the writer's own account key.
  - `url` must be `https://<lowercase host>`, with no port, path or user info, up to 200 characters.
  - Reading it inherits the campaign read rule: members only.

The desktop also checks the gate (`CompanionHosting.requireMayHost`) before it starts. Because the rules reject a non-admin's `companionHost` write, a patched client still cannot advertise a link.

## Assignments and membership epochs

- **Where grants live.** Grants are stored on the GM's laptop in `<campaign>/web-companion/assignments.json` (`CharacterAssignments`). Each grant is `(accountKey, epoch, characterId)`.
- **Epochs.** `memberEpochs/<campaignId>/<accountKey>` is a never-deletable counter, committed in `2db063e`. It goes up with every join or accept.
  - A grant is valid only while the member's current `campaigns/<id>/members/<key>.epoch` equals the grant's epoch.
  - So a member who is removed and later re-added needs a fresh grant. This also holds if the member node or the whole campaign was deleted and recreated.
  - Before granting, the window calls `CampaignDirectory.ensureEpoch` so that members who joined before epochs existed get one.
- **Character id policy.**
  - Grants are keyed by the character's stable id.
  - If a character is deleted or its id changes, `retainCharacters` drops the grant within about 10 s, and any open stream closes with `closed: character`.
  - Renaming only the display name keeps the grant.
- **Limit.** An account can hold at most 16 characters per campaign.
- **Revocation.** Revoking a grant, removing a member, a role or epoch change, or a deleted character closes that viewer's stream immediately.
  - The server re-checks membership at most every 5 s while streaming.

## HTTP contract (v0.3, `api: 1`)

Basics:

- Same origin as the bundle, and there is no CORS.
- All JSON is UTF-8. Errors are `{"error": code, "message": text}`.
- The base path is `/api/v1`.

| Method and path | Auth | Response |
|---|---|---|
| `GET /info` | none | `{server:"almerion-companion", api:1, campaignId, campaignName, firebaseProjectId, firebaseDatabaseUrl\|null, firebaseApiKey\|null, hostKey}` |
| `POST /session` | `Authorization: Bearer <Firebase ID token>` and a same-origin `Origin` | `{token, expiresAt, accountKey, username, campaignId}` |
| `DELETE /session` | `Bearer <session token>` | `204` |
| `GET /characters` | session | `{campaignId, characters:[{characterId, name, available}]}` |
| `GET /characters/{characterId}/stream` | session | `text/event-stream` (see below) |
| `GET /characters/{characterId}/tiles/{x}/{y}.png` | session | 48×48 PNG of one **currently visible** cell, `Cache-Control: private, no-store` |

**ID token check.** The server verifies the ID token locally:

- The signature is RS256, against Google's securetoken JWKS (`kid` must match).
- `aud` is the project id, and `iss` is `https://securetoken.google.com/<project>`.
- `exp`, `iat` and `auth_time` are checked with 5 min of clock skew. `sub` must be non-empty.
- `email_verified` must be true.

The uid is then resolved through `accountKeys/<uid>` to an account key, and the server requires `campaigns/<id>/members/<key>` with an `epoch` of at least 1.

**Sessions.**

- A session lasts 60 min at most, or 15 min idle with no open stream.
- Each account can have up to 8 sessions, with 4 streams per session.
- Renewal: `POST /session` again with a fresh ID token.

**Identifiers.**

- `characterId` is the base64url form of the internal character id: `[A-Za-z0-9_-]{1,128}`, with no padding.
- Stream `streamId` and cell `art` values match `[A-Za-z0-9_-]{1,32}`.
- Token ids are opaque and match `[A-Za-z0-9]{1,16}` (for example `t3`). They are stable only within one `streamId`.

**Errors.**

| Status | Code | Meaning |
|---|---|---|
| 400 | `bad_request` | Malformed path, method or body |
| 401 | `unauthenticated` | No token, or a bad or expired one |
| 403 | `unverified`, `not_member`, `forbidden_origin` | Signed in but not allowed |
| 404 | `not_assigned`, `not_found` | No grant, or not visible |
| 413 | `payload_too_large` | Request body over 16 KiB |
| 421 | — | Unknown `Host` |
| 429 | `rate_limited` | Includes `Retry-After: 10` |
| 503 | `unavailable` | Directory unreachable, or server stopping |

### Stream

Read the stream with `fetch` and stream the body. EventSource cannot send `Authorization`. An empty SSE comment (`:`) arrives every 15 s as a keep-alive.

```
event: snapshot
data: {"streamId":"…","seq":1,"map":{"name":"…","width":W,"height":H,"cellSize":48},
       "cells":[{"x":0,"y":0,"t":"NORMAL","b":false,"art":"…"|null}],
       "tokens":[{"id":"a:…","label":"Aria","x":1,"y":2,"kind":"player","self":true}]}

event: delta
data: {"streamId":"…","seq":N,"reveal":[cell…],"hide":[{"x","y"}],"upsert":[token…],"remove":["id"…]}

event: status
data: {"state":"unavailable","reason":"not_on_map"}

event: closed
data: {"reason":"revoked"}
```

**Fields.**

- Every field is always present, and arrays may be empty. Only `art` can be `null`, which means there is no artwork, so draw the terrain colour.
- `width` and `height` are cell counts, at most 128. The origin is the top-left corner, with `0 ≤ x < width` and `0 ≤ y < height`.
- `t` is the terrain enum name: `NORMAL`, `DIFFICULT`, `WATER` or `CLIMB`. Treat unknown values as `NORMAL`.
- `b` is true when the cell blocks sight.
- `kind` is one of `player`, `npc`, `monster`, `beast`, `item` or `entity`. Treat unknown values as `entity`.
- `self` marks the viewer's own token.
- Labels are up to 64 characters. Only player tokens carry a name; everything else carries a generic kind label. GM notes and hidden names are never sent.
- Only visible cells and tokens on visible cells are sent.

**Ordering.**

- `seq` starts at 1 for each `streamId` and goes up by exactly 1 on every snapshot or delta. Apply events in order.
- A new `streamId` (for example after a map or scene change) always starts with a snapshot. Discard the old state when it arrives.
- Changes larger than 4096 entries are sent as a mid-stream snapshot with the next `seq`.

**Size bounds.**

- A map is at most 128×128 and shows at most 512 visible tokens, so the worst-case snapshot is about 1.6 MB, under the 2 MiB event cap.
- A larger map produces `status map_too_large`. More tokens produce `too_many_tokens`. Reconnecting never loops.

**Status and reconnection.**

- **`status unavailable` is not terminal.** Keep the stream open and clear the display. A snapshot follows when the view is available again.
  - The reasons are `not_on_map`, `ambiguous_token`, `sight_not_configured`, `sight_unavailable`, `map_too_large`, `too_many_tokens` and `directory_unavailable`.
- **When to reconnect:** only on a seq gap, a dropped connection, or `closed shutdown`.
  - Use backoff of at least 2 s, then 4 s, and so on, up to 30 s.
  - A reconnect always starts with a new snapshot. There is no replay.
- **`closed` reasons:**
  - `revoked`, `membership` and `character` are final. Stop and show the message.
  - `expired`: renew the session, then reconnect.

### Tiles (map images)

- The full map image never leaves the laptop. Each tile is rendered server-side from the map's art layers for **one visible cell**.
- A request for a cell that is not visible gets 404, even if it was visible before.
- `art` is a content version. Cache tiles in memory under `(streamId, x, y, art)`.

### Origin, CSP and static bundle

- **Allowed hosts.** The server binds to `127.0.0.1` only. It accepts `Host` values of `127.0.0.1:<port>`, `localhost:<port>` and the published tunnel host.
- **Origin.** `Origin`, when present, must be the same as the host. `POST /session` requires it.
- **Bundle.** The static web client is served from the configured bundle folder, with `index.html` as the fallback for extensionless paths.
  - Traversal is rejected: `..`, `\`, `:`, NUL, and encoded dots or backslashes.
  - If no bundle is configured, a placeholder page is served.
- **CSP:**
  `default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' blob: data:; connect-src 'self' https://identitytoolkit.googleapis.com https://securetoken.googleapis.com [<rtdb origin> wss://<rtdb host>]; frame-ancestors 'none'; base-uri 'none'; form-action 'none'`
  - The RTDB origin is added only when the app's `cloud.properties` `databaseUrl` is a valid `*.firebaseio.com` or `*.firebasedatabase.app` URL.
  - With the RTDB origin, the bundled client can read the directory (for example `userCampaigns`) with the player's own sign-in. `/info` exposes the same public config.
  - Only email/password Firebase Auth fits this CSP. Google popup sign-in would need extra origins.
- **Other headers:** `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer` and `X-Frame-Options: DENY`.

**Rate limits.**

- 60 API requests per IP, refilling at 1 per second.
- 10 session creations per IP per minute.
- Up to 256 sessions in total.
- Behind cloudflared the IP comes from `CF-Connecting-IP`, and only for loopback peers.

Tokens are never logged.

### Discovery from the website

The directory lives under `almerion-cloud/` in the database configured by `cloud.properties`:

- **`userCampaigns/<accountKey>/<campaignId>: "DM"|"PLAYER"`**
  - Readable only by the owner. Resolve the account key first from `accountKeys/<uid>`, which is also readable only by its owner.
- **`campaigns/<campaignId>`**
  - Readable by members only, and includes `companionHost`.
  - A player can read their own `members/<key>` (including `epoch`) even without campaign read. This means a removed player gets a permission error on the campaign rather than data.
- **Live link.** If `companionHost.url` exists, show "Live now — Join" and open that URL. Otherwise show "GM is offline".
  - The link is cleared when hosting stops. A stale link fails `GET /info`, which should be treated as offline.

## Hosting on the GM's laptop

These steps are for **the hosting laptop**, not a development machine.

1. **Ask the app admin to enable hosting for your account.**
   - In the Firebase console → Realtime Database, set `almerion-cloud/hostingAdmins/<yourAccountKey>` to `true`.
   - Deploying the rules with this gate is a separate, user-approved step.
2. **Install cloudflared** from Cloudflare's official download page. The app links to it but does not download it. Add it to PATH, or use **Locate cloudflared…**.
3. **Disable sleep while plugged in.** The app does not keep the system awake.
4. **Start hosting.**
   - In the app, open **DM menu → People & communication → 🌐 Live maps on the web**.
   - Pick the map, choose **Quick tunnel**, and turn on **Host live maps**.
   - The panel shows the `https://….trycloudflare.com` link, the server and tunnel state, and connected players. Each player has **Disconnect** and **Revoke**.
   - Hosting never starts automatically.
5. **Tunnel options.**
   - **Quick tunnel:** the URL changes on every start. The app republishes it automatically, and restarts a dropped tunnel up to 5 times.
   - **Own address:** for a tunnel you run yourself, such as a named tunnel on your domain. Enter its `https://` origin.
6. **Stopping.** Turning the toggle off, closing the app or switching campaign stops the server and tunnel and clears the published link. If players are connected, the app asks first.

## Development and tests

- **Unit and server tests:**

  ```
  mvn -q test -Dtest=CompanionServerTest,CompanionPartsTest
  ```

  - These use synthetic RSA-signed tokens, an in-memory directory and real HTTP on `127.0.0.1`.
  - They make no Firebase or tunnel calls.
- **Rules tests:**
  - Start the Firebase database emulator on `127.0.0.1:19190`, then run `node src\test\firebase\cloud-rules.mjs`.
  - These cover the hosting gate and the epoch ledger.
- **Synthetic interop server:** a 12×8 map where Aria walks east, a monster appears, and Bram is `not_on_map`. Run:

  ```
  mvn -q -o test-compile dependency:build-classpath -Dmdep.outputFile=target\cp.txt -Dmdep.includeScope=test
  java -cp "target\classes;target\test-classes;<contents of target\cp.txt>" com.dnd.web.SyntheticCompanionServer 8787 <bundle dir>
  ```

  - It prints synthetic ID tokens for alice (assigned two characters), bob (a member with no grants), carol (an outsider) and an unverified alice.
  - Those tokens are accepted only by that process. Stop it with Ctrl+C.

## Known limitations (pilot)

- Membership is polled, with at most a 5 s delay, rather than pushed. The assignments file is trusted local state on the GM's laptop.
- There is no QR code, no in-app cloudflared download and no keep-awake. Quick-tunnel URLs change on every start.
- There is one hosted campaign per app instance, and one map at a time is projected for all viewers.
- A headless `--host` mode is planned, not built.
