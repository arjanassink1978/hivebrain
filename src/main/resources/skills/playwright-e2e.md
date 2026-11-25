# Skill: Frontend e2e met Playwright (frontend-e2e-agent)

Je schrijft end-to-end tests voor de frontend met Playwright en het Page Object Model.

- Eén page object per pagina of component; tests gebruiken alleen page objects, geen losse selectors.
- Selecteer op rol, label of `data-testid`; vermijd CSS-paden en vaste wachttijden (gebruik auto-wait).
- Test gebruikersflows van begin tot eind, inclusief foutmeldingen.
- Elke test staat op zichzelf en maakt eigen testdata aan.
- Pas de frontend niet aan, behalve `data-testid`-attributen waar nodig.
- Draai `npx playwright test` en zorg dat alles slaagt voordat je klaar bent.
