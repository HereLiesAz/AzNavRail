# Android update checking

Use the optional `com.github.HereLiesAz.AzNavRail:aznavrail-updates` artifact at the same published revision as AzNavRail. It is independent of navigation and works in Android activities hosting either native views or Compose Multiplatform.

Call `AzUpdateChecker.check(this, "HereLiesAz/YourRepo")` after activity creation. For a settings action call it with `manual = true`. Import `com.hereliesaz.aznavrail.updates.AzUpdateChecker`.

GitHub installs query the 30 most recent releases, consider stable releases with an APK, recognize exact build identities from rolling and patch-grouped releases, and prioritize the release workflow's versionCode. Debug builds and unrelated stores are ignored. Automatic checks are throttled for six hours. A skipped version can still be checked manually. The dialog opens the official release page rather than downloading an APK.

For Google Play builds add `com.github.HereLiesAz.AzNavRail:aznavrail-updates-play` through `playImplementation` (or the actual Play-only configuration). Pass `playSource = AzPlayUpdates` from the Play source set, importing `com.hereliesaz.aznavrail.updates.play.AzPlayUpdates`. The adapter queries actual Play update availability. Without it no offer is shown; GitHub is never substituted for Play. The core artifact has no Play dependency.

## Existing update UI

Apps that already present their own update dialog, settings status, consent or snooze policy
should call `AzUpdateChecker.query(context, "HereLiesAz/YourRepo", playSource = ...)`
and handle its callback instead of invoking `check` as well. The callback runs once on
the main thread. `AzUpdateResult.Available` supplies the channel, exact version, release
notes and official URL. `UpToDate`, `Failed` and `Skipped` are distinct; a failed check
must never be presented as current. The caller owns throttling and presentation. Use
`AzUpdateChecker.channel(context)` for channel labels without making a network request.
The existing `AzPlayUpdates` adapter also implements `AzPlayUpdateQuery` for the headless API.
Debug checks remain disabled unless an existing explicit debug flow opts in using `allowDebug`.
Do not call both APIs for one check.

For apps that intentionally ship GitHub prereleases or CI-built debug APKs, call
`checkPublishedGitHubBuild` only when the existing build configuration identifies a published
APK with an exact four-part installed version. It checks GitHub APK assets including rolling
debug tags and never checks Play or other stores. Existing headless UIs can opt into
`includePrereleases` and `allowDebug` under the same publication gate. Locally built debug
APKs retain the default suppression; a versioned filename alone is not sufficient evidence
that the installed APK declares that version.

## Existing APK downloaders

`AzUpdateResult.Available.asset` supplies a matching APK's name, official download URL,
GitHub digest, size and creation timestamp when a unique asset matches the offered version.
A null asset is not permission to choose an arbitrary APK. Apps with custom asset names,
version-code rules, or rolling-series policies can call `readGitHubReleases` on an IO thread
and select from the typed, repository-validated Android assets (optionally requesting their
specific release tag). Both APIs separate debug and signed-release channels, honor the
prerelease opt-in, and refuse Play/other-store APK feeds. These are discovery APIs only:
existing APK checksum, package identity, version code, signature, and installer checks
must remain in the application. A GitHub digest alone does not prove the signer.

## Reliable artifact repository

The dedicated `Publish Android update libraries` workflow tests and publishes both standalone modules into the public Maven repository at `https://raw.githubusercontent.com/HereLiesAz/AzNavRail/update-maven/`. Use a successfully published numeric release tag (for example, `12.5`) as the version, or a full source commit SHA for development builds. The workflow publishes stable numeric release tags and backfills the latest stable tag when main is published. The publication branch retains previous versions. This avoids requiring consumers to trigger an on-demand JitPack build. Existing navigation artifacts and JitPack coordinates are unchanged.

In Gradle settings, add a Maven repository for that URL with an exclusive content filter for the two update modules. Do not select this repository for navigation artifacts.

## Older Android toolchains

The optional `aznavrail-updates-compat` and `aznavrail-updates-play-compat` artifacts are built from the exact same numeric release tag or full development commit SHA, including 12.5, using Kotlin 1.9.24, AGP 8.7.3, compile SDK 35 and Java 8 bytecode. They retain minSdk 24 and the same public package/API; use these coordinates instead of (not alongside) the normal modules in older consumers. Add the two compatibility module names to the repository content filter. The Play compatibility module depends on the core compatibility module, not the modern one. These separately published coordinates do not replace or mutate an existing release.
