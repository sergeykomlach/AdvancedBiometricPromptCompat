# Android repository workflow

## General behavior

- Before editing, identify the smallest affected Gradle module,
  build variant, and direct dependants.
- During exploration and planning, do not run Gradle commands.
- Finish one logical batch of edits before running verification.
- Prefer reading existing source code and build files over querying
  Gradle for project structure.
- Ignore build/, .gradle/, generated/, .idea/, and other generated
  directories unless the task explicitly concerns them.

## AndroidContext initialization

- Use private Android APIs only when no Application is cached or supplied.
  Lifecycle properties must register callbacks even when read first. Test
  each entry point in a separate process without Startup or a prior read
  of `appInstance` or `appContext`.

## Face authentication discovery

- Check the Android face feature explicitly. For OEM features, match known
  biometric identifiers or authentication-specific patterns. A standalone
  `face` segment is insufficient. Cover the platform feature, supported OEM
  variants, and misleading camera and non-biometric features in tests.

## Biometric manager errors

- Match the complete error code against the originating manager's contract.
  Never infer cancellation, retry or lockout from a vendor code's suffix.
  Test both the recognized code and an unknown code with the same suffix.
- Preserve the cause of a terminal result. Test internal timeouts separately
  from user cancellation. Show permanent lockout only when confirmed,
  including in shared demo dialogs where hardware errors have multiple causes.
- A bound service must release its own attempt on terminal failure even if
  a direct caller omits the cancellation signal. Test that a late callback
  cannot stop a replacement request.

## Time and expiry

- Use `TrustedTimeProvider` for UTC and short-lived permissions. Never use
  the device calendar as a server sample. Recheck expiry at consumption,
  including after sleep and reattachment. Cover first use offline and clock
  corrections in both directions. Keep lockouts and replay windows monotonic
  so a server correction cannot release them early. Match sensor and input
  timestamps to their Android clock domain.

## Biometric retries and input

- Forward attempt failures and system errors through each intermediate prompt
  callback only while its stage owns the request. Test a retired stage separately.
- Report cancellation of an active prompt after the core releases its session.
  Test a new launch directly from the cancellation callback as well as
  cancellation before a native prompt starts. Result adapters must also settle
  on close without a result. A late close must preserve an accepted result,
  pending crypto work and any replacement session.
- Keep the selected capture source bound to the whole authentication request,
  including automatic retries. Test source replacement between attempts and
  allow a fresh request to select its own source.
- A temporary Behavior input binding must not turn a default builder into an
  explicit opt-in. Test failed attachment, a second binding, and host mode
  changes during capture. Apply the host's selection when the owner closes.
- Preserve the operation ID when retrying lockout maintenance without reliable
  evidence of a reboot. Check newer failures in both lockout stores.
- Test overlapping hardware keys with per-key and most-recent-press Android
  down times. Keep key identity and chronological event checks in both cases.
  A deleted character's key release must still be verified without changing
  the timing of its replacement.
- Discard partial input and its device selection when changing capture modes.
  Keep the explicit restart requirement after invalid input.

## Cross-platform biometric consumers

- Test software-only capabilities with an enrolled system fingerprint and
  no software profile. Check both cached and live routing before reporting readiness.
- Exercise compat dialogs on a platform-themed FragmentActivity as well as
  an AppCompat host. Verify the pending request and its cancellation on the client.
- Preserve AndroidX authentication type through result conversion and crypto
  removal. A successful untyped route alone cannot identify the completed factor.
  Attribute enrollment only to factors confirmed during this operation.
- Check host readiness before consuming an enrollment grant and again after
  the host callback. Recheck prepared demo requests at the Android launch boundary.
- In each demo, check recovery from a discovery error before the next user action.
  Exercise retry while a timed-out vendor read is still blocked. A result
  from a retired route must not be announced after recovery. Test a USB change
  with identical selectors, including while paused, separately from rotation
  with an unchanged reader.
- Include compile-only OEM stubs and variant sources when validating staged
  mobile artifacts. Check model assets and all required JNI libraries per APK ABI.
  Keep sdkAbsent and sherpaOnly isolated under both mobile demo profiles.
- Default to the official ZKFinger runtime for 4 KiB. Keep the pinned 16 KiB
  fork opt-in while it lacks GNU RELRO. When changing packaging, switch back
  to official without cleaning and check both the JNI hashes and the merged
  large-page flag. Gate all vendor entry points, including cleanup.

## Protected biometric profiles

- For Behavior matcher changes, compare genuine and false matches on the
  same probes per enrolled profile. Check the model-bound path separately.
  A lower pooled false match count can hide regressions after a model veto.
  For longer typing probes or repeated marks, check shifted starts as well
  as disjoint attempts. Group imitations by target, actual writer and visit
  before forming sequences. Give both algorithms the same capture budget.
  Keep other-writer trials in the FAR check even when no genuine attempt
  reaches the requested length. For enrollment filters, report coverage
  and retained-profile rates separately. Count genuine misses across the
  original cohort even when a profile is routed to another factor.
  For writer comparisons, assign the groups before scoring. Keep the
  target and its practiced imitators out of the comparison group and
  report unseen-writer and all-writer false accepts separately.
- Before requesting another Behavior enrollment sample, check that the
  retained pair can start a new triple. Test a consistent triple whose
  final pair is inconsistent on its own.
- Keep display names separate from profile IDs. For direct provider APIs,
  test names that previously normalized to the same ID and exact removal
  using the returned ID. A malformed target must never become a bulk reset.
- For account-scoped removal by exact tag, read only the selected value
  and verify its owner before deletion. Test an unreadable neighboring
  value separately from an unreadable target and a different owner.

## Build restrictions

- Never run a build merely to understand the code.
- Never build after every edited file.
- Never run `clean`.
- Never delete Gradle, Kotlin, KSP, or Android build caches.
- Never use `--no-daemon`.
- Never use `--refresh-dependencies` unless dependencies have actually
  changed or the user explicitly requests it.
- Never run root-level `build`, `check`, `assemble`, `lint`, `test`,
  `connectedCheck`, or all-variant tasks unless explicitly requested.
- Do not run release, minified, R8, baseline-profile, or instrumented
  builds during normal local iteration.
- Run no more than one Gradle process at a time.
- Only the main agent may run Gradle. Subagents may edit files within their assigned scope.
- After a failed Gradle command, inspect the failure before retrying.
  Never repeat an unchanged failed command.

## Verification ladder

1. Documentation, comments, or formatting only:
   no build.

2. Kotlin or Java change isolated to one module:
   run only that module's compile task.

   Example:
   `.\gradlew.bat :app:compileDebugKotlin --console=plain`

3. Business logic covered by unit tests:
   run only the affected test class or method.

   Example:
   `.\gradlew.bat :app:testDebugUnitTest --tests "dev.skomlach.biometric.app.signature.SignatureSystemPolicyTest" --console=plain`

4. Resources, manifest, dependency injection, navigation,
   build scripts, or cross-module integration:
   run one targeted app assemble task.

   Example:
   `.\gradlew.bat :app:assembleDebug --console=plain`

5. Full lint, all tests, release builds, and connected tests:
   run only when explicitly requested, preferably in CI or Codex Cloud.

## Command output

- Use `--console=plain`.
- Do not use `--info`, `--debug`, or full stack traces on successful runs.
- On failure, first inspect the normal error.
- Add `--stacktrace` only when the normal output is insufficient.

## Completion report

At the end, report:

- changed files;
- affected modules;
- exact verification commands executed;
- their results;
- checks intentionally not executed;
- any remaining integration risks.
