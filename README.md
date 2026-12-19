# Edgework Board-Sync

Kleine Android-App, die geschaffte Boulder aus den Apps von **Kilterboard**, **Tensionboard** und **Moonboard** holt
und über das Teilen-Menü an [Edgework](https://hnsmnn.github.io/griffbuch/) schickt. Dort landen sie als Board-Ascents
(Grad, Winkel, Versuche); doppelte werden übersprungen.

## Installieren

1. Auf dem Handy die neueste Version laden:
   **https://github.com/Hnsmnn/edgework-sync/releases/latest/download/edgework-sync.apk**
2. Die Datei öffnen und die Installation erlauben (Android fragt einmal nach „Unbekannte Apps installieren“).
3. Edgework muss über Chrome als App installiert sein, damit es im Teilen-Menü erscheint.

## Benutzen

1. In der App die Board-Apps verbinden (Kilter: E-Mail des Kontos; Tension: Benutzername; Moonboard: Benutzername von moonboard.com).
2. **Neue Boulder holen** tippen.
3. **An Edgework senden** und im Teilen-Menü Edgework wählen.

Wenn Edgework im Teilen-Menü fehlt: **Als Text kopieren** und in Edgework unter Einstellungen → Sicherung →
„Als Text einfügen“ einfügen.

## Hinweise

- Die Board-Apps haben keine offiziellen Schnittstellen. Die App nutzt dieselben Wege wie das Open-Source-Projekt
  [BoardLib](https://github.com/lemeryfertitta/BoardLib). Nach Updates der Board-Apps kann das ausfallen.
- Kilter: Die neue App (seit März 2026) hat nur Logs ab Ende März 2026.
- Anmeldungen bleiben verschlüsselt auf dem Handy (Android Keystore) und gehen nur an die jeweilige Board-App.
  Für Kilter und Tension wird nur ein Anmelde-Token gespeichert, für Moonboard das Passwort.
