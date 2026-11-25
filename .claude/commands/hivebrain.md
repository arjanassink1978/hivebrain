---
description: Bouw een feature met de Hivebrain-orchestrator (ontwerp, code, tests, mutation testing) vanuit deze repository
argument-hint: [omschrijving van de feature, of leeg voor status]
---

Je praat met de Hivebrain-orchestrator via de MCP-tools van de server `hivebrain`. Gebruik altijd de absolute map van de
huidige werkmap als `path`.

Opdracht van de gebruiker: $ARGUMENTS

Noem in elk antwoord op dit commando de live visualisatie, zodat de gebruiker hem niet hoeft te zoeken:
Hive Flow (live agents, tokens en kosten): http://127.0.0.1:8080/flow

- Is er een opdracht, start dan een nieuwe feature (stap 1).
- Is er geen opdracht, of vraagt de gebruiker naar de status van een project (ook een ander dan dat van deze
  repository), roep dan `status` aan, met `project` als een naam is genoemd (zie `list_projects`), en vat samen wat er
  openstaat en wat de volgende stap is.

1. Nieuwe feature: roep `start_feature` aan met een korte titel en de eisen van de gebruiker. De eerste fase (ontwerp)
   draait op de achtergrond.
   Raakt de feature meerdere repositories van het project (bijvoorbeeld een uitlogknop: backend en frontend), dan
   splits je hem zelf: roep `list_projects` aan, zoek de andere repository als map naast deze (zelfde bovenliggende
   map, naam van de repository; controleer met `git remote get-url origin`), en start per repository een eigen run met
   `start_feature` en het deel van de eisen dat daar hoort. Start de backend eerst en neem het contract (endpoint,
   statuscodes, headers) letterlijk op in de eisen voor de frontend, want een run ziet maar één repository.
   Vraag de gebruiker niet om per repository een prompt. Vind je een map niet, zeg dat dan en ga door met de rest.
   Elke run heeft een eigen `runId` en eigen goedkeuringen; houd ze apart bij en meld welke run waar op wacht.
2. Wacht niet op de gebruiker: direct na `start_feature`, `execute_next` of `approve` met een volgende fase draai je
   `bin/hivebrain-wait <runId>` (absoluut pad in deze repository) als **achtergrondcommando** (`run_in_background`).
   Het eindigt zodra de fase klaar is en je wordt dan automatisch teruggeroepen. Poll niet zelf met `status`.
   Meld de gebruiker dat je op de achtergrond wacht en dat hij ondertussen gewoon verder kan.
3. Als het wachtcommando klaar is: toon het resultaat aan de gebruiker (`show_artifact` met `ontwerp` of `mutation-rapport`, en de samenvatting uit
   `status`) en vraag om goedkeuring. Roep `approve` of `reject` alleen aan als de gebruiker dat zegt. Bij afkeuren
   geef je de reden mee; die gaat als feedback naar de volgende poging.
   Vraag de gebruiker bij een afkeuring altijd of die reden ook als les voor dit project bewaard moet worden
   (`saveAsLesson`). Alleen bij ja zet je `saveAsLesson` op true; bewaar nooit een les zonder dat de gebruiker dat wil.
   Staan er in `status` voorgestelde lessen (Hivebrain stelde ze zelf voor nadat een mislukte controle bij een volgende
   poging slaagde), vraag de gebruiker per les of die actief moet worden (`set_knowledge_status` met `active`), of
   weg mag (`archived`). Zet nooit zelf een les op active.
   Een afkeuring start de nieuwe poging niet zelf: roep direct na `reject` `execute_next` aan (poging 2 of 3 van
   dezelfde fase) en draai daarna weer `bin/hivebrain-wait <runId>` op de achtergrond.
4. Na goedkeuring start `execute_next` de volgende fase. Herhaal tot `status` COMPLETE meldt.
5. Hoort de repository nog bij geen project, gebruik dan `create_project` met de remote-URL (`git remote get-url origin`).
6. Zoek eerst met `search_knowledge` als de gebruiker naar conventies of eerdere lessen vraagt; leg nieuwe lessen vast
   met `add_knowledge`. Is een projectnaam genoemd, geef die mee als `project`.
   Kennis die de gebruiker zelf laat vastleggen is meteen actief; zet `candidate` alleen op true als hij het eerst
   wil laten beoordelen. Leg nooit uit jezelf kennis vast.
   Vraagt de gebruiker welke kennis er is of welke kandidaten er wachten, gebruik dan `list_knowledge` (met `status`
   `candidate` voor de kandidaten).

Heeft een fase drie keer niet gehaald, dan escaleert de run: leg uit wat er misging en laat de gebruiker beslissen.
