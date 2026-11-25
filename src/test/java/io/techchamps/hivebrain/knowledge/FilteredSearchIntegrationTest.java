package io.techchamps.hivebrain.knowledge;

import io.techchamps.hivebrain.DatabaseReset;
import io.techchamps.hivebrain.TestcontainersConfig;
import io.techchamps.hivebrain.embedding.EmbeddingProvider;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Gefilterd zoeken bij veel items die niet aan het filter voldoen.
 *
 * <p>Voor een kleine gefilterde verzameling zoekt de service exact en is het resultaat compleet. Daarboven gebruikt
 * hij de HNSW-index; die is een benadering. Een HNSW-index filtert pas na het ophalen van de dichtstbijzijnde buren,
 * dus zonder iteratieve scan vind je bij een selectief filter te weinig. Ook mét iteratieve scan kan een zeer
 * selectief filter (hier 2%) items missen: dat zagen we in CI, waar de willekeurig opgebouwde grafiek anders uitviel
 * dan lokaal. Daarom beweren de tests voor het HNSW-pad niet dat alles gevonden wordt.
 *
 * <p>De tests draaien in één transactie die terugrolt, zodat de decoys geen sporen achterlaten en de
 * planner-instellingen (SET LOCAL) alleen hier gelden.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class FilteredSearchIntegrationTest {

    /** Meer dan hnsw.ef_search, zodat de buren van de index allemaal decoys zijn. */
    private static final int DECOYS = 150;
    private static final String QUERY = "overlevende mutant grenswaarde unit test";

    @Autowired
    DatabaseReset reset;
    @Autowired
    ProjectService projects;
    @Autowired
    KnowledgeService knowledge;
    @Autowired
    EmbeddingProvider embeddings;
    @Autowired
    JdbcClient jdbc;

    Project target;
    Project decoyProject;
    Set<UUID> targetIds;

    @BeforeEach
    void setUp() {
        reset.run();
        target = projects.create("doel", null);
        decoyProject = projects.create("decoy", null);

        // Veel items van een ander project die inhoudelijk dicht bij de zoekvraag liggen.
        for (int i = 0; i < DECOYS; i++) {
            add(decoyProject, "UNIT", "test-pattern", "Overlevende mutant " + i,
                    "Een overlevende mutant bij grenswaarde " + i + " betekent dat de unit test de grens niet controleert");
        }
        // Drie items van het doelproject: minder verwant, maar wel degene die gevonden moeten worden.
        targetIds = Set.of(
                add(target, "CODE", "convention", "Naamgeving", "Gebruik duidelijke namen voor klassen en methoden").id(),
                add(target, "CODE", "convention", "Foutafhandeling", "Vertaal domeinexcepties centraal naar problem details").id(),
                add(target, "CODE", "convention", "Logging", "Log op de grens van het systeem en nooit persoonsgegevens").id());

        // Bij een grote tabel kiest de planner de vectorindex voor ORDER BY ... LIMIT. Met de weinige rijen van deze
        // test zou hij een btree-index of een seq scan nemen; die twee btree-indexen droppen we daarom in deze
        // (terugrollende) transactie, samen met enable_seqscan = off in de tests, zodat alleen HNSW overblijft.
        jdbc.sql("DROP INDEX idx_knowledge_project").update();
        jdbc.sql("DROP INDEX idx_knowledge_filter").update();
        jdbc.sql("ANALYZE knowledge_items").update();
    }

    @Test
    void searchIsCompleteForSmallFilteredSets() {
        List<SearchHit> hits = knowledge.search(target.id(), QUERY, null, null, 3);

        assertThat(ids(hits)).containsExactlyInAnyOrderElementsOf(targetIds);
    }

    @Test
    void phaseAndTypeFiltersAreCompleteToo() {
        // Nu liggen de decoys in hetzelfde project, en verschillen ze alleen in fase en type.
        for (int i = 0; i < DECOYS; i++) {
            add(target, "UNIT", "test-pattern", "Extra mutant " + i,
                    "Een overlevende mutant bij grenswaarde " + i + " betekent dat de unit test de grens niet controleert");
        }

        List<SearchHit> code = knowledge.search(target.id(), QUERY, "CODE", "convention", 10);

        assertThat(ids(code)).containsExactlyInAnyOrderElementsOf(targetIds);
    }

    @Test
    void exactSearchIsNotFooledByNeighboursOfOtherProjects() {
        // De buren van de zoekvraag zijn allemaal van het andere project; het doelproject moet toch alles opleveren.
        List<SearchHit> hits = knowledge.search(target.id(), "overlevende mutant", null, null, 10);

        assertThat(ids(hits)).containsAll(targetIds);
        assertThat(hits).allSatisfy(h -> assertThat(h.item().projectId()).isEqualTo(target.id()));
    }

    @Test
    void plainIndexScanMissesItemsOfTheProjectAndIterativeScanFindsMore() {
        jdbc.sql("SET LOCAL enable_seqscan = off").update();
        String vector = KnowledgeService.toVectorLiteral(embeddings.embed(QUERY));
        String sql = "SELECT id FROM knowledge_items WHERE scope = 'project' AND project_id = :project "
                + "AND embedding_model = :model ORDER BY embedding <=> CAST(:vector AS vector) LIMIT 3";

        jdbc.sql("SET LOCAL hnsw.iterative_scan = off").update();
        List<UUID> withoutIterative = run(sql, vector);
        jdbc.sql("SET LOCAL hnsw.iterative_scan = strict_order").update();
        List<UUID> withIterative = run(sql, vector);

        assertThat(withoutIterative).hasSizeLessThan(3);
        assertThat(withIterative).hasSizeGreaterThan(withoutIterative.size());
        assertThat(targetIds).containsAll(withIterative);
    }

    @Test
    void approximateSearchOnTheHnswIndexFindsItemsOfTheProjectButMayMissSome() {
        // Drempel 0: altijd het HNSW-pad.
        KnowledgeService approximate = new KnowledgeService(jdbc, embeddings, projects, 0);
        jdbc.sql("SET LOCAL enable_seqscan = off").update();

        List<SearchHit> hits = approximate.search(target.id(), QUERY, null, null, 3);

        assertThat(hits).isNotEmpty();
        assertThat(ids(hits)).isSubsetOf(targetIds);
        assertThat(hits).allSatisfy(h -> assertThat(h.vectorRank()).isNotNull());
    }

    @Test
    void usesTheHnswIndexForTheFilteredVectorQuery() {
        jdbc.sql("SET LOCAL enable_seqscan = off").update();
        String vector = KnowledgeService.toVectorLiteral(embeddings.embed(QUERY));

        List<String> plan = jdbc.sql("EXPLAIN SELECT id FROM knowledge_items WHERE scope = 'project' "
                        + "AND project_id = :project AND embedding_model = :model "
                        + "ORDER BY embedding <=> CAST(:vector AS vector) LIMIT 3")
                .param("project", target.id())
                .param("model", embeddings.modelId())
                .param("vector", vector)
                .query((rs, i) -> rs.getString(1))
                .list();

        assertThat(String.join("\n", plan)).contains("idx_knowledge_embedding");
    }

    private List<UUID> run(String sql, String vector) {
        return jdbc.sql(sql)
                .param("project", target.id())
                .param("model", embeddings.modelId())
                .param("vector", vector)
                .query((rs, i) -> rs.getObject(1, UUID.class))
                .list();
    }

    private static Set<UUID> ids(List<SearchHit> hits) {
        return hits.stream().map(h -> h.item().id()).collect(Collectors.toSet());
    }

    private KnowledgeItem add(Project project, String phase, String type, String title, String content) {
        return knowledge.add(new NewKnowledge(project.id(), Scope.PROJECT, phase, type, title, content, null));
    }
}
