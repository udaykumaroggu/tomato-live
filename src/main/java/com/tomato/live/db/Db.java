package com.tomato.live.db;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.api.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

@Component
public class Db {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public Db(JdbcTemplate jdbc,ObjectMapper json) { this.jdbc=jdbc; this.json=json; }

    public Map<String,Object> one(String sql,Object... args) {
        var rows=jdbc.queryForList(sql,args);
        return rows.isEmpty()?null:rows.getFirst();
    }
    public List<Map<String,Object>> rows(String sql,Object... args) { return jdbc.queryForList(sql,args); }
    public int update(String sql,Object... args) { return jdbc.update(sql,args); }
    public long count(String sql,Object... args) {
        Long value=jdbc.queryForObject(sql,Long.class,args);
        return value==null?0:value;
    }
    public void guard() {
        // Every capacity-changing transaction obtains this row lock before reading order or capacity state.
        jdbc.queryForObject("SELECT id FROM dispatch_guard WHERE id=1 FOR UPDATE",Integer.class);
    }
    public String json(Object value) {
        try { return json.writeValueAsString(value); }
        catch(JsonProcessingException ex) { throw new IllegalStateException("Cannot encode JSON",ex); }
    }
    public Map<String,Object> object(String value) {
        try { return json.readValue(value,new TypeReference<LinkedHashMap<String,Object>>(){}); }
        catch(JsonProcessingException ex) { throw new IllegalStateException("Cannot decode stored JSON",ex); }
    }
    public Object parse(String value) {
        try { return json.readValue(value,Object.class); }
        catch(JsonProcessingException ex) { throw new IllegalStateException("Cannot decode stored JSON",ex); }
    }
    public static String str(Map<String,Object> row,String key) { return (String) row.get(key); }
    public static double num(Map<String,Object> row,String key) { return ((Number)row.get(key)).doubleValue(); }
    public static long integer(Map<String,Object> row,String key) { return ((Number)row.get(key)).longValue(); }
    public static double now() { return Instant.now().toEpochMilli()/1000.0; }
    public static String id() { return UUID.randomUUID().toString(); }
    public static Map<String,Object> map(Object... kv) {
        Map<String,Object> result=new LinkedHashMap<>();
        for(int i=0;i<kv.length;i+=2) result.put((String)kv[i],kv[i+1]);
        return result;
    }
    public static long minor(BigDecimal amount) {
        try {
            if(amount==null) throw new ArithmeticException();
            long value=amount.movePointRight(2).longValueExact();
            if(value<=0||value>100_000_000_000L) throw new ArithmeticException();
            return value;
        } catch(ArithmeticException ex) { throw ApiException.validation("Amount must be positive with at most two decimal places"); }
    }
}
