import { readFileSync } from "node:fs";
import assert from "node:assert/strict";

const base = new URL(process.env.FIREBASE_DATABASE_EMULATOR_URL || "http://127.0.0.1:19190");
assert.equal(base.protocol, "http:");
assert.equal(base.hostname, "127.0.0.1");
const ns = "demo-almerion-cloud";
const root = "almerion-cloud";
const rules = JSON.parse(readFileSync(new URL("../../../packaging/firebase-cloud.rules.json", import.meta.url), "utf8"));
const privateRules = JSON.parse(readFileSync(new URL("../../../packaging/firebase-private.rules.json", import.meta.url), "utf8"));
rules.rules["almerion-private"] = privateRules.rules["almerion-private"];
const settings = await fetch(new URL(`/.settings/rules.json?ns=${ns}`, base), {
  method: "PUT", headers: { "Content-Type": "application/json", Authorization: "Bearer owner" },
  body: JSON.stringify(rules)
});
assert.equal(settings.status, 200, await settings.text());
const token = (uid, verified = true, email = `${uid}@example.test`) => {
  const now = Math.floor(Date.now() / 1000);
  const encode = x => Buffer.from(JSON.stringify(x)).toString("base64url");
  return `${encode({ alg: "none", typ: "JWT" })}.${encode({
    aud: ns, iss: `https://securetoken.google.com/${ns}`, sub: uid, user_id: uid,
    iat: now, exp: now + 3600, auth_time: now, email, email_verified: verified,
    firebase: { sign_in_provider: "password", identities: {} }
  })}.`;
};
async function call(actor, method, path, value) {
  const url = new URL(`/${path}.json?ns=${ns}`, base);
  const headers = { "Content-Type": "application/json" };
  if (actor === "admin") headers.Authorization = "Bearer owner";
  else if (actor) url.searchParams.set("auth", actor);
  return fetch(url, { method, headers, ...(value === undefined ? {} : { body: JSON.stringify(value) }) });
}
async function ok(promise) {
  const response = await promise;
  assert.equal(response.status, 200, await response.text());
}
async function denied(promise) {
  const response = await promise;
  assert.ok([401, 403].includes(response.status), `Expected denial: ${response.status} ${await response.text()}`);
}
const set = (a, p, v) => call(a, "PUT", p, v);
const patch = (a, v) => call(a, "PATCH", root, v);
const get = (a, p) => call(a, "GET", p);
const owner = token("owner"), dm = token("codm"), player = token("player"), stranger = token("stranger");
const pending = token("pending"), second = token("second");
const profile = (uid, username = uid) => ({ uid, email: `${uid}@example.test`, username });
const enroll = (uid, username = uid, extra = {}) => patch(token(uid), {
  [`profiles/${username}`]: { ...profile(uid, username), ...extra }, [`accountKeys/${uid}`]: username
});
await ok(set("admin", "", null));
await ok(set("admin", `${root}/reservedNames/old_20_gm`, { email: "migrant@example.test", username: "Old GM" }));
await ok(set("admin", `${root}/claimsByEmail/migrant_40_example_2e_test`, { email: "migrant@example.test", username: "Old GM" }));
await denied(get(stranger, `${root}/claimsByEmail/migrant_40_example_2e_test`));
await ok(get(token("migrant"), `${root}/claimsByEmail/migrant_40_example_2e_test`));
await ok(patch(token("migrant"), {
  "profiles/old_20_gm": profile("migrant", "Old GM"), "accountKeys/migrant": "old_20_gm"
}));
await ok(set("admin", `${root}/reservedNames/unreviewed`, { username: "Unreviewed" }));
await denied(enroll("unreviewed", "unreviewed"));
await ok(set("admin", `${root}/reservedNames/owner`, { email: "owner@example.test", username: "owner" }));
await denied(enroll("stranger", "owner"));
await denied(enroll("owner", "owner", { passwordHash: "must-not-be-uploaded" }));
for (const uid of ["owner", "codm", "player", "stranger", "pending", "second"]) await ok(enroll(uid));
await denied(enroll("owner", "another-name"));
await denied(set(owner, `${root}/profiles/owner/email`, "stranger@example.test"));
await denied(set(owner, `${root}/accountKeys/owner`, null));
await denied(get(null, `${root}/profiles/owner`));
await denied(get(player, `${root}/accountKeys/owner`));
await denied(get(token("unverified", false), `${root}/profiles/owner`));
await denied(set(null, "sessions/legacy-session", "attacker"));
await denied(get(null, "sessions/dnd-directory/users/owner"));
await denied(get(owner, "sessions/dnd-directory/users/owner"));

const member = (username, role = "PLAYER", epoch = 1) => ({ username, role, joinedAtMillis: Date.now(), epoch });
const ledgerOf = async (username, campaignId = "campaign") =>
  (await (await get("admin", `${root}/memberEpochs/${campaignId}/${username}`)).json()) ?? 0;
const joining = async (username, role = "PLAYER", campaignId = "campaign") => {
  const epoch = await ledgerOf(username, campaignId) + 1;
  return { [`campaigns/${campaignId}/members/${username}`]: member(username, role, epoch),
    [`memberEpochs/${campaignId}/${username}`]: epoch };
};
const application = (username, joinCode = "ABC234") => ({ username, joinCode, requestedAtMillis: Date.now() });
const invite = { id: "campaign", name: "Campaign", author: "owner" };
const campaign = {
  ...invite, authorKey: "owner", joinCode: "ABC234", members: { owner: member("owner", "DM") }
};
await denied(patch(owner, {
  "campaigns/campaign": campaign, "joinCodes/ABC234": invite, "userCampaigns/owner/campaign": "DM"
}));
await ok(patch(owner, {
  "campaigns/campaign": campaign, "joinCodes/ABC234": invite, "userCampaigns/owner/campaign": "DM",
  "memberEpochs/campaign/owner": 1
}));
await denied(get(stranger, `${root}/campaigns/campaign`));
await ok(get(stranger, `${root}/campaigns/campaign/id`));
await denied(get(stranger, `${root}/campaigns/campaign/author`));
await ok(get(stranger, `${root}/campaigns/campaign/members/stranger`));
await denied(get(player, `${root}/userCampaigns/owner`));
await denied(get(stranger, `${root}/joinCodes`));
await ok(get(stranger, `${root}/joinCodes/ABC234`));
await denied(set(stranger, `${root}/campaigns/campaign`, { ...campaign, author: "stranger", authorKey: "stranger" }));
await denied(set(stranger, `${root}/campaigns/campaign/members/stranger`, member("stranger", "DM")));
await denied(set(stranger, `${root}/campaigns/campaign/applications/owner`, application("owner")));
await denied(set(player, `${root}/campaigns/campaign/applications/player`, application("player", "WRONG2")));
async function apply(actor, username) {
  await ok(patch(actor, {
    [`campaigns/campaign/applications/${username}`]: application(username),
    [`userApplications/${username}/campaign`]: invite
  }));
}
async function accept(actor, username, role = "PLAYER") {
  await ok(patch(actor, {
    ...await joining(username, role),
    [`campaigns/campaign/applications/${username}`]: null,
    [`userApplications/${username}/campaign`]: null,
    [`userCampaigns/${username}/campaign`]: role
  }));
}
await apply(dm, "codm");
await accept(owner, "codm", "DM");
await Promise.all([apply(player, "player"), apply(pending, "pending"), apply(second, "second")]);
await denied(get(pending, `${root}/campaigns/campaign`));
await ok(get(pending, `${root}/campaigns/campaign/applications/pending`));
await ok(get(pending, `${root}/userApplications/pending`));
await denied(set(dm, `${root}/campaigns/campaign/members/pending`, member("pending", "DM")));
await denied(set(dm, `${root}/campaigns/campaign`, { ...campaign, members: { codm: member("codm", "DM") } }));
await Promise.all([accept(dm, "player"), accept(owner, "second")]);
let current = await (await get(owner, `${root}/campaigns/campaign`)).json();
assert.ok(current.members.player && current.members.second && current.applications.pending);
await denied(set(player, `${root}/campaigns/campaign/members/player/role`, "DM"));
await denied(set(dm, `${root}/campaigns/campaign/members/owner`, null));
await denied(set(owner, `${root}/campaigns/campaign/members/owner`, null));
await denied(set(player, `${root}/campaigns/campaign/name`, "stolen"));
await denied(set(player, `${root}/userCampaigns/player/campaign`, "DM"));
await denied(set(stranger, `${root}/userCampaigns/stranger/campaign`, "DM"));
await ok(patch(owner, {
  "campaigns/campaign/members/second/role": "DM", "userCampaigns/second/campaign": "DM"
}));
await denied(set(dm, `${root}/campaigns/campaign/members/second`, null));

const directed = (inviter, role) => ({ campaignId: "campaign", name: "Campaign", inviter, inviterKey: inviter, role });
const incoming = "campaignInvites/stranger/campaign";
const acceptDirected = async (role) => ({
  ...await joining("stranger", role),
  "userCampaigns/stranger/campaign": role,
  "campaigns/campaign/applications/stranger": null,
  "userApplications/stranger/campaign": null,
  [incoming]: null
});
await denied(set(player, `${root}/${incoming}`, directed("player", "PLAYER")));
await denied(set(dm, `${root}/${incoming}`, directed("codm", "DM")));
await ok(set(dm, `${root}/${incoming}`, directed("codm", "PLAYER")));
await denied(get(player, `${root}/${incoming}`));
await ok(get(stranger, `${root}/${incoming}`));
await denied(set(owner, `${root}/campaigns/campaign/members/stranger`, member("stranger")));
await denied(patch(stranger, await acceptDirected("DM")));
await denied(set(stranger, `${root}/campaigns/campaign/members/stranger`, member("stranger")));
await ok(patch(stranger, await acceptDirected("PLAYER")));
assert.equal(await (await get(stranger, `${root}/${incoming}`)).json(), null);
assert.equal(await (await get(stranger, `${root}/userCampaigns/stranger/campaign`)).json(), "PLAYER");
await ok(patch(stranger, { "campaigns/campaign/members/stranger": null, "userCampaigns/stranger/campaign": null }));
await denied(patch(stranger, await acceptDirected("PLAYER")));
await ok(set(owner, `${root}/${incoming}`, directed("owner", "DM")));
await denied(set(dm, `${root}/${incoming}`, null));
await ok(set(owner, `${root}/${incoming}`, null));
await denied(patch(stranger, await acceptDirected("DM")));
await ok(set(owner, `${root}/${incoming}`, directed("owner", "DM")));
await ok(patch(stranger, await acceptDirected("DM")));
assert.equal(await (await get(stranger, `${root}/userCampaigns/stranger/campaign`)).json(), "DM");
await ok(patch(stranger, { "campaigns/campaign/members/stranger": null, "userCampaigns/stranger/campaign": null }));

// Durable membership epochs: a per-campaign, per-account ledger that only ever moves forward
// and is written atomically with every membership creation.
const epochPath = (u, c = "campaign") => `${root}/memberEpochs/${c}/${u}`;
assert.equal(await ledgerOf("stranger"), 2, "each join of stranger advanced the ledger");
await ok(get(stranger, epochPath("stranger")));
await ok(get(player, epochPath("player")));
await denied(get(player, epochPath("stranger")));
await denied(get(pending, `${root}/memberEpochs/campaign`));
await denied(get(token("stranger", false), epochPath("stranger")));
await ok(get(owner, `${root}/memberEpochs/campaign`));
await ok(get(dm, `${root}/memberEpochs/campaign`));
await ok(set(dm, `${root}/${incoming}`, directed("codm", "PLAYER")));
const rejoin = await acceptDirected("PLAYER");
const stale = { ...rejoin, "campaigns/campaign/members/stranger": member("stranger", "PLAYER", 2) };
delete stale["memberEpochs/campaign/stranger"];
await denied(patch(stranger, stale));
await denied(patch(stranger, { ...stale, "memberEpochs/campaign/stranger": 2 }));
await denied(patch(stranger, { ...rejoin, "campaigns/campaign/members/stranger": member("stranger", "PLAYER", 4),
  "memberEpochs/campaign/stranger": 4 }));
const raced = await Promise.all([patch(stranger, rejoin), patch(stranger, rejoin)]);
assert.equal(raced.filter(r => r.status === 200).length, 1, "only one concurrent join wins");
assert.equal(await ledgerOf("stranger"), 3);
await denied(set(stranger, epochPath("stranger"), 4));
await denied(set(owner, epochPath("stranger"), 4));
await denied(set(owner, epochPath("stranger"), null));
await denied(set(owner, `${root}/memberEpochs/campaign`, null));
await denied(set(owner, `${root}/campaigns/campaign/members/stranger/epoch`, 9));
await ok(set(owner, `${root}/campaigns/campaign/members/stranger`, member("stranger", "PLAYER", 3)));
// A 1.4.6 client rewrites the whole member without its epoch (setRole): allowed, but it fails closed.
await ok(set(owner, `${root}/campaigns/campaign/members/stranger`, { username: "stranger", role: "PLAYER", joinedAtMillis: Date.now() }));
await denied(set(owner, `${root}/campaigns/campaign/members/stranger`, member("stranger", "PLAYER", 3)));
await denied(patch(dm, { "campaigns/campaign/members/stranger/epoch": 3, "memberEpochs/campaign/stranger": 3 }));
await denied(patch(dm, { "campaigns/campaign/members/stranger/epoch": 5, "memberEpochs/campaign/stranger": 5 }));
await ok(patch(dm, { "campaigns/campaign/members/stranger/epoch": 4, "memberEpochs/campaign/stranger": 4 }));
await ok(patch(stranger, { "campaigns/campaign/members/stranger": null, "userCampaigns/stranger/campaign": null }));
await denied(set(stranger, epochPath("stranger"), null));
assert.equal(await ledgerOf("stranger"), 4, "leaving keeps the ledger");
// Memberships created before epochs existed can be stamped once, by a GM, through the ledger.
await ok(set("admin", `${root}/campaigns/campaign/members/legacy`, { username: "legacy", role: "PLAYER", joinedAtMillis: 1 }));
await ok(set(owner, `${root}/campaigns/campaign/members/legacy/role`, "PLAYER"));
await denied(set(player, `${root}/campaigns/campaign/members/legacy/epoch`, 1));
await denied(patch(player, { "campaigns/campaign/members/legacy/epoch": 1, "memberEpochs/campaign/legacy": 1 }));
await denied(set(dm, `${root}/campaigns/campaign/members/legacy/epoch`, 1));
await ok(patch(dm, { "campaigns/campaign/members/legacy/epoch": 1, "memberEpochs/campaign/legacy": 1 }));
await denied(patch(dm, { "campaigns/campaign/members/legacy/epoch": 2, "memberEpochs/campaign/legacy": 2 }));
await ok(set("admin", `${root}/campaigns/campaign/members/legacy`, null));
// The ledger survives deleting and recreating a campaign with the same id.
const scratch = { id: "scratch", name: "Scratch", author: "owner" };
const scratchCampaign = (epoch) => ({ ...scratch, authorKey: "owner", joinCode: "XYZ234", members: { owner: member("owner", "DM", epoch) } });
const createScratch = (epoch) => patch(owner, { "campaigns/scratch": scratchCampaign(epoch), "joinCodes/XYZ234": scratch,
  "userCampaigns/owner/scratch": "DM", "memberEpochs/scratch/owner": epoch });
// A 1.4.6 client creates campaigns without epochs; allowed, and the ledger stays untouched.
const legacyOwner = { username: "owner", role: "DM", joinedAtMillis: Date.now() };
await ok(patch(owner, { "campaigns/scratch": { ...scratch, authorKey: "owner", joinCode: "XYZ234", members: { owner: legacyOwner } },
  "joinCodes/XYZ234": scratch, "userCampaigns/owner/scratch": "DM" }));
assert.equal(await ledgerOf("owner", "scratch"), 0);
await ok(patch(owner, { "campaigns/scratch": null, "joinCodes/XYZ234": null, "userCampaigns/owner/scratch": null }));
await ok(createScratch(1));
await ok(patch(owner, { "campaigns/scratch": null, "joinCodes/XYZ234": null, "userCampaigns/owner/scratch": null }));
assert.equal(await ledgerOf("owner", "scratch"), 1);
await denied(createScratch(1));
await denied(patch(owner, { "campaigns/scratch": scratchCampaign(1), "joinCodes/XYZ234": scratch, "userCampaigns/owner/scratch": "DM" }));
await ok(createScratch(2));
await ok(patch(owner, { "campaigns/scratch": null, "joinCodes/XYZ234": null, "userCampaigns/owner/scratch": null }));

// Hosting the web companion is gated by a console-managed allowlist, relaxable by policy.
const hostPath = `${root}/campaigns/campaign/companionHost`;
const hostRecord = (hostKey, url = "https://quiet-river.trycloudflare.com") => ({ url, hostKey, startedAtMillis: Date.now() });
await denied(set(owner, hostPath, hostRecord("owner")));
await denied(set(owner, `${root}/hostingAdmins/owner`, true));
await ok(set("admin", `${root}/hostingAdmins/owner`, true));
await ok(get(owner, `${root}/hostingAdmins/owner`));
await denied(get(dm, `${root}/hostingAdmins/owner`));
await denied(get(owner, `${root}/hostingAdmins`));
await denied(set(owner, hostPath, hostRecord("codm")));
await denied(set(owner, hostPath, hostRecord("owner", "http://quiet-river.trycloudflare.com")));
await denied(set(owner, hostPath, hostRecord("owner", "https://evil.example/phish")));
await denied(set(owner, hostPath, { ...hostRecord("owner"), token: "x" }));
await ok(set(owner, hostPath, hostRecord("owner")));
await ok(get(player, hostPath));
await denied(get(pending, hostPath));
await denied(set(dm, hostPath, hostRecord("codm")));
await denied(set(player, hostPath, hostRecord("player")));
await denied(set(player, hostPath, null));
await ok(set(dm, hostPath, null));
await denied(set(owner, `${root}/hostingPolicy/anyGm`, true));
await ok(set("admin", `${root}/hostingPolicy/anyGm`, true));
await ok(set(dm, hostPath, hostRecord("codm")));
await denied(set(player, hostPath, hostRecord("player")));
await ok(set("admin", `${root}/hostingPolicy`, null));
await ok(set(owner, hostPath, null));
// Companion logins: a player proves its identity to the host by writing the host's nonce; the ID token never leaves the browser.
const loginPath = (key = "player", c = "campaign") => `${root}/companionLogins/${c}/${key}`;
const nonce = "N".repeat(42) + "_";
const hostUrl = "https://quiet-river.trycloudflare.com";
const login = (hostKey = "owner", value = nonce, url = hostUrl) => ({ nonce: value, hostKey, hostUrl: url, createdAt: { ".sv": "timestamp" } });
await denied(set(player, loginPath(), login()));
await ok(set(owner, hostPath, hostRecord("owner")));
await ok(set(player, loginPath(), login()));
await ok(set(player, loginPath(), login("owner", "M".repeat(43))));
await denied(set(stranger, loginPath(), login()));
await denied(set(stranger, loginPath("stranger"), login()));
await denied(set(token("player", false), loginPath(), login()));
await denied(set(player, loginPath(), login("codm")));
await denied(set(player, loginPath(), login("owner", "short")));
await denied(set(player, loginPath(), login("owner", "N".repeat(42) + "=")));
await denied(set(player, loginPath(), { ...login(), extra: 1 }));
await denied(set(player, loginPath(), { ...login(), createdAt: Date.now() - 600000 }));
await denied(set(player, loginPath(), { nonce, hostKey: "owner" }));
await denied(set(player, loginPath(), { nonce, hostKey: "owner", createdAt: { ".sv": "timestamp" } }));
// A relaying host hands out the real host's nonce and hostKey, but the player writes the URL it actually called.
await denied(set(player, loginPath(), login("owner", nonce, "https://evil-relay.trycloudflare.com")));
await denied(set(player, loginPath(), login("owner", nonce, hostUrl + "/")));
await denied(set(player, loginPath(), login("owner", nonce, 42)));
await ok(set(owner, hostPath, hostRecord("owner", "https://next-river.trycloudflare.com")));
await denied(set(player, loginPath(), login()));
await ok(set(player, loginPath(), login("owner", nonce, "https://next-river.trycloudflare.com")));
await ok(set(owner, hostPath, hostRecord("owner")));
await denied(set(player, loginPath(), "string"));
await ok(get(owner, loginPath()));
await denied(get(dm, loginPath()));
await denied(get(player, loginPath()));
await denied(get(stranger, loginPath()));
await denied(get(owner, `${root}/companionLogins/campaign`));
await denied(set(dm, loginPath(), null));
await denied(set(owner, loginPath(), login()));
await ok(set(owner, loginPath(), null));
await ok(set(player, loginPath(), login()));
await ok(set(player, loginPath(), null));
// A 1.4.6 invite accept writes no epoch: allowed, but locked out of the companion until a GM stamps ledger+1.
await ok(set(dm, `${root}/${incoming}`, directed("codm", "PLAYER")));
await ok(patch(stranger, { "campaigns/campaign/members/stranger": { username: "stranger", role: "PLAYER", joinedAtMillis: Date.now() },
  "userCampaigns/stranger/campaign": "PLAYER", "campaigns/campaign/applications/stranger": null,
  "userApplications/stranger/campaign": null, [incoming]: null }));
assert.equal(await ledgerOf("stranger"), 4);
await denied(set(stranger, loginPath("stranger"), login()));
await denied(patch(dm, { "campaigns/campaign/members/stranger/epoch": 4, "memberEpochs/campaign/stranger": 4 }));
await denied(patch(dm, { "campaigns/campaign/members/stranger/epoch": 6, "memberEpochs/campaign/stranger": 6 }));
await ok(patch(dm, { "campaigns/campaign/members/stranger/epoch": 5, "memberEpochs/campaign/stranger": 5 }));
await ok(set(stranger, loginPath("stranger"), login()));
await ok(set(stranger, loginPath("stranger"), null));
await ok(patch(stranger, { "campaigns/campaign/members/stranger": null, "userCampaigns/stranger/campaign": null }));
await ok(set(owner, hostPath, null));
await denied(set(player, loginPath(), login()));
await ok(set("admin", `${root}/hostingAdmins/owner`, null));
await denied(set(owner, hostPath, hostRecord("owner")));

const id = "a".repeat(64), another = "b".repeat(64);
const live = (hostUid, campaignId = "campaign") => ({
  hostUid, campaignId, expiresAt: Date.now() + 43_200_000, snapshot: "encrypted-only"
});
await denied(set(player, `almerion-live/${id}`, live("player")));
await denied(set(stranger, `almerion-live/${id}`, live("stranger")));
await denied(set(dm, `almerion-live/${id}`, live("owner")));
await ok(set(owner, `almerion-live/${id}`, live("owner")));
await ok(set(owner, `almerion-live/${id}/projector`, "encrypted-frame"));
await ok(get(null, `almerion-live/${id}/projector`));
await denied(set(null, `almerion-live/${id}/projector`, "forged"));
await denied(set(player, `almerion-live/${id}/projector`, "forged"));
await denied(set(owner, `almerion-live/${id}/projector`, "x".repeat(2000001)));
await ok(call(owner, "PATCH", "almerion-live", {
  [`${id}/hostUid`]: "owner", [`${id}/campaignId`]: "campaign",
  [`${id}/expiresAt`]: Date.now() + 43_200_000, [`${id}/snapshot`]: "updated-snapshot"
}));
assert.equal(await (await get(null, `almerion-live/${id}/projector`)).json(), "encrypted-frame");
await ok(set(owner, `almerion-live/${id}/projector`, null));
const chat = `almerion-chat/${id}`;
const connection = "0";
const wire = { connection: "1".repeat(36), id: "2".repeat(36), key: "wrapped-key", data: "encrypted-message" };
await ok(set(owner, `${chat}/publicKey`, "host-public-key"));
await ok(get(player, `${chat}/publicKey`));
await denied(get(null, `${chat}/publicKey`));
await denied(get(stranger, `${chat}/publicKey`));
await denied(get(pending, `${chat}/publicKey`));
await denied(get(player, chat));
await denied(get(dm, chat));
await denied(set(player, `${chat}/publicKey`, "replacement"));
await ok(set(player, `${chat}/inbox/player/${connection}`, wire));
await ok(get(player, `${chat}/inbox/player/${connection}`));
await denied(get(dm, `${chat}/inbox/player/${connection}`));
await denied(set(player, `${chat}/inbox/player/${connection}`, { ...wire, connection: "3".repeat(36) }));
await denied(set(player, `${chat}/inbox/player/32`, wire));
const claims = await Promise.all(["3", "4"].map(c =>
  set(player, `${chat}/inbox/player/1`, { ...wire, connection: c.repeat(36) })));
assert.equal(claims.filter(r => r.status === 200).length, 1, "Only one device may claim a slot");
assert.equal(claims.filter(r => [401, 403].includes(r.status)).length, 1);
await ok(set(player, `${chat}/inbox/player/1`, null));
await ok(set(player, `${chat}/inbox/player/1`, { ...wire, connection: "5".repeat(36) }));
await denied(set(player, `${chat}/inbox/owner/${connection}`, wire));
await denied(set(null, `${chat}/inbox/player/${connection}`, wire));
await denied(get(player, `${chat}/inbox`));
await denied(get(dm, `${chat}/inbox`));
await ok(get(owner, `${chat}/inbox`));
await denied(set(player, `${chat}/outbox/player/${connection}`, wire));
await ok(set(owner, `${chat}/outbox/player/${connection}`, wire));
await denied(set(owner, `${chat}/outbox/player/${connection}`, { ...wire, id: "6".repeat(36) }));
await ok(get(player, `${chat}/outbox/player/${connection}`));
await denied(get(dm, `${chat}/outbox/player/${connection}`));
await denied(get(second, `${chat}/outbox/player/${connection}`));
await denied(set(player, `${chat}/inbox/player/${connection}`, { ...wire, text: "plaintext" }));
await denied(set(player, `${chat}/inbox/player/${connection}`, { ...wire, data: "x".repeat(32769) }));
await denied(set(owner, `${chat}/privateNotes`, "not-a-chat-field"));
const guestKey = "c".repeat(64), guest = `${chat}/guests/${guestKey}`;
await ok(set(owner, `${chat}/guestKey`, guestKey));
await ok(set(owner, `${guest}/publicKey`, "ephemeral-guest-key"));
await ok(get(null, `${guest}/publicKey`));
await denied(get(null, `${chat}/guestKey`));
await denied(get(null, `${chat}/guests`));
await denied(get(null, `${chat}/guests/${"d".repeat(64)}/publicKey`));
await denied(set(null, `${guest}/publicKey`, "attacker-key"));
await denied(set(null, `${chat}/guestKey`, "d".repeat(64)));
await ok(set(null, `${guest}/inbox/guest/0`, wire));
await denied(set(null, `${guest}/inbox/guest/0`, { ...wire, connection: "3".repeat(36) }));
await denied(set(null, `${guest}/inbox/guest/32`, wire));
await denied(set(null, `${guest}/inbox/fake/0`, wire));
await denied(set(null, `${guest}/inbox/guest/1`, { ...wire, data: "x".repeat(32769) }));
await denied(set(null, `${guest}/inbox/guest/1`, { ...wire, actor: "gm" }));
await denied(set(null, `${guest}/outbox/guest/0`, wire));
await ok(set(owner, `${guest}/outbox/guest/0`, wire));
await ok(get(null, `${guest}/outbox/guest/0`));
await denied(set(owner, `${guest}/outbox/guest/0`, { ...wire, id: "6".repeat(36) }));
await denied(set(null, `almerion-live/${id}/snapshot`, "guest-cannot-change-snapshots"));
await denied(set(null, `${root}/campaigns/campaign/name`, "guest-cannot-administer"));
await ok(set(null, `${guest}/outbox/guest/0`, null));
await ok(get(null, `almerion-live/${id}/snapshot`));
await denied(get(null, `almerion-live/${id}`));
await denied(get(null, "almerion-live"));
await denied(set(null, `almerion-live/${id}/snapshot`, "corrupt"));
await denied(set(player, `almerion-live/${id}/snapshot`, "corrupt"));
await denied(set(dm, `almerion-live/${id}`, null));
await denied(set(dm, `almerion-live/${id}`, live("codm")));
await denied(set(owner, `almerion-live/${id}`, live("owner", "another-campaign")));
await denied(set(owner, `almerion-live/${id}`, { ...live("owner"), expiresAt: Date.now() + 172_800_000 }));
await ok(set(dm, `almerion-live/${another}`, live("codm")));
const otherChat = `almerion-chat/${another}`;
await ok(set(dm, `${otherChat}/publicKey`, "co-gm-key"));
await ok(set(dm, `${otherChat}/guestKey`, guestKey));
await ok(set(dm, `${otherChat}/guests/${guestKey}/publicKey`, "co-gm-guest-key"));
await ok(set(player, `${otherChat}/inbox/player/0`, wire));
await ok(set(dm, `${otherChat}/outbox/player/0`, wire));
await ok(patch(owner, {
  "campaigns/campaign/members/codm/role": "PLAYER", "userCampaigns/codm/campaign": "PLAYER"
}));
await denied(set(dm, `almerion-live/${another}/snapshot`, "after-demotion"));
await denied(get(null, `almerion-live/${another}/snapshot`));
await denied(get(player, `${otherChat}/publicKey`));
await denied(get(player, `${otherChat}/inbox/player/0`));
await denied(get(player, `${otherChat}/outbox/player/0`));
await denied(set(player, `${otherChat}/inbox/player/0`, wire));
await denied(get(null, `${otherChat}/guests/${guestKey}/publicKey`));
await denied(set(null, `${otherChat}/guests/${guestKey}/inbox/guest/0`, wire));
await ok(set("admin", `almerion-live/${id}/expiresAt`, Date.now() - 1));
await denied(get(null, `almerion-live/${id}/snapshot`));
await denied(get(null, `almerion-live/${id}/projector`));
await denied(get(player, `${chat}/outbox/player/${connection}`));
await denied(set(player, `${chat}/inbox/player/${connection}`, wire));
await denied(get(owner, chat));
await denied(get(null, `${guest}/publicKey`));
await denied(set(null, `${guest}/inbox/guest/0`, wire));
await ok(set("admin", `almerion-live/${id}/expiresAt`, Date.now() + 43_200_000));
await ok(get(null, `almerion-live/${id}/snapshot`));
await ok(set(owner, chat, null));
await ok(set(owner, `almerion-live/${id}`, null));
await denied(get(null, `almerion-live/${id}/snapshot`));

await ok(set(owner, `${root}/campaigns/campaign/liveToken`, "read-only-player-token"));
await denied(get(pending, `${root}/campaigns/campaign/liveToken`));
await denied(set(player, `${root}/campaigns/campaign/liveToken`, "fake"));
await denied(set(player, `${root}/campaigns/campaign`, null));
await ok(patch(player, { "campaigns/campaign/members/player": null, "userCampaigns/player/campaign": null }));
await denied(get(player, `${root}/campaigns/campaign`));
await denied(set(owner, `${root}/campaigns/campaign/members/player`, member("player")));
await denied(set(dm, `${root}/campaigns/campaign`, null));
const ownership = (successor) => ({
  "campaigns/campaign/author": successor, "campaigns/campaign/authorKey": successor,
  "joinCodes/ABC234": { ...invite, author: successor }
});
await denied(patch(owner, ownership("pending")));
await denied(patch(owner, { "campaigns/campaign/author": "second", "campaigns/campaign/authorKey": "second" }));
await denied(patch(second, ownership("second")));
await ok(patch(owner, ownership("second")));
assert.equal(await (await get(owner, `${root}/campaigns/campaign/authorKey`)).json(), "second");
assert.equal((await (await get(pending, `${root}/joinCodes/ABC234`)).json()).author, "second");
await denied(set(owner, `${root}/campaigns/campaign`, null));
await denied(set(second, `${root}/campaigns/campaign/members/second`, null));
await ok(patch(second, ownership("owner")));
const maintenance = { rules: { ".read": false, ".write": false,
  "almerion-private": privateRules.rules["almerion-private"] } };
async function deploy(value) {
  const response = await fetch(new URL(`/.settings/rules.json?ns=${ns}`, base), {
    method: "PUT", headers: { "Content-Type": "application/json", Authorization: "Bearer owner" },
    body: JSON.stringify(value)
  });
  assert.equal(response.status, 200, await response.text());
}
await deploy(maintenance);
await denied(get(owner, `${root}/profiles/owner`));
await denied(set(owner, `${root}/campaigns/campaign/name`, "during-maintenance"));
await ok(get(owner, "almerion-private/accounts/owner"));
await denied(get(player, "almerion-private/accounts/owner"));
await deploy(rules);
await ok(get(owner, `${root}/profiles/owner`));
console.log("Cloud rules: verified profile ownership, private membership reads, role enforcement, atomic updates, and host-only writes passed, including durable membership epochs.");
