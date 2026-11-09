package com.robot.mes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

/** Server-side Feishu API access. Credentials and tokens never reach the browser. */
@Component
public class FeishuClient {
    private final ObjectMapper json;
    private final String baseUrl, appId, appSecret, appToken, prefix;
    private final boolean autoCreate;
    private final Duration timeout;
    private final HttpClient http;
    private final RestClient multipart;
    private final Map<String,String> tables=new LinkedHashMap<>();
    private String token="";
    private long tokenExpires;
    public FeishuClient(ObjectMapper json,
        @Value("${mes.feishu.base-url}") String baseUrl,
        @Value("${mes.feishu.app-id}") String appId,
        @Value("${mes.feishu.app-secret}") String appSecret,
        @Value("${mes.feishu.app-token}") String appToken,
        @Value("${mes.feishu.table-prefix}") String prefix,
        @Value("${mes.feishu.auto-create-tables}") boolean autoCreate,
        @Value("${mes.feishu.timeout-seconds}") int timeoutSeconds) {
        this.json=json; this.baseUrl=baseUrl.replaceAll("/+$",""); this.appId=appId; this.appSecret=appSecret;
        this.appToken=appToken; this.prefix=prefix; this.autoCreate=autoCreate;
        if(timeoutSeconds<1 || timeoutSeconds>120) throw new IllegalArgumentException("FEISHU_TIMEOUT_SECONDS 应为 1–120");
        timeout=Duration.ofSeconds(timeoutSeconds);
        http=HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
        var factory=new SimpleClientHttpRequestFactory(); factory.setConnectTimeout(timeout); factory.setReadTimeout(timeout);
        multipart=RestClient.builder().requestFactory(factory).build();
    }
    synchronized void initialize() {
        if(!tables.isEmpty()) return;
        if(appId.isBlank() || appSecret.isBlank() || appToken.isBlank())
            throw new IllegalArgumentException("请配置 FEISHU_APP_ID、FEISHU_APP_SECRET、FEISHU_BITABLE_APP_TOKEN，详见 docs/FEISHU.md");
        if(!prefix.matches("[A-Za-z0-9_-]{0,40}")) throw new IllegalArgumentException("FEISHU_TABLE_PREFIX 仅支持不超过40位字母、数字、下划线和连字符");
        Map<String,String> found=new HashMap<>();
        for(var item:pages(appPath()+"/tables",100)) {
            String name=item.path("name").asText();
            if(found.put(name,item.path("table_id").asText())!=null) throw ApiError.conflict("飞书存在同名数据表："+name);
        }
        Map<String,Map<String,BitableSchema.Kind>> definitions=new LinkedHashMap<>();
        BitableSchema.TABLES.forEach((name,table)->definitions.put(name,table.fields()));
        definitions.put("commit",BitableSchema.commitFields());
        Map<String,String> provisioned=new LinkedHashMap<>();
        for(var entry:definitions.entrySet()) {
            String name=prefix+entry.getKey(), id=found.get(name);
            if(id==null) {
                if(!autoCreate) throw ApiError.conflict("缺少飞书数据表："+name+"，请启用 FEISHU_AUTO_CREATE_TABLES");
                var fields=entry.getValue().entrySet().stream().map(e->Map.of("field_name",e.getKey(),"type",e.getValue().type)).toList();
                id=call("POST",appPath()+"/tables",Map.of("table",Map.of("name",name,"default_view_name","全部版本","fields",fields)))
                    .path("data").path("table_id").asText();
                if(id.isBlank()) throw upstream("建表响应缺少 table_id");
            } else {
                Map<String,Integer> existing=new HashMap<>();
                for(var field:pages(appPath()+"/tables/"+segment(id)+"/fields",100)) existing.put(field.path("field_name").asText(),field.path("type").asInt());
                for(var field:entry.getValue().entrySet()) {
                    if(!existing.containsKey(field.getKey())) {
                        if(!autoCreate) throw ApiError.conflict("飞书表 "+name+" 缺少字段 "+field.getKey());
                        call("POST",appPath()+"/tables/"+segment(id)+"/fields",Map.of("field_name",field.getKey(),"type",field.getValue().type));
                    } else if(existing.get(field.getKey())!=field.getValue().type) throw ApiError.conflict("飞书表 "+name+" 字段类型不匹配："+field.getKey());
                }
            }
            provisioned.put(entry.getKey(),id);
        }
        tables.putAll(provisioned);
    }
    List<Map<String,Object>> records(String table) {
        var fields=table.equals("commit")?BitableSchema.commitFields():BitableSchema.TABLES.get(table).fields();
        List<Map<String,Object>> rows=new ArrayList<>();
        for(var item:pages(tablePath(table)+"/records",500)) {
            JsonNode values=item.path("fields");
            // Empty rows created from the Feishu UI are not MES records.
            if(text(values.path("_mes_key")).isBlank()) continue;
            Map<String,Object> row=new LinkedHashMap<>();
            fields.forEach((name,kind)-> {
                JsonNode value=values.path(name);
                row.put(name,value.isMissingNode()||value.isNull()?null:switch(kind) {
                    case TEXT -> text(value);
                    case INTEGER -> new BigDecimal(value.asText()).longValueExact();
                    case DECIMAL -> new BigDecimal(text(value));
                    case BOOLEAN -> value.asBoolean();
                    case FILE -> json.convertValue(value,Object.class);
                });
                if(kind==BitableSchema.Kind.BOOLEAN && row.get(name)==null) row.put(name,false);
            });
            rows.add(row);
        }
        return rows;
    }
    void append(String table,List<Map<String,Object>> rows) {
        // No blind retries of writes: an uncertain request can leave invisible versions.
        for(int start=0;start<rows.size();start+=500) {
            var batch=rows.subList(start,Math.min(start+500,rows.size())).stream().map(row->Map.of("fields",encodeFields(row))).toList();
            call("POST",tablePath(table)+"/records/batch_create",Map.of("records",batch));
        }
    }
    void commit(String tx,long sequence) {
        call("POST",tablePath("commit")+"/records?client_token="+tx,
            Map.of("fields",Map.of("_mes_key",tx,"sequence",sequence,"created_at",java.time.Instant.now().toString())));
    }
    String upload(String filename,byte[] data) {
        var body=new LinkedMultiValueMap<String,Object>();
        body.add("file_name",filename); body.add("parent_type","bitable_file"); body.add("parent_node",appToken); body.add("size",String.valueOf(data.length));
        body.add("file",new ByteArrayResource(data) { @Override public String getFilename() { return filename; } });
        try {
            String response=multipart.post().uri(baseUrl+"/open-apis/drive/v1/medias/upload_all")
                .header(HttpHeaders.AUTHORIZATION,"Bearer "+accessToken()).contentType(MediaType.MULTIPART_FORM_DATA).body(body).retrieve().body(String.class);
            String file=check(json.readTree(response)).path("data").path("file_token").asText();
            if(file.isBlank()) throw upstream("上传响应缺少 file_token");
            return file;
        } catch(ApiError e) { throw e; }
        catch(Exception e) { throw upstream("附件上传失败，请检查飞书素材上传权限后重试"); }
    }
    byte[] download(String fileToken) {
        try {
            var request=HttpRequest.newBuilder(URI.create(baseUrl+"/open-apis/drive/v1/medias/"+segment(fileToken)+"/download"))
                .timeout(timeout).header("Authorization","Bearer "+accessToken()).GET().build();
            var response=http.send(request,HttpResponse.BodyHandlers.ofByteArray());
            if(response.statusCode()!=200) throw upstream("附件下载失败，请检查飞书素材下载权限");
            if(response.headers().firstValue("content-type").orElse("").contains("application/json")) {
                // JSON is also a valid attachment format; reject only actual Feishu errors.
                var value=json.readTree(response.body());
                if(value.has("code") && value.has("msg") && value.path("code").asInt()!=0) check(value);
            }
            return response.body();
        } catch(ApiError e) { throw e; }
        catch(InterruptedException e) { Thread.currentThread().interrupt(); throw upstream("附件下载已中断"); }
        catch(IOException e) { throw upstream("附件下载失败，请稍后重试"); }
    }
    private List<JsonNode> pages(String path,int size) {
        List<JsonNode> items=new ArrayList<>(); Set<String> seen=new HashSet<>(); String next="";
        do {
            var data=call("GET",path+"?page_size="+size+(next.isEmpty()?"":"&page_token="+segment(next)),null).path("data");
            if(!data.isObject()) throw upstream("分页响应缺少 data");
            data.path("items").forEach(items::add);
            if(!data.path("has_more").asBoolean()) break;
            next=data.path("page_token").asText();
            if(next.isBlank() || !seen.add(next)) throw upstream("飞书分页标记无效");
        } while(true);
        return items;
    }
    private JsonNode call(String method,String path,Object body) {
        for(int attempt=0;attempt<2;attempt++) {
            var response=send(method,path,body,accessToken());
            int code=response.path("code").asInt(-1);
            if(attempt==0 && Set.of(99991661,99991663,99991668).contains(code)) { invalidateToken(); continue; }
            return check(response);
        }
        throw upstream("飞书访问凭据已失效");
    }
    private synchronized String accessToken() {
        if(!token.isBlank() && System.currentTimeMillis()<tokenExpires) return token;
        var value=check(send("POST","/open-apis/auth/v3/tenant_access_token/internal",Map.of("app_id",appId,"app_secret",appSecret),null));
        token=value.path("tenant_access_token").asText();
        if(token.isBlank() || value.path("expire").asInt()<=0) throw upstream("飞书鉴权响应无效");
        tokenExpires=System.currentTimeMillis()+Math.max(1,value.path("expire").asLong()-60)*1000;
        return token;
    }
    private synchronized void invalidateToken() { token=""; tokenExpires=0; }
    private JsonNode send(String method,String path,Object body,String bearer) {
        try {
            var builder=HttpRequest.newBuilder(URI.create(baseUrl+path)).timeout(timeout).header("Accept","application/json");
            if(bearer!=null) builder.header("Authorization","Bearer "+bearer);
            if(body!=null) builder.header("Content-Type","application/json; charset=utf-8");
            var response=http.send(builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()==429) throw upstream("飞书请求频率受限，请稍后重试");
            JsonNode value=json.readTree(response.body());
            if(value==null || !value.has("code")) throw upstream("飞书返回了无效响应");
            if(response.statusCode()>=400 && value.path("code").asInt()==0) throw upstream("飞书 HTTP 请求失败（"+response.statusCode()+"）");
            return value;
        } catch(ApiError e) { throw e; }
        catch(InterruptedException e) { Thread.currentThread().interrupt(); throw upstream("飞书请求已中断"); }
        catch(IOException e) { throw upstream("无法连接飞书或请求超时，请稍后刷新确认结果"); }
    }
    private JsonNode check(JsonNode response) {
        if(response==null || !response.has("code")) throw upstream("飞书返回了无效响应");
        int code=response.path("code").asInt(-1);
        // Do not echo upstream bodies: they can contain credentials or private records.
        if(code!=0) throw upstream("飞书接口调用失败（错误码 "+code+"），请检查应用权限、表格授权或配额");
        return response;
    }
    private Map<String,Object> encodeFields(Map<String,Object> row) {
        Map<String,Object> fields=new LinkedHashMap<>();
        row.forEach((key,value)-> { if(value!=null) fields.put(key,value instanceof BigDecimal decimal?decimal.toPlainString():value); });
        return fields;
    }
    private String appPath() { return "/open-apis/bitable/v1/apps/"+segment(appToken); }
    private String tablePath(String table) {
        String id=tables.get(table);
        if(id==null) throw new IllegalStateException("飞书数据表尚未初始化："+table);
        return appPath()+"/tables/"+segment(id);
    }
    private static String segment(String value) { return URLEncoder.encode(value,StandardCharsets.UTF_8).replace("+","%20"); }
    private static String text(JsonNode value) {
        if(value.isArray()) { StringBuilder result=new StringBuilder(); value.forEach(part->result.append(part.path("text").asText())); return result.toString(); }
        return value.isMissingNode()||value.isNull()?"":value.asText();
    }
    private static ApiError upstream(String message) { return new ApiError(HttpStatus.BAD_GATEWAY,message); }
}
