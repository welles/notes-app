# Datenschutzerklärung der Apps „Stickies“, „Einkauf“, „Aufgaben“ und „Ideen“

Stand: 16. Dezember 2026

Diese Erklärung gilt für die Android-Apps des Projekts Notes, wie sie über Google Play und als APK verteilt werden:

- Stickies (Paket `dev.welles.notes.android`)
- Einkauf (Paket `dev.welles.notes.shopping`)
- Aufgaben (Paket `dev.welles.notes.tasks`)
- Ideen (Paket `dev.welles.notes.ideas`)

## Verantwortlich

Nico Welles, Entwickler der Apps. Kontakt: nico@welles.email

## Kurz gesagt

Die Apps speichern deine Notizen, Einkaufslisten, Aufgaben und Ideen auf dem Gerät und gleichen sie mit einem selbst
betriebenen Notes-Server ab, wenn du einen einrichtest. Deine Daten senden sie nur an diesen Server (Ausnahmen siehe
unten). Der Entwickler betreibt keinen Server für dich, erhält keine Daten von dir und nutzt keine Analyse-, Werbe- oder
Tracking-Dienste.

## Was die Apps an deinen Server senden

Wenn du einen Server einrichtest, gleichen die Apps mit ihm ab, was du in ihnen anlegst, änderst oder löschst:

- **Stickies:** Text und Titel der Stickies, Farbe, Anheften, Reihenfolge, Kontexte und eingefügte Bilder,
- **Einkauf:** Einträge der Liste (Name, Menge, Kategorie, Laden, abgehakt), Produkte mit Kaufhäufigkeit und Läden,
- **Aufgaben:** Aufgaben mit Titel, Beschreibung, Priorität, Fälligkeit, Wiederholung, Erledigt-Status, deiner
  Eingabe in der Schnellerfassung und Erinnerungen, Kontexte, eingefügte Bilder sowie die Orte, die du für
  Erinnerungen anlegst (Name, Adresse, Koordinaten und Radius),
- **Ideen:** Ideen mit Titel, Text, Status und Kontexten, eingefügte Bilder und, wenn du die Schreibhilfe oder den Chat
  nutzt, deine Anfragen und Nachrichten dafür,
- bei jeder Anfrage den Namen und die Version des Clients (z. B. „android/1.2“).

Bilder verkleinern die Apps vor dem Senden und speichern sie neu; dabei gehen Metadaten wie der Aufnahmeort verloren.
Die Verbindung läuft verschlüsselt über HTTPS. Was der Server mit diesen Daten macht und wie lange er sie speichert,
bestimmt dessen Betreiber, in der Regel du selbst. Der Notes-Server (Open Source: https://github.com/welles/notes-app)
gibt für Kategorien, Symbole, das Verstehen der Schnellerfassung, die Schreibhilfe und den Chat der Ideen Texte an die
KI von Anthropic (Claude) weiter, wenn sein Betreiber das eingerichtet hat; Stickies nutzen keine KI.

## Standort (nur Aufgaben)

Aufgaben kann dich erinnern, wenn du an einem Ort ankommst oder ihn verlässt. Dafür legst du Orte an, per
Adresssuche oder mit deinem aktuellen Standort. Damit die Erinnerung auch kommt, wenn die App geschlossen ist, braucht
sie den Standort im Hintergrund; sie fragt danach erst, wenn du eine Erinnerung an einen Ort einrichtest. Die
Überwachung der Orte übernehmen die Google Play-Dienste auf dem Gerät. Dein Standort selbst verlässt das Gerät nicht
und wird nicht gespeichert; an deinen Server gehen nur die Orte, die du angelegt hast. Die Adresssuche und das
Ermitteln der Adresse zum aktuellen Standort übernimmt der Geocoder von Android, auf den meisten Geräten ein Dienst von
Google.

## Dienste anderer Anbieter

- **QR-Code zum Einrichten:** Den Scanner stellen die Google Play-Dienste bereit; er läuft auf dem Gerät, die Apps
  selbst erhalten keinen Zugriff auf die Kamera. Google kann dabei nach eigenen Bestimmungen Diagnosedaten zum Scanner
  erheben.
- **Bilder aus dem Internet:** Verlinkst du in einem Text ein Bild von einer Internetadresse, lädt die App es direkt
  von dort. Der Anbieter erfährt dabei, wie bei jedem Bildabruf, deine IP-Adresse; Zugangsdaten oder andere Daten aus
  der App erhält er nicht.
- **Diktieren (Ideen):** Die Spracheingabe übernimmt die Spracherkennung des Systems, meist von Google; die App erhält
  nur den erkannten Text.
- **Assistenten (Einkauf, Aufgaben, Ideen):** Die Apps bieten Android-Assistenten wie Gemini Funktionen an, etwa
  „Milch auf die Einkaufsliste“. Rufst du einen Assistenten dafür auf, erhält er die Daten, die die Funktion
  zurückgibt (z. B. die offenen Einträge der Einkaufsliste oder die angelegte Idee).

## Was auf deinem Gerät gespeichert wird

- deine Stickies, Einkaufslisten, Aufgaben bzw. Ideen samt Bildern und noch nicht gesendeten Änderungen,
- die Serveradresse und die Zugangsdaten des Geräts (ein Cloudflare-Access-Diensttoken), verschlüsselt mit einem
  Schlüssel aus dem Android-Keystore,
- deine Einstellungen und ein Zwischenspeicher für Bilder.

Alles liegt im privaten Speicher der jeweiligen App.

## Speicherdauer und Löschung

Der Entwickler speichert keine Daten von dir. Was du in einer App löschst, wird auch auf dem Server gelöscht; der
Server entfernt die Löschvermerke nach 90 Tagen endgültig. Alle Daten einer App werden vom Gerät gelöscht, wenn du sie
deinstallierst oder ihre Daten in den Android-Einstellungen löschst. Die Inhalte können in die Android-Sicherung
deines Google-Kontos aufgenommen werden; die Zugangsdaten sind davon ausgenommen. Daten auf deinem Server löscht
dessen Betreiber.

## Sicherheit

Die Apps senden ihre Zugangsdaten nur an den eingerichteten Server und folgen dabei keinen Weiterleitungen zu anderen
Adressen. Die Verbindung ist mit HTTPS verschlüsselt; unverschlüsseltes HTTP erlauben nur Entwicklungs-Builds, die
nicht verteilt werden.

## Berechtigungen

Alle Apps nutzen den Internetzugang und den Netzwerkstatus (für deinen Server), einen Vordergrunddienst mit
Benachrichtigung (damit Änderungen von anderen Geräten sofort erscheinen), den Geräteneustart (um den Abgleich danach
wieder zu starten) und die Bitte, von der Akku-Optimierung ausgenommen zu werden (damit der Abgleich im Hintergrund
nicht unterbrochen wird). Aufgaben nutzt außerdem den Standort, auch im Hintergrund (für Erinnerungen an Orten), und
exakte Wecker (damit Erinnerungen und die Tagesübersicht pünktlich kommen). Die APK-Varianten, die sich vom Server
selbst aktualisieren, dürfen außerdem Updates installieren; die Versionen aus Google Play haben diese Berechtigung
nicht.

## Weitergabe an Dritte

Die Apps geben keine Daten an Dritte weiter, abgesehen von den oben genannten Diensten. Zur Weitergabe durch deinen
Server siehe oben. Google Play selbst kann beim Herunterladen und Aktualisieren der Apps Daten nach den Bestimmungen
von Google erheben; darauf haben die Apps keinen Einfluss.

## Kontakt

Fragen zum Datenschutz: nico@welles.email
