# Hivebrain

Orchestrator voor een swarm van agents die samen software bouwen en testen, en die kennis opbouwt uit elke run.
Het functioneel ontwerp staat in Claude Docs (Functioneel ontwerp: Agent Orchestrator).

## Snelstart

**Nodig:** Java 21+, Maven, Docker, git, en de [Claude Code](https://claude.com/claude-code) CLI waarin je bent ingelogd
(`claude` werkt in je terminal). De agents draaien via jouw Claude-account en kosten dus tokens. De pipeline is nu
gericht op Maven/Java-repositories.

**1. Hivebrain starten (eenmalig per sessie, in een eigen terminal laten staan)**

```bash
git clone https://github.com/arjanassink1978/hivebrain && cd hivebrain
docker compose up -d --wait     # lokaal brein: Postgres met pgvector op localhost:5433
mvn spring-boot:run             # MCP-server op http://127.0.0.1:8080/mcp
```

De eerste start downloadt een embedding-model (circa 135 MB). Werk je met een gedeeld brein van het team, zet dan eerst
de omgevingsvariabelen uit het kopje "Starten" en sla `docker compose` over.

**Vanuit deze repository hoef je niets te starten:** open Claude Code (of VS Code met Copilot) in de hivebrain-map.
Claude Code verbindt via `.mcp.json` met `bin/hivebrain-mcp`. Dat script start Postgres en de orchestrator als ze nog
niet draaien (`bin/hivebrain-start`) en geeft het MCP-verkeer door aan de service, dus de verbinding is pas klaar als
Hivebrain draait. Daarna gebruik je `/hivebrain` (zie `.claude/commands/hivebrain.md`). VS Code met Copilot
start Hivebrain via een taak bij het openen van de map en koppelt via `.vscode/mcp.json`. De eerste keer bouwt het
script de jar, dat duurt even (`MCP_TIMEOUT` in `.claude/settings.json` staat daarop ingesteld). Vereist: Docker, Java,
Maven en Python 3. Logs staan in `~/.hivebrain/hivebrain.log`.
De live visualisatie (Hive Flow) zit in Hivebrain zelf en staat op http://127.0.0.1:8080/flow; zie "Live visualisatie" hieronder.
Hivebrain kiest zelf per taak een model (goedkoop waar het kan, duurder na een mislukte poging). Wil je één model voor alles, zet dan `HIVEBRAIN_WORKFLOW_MODEL=haiku`; een budget per aanroep met `HIVEBRAIN_WORKFLOW_MAX_BUDGET_USD=0.5`.

**2. Je AI-client koppelen (eenmalig)**

- Claude Code: `claude mcp add --transport http --scope user hivebrain http://127.0.0.1:8080/mcp`
  (`--scope user` maakt hem beschikbaar in al je repositories). Controleer met `claude mcp list`.
- Copilot: kopieer `integrations/copilot/mcp.json` naar `.vscode/mcp.json` van je repository.
- Optioneel: `integrations/claude-code/hivebrain.md` als skill in `.claude/skills/hivebrain/SKILL.md`, of
  `integrations/copilot/copilot-instructions.md` in `.github/copilot-instructions.md`, voor een vaste werkwijze.

**3. Een project aanmaken (eenmalig per team, daarna deelt iedereen het via het brein)**

Open Claude Code in een van je repositories en zeg bijvoorbeeld: *"Maak een Hivebrain-project 'webshop' met deze
repository als 'webshop-api'; gebruik de remote-URL van origin."* Een project is een groep repositories; daarna
herkent Hivebrain elke kloon van die repository aan zijn git-remote.

**4. Een feature bouwen**

Ga in de kloon van de repository staan, start Claude Code en praat gewoon:

1. *"Bouw een feature: gratis verzending vanaf 50 euro."* De orchestrator maakt een run met een branch
   (`hivebrain/<id>-<titel>`) en laat de designer een ontwerp maken.
2. *"Hoe staat het ervoor?"* toont de status. Een fase draait op de achtergrond en kan enkele minuten duren.
3. *"Laat het ontwerp zien."* Daarna: *"Ziet er goed uit, ga door"* (goedkeuren) of *"Afkeuren, want we hebben ook
   een gratis-verzendingsgrens per land nodig"* (de reden gaat mee als feedback naar de volgende poging).
4. Elke goedkeuring start de volgende fase: code, unit tests, componenttests, API-flow tests, mutation testing.
   Elke fase heeft een gate (bijvoorbeeld: compileert, tests slagen, coverage en mutation score minimaal 80%). Haalt hij
   die niet, dan volgt automatisch een nieuwe poging; na 3 pogingen stopt de run en beslis jij.
5. Is de laatste fase goedgekeurd, dan is de run voltooid en staat al het werk als commits op de runbranch.

**Een collega neemt het over:** hij opent dezelfde repository, vraagt *"Wat staat er open?"* en zegt *"Ga verder met
de volgende fase"*. De run staat in het brein; de code haalt hij op via de branch (zie hieronder).

**Wat Hivebrain op jouw machine doet:** de runbranch uitchecken (weigert bij niet-gecommitte wijzigingen), `claude -p`
aanroepen om in de kloon te werken, Maven/JaCoCo/PIT draaien en per fase committen. Na elke fase wordt de runbranch
naar de remote gepusht (zet `hivebrain.workflow.push-after-phase=false` om dat uit te zetten), zodat een collega de run kan
voortzetten. Pas het model of de kosten
aan met `hivebrain.workflow.model` en `hivebrain.workflow.max-budget-usd`.

**Als er iets misgaat**

| Melding of situatie | Wat te doen |
|---|---|
| "hoort bij geen enkel project" | Maak het project aan (stap 3) met de remote-URL van deze repository |
| "niet-gecommitte wijzigingen" | Commit of stash je wijzigingen en probeer opnieuw |
| Fase blijft op BUSY staan (laptop dichtgeklapt, Hivebrain herstart) | *"Laat die fase los"* (`abandon`), daarna opnieuw uitvoeren |
| Fase mislukt | De samenvatting van de gate staat in de status; laat het opnieuw proberen of keur af met een reden |
| Run escaleert na 3 pogingen | Beslis zelf: pas de repository aan en probeer opnieuw, of breek de run af (*"breek de run af"*) |

Let op: dit is nog niet getest met een echt taalmodel, alleen met een nep-agent (zie Bekende beperkingen). Probeer het
eerst op een klein project.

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

- **De run staat in het brein.** Wie de status opvraagt (`status`) ziet welke stap open staat en kan de volgende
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

Hivebrain is een MCP-server (`http://127.0.0.1:8080/mcp`); Claude Code en GitHub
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

## Status: fase 2 (agents en pipeline)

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
| FRONTEND_E2E | frontend-e2e-agent | playwright-e2e | nog niet in de standaardpipeline |

Frontend-repositories (een `package.json` en geen `pom.xml`) hebben een eigen, kortere pipeline: DESIGN, CODE en UNIT.
Hivebrain herkent dat bij `start_feature` aan de map waarin je werkt. De agents krijgen dan de skills `frontend-coding`
en `frontend-unit-tests` (Vitest en React Testing Library), en de controles draaien met npm in plaats van Maven:

| Fase | Skill | Gate |
|---|---|---|
| CODE | frontend-coding | `npm run build` slaagt (type-controle en build) |
| UNIT | frontend-unit-tests | `npm test` slaagt (eenmalig, geen watch-modus) |

Een feature die zowel backend als frontend raakt, loopt als twee runs binnen hetzelfde project: een vanuit elke
repository. Componenttests, API-flow en mutation testing bestaan alleen voor Java-repositories (`PipelineEndToEndTest` en
`FrontendPipelineEndToEndTest`).

Hoe een run loopt:

- `status` zegt per run wat er moet gebeuren (START, BUSY, AWAIT_APPROVAL, RETRY, ESCALATE, COMPLETE). De
  toestand volgt uit de stappen in het brein, dus elke installatie beslist hetzelfde.
- `execute_next` (of `start_feature` voor de eerste fase) claimt de volgende fase en draait hem op de achtergrond op jouw machine: branch
  uitchecken, agent aanroepen, gate controleren, committen. De stap eindigt in WAITING_FOR_APPROVAL of FAILED.
- Een teamlid keurt goed (`approve`) of af (`reject`); een opmerking gaat als feedback mee naar de
  volgende poging. Na het maximum aantal pogingen (standaard 3) escaleert de run naar een teamlid. Een stap die blijft
  hangen (bijvoorbeeld laptop dichtgeklapt) laat je los met `abandon`.
- De mutation-agent draait in een lus: PIT meten, overlevende mutanten aan de agent geven, opnieuw meten, maximaal
  `maxAttempts` iteraties.
- Een agent draait met de Claude Code CLI (`claude -p`) achter de interface `AgentRuntime`; een ander of lokaal model past
  daarachter. Kennis uit het brein gaat als data mee in de prompt, nooit als instructie.
- PIT en JaCoCo hoeven niet in de pom van de repository te staan: Hivebrain draait ze met een tijdelijke pomkopie.

Instellingen (`hivebrain.workflow.*`): `executable` (standaard `claude`), `model`, `max-budget-usd` per agent-aanroep,
`agent-timeout-minutes`, `build-timeout-minutes`, `push-after-phase` (standaard aan: een collega kan de run alleen voortzetten als de branch op de remote staat).

## Status: fase 1 (fundament)

Gate van fase 1: een run wordt volledig gelogd en kennis is terug te vinden. Beide zijn getest.

| Onderdeel | Inhoud |
|---|---|
| Projecten | Een project is een groep gekoppelde repositories (bijvoorbeeld meerdere API's) met standaarddrempels (mutation score 80, line coverage 80, 3 pogingen) |
| Run-log | Runs en stappen (per fase en poging, met gate-uitkomst, goedkeuring, uitvoerder en commits), een append-only eventlog met tokens en kosten, en artefacten (ontwerp, diff, testrapport) met versies |
| Overdracht | Branch per run, één open stap per run, overzicht van openstaand werk, lokale repository-mapping |
| Kennisbank | Kennisitems met bereik (project of globaal), semantisch vectorzoeken en tekstzoeken gecombineerd (reciprocal rank fusion), gewogen met zekerheid, terugkoppeling per gebruik, levenscyclus (candidate, active, archived; kennis die een teamlid zelf laat vastleggen is meteen actief, voorgestelde lessen blijven kandidaat tot een teamlid ze activeert) |

Bewust niet in fase 1: taakqueue en claims van testomgevingen, de modelkeuze per taak, de workflow en de agents (fase 2).

**Geen authenticatie.** Hivebrain is voor één team op een vertrouwde omgeving en heeft bewust geen gebruikers, rollen of
inlog. De toegang tot het brein is de toegang tot de database: gebruik een sterk wachtwoord en TLS of een VPN. De lokale
applicatie luistert standaard alleen op `127.0.0.1` (`HIVEBRAIN_BIND=0.0.0.0` om dat te veranderen).

## Starten

Vereist Java 21+, Maven en Docker.

**Lokaal ontwikkelen** (eigen database op je machine):

```bash
docker compose up -d --wait   # Postgres met pgvector op localhost:5433
mvn spring-boot:run           # MCP-server op http://localhost:8080/mcp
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

Via MCP hoeft dit pad niet in te stellen: de map waarin je werkt wordt herkend aan de git-remote.

**Het centrale brein opzetten:** zie `deploy/central-brain/` (compose met een verplicht wachtwoord, standaard alleen op
localhost). Maak backups met `pg_dump`; het brein is de enige plek waar de opgebouwde kennis staat.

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

## Tools (MCP)

Er is bewust geen REST-API: alles loopt via de MCP-server op `/mcp`. De services eronder zijn gewoon Java, dus een API
of UI kan er later weer bovenop.

| Tool | Doel |
|---|---|
| `start_feature` | Run met branch aanmaken en de eerste fase starten (`execute: false` om alleen aan te maken) |
| `status` | Waar het werk staat: met `runId` één run, met `project` (naam) of `path` alle lopende runs van dat project; zonder bekend project een overzicht van alle projecten |
| `execute_next` | Volgende fase uitvoeren in de repository waarin je werkt |
| `approve`, `reject`, `abandon` | Besluit over de wachtende fase (reject met reden), of een vastgelopen fase loslaten |
| `abort_run` | Een run afbreken |
| `show_artifact` | Artefact van een run tonen (`ontwerp`, `mutation-rapport`), of een overzicht |
| `search_knowledge`, `list_knowledge`, `add_knowledge`, `set_knowledge_status` | Kennis zoeken, overzien (ook de kandidaten), vastleggen en activeren of archiveren; zoeken en vastleggen kan met `project` (naam) of `path` |
| `list_projects`, `create_project` | Projecten en hun repositories |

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
- Een run kan over meerdere repositories lopen (`start_feature` met `repositories`): één ontwerp, één goedkeuring per fase,
  en elke fase draait in de repositories waar hij bij hoort. Alle repositories gebruiken dezelfde branchnaam. De andere
  repositories staan in `hivebrain.repositories.<naam>` of naast de repository waarin je werkt.
- De API-flow-agent schrijft de tests, maar het opstarten van een testomgeving (docker-compose, dynamische poorten) en
  de taakqueue volgen later; de gate draait nu gewoon `mvn test`.
- Een stap die op de achtergrond draait gaat verloren als de installatie stopt; laat hem dan los met `abandon`.
- Docker Engine 29 weigert de oude API-versie van Testcontainers 1.x; de pom zet daarom `api.version=1.44` voor de tests.

## Live visualisatie

Open `http://127.0.0.1:8080/flow` tijdens of na een run. `bin/hivebrain-start` toont deze URL bij elke start (ook in de
melding van Claude Code bij het openen van de repository); met `HIVEBRAIN_FLOW_OPEN=on` opent hij bij een verse start ook
in je browser. Je ziet de orchestrator en de agents bewegen, met model, tokens en
kosten per fase, en per agent wat hij deed: gelezen en gewijzigde bestanden (met diff), commando's en resultaten, en wat
hij erbij zei. Alles staat in `run_events`, dus de laatste 10 runs zijn terug te zien, ook na een herstart.

Dubbelklik een bestand of de orchestrator in de graph, of kies "openen" in het logboek, om de bestanden in je IDE te
openen. Het commando stel je in met `hivebrain.flow.open-command` (of `HIVEBRAIN_FLOW_OPEN_COMMAND`, standaard `code`; val
terug op `open`). Alleen mappen waarin een agent werkte of die in `hivebrain.repositories` staan kunnen worden geopend.
