# GameCenter signing and candidate release

Application ID: io.github.to_o.gamecenter. Use a dedicated permanent project signing key; do not reuse upstream Extend signing. GitHub Secrets cannot be read back. The user configured the four project signing secrets and the certificate SHA256 variable. Their names were confirmed on 2026-11-30; no secret values were accessed.

Generate and retain the key on a trusted machine, outside the repository, with keytool. Example (interactive passwords; do not place passwords in source or shell history):

```sh
keytool -genkeypair -keystore gamecenter-release.p12 -storetype PKCS12 -alias gamecenter -keyalg RSA -keysize 2048 -validity 10950
keytool -list -v -keystore gamecenter-release.p12 -alias gamecenter
```

Back up the keystore and passwords securely. Configure the repository's Actions secrets GAMECENTER_KEYSTORE_B64 (base64 encoding of the keystore, not a public artifact), GAMECENTER_KS_PASSWORD, GAMECENTER_KEY_PASSWORD (same as store password for PKCS12), GAMECENTER_KEY_ALIAS. Set Actions variable GAMECENTER_CERT_SHA256 to the SHA256 certificate fingerprint printed by keytool. Do not send secrets through chat, commit them, or publish a keystore as an Actions artifact.

Signed workflow: .github/workflows/release-candidate.yml, manually dispatched for develop/core-foundation after the workflow is available on the default branch. It tests, compiles, aligns, signs, verifies the certificate fingerprint and package ID, and packages the boot prototype plus checksums. Missing secrets fail the signing stage. Default is read-only, trial_writes=true includes a local opt-in for experimental writes. No key was generated or uploaded by the assistant. The first signed candidate workflow was dispatched with trial_writes=true at [run 46282295117](https://github.com/to-o/gamecenter/actions/runs/46282295117). Trial writes still require explicit local opt-in. No release has been installed or device acceptance performed.

Never replace the key for an installed release or silently fall back to a debug signature. Increase versionCode for each subsequent distributed update.

## Explicit candidate request (development branch)
The existing manual workflow dispatch remains available. A change to `release/candidate-request.json` on `develop/core-foundation` also requests the same signed candidate workflow. The file contains the intended version, reason and a boolean `trial_writes`; ordinary source commits do not trigger this signed workflow. Trial builds still require local authorization before writing. The existing certificate comparison, test gates and private signing secrets remain unchanged. Confirm the Actions run and signed artifact before installation; a request commit is not a successful build.
