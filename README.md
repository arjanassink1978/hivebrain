# Hivebrain

Orchestrator voor een swarm van agents die samen software bouwen en testen, en die kennis opbouwt uit elke run.
Het functioneel ontwerp staat in Claude Docs (Functioneel ontwerp: Agent Orchestrator).

## Status: fase 1 (fundament)

Gate van fase 1: een run wordt volledig gelogd en kennis is terug te vinden. Beide zijn getest.

| Onderdeel | Inhoud |
|---|---|
| Teams en projecten | Teams, projecten met een of meer gekoppelde repositories en standaarddrempels (mutation score 80, line coverage 80, 3 pogingen) |
| Run-log | Runs, stappen (per fase en poging, met gate-uitkomst en goedkeuring) en een append-only eventlog met tokens en kosten |
| Kennisbank | Kennisitems met bereik (project, team, organisatie), semantisch vectorzoeken en tekstzoeken gecombineerd (reciprocal rank fusion), gewogen met zekerheid, terugkoppeling per gebruik |

Nog niet in fase 1: taakqueue en claims, orchestrator-state-machine, agents, authenticatie en Row-Level Security.

## Starten

Vereist Java 21+, Maven en Docker.

```bash
docker compose up -d --wait   # Postgres met pgvector op poort 5433
mvn spring-boot:run           # API op http://localhost:8080
mvn test                      # unit- en integratietests (Testcontainers, Docker nodig)
```

## API (fase 1)

| Methode | Pad | Doel |
|---|---|---|
| POST, GET | `/api/teams`, `/api/teams/{id}` | Teams |
| POST, GET | `/api/teams/{teamId}/projects`, `/api/projects/{id}` | Projecten |
| POST | `/api/projects/{projectId}/runs` | Run starten |
| GET | `/api/runs/{runId}` | Run met stappen, events en totalen |
| POST | `/api/runs/{runId}/steps` | Stap starten (fase en agent; poging telt automatisch op) |
| PATCH | `/api/steps/{stepId}` | Status, gate-uitkomst en goedkeuring bijwerken |
| POST | `/api/runs/{runId}/events` | Event loggen (type, payload, tokens, kosten) |
| POST | `/api/runs/{runId}/finish` | Run afsluiten |
| POST | `/api/knowledge` | Kennis toevoegen |
| GET | `/api/knowledge/search?teamId=&projectId=&q=&phase=&type=&limit=` | Hybride zoeken |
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
- **Gefilterd zoeken** gebruikt de HNSW-index ook bij selectieve filters (team, project, fase, type). Een HNSW-index
  filtert pas na het ophalen van de dichtstbijzijnde buren en vindt daardoor te weinig als de buren van een ander team
  zijn. De zoekquery zet daarom pgvector's iteratieve scan aan (`hnsw.iterative_scan = strict_order`), zodat de index
  blijft zoeken tot er genoeg gefilterde resultaten zijn. De tests tonen aan dat het zonder die instelling misgaat.
- **Tekstzoeken** filtert Nederlandse en Engelse stopwoorden uit de zoekvraag; Postgres' `simple`-configuratie kent ze
  niet en een woord als "met" gaf anders elk item een vals tekstsignaal.
- Data-toegang via Spring `JdbcClient` met Flyway-migraties in `src/main/resources/db/migration`.

## Bekende beperkingen

- Het embedding-model heeft een maximale invoerlengte; wat daarbuiten valt telt niet mee. Kennisitems horen kort en
  gericht te zijn, in de orde van een alinea.
- Bij zeer grote tabellen kan `hnsw.max_scan_tuples` (nu 20.000) bij erg selectieve filters nog te weinig opleveren.
- Docker Engine 29 weigert de oude API-versie van Testcontainers 1.x; de pom zet daarom `api.version=1.44` voor de tests.
