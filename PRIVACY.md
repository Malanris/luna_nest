# Luna Nest privacy · 0.2.0-e3

Loyalty cards, photos and labels are stored in the app's private storage on this
device. Local mode has no account requirement, advertising, analytics or crash
reporting. The app sandbox is not app-level database encryption.
Shopping lists, calendar events and tasks are stored separately on the device and are not included in card ZIP exports. The local calendar does not read or write the Android system calendar.
Family member names and task assignments are also stored on this device. Local profile switching does not authenticate users or isolate them from someone with access to this device; it is not sharing across devices.
Android backup is disabled; Luna Nest also excludes app data from Android
backup and device-transfer rules. Use the explicit export action to back up cards.

## Optional self-hosted family account

No server is configured in local mode. If you enter and confirm a server
address, the app sends account, membership and synchronization requests to
that HTTPS origin only. Account email, an optional display name and family
name are visible to the operator and its identity/email providers. Starting
with 0.2.4 the verified account email is stored in the relay's account profile
and appears only to the creator of each family the account joins. Ordinary
members receive display names and roles, not other people's email addresses.
The creator may choose a name for a member in that family; this does not change
the member's account, authentication, or name in other families. Existing
members' account addresses become available when they reconnect. The
server also sees invitation recipient addresses, family/account identifiers,
task and operation identifiers, assignees, completion states and timing. It
receives encrypted task titles/notes. The family key is not uploaded; share
private invitation and device transfer codes only with the intended recipient.

Cards, shopping and calendar are queued together only after confirming the
selected family on this device. While signed in, edits made in the family
collections are synced automatically when the shared view is open. Local
originals are retained. Card photos and event reminders are not uploaded.
Local task records are not included in the bulk transfer. Explicitly copying a task into the selected
family makes its contents visible to that family. Explicitly copying a shared
task to the device stores the copy in the local task database. The experimental
build has no payment
integration or push messages. The encrypted family task cache and pending
changes are private to the app; server sync runs while the shared task view
is open. See [security boundaries](docs/luna-nest/family-security.md).

## Optional online store logos

Disabled by default, this setting can be enabled in the card editor or card
preferences. With an explicitly configured HTTPS Nest catalogue server,
the app can download the public merchant icon catalogue and image assets
together. Exact matching by store name and aliases happens on-device.
No card names, card numbers, barcodes, QR codes, notes, photos, user/account
identifiers or location are included in those catalogue requests.
The server sees ordinary connection metadata. The catalogue contains
reviewed reusable merchant marks and separately labelled original generic
badges. Self-host operators may add their own supplied image, labelled as
operator-provided with copyright license unverified, independently of the
publicly published source assets; the marks do not imply endorsement. Source/license attribution is
displayed for each asset. The cache is private to the device and not synced.

Optional Wikidata/Wikimedia lookup is a separate provider. If explicitly
enabled, unmatched safe short store names may be sent over HTTPS to those
providers; card details, identities and location are not included. Names
resembling account numbers, emails or web addresses are skipped.
Automatic logo lookup never overwrites a user's own card image.
A manually selected local family card icon is stored privately on that
device, separately scoped to the current family/account/card, not shared
with the catalogue server. Disabling automatic logos stops new requests
and hides automatic logo previews; manually selected icons remain.
Source pages open only on an explicit tap.

## Permissions

- Camera access scans barcodes. You can enter barcodes without it.
- Bluetooth is used to copy cards to the paired Wear OS companion if enabled.
- NFC can be paused while displaying a card to avoid an accidental payment prompt.
- Notifications may be used by the Wear OS sync service and for optional local event reminders. Event titles are visible in unlocked notifications; lock-screen previews use a generic title where supported by device settings. Notes and locations are not included. Reminders use Android alarm access if granted and are restored after reboot.
- Android 6 may ask for storage access for import or export.

Catima-compatible exports and share links are deliberate disclosures. A link can
contain the actual card data. Keep exports private, use a strong password when
needed, and only share links with intended recipients. Websites opened from app
links are subject to those sites' privacy policies.

Source and issue reporting: https://github.com/Malanris/luna_nest.
Do not include real loyalty card details or export files in issue reports.


## Optional nearby-card suggestions

Nearby-card suggestions are separately opt-in. The app asks for foreground
location only while Cards is visible and resumed, or when the user explicitly
asks Settings to find the current city. For online search the app sends a latitude/longitude
rounded to a 0.01-degree grid (roughly a kilometre) and static categories to the
public [Private.coffee OpenStreetMap Overpass service](https://overpass.private.coffee/), whose privacy policy is on that page; no card names/numbers/barcodes, account
or exact location is included. The exact fix and matching against cards stay
on-device and are not written to persistent storage. A single rounded-area
response is cached in memory and requests are limited and backed off. The
feature can be turned off in Settings; the map cache is then cleared. Optional
card-to-chain aliases remain local to the device and are keyed by card and
profile/family; they are not sent to Overpass or synced. Map data ©
[OpenStreetMap contributors](https://www.openstreetmap.org/copyright).

In version 0.2.6, public regional POI packs from Geofabrik or Overture Maps can
be imported into an indexed on-device cache. The packs contain public store
coordinates and names, not user coordinates, identities or card data. The
import and nearest-place lookup need no network. If "Offline search only" is
enabled, no map-provider requests are made. Packs can be removed separately
and are not synchronized or included in backups. Source attribution and
license are displayed for each pack.

Users may additionally choose Geoapify as a fallback by supplying their own
key. That key is encrypted locally using Android Keystore and is not included
in requests to other map providers, logs, backups or family sync. Geoapify
receives the key, rounded area and fixed categories; no exact location, card
details, account or family identity are included. Geoapify's privacy policy:
https://www.geoapify.com/privacy-policy/. Only timestamps and request counts
are stored for quota limiting. The provider account quota is separate from the
app's conservative per-device limits.

In version 0.2.7, users may explicitly enable their chosen HTTPS Nest server as
a separate map provider. Public catalog downloads require no account and do
not include location; a server search receives only a rounded coordinate cell
and capped radius via a POST request, without card names, account, family IDs,
or access tokens. The server does not persist location requests in the app
database or API access log. As with other web requests the server operator
can see network metadata; choose a trusted server. The downloaded public
packs are validated by checksum and installed locally. City suggestions and
distance matching use foreground location on the device. Offline-only mode
continues to prevent map-provider search requests; downloads are user-initiated.
From 0.2.17 an explicitly enabled Nest catalogue server is preferred even when
regional packs are downloaded, so operator corrections are included. Disable
server geosearch or enable offline-only mode to prefer local data.
Settings for nearby cards are separate from Home; distance and filter controls
are on card lists. No background location permission or telemetry is added.

## Merchant logo contributions (0.2.9)

The optional proposal form is separate from the card editor. Only after
explicit review and confirmation does it submit the entered merchant name,
aliases, Commons file URL, license, attribution, and normalized metadata-free
PNG to the same trusted HTTPS Nest account server. It uses the authenticated
account so the server can moderate and rate-limit proposals. Pending proposals
are visible to authorized moderators, not the public; approved merchant assets
and their attribution become public catalogue entries. No card numbers,
barcodes, QR contents, location or existing card photos are supplied by the
form. Never propose personal documents or card photographs as logos. Manual
family icon overrides remain scoped to the current account/family/card on that
device and are not submitted for moderation or synchronized.

## Optional offline voice input (0.2.18)

If you tap the microphone in a shopping or task title and choose to record,
Luna Nest requests Android microphone permission and records up to 20 seconds
while the dialog is open. Recognition uses bundled TinyASR weights on the
device. Raw audio is held in memory, never recorded to files or uploaded.
Only the recognized text is inserted into the editable field; nothing is
automatically saved or synchronized. Ordinary family sync rules apply after
you explicitly save the item. Leaving the screen or backgrounding the app
cancels the recording. Internet access is not needed for this feature.
