package io.techchamps.hivebrain.knowledge;

import io.techchamps.hivebrain.DatabaseReset;
import io.techchamps.hivebrain.TestcontainersConfig;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.KnowledgeItem;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.NewKnowledge;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.Scope;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.SearchHit;
import io.techchamps.hivebrain.project.Project;
import io.techchamps.hivebrain.project.ProjectService;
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
    DatabaseReset reset;
    @Autowired
    ProjectService projects;
    @Autowired
    KnowledgeService knowledge;

    Project projectA;
    Project projectB;

    @BeforeEach
    void setUp() {
        reset.run();
        projectA = projects.create("a", null);
        projectB = projects.create("b", null);
    }

    @Test
    void findsKnowledgeByMeaningfulWords() {
        KnowledgeItem item = global("UNIT", "test-pattern",
                "Overlevende mutanten doden",
                "Een overlevende mutant bij een vergelijking betekent dat de test de grenswaarde mist. Voeg een test toe op de grens.");
        global("UNIT", "test-pattern", "Naamgeving van tests",
                "Gebruik de vorm methode_situatie_verwachting voor testnamen.");

        List<SearchHit> hits = knowledge.search(null, "mutant overlevende grenswaarde", null, null, 5);

        assertThat(hits).isNotEmpty();
        assertThat(hits.getFirst().item().id()).isEqualTo(item.id());
        assertThat(hits.getFirst().textRank()).isEqualTo(1);
        assertThat(hits.getFirst().vectorRank()).isEqualTo(1);
    }

    @Test
    void vectorSearchFindsItemsByMeaningWhereTextSearchFindsNothing() {
        KnowledgeItem item = global("E2E", "test-pattern",
                "Page objects", "Gebruik per pagina een eigen klasse die de knoppen en velden van die pagina beschrijft");
        global("CODE", "convention", "Bloemkool", "Bloemkool met kaas gaat in de oven");

        // Geen enkel woord van de vraag komt in het item voor, dus tekstzoeken vindt niets.
        List<SearchHit> hits = knowledge.search(null,
                "hoe houd ik browsertests onderhoudbaar met herbruikbare schermbeschrijvingen", null, null, 5);

        assertThat(hits).isNotEmpty();
        assertThat(hits.getFirst().item().id()).isEqualTo(item.id());
        assertThat(hits.getFirst().textRank()).isNull();
        assertThat(hits.getFirst().vectorRank()).isEqualTo(1);
    }

    @Test
    void findsKnowledgeAcrossDutchAndEnglish() {
        KnowledgeItem item = global("CODE", "convention",
                "Exception handling", "Handle exceptions centrally and return problem details to the caller");
        global("CODE", "convention", "Weer", "Het weer wordt morgen zonnig met een lichte wind");

        List<SearchHit> hits = knowledge.search(null, "fouten centraal afhandelen", null, null, 5);

        assertThat(hits.getFirst().item().id()).isEqualTo(item.id());
    }

    @Test
    void projectKnowledgeIsOnlyVisibleInThatProject() {
        project(projectA, "CODE", "convention", "Pakketstructuur", "Gebruik controller service repository lagen");

        assertThat(knowledge.search(projectA.id(), "pakketstructuur lagen", null, null, 5)).hasSize(1);
        assertThat(knowledge.search(projectB.id(), "pakketstructuur lagen", null, null, 5)).isEmpty();
        assertThat(knowledge.search(null, "pakketstructuur lagen", null, null, 5)).isEmpty();
    }

    @Test
    void globalKnowledgeIsVisibleInEveryProjectAndWithoutProject() {
        KnowledgeItem shared = global("CODE", "convention", "Foutafhandeling", "Vertaal domeinexcepties centraal");
        project(projectA, "CODE", "convention", "Foutafhandeling in A", "Vertaal domeinexcepties in project A");

        assertThat(ids(knowledge.search(projectA.id(), "foutafhandeling domeinexcepties", null, null, 10))).hasSize(2);
        assertThat(ids(knowledge.search(projectB.id(), "foutafhandeling domeinexcepties", null, null, 10)))
                .containsExactly(shared.id());
        assertThat(ids(knowledge.search(null, "foutafhandeling domeinexcepties", null, null, 10)))
                .containsExactly(shared.id());
    }

    @Test
    void filtersOnPhaseAndType() {
        global("UNIT", "test-pattern", "Builders", "Gebruik testdata builders voor requests");
        global("API_FLOW", "test-pattern", "Builders", "Gebruik testdata builders voor requests");

        assertThat(knowledge.search(null, "testdata builders", "UNIT", null, 10)).hasSize(1);
        assertThat(knowledge.search(null, "testdata builders", "API_FLOW", "test-pattern", 10)).hasSize(1);
        assertThat(knowledge.search(null, "testdata builders", null, "design-question", 10)).isEmpty();
    }

    @Test
    void feedbackRaisesAndLowersConfidence() {
        KnowledgeItem good = global("UNIT", "test-pattern", "Goede tip", "Een tip over arrange act assert");
        KnowledgeItem bad = global("UNIT", "test-pattern", "Slechte tip", "Een tip over mocking van alles");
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
        KnowledgeItem plain = global("E2E", "test-pattern", "Page objects", text);
        KnowledgeItem proven = global("E2E", "test-pattern", "Page objects", text);
        for (int i = 0; i < 4; i++) {
            knowledge.recordUsage(proven.id(), null, null, true);
        }

        List<SearchHit> hits = knowledge.search(null, "page object frontend", null, null, 5);

        assertThat(hits).extracting(h -> h.item().id()).containsExactly(proven.id(), plain.id());
    }

    @Test
    void storesTheEmbeddingModelWithEachItem() {
        KnowledgeItem item = global("CODE", "convention", "Titel", "Inhoud met woorden");

        assertThat(item.embeddingModel()).isEqualTo("paraphrase-multilingual-MiniLM-L12-v2-q8");
    }

    @Test
    void validatesInput() {
        assertThatThrownBy(() -> add(Scope.PROJECT, null, "CODE", "convention", "Titel", "Inhoud"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> add(Scope.GLOBAL, projectA.id(), "CODE", "convention", "Titel", "Inhoud"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> add(Scope.PROJECT, UUID.randomUUID(), "CODE", "convention", "Titel", "Inhoud"))
                .isInstanceOf(io.techchamps.hivebrain.common.NotFoundException.class);
        assertThatThrownBy(() -> knowledge.search(null, "  ", null, null, 5))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void knowledgeWithoutAPhaseAppliesToEveryPhaseButOtherPhasesDoNot() {
        KnowledgeItem general = global(null, "convention", "Foutafhandeling",
                "Vertaal domeinexcepties centraal naar problem details");
        KnowledgeItem unitOnly = global("UNIT", "convention", "Foutafhandeling testen",
                "Test dat domeinexcepties worden vertaald naar problem details");

        List<UUID> found = ids(knowledge.search(null, "domeinexcepties problem details", "CODE", null, 5));

        assertThat(found).contains(general.id()).doesNotContain(unitOnly.id());
        assertThat(ids(knowledge.search(null, "domeinexcepties problem details", "UNIT", null, 5)))
                .contains(general.id(), unitOnly.id());
    }

    @Test
    void agentsOnlyGetActivatedKnowledge() {
        KnowledgeItem item = global(null, "convention", "Foutafhandeling",
                "Vertaal domeinexcepties centraal naar problem details");

        assertThat(ids(knowledge.search(null, "domeinexcepties", "CODE", null, 5, true))).isEmpty();
        assertThat(ids(knowledge.search(null, "domeinexcepties", "CODE", null, 5))).containsExactly(item.id());

        knowledge.setStatus(item.id(), "active");

        assertThat(ids(knowledge.search(null, "domeinexcepties", "CODE", null, 5, true))).containsExactly(item.id());
    }

    private KnowledgeItem global(String phase, String type, String title, String content) {
        return add(Scope.GLOBAL, null, phase, type, title, content);
    }

    private KnowledgeItem project(Project project, String phase, String type, String title, String content) {
        return add(Scope.PROJECT, project.id(), phase, type, title, content);
    }

    private KnowledgeItem add(Scope scope, UUID projectId, String phase, String type, String title, String content) {
        return knowledge.add(new NewKnowledge(projectId, scope, phase, type, title, content, null));
    }

    private static List<UUID> ids(List<SearchHit> hits) {
        return hits.stream().map(h -> h.item().id()).toList();
    }
}
