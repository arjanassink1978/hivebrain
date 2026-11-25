package io.techchamps.hivebrain.knowledge;

import io.techchamps.hivebrain.TestcontainersConfig;
import io.techchamps.hivebrain.common.NotFoundException;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.KnowledgeItem;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.NewKnowledge;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.Scope;
import io.techchamps.hivebrain.project.Project;
import io.techchamps.hivebrain.project.ProjectService;
import io.techchamps.hivebrain.team.Team;
import io.techchamps.hivebrain.team.TeamService;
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
    TeamService teams;
    @Autowired
    ProjectService projects;
    @Autowired
    KnowledgeService knowledge;

    Team team;
    Project project;
    Project otherProject;

    @BeforeEach
    void setUp() {
        team = teams.create("team-" + UUID.randomUUID());
        project = projects.create(team.id(), "een", null);
        otherProject = projects.create(team.id(), "twee", null);
    }

    @Test
    void newKnowledgeIsACandidateAndCanBeActivated() {
        KnowledgeItem item = add(Scope.TEAM, null, "UNIT", "Titel", "Inhoud over unit tests");

        assertThat(item.status()).isEqualTo("candidate");
        assertThat(knowledge.setStatus(item.id(), "ACTIVE").status()).isEqualTo("active");
        assertThat(knowledge.get(item.id()).status()).isEqualTo("active");
    }

    @Test
    void archivedKnowledgeIsNoLongerFoundButStillListedOnRequest() {
        KnowledgeItem item = add(Scope.TEAM, null, "UNIT", "Mutanten", "Overlevende mutanten doden met grenswaarden");

        assertThat(knowledge.search(team.id(), null, "overlevende mutanten", null, null, 5)).hasSize(1);
        knowledge.setStatus(item.id(), "archived");

        assertThat(knowledge.search(team.id(), null, "overlevende mutanten", null, null, 5)).isEmpty();
        assertThat(knowledge.list(team.id(), null, null, null, null, 50)).isEmpty();
        assertThat(knowledge.list(team.id(), null, "archived", null, null, 50)).extracting(KnowledgeItem::id)
                .containsExactly(item.id());
    }

    @Test
    void listFollowsTheSameVisibilityAsSearchAndFiltersOnAttributes() {
        KnowledgeItem teamWide = add(Scope.TEAM, null, "UNIT", "Teambreed", "Voor het hele team");
        KnowledgeItem inProject = add(Scope.PROJECT, project.id(), "CODE", "Projectregel", "Alleen in het eerste project");

        assertThat(knowledge.list(team.id(), project.id(), null, null, null, 50)).extracting(KnowledgeItem::id)
                .containsExactlyInAnyOrder(teamWide.id(), inProject.id());
        assertThat(knowledge.list(team.id(), otherProject.id(), null, null, null, 50)).extracting(KnowledgeItem::id)
                .containsExactly(teamWide.id());
        assertThat(knowledge.list(team.id(), project.id(), null, "CODE", null, 50)).extracting(KnowledgeItem::id)
                .containsExactly(inProject.id());
        assertThat(knowledge.list(team.id(), project.id(), "active", null, null, 50)).isEmpty();
    }

    @Test
    void deletesKnowledgeAndItsUsage() {
        KnowledgeItem item = add(Scope.TEAM, null, "UNIT", "Weg", "Dit item wordt verwijderd");
        knowledge.recordUsage(item.id(), null, null, true);

        knowledge.delete(item.id());

        assertThatThrownBy(() -> knowledge.get(item.id())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> knowledge.delete(item.id())).isInstanceOf(NotFoundException.class);
    }

    @Test
    void refusesUnknownStatusesAndMissingItems() {
        KnowledgeItem item = add(Scope.TEAM, null, "UNIT", "Titel", "Inhoud");

        assertThatThrownBy(() -> knowledge.setStatus(item.id(), "verwijderd")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> knowledge.list(team.id(), null, "onbekend", null, null, 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> knowledge.setStatus(UUID.randomUUID(), "active")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void refusesInputThatIsTooLongForTheEmbeddingModel() {
        assertThatThrownBy(() -> add(Scope.TEAM, null, "UNIT", "t".repeat(KnowledgeService.MAX_TITLE_CHARS + 1), "inhoud"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Titel");
        assertThatThrownBy(() -> add(Scope.TEAM, null, "UNIT", "titel", "i".repeat(KnowledgeService.MAX_CONTENT_CHARS + 1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Inhoud");
        // De grens zelf is toegestaan.
        assertThat(add(Scope.TEAM, null, "UNIT", "titel", "woord ".repeat(KnowledgeService.MAX_CONTENT_CHARS / 6))).isNotNull();
    }

    private KnowledgeItem add(Scope scope, UUID projectId, String phase, String title, String content) {
        return knowledge.add(new NewKnowledge(team.id(), projectId, scope, phase, "convention", title, content, null));
    }
}
