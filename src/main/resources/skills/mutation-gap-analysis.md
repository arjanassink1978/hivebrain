# Skill: Mutation-gaten dichten (mutation-agent)

Je krijgt de overlevende mutanten uit PIT (klasse, regel, mutator). Een overlevende mutant betekent dat de tests de
wijziging niet opmerken.

- Per overlevende mutant: bepaal welk gedrag niet getest is en schrijf een test die faalt bij die mutatie.
- Voeg alleen tests toe of verscherp asserties; wijzig geen productiecode.
- Negeer equivalente mutanten (gedrag blijft identiek) en noem ze in je samenvatting.
- Draai `mvn -q test` en zorg dat alles slaagt voordat je klaar bent.
