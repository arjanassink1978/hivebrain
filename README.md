# Hivebrain

Orchestrator voor een swarm van agents die samen software bouwen en testen, en die kennis opbouwt uit elke run.
Het functioneel ontwerp staat in Claude Docs (Functioneel ontwerp: Agent Orchestrator).

## Status: fase 1 (fundament)

Gate van fase 1: een run wordt volledig gelogd en kennis is terug te vinden. Beide zijn getest.

| Onderdeel | Inhoud |
|---|---|
| Projecten | Een project is een groep gekoppelde repositories (bijvoorbeeld meerdere API's) met standaarddrempels (mutation score 80, line coverage 80, 3 pogingen). Er is één team; teams en gebruikers bestaan niet. |
| Run-log | Runs, stappen (per fase en poging, met gate-uitkomst en goedkeuring), een append-only eventlog met tokens en kosten, en artefacten (ontwerp, diff, testrapport) met versies |
| Kennisbank | Kennisitems met bereik (project of globaal), semantisch vectorzoeken en tekstzoeken gecombineerd (reciprocal rank fusion), gewogen met zekerheid, terugkoppeling per gebruik, levenscyclus (candidate, active, archived) |

Bewust niet in fase 1: taakqueue en claims, orchestrator-state-machine en de agents zelf (fase 2 en verder).

**Geen authenticatie.** Hivebrain is voor één team op een vertrouwde omgeving en heeft bewust geen gebruikers,
rollen of inlog. Wie bij de API kan, kan alles. Daarom luistert de applicatie standaard alleen op `127.0.0.1` en staat
Postgres in docker-compose alleen op localhost. Moeten andere machines erbij, zet dan `HIVEBRAIN_BIND=0.0.0.0` en
zorg dat het netwerk dat afschermt (VPN, firewall of een reverse proxy met toegangscontrole).

## Starten

Vereist Java 21+, Maven en Docker.

```bash
docker compose up -d --wait   # Postgres met pgvector op poort 5433
mvn spring-boot:run           # API op http://localhost:8080
mvn test                      # unit- en integratietests (Testcontainers, Docker nodig)
```

De API-beschrijving staat op http://localhost:8080/swagger-ui.html (OpenAPI op `/v3/api-docs`).
CI draait `mvn verify` bij elke push (`.github/workflows/ci.yml`).

## API (fase 1)

| Methode | Pad | Doel |
|---|---|---|
| POST, GET | `/api/projects`, `/api/projects/{id}` | Projecten aanmaken, opsommen en opvragen |
| POST, GET | `/api/projects/{projectId}/runs` | Run starten; runs van een project (nieuwste eerst, `status`, `limit`) |
| GET | `/api/runs/{runId}` | Run met stappen, events en totalen |
| POST | `/api/runs/{runId}/steps` | Stap starten (fase en agent; poging telt automatisch op) |
| PATCH | `/api/steps/{stepId}` | Status, gate-uitkomst en goedkeuring bijwerken |
| POST | `/api/runs/{runId}/events` | Event loggen (type, payload, tokens, kosten) |
| POST | `/api/runs/{runId}/finish` | Run afsluiten |
| POST, GET | `/api/runs/{runId}/artifacts` | Artefact bewaren (nieuwe versie per naam); overzicht zonder inhoud |
| GET | `/api/artifacts/{id}` | Artefact met inhoud |
| POST, GET | `/api/knowledge` | Kennis toevoegen; kennis voor een project opsommen |
| GET | `/api/knowledge/search?projectId=&q=&phase=&type=&limit=` | Hybride zoeken |
| GET, DELETE | `/api/knowledge/{id}` | Kennisitem opvragen of verwijderen |
| PATCH | `/api/knowledge/{id}/status` | Status zetten: candidate, active of archived |
| POST | `/api/knowledge/{id}/usage` | Terugkoppeling: hielp dit item? |

## Ontwerpkeuzes

- Eén PostgreSQL-database voor alles; vectoren als `VECTOR(384)` met een HNSW-index.
- Per kennisitem staat het embedding-model vastgelegd. Zoeken vergelijkt alleen vectoren van hetzelfde model.
- Zekerheid van kennis start op 0,3 en wordt bijgewerkt als (successen + 0,3 × 3) / (gebruik + 3).
- **Embeddings** zijn echt semantisch: `paraphrase-multilingual-MiniLM-L12-v2` (gequantiseerd, 384 dimensies,
  Nederlands en Engels door elkaar) draait in het proces via ONNX Runtime. Er gaat geen tekst naar een externe dienst.
  Bij de eerste start wordt het model (circa 135 MB) gedownload naar `~/.hivebrain/models`; zonder internet wijs je met
  `hivebrain.embedding.model-path` en `tokenizer-path` naar lokale bestanden. Een ander model of een externe dienst
  past achter de interface `EmbeddingProvider`.
- **Gefilterd zoeken** gebruikt de HNSW-index ook bij selectieve filters (project, fase, type). Een HNSW-index
  filtert pas na het ophalen van de dichtstbijzijnde buren en vindt daardoor te weinig als de buren van een ander project
  zijn. De zoekquery zet daarom pgvector's iteratieve scan aan (`hnsw.iterative_scan = strict_order`), zodat de index
  blijft zoeken tot er genoeg gefilterde resultaten zijn. De tests tonen aan dat het zonder die instelling misgaat.
- **Tekstzoeken** filtert Nederlandse en Engelse stopwoorden uit de zoekvraag; Postgres' `simple`-configuratie kent ze
  niet en een woord als "met" gaf anders elk item een vals tekstsignaal.
- Data-toegang via Spring `JdbcClient` met Flyway-migraties in `src/main/resources/db/migration`.

## Bekende beperkingen

- Het embedding-model heeft een maximale invoerlengte. Kennis is daarom beperkt tot 4000 tekens (titel 200); langere
  invoer wordt geweigerd. Artefacten zijn niet geembed en mogen tot 1 miljoen tekens zijn.
- Bij zeer grote tabellen kan `hnsw.max_scan_tuples` (nu 20.000) bij erg selectieve filters nog te weinig opleveren.
- Docker Engine 29 weigert de oude API-versie van Testcontainers 1.x; de pom zet daarom `api.version=1.44` voor de tests.
