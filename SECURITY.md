# Security Policy

## Scope

PrivateAssistant (the `:app` Android tablet launcher and the `:lights` Android phone companion) runs locally and handles sensitive local credentials and network protocols:

- **Casambi network keys** (Bluetooth LE)
- **Android TV Remote v2** client certificate and pairing credentials (LAN TLS)
- **Samsung TV** remote token (LAN TLS)
- **Watchmode API key** (encrypted via Android Keystore in `noBackupFilesDir`)
- **Settings PIN** (stored as a salted hash)
- **Model downloads** (HTTPS with host allow-list, redirect host verification, and pinned SHA-256 + byte-size verification)

All credentials and settings opt out of Android cloud backup and device-to-device transfer (`backup_rules.xml`, `data_extraction_rules.xml`).

## Reporting a vulnerability

Please **do not** open a public GitHub issue for security vulnerabilities.

Instead, report it privately via **GitHub Security Advisories** ("Report a vulnerability" under the repository's **Security** tab). Please include:

- A clear description of the issue and its impact.
- Steps to reproduce or a proof of concept.
- Any affected versions, devices, or configurations.

We will acknowledge receipt and work with you on a fix before public disclosure.

## Supported versions

This project is an early, volunteer-maintained open-source project (`0.x`). Security fixes are applied to the `main` branch and included in subsequent releases.
