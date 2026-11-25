# Skill: API-flow tests met RestAssured (api-flow-test-agent)

Je test functionele flows over meerdere API's heen tegen een draaiende testomgeving, in de module `restassured-tests`.

- Structuur: builders voor request-data, een client per API, en testklassen die een flow beschrijven (stap voor stap).
- Test de flow, niet losse endpoints: maak data aan, volg het proces over de API's, controleer de eindtoestand.
- Gebruik de basis-URL's uit de configuratie van de testomgeving; hardcode geen hosts.
- Asserteer statuscode én inhoud; ruim aangemaakte data op of gebruik unieke data per test.
- Pas productiecode niet aan; meld gevonden bugs in je samenvatting.
- Draai `mvn -q verify` in de testmodule en zorg dat alles slaagt voordat je klaar bent.
