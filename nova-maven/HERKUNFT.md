# core-crypto-android 10.5.4-nova1 (Nova E2E, Joe 17.11.2026)

Eigener Bau von wireapp/core-crypto **v10.5.4** (1f15a488b5) + eine Zeile:
`keystore/src/connection/migrations/mod.rs`: `migrations::runner().set_grouped(true)` (Rückportierung von upstream
d60b0e7e32, gleich wie iOS NovaCoreCrypto-10.5.3-grouped). Patch: `docs/belege/core-crypto-10.5.4-nova1/0001-grouped-migrations.patch`.

Warum: Ohne die Zeile schreibt refinery jede Migration und ihren Verlaufseintrag in getrennten Transaktionen. Bricht die App
dazwischen ab, öffnet sich der Schlüsselspeicher nie wieder („table … already exists“) – das Gerät ist unbrauchbar.

Beleg (Abbruch-Test, `migration_kill.rs`, SIGKILL nach 0–300 ms, macOS, gleicher Rust-Code):
- ohne Zeile: 111 von 500 dauerhaft kaputt (`ohne-fix-10.5.4.log`)
- mit Zeile: 0 von 1000 (`mit-fix-10.5.4.log`)

Bau: `android-bauen.sh` = upstream make/android.mk (release, strip=symbols), NDK 28.1.13356709 (ndk.version des Tags),
Rust 1.97.1 (rust-toolchain.toml). Exportierte Funktionen (665) je Architektur identisch mit dem offiziellen AAR.
AAR = offizielles core-crypto-android-10.5.4.aar, nur jni/*/libcore_crypto_ffi.so ersetzt (classes.jar unverändert).
POM = offizielles POM, Version auf 10.5.4-nova1.
SHA-256 AAR: 9fc039a93a3eff7c64240a29cfade77aadbf2f7756c026b8b6dd9f269b35105d

Eingebunden über exclusiveContent (nur dieses Modul) in build.gradle.kts und kalium/build.gradle.kts,
Version `core-crypto-android` in kalium/gradle/libs.versions.toml. Zurück: Version wieder auf "core-crypto" stellen.
Später (vorgemerkt): Wechsel auf core-crypto 11.0.1, das die Korrektur schon enthält.

Laufzeit-Prüfung 17.11.2026 (Emulator 1, Nova Test 1 mit bestehendem Schlüsselspeicher, APK fdroidDebug):
- .so-Hashes im APK = eigener Bau (arm64 bed0f989…, x86_64 c0ae33b7…, armv7 25997255…), offizielles arm64 wäre 8f8f6551…
- App öffnet die alte Datenbank ohne Fehler, Chatliste da, neue Nachricht aus dem Web entschlüsselt („Entschlüsseln“ lief durch),
  eigene Nachricht gesendet und vom Server angenommen („zugestellt“). Keine core-crypto-Fehler im Log.
