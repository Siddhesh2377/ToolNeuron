# CI & Persistent APK Signing Guide

ToolNeuron's GitHub Actions workflow (`.github/workflows/android-ci.yml`) runs unit tests, builds downloadable Debug and Release APKs, and optionally publishes them to GitHub Releases.

## Why One Persistent Keystore Matters

Android verifies that every update to an installed app (`com.dark.tool_neuron`) is signed by the **exact same certificate**. If CI generated a fresh keystore on each build, Android would reject every update with `INSTALL_FAILED_UPDATE_INCOMPATIBLE` and force a full uninstall (wiping the encrypted HXS vault).

For this reason, CI **never** generates a throwaway keystore. You create **one** keystore once, back it up offline, and store it in GitHub Repository Secrets. Every future Release APK built by CI will share the exact same SHA-256 signing certificate.

---

## One-Time Setup: Create & Upload Your Single Release Keystore

### 1. Generate ONE keystore locally (keep this file backed up safely!)
```sh
keytool -genkeypair -v \
  -keystore toolneuron-release.jks \
  -keyalg RSA \
  -keysize 4096 \
  -validity 10000 \
  -alias toolneuron
```

### 2. Base64-encode the keystore (single line)
```sh
# Linux
base64 -w 0 toolneuron-release.jks > keystore.b64

# macOS
base64 -i toolneuron-release.jks | tr -d '\n' > keystore.b64
```

### 3. Add the 4 GitHub Repository Secrets
In your GitHub repository (**Settings → Secrets and variables → Actions → New repository secret**) or via the GitHub CLI:

```sh
gh secret set TN_KEYSTORE_BASE64 < keystore.b64
gh secret set TN_KEYSTORE_PASSWORD
gh secret set TN_KEY_ALIAS --body "toolneuron"
gh secret set TN_KEY_PASSWORD
```

Delete `keystore.b64` afterwards, and store `toolneuron-release.jks` + its passwords in a secure password manager.

---

## Downloading Built APKs

1. **From any GitHub Actions run**: Open **Actions → Android CI & APK Build → latest run → Artifacts → `ToolNeuron-v...-APKs`** and download the `.zip` containing:
   - `ToolNeuron-v<version>-<sha>-release.apk` (when the 4 signing secrets are configured)
   - `ToolNeuron-v<version>-<sha>-debug.apk`
   - `SHA256SUMS.txt`
2. **From GitHub Releases**:
   - Push a tag like `git tag v3.0.1 && git push origin v3.0.1`, **or**
   - Go to **Actions → Android CI & APK Build → Run workflow**, check **Publish built APK(s) as a GitHub Release**, and click **Run workflow**.
3. **Verify certificate consistency**: Every CI run prints `apksigner verify --print-certs` in the Job Summary so you can confirm the SHA-256 certificate digest never changes across builds.
