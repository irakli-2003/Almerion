# Web companion server (live maps for players)

Status: **pilot, off by default.** Nothing in this document is deployed. During the pilot only an app admin can host.

A GM hosting a campaign in the desktop app can let players watch a **read-only live map** in a browser. Each player sees only what their assigned character can see.

```mermaid
flowchart LR
  W[Fixed web origin, https://almerion-tabletop.web.app] -- sign-in page and client --> P
  P[Player browser] -- HTTPS, CORS --> CF[Cloudflare tunnel]
  CF -- http 127.0.0.1:8787 --> S[CompanionServer in the GM's desktop app]
  S -- members, epochs, login records, admin gate --> F[(Firebase RTDB directory)]
  P -- sign-in only --> A[Firebase Auth]
  P -- writes login nonce, optional discovery --> F
```

- Firebase is used only for **sign-in identity** and the existing **campaign directory**.
- **Sign-in and the player client live on one fixed, owner-controlled web origin** (Firebase Hosting, `https://almerion-tabletop.web.app`). The GM's laptop serves **only** the API, the stream and tiles, never a page, script or Firebase config. A GM therefore cannot ship a modified sign-in page that captures a player's Firebase tokens.
- The player's Firebase ID token **never leaves the browser**. The host only ever sees a single-use nonce that the player wrote to the directory under its own sign-in (see *Login*).
- Map data never goes to Firebase. It is computed in the desktop app (`CharacterVisibility`) and streamed directly from the GM's laptop.
- The code lives in `com.dnd.web`, which has no JavaFX dependency. A later headless mode (`--host`, not built yet) can reuse it unchanged.

## Who may do what

| Actor | Can |
|---|---|
| App admin, and DM of the campaign | Turn hosting on. Publishes `campaigns/<id>/companionHost`. |
| Any DM of the campaign | Assign or revoke characters for members, in the desktop window. |
| Assigned member, signed in with a verified email | Read the stream and tiles of the characters assigned to them. |
| Anyone else | Read `/api/v1/info` and the script-free landing page only. |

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
  - **Epoch is optional for compatibility with 1.4.6 clients**, which create members (campaign create, invite accept, application accept) and rewrite them on role changes without `epoch`. Such a member, or one whose epoch a 1.4.6 role change stripped, fails closed: no companion login (needs `epoch ≥ 1`) and no grant matches. An epoch can be added only through the ledger, as exactly ledger+1, so old grants never revive.
  - Before granting, the window calls `CampaignDirectory.ensureEpoch`, which stamps ledger+1 on members without an epoch (legacy or 1.4.6 joins).
- **Character id policy.**
  - Grants are keyed by the character's stable id.
  - If a character is deleted or its id changes, `retainCharacters` drops the grant within about 10 s, and any open stream closes with `closed: character`.
  - Renaming only the display name keeps the grant.
- **Limit.** An account can hold at most 16 characters per campaign.
- **Revocation.** Revoking a grant, removing a member, a role or epoch change, or a deleted character closes that viewer's stream immediately.
  - The server re-checks membership at most every 5 s while streaming.

## HTTP contract (v0.3, `api: 1`)

Basics:

- Browsers call the API **cross-origin** from the fixed web origin (`webOrigin`). See *Origin, CORS and CSP*.
- All JSON is UTF-8. Errors are `{"error": code, "message": text}`.
- The base path is `/api/v1`.

| Method and path | Auth | Response |
|---|---|---|
| `GET /info` | none | `{server:"almerion-companion", api:1, campaignId, campaignName, hostKey, hostUrl\|null, webOrigin}` (no Firebase config) |
| `POST /session/challenge` | `Origin: <webOrigin>`, empty body | `{nonce, expiresAt, campaignId, hostKey, hostUrl, loginPath}`; `503 host_offline` while no public URL is published |
| `POST /session` | JSON body `{accountKey, nonce}` (exactly these two keys), `Origin: <webOrigin>`, **no** `Authorization` header | `{token, expiresAt, accountKey, username, campaignId}` |
| `DELETE /session` | `Bearer <session token>` | `204` |
| `GET /characters` | session | `{campaignId, characters:[{characterId, name, available}]}` |
| `GET /characters/{characterId}/stream` | session | `text/event-stream` (see below) |
| `GET /characters/{characterId}/poll[?cursor=<c>]` | session | `{cursor, events:[{event, data}]}` long poll (see *Long poll*) |
| `POST /characters/{characterId}/highlight` | session, `Origin` | body `{x, y, width, height}` in cells; `204`. Replaces the turn's highlight; `409 not_your_turn` unless the latest view has `turn.yours` |
| `DELETE /characters/{characterId}/highlight` | session, `Origin` | `204`, removes the highlight |
| `GET /free-characters` | session without a character | `{characters:[{characterId, name, race, className, level}]}` (see *Free characters*) |
| `GET /free-characters/{characterId}` | session without a character | Read-only sheet, same shape as the LAN sheet plus `description` and `backstory` |
| `GET /free-characters/{characterId}/portrait` | session without a character | Image, at most 8 MiB |
| `GET /characters/{characterId}/tiles/{x}/{y}.png` | session | 48×48 PNG of one **currently visible** cell, `Cache-Control: private, no-store` |

**Login (nonce, no ID token).** Fixes a token-replay risk: a Firebase ID token is valid for the whole project, so a host that received one could replay it to another host or to the RTDB REST API for up to an hour.

1. The client calls `POST /session/challenge`. The server returns a random 256-bit `nonce` (base64url, 43 characters), single use, valid 60 s, bound to the hosted campaign and host. At most 512 challenges are outstanding; the endpoint is rate-limited per client address.
2. With its own Firebase sign-in, the client writes
   `almerion-cloud/companionLogins/<campaignId>/<accountKey>` = `{nonce, hostKey, hostUrl, createdAt: {".sv": "timestamp"}}`.
   **Take `campaignId`, `accountKey`, `hostKey` and `hostUrl` from what the client itself resolved in Firebase** (`campaigns/<id>/companionHost` of the campaign the player chose, and the exact `url` string it is calling), never from the challenge; only `nonce` comes from the host. If the challenge's values differ, stop. Cloud rules accept the write only when:
   - the writer is signed in with a verified email and `accountKeys/<auth.uid>` is `<accountKey>`;
   - `campaigns/<campaignId>/members/<accountKey>.epoch` is at least 1;
   - `hostKey` equals `campaigns/<campaignId>/companionHost/hostKey` and that account is a DM of the campaign (so hosting must be live);
   - `hostUrl` equals `campaigns/<campaignId>/companionHost/url` exactly (string compare, at most 200 characters; no trailing slash). A host that relays another campaign's nonce or hostKey cannot make the record match its own URL;
   - `nonce` matches `^[A-Za-z0-9_-]{43}$`, `createdAt` is exactly the server timestamp, and there are no other fields.
   Only the host DM named in the record (and in `companionHost`) may read it, and only that host or the owner may delete it. Nobody can list `companionLogins/<campaignId>`.
3. The client calls `POST /session` with `{accountKey, nonce}`. The server removes the nonce from its outstanding set (whatever the outcome), reads and deletes the record with the GM's own sign-in, and requires: the record's nonce equals the challenge, `hostKey` equals this host, `hostUrl` equals this server's currently published public origin, `createdAt` is within the challenge window (±30 s clock skew), and then a fresh read of `campaigns/<id>/members/<key>` with `epoch ≥ 1`.

A request that carries an `Authorization` header is rejected with `400 bad_request`: never send the ID token to a host. Failed logins consume the nonce; start again from step 1.

**Sessions.**

- A session lasts 60 min at most, or 15 min idle with no open stream.
- Each account can have up to 8 sessions, with 4 streams per session.
- Renewal: run the login again (challenge, record write, `POST /session`).

**Identifiers.**

- `characterId` is the base64url form of the internal character id: `[A-Za-z0-9_-]{1,128}`, with no padding.
- Stream `streamId` and cell `art` values match `[A-Za-z0-9_-]{1,32}`.
- Token ids are opaque and match `[A-Za-z0-9]{1,16}` (for example `t3`). They are stable only within one `streamId`.

**Errors.**

| Status | Code | Meaning |
|---|---|---|
| 400 | `bad_request` | Malformed path, method or body |
| 401 | `unauthenticated` | No session token, or a bad or expired one |
| 401 | `invalid_login` | Unknown, expired, replayed or mismatched nonce, or no matching login record |
| 403 | `not_member`, `forbidden_origin` | Not a current member, or wrong origin |
| 403 | `has_character` | Free characters are only for members without a character |
| 404 | `not_assigned`, `not_found`, `not_available` | No grant, not visible, or the character is taken |
| 409 | `not_your_turn` | Only the player whose turn it is may highlight |
| 409 | `poll_busy` | Another poll on the same cursor is still waiting |
| 410 | `stream_gone` | Unknown, expired, replaced or closed poll cursor; open a new one |
| 413 | `payload_too_large` | Request body over 16 KiB |
| 421 | — | Unknown `Host` |
| 429 | `rate_limited` | Includes `Retry-After: 10`. Sign-in routes have a small per-address budget; live map routes (`/characters…`: poll, stream, tiles) have a separate generous one (burst 600, 40/s) so a moving token cannot throttle its own viewer into reconnecting |
| 503 | `unavailable` | Directory unreachable, or server stopping |
| 503 | `host_offline` | Challenge requested while no public URL is published (tunnel down or local-only) |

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
- `turn` is `{"yours": bool, "range": [x1,y1,x2,y2,…], "highlight": {x,y,width,height}|null}`. Snapshots always carry it (hosts before 1.5.9 omit it); a delta carries it only when it changed.
  - `yours` is true while the viewer's character is the current combatant of the running battle on this map.
  - `range` lists squares reachable with the remaining movement, and is empty unless `yours`. It is computed only across squares the viewer sees that are not fully dark (`d` < 8), so neither its shape nor its gaps reveal unseen walls or tokens.
  - `highlight` is shown to every viewer, may cover squares they cannot see, and ends with the turn.

**Ordering.**

- `seq` starts at 1 for each `streamId` and goes up by exactly 1 on every snapshot or delta. Apply events in order.
- A new `streamId` (for example after a map or scene change) always starts with a snapshot. Discard the old state when it arrives.
- Changes larger than 4096 entries are sent as a mid-stream snapshot with the next `seq`.

**Size bounds.**

- A map is at most 128×128 and shows at most 512 visible tokens, so the worst-case snapshot is about 1.6 MB, under the 2 MiB event cap.
- A larger map produces `status map_too_large`. More tokens produce `too_many_tokens`. Reconnecting never loops.

**Status and reconnection.**

- **`status unavailable` is not terminal.** Keep the stream open and clear the display. A snapshot follows when the view is available again.
  - The reasons are `not_on_map`, `ambiguous_token`, `sight_unavailable`, `map_too_large`, `too_many_tokens` and `directory_unavailable`. Cells may carry `d` (dim level 1–8) and snapshots/deltas carry `shadows`: flat `[x1,y1,x2,y2,…]` polygons in cell units (≤1024; a delta includes them only when they changed).
- **When to reconnect:** only on a seq gap, a dropped connection, or `closed shutdown`.
  - Use backoff of at least 2 s, then 4 s, and so on, up to 30 s.
  - A reconnect always starts with a new snapshot. There is no replay.
- **`closed` reasons:**
  - `revoked`, `membership` and `character` are final. Stop and show the message.
  - `expired`: renew the session, then reconnect.

### Free characters

A character is free when it has no linked account, no password (a password means the GM is keeping it for someone) and no web grant. Members with no character may read free sheets; once they have one, the routes answer `403 has_character`. GM notes are stored outside characters and are never part of a sheet.

### Long poll

Cloudflare quick tunnels (`*.trycloudflare.com`) do not deliver Server-Sent Events, so players behind one never received a snapshot. The poll endpoint carries the same events over ordinary short requests. Clients should use it first; hosts before 1.5.0 answer `404 not_found`, and the client then falls back to `/stream`.

- `GET /characters/{id}/poll` opens a view and returns at once with `{"cursor":"…","events":[…]}`. Each event is `{"event": name, "data": object}`; names and data are exactly the stream events above.
- `GET /characters/{id}/poll?cursor=<cursor>` waits up to 20 s for the next events. An empty `events` array is the keep-alive; poll again straight away. Use a client timeout of at least 35 s.
- A cursor is a random 32-character base64url handle bound to the session and character. Only one request per cursor may wait at a time (`409 poll_busy`).
- A view not polled for 60 s is dropped. Opening a new view for the same character in the same session replaces the old one. Both, and a delivered `closed` event, make the cursor answer `410 stream_gone`: open a new view, which starts with a fresh snapshot.
- Poll views count toward the stream limits. A response holds at most 4 MiB; remaining events wait for the next poll.
- Apply the same ordering, status and `closed` rules as the stream.

### Tiles (map images)

- The full map image never leaves the laptop. Each tile is rendered server-side from the map's art layers for **one visible cell**.
- A request for a cell that is not visible gets 404, even if it was visible before.
- `art` is a content version. Cache tiles in memory under `(streamId, x, y, art)`.

### Origin, CORS and CSP

- **Allowed hosts.** The server binds to `127.0.0.1` only. It accepts `Host` values of `127.0.0.1:<port>`, `localhost:<port>` and the published tunnel host; anything else gets 421.
- **Web origin.** Exactly one browser origin may call the API: `webOrigin`: `webOrigin` from `cloud.properties` (`https://almerion-tabletop.web.app`), else `https://<projectId>.web.app` (projectId from `cloud.properties` `databaseUrl`), overridable with `-Ddnd.companion.webOrigin=https://…` (https only). `http://127.0.0.1:<port>` or `http://localhost:<port>` is accepted only in synthetic/test mode.
- **Origin check.** A request with an `Origin` header must carry exactly `webOrigin`, otherwise `403 forbidden_origin` (no CORS headers). Requests without `Origin` are allowed only for `GET`/`HEAD` (non-browser tools). Fetch tiles with `fetch` and `Authorization`, not `<img src>`.
- **CORS.** Allowed responses carry `Access-Control-Allow-Origin: <webOrigin>`, `Vary: Origin` and `Access-Control-Expose-Headers: Retry-After`. **No credentials**: no cookies, no `Access-Control-Allow-Credentials`; the session token travels only in `Authorization: Bearer`.
- **Preflight.** `OPTIONS /api/v1/...` from `webOrigin` with `Access-Control-Request-Method` in `GET, POST, DELETE` and requested headers within `authorization, content-type` returns `204` with `Access-Control-Allow-Methods: GET, POST, DELETE`, `Access-Control-Allow-Headers: Authorization, Content-Type` and `Access-Control-Max-Age: 600`. Anything else returns `403 forbidden_origin`.
- **No pages.** `GET /` returns a small script-free page linking to `webOrigin`; every other non-API path returns 404. There is no static bundle, no file serving and no Firebase config on the host.
- **CSP** on every response: `default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'`. The web origin's own hosting config sets the client CSP (it needs `connect-src` for Firebase Auth, the RTDB and the `https://*.trycloudflare.com` or configured host origins).
- **Other headers:** `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer` and `X-Frame-Options: DENY`.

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
- **Live link.** If `companionHost.url` exists, show "Live now — Join" on the web origin and call that host's API from there (the host URL itself is not a page to open). Otherwise show "GM is offline".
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
   - Pick the map, choose **Quick tunnel**, and turn on **Host live maps**. Use **Stop hosting** (or turn the toggle off) to stop sharing; you are asked first if players are watching.
   - The panel shows the `https://….trycloudflare.com` host address, the server and tunnel state, and connected players. Players go to the web origin and join from the campaign page; the host address on its own only shows a link there. Each player has **Disconnect** and **Revoke**.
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

  - These use an in-memory directory with synthetic login records and real HTTP on `127.0.0.1`.
  - They make no Firebase or tunnel calls.
- **Rules tests:**
  - Start the Firebase database emulator on `127.0.0.1:19190`, then run `node src\test\firebase\cloud-rules.mjs`.
  - These cover the hosting gate, the epoch ledger and `companionLogins` (owner-only, member-only, verified-only, strict format, `hostUrl` bound to the live `companionHost/url`, host-only read).
- **Synthetic interop server:** a 12×8 map where Aria walks east, a monster appears, and Bram is `not_on_map`. Run:

  ```
  mvn -q -o test-compile dependency:build-classpath -Dmdep.outputFile=target\cp.txt -Dmdep.includeScope=test
  java -cp "target\classes;target\test-classes;<contents of target\cp.txt>" com.dnd.web.SyntheticCompanionServer 8787 http://127.0.0.1:5173
  ```

  - Accounts: alice (assigned two characters), bob (a member with no grants), carol (an outsider), gm (the host).
  - The second argument is the only origin CORS allows (your web client's dev server; default `http://127.0.0.1:5173`). The host's own URL is `http://127.0.0.1:<port>`.
  - There is no Firebase, so the player's login-record write is simulated: after `POST /api/v1/session/challenge`, type `login <accountKey> <nonce> [hostUrl]` into the process's console (`hostUrl` defaults to the host's own URL; pass another to test rejection), then `POST /api/v1/session` with `{accountKey, nonce}`. Stop it with Ctrl+C.

## Known limitations (pilot)

- Membership is polled, with at most a 5 s delay, rather than pushed. The assignments file is trusted local state on the GM's laptop.
- There is no QR code, no in-app cloudflared download and no keep-awake. Quick-tunnel URLs change on every start.
- There is one hosted campaign per app instance, and one map at a time is projected for all viewers.
- A headless `--host` mode is planned, not built.
