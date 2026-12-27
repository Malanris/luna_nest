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
