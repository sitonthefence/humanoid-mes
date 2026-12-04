package com.robot.mes;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** MySQL-backed data gateway used by the MES service. */
@Component
public class MySqlStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    @Autowired
    public MySqlStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setReadOnly(true);
    }

    public <T> T read(Supplier<T> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) return work.get();
        return transactions.execute(status -> work.get());
    }

    public List<Map<String, Object>> rows(String table, Object... equalities) {
        definition(table);
        Query query = query(table, equalities);
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(query.sql(), query.args().toArray()))
            result.add(new LinkedHashMap<>(row));
        return result;
    }

    public Map<String, Object> one(String table, long id) { return find(table, "id", id); }

    public Map<String, Object> find(String table, Object... equalities) {
        List<Map<String, Object>> result = rows(table, equalities);
        if (result.isEmpty()) throw ApiError.missing();
        if (result.size() > 1) throw ApiError.conflict("Duplicate records found: " + table);
        return result.getFirst();
    }

    public long count(String table, Object... equalities) {
        definition(table);
        Query query = query(table, equalities);
        String sql = query.sql().replaceFirst("SELECT \\*", "SELECT COUNT(*)");
        Long value = jdbc.queryForObject(sql, Long.class, query.args().toArray());
        return value == null ? 0 : value;
    }

    public long insert(String table, Object... values) {
        DatabaseSchema.Table definition = definition(table);
        Map<String, Object> row = new LinkedHashMap<>();
        definition.defaults().forEach(row::put);
        putValues(table, row, values);
        if (definition.fields().containsKey("created_at") && !row.containsKey("created_at"))
            row.put("created_at", Instant.now().toString());
        if (definition.fields().containsKey("installed_at") && !row.containsKey("installed_at"))
            row.put("installed_at", Instant.now().toString());
        checkUnique(table, null, row);

        if (row.isEmpty()) throw new IllegalArgumentException("鎻掑叆璁板綍涓嶈兘涓虹┖");
        String columns = String.join(",", row.keySet().stream().map(this::identifier).toList());
        String placeholders = String.join(",", Collections.nCopies(row.size(), "?"));
        String sql = "INSERT INTO " + identifier(table) + " (" + columns + ") VALUES (" + placeholders + ")";
        try {
            KeyHolder keys = new GeneratedKeyHolder();
            jdbc.update(connection -> {
                PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
                int index = 1;
                for (Object value : row.values()) statement.setObject(index++, value);
                return statement;
            }, keys);
            Number key = keys.getKey();
            if (key == null) throw new IllegalStateException("MySQL 鏈繑鍥炶嚜澧炰富閿細" + table);
            return key.longValue();
        } catch (DuplicateKeyException e) {
            throw ApiError.conflict("鏁版嵁宸插瓨鍦細" + table);
        } catch (DataAccessException e) {
            throw databaseError(e);
        }
    }

    public void update(String table, long id, Object... values) {
        definition(table);
        Map<String, Object> current = one(table, id);
        putValues(table, current, values);
        checkUnique(table, id, current);
        List<String> names = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        for (int i = 0; i < values.length; i += 2) {
            String name = (String) values[i];
            names.add(identifier(name) + "=?");
            args.add(values[i + 1]);
        }
        if (names.isEmpty()) throw new IllegalArgumentException("鏇存柊瀛楁涓嶈兘涓虹┖");
        args.add(id);
        try {
            int updated = jdbc.update("UPDATE " + identifier(table) + " SET " + String.join(",", names) + " WHERE id=?", args.toArray());
            if (updated == 0) throw ApiError.missing();
        } catch (DuplicateKeyException e) {
            throw ApiError.conflict("鏁版嵁宸插瓨鍦細" + table);
        } catch (DataAccessException e) {
            throw databaseError(e);
        }
    }

    /** Acquire a row lock for capacity/serial allocation decisions inside a transaction. */
    public void lock(String table, long id) {
        definition(table);
        jdbc.queryForList("SELECT `id` FROM " + identifier(table) + " WHERE `id`=? FOR UPDATE", id);
    }

    private void checkUnique(String table, Long id, Map<String, Object> candidate) {
        DatabaseSchema.Table definition = definition(table);
        for (List<String> key : definition.unique()) {
            if (key.stream().anyMatch(column -> candidate.get(column) == null)) continue;
            for (Map<String, Object> existing : rows(table)) {
                if (id != null && number(existing.get("id")) == id) continue;
                if (key.stream().allMatch(column -> equal(existing.get(column), candidate.get(column))))
                    throw ApiError.conflict("瀛楁鍊奸噸澶嶏細" + String.join(",", key));
            }
        }
    }

    private static boolean equal(Object left, Object right) {
        if (left instanceof Number && right instanceof Number)
            return new java.math.BigDecimal(left.toString()).compareTo(new java.math.BigDecimal(right.toString())) == 0;
        return Objects.equals(left, right);
    }

    private static long number(Object value) {
        if (!(value instanceof Number number)) throw new IllegalArgumentException("涓婚敭涓嶆槸鏁板瓧");
        return number.longValue();
    }

    private void putValues(String table, Map<String, Object> row, Object... pairs) {
        if (pairs.length % 2 != 0) throw new IllegalArgumentException("Fields must be provided in pairs");
        DatabaseSchema.Table definition = definition(table);
        for (int i = 0; i < pairs.length; i += 2) {
            if (!(pairs[i] instanceof String name) || name.equals("id") || name.startsWith("_mes_")
                || !definition.fields().containsKey(name))
                throw new IllegalArgumentException("Invalid field: " + pairs[i]);
            row.put(name, pairs[i + 1]);
        }
    }

    private Query query(String table, Object... equalities) {
        if (equalities.length % 2 != 0) throw new IllegalArgumentException("Filters must be provided in pairs");
        DatabaseSchema.Table definition = definition(table);
        StringBuilder sql = new StringBuilder("SELECT * FROM ").append(identifier(table));
        List<Object> args = new ArrayList<>();
        if (equalities.length > 0) sql.append(" WHERE ");
        for (int i = 0; i < equalities.length; i += 2) {
            if (!(equalities[i] instanceof String name) || !definition.fields().containsKey(name) || name.startsWith("_mes_"))
                throw new IllegalArgumentException("鏃犳晥绛涢€夊瓧娈碉細" + equalities[i]);
            if (i > 0) sql.append(" AND ");
            if (equalities[i + 1] == null) sql.append(identifier(name)).append(" IS NULL");
            else {
                sql.append(identifier(name)).append("=?");
                args.add(equalities[i + 1]);
            }
        }
        sql.append(" ORDER BY id");
        return new Query(sql.toString(), args);
    }

    private String identifier(String value) {
        if (!value.matches("[A-Za-z_][A-Za-z0-9_]*")) throw new IllegalArgumentException("鏃犳晥鏁版嵁搴撴爣璇嗙");
        return "`" + value + "`";
    }

    private DatabaseSchema.Table definition(String table) {
        DatabaseSchema.Table definition = DatabaseSchema.TABLES.get(table);
        if (definition == null) throw new IllegalArgumentException("鏈煡琛細" + table);
        return definition;
    }

    private RuntimeException databaseError(DataAccessException error) {
        return new IllegalStateException("MySQL database operation failed", error);
    }

    private record Query(String sql, List<Object> args) {}
}
