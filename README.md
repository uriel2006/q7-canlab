# Q7 CAN-Lab

Eigenständige Test-App für das Android-Radio im Audi Q7 (825X_Pro / AC8257, Android 9).
Liest die Fahrzeugdaten über `com.ts.can.carinfo.CarInfoService` der Radio-Firmware – **nur lesend**.
Die Transaktionen 19 (SendCmd) und 20–24 (Uart…) sind im Code hart gesperrt.

## Bauen
Auf GitHub hochladen (Branch `main`) → Actions baut automatisch → unter dem Lauf
das Artefakt **q7-canlab-apk** herunterladen → entpacken → APK aufs Radio.

## Bedienung
- **Live**: alle Werte von Basis (6), Türen (4), Beleuchtung (5), Klima (1/2/3).
  Was sich ändert, ist 5 s gelb markiert.
- **Explorer**: einzelne Transaktion mit Argumenten ausführen, Antwort als Int/Array/String/Hex.
  „Int-Bereich scannen“ für 25 und 26 (z. B. `0-63`).
- **Logger**: läuft im Hintergrund weiter, schreibt nur Änderungen nach
  `Download/Q7CanLab/canlab_DATUM.csv`. Mit „Markieren“ eine Notiz setzen
  (z. B. „Klima links 22 → 23“), damit man die Stelle im Log wiederfindet.
  Broadcasts der Firmware (`com.ts.can.BROADCAST_*`) werden mitgeschrieben.

## Ablauf für Tests
1. Live-Seite offen lassen, am Auto etwas verändern (Klima, Sitzheizung, Licht, Tür …)
   und schauen, welche Zeile gelb wird.
2. Was nicht in Live auftaucht: Explorer → 25 → `0-63` scannen. Dann Logger mit den
   ergiebigen Argumenten starten, Aktionen am Auto machen und jeweils markieren.
3. CSV an Claude geben → Zuordnung auswerten.
