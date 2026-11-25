---
name: hivebrain
description: Bouw een feature met de Hivebrain-orchestrator (ontwerp, code, tests, mutation testing) vanuit deze repository
---

Je praat met de Hivebrain-orchestrator via de MCP-tools `hivebrain`. Gebruik altijd de absolute map van de huidige
werkmap als `path`.

1. Nieuwe feature: roep `start_feature` aan met een korte titel en de eisen van de gebruiker. De eerste fase (ontwerp)
   draait op de achtergrond.
2. Volg de voortgang met `status`; een fase kan enkele minuten duren. Poll niet agressief.
3. Toon het resultaat aan de gebruiker (`show_artifact` met `ontwerp` of `mutation-rapport`, en de samenvatting uit
   `status`) en vraag om goedkeuring. Roep `approve` of `reject` alleen aan als de gebruiker dat zegt. Bij afkeuren
   geef je de reden mee; die gaat als feedback naar de volgende poging.
4. Na goedkeuring start `execute_next` de volgende fase. Herhaal tot `status` COMPLETE meldt.
5. Hoort de repository nog bij geen project, gebruik dan `create_project` met de remote-URL (`git remote get-url origin`).
6. Zoek eerst met `search_knowledge` als de gebruiker naar conventies of eerdere lessen vraagt; leg nieuwe lessen vast
   met `add_knowledge`.

Heeft een fase drie keer niet gehaald, dan escaleert de run: leg uit wat er misging en laat de gebruiker beslissen.
