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
| [`app-release.aab`](./app-release.aab) | ~27.1 MB (28,466,336 bytes) | `9D29573BD4167645D0F78E6763738EF0AB825A5D128E039C9887BA40EBF7B0E1` | **Google Play Store App Bundle** (Upload to Google Play Console) |
| [`app-release.apk`](./app-release.apk) | ~46.7 MB (49,020,439 bytes) | `A70B353572F5E924A8F971613536744454D364679F40FF21A750B3323A211848` | **Direct Installable Signed APK** (Sideloading, enterprise, distribution) |
| [`mapping.txt`](./mapping.txt) | ~39.8 MB (41,794,725 bytes) | — | **R8 / ProGuard Deobfuscation File** (Upload to Google Play Console under App Bundle > Deobfuscation files) |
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
