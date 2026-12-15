package cn.aftercare.ticket;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

@Component
class DeviceDocumentCatalog {
    private static final Pattern ALARM_CODE = Pattern.compile("(?<![0-9])[0-9]{5}(?![0-9])");
    private final ObjectMapper mapper;
    private final Resource catalog;

    DeviceDocumentCatalog(ObjectMapper mapper,
                          @Value("${aftercare.documents.catalog:classpath:device-documents.json}") Resource catalog) {
        this.mapper = mapper;
        this.catalog = catalog;
    }

    List<Entry> forModel(String model) throws IOException {
        List<Entry> entries;
        try (var input = catalog.getInputStream()) {
            entries = mapper.readValue(input, new TypeReference<List<Entry>>() {});
        }
        if (entries == null || entries.isEmpty()) throw new IOException("Device document catalog is empty");
        return entries.stream().filter(entry -> model.equals(entry.citation().applicableModel())).toList();
    }

    static List<String> alarmCodes(String query) {
        return ALARM_CODE.matcher(query).results().map(match -> match.group()).distinct().toList();
    }

    static List<DeviceDocumentQuery.Citation> keywordSearch(List<Entry> entries, String text, List<String> codes) {
        String query = text.toLowerCase(Locale.ROOT);
        return entries.stream()
                .filter(entry -> codes.isEmpty() || codes.contains(entry.alarmCode()))
                .map(entry -> new Match(entry.citation(), codes.contains(entry.alarmCode()) ? 100 :
                        (int) entry.keywords().stream().filter(query::contains).count()))
                .filter(match -> match.score() > 0)
                .sorted(Comparator.comparingInt(Match::score).reversed().thenComparing(match -> match.citation().documentId()))
                .limit(5)
                .map(Match::citation).toList();
    }

    record Entry(String alarmCode, List<String> keywords, DeviceDocumentQuery.Citation citation) {
        Entry {
            Objects.requireNonNull(alarmCode);
            keywords = List.copyOf(keywords);
            Objects.requireNonNull(citation);
            if (!"https".equals(java.net.URI.create(citation.sourceUrl()).getScheme())
                    || citation.title().isBlank() || citation.version().isBlank() || citation.section().isBlank()) {
                throw new IllegalArgumentException("Invalid device document citation");
            }
        }
    }
    private record Match(DeviceDocumentQuery.Citation citation, int score) {}
}
