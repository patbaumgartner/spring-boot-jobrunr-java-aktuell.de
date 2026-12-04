# Ticketausstellung mit JobRunr

Begleitdemo zum Java-aktuell-Beitrag »Wiederaufnehmbare Hintergrundjobs mit JobRunr – Durable Execution ohne Workflow-Engine«. Die Demo zeigt, wie JobRunrs `runStepOnce` bereits abgeschlossene Schritte beim Retry überspringt und warum ein unterbrochener externer Aufruf trotzdem idempotent sein muss.

Die Anwendung simuliert folgenden Ablauf:

1. `prepare-pass` erzeugt eine SHA-256-Prüfsumme der Ticketdaten.
2. `issue-ticket` fordert beim Ticketdienst eine Nummer an.
3. `assign-ticket` ordnet die Nummer der Anmeldung zu.

Der Ticketdienst speichert die Nummer zunächst in PostgreSQL. Im Fehlerszenario schließt er danach die Verbindung, bevor die HTTP-Antwort das Portal erreicht. JobRunr plant den Job erneut ein. Beim Retry überspringt es `prepare-pass`, wiederholt `issue-ticket` und führt `assign-ticket` aus.

![Retry-Ablauf](docs/images/ablauf-retry-konferenzticket.png)

Das Ergebnis bleibt eindeutig: zwei HTTP-Requests, eine Preparation und genau ein gültiges Ticket.

## Architektur

REST-API, Worker, JobRunr-Dashboard und simulierter Ticketdienst laufen in einer Spring-Boot-JVM. PostgreSQL hält sowohl die Demo-Daten als auch die JobRunr-Jobs.

![Aufbau der Demo](docs/images/aufbau-demo-konferenzticket.png)

Wichtige Komponenten:

| Komponente | Aufgabe |
|---|---|
| `TicketApi` | Startet einen Lauf und stellt den Status bereit |
| `TicketJob` | Führt die drei Durable Steps aus |
| `TicketIssuer` | Simuliert den HTTP-Ticketdienst |
| `TicketRuns` | Speichert Anmeldung, Preparation-Counter, Requests und Zuordnung |
| JobRunr `BackgroundJobServer` | Holt und verarbeitet persistierte Jobs |
| PostgreSQL | Persistiert Fachobjekte und JobRunr-Storage |

## Lokal starten

Voraussetzungen:

- JDK 17 oder neuer
- Maven
- Docker mit Compose

Spring Boot baut das lokale Image mit Paketo Buildpacks. Compose startet PostgreSQL und danach die Anwendung mit JobRunr OSS 9.1.0. Die Ports für Oberfläche, Dashboard und Datenbank werden nur auf `127.0.0.1` veröffentlicht.

Im Verzeichnis mit der `pom.xml` ausführen:

```sh
mvn spring-boot:build-image
docker compose -f docker-compose.dev.yml -f docker-compose.app.yml up
```

Die Oberfläche läuft auf [localhost:8080](http://localhost:8080), das JobRunr-Dashboard auf [localhost:8000](http://localhost:8000) ohne Anmeldung.

![Demo-Oberfläche](docs/images/demo-oberflaeche-konferenzticket.png)

Wähle **Verbindungsabbruch nach dem Commit** und starte die Ticketausstellung. Mit **Reguläre HTTP-Antwort** läuft die Kontrolle ohne Fehler durch.

**Job im Dashboard öffnen** führt zum zugehörigen Job. Unter **History → Chart** sind der erste Versuch, die Wartezeit und der übersprungene Schritt sichtbar. Jeder Lauf erhält eine eigene Anmelde-ID. Die Demo erzeugt die Ticketdaten bei Bedarf deterministisch aus dieser ID.

Zum Beenden Ctrl+C drücken. Das PostgreSQL-Volume bleibt erhalten.

## Mit Maven entwickeln

Im selben Verzeichnis startet `mvn spring-boot:run` die Anwendung auf [localhost:8080](http://localhost:8080) und das Dashboard auf [localhost:8000](http://localhost:8000). Spring Boot startet PostgreSQL über Docker Compose.

Das Dashboard verlangt keine Anmeldung und ist nur für die lokale Entwicklung gedacht. JobRunr öffnet dafür einen eigenen HTTP-Port, für den Springs `server.address` nicht gilt: Beim Maven-Start ist Port 8000 auch aus dem lokalen Netz erreichbar. Außerhalb einer Demo gehören `jobrunr.dashboard.username`, `jobrunr.dashboard.password` und ein geschützter Transport dazu.

## API

| Methode und Pfad | Bedeutung |
|---|---|
| `POST /api/runs?loseResponse={true\|false}` | Legt Anmeldung und Job an |
| `GET /api/runs/{id}` | Liefert Job-State, Failed Attempts und Ticketstatus |

Der Start liefert `202 Accepted`. Der `Location`-Header verweist auf die Statusressource. Anmelde-UUID und Job-ID sind identisch.

## Was der Retry garantiert

JobRunr speichert das Ergebnis eines erfolgreich beendeten `runStepOnce`-Schritts in den Job-Metadaten. Beim Retry ruft der Worker die Job-Methode wieder von Anfang an auf, liefert für abgeschlossene Schritte aber das gespeicherte Ergebnis zurück.

`issue-ticket` demonstriert die Grenze: Eine Step-ID verhindert keine doppelte Ausführung, während der Schritt noch läuft. Wird die Verbindung nach dem Datenbank-Commit getrennt, läuft der komplette Step erneut.

Die Idempotenz stellt deshalb der Ticketdienst sicher:

- `Idempotency-Key` ist die Anmelde-ID.
- `demo_ticket.registration_id` ist der Primärschlüssel.
- `ON CONFLICT` akzeptiert denselben Key nur mit unverändertem `spec_hash`.
- Bei gleichem Key und gleichen Daten liefert PostgreSQL die bestehende Ticketnummer zurück.
- Bei gleichem Key und abweichendem Inhalt liefert der Dienst HTTP 409; der Job endet ohne weiteren Retry.

Das ist At-least-once-Verarbeitung mit Idempotenz am Empfänger, keine Exactly-once-Garantie über mehrere Systeme hinweg.

## Crash-Fenster

Die OSS-Edition persistiert Metadaten laufender Jobs im Polling-Intervall. Stürzt die JVM nach einer lokalen Nebenwirkung ab, aber bevor JobRunr das Step-Ergebnis gespeichert hat, kann der Step erneut laufen. Auch `prepare-pass` würde dann den Preparation-Counter nochmals erhöhen.

Seiteneffekte gehören daher in idempotente Steps. `assign-ticket` erlaubt bei seinem `UPDATE` nur einen leeren Wert oder dieselbe Ticketnummer.

## Transaktionsgrenze

Das Anlegen der Anmeldung und das Enqueuen des Jobs sind in JobRunr OSS zwei getrennte Schreibvorgänge. Ein Absturz dazwischen hinterlässt eine Anmeldung ohne Job. Für eine produktive Anwendung passen Outbox oder die Transaktionsintegration von JobRunr Pro.

## Beide Abläufe prüfen

Testcontainers startet für die JUnit-Tests eine eigene PostgreSQL-Instanz. Die Tests prüfen:

- den normalen Lauf ohne Retry
- den Verbindungsabbruch nach dem Commit
- das Überspringen von `prepare-pass`
- genau ein Ticket für zwei HTTP-Requests
- den Prüfsummenkonflikt ohne erneute Planung
- die Status-API und die Demo-Oberfläche

```sh
mvn verify
```

## Relevante Konfiguration

Die Demo nutzt zwei Background-Worker, ein Polling-Intervall von fünf Sekunden und einen Retry-Back-off-Seed von drei Sekunden. Connect- und Read-Timeout des HTTP-Clients liegen jeweils bei zwei beziehungsweise drei Sekunden. Die Werte stehen in `src/main/resources/application.properties`.
