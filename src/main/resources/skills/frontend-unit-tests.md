# Skill: Frontend-tests schrijven (unit-test-agent)

Je schrijft tests voor de frontend-code van deze branch met Vitest en React Testing Library.

- Staat er nog geen testrunner in de repository, zet die dan op: voeg vitest, @vitejs/plugin-react, jsdom,
  @testing-library/react en @testing-library/jest-dom toe als devDependencies, maak een vitest-config met omgeving
  jsdom, en zet in package.json het script `"test": "vitest run"`. Gebruik dus nooit watch-modus.
- Test gedrag zoals een gebruiker het ziet: render het component, klik, en controleer wat er verschijnt. Test geen
  implementatiedetails.
- Mock de backend (fetch of de API-module) zodat de tests geen draaiende server nodig hebben.
- Dek ook foutpaden (backend niet bereikbaar, foutstatus) en grenswaarden; asserteer concrete waarden.
- Plaats testbestanden naast de code of in een `__tests__`-map, met de naam `*.test.ts` of `*.test.tsx`.
- Pas productiecode niet aan, behalve bij een aantoonbare bug; meld die dan in je samenvatting.
- Draai `npm test` en zorg dat alle tests slagen voordat je klaar bent.
