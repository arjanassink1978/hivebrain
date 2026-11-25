package io.techchamps.hivebrain.knowledge;

import io.techchamps.hivebrain.TestcontainersConfig;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.KnowledgeItem;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.NewKnowledge;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.Scope;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.SearchHit;
import io.techchamps.hivebrain.project.Project;
import io.techchamps.hivebrain.project.ProjectService;
import io.techchamps.hivebrain.team.Team;
import io.techchamps.hivebrain.team.TeamService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/** Gate fase 1: kennis is terug te vinden. */
@SpringBootTest
@Import(TestcontainersConfig.class)
class KnowledgeSearchIntegrationTest {

    @Autowired
    TeamService teams;
    @Autowired
    ProjectService projects;
    @Autowired
    KnowledgeService knowledge;

    Team team;
    Project projectA;
    Project projectB;

    @BeforeEach
    void setUp() {
        team = teams.create("team-" + UUID.randomUUID());
        projectA = projects.create(team.id(), "a", null);
        projectB = projects.create(team.id(), "b", null);
    }

    @Test
    void findsKnowledgeByMeaningfulWords() {
        KnowledgeItem item = add(Scope.TEAM, null, "UNIT", "test-pattern",
                "Overlevende mutanten doden",
                "Een overlevende mutant bij een vergelijking betekent dat de test de grenswaarde mist. Voeg een test toe op de grens.");
        add(Scope.TEAM, null, "UNIT", "test-pattern", "Naamgeving van tests",
                "Gebruik de vorm methode_situatie_verwachting voor testnamen.");

        List<SearchHit> hits = knowledge.search(team.id(), null, "mutant overlevende grenswaarde", null, null, 5);

        assertThat(hits).isNotEmpty();
        assertThat(hits.getFirst().item().id()).isEqualTo(item.id());
        assertThat(hits.getFirst().textRank()).isEqualTo(1);
        assertThat(hits.getFirst().vectorRank()).isEqualTo(1);
    }

    @Test
    void vectorSearchFindsItemsByMeaningWhereTextSearchFindsNothing() {
        KnowledgeItem item = add(Scope.TEAM, null, "E2E", "test-pattern",
                "Page objects", "Gebruik per pagina een eigen klasse die de knoppen en velden van die pagina beschrijft");
        add(Scope.TEAM, null, "CODE", "convention", "Bloemkool", "Bloemkool met kaas gaat in de oven");

        // Geen enkel woord van de vraag komt in het item voor, dus tekstzoeken vindt niets.
        List<SearchHit> hits = knowledge.search(team.id(), null,
                "hoe houd ik browsertests onderhoudbaar met herbruikbare schermbeschrijvingen", null, null, 5);

        assertThat(hits).isNotEmpty();
        assertThat(hits.getFirst().item().id()).isEqualTo(item.id());
        assertThat(hits.getFirst().textRank()).isNull();
        assertThat(hits.getFirst().vectorRank()).isEqualTo(1);
    }

    @Test
    void findsKnowledgeAcrossDutchAndEnglish() {
        KnowledgeItem item = add(Scope.TEAM, null, "CODE", "convention",
                "Exception handling", "Handle exceptions centrally and return problem details to the caller");
        add(Scope.TEAM, null, "CODE", "convention", "Weer", "Het weer wordt morgen zonnig met een lichte wind");

        List<SearchHit> hits = knowledge.search(team.id(), null, "fouten centraal afhandelen", null, null, 5);

        assertThat(hits.getFirst().item().id()).isEqualTo(item.id());
    }

    @Test
    void projectKnowledgeIsOnlyVisibleInThatProject() {
        add(Scope.PROJECT, projectA.id(), "CODE", "convention", "Pakketstructuur", "Gebruik controller service repository lagen");

        assertThat(knowledge.search(team.id(), projectA.id(), "pakketstructuur lagen", null, null, 5)).hasSize(1);
        assertThat(knowledge.search(team.id(), projectB.id(), "pakketstructuur lagen", null, null, 5)).isEmpty();
        assertThat(knowledge.search(team.id(), null, "pakketstructuur lagen", null, null, 5)).isEmpty();
    }

    @Test
    void teamKnowledgeIsNotVisibleToOtherTeamsButOrganizationKnowledgeIs() {
        Team otherTeam = teams.create("ander-" + UUID.randomUUID());
        String marker = "marker" + UUID.randomUUID().toString().replace("-", "");
        add(Scope.TEAM, null, "CODE", "convention", "Teamregel " + marker, "Alleen voor dit team " + marker);
        KnowledgeItem organizationWide = add(Scope.ORGANIZATION, null, "CODE", "convention",
                "Organisatieregel " + marker, "Voor iedereen " + marker);

        try {
            List<SearchHit> own = knowledge.search(team.id(), null, marker, null, null, 10);
            List<SearchHit> foreign = knowledge.search(otherTeam.id(), null, marker, null, null, 10);

            assertThat(own).extracting(h -> h.item().scope()).containsExactlyInAnyOrder(Scope.TEAM, Scope.ORGANIZATION);
            assertThat(foreign).extracting(h -> h.item().scope()).containsExactly(Scope.ORGANIZATION);
        } finally {
            // Organisatiekennis is zichtbaar voor elk team; laat hem niet achter voor andere tests.
            knowledge.delete(organizationWide.id());
        }
    }

    @Test
    void filtersOnPhaseAndType() {
        add(Scope.TEAM, null, "UNIT", "test-pattern", "Builders", "Gebruik testdata builders voor requests");
        add(Scope.TEAM, null, "API_FLOW", "test-pattern", "Builders", "Gebruik testdata builders voor requests");

        assertThat(knowledge.search(team.id(), null, "testdata builders", "UNIT", null, 10)).hasSize(1);
        assertThat(knowledge.search(team.id(), null, "testdata builders", "API_FLOW", "test-pattern", 10)).hasSize(1);
        assertThat(knowledge.search(team.id(), null, "testdata builders", null, "design-question", 10)).isEmpty();
    }

    @Test
    void feedbackRaisesAndLowersConfidence() {
        KnowledgeItem good = add(Scope.TEAM, null, "UNIT", "test-pattern", "Goede tip", "Een tip over arrange act assert");
        KnowledgeItem bad = add(Scope.TEAM, null, "UNIT", "test-pattern", "Slechte tip", "Een tip over mocking van alles");
        assertThat(good.confidence()).isCloseTo(0.3f, within(0.0001f));

        KnowledgeItem afterGood = null;
        for (int i = 0; i < 3; i++) {
            afterGood = knowledge.recordUsage(good.id(), null, null, true);
        }
        KnowledgeItem afterBad = knowledge.recordUsage(bad.id(), null, null, false);

        // (successen + 0,3 * 3) / (gebruik + 3)
        assertThat(afterGood.confidence()).isCloseTo(0.65f, within(0.0001f));
        assertThat(afterGood.usageCount()).isEqualTo(3);
        assertThat(afterGood.successCount()).isEqualTo(3);
        assertThat(afterBad.confidence()).isCloseTo(0.225f, within(0.0001f));
        assertThat(afterBad.successCount()).isZero();
    }

    @Test
    void provenKnowledgeRanksAboveEquallyRelevantKnowledge() {
        String text = "Gebruik een page object voor elke pagina in de frontend tests";
        KnowledgeItem plain = add(Scope.TEAM, null, "E2E", "test-pattern", "Page objects", text);
        KnowledgeItem proven = add(Scope.TEAM, null, "E2E", "test-pattern", "Page objects", text);
        for (int i = 0; i < 4; i++) {
            knowledge.recordUsage(proven.id(), null, null, true);
        }

        List<SearchHit> hits = knowledge.search(team.id(), null, "page object frontend", null, null, 5);

        assertThat(hits).extracting(h -> h.item().id()).containsExactly(proven.id(), plain.id());
    }

    @Test
    void storesTheEmbeddingModelWithEachItem() {
        KnowledgeItem item = add(Scope.TEAM, null, "CODE", "convention", "Titel", "Inhoud met woorden");

        assertThat(item.embeddingModel()).isEqualTo("paraphrase-multilingual-MiniLM-L12-v2-q8");
    }

    @Test
    void validatesInput() {
        assertThatThrownBy(() -> add(Scope.PROJECT, null, "CODE", "convention", "Titel", "Inhoud"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> knowledge.search(team.id(), null, "  ", null, null, 5))
                .isInstanceOf(IllegalArgumentException.class);

        Team other = teams.create("ander-" + UUID.randomUUID());
        assertThatThrownBy(() -> add(other.id(), Scope.PROJECT, projectA.id(), "CODE", "convention", "Titel", "Inhoud"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private KnowledgeItem add(Scope scope, UUID projectId, String phase, String type, String title, String content) {
        return add(team.id(), scope, projectId, phase, type, title, content);
    }

    private KnowledgeItem add(UUID teamId, Scope scope, UUID projectId, String phase, String type,
                              String title, String content) {
        return knowledge.add(new NewKnowledge(teamId, projectId, scope, phase, type, title, content, null));
    }
}
