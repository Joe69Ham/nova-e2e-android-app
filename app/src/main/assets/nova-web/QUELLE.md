# Herkunft (nicht ändern – Design kommt aus der Web-App)

Quelle: Nova-E2E-Web-App, Server wire-e2e (138.199.206.20), `/opt/nova-e2e-webapp-build/src/apps/webapp`,
Zweig `novae2e-vorschau-3`, Commit `0390a1ea4c5b74ac226e4fb20bcfc0748d6556af`, gelesen am 2026-11-15 (nur lesend).

- `novaAsciiJellies.ts.txt` – Original `src/script/util/novaAsciiJellies.ts`, unverändert (Quelltext gemäß GPL-3.0).
- `novaAsciiJellies.js` – daraus erzeugt: nur TypeScript-Typen entfernt (Node `stripTypeScriptTypes`) und das Wort `export`
  entfernt; alle Zahlen und Zeichenketten geprüft identisch.
- `nova-jellies.html` – Seite für die App (identisch mit der iOS-Kopie in WireUI/Sources/WireDesign/Nova/Web). Optionen 1:1 aus `NovaBackdrop.tsx` (#auth), `AppLoader.tsx` (#loader),
  `NovaChatJellies.tsx` (#chat); Stil 1:1 aus `novaAuthStyles.ts` (Bühne, Raster, Telefon-Regeln unter 1024 px) und
  `novae2e.less` (`.nova-loader-canvas`, `.nova-chat-jellies > canvas`).
Bei Änderungen in der Web-App: Dateien erneut von dort holen, nicht selbst anpassen.
