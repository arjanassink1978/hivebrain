package io.techchamps.hivebrain.knowledge;

import io.techchamps.hivebrain.DatabaseReset;
import io.techchamps.hivebrain.TestcontainersConfig;
import io.techchamps.hivebrain.common.NotFoundException;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.KnowledgeItem;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.NewKnowledge;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.Scope;
import io.techchamps.hivebrain.project.Project;
import io.techchamps.hivebrain.project.ProjectService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Import(TestcontainersConfig.class)
class KnowledgeManagementIntegrationTest {

    @Autowired
    DatabaseReset reset;
    @Autowired
    ProjectService projects;
    @Autowired
    KnowledgeService knowledge;

    Project project;
    Project otherProject;

    @BeforeEach
    void setUp() {
        reset.run();
        project = projects.create("een", null);
        otherProject = projects.create("twee", null);
    }

    @Test
    void newKnowledgeIsACandidateAndCanBeActivated() {
        KnowledgeItem item = add(Scope.GLOBAL, null, "UNIT", "Titel", "Inhoud over unit tests");

        assertThat(item.status()).isEqualTo("candidate");
        assertThat(knowledge.setStatus(item.id(), "ACTIVE").status()).isEqualTo("active");
        assertThat(knowledge.get(item.id()).status()).isEqualTo("active");
    }

    @Test
    void archivedKnowledgeIsNoLongerFoundButStillListedOnRequest() {
        KnowledgeItem item = add(Scope.GLOBAL, null, "UNIT", "Mutanten", "Overlevende mutanten doden met grenswaarden");

        assertThat(knowledge.search(null, "overlevende mutanten", null, null, 5)).hasSize(1);
        knowledge.setStatus(item.id(), "archived");

        assertThat(knowledge.search(null, "overlevende mutanten", null, null, 5)).isEmpty();
        assertThat(knowledge.list(null, null, null, null, 50)).isEmpty();
        assertThat(knowledge.list(null, "archived", null, null, 50)).extracting(KnowledgeItem::id)
                .containsExactly(item.id());
    }

    @Test
    void listFollowsTheSameVisibilityAsSearchAndFiltersOnAttributes() {
        KnowledgeItem global = add(Scope.GLOBAL, null, "UNIT", "Globaal", "Voor alle projecten");
        KnowledgeItem inProject = add(Scope.PROJECT, project.id(), "CODE", "Projectregel", "Alleen in het eerste project");

        assertThat(knowledge.list(project.id(), null, null, null, 50)).extracting(KnowledgeItem::id)
                .containsExactlyInAnyOrder(global.id(), inProject.id());
        assertThat(knowledge.list(otherProject.id(), null, null, null, 50)).extracting(KnowledgeItem::id)
                .containsExactly(global.id());
        assertThat(knowledge.list(null, null, null, null, 50)).extracting(KnowledgeItem::id)
                .containsExactly(global.id());
        assertThat(knowledge.list(project.id(), null, "CODE", null, 50)).extracting(KnowledgeItem::id)
                .containsExactly(inProject.id());
        assertThat(knowledge.list(project.id(), "active", null, null, 50)).isEmpty();
    }

    @Test
    void deletesKnowledgeAndItsUsage() {
        KnowledgeItem item = add(Scope.GLOBAL, null, "UNIT", "Weg", "Dit item wordt verwijderd");
        knowledge.recordUsage(item.id(), null, null, true);

        knowledge.delete(item.id());

        assertThatThrownBy(() -> knowledge.get(item.id())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> knowledge.delete(item.id())).isInstanceOf(NotFoundException.class);
    }

    @Test
    void refusesUnknownStatusesAndMissingItems() {
        KnowledgeItem item = add(Scope.GLOBAL, null, "UNIT", "Titel", "Inhoud");

        assertThatThrownBy(() -> knowledge.setStatus(item.id(), "verwijderd")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> knowledge.list(null, "onbekend", null, null, 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> knowledge.setStatus(UUID.randomUUID(), "active")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void refusesInputThatIsTooLongForTheEmbeddingModel() {
        assertThatThrownBy(() -> add(Scope.GLOBAL, null, "UNIT", "t".repeat(KnowledgeService.MAX_TITLE_CHARS + 1), "inhoud"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Titel");
        assertThatThrownBy(() -> add(Scope.GLOBAL, null, "UNIT", "titel", "i".repeat(KnowledgeService.MAX_CONTENT_CHARS + 1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Inhoud");
        // De grens zelf is toegestaan.
        assertThat(add(Scope.GLOBAL, null, "UNIT", "titel", "woord ".repeat(KnowledgeService.MAX_CONTENT_CHARS / 6))).isNotNull();
    }

    private KnowledgeItem add(Scope scope, UUID projectId, String phase, String title, String content) {
        return knowledge.add(new NewKnowledge(projectId, scope, phase, "convention", title, content, null));
    }
}
