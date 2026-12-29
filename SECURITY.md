# Security policy

## What this app stores

- The AO3 session cookie and any user-supplied AI API key are stored **on the device only**,
  encrypted with an AES-GCM key held by the Android Keystore.
- There is no analytics SDK, no crash reporting service, and no server operated by this project.
- `AndroidManifest.xml` sets `allowBackup=false`, which disables cloud backup. Some devices may still transfer data during device migration.

## What never belongs in this repository

- Real session cookies, API keys, tokens, or account credentials.
- `keystore.properties`, `*.jks`, `*.keystore`, `*.p12`, `local.properties`.
- Device serial numbers or personal account screenshots.

## Reporting a vulnerability

Please do **not** open a public issue for a security problem.

On GitHub, open the repository’s **Security** tab and choose **Report a vulnerability**. Please include the following details.

- affected version (`Settings` → version string),
- steps to reproduce,
- impact assessment if you have one.

We aim to acknowledge reports within a few days. This project is maintained
volunteer-only, so please be patient.

## Out of scope

- Bypassing AO3 / Cloudflare human verification. The app deliberately does not
  attempt to defeat challenges; requests pause and ask the user to verify.
- Issues that only affect a rooted or otherwise modified device.
