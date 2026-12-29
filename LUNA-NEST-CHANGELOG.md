# Luna Nest changelog

## Android 0.2.18 (test build)

- Optional TinyASR on-device voice input in personal and shared shopping and task title fields. Bundled Russian, English and Ukrainian model; no audio upload. The recognized text is editable before saving. Recording ends after 20 seconds or on leaving the dialog. No server update.

## Android 0.2.17 (test build)

- Prefer the explicitly enabled server catalogue over downloaded snapshots, including operator-added, corrected or removed stores. Keep offline-only mode and automatic offline fallback. Explicit refresh re-queries the server with a short cooldown; automatic refresh uses a shorter five-minute server cache. Show the selected source. No server update.

## Android 0.2.16 (test build)

- Add a persistent distance-display checkbox beside map information for personal and family cards. Reserve one compact line for distance before geosearch results arrive; hide it entirely when unchecked. Filtering and distance sorting remain independent. No server update.

## Android 0.2.15 (test build)

- Align product, quantity and add controls at the same adaptive height. Use single-line hints that cannot wrap or change height on focus, including for large fonts. Apply the same quick-entry design to tasks and stable single-line stock search. No server update.

## Android 0.2.14 (test build)

- Refresh shopping lists with compact progress, checked rows, quantity at the right, item menus, category suggestions and helpful empty states. Keep the existing narrow slide-out or stacked view and wide/foldable two-pane layout.
- Rename the home-stock tab to Stock (Запасы). Add local search, compact quantity controls, grouped low/in-stock rows, and equal-size add/import actions.
- Configure minimum stock per product: migrate the local stock database additively and use the existing versioned encrypted family descriptor for shared minima. Existing stock balances and shopping purchase history remain intact. No additional server update required.

## Android 0.2.13 (test build)

- Show “> 2 km” for cards whose store was not found within the search radius after a successful nearby query; these remain last in distance order. A failed or unavailable location search shows no such label. The info dialog explains incomplete map coverage.
- Move the five merchant logo settings into their own screen without changing saved preferences. No additional server update required.

## Server 0.2.13 (test build; works with Android 0.2.12)

- Repair active logo previews through the narrow loopback moderator gateway.
- Add authenticated public-store geo catalog browsing, Android-compatible names and aliases, and durable coordinate corrections. Source packs remain immutable; offline downloads retain the original source records.
- Signed API update retains regional pack bytes; separate trusted admin UI update preserves existing credentials and requires administrator confirmation for edits.

## 0.2.12 (test build)

- Show the Luna Nest title and general Settings entry only on Home. Move card search, sorting and personal card menu to a bottom bar above navigation, in both personal and family spaces; keep the keyboard clear of that bar.
- Compact the nearby-card controls into a chip and icons, keeping map attribution and the distance explanation behind the information button. No server update.

## 0.2.11 (test build)

- Show family task participants above the title in both compact cards and expanded details: author → assignee, or name (self) for tasks assigned to their own creator. Use real member display names instead of "Me"; different account IDs with identical names still show both roles. No server update.

## 0.2.10 (test build)

- Compact family task cards: title, status, due date/priority when present and creator/recipient for tasks involving another member. Tap to see full notes and available actions; the overflow menu exposes the same role-checked actions without expanding the list.
- Preserve the existing assignment/review and offline synchronization rules, with no server changes.

## 0.2.9 (test build)

- Remove false-positive Luhn checks for loyalty card numbers and barcodes, including migration of local cards to the family. Preserve independent number, barcode, and QR values exactly; retain actual format and length checks.
- Redesign the personal and family card viewer with a rounded scanning panel, merchant footer, separate code field with full-value copy, and brightness control; display PDF417 horizontally where space permits without changing its encoded value.
- Choose, replace or remove a card image directly from the editor, including new family cards. Family-specific icon overrides remain device-local, and are committed only after the card is saved.
- Add reviewed SPAR logo to the merchant catalogue, with source and trademark attribution.
- Add optional server-side moderated merchant logo suggestions and catalogue administration; public downloads remain independent of private card data. See server admin instructions.

## 0.2.8 (test build)

- Add an optional HTTPS Nest merchant icon catalogue for personal and family cards. Refresh a bounded public catalogue, validate image data by SHA-256, and match exact aliases locally without transmitting the card set.
- Keep downloaded images available offline with attribution, preserve front/back photos and barcode/QR data; manually selected card icons take precedence. Generic Luna Nest badges are not official brand marks.
- Delay geolocation/family refresh and logo work until the card tab transition settles; calculate nearest stores off the UI thread, update distance labels without reloading unchanged card lists, and decode thumbnails asynchronously.
- Server update uses a signed API-only package with existing regional POI data retained.

## Server Admin v1 (test build; separate from Android 0.2.7)

- Optional separate HTTPS admin interface with password + TOTP, signed API update packages, independent restricted web account, fixed host updater, protected backup and preflight checks. Requires one-time operator bootstrap; does not change ordinary family authentication or APK.

## 0.2.7 (test build)

- Optional Nest HTTPS server provides public nearby-place search, regional catalog and verified city-pack downloads. Matching card names and calculating exact distance remain on the device; offline-only still blocks map-provider requests.
- Nearby controls moved from Home into Settings. Personal and family card lists have a nearest-card filter and distance sort. Unmatched cards retain their existing data.
- Regional databases remain separate by license, source and city. Data distribution requires the 0.2.7 server API; existing self-hosted family account and encrypted sync behavior are unchanged.

## 0.2.6 (test build)

- Nearby cards now prefer imported regional offline public-place packs from Geofabrik/OpenStreetMap or Overture Maps, with source attribution, atomic validated imports, indexed on-device lookup and an offline-only switch. Packs are independent of cards and stay on this device.
- Optional Geoapify fallback when Overpass is unavailable; a user-provided key is encrypted locally and requests use only a rounded region and fixed categories, with conservative quotas. No bundled key or billing account.
- New source controls in Home → Nearby cards → Map sources. No server update is required.

## 0.2.5 (test build)

- Optional foreground Nearby cards panel on Home for personal and family cards. Suggests the exact card near any matching branch of the chain; user can set a local chain alias separately from the card name. Rounded area only is sent to OpenStreetMap Overpass, with on-device matching, no background tracking and no persisted position history.
- Optional automatic merchant logo lookup on card save/open via exact Wikidata merchant and eligible Wikimedia Commons image. Logos are a disposable local cache with source/license; user photos, QR and barcodes are unchanged. Missing, ambiguous or unavailable results retain the existing fallback.
- These improvements are Android-only and require no new server update beyond 0.2.4 for account/member names.

## 0.2.4 (test build)

- Set/edit your account display name on first sign-in or in account settings.
- Family creator can rename individual members inside a family and view their verified account email. Other members receive no email field; names never change the account UUID or permissions. Existing accounts backfill their email when they reconnect.
- Requires additive API/schema update from 0.2.3; no change to family limits, tasks, Auth or SMTP.

## 0.2.3 (test build)

- Family roster, creator badge, available seats, and creator-only removal with confirmation. Five seats including the creator by default; creators can change their family limit on self-hosted servers. Hosted servers enforce five without overrides. Membership and capacity are enforced by the API, including concurrent joins. Existing over-limit families retain members.
- Revoked server access stops family sync after membership is confirmed absent; saved data and keys are retained locally and key rotation is pending. Shared records are not deleted.
- Invitation dialog makes QR and the matching copyable code explicit. Existing 0.2.0 backend requires the 0.2.3 API and additive schema update for member management.

## 0.2.2 (test build)

- Scanning a family invitation or device QR restores the join dialog and submits once the account is ready. Show or copy the same private invitation text on demand. No backend changes.

## 0.2.1 (test release)

- Preserve the exact QR text when saving or copying a loyalty card, including spacing and line breaks. Existing code validity at the merchant is unaffected.
- Android-only patch; no additional backend update required for an existing 0.2.0 server. Two-phone validation is pending.

## 0.2.0 (test build)

Private test build; two-phone validation is pending.

- Add a new At home tab inside Shopping: record product, amount and unit; adjust stock; copy purchased entries explicitly and add a replacement to the shopping list.
- Local inventory needs no account. Family inventory uses encrypted movements and a separate sync cursor; offline changes are added rather than overwriting the total. A negative total is visible and can be corrected by adding stock.
- Shared stock requires the matching backend update. e7/e8 core sync remains compatible on the new server. This source snapshot does not deploy the backend or publish an APK. The optional private QA build uses `-PlunaTestNoShrink=true`; ordinary release builds still run R8.

## 0.2.0-e8 (experimental)
- Sort both personal and family cards by name, frequency or last use. Usage means the card viewer successfully displayed its QR or barcode, once per opening; this is not a purchase record. History starts after updating and stays on this device. No server update is required.

## 0.2.0-e7
- Family admins can display a one-use QR invite without knowing the recipient’s email. The recipient signs into their own account on the same server and scans the code. Codes expire after five minutes; generating another replaces the previous unredeemed QR.
- Update the self-hosted API to create QR invitations. Existing accounts, data, and email-bound legacy invitations remain compatible.

## 0.2.0-e3
- Bring local loyalty cards, shopping lists and calendar events into a selected family in one consented import. Signed-in Cards, Shopping and Plans open the family collection; everyday edits sync without sharing records individually. The local originals remain available signed out.
- Encrypted record streams store each shopping item independently and use a durable offline queue, explicit versions and tombstones. Cards support static barcodes plus QR; photos, reminders and changing payment/loyalty codes are not imported.
- Self-hosted installations need the new API image; the additive PostgreSQL migration preserves the existing families, accounts and task stream.

## 0.2.0-e2
- Copy tasks between a device’s primary local profile and the selected family after reviewing the destination. Copies preserve title, note, date and priority; the source stays unchanged. Family copies start open with an explicitly chosen assignee. Device copies preserve completion; no assignee or review history is impersonated.
- Keep the local primary profile while a server account is signed in; sign out to switch local profiles or select a different primary. No change to the self-hosted server is required.

## 0.2.0-e1 (experimental)
- Local use and existing local data are unchanged. Add an optional HTTPS self-hosted family account in Settings.
- First encrypted synchronization domain: family tasks with assignment, submission and approval. The phone retains unsent changes and offers explicit conflict handling.
- Luna Cloud billing is a placeholder, without payments or an enabled cloud endpoint.
- Other data remains local. This build is not a production synchronization or recovery guarantee.

## 0.1.11
- Tasks starts with a local Me profile. Adding family members does not switch the active profile.
- Choose an assignee directly in quick entry or in the task editor. Existing profiles, tasks, and reviews survive the update.

## 0.1.10
- Tasks uses an inline quick-entry field and the same adaptive active/completed layout as Shopping.
- Optional local family profiles: assign a task to another member, who submits it for review. Only the assigner can accept it or return it to active.
- Profiles work on one device without passwords or sync. Existing tasks and completion states are preserved.

## 0.1.9
- Tasks now supports local tasks with an optional deadline, a note, and three priorities.
- Active tasks are grouped by deadline. Tap a completed task in Done to make it active again.
- Home shows the number of active tasks. No sharing, recurring tasks, or task notifications yet.

## 0.1.8
- Home tiles now share one height on both compact and wide screens. Longer text can wrap without making its tile taller than the others.

## 0.1.7
- Optional local event reminders at the start, 10 or 30 minutes early, an hour early, or a day early.
- All-day reminders can be set for 09:00 on the event day or the previous day.
- Notification taps open the event date. The app restores outstanding alarms after reboot, updates and clock changes.
- Exact timing uses optional Android alarm access. Reminders still work in approximate mode when notification permission is granted.

## 0.1.6
- Plans now has a local month calendar, event markers and a daily agenda.
- Add, edit or delete single-day events with an all-day option or start/end times, location and notes.
- Home shows today's event count and opens the date of the next event.
- No accounts, reminders or device-calendar synchronization yet. Events do not enter card ZIP exports.

## 0.1.5
- Add items from a persistent inline name/quantity bar with Enter, keyboard Done or +.
- Tap any item to mark it bought; tap it again to reuse it without duplicating it or losing its details.
- Wide and foldable windows show two columns with an optional swap; narrow windows can slide Bought in from either side or show it beneath the main list.
- Existing shopping lists are unchanged. Layout preferences live under Settings → Shopping.

## 0.1.4
- Local shopping lists, including quantities, optional categories and purchased marks.
- Dashboard shows the number of items still to buy. No account or sync.

## 0.1.3
- Separate Barcode and QR tabs in the card editor.
- Fixed Save footer, a compact QR preview, and optional barcode encoding settings.

## 0.1.2
- Store a barcode and a QR code independently on one card.
- Barcode-first by default, with a per-card QR-first option and a checkout toggle.
- Cleaner checkout view and backup round-trip for both codes.

## 0.1.1
- Consistent directional animation across all five tabs, including Cards.
- Optional instant tab switching and a shared navigation bar and header styling.

## 0.1.0
- Luna dashboard and five-section navigation, with only Cards operational.
- Standalone identity for phone and Wear OS, co-installable with Catima.
- Catima's card engine and file formats retained for offline use and migration.
- English and Russian dashboard and upstream card translations retained.
- Android backup and upstream crash-reporting route disabled.

This version has no family accounts, shared spaces, sync server or local
database encryption. The original Catima history remains in the repository.
