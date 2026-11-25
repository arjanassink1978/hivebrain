# Hivebrain

Orchestrator voor een swarm van agents die samen software bouwen en testen, en die kennis opbouwt uit elke run.
Het functioneel ontwerp staat in Claude Docs (Functioneel ontwerp: Agent Orchestrator).

## Hoe het werkt

Eén team werkt aan meerdere repositories. Elk teamlid draait Hivebrain **lokaal**, naast zijn eigen klonen van die
repositories. Het **brein** is een gedeelde, centrale Postgres: daar staan projecten, runs, artefacten en de kennis die het
systeem opbouwt.

```
 Anna (laptop)            Bob (laptop)             Chris (laptop)
 Hivebrain + klonen       Hivebrain + klonen       Hivebrain + klonen
        \                       |                        /
         +----------- gedeeld brein: Postgres + pgvector ---------+
              projecten, runs, stappen, artefacten, kennis
```

Een feature (een run) kan door één teamlid van begin tot eind worden gedaan, maar ook door meerdere achter elkaar:
Anna doet het ontwerp, Bob de code, Chris de tests. De overdracht loopt via het brein en via git:

- **De run staat in het brein.** Wie de run opvraagt (`GET /api/work`) ziet welke stap open staat en kan de volgende
  fase oppakken zodra de vorige is goedgekeurd.
- **Eén open stap per run.** Wie een fase start, heeft hem. Een tweede teamlid kan niet tegelijk dezelfde of een andere
  fase starten; de volgende fase begint pas na afronding (en goedkeuring) van de vorige.
- **De code loopt via git.** Elke run krijgt een branchnaam (`hivebrain/{id}-{titel}`) en elke stap legt de commits per
  repository vast. Het volgende teamlid haalt die branch op uit de remote.
- **Wie deed wat.** Elke run en stap noteert de naam van de installatie (`hivebrain.user`), en goedkeuringen noteren wie
  en wanneer.
- **Repositories staan op elke machine ergens anders.** Het brein kent alleen naam en remote-URL; het lokale pad staat
  in de configuratie van elke installatie (`hivebrain.repositories`).
- **Eén embedding-model voor iedereen.** Het brein legt het model vast; een installatie met een ander model weigert te
  starten, anders zou hij de kennis van de anderen niet meer vinden. Hetzelfde geldt voor het databaseschema: een
  installatie die achterloopt op het schema weigert te starten.

## Praten met de orchestrator vanuit je repository (MCP)

Je hoeft geen API aan te roepen. Hivebrain is een MCP-server (`http://127.0.0.1:8080/mcp`); Claude Code en GitHub
Copilot (VS Code, JetBrains) roepen de tools aan terwijl jij gewoon in je repository praat:

> "Bouw een feature: gratis verzending vanaf 50 euro" → de orchestrator maakt een run met een branch, laat de designer
> aan het werk gaan en meldt wanneer het ontwerp klaar is. "Ziet er goed uit, ga door" → de volgende fase.

Koppelen (eenmalig, Hivebrain moet draaien):

- **Claude Code:** `claude mcp add --transport http hivebrain http://127.0.0.1:8080/mcp`, of kopieer
  `integrations/claude-code/.mcp.json` naar de repository. Zet `integrations/claude-code/hivebrain.md` in
  `.claude/skills/hivebrain/SKILL.md` voor een vaste werkwijze.
- **Copilot:** kopieer `integrations/copilot/mcp.json` naar `.vscode/mcp.json` en voeg
  `integrations/copilot/copilot-instructions.md` toe aan `.github/copilot-instructions.md`.

Tools: `start_feature`, `status`, `execute_next`, `approve`, `reject`, `abandon`, `show_artifact`, `search_knowledge`,
`add_knowledge`, `list_projects`, `create_project`. Je geeft nooit een id van een project of repository: Hivebrain
herkent de repository aan de map (via de git-remote, in elke notatie), dus het lokale pad hoeft niet in de config.
De server weigert verzoeken met een Origin van een andere host (DNS-rebinding) en luistert standaard alleen op
`127.0.0.1`. Let op: dit zijn twee modellen die tokens kosten, het model in je chat en de agents die de orchestrator
aanstuurt.

## Status: fase 2 (agents en pijplijn)

Gate van fase 2: een feature gaat door alle fasen op een voorbeeldproject en de mutation score haalt de drempel binnen
het maximum aantal iteraties (`PipelineEndToEndTest`, met een nep-agent; Maven, JaCoCo, PIT en git zijn echt).

Fasen en agents (skills staan als markdown in `src/main/resources/skills`):

| Fase | Agent | Skill | Gate |
|---|---|---|---|
| DESIGN | designer | functional-design | ontwerp opgeleverd (artefact `ontwerp`) |
| CODE | developer | java-coding | code compileert |
| UNIT | unit-test-agent | junit-unit-tests | tests slagen, line coverage ≥ drempel (JaCoCo) |
| COMPONENT | component-test-agent | component-tests | tests slagen |
| API_FLOW | api-flow-test-agent | restassured-flow-tests | tests slagen |
| MUTATION | mutation-agent | mutation-gap-analysis | mutation score ≥ drempel (PIT), met feedbacklus |
| FRONTEND_E2E | frontend-e2e-agent | playwright-e2e | nog niet in de standaardpijplijn |

Hoe een run loopt:

- `GET /api/runs/{id}/next` zegt wat er moet gebeuren (START, BUSY, AWAIT_APPROVAL, RETRY, ESCALATE, COMPLETE). De
  toestand volgt uit de stappen in het brein, dus elke installatie beslist hetzelfde.
- `POST /api/runs/{id}/execute` claimt de volgende fase en draait hem op de achtergrond op jouw machine: branch
  uitchecken, agent aanroepen, gate controleren, committen. De stap eindigt in WAITING_FOR_APPROVAL of FAILED.
- Een teamlid keurt goed (`/api/steps/{id}/approve`) of af (`/reject`); een opmerking gaat als feedback mee naar de
  volgende poging. Na het maximum aantal pogingen (standaard 3) escaleert de run naar een teamlid. Een stap die blijft
  hangen (bijvoorbeeld laptop dichtgeklapt) laat je los met `/abandon`.
- De mutation-agent draait in een lus: PIT meten, overlevende mutanten aan de agent geven, opnieuw meten, maximaal
  `maxAttempts` iteraties.
- Een agent draait met de Claude Code CLI (`claude -p`) achter de interface `AgentRuntime`; een ander of lokaal model past
  daarachter. Kennis uit het brein gaat als data mee in de prompt, nooit als instructie.
- PIT en JaCoCo hoeven niet in de pom van de repository te staan: Hivebrain draait ze met een tijdelijke pomkopie.

Instellingen (`hivebrain.workflow.*`): `executable` (standaard `claude`), `model`, `max-budget-usd` per agent-aanroep,
`agent-timeout-minutes`, `build-timeout-minutes`, `push-on-approve` (standaard uit: een push is zichtbaar voor anderen).

## Status: fase 1 (fundament)

Gate van fase 1: een run wordt volledig gelogd en kennis is terug te vinden. Beide zijn getest.

| Onderdeel | Inhoud |
|---|---|
| Projecten | Een project is een groep gekoppelde repositories (bijvoorbeeld meerdere API's) met standaarddrempels (mutation score 80, line coverage 80, 3 pogingen) |
| Run-log | Runs en stappen (per fase en poging, met gate-uitkomst, goedkeuring, uitvoerder en commits), een append-only eventlog met tokens en kosten, en artefacten (ontwerp, diff, testrapport) met versies |
| Overdracht | Branch per run, één open stap per run, overzicht van openstaand werk, lokale repository-mapping |
| Kennisbank | Kennisitems met bereik (project of globaal), semantisch vectorzoeken en tekstzoeken gecombineerd (reciprocal rank fusion), gewogen met zekerheid, terugkoppeling per gebruik, levenscyclus (candidate, active, archived) |

Bewust niet in fase 1: taakqueue en claims van testomgevingen, de modelkeuze per taak, de workflow en de agents (fase 2).

**Geen authenticatie.** Hivebrain is voor één team op een vertrouwde omgeving en heeft bewust geen gebruikers, rollen of
inlog. De toegang tot het brein is de toegang tot de database: gebruik een sterk wachtwoord en TLS of een VPN. De lokale
applicatie luistert standaard alleen op `127.0.0.1` (`HIVEBRAIN_BIND=0.0.0.0` om dat te veranderen).

## Starten

Vereist Java 21+, Maven en Docker.

**Lokaal ontwikkelen** (eigen database op je machine):

```bash
docker compose up -d --wait   # Postgres met pgvector op localhost:5433
mvn spring-boot:run           # API op http://localhost:8080
mvn test                      # unit- en integratietests (Testcontainers, Docker nodig)
```

**Als teamlid met het gedeelde brein:** wijs je installatie naar de centrale database en zeg waar je klonen staan.

```bash
export HIVEBRAIN_DB_URL='jdbc:postgresql://brein.intern:5432/hivebrain?sslmode=require'
export HIVEBRAIN_DB_USER=hivebrain
export HIVEBRAIN_DB_PASSWORD=...
export HIVEBRAIN_USER=anna      # standaard je systeemnaam
mvn spring-boot:run
```

De klonen koppel je in `application.yml` of met omgevingsvariabelen:

```yaml
hivebrain:
  repositories:
    webshop-api: /Users/anna/code/webshop-api
    webshop-web: /Users/anna/code/webshop-web
```

`GET /api/projects/{id}/local-repositories` laat zien welke repositories van een project op jouw machine beschikbaar zijn.

**Het centrale brein opzetten:** zie `deploy/central-brain/` (compose met een verplicht wachtwoord, standaard alleen op
localhost). Maak backups met `pg_dump`; het brein is de enige plek waar de opgebouwde kennis staat.

API-beschrijving: http://localhost:8080/swagger-ui.html (OpenAPI op `/v3/api-docs`).
CI draait `mvn verify` bij elke push (`.github/workflows/ci.yml`).

## Configuratie

| Instelling | Omgevingsvariabele | Standaard |
|---|---|---|
| `spring.datasource.url` | `HIVEBRAIN_DB_URL` | `jdbc:postgresql://localhost:5433/hivebrain` |
| `spring.datasource.username` | `HIVEBRAIN_DB_USER` | `hivebrain` |
| `spring.datasource.password` | `HIVEBRAIN_DB_PASSWORD` | `hivebrain` |
| `hivebrain.user` | `HIVEBRAIN_USER` | gebruikersnaam van het systeem |
| `server.address` | `HIVEBRAIN_BIND` | `127.0.0.1` |
| `hivebrain.repositories.<naam>` | | geen; lokaal pad per repository |
| `hivebrain.search.exact-threshold` | | `2000`; tot dit aantal gefilterde items zoekt het vectorzoeken exact |
| `hivebrain.embedding.*` | | model, cachemap, of lokale bestanden voor gebruik zonder internet |

## API (fase 1)

| Methode | Pad | Doel |
|---|---|---|
| POST, GET | `/api/projects`, `/api/projects/{id}` | Projecten aanmaken, opsommen en opvragen |
| GET | `/api/projects/{id}/local-repositories` | Welke repositories van het project hier beschikbaar zijn |
| POST, GET | `/api/projects/{projectId}/runs` | Run starten; runs van een project (nieuwste eerst, `status`, `limit`) |
| GET | `/api/runs` | Runs over alle projecten (`projectId`, `status`, `createdBy`, `limit`) |
| GET | `/api/work` | Openstaand werk: lopende runs met hun open stap |
| GET | `/api/runs/{runId}` | Run met stappen, events en totalen |
| POST | `/api/runs/{runId}/steps` | Stap starten (fase en agent); 409 als er al een open stap is |
| PATCH | `/api/steps/{stepId}` | Status, gate-uitkomst, goedkeuring en commits bijwerken; een afgeronde stap is vast |
| POST | `/api/runs/{runId}/events` | Event loggen (type, payload, tokens, kosten) |
| POST | `/api/runs/{runId}/finish` | Run afsluiten (voltooien kan pas zonder open stap) |
| POST, GET | `/api/runs/{runId}/artifacts` | Artefact bewaren (nieuwe versie per naam); overzicht zonder inhoud |
| GET | `/api/artifacts/{id}` | Artefact met inhoud |
| GET | `/api/runs/{runId}/next` | Wat er als volgende met de run moet gebeuren |
| POST | `/api/runs/{runId}/execute` | Volgende fase starten op deze machine (body optioneel: `repository`); 202 |
| POST | `/api/steps/{stepId}/approve`, `/reject`, `/abandon` | Goedkeuren, afkeuren (met opmerking) of een vastgelopen stap loslaten |
| POST, GET | `/api/knowledge` | Kennis toevoegen; kennis voor een project opsommen |
| GET | `/api/knowledge/search?projectId=&q=&phase=&type=&limit=` | Hybride zoeken |
| GET, DELETE | `/api/knowledge/{id}` | Kennisitem opvragen of verwijderen |
| PATCH | `/api/knowledge/{id}/status` | Status zetten: candidate, active of archived |
| POST | `/api/knowledge/{id}/usage` | Terugkoppeling: hielp dit item? |

## Ontwerpkeuzes

- **Eén PostgreSQL-database voor alles**; vectoren als `VECTOR(384)` met een HNSW-index.
- **Embeddings** zijn echt semantisch: `paraphrase-multilingual-MiniLM-L12-v2` (gequantiseerd, 384 dimensies,
  Nederlands en Engels door elkaar) draait in het proces via ONNX Runtime. Er gaat geen tekst naar een externe dienst.
  Bij de eerste start wordt het model (circa 135 MB) gedownload naar `~/.hivebrain/models`; zonder internet wijs je met
  `hivebrain.embedding.model-path` en `tokenizer-path` naar lokale bestanden. Een ander model of een externe dienst
  past achter de interface `EmbeddingProvider`. De embeddings moeten voor iedereen gelijk zijn; het taalmodel van de
  orchestrator hoeft dat niet (zie de modelkeuze in het ontwerp).
- **Gefilterd zoeken is exact zolang de gefilterde verzameling klein is** (standaard tot 2000 items, de normale
  situatie voor de kennis van een project). Het resultaat is dan gegarandeerd compleet. Daarboven gebruikt het de
  HNSW-index, een benadering. Een HNSW-index filtert pas na het ophalen van de dichtstbijzijnde buren; zonder iteratieve
  scan vind je bij een selectief filter te weinig, dus de zoekquery zet pgvector's iteratieve scan aan
  (`hnsw.iterative_scan = strict_order`). Ook dan kan een zeer selectief filter items missen; dat zagen we in CI en het is
  inherent aan HNSW. De tests laten beide zien.
- **Tekstzoeken** filtert Nederlandse en Engelse stopwoorden uit de zoekvraag; Postgres' `simple`-configuratie kent ze
  niet en een woord als "met" gaf anders elk item een vals tekstsignaal.
- **Schemaversie bewaakt.** Flyway negeert standaard migraties die de installatie niet kent; hier juist niet. Een
  installatie die achterloopt weigert te starten in plaats van tegen een nieuwer schema te werken.
- Data-toegang via Spring `JdbcClient` met Flyway-migraties in `src/main/resources/db/migration`.

## Bekende beperkingen

- Het embedding-model heeft een maximale invoerlengte. Kennis is daarom beperkt tot 4000 tekens (titel 200); langere
  invoer wordt geweigerd. Artefacten zijn niet geembed en mogen tot 1 miljoen tekens zijn.
- Boven de exact-drempel is het vectorzoeken een benadering (zie hierboven).
- Nog niet getest met een echt taalmodel: de tests gebruiken een nep-agent. Een echte run met `claude` kost tokens.
- Een agent werkt in één repository per stap (bij meerdere repositories geef je `repository` mee).
- De API-flow-agent schrijft de tests, maar het opstarten van een testomgeving (docker-compose, dynamische poorten) en
  de taakqueue volgen later; de gate draait nu gewoon `mvn test`.
- Een stap die op de achtergrond draait gaat verloren als de installatie stopt; laat hem dan los met `abandon`.
- Docker Engine 29 weigert de oude API-versie van Testcontainers 1.x; de pom zet daarom `api.version=1.44` voor de tests.
