# GameCenter signing and candidate release

Application ID: io.github.to_o.gamecenter. Use a dedicated permanent project signing key; do not reuse upstream Extend signing. GitHub Secrets cannot be read back. The user configured the four project signing secrets and the certificate SHA256 variable. Their names were confirmed on 2026-11-30; no secret values were accessed.

Generate and retain the key on a trusted machine, outside the repository, with keytool. Example (interactive passwords; do not place passwords in source or shell history):

```sh
keytool -genkeypair -keystore gamecenter-release.p12 -storetype PKCS12 -alias gamecenter -keyalg RSA -keysize 2048 -validity 10950
keytool -list -v -keystore gamecenter-release.p12 -alias gamecenter
```

Back up the keystore and passwords securely. Configure the repository's Actions secrets GAMECENTER_KEYSTORE_B64 (base64 encoding of the keystore, not a public artifact), GAMECENTER_KS_PASSWORD, GAMECENTER_KEY_PASSWORD (same as store password for PKCS12), GAMECENTER_KEY_ALIAS. Set Actions variable GAMECENTER_CERT_SHA256 to the SHA256 certificate fingerprint printed by keytool. Do not send secrets through chat, commit them, or publish a keystore as an Actions artifact.

Signed workflow: .github/workflows/release.yml. A push changing release/candidate-request.json on develop/core-foundation or manual dispatch runs core and lifecycle checks, Android build, fixed-key signing, verification and APK SHA256. One normal APK only; no trial variant, boot package or extra grant. ci.yml runs core/lifecycle and unsigned compile checks. Keep signing secrets private and never fall back to debug signing. Increment versionCode for distributed updates. A requested build is not a successful release until its run and artifact are verified.
