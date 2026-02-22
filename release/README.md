# Release Artifacts

This folder contains generated APK artifacts and checksums.

## Files
- `notifsense-v1.0-debug.apk`: installable debug build.
- `notifsense-v1.0-release-unsigned.apk`: release build without signing.
- `SHA256SUMS.txt`: SHA256 checksums for integrity verification.
- `output-metadata-*.json`: Gradle output metadata.

## Install Debug APK
```bash
adb install -r release/notifsense-v1.0-debug.apk
adb shell am start -n com.notifsense/.MainActivity
```

## Verify Checksums
```bash
sha256sum -c release/SHA256SUMS.txt
```
