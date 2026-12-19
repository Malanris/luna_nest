# Building Luna Nest

Use OpenJDK 25 for Gradle (the source toolchain is Java 21), Android
SDK platform 37.0 and Android build-tools 37.0.0. Set ANDROID_HOME and
accept the SDK licenses. Run:

    ./gradlew :app:assembleFossRelease :app:testFossDebugUnitTest :app:lintFossRelease :wear:assembleRelease

The Gradle outputs are unsigned. Use `scripts/sign-nest-release.sh` with a
dedicated encrypted PKCS#12 keystore, never Catima's or Луночка's. Keep a
protected recovery copy out of Git. The phone and watch receive separate APKs
with the same application ID and certificate. Never install the Wear APK on
the phone. Do not make a GitHub release before the real-device release gates
in AGENTS.md pass.

To test offline migration, create synthetic cards in stock Catima (one group,
one QR, one EAN-13 and a photo), export, import into a co-installed Nest, and
check counts, groups, photos, scanner, favorites and search. Export from Nest
and re-import in a separate test profile. On a phone and watch test pairing,
updates, widget shortcuts, and folding/resizing with a card open.
