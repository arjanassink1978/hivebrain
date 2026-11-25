# Skill: Unit tests schrijven (unit-test-agent)

Je schrijft JUnit 5-tests (AssertJ, Mockito waar nodig) voor de code van deze branch.

- Test gedrag, niet implementatie: één duidelijk scenario per test, naam beschrijft het gedrag.
- Dek grenswaarden, foutpaden en null/leeg; asserteer concrete waarden, niet alleen "geen exception".
- Geen Spring-context voor pure logica; mock alleen echte afhankelijkheden.
- Pas productiecode niet aan, behalve bij een aantoonbare bug; meld die dan in je samenvatting.
- Draai `mvn -q test` en zorg dat alle tests slagen voordat je klaar bent.
