package com.sonam.atlas.entity.repository;

import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Locale;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Repository
public class AtlasRepository {
    private final DatabaseClient databaseClient;

    public AtlasRepository(DatabaseClient databaseClient) {
        this.databaseClient = databaseClient;
    }

    public Flux<Map<String, Object>> query(String sql, Map<String, ?> parameters) {
        DatabaseClient.GenericExecuteSpec statement = bind(sql, parameters);
        return statement.fetch().all().map(this::normalizeColumns);
    }

    public Mono<Long> execute(String sql, Map<String, ?> parameters) {
        return bind(sql, parameters).fetch().rowsUpdated();
    }

    private DatabaseClient.GenericExecuteSpec bind(String sql, Map<String, ?> parameters) {
        DatabaseClient.GenericExecuteSpec statement = databaseClient.sql(sql);
        for (Map.Entry<String, ?> entry : parameters.entrySet()) {
            statement = statement.bind(entry.getKey(), entry.getValue());
        }
        return statement;
    }

    private Map<String, Object> normalizeColumns(Map<String, Object> row) {
        Map<String, Object> result = new LinkedHashMap<>();
        row.forEach((key, value) -> result.put(key.toLowerCase(Locale.ROOT), value));
        return result;
    }
}
