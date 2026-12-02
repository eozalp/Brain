# BRAIN — Self-Hosted AI Knowledge & Continuity Infrastructure

Android control center and embedded dual-protocol **MCP Streamable HTTP (`2025-03-26`) + REST API v1** server for persistent AI memory, portable companion character, and cross-LLM continuity.

See [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) for the full 5-layer architecture, Room v4 database schema, and zero-trust security model.

## Build Requirements

| Requirement | Version |
| :--- | :--- |
| **JDK** | 21 (minimum JDK 17 for Gradle 9 & AGP 9) |
| **Gradle** | 9.3.1 |
| **Android Gradle Plugin** | 9.1.1 |
| **Compile SDK** | Android 36.1 (`platforms;android-36.1`) |
| **Min / Target SDK** | 24 / 36 |

## GitHub Actions Workflows

### 1. Continuous Integration (`.github/workflows/android-ci.yml`)
Runs automatically on pushes and pull requests to `main` / `master` (and manually via **Actions -> Android CI -> Run workflow**):
- Provisions JDK 21, Android SDK `platforms;android-36.1`, and Gradle `9.3.1`
- Restores `debug.keystore` from `debug.keystore.base64`
- Runs all JVM & Robolectric unit tests (`:app:testDebugUnitTest`)
- Builds and uploads `app-debug.apk` along with test and lint reports

### 2. Signed Release APK & AAB (`.github/workflows/android-release.yml`)
Runs automatically when pushing a version tag (e.g., `git tag v1.0.0 && git push origin v1.0.0`) or via manual **Run workflow**.

Before running a release build, configure these **Repository Secrets** under **Settings -> Secrets and variables -> Actions**:

| Secret | Description |
| :--- | :--- |
| `RELEASE_KEYSTORE_BASE64` | Base64-encoded upload keystore (`.jks`) whose key alias is `upload` |
| `STORE_PASSWORD` | Keystore password |
| `KEY_PASSWORD` | Key password for the `upload` alias |

Generate a new release upload keystore and encode it for GitHub Secrets:

```bash
keytool -genkeypair -v \
  -keystore my-upload-key.jks \
  -alias upload \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000

base64 -w 0 my-upload-key.jks > keystore.b64
```

Copy the contents of `keystore.b64` into `RELEASE_KEYSTORE_BASE64`, then delete `keystore.b64` and keep `my-upload-key.jks` backed up safely outside the repository.

## Local Build

```bash
# 1. Restore debug keystore once
base64 --decode debug.keystore.base64 > debug.keystore

# 2. Run unit tests
gradle :app:testDebugUnitTest

# 3. Build Debug APK
gradle :app:assembleDebug
```
