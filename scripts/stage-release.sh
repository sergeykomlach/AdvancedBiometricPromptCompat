#!/usr/bin/env bash
# Stage and validate unsigned inputs on the same one-use runner as the guarded publish step.
set -euo pipefail
: "${ANDROID_HOME:?}" "${ANDROID_VERSION:?}" "${GITHUB_OUTPUT:?}"
: "${ORG_GRADLE_PROJECT_sherpaOnnxSdkDir:?}" "${ORG_GRADLE_PROJECT_zkFingerSdkDir:?}" "${ORG_GRADLE_PROJECT_zkFinger16kDir:?}"
for path in "$ORG_GRADLE_PROJECT_sherpaOnnxSdkDir" "$ORG_GRADLE_PROJECT_zkFingerSdkDir" "$ORG_GRADLE_PROJECT_zkFinger16kDir"; do
  [[ "$path" = /* && -d "$path" ]] || { echo 'Expected absolute, provisioned SDK directories'; exit 1; }
done
[[ ! -e local.properties && ! -e scripts/tests/maven-consumer/local.properties ]]
base="$PWD/build/maven-consumer/$ANDROID_VERSION"
[[ ! -e "$base" ]] || { echo 'Expected a fresh runner workspace'; exit 1; }

flags=(--console=plain --no-parallel --max-workers=3)
bash gradlew "${flags[@]}" --no-configure-on-demand \
  -I scripts/tests/stage-maven-consumer.init.gradle :stageMavenConsumerRepository
candidates=("$base"/candidate-*)
[[ ${#candidates[@]} == 1 && -f "${candidates[0]}/candidate-integrity.json" ]]
candidate=${candidates[0]}

matrix=()
for mode in Debug Minified; do
  for flavor in KtxOnly ComposeOnly BridgeOnly SdkAbsent SherpaOnly SdkPresent; do
    matrix+=(":app:verify$flavor$mode")
  done
done
bash gradlew "${flags[@]}" -p scripts/tests/maven-consumer \
  "-PbiometricVersion=$ANDROID_VERSION" "-PmavenConsumerRepository=$candidate" \
  -PzkFingerRuntime=fork16k "${matrix[@]}"
bash gradlew "${flags[@]}" --no-configure-on-demand \
  -I scripts/tests/verify-publishing.init.gradle -I scripts/tests/stage-maven-consumer.init.gradle \
  -I scripts/tests/verify-optional-consumer.init.gradle "-PreleaseCandidateRepository=$candidate" \
  :verifyPublishingContract :verifyPublicationNotices :verifyReleaseCandidate \
  :verifyKtxPom :verifyKtxDocumentationContract

printf 'candidate=%s\n' "$candidate" >> "$GITHUB_OUTPUT"
sha256sum "$candidate/candidate-integrity.json"
