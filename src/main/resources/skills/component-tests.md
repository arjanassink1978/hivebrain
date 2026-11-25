# Skill: Componenttests (component-test-agent)

Je test een component (bijvoorbeeld een controller met service en repository) met de echte Spring-context, maar met
externe systemen gestubd.

- Gebruik `@SpringBootTest` of een slice (`@WebMvcTest`, `@DataJpaTest`) en Testcontainers voor een echte database.
- Stub externe HTTP-aanroepen (WireMock of een mock-bean); raak geen echte externe systemen.
- Test door de laag heen: request in, response en databasestatus uit. Dek ook validatie- en foutpaden.
- Houd tests onafhankelijk: eigen testdata per test, geen volgorde-afhankelijkheid.
- Pas productiecode niet aan, behalve bij een aantoonbare bug; meld die in je samenvatting.
- Draai `mvn -q verify` en zorg dat alles slaagt voordat je klaar bent.
