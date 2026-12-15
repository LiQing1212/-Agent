package cn.aftercare.ticket;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "aftercare.documents.semantic-enabled", havingValue = "true")
class DeviceDocumentVectors {
    private static final String MODEL = "BAAI/bge-m3";
    private static final int DIMENSIONS = 1024;
    private final PostgresTicketStorage storage;
    private final UUID orgId;
    private final ObjectMapper mapper;
    private final URI embeddings;
    private final double minSimilarity;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    DeviceDocumentVectors(PostgresTicketStorage storage, ObjectMapper mapper,
                          @Value("${aftercare.postgres.org-id}") UUID orgId,
                          @Value("${aftercare.postgres.initialize}") boolean initialize,
                          @Value("${aftercare.documents.embedding-url:http://127.0.0.1:18085/v1/embeddings}") URI embeddings,
                          @Value("${aftercare.documents.min-similarity:0.52}") double minSimilarity)
            throws SQLException, IOException {
        if (!"http".equals(embeddings.getScheme()) || !"127.0.0.1".equals(embeddings.getHost())
                || embeddings.getUserInfo() != null || embeddings.getQuery() != null) {
            throw new IllegalArgumentException("Configure a loopback HTTP endpoint for the local BGE-M3 model");
        }
        if (!Double.isFinite(minSimilarity) || minSimilarity < 0 || minSimilarity > 1) {
            throw new IllegalArgumentException("Similarity threshold must be between zero and one");
        }
        this.storage = storage;
        this.orgId = orgId;
        this.mapper = mapper;
        this.embeddings = embeddings;
        this.minSimilarity = minSimilarity;
        if (initialize) {
            try (var connection = storage.connect()) {
                PostgresTicketStorage.applySchema(connection, "db/device-document-vectors.sql");
            }
        }
    }

    List<DeviceDocumentQuery.Citation> find(String model, String query, List<DeviceDocumentCatalog.Entry> entries)
            throws IOException {
        if (entries.isEmpty()) return List.of();
        var active = new LinkedHashMap<String, DeviceDocumentCatalog.Entry>();
        for (var entry : entries) {
            active.put(hash(mapper.writeValueAsBytes(entry)), entry);
        }
        try (var connection = storage.connect()) {
            var keys = connection.createArrayOf("text", active.keySet().toArray(String[]::new));
            try {
                var missing = missingVectors(connection, model, active, keys);
                var texts = new ArrayList<String>();
                texts.add(query);
                for (String key : missing) {
                    var entry = active.get(key);
                    texts.add(entry.citation().title() + " " + entry.citation().summary() + " " +
                            String.join(" ", entry.keywords()) + " " + entry.alarmCode());
                }
                var vectors = embed(texts);
                saveVectors(connection, model, missing, vectors.subList(1, vectors.size()));
                return rank(connection, model, active, keys, vectors.getFirst());
            } finally {
                keys.free();
            }
        } catch (SQLException ex) {
            throw new IOException("Could not search pgvector documents", ex);
        }
    }

    private List<String> missingVectors(Connection connection, String model, Map<String, ?> active,
                                        java.sql.Array keys) throws SQLException {
        var missing = new ArrayList<>(active.keySet());
        try (var statement = connection.prepareStatement("""
                SELECT chunk_key FROM aftercare_device_document_vector
                WHERE org_id = ? AND device_model = ? AND embedding_model = ? AND chunk_key = ANY(?)
                """)) {
            statement.setObject(1, orgId);
            statement.setString(2, model);
            statement.setString(3, MODEL);
            statement.setArray(4, keys);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) missing.remove(rows.getString(1));
            }
        }
        return missing;
    }

    private void saveVectors(Connection connection, String model, List<String> keys, List<String> vectors)
            throws SQLException {
        if (keys.isEmpty()) return;
        try (var statement = connection.prepareStatement("""
                INSERT INTO aftercare_device_document_vector (org_id, device_model, embedding_model, chunk_key, embedding)
                VALUES (?, ?, ?, ?, ?::vector) ON CONFLICT DO NOTHING
                """)) {
            for (int index = 0; index < keys.size(); index++) {
                statement.setObject(1, orgId);
                statement.setString(2, model);
                statement.setString(3, MODEL);
                statement.setString(4, keys.get(index));
                statement.setString(5, vectors.get(index));
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private List<DeviceDocumentQuery.Citation> rank(Connection connection, String model,
            Map<String, DeviceDocumentCatalog.Entry> active, java.sql.Array keys, String vector) throws SQLException {
        var citations = new ArrayList<DeviceDocumentQuery.Citation>();
        try (var statement = connection.prepareStatement("""
                SELECT chunk_key, embedding <=> ?::vector AS distance
                FROM aftercare_device_document_vector
                WHERE org_id = ? AND device_model = ? AND embedding_model = ? AND chunk_key = ANY(?)
                ORDER BY distance, chunk_key LIMIT 5
                """)) {
            statement.setString(1, vector);
            statement.setObject(2, orgId);
            statement.setString(3, model);
            statement.setString(4, MODEL);
            statement.setArray(5, keys);
            try (var rows = statement.executeQuery()) {
                while (rows.next() && 1 - rows.getDouble(2) >= minSimilarity) {
                    citations.add(active.get(rows.getString(1)).citation());
                }
            }
        }
        return List.copyOf(citations);
    }

    private List<String> embed(List<String> texts) throws IOException {
        var payload = mapper.writeValueAsString(Map.of("model", MODEL, "input", texts));
        var request = HttpRequest.newBuilder(embeddings).timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(payload)).build();
        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Embedding request interrupted", ex);
        }
        if (response.statusCode() != 200) throw new IOException("Local model request failed");
        var body = mapper.readTree(response.body());
        if (body == null || !MODEL.equals(body.path("model").asText())) throw new IOException("Unexpected embedding model");
        var data = body.path("data");
        if (!data.isArray() || data.size() != texts.size()) throw new IOException("Unexpected embedding count");
        var vectors = new ArrayList<String>();
        for (int index = 0; index < data.size(); index++) {
            var item = data.get(index);
            var values = item.path("embedding");
            if (item.path("index").asInt(-1) != index || !values.isArray() || values.size() != DIMENSIONS) {
                throw new IOException("Unexpected embedding size or order");
            }
            var vector = new StringJoiner(",", "[", "]");
            double normSquared = 0;
            for (var value : values) {
                float coordinate = value.floatValue();
                if (!value.isNumber() || !Float.isFinite(coordinate)) throw new IOException("Invalid embedding number");
                vector.add(Float.toString(coordinate));
                normSquared += (double) coordinate * coordinate;
            }
            if (normSquared == 0) throw new IOException("Invalid zero embedding");
            vectors.add(vector.toString());
        }
        return vectors;
    }

    private static String hash(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
