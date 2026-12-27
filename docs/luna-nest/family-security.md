# Family sync security (self-hosted preview)

The shared-task sync preview is for a trusted test family and a known HTTPS server.
Billing is not active. The offline personal mode does not require an account or
upload local data. Do not put sensitive data on a preview deployment.

## Content and metadata

- Clients encrypt the contents of shared tasks before sending them. A family gets
  a random 256-bit content key generated on a device. Key material is not part
  of the server API, a task body, or an authentication token.
- The backend verifies the account and membership, stores opaque ciphertext,
  and checks workflow transitions against the visible task routing fields. It
  can see account emails, family names/IDs and membership, task/operation/
  owner/assignee IDs, states, deletion, ordering/versions, sizes and timing.
  These metadata are not end-to-end encrypted. Do not use a private title as
  a family name if the operator should not see it.
- Android wraps the content keys and saved login session at rest with a separate
  Android Keystore AES key. Its encrypted preference records are excluded from
  Android backups and device transfers. Existing local personal app databases
  are not made encrypted by enabling this preview. A live or compromised device
  and an authorized family member can read content they are allowed to open.
- Wire envelope v1: unpadded RFC 4648 base64url of a 12-byte provider-generated
  random nonce, AES-256-GCM ciphertext, and a 16-byte authentication tag,
  concatenated in that order. The caller supplies canonical associated data to
  bind a payload to the family and operation (see the client source). The
  application must reject content failing authentication before rendering it or
  advancing the sync cursor. No application-specific cipher or nonce-generation
  scheme is used. Downloaded and queued shared-task payloads also remain
  ciphertext in the local shared-task database. An explicit “Copy to device”
  exports a decrypted task into the local personal database; it then has the same
  storage protections as other local tasks. Confirmation is required to send
  a local task to a family, where members can read the resulting copy.
- A persisted account session prevents changing the local task actor away from
  the primary profile. This is not a separate password or device-user boundary.
  Signing out returns to the offline, switchable local profiles.

## Invitation and key recovery

- The server-side invitation token is separate from the family key. It is
  single-use and short-lived. A QR is not bound to a specific person: the first
  new member with a confirmed account on the same server can accept it within
  five minutes. Legacy invitations remain bound to the invitee's verified email.
  Only the token is sent to the server's acceptance endpoint.
- An invite QR includes the read key. Show it in person to a trusted person;
  an expiry or later QR prevents joining with the old token but does not erase
  a copied family key. Screenshot capture and system sharing are not offered
  from the QR invitation dialog.
- Share the invite/recovery material in person or over a trusted private
  channel. A sharing target can retain anything you explicitly send it. Do not
  use public links, link-shortening services, issue trackers, or email logs for
  key material. The family key is not invalidated when an invitation expires.
- Signing in on a new phone or restoring a server backup is not enough to read
  old encrypted content. The private device code transfers the same key and is
  checked against the server origin, family, and signed-in account. Keep any
  offline copy private. The code is not encrypted and is not an email sign-in
  code. Lose every copy and the server cannot reconstruct the key.
- Key rotation, device revocation, guarded recovery/export, and automatic
  removal of a departing member's key access are not production features
  of this preview. Removing server access cannot take back data or keys a
  member already obtained. Do not use the same family key across different
  families or servers.

## Threat-model limits and release gate

The ciphertext primarily protects task **contents** from a relay/database
observer without the key. It does not conceal who is working on a task or the
fact it exists. Shared AEAD does not prove which of the key-holding family
members authored a change; workflow authorization comes from the authenticated
server. For example, although the relay checks that an assignee can submit
but not accept a task, it cannot compare that submission's encrypted contents
to the owner's original text. A dishonest assignee who already has the family
key is outside the preview threat model. A malicious server can withhold or
replay old deliveries and deny service. Application versions and cursors guard
ordinary retries and conflicts,
not malicious-server freshness or rollback after local data loss. No claim is
made that an unaudited preview has independent sender signatures, rollback
proofs, secure member revocation, or production-ready recoverability.

Before a public production rollout, implement and test device transfer and
revocation, member rekeying, recovery from lost devices, protected exports,
and an independently reviewed threat model. Test with two physical Android
devices, including API 23 if it remains supported, and with an upgraded local
installation. Never collect OTPs, keys, decrypted task content, or clipboard
state in logs or diagnostics.

## Records in e3

The records stream uses the same standard authenticated encryption with a
separate associated-data namespace. Each envelope binds the selected family,
record kind and ID, operation, authenticated account, version and tombstone.
The API checks family membership and edit role, assigns the actor itself,
rejects stale versions and retains tombstones. Cards, each individual shopping
item and events have separately versioned envelopes; an edit to one item does
not overwrite another. The family owns the shared records; current admins and
editors can change them. Affected local drafts remain encrypted on the device
if the server rejects an edit.

The first family-mode confirmation queues the supported local collection in
one device-local transaction. Originals are not deleted or silently exported,
and repeat activation on the same account, device and family does not copy
them again. The relay may observe record kinds and routing metadata. Local
copies, device access, family-key recovery, member rotation and malicious
server limitations remain as above.


### 0.2.3 membership removal (server access only)

The current API has one creator (admin); only that creator can remove an editor/viewer.
Membership is checked after acquiring the family transaction lock. Removal revokes authenticated
API reads/writes and pending invitations; old accepted invite tokens cannot rejoin a removed account.
It does not remove shared records, erase cached copies, or rotate the shared family key.
A removed device may retain the prior key and encrypted offline data; a malicious server
could still disclose new ciphertext. Do not equate server ACL revocation with cryptographic
revocation. Future work: authenticated key distribution and key epochs for membership rotation.


### 0.2.4 profile and family-specific aliases

Display names are cosmetic, never proof of account identity or authorization.
The relay stores the verified account email in its profile table and discloses
it only to the creator of a family in the current member roster. Ordinary
members receive no email field. Existing members are backfilled from verified
Auth sessions, not from invite addresses or client-supplied data. Creator
aliases apply only inside their family and do not change account identity,
task ownership, or permissions. No user payload, key, or token is added to
the profile.
