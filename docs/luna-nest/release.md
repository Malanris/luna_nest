# Building Luna Nest

Use OpenJDK 25 for Gradle (the source toolchain is Java 21), Android
SDK platform 37.0 and Android build-tools 37.0.0. Set ANDROID_HOME and
accept the SDK licenses. Starting with 0.2.18, prepare the bundled TinyASR
engine and language pack before building the phone APK. Use Android NDK r28c,
Rust 1.101.0 and Linux/WSL; set `ANDROID_NDK_HOME` and run the pinned
[voice build script](../../tools/voice/README.md):

    bash tools/voice/build-tinyasr.sh

Then run:

    ./gradlew :app:assembleFossRelease :app:testFossDebugUnitTest :app:lintFossRelease :wear:assembleRelease

The Gradle outputs are unsigned. Use `scripts/sign-nest-release.sh` with a
dedicated encrypted PKCS#12 keystore, never Catima's or Луночка's. Keep a
protected recovery copy out of Git. The release certificate SHA-256 is
`29efd51f616c79fada60121095525611c57604e8e1bf8e62bc0d29db8b6b685e`. The phone and watch receive separate APKs
with the same application ID and certificate. Never install the Wear APK on
the phone. Do not make a GitHub release before the real-device release gates
in AGENTS.md pass.

To test offline migration, create synthetic cards in stock Catima (one group,
one QR, one EAN-13 and a photo), export, import into a co-installed Nest, and
check counts, groups, photos, scanner, favorites and search. Export from Nest
and re-import in a separate test profile. On a phone and watch test pairing,
updates, widget shortcuts, and folding/resizing with a card open.


For Shopping, exercise Enter/Done from both fields and repeated additions,
then tap an item into Bought and back without recreating the list. Switch
between two lists to check isolation. Try both slide directions and stacked
mode under Settings → Shopping. On a foldable, open Shopping on the cover
display, type an unfinished entry, unfold, and check both columns, the draft,
and Swap columns. Verify a hinged device does not lay rows under its hinge.


For Plans, add an all-day event and a timed event with an end time. Check
month markers, daily ordering, Home's Today count and next-event link, and
changing a date in the editor. Reopen the app and confirm the events persist;
delete one using the confirmation. Check the calendar on a compact window and
a wide one. No Android Calendar permission should be requested.


For reminders, schedule two synthetic events with the same trigger, then
change the time of one and delete the other. Grant notification permission and,
on Android 12+, test with and without exact alarm access. Leave the app in the
background (do not force stop it), verify one notification per event, check
the redacted lock-screen preview and tap the notification to open its date.
Also test reboot, a time-zone change, permission denial and a disabled channel.
On upgrade from 0.1.6, old events must be preserved with no reminder selected.


For Tasks, save one item without a deadline and one each due yesterday,
today and tomorrow. Confirm the overdue/today/later groups and priority
ordering within a date. Tap a task to complete it, check the Home count,
reopen the app, and restore it from Done. Edit the date or notes and
delete a synthetic task after confirmation.

For the local family flow, create two profiles in Tasks and assign a task to
the second. Switch to the executor, submit it, and verify it is not Done.
Switch back to the assigner, return it, resubmit as executor, then accept
as assigner. Verify a third profile cannot review either way. Check Enter
on the quick input and the shared list layout settings on a narrow and a
wide window. On upgrade, the first local profile inherits existing tasks.

For offline voice input, verify microphone permission denial, airplane mode,
Russian/English/Ukrainian language selection, stopping/restarting, dismissing
and backgrounding mid-recording, a silent clip and a full 20-second clip.
Make sure recognized text is only inserted in the field and the normal add or
save action is still required. Test both local and family shopping/tasks on
physical devices. Confirm all four native ABIs and model assets in the APK.
