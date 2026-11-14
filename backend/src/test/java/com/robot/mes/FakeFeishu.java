package com.robot.mes;

import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** HTTP fake, so integration tests exercise Feishu payloads, pagination and failures. */
final class FakeFeishu implements AutoCloseable {
    private final ObjectMapper json=new ObjectMapper();
    private final HttpServer server;
    final Map<String,Table> tables=new LinkedHashMap<>();
    final Map<String,byte[]> files=new HashMap<>();
    final Map<String,Integer> recordReads=new HashMap<>();
    String failBatchTable="", failReadTable="";
    boolean failCommit, expireNextToken;
    int authCalls, recordSequence;
    record Table(String name,List<Map<String,Object>> fields,List<Map<String,Object>> records) {}
    FakeFeishu() {
        try {
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",this::handle); server.start();
        } catch(IOException e) { throw new UncheckedIOException(e); }
    }
    String url() { return "http://127.0.0.1:"+server.getAddress().getPort(); }
    void reset() { tables.values().forEach(table->table.records.clear()); files.clear(); recordReads.clear(); failBatchTable=""; failReadTable=""; failCommit=false; expireNextToken=false; }
    long physicalRows(String name) { return tables.values().stream().filter(t->t.name.equals("mes_"+name)).mapToLong(t->t.records.size()).sum(); }
    @Override public void close() { server.stop(0); }
    private void handle(HttpExchange exchange) throws IOException {
        try { route(exchange); }
        catch(Exception e) { e.printStackTrace(); reply(exchange,500,Map.of("code",900000,"msg",e.toString())); }
        finally { exchange.close(); }
    }
    @SuppressWarnings("unchecked") private void route(HttpExchange x) throws IOException {
        String path=x.getRequestURI().getPath(), method=x.getRequestMethod();
        byte[] body=x.getRequestBody().readAllBytes();
        if(path.equals("/open-apis/auth/v3/tenant_access_token/internal")) {
            var input=json.readTree(body);
            if(!input.path("app_id").asText().equals("test-app") || !input.path("app_secret").asText().equals("test-secret")) throw new IllegalArgumentException("credentials");
            authCalls++; reply(x,200,Map.of("code",0,"tenant_access_token","test-token","expire",7200)); return;
        }
        if(!"Bearer test-token".equals(x.getRequestHeaders().getFirst("Authorization"))) throw new IllegalArgumentException("authorization");
        if(expireNextToken) { expireNextToken=false; reply(x,200,Map.of("code",99991663,"msg","expired")); return; }
        if(path.equals("/open-apis/drive/v1/medias/upload_all")) {
            String contentType=x.getRequestHeaders().getFirst("Content-Type");
            String boundary=contentType.substring(contentType.indexOf("boundary=")+9).replace("\"","");
            String multipart=new String(body,StandardCharsets.ISO_8859_1);
            if(!multipart.contains("bitable_file") || !multipart.contains("test-base")) throw new IllegalArgumentException("media parent");
            int fileHeader=multipart.indexOf("name=\"file\"");
            int start=multipart.indexOf("\r\n\r\n",fileHeader)+4, end=multipart.indexOf("\r\n--"+boundary,start);
            String id="file"+files.size(); files.put(id,Arrays.copyOfRange(body,start,end)); ok(x,Map.of("file_token",id)); return;
        }
        if(path.startsWith("/open-apis/drive/v1/medias/") && path.endsWith("/download")) {
            byte[] file=files.get(path.split("/")[5]);
            x.getResponseHeaders().set("Content-Type","application/octet-stream"); x.sendResponseHeaders(200,file.length); x.getResponseBody().write(file); return;
        }
        String root="/open-apis/bitable/v1/apps/test-base/tables";
        if(path.equals(root)) {
            if(method.equals("GET")) { page(x,tables.entrySet().stream().map(e->Map.<String,Object>of("table_id",e.getKey(),"name",e.getValue().name)).toList()); return; }
            var table=json.readTree(body).path("table");
            if(!table.path("fields").isArray() || table.path("fields").isEmpty()) throw new IllegalArgumentException("table fields");
            String id="tbl"+tables.size();
            tables.put(id,new Table(table.path("name").asText(),json.convertValue(table.path("fields"),List.class),new ArrayList<>())); ok(x,Map.of("table_id",id)); return;
        }
        if(!path.startsWith(root+"/")) throw new IllegalArgumentException("unknown path "+path);
        String[] parts=path.substring(root.length()+1).split("/"); Table table=tables.get(parts[0]);
        if(parts[1].equals("fields")) {
            if(method.equals("GET")) page(x,table.fields);
            else { table.fields.add(json.readValue(body,Map.class)); ok(x,Map.of("field_id","fld"+table.fields.size())); }
            return;
        }
        if(parts[1].equals("records")) {
            if(method.equals("GET")) {
                recordReads.merge(table.name,1,Integer::sum);
                if(table.name.equals(failReadTable)) { failReadTable=""; reply(x,200,Map.of("code",1254290,"msg","rate limited")); return; }
                List<Map<String,Object>> records=new ArrayList<>();
                for(var row:table.records) {
                    Map<String,Object> fields=new LinkedHashMap<>();
                    ((Map<String,Object>)row.get("fields")).forEach((key,value)->fields.put(key,value instanceof String?List.of(Map.of("type","text","text",value)):value));
                    records.add(Map.of("record_id",row.get("record_id"),"fields",fields));
                }
                page(x,records); return;
            }
            if(table.name.equals(failBatchTable) || (table.name.equals("mes_commit") && failCommit)) {
                failBatchTable=""; failCommit=false; reply(x,200,Map.of("code",1255001,"msg","injected failure")); return;
            }
            var input=json.readTree(body); List<JsonNode> inputRows=new ArrayList<>();
            if(parts.length==3 && parts[2].equals("batch_create")) {
                if(input.path("records").size()>500) throw new IllegalArgumentException("batch too large"); input.path("records").forEach(inputRows::add);
            } else inputRows.add(input);
            List<Map<String,Object>> created=new ArrayList<>();
            for(var row:inputRows) {
                Map<String,Object> fields=json.convertValue(row.path("fields"),Map.class);
                for(var field:fields.entrySet()) {
                    var definition=table.fields.stream().filter(f->f.get("field_name").equals(field.getKey())).findFirst().orElseThrow();
                    int type=((Number)definition.get("type")).intValue(); Object value=field.getValue();
                    if((type==1 && !(value instanceof String)) || (type==2 && !(value instanceof Number)) || (type==7 && !(value instanceof Boolean)) || (type==17 && !(value instanceof List))) throw new IllegalArgumentException("field type "+field.getKey());
                }
                var record=Map.<String,Object>of("record_id","rec"+(++recordSequence),"fields",fields); table.records.add(record); created.add(record);
            }
            ok(x,Map.of("records",created)); return;
        }
        throw new IllegalArgumentException("unknown endpoint");
    }
    private void page(HttpExchange x,List<?> items) throws IOException {
        Map<String,String> query=new HashMap<>();
        for(String pair:Optional.ofNullable(x.getRequestURI().getRawQuery()).orElse("").split("&")) {
            String[] parts=pair.split("=",2); if(parts.length==2) query.put(parts[0],URLDecoder.decode(parts[1],StandardCharsets.UTF_8));
        }
        int start=Integer.parseInt(query.getOrDefault("page_token","0"));
        int size=Math.min(7,Integer.parseInt(query.getOrDefault("page_size","20"))), end=Math.min(start+size,items.size());
        ok(x,Map.of("items",items.subList(start,end),"has_more",end<items.size(),"page_token",String.valueOf(end)));
    }
    private void ok(HttpExchange x,Object data) throws IOException { reply(x,200,Map.of("code",0,"data",data)); }
    private void reply(HttpExchange x,int status,Object data) throws IOException {
        byte[] bytes=json.writeValueAsBytes(data); x.getResponseHeaders().set("Content-Type","application/json"); x.getResponseHeaders().set("Connection","close");
        x.sendResponseHeaders(status,bytes.length); x.getResponseBody().write(bytes);
    }
}
