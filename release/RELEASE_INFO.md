# CORE Production Release Artifacts

This folder contains the production-signed artifacts for **CORE: Accessible Document Reader** built for Google Play Store submission and production deployment.

## Build Information
- **Application ID**: `com.core.app`
- **Version Name**: `1.0.0`
- **Version Code**: `1`
- **Target SDK**: 35 (Android 15)
- **Min SDK**: 26 (Android 8.0)
- **NDK ABIs**: `arm64-v8a`, `armeabi-v7a`
- **Build Type**: `release` (R8 minified, resource-shrunk, signed with production key)

## Artifacts in this Directory

| File | Size | SHA256 Checksum | Purpose |
|------|------|-----------------|---------|
| [`app-release.aab`](./app-release.aab) | ~27.1 MB (28,470,711 bytes) | `C3EFD4890024BEEB95F648B2990262554F7E48A7FC73F051E4B0C87292BB4C4A` | **Google Play Store App Bundle** (Upload to Google Play Console) |
| [`app-release.apk`](./app-release.apk) | ~46.7 MB (49,022,524 bytes) | `AE84E747D86AC74642B90B627E83E47B3DDA45DE85587C3B2EBCB856B40A85C4` | **Direct Installable Signed APK** (Sideloading, enterprise, distribution) |
| [`mapping.txt`](./mapping.txt) | ~39.8 MB (41,807,974 bytes) | — | **R8 / ProGuard Deobfuscation File** (Upload to Google Play Console under App Bundle > Deobfuscation files) |
| [`output-metadata.json`](./output-metadata.json) | 702 bytes | — | AGP release build output metadata |

## Signing Key Details
- **Keystore**: `release-key.jks` (Project root)
- **Key Alias**: `core_release_key`
- **Signing Scheme**: v1 (JAR signing), v2 (Full APK signature), v3 (Android 9+)
- **Certificate SHA-256**: Documented in `upload_certificate.pem` / Google Play App Signing

## Google Play Console Deployment Instructions
1. Navigate to [Google Play Console](https://play.google.com/console) > Select Application (`CORE`).
2. Go to **Production** (or **Closed testing / Open testing** track).
3. Click **Create new release**.
4. In the **App bundles** section, upload [`release/app-release.aab`](./app-release.aab).
5. In the **App integrity / ProGuard mappings** section, upload [`release/mapping.txt`](./mapping.txt).
6. Fill in the Release Notes using the template from [`store_assets/listing_copy.md`](../store_assets/listing_copy.md).
7. Save and review the release for rollout.
