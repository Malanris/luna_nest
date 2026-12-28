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
preferences. On saving or opening a card without a custom icon, Luna Nest may
send its short store name to Wikidata and Wikimedia Commons over HTTPS. Those
services receive the network address as with any web request. Card numbers,
barcodes, QR codes, notes, photos, user/account identifiers and location are not
included. Names resembling account numbers, emails or web addresses are skipped.
Only an unambiguous merchant match and freely reusable public-domain/CC0 logo
are accepted. Automatic logos and their source/license information are cached
locally, never exported or synced, and do not replace user photos. Disabling the
setting stops new requests and hides automatic logos. Source pages are opened
only by an explicit tap.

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
Settings for nearby cards are separate from Home; distance and filter controls
are on card lists. No background location permission or telemetry is added.
