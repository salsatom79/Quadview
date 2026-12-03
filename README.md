# Quadview

Öffnet bis zu 4 Apps gleichzeitig, jede in ihrem eigenen Bereich des Bildschirms.

## Bedienung
- **+** antippen → App wählen (öffnet sich sofort in ihrem Bereich)
- Kachel antippen → App erneut in ihrem Bereich öffnen
- Kachel gedrückt halten → andere App wählen oder Kachel leeren
- **Layout** → Aufteilung wählen (2×2, 4 Zeilen, 4 Spalten, 1 groß + 3 klein, …)
- **Layout → Eigenes Layout erstellen…** → Fenster 1–4 wählen, Bereich mit dem Finger aufziehen, unter eigenem Namen speichern (in der Liste gedrückt halten zum Löschen)
- **Alle 4 starten** → alle gewählten Apps nacheinander öffnen

## Vollbild-Rotation (Standard)
- **Seitenleiste links:** ▶ oben = starten, ⚙ in der Mitte = Einstellungen (Modus: Rotation oder feste Aufteilung mit 2 oder 4 Apps, welche Apps rotieren, Wechsel alle X Sekunden/Minuten)
- **▶** → die Apps wechseln im Vollbild automatisch durch
- Bildschirm berühren → automatischer Wechsel stoppt; dann auf der Leiste unten nach links/rechts wischen
- Leiste antippen → Auto wieder an · Leiste lange drücken → beenden (oder über die Benachrichtigung)
- Beim ersten Start fragt Quadview nach „Über anderen Apps anzeigen“ (nötig) und „Zugriff auf Nutzungsdaten“ (damit die Leiste bei fremden Apps verschwindet)
- Quadview im Taskmanager wegwischen beendet alles

## Fenster-Modus: freie Fenster einschalten
Android lässt Apps nur dann an eine bestimmte Stelle legen, wenn freie Fenster an sind:
1. Einstellungen → Über das Telefon → 7× auf „Build-Nummer“ tippen
2. Entwickleroptionen → „Freiform-Fenster aktivieren“ und „Größenanpassung aller Aktivitäten erzwingen“ einschalten (bei manchen Handys „Desktop-Modus“)
3. Handy neu starten

## APK bauen
**Mit Android Studio:** Ordner öffnen → Build → Build APK(s) → APK aufs Handy kopieren und installieren.

**Ohne PC (GitHub):** Projekt in ein GitHub-Repository hochladen. Der Workflow „APK bauen“ läuft automatisch; die APK liegt danach unter Actions → letzter Lauf → Artifacts.

Bei der Installation muss „Installieren aus unbekannten Quellen“ erlaubt werden.
