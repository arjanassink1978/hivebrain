package io.techchamps.hivebrain.knowledge;

import io.techchamps.hivebrain.common.NotFoundException;
import io.techchamps.hivebrain.common.Rows;
import io.techchamps.hivebrain.embedding.EmbeddingProvider;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.KnowledgeItem;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.NewKnowledge;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.Scope;
import io.techchamps.hivebrain.knowledge.KnowledgeModels.SearchHit;
import io.techchamps.hivebrain.project.ProjectService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class KnowledgeService {

    private static final String COLUMNS = "id, project_id, scope, phase, type, title, content, "
            + "embedding_model, confidence, usage_count, success_count, source_run_id, status, created_at";

    /** Reciprocal rank fusion: hoe groter de constante, hoe vlakker de weging tussen posities. */
    private static final int RRF_K = 60;
    /** Prior van de zekerheid: een nieuw item start op 0,3 en telt voor 3 pseudo-gebruiken. */
    private static final double CONFIDENCE_PRIOR = 0.3;
    private static final double CONFIDENCE_PRIOR_WEIGHT = 3.0;
    private static final int MAX_QUERY_TOKENS = 32;
    /** Ondergrens voor hnsw.ef_search (pgvector-standaard is 40); hoger geeft betere recall bij gefilterd zoeken. */
    private static final int HNSW_EF_SEARCH = 100;
    /** Maximaal aantal index-tuples dat een iteratieve scan bekijkt (pgvector-standaard is 20000). */
    private static final int HNSW_MAX_SCAN_TUPLES = 20_000;
    /**
     * Zichtbaarheid en filters, gedeeld door de vector- en de tekstquery. Je ziet globale kennis en de kennis van het
     * opgegeven project; zonder project alleen de globale. Gearchiveerde items zie je nooit (bij zoeken).
     */
    private static final String SCOPE_FILTER = """
            (k.scope = 'global'
                OR (k.scope = 'project' AND k.project_id = CAST(:project AS uuid)))""";
    private static final String ATTRIBUTE_FILTER = """
            (CAST(:phase AS text) IS NULL OR k.phase = CAST(:phase AS text))
              AND (CAST(:type AS text) IS NULL OR k.type = CAST(:type AS text))""";
    /**
     * Bij zoeken geldt een item zonder fase voor elke fase: het is algemene kennis. Het type blijft een exact filter. Met
     * {@code activeOnly} (de agents) tellen alleen geactiveerde items mee; kandidaten wacht eerst een teamlid.
     */
    private static final String SEARCH_ATTRIBUTE_FILTER = """
            (CAST(:phase AS text) IS NULL OR k.phase IS NULL OR k.phase = CAST(:phase AS text))
              AND (CAST(:type AS text) IS NULL OR k.type = CAST(:type AS text))""";
    private static final String VISIBLE_FILTER =
            "k.status <> 'archived' AND (CAST(:activeOnly AS boolean) IS NOT TRUE OR k.status = 'active') AND "
                    + SCOPE_FILTER + " AND " + SEARCH_ATTRIBUTE_FILTER;

    /**
     * Grenzen op de invoer. Het embedding-model leest maar een beperkt aantal tokens; kennis die daar ruim
     * overheen gaat wordt voor het zoeken afgekapt. Korte, gerichte items zoeken beter.
     */
    static final int MAX_TITLE_CHARS = 200;
    static final int MAX_CONTENT_CHARS = 4000;
    static final int MAX_LABEL_CHARS = 60;
    static final Set<String> STATUSES = Set.of("candidate", "active", "archived");
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    /** Veelvoorkomende Nederlandse en Engelse functiewoorden die niets zeggen over het onderwerp. */
    private static final Set<String> STOPWORDS = Set.of(
            "de", "het", "een", "en", "van", "in", "is", "op", "te", "dat", "die", "voor", "met", "niet", "aan",
            "zijn", "er", "maar", "om", "ook", "als", "dan", "bij", "of", "uit", "nog", "naar", "wel", "wat", "hoe",
            "ik", "je", "we", "wij", "ze", "hij", "zij", "dit", "deze", "door", "over", "tot", "kan", "moet",
            "wordt", "worden", "heeft", "hebben", "was", "waren", "geen", "meer", "mijn", "uw", "onze",
            "the", "a", "an", "and", "to", "are", "for", "with", "that", "this", "it", "as", "at", "by", "be",
            "or", "from", "how", "do", "does", "not", "can", "should", "must", "were", "has", "have", "i");

    private final JdbcClient jdbc;
    private final EmbeddingProvider embeddings;
    private final ProjectService projects;
    private final int exactSearchThreshold;

    public KnowledgeService(JdbcClient jdbc, EmbeddingProvider embeddings, ProjectService projects,
                            @Value("${hivebrain.search.exact-threshold:2000}") int exactSearchThreshold) {
        this.jdbc = jdbc;
        this.embeddings = embeddings;
        this.projects = projects;
        this.exactSearchThreshold = exactSearchThreshold;
    }

    @Transactional
    public KnowledgeItem add(NewKnowledge knowledge) {
        requireLength("Titel", knowledge.title(), MAX_TITLE_CHARS);
        requireLength("Inhoud", knowledge.content(), MAX_CONTENT_CHARS);
        requireLength("Type", knowledge.type(), MAX_LABEL_CHARS);
        if (knowledge.phase() != null) {
            requireLength("Fase", knowledge.phase(), MAX_LABEL_CHARS);
        }
        if (knowledge.scope() == Scope.PROJECT && knowledge.projectId() == null) {
            throw new IllegalArgumentException("Kennis met bereik PROJECT heeft een projectId nodig");
        }
        if (knowledge.scope() == Scope.GLOBAL && knowledge.projectId() != null) {
            throw new IllegalArgumentException("Globale kennis hoort bij geen project; laat projectId weg");
        }
        if (knowledge.projectId() != null) {
            projects.get(knowledge.projectId());
        }
        float[] vector = embeddings.embed(knowledge.title() + "\n" + knowledge.content());
        return jdbc.sql("INSERT INTO knowledge_items (project_id, scope, phase, type, title, content, "
                        + "embedding, embedding_model, source_run_id) "
                        + "VALUES (:project, :scope, :phase, :type, :title, :content, "
                        + "CAST(:embedding AS vector), :model, :run) RETURNING " + COLUMNS)
                .param("project", knowledge.projectId())
                .param("scope", knowledge.scope().name().toLowerCase(Locale.ROOT))
                .param("phase", knowledge.phase())
                .param("type", knowledge.type())
                .param("title", knowledge.title())
                .param("content", knowledge.content())
                .param("embedding", toVectorLiteral(vector))
                .param("model", embeddings.modelId())
                .param("run", knowledge.sourceRunId())
                .query(itemMapper())
                .single();
    }

    public KnowledgeItem get(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM knowledge_items WHERE id = :id")
                .param("id", id)
                .query(itemMapper())
                .optional()
                .orElseThrow(() -> new NotFoundException("Kennisitem", id));
    }

    /**
     * Overzicht van de kennis die voor een project geldt (globaal plus die van het project), nieuwste eerst.
     * Zonder status worden gearchiveerde items weggelaten; met status=archived zie je juist die.
     */
    public List<KnowledgeItem> list(UUID projectId, String status, String phase, String type, int limit) {
        String normalized = status == null || status.isBlank() ? null : requireStatus(status);
        int max = Math.max(1, Math.min(limit, 200));
        return jdbc.sql("SELECT " + COLUMNS + " FROM knowledge_items k WHERE " + SCOPE_FILTER
                        + " AND " + ATTRIBUTE_FILTER
                        + " AND ((CAST(:status AS text) IS NULL AND k.status <> 'archived')"
                        + " OR k.status = CAST(:status AS text))"
                        + " ORDER BY k.created_at DESC, k.id LIMIT :limit")
                .param("project", projectId)
                .param("phase", phase)
                .param("type", type)
                .param("status", normalized)
                .param("limit", max)
                .query(itemMapper())
                .list();
    }

    /** Zet de status van een item: candidate, active of archived. Gearchiveerde kennis wordt niet meer gevonden. */
    @Transactional
    public KnowledgeItem setStatus(UUID id, String status) {
        String normalized = requireStatus(status);
        get(id);
        return jdbc.sql("UPDATE knowledge_items SET status = :status, updated_at = now() WHERE id = :id RETURNING " + COLUMNS)
                .param("status", normalized)
                .param("id", id)
                .query(itemMapper())
                .single();
    }

    @Transactional
    public void delete(UUID id) {
        int deleted = jdbc.sql("DELETE FROM knowledge_items WHERE id = :id").param("id", id).update();
        if (deleted == 0) {
            throw new NotFoundException("Kennisitem", id);
        }
    }

    private static String requireStatus(String status) {
        String normalized = status.trim().toLowerCase(Locale.ROOT);
        if (!STATUSES.contains(normalized)) {
            throw new IllegalArgumentException("Onbekende status '" + status + "'; kies uit candidate, active, archived");
        }
        return normalized;
    }

    private static void requireLength(String label, String value, int max) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " mag niet leeg zijn");
        }
        if (value.length() > max) {
            throw new IllegalArgumentException(label + " is te lang: maximaal " + max + " tekens (nu " + value.length() + ")");
        }
    }

    /**
     * Hybride zoeken: vectorzoeken en tekstzoeken worden gecombineerd met reciprocal rank fusion en
     * gewogen met de zekerheid van het item. Je krijgt globale kennis en de kennis van het opgegeven
     * project; zonder project alleen de globale.
     *
     * <p>Is de gefilterde verzameling klein (standaard tot 2000 items, de normale situatie voor de kennis van een
     * project), dan zoekt het vectorzoeken exact: het resultaat is dan gegarandeerd compleet. Daarboven gebruikt het de
     * HNSW-index, een benadering. Een HNSW-index filtert pas na het ophalen van de dichtstbijzijnde buren, dus bij
     * een selectief filter staat de iteratieve scan aan zodat de index blijft zoeken; ook dat blijft een benadering
     * en kan bij een zeer selectief filter items missen.
     */
    @Transactional(readOnly = true)
    public List<SearchHit> search(UUID projectId, String query, String phase, String type, int limit) {
        return search(projectId, query, phase, type, limit, false);
    }

    /** Als {@link #search(UUID, String, String, String, int)}; met {@code activeOnly} alleen geactiveerde kennis (voor agents). */
    @Transactional(readOnly = true)
    public List<SearchHit> search(UUID projectId, String query, String phase, String type, int limit, boolean activeOnly) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Zoekvraag mag niet leeg zijn");
        }
        int k = Math.max(1, Math.min(limit, 50));
        int candidates = Math.max(k * 4, 20);
        float[] vector = embeddings.embed(query);

        Map<String, Object> params = new HashMap<>();
        params.put("project", projectId);
        params.put("phase", phase);
        params.put("type", type);
        params.put("activeOnly", activeOnly);
        params.put("model", embeddings.modelId());
        params.put("embedding", toVectorLiteral(vector));
        params.put("candidates", candidates);

        boolean exact = countVisible(params, exactSearchThreshold + 1) <= exactSearchThreshold;
        Map<UUID, Integer> vectorRanks = vectorCandidates(params, exact);
        Map<UUID, Integer> textRanks = textCandidates(params, toOrQuery(query));

        Set<UUID> ids = new HashSet<>(vectorRanks.keySet());
        ids.addAll(textRanks.keySet());
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<UUID, KnowledgeItem> items = jdbc.sql("SELECT " + COLUMNS + " FROM knowledge_items WHERE id IN (:ids)")
                .param("ids", ids)
                .query(itemMapper())
                .list().stream().collect(Collectors.toMap(KnowledgeItem::id, Function.identity()));

        return ids.stream()
                .filter(items::containsKey)
                .map(id -> {
                    Integer vr = vectorRanks.get(id);
                    Integer tr = textRanks.get(id);
                    double fused = (vr == null ? 0 : 1.0 / (RRF_K + vr)) + (tr == null ? 0 : 1.0 / (RRF_K + tr));
                    KnowledgeItem item = items.get(id);
                    return new SearchHit(item, fused * (0.5 + item.confidence()), vr, tr);
                })
                .sorted(Comparator.comparingDouble(SearchHit::score).reversed()
                        .thenComparing(h -> h.item().createdAt(), Comparator.reverseOrder()))
                .limit(k)
                .toList();
    }

    /** Telt hoeveel items voor dit zoekfilter in aanmerking komen, tot een maximum. */
    private int countVisible(Map<String, Object> params, int max) {
        return jdbc.sql("SELECT count(*) FROM (SELECT 1 FROM knowledge_items k WHERE " + VISIBLE_FILTER
                        + " AND k.embedding_model = :model LIMIT :max) c")
                .params(params)
                .param("max", max)
                .query(Integer.class)
                .single();
    }

    /** De dichtstbijzijnde items op vectorafstand, met hun positie (1 = dichtstbij). */
    private Map<UUID, Integer> vectorCandidates(Map<String, Object> params, boolean exact) {
        if (exact) {
            // De HNSW-index is een benadering. Voor een kleine verzameling willen we de exacte uitkomst, dus zetten
            // we index-scans uit: HNSW is alleen als geordende index-scan bruikbaar, bitmap-scans op de gewone
            // indexen (project, fase, type) blijven beschikbaar. set_config(..., true) geldt alleen in deze transactie.
            setLocal("enable_indexscan", "off");
        } else {
            setLocal("hnsw.iterative_scan", "strict_order");
            setLocal("hnsw.ef_search", String.valueOf(Math.min(1000, Math.max(HNSW_EF_SEARCH, (Integer) params.get("candidates")))));
            setLocal("hnsw.max_scan_tuples", String.valueOf(HNSW_MAX_SCAN_TUPLES));
        }
        try {
            return ranks(jdbc.sql("""
                    SELECT k.id, row_number() OVER (ORDER BY k.embedding <=> CAST(:embedding AS vector)) AS rn
                    FROM knowledge_items k
                    WHERE %s
                      AND k.embedding_model = :model
                    ORDER BY k.embedding <=> CAST(:embedding AS vector)
                    LIMIT :candidates
                    """.formatted(VISIBLE_FILTER)).params(params));
        } finally {
            if (exact) {
                setLocal("enable_indexscan", "on");
            }
        }
    }

    /** De beste tekstmatches, met hun positie (1 = beste). Zonder zinvolle woorden is er geen tekstsignaal. */
    private Map<UUID, Integer> textCandidates(Map<String, Object> params, String orQuery) {
        if (orQuery.isEmpty()) {
            return Map.of();
        }
        return ranks(jdbc.sql("""
                SELECT k.id, row_number() OVER (ORDER BY ts_rank_cd(k.search_tsv, q.query) DESC) AS rn
                FROM knowledge_items k, websearch_to_tsquery('simple', :text) AS q(query)
                WHERE %s
                  AND k.search_tsv @@ q.query
                ORDER BY ts_rank_cd(k.search_tsv, q.query) DESC
                LIMIT :candidates
                """.formatted(VISIBLE_FILTER)).params(params).param("text", orQuery));
    }

    private static Map<UUID, Integer> ranks(JdbcClient.StatementSpec statement) {
        Map<UUID, Integer> ranks = new LinkedHashMap<>();
        statement.query((rs, i) -> {
            ranks.put(rs.getObject("id", UUID.class), rs.getInt("rn"));
            return null;
        }).list();
        return ranks;
    }

    private void setLocal(String setting, String value) {
        jdbc.sql("SELECT set_config(:name, :value, true)")
                .param("name", setting)
                .param("value", value)
                .query((rs, i) -> rs.getString(1))
                .single();
    }

    /**
     * Terugkoppeling: werd het item gebruikt en hielp het? De zekerheid wordt bijgewerkt als
     * (successen + prior * gewicht) / (gebruik + gewicht).
     */
    @Transactional
    public KnowledgeItem recordUsage(UUID itemId, UUID runId, UUID stepId, boolean helpful) {
        get(itemId);
        jdbc.sql("INSERT INTO knowledge_usage (item_id, run_id, step_id, helpful) VALUES (:item, :run, :step, :helpful)")
                .param("item", itemId)
                .param("run", runId)
                .param("step", stepId)
                .param("helpful", helpful)
                .update();
        int success = helpful ? 1 : 0;
        return jdbc.sql("UPDATE knowledge_items SET usage_count = usage_count + 1, "
                        + "success_count = success_count + :success, "
                        + "confidence = ((success_count + :success) + :priorSum) / ((usage_count + 1) + :priorWeight), "
                        + "updated_at = now() WHERE id = :id RETURNING " + COLUMNS)
                .param("success", success)
                .param("priorSum", CONFIDENCE_PRIOR * CONFIDENCE_PRIOR_WEIGHT)
                .param("priorWeight", CONFIDENCE_PRIOR_WEIGHT)
                .param("id", itemId)
                .query(itemMapper())
                .single();
    }

    /** Zet "a b c" om naar "a or b or c" zodat elk woord telt in plaats van alle woorden tegelijk. */
    static String toOrQuery(String query) {
        List<String> words = new ArrayList<>();
        Matcher m = WORD.matcher(query.toLowerCase(Locale.ROOT));
        while (m.find() && words.size() < MAX_QUERY_TOKENS) {
            // De 'simple'-configuratie van Postgres kent geen stopwoorden. Zonder dit filter matcht een woord als
            // "met" of "the" elk item en geeft het een vals tekstsignaal.
            if (!STOPWORDS.contains(m.group())) {
                words.add(m.group());
            }
        }
        return String.join(" or ", words);
    }

    static String toVectorLiteral(float[] vector) {
        StringBuilder sb = new StringBuilder(vector.length * 10).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(vector[i]);
        }
        return sb.append(']').toString();
    }

    private RowMapper<KnowledgeItem> itemMapper() {
        return (rs, i) -> new KnowledgeItem(
                Rows.uuid(rs, "id"), Rows.uuid(rs, "project_id"),
                Scope.valueOf(rs.getString("scope").toUpperCase(Locale.ROOT)),
                rs.getString("phase"), rs.getString("type"), rs.getString("title"), rs.getString("content"),
                rs.getString("embedding_model"), rs.getFloat("confidence"),
                rs.getInt("usage_count"), rs.getInt("success_count"),
                Rows.uuid(rs, "source_run_id"), rs.getString("status"), Rows.instant(rs, "created_at"));
    }
}
