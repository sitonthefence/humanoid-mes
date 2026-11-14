package com.robot.mes;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * Copy-on-write versions in Feishu, made visible by one final commit record.
 * This lock protects a single API process; run only one writer for a base.
 */
@Component
public class BitableStore {
    static final class Transaction {
        final String id=UUID.randomUUID().toString();
        final boolean readOnly;
        final Map<String,Long> commits=new HashMap<>();
        final Map<String,NavigableMap<Long,Map<String,Object>>> loaded=new HashMap<>();
        final Map<String,Map<Long,Map<String,Object>>> pending=new LinkedHashMap<>();
        long sequence;
        boolean rollbackOnly;
        Transaction(boolean readOnly) { this.readOnly=readOnly; }
    }
    private final FeishuClient client;
    private final ReentrantLock lock=new ReentrantLock(true);
    private final ThreadLocal<Transaction> active=new ThreadLocal<>();
    private final Map<String,NavigableMap<Long,Map<String,Object>>> snapshots=new HashMap<>();
    private Map<String,Long> snapshotCommits=Map.of();
    public BitableStore(FeishuClient client) { this.client=client; }
    Transaction current() { return active.get(); }
    void begin(boolean readOnly) {
        lock.lock();
        try {
            client.initialize();
            var tx=new Transaction(readOnly);
            Map<Long,String> sequences=new HashMap<>();
            for(var row:client.records("commit")) {
                String id=(String)row.get("_mes_key");
                long sequence=((Number)Objects.requireNonNull(row.get("sequence"),"提交序号缺失")).longValue();
                String previous=sequences.put(sequence,id);
                if(sequence<1 || (previous!=null && !previous.equals(id))) throw ApiError.conflict("飞书提交序号冲突，请确保仅运行一个 MES API 实例");
                tx.commits.put(id,sequence); tx.sequence=Math.max(tx.sequence,sequence);
            }
            if(!snapshotCommits.equals(tx.commits)) {
                snapshots.clear();
                snapshotCommits=Map.copyOf(tx.commits);
            }
            active.set(tx);
        } catch(RuntimeException e) { lock.unlock(); throw e; }
    }
    void commit() {
        var tx=required();
        if(tx.pending.isEmpty()) return;
        for(var table:tx.pending.entrySet()) {
            List<Map<String,Object>> versions=new ArrayList<>();
            for(var row:table.getValue().values()) {
                var version=new LinkedHashMap<>(row);
                version.put("_mes_tx",tx.id); version.put("_mes_key",row.get("id")+"@"+tx.id);
                versions.add(version);
            }
            client.append(table.getKey(),versions);
        }
        // Failed versions remain invisible, including after an API restart.
        client.commit(tx.id,tx.sequence+1);
        snapshots.clear();
        snapshotCommits=Map.of();
    }
    void end() { active.remove(); lock.unlock(); }
    public <T> T read(Supplier<T> work) {
        if(current()!=null) return work.get();
        begin(true);
        try { return work.get(); } finally { end(); }
    }
    public List<Map<String,Object>> rows(String table,Object... equalities) {
        List<Map<String,Object>> result=new ArrayList<>();
        for(var row:load(table).values()) if(matches(row,equalities)) result.add(new LinkedHashMap<>(row));
        return result;
    }
    public Map<String,Object> one(String table,long id) { return find(table,"id",id); }
    public Map<String,Object> find(String table,Object... equalities) {
        var rows=rows(table,equalities);
        if(rows.isEmpty()) throw ApiError.missing();
        if(rows.size()>1) throw ApiError.conflict("飞书存在重复的业务数据："+table);
        return rows.getFirst();
    }
    public long count(String table,Object... equalities) { return rows(table,equalities).size(); }
    public long insert(String table,Object... values) {
        var tx=writable(); var definition=definition(table); var rows=load(table);
        long id=rows.isEmpty()?1:rows.lastKey()+1;
        Map<String,Object> row=new LinkedHashMap<>();
        definition.fields().keySet().stream().filter(key->!key.startsWith("_mes_")).forEach(key->row.put(key,null));
        row.putAll(definition.defaults()); row.put("id",id);
        if(row.containsKey("created_at")) row.put("created_at",Instant.now().toString());
        if(row.containsKey("installed_at")) row.put("installed_at",Instant.now().toString());
        putValues(table,row,values); unique(table,id,row);
        rows.put(id,row); tx.pending.computeIfAbsent(table,k->new LinkedHashMap<>()).put(id,row);
        return id;
    }
    public void update(String table,long id,Object... values) {
        var tx=writable(); var row=one(table,id);
        putValues(table,row,values); unique(table,id,row);
        load(table).put(id,row); tx.pending.computeIfAbsent(table,k->new LinkedHashMap<>()).put(id,row);
    }
    private NavigableMap<Long,Map<String,Object>> load(String table) {
        definition(table); var tx=required();
        return tx.loaded.computeIfAbsent(table,key-> {
            var snapshot=snapshots.get(table);
            if(snapshot!=null) return copyRows(snapshot);
            NavigableMap<Long,Map<String,Object>> rows=new TreeMap<>(); Map<Long,Long> versions=new HashMap<>();
            for(var row:client.records(table)) {
                Long sequence=tx.commits.get(row.get("_mes_tx"));
                if(sequence==null) continue;
                long id=((Number)Objects.requireNonNull(row.get("id"),"业务编号缺失")).longValue();
                if(sequence>versions.getOrDefault(id,0L)) {
                    var value=new LinkedHashMap<>(row); value.remove("_mes_key"); value.remove("_mes_tx");
                    rows.put(id,value); versions.put(id,sequence);
                }
            }
            snapshots.put(table,copyRows(rows));
            return rows;
        });
    }
    private static NavigableMap<Long,Map<String,Object>> copyRows(Map<Long,Map<String,Object>> rows) {
        NavigableMap<Long,Map<String,Object>> copy=new TreeMap<>();
        rows.forEach((id,row)->copy.put(id,new LinkedHashMap<>(row)));
        return copy;
    }
    private void unique(String table,long id,Map<String,Object> row) {
        for(var key:definition(table).unique()) for(var existing:load(table).values()) {
            if(((Number)existing.get("id")).longValue()!=id && key.stream().allMatch(column->Objects.equals(existing.get(column),row.get(column))))
                throw ApiError.conflict("编号重复："+String.join("、",key));
        }
    }
    private static boolean matches(Map<String,Object> row,Object... pairs) {
        if(pairs.length%2!=0) throw new IllegalArgumentException("筛选条件必须成对");
        for(int i=0;i<pairs.length;i+=2) {
            Object actual=row.get((String)pairs[i]), expected=pairs[i+1];
            if(actual instanceof Number a && expected instanceof Number b) {
                if(new java.math.BigDecimal(a.toString()).compareTo(new java.math.BigDecimal(b.toString()))!=0) return false;
            } else if(!Objects.equals(actual,expected)) return false;
        }
        return true;
    }
    private void putValues(String table,Map<String,Object> row,Object... pairs) {
        if(pairs.length%2!=0) throw new IllegalArgumentException("字段必须成对");
        for(int i=0;i<pairs.length;i+=2) {
            String name=(String)pairs[i];
            if(name.equals("id") || name.startsWith("_mes_") || !definition(table).fields().containsKey(name)) throw new IllegalArgumentException("无效字段："+name);
            row.put(name,pairs[i+1]);
        }
    }
    private BitableSchema.Table definition(String table) {
        var definition=BitableSchema.TABLES.get(table);
        if(definition==null) throw new IllegalArgumentException("未知表："+table);
        return definition;
    }
    private Transaction required() {
        var tx=current(); if(tx==null) throw new IllegalStateException("数据访问必须位于 MES 事务内"); return tx;
    }
    private Transaction writable() {
        var tx=required(); if(tx.readOnly) throw new IllegalStateException("只读事务不能写入"); return tx;
    }
}
