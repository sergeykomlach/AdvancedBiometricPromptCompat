# Manually approved releases

[Publish libraries](../../.github/workflows/release.yml) releases one registry per approval.
A push to main, a pull request or an ordinary version tag cannot publish. Do not create a
`flutter-v*` tag as a test. Only the Maven job can access the signing inputs, and only
the two mobile publish jobs have OIDC permission.

## Configure once

Merge the reviewed workflow into the default branch `main`. Protect main and require
review of workflow and release script changes. Under **Settings → Environments** create
the following [protected environments](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments).
For each one, enable **Required reviewers**, select a maintainer, disable administrator
bypass and use **Selected branches and tags**. With two maintainers, enable **Prevent
self-review**. A solo maintainer who starts runs needs to be able to approve them.

| Environment | Allowed ref | Credentials |
| --- | --- | --- |
| `maven-central` | Branch `main` | Five environment secrets below |
| `npm` | Branch `main` | npm Trusted Publisher |
| `pub-dev` | Tag `flutter-v*` | pub.dev automated publishing |

Use **environment variables** under each environment's configuration for `APPROVED_SHA`.
Set it only for the commit being released, using the full 40-character lowercase SHA of
the current main tip. Leave it unset between releases. Never set it globally.
The workflow checks the reviewed SHA, checkout, tracked files and live main before release.
A missing approval variable stops the job even if GitHub auto-created an empty environment.
A variable cannot enforce reviewer settings. Configure the reviewers separately.

Protect creation, updates and deletion of `flutter-v*` tags with a repository ruleset
restricted to release maintainers. pub.dev trusts the repository and tag pattern.
A maintainer able to push arbitrary matching tags could otherwise replace the workflow itself.

### Maven Central

Use a [Central Portal user token](https://central.sonatype.org/publish/generate-portal-token/)
with access to `dev.skomlach`. Add the following secrets only to `maven-central`.

- `OSSRTOKEN_USERNAME` and `OSSRTOKEN_PASSWORD` are the token pair.
- `SIGNING_KEY_ID` and `SIGNING_PASSWORD` use the existing Gradle signing key.
- `SIGNING_KEY_BASE64` holds the Base64 encoding of the binary, passphrase-protected
  secret key ring normally used for `SIGNING_SECRET_KEY_RING_FILE`. Export only the
  intended signing key. Ensure its public key is discoverable by Central. Base64 is
  transport encoding. Never put the key, passwords or encoded value in Git or logs.

Use a dedicated, **ephemeral** Linux x64 runner with labels `self-hosted`, `linux`,
`biometric-release`. Restrict its runner group to the approved release workflow on
`refs/heads/main`. Never attach a persistent developer machine or an unrestricted
runner to a public repository. Labels alone do not provide isolation. If the group
cannot be restricted, keep Maven publishing disabled until an isolated runner is available.
Destroy the VM, Gradle processes and caches after the job including on cancellation.
Use a fresh checkout, no local.properties, no shared writable caches, no signing secrets
on the image, Python 3.11+, Git, Bash, coreutils, JDK 21 with a discoverable JDK 17,
and the [pinned Android toolchain and SDK inputs](README.md#reproducible-build-inputs).
Provision Android platform 36.1 and build-tools 36.0.0. Set ANDROID_HOME and provide
these absolute paths outside the checkout in the runner's service environment.

| Runner variable | Read-only contents |
| --- | --- |
| `ORG_GRADLE_PROJECT_sherpaOnnxSdkDir` | `libs/sherpa-onnx-2.0.4.aar` and `assets/sherpa-onnx/speaker-embedding.onnx` |
| `ORG_GRADLE_PROJECT_zkFingerSdkDir` | Three official JARs in `libs/` and the official `jniLibs/armeabi-v7a/` libraries |
| `ORG_GRADLE_PROJECT_zkFinger16kDir` | [Pinned test fork](../../scripts/tests/maven-consumer/ZKFINGER-16K.md) with `arm64-v8a/*.so` |

The fork is used for consumer QA only. Review its GNU RELRO limitation.
Do not include private SDKs in Git, caches or workflow artifacts. The workflow keeps
signing, uploads and the [namespace transfer](https://central.sonatype.org/publish/publish-portal-ossrh-staging-api/)
on one runner. Do not run another deployment for this namespace concurrently.

## Run a release

1. In **Actions → Publish libraries → Run workflow**, choose main and `check` (default).
   This runs hosted preflight, checks both plugins and does not request publishing credentials.
2. For Maven, set the environment's `APPROVED_SHA`, select `maven-check` and approve
   the unsigned rehearsal. Inspect the logs. It stages the 11 modules and checks 12
   independent Debug and R8 consumers plus the publication contract on the dedicated
   runner. No signing or upload runs. Perform the required device QA separately.
3. For a real Maven release, select `maven`, type the Android version (e.g. `2.4.rc-57`)
   and confirm distribution rights for this exact release. Verify the commit and target
   under **Review deployments** before approving. The job creates a fresh candidate
   and repeats the full validation on the signing runner. Only that job's verified
   candidate goes to `:publishRelease`. The existing coordinator compares the inputs
   again before signing. Central receives one automatic transfer request.
4. Wait for the public bytes of all 44 files to match the staged SHA-256 manifest.
   `verify-central` is a separate read-only availability check for all coordinates.
   It does not compare hashes. Resolve any integrity discrepancy before publishing plugins.
5. Release only the intended mobile packages, following the steps below.
   Clear `APPROVED_SHA` from the relevant environments when finished.

If an upload, transfer or public check fails, inspect the Central Portal and staging
state before starting another run. Never rerun an ambiguous upload. Maven retries
only public reads for propagation. A rerun of the same workflow attempt cannot sign
again. Existing public files block a new upload. A registry timeout does not establish
whether a release was accepted. No automatic rollback or deletion is performed.

## Mobile bootstrap and subsequent releases

Both Android plugins depend on the public bridge and optional providers. Use
`verify-central` first. Confirm the package names are available and check the exact
archive contents using [the local package checks](README.md#mobile-package-checks).
Do not run the following first-publication commands until authorized to publish.
Use a clean checkout of the reviewed main commit.

- **Flutter** — for the first version, from `bindings/flutter` run `flutter pub get`
  and `dart pub publish` interactively with the owning Google account. In pub.dev
  **Admin → Automated publishing**, authorize GitHub repository
  `sergeykomlach/AdvancedBiometricPromptCompat` with tag pattern
  `flutter-v{{version}}`. [pub.dev requires an existing package and a tag push](https://dart.dev/tools/pub/automated-publishing).
  For subsequent versions set `APPROVED_SHA` in `pub-dev`, then push a new tag
  `flutter-v<exact pubspec version>` for that main commit using a maintainer account.
  Approve the deployment. Do not tag the manually published version again.
- **React Native** — for the first version, sign in with npm and 2FA. From
  `bindings/react-native` publish the first RC with
  `npm publish --access public --tag next --ignore-scripts`. For subsequent versions
  configure [npm Trusted Publishing](https://docs.npmjs.com/trusted-publishers/)
  on `react-native-advanced-biometric-prompt` with GitHub owner `sergeykomlach`,
  repository `AdvancedBiometricPromptCompat`, workflow filename `release.yml`,
  environment `npm` and permission for direct `npm publish`. Configure shortly before
  the first automated release because an unvalidated connection expires after two days.
  Set the environment's `APPROVED_SHA`, choose `npm` in **Run workflow**, type the
  mobile version and approve the deployment. RCs use `next` and stable versions use
  `latest`. Use GitHub-hosted Node 24 with npm 11.5.1 or later.

The mobile jobs use short-lived OIDC credentials. Do not configure npm tokens or
Dart OAuth credentials in the repository. A missing package or existing version
blocks that registry's job. Each plugin can be released independently, using the
matching package versions required by the existing binding sync check.
