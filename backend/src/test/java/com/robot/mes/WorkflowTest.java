package com.robot.mes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.config.import=","mes.jwt-secret=integration-test-secret-at-least-32-bytes-long","mes.admin-password=IntegrationAdmin123!","mes.demo-data=false",
    "mes.feishu.table-prefix=mes_","mes.feishu.auto-create-tables=true","mes.feishu.timeout-seconds=30","debug=false","logging.level.org.springframework=INFO"})
@AutoConfigureMockMvc
class WorkflowTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired BitableStore db;
    @Autowired Bootstrap bootstrap;
    @Autowired FeishuClient client;
    static final FakeFeishu feishu=new FakeFeishu();
    String token;
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("mes.feishu.base-url",feishu::url);
        r.add("mes.feishu.app-id",()->"test-app");
        r.add("mes.feishu.app-secret",()->"test-secret");
        r.add("mes.feishu.app-token",()->"test-base");
    }
    @BeforeEach void login() throws Exception { feishu.reset(); bootstrap.run(); token=loginAs("admin","IntegrationAdmin123!"); }
    @AfterAll static void closeFeishu() { feishu.close(); }
    String loginAs(String name,String password) throws Exception {
        return json.readTree(mvc.perform(post("/api/auth/login").contentType("application/json")
            .content(json.writeValueAsString(Map.of("username",name,"password",password)))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("token").asText();
    }
    JsonNode postJson(String path,Object body,int expected) throws Exception {
        var response=mvc.perform(post("/api"+path).header("Authorization","Bearer "+token).contentType("application/json").content(json.writeValueAsString(body)))
            .andExpect(status().is(expected)).andReturn().getResponse();
        return response.getContentAsString().isBlank()?json.createObjectNode():json.readTree(response.getContentAsString());
    }
    JsonNode getJson(String path) throws Exception {
        return json.readTree(mvc.perform(get("/api"+path).header("Authorization","Bearer "+token)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }
    record Fixture(long bom,long spec,long order,long robot) {}
    Fixture fixture(int quantity) throws Exception {
        long bom=postJson("/boms",Map.of("code","B"+UUID.randomUUID(),"productModel","Test Robot","revision","A1",
            "slots",List.of(Map.of("position","left-knee","materialCode","JOINT","required",true)),
            "tests",List.of(Map.of("code","I","name","Current","unit","A","lowerLimit",0,"upperLimit",2,"required",true))),200).get("id").asLong();
        postJson("/boms/"+bom+"/publish",Map.of(),200);
        long order=postJson("/orders",Map.of("orderNo","WO"+UUID.randomUUID(),"bomId",bom,"quantity",quantity),200).get("id").asLong();
        long robot=postJson("/robots",Map.of("sn","R"+UUID.randomUUID(),"orderId",order),200).get("id").asLong();
        long spec=getJson("/robots/"+robot).get("specs").get(0).get("id").asLong();
        return new Fixture(bom,spec,order,robot);
    }
    String install(Fixture f) throws Exception {
        String sn="J"+UUID.randomUUID();
        postJson("/components",Map.of("sn",sn,"materialCode","JOINT","hardwareRevision","A"),200);
        postJson("/robots/"+f.robot+"/assemblies",Map.of("position","left-knee","componentSn",sn),200);
        return sn;
    }
    void prepare(Fixture f) throws Exception {
        install(f);
        postJson("/robots/"+f.robot+"/configurations",Map.of("kind","SOFTWARE","name","control","value","v1.0 / sha256:example"),200);
        calibrate(f);
    }
    void calibrate(Fixture f) throws Exception {
        postJson("/robots/"+f.robot+"/configurations",Map.of("kind","CALIBRATION","name","joint-zero","value","{\"offset\":0.1}"),200);
    }
    Map<String,Object> measurement(Fixture f,String event,double value) { return Map.of("eventId",event,"specId",f.spec,"measuredValue",value); }

    @Test void completeLifecyclePreservesHistoryAndRevokesOldTests() throws Exception {
        Fixture f=fixture(1);
        String base="/robots/"+f.robot;
        postJson(base+"/release",Map.of("note","early"),409);
        prepare(f);
        var input=measurement(f,"event-1",1.2);
        long first=postJson(base+"/tests",input,200).get("id").asLong();
        assertThat(postJson(base+"/tests",input,200).get("id").asLong()).isEqualTo(first);
        postJson(base+"/tests",measurement(f,"event-1",1.3),409);
        assertThat(getJson(base).get("tests").size()).isEqualTo(1);
        byte[] payload="time,current\n0,1.2".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var upload=mvc.perform(multipart("/api"+base+"/attachments").file(new MockMultipartFile("file","curve.csv","text/csv",payload))
            .header("Authorization","Bearer "+token)).andExpect(status().isOk()).andReturn().getResponse();
        long attachment=json.readTree(upload.getContentAsString()).get("id").asLong();
        mvc.perform(get("/api/attachments/"+attachment).header("Authorization","Bearer "+token)).andExpect(status().isOk()).andExpect(content().bytes(payload));
        assertThat(getJson(base).get("blockers")).isEmpty();
        postJson(base+"/release",Map.of("note","verified"),200);
        postJson(base+"/release",Map.of("note","retry"),200);
        assertThat(getJson(base).get("releases").size()).isEqualTo(1);
        assertThat(getJson("/orders").get(0).get("status").asText()).isEqualTo("CLOSED");
        postJson(base+"/configurations",Map.of("kind","SOFTWARE","name","control","value","v2"),409);
        long defect=postJson(base+"/defects",Map.of("description","joint noise"),200).get("id").asLong();
        assertThat(getJson(base).get("status").asText()).isEqualTo("BUILDING");
        postJson(base+"/release",Map.of("note","blocked"),409);
        postJson(base+"/defects/"+defect+"/close",Map.of("resolution","checked and repaired"),200);
        postJson(base+"/release",Map.of("note","old tests invalid"),409);
        calibrate(f);
        postJson(base+"/tests",measurement(f,"event-2",1.1),200);
        postJson(base+"/release",Map.of("note","retested"),200);
        assertThat(getJson(base).get("tests").size()).isEqualTo(2);
        assertThat(getJson(base).get("releases").size()).isEqualTo(2);
        assertThat(getJson("/erp-events").size()).isEqualTo(3);
        mvc.perform(get("/api"+base+"/report").header("Authorization","Bearer "+token)).andExpect(status().isOk()).andExpect(header().string("Content-Type","application/json"));
    }
    @Test void materialAndSerialExclusivityAndCapacityAreEnforced() throws Exception {
        Fixture f=fixture(2);
        long second=postJson("/robots",Map.of("sn","R-extra","orderId",f.order),200).get("id").asLong();
        postJson("/robots",Map.of("sn","R-overflow","orderId",f.order),409);
        postJson("/components",Map.of("sn","wrong","materialCode","OTHER","hardwareRevision","A"),200);
        postJson("/robots/"+f.robot+"/assemblies",Map.of("position","left-knee","componentSn","wrong"),400);
        String sn=install(f);
        long version=getJson("/robots/"+f.robot).get("configuration_version").asLong();
        postJson("/robots/"+f.robot+"/assemblies",Map.of("position","left-knee","componentSn",sn),200);
        assertThat(getJson("/robots/"+f.robot).get("configuration_version").asLong()).isEqualTo(version);
        postJson("/robots/"+second+"/assemblies",Map.of("position","left-knee","componentSn",sn),409);
        long assembly=getJson("/robots/"+f.robot).get("assemblies").get(0).get("id").asLong();
        postJson("/robots/"+f.robot+"/assemblies/"+assembly+"/remove",Map.of("reason","replace"),200);
        postJson("/robots/"+second+"/assemblies",Map.of("position","left-knee","componentSn",sn),409);
        long component=db.read(()->((Number)db.find("component","sn",sn).get("id")).longValue());
        postJson("/components/"+component+"/clear",Map.of("reason","inspection passed"),200);
        postJson("/robots/"+second+"/assemblies",Map.of("position","left-knee","componentSn",sn),200);
        assertThat(getJson("/robots/"+f.robot).get("assemblies").get(0).get("removed_at").isNull()).isFalse();
    }
    @Test void latestFailedMeasurementPreventsRelease() throws Exception {
        Fixture f=fixture(1);prepare(f);
        postJson("/robots/"+f.robot+"/tests",measurement(f,"pass",1),200);
        postJson("/robots/"+f.robot+"/tests",measurement(f,"fail",3),200);
        postJson("/robots/"+f.robot+"/release",Map.of("note","must fail"),409);
        assertThat(getJson("/robots/"+f.robot).get("blockers").toString()).contains("Current");
    }
    @Test void permissionsAndPasswordRevocationWork() throws Exception {
        mvc.perform(get("/api/robots")).andExpect(status().isUnauthorized());
        postJson("/users",Map.of("username","operator","password","OperatorPass123!","displayName","Operator","role","OPERATOR"),200);
        token=loginAs("operator","OperatorPass123!");
        postJson("/users",Map.of("username","intruder","password","OperatorPass123!","displayName","X","role","ADMIN"),403);
        postJson("/robots/1/release",Map.of("note","forbidden"),403);
        getJson("/robots");
        postJson("/auth/password",Map.of("oldPassword","OperatorPass123!","newPassword","ChangedPass123!"),200);
        mvc.perform(get("/api/robots").header("Authorization","Bearer "+token)).andExpect(status().isUnauthorized());
        token=loginAs("operator","ChangedPass123!");getJson("/robots");
    }
    @Test void unpublishedBomCannotCreateAnOrderAndInvalidSpecsAreRejected() throws Exception {
        var invalid=Map.of("code","BAD","productModel","Bad","revision","A","slots",List.of(Map.of("position","knee","materialCode","J","required",true)),
            "tests",List.of(Map.of("code","T","name","Bad","unit","A","lowerLimit",5,"upperLimit",1,"required",true)));
        postJson("/boms",invalid,400);
        long bom=postJson("/boms",Map.of("code","DRAFT","productModel","Robot","revision","A","slots",List.of(Map.of("position","knee","materialCode","J","required",true)),
            "tests",List.of(Map.of("code","T","name","Test","unit","A","lowerLimit",0,"upperLimit",1,"required",true))),200).get("id").asLong();
        postJson("/orders",Map.of("orderNo","BAD-ORDER","bomId",bom,"quantity",1),400);
    }
    @Test void erpAcknowledgementIsExplicitAndCannotBeOverwritten() throws Exception {
        Fixture f=fixture(1);prepare(f);
        postJson("/robots/"+f.robot+"/tests",measurement(f,"erp-pass",1),200);
        postJson("/robots/"+f.robot+"/release",Map.of("note","ok"),200);
        long id=getJson("/erp-events").get(0).get("id").asLong();
        assertThat(getJson("/erp-events").get(0).get("state").asText()).isEqualTo("PENDING");
        postJson("/erp-events/"+id+"/ack",Map.of("documentNo","ERP-001"),200);
        postJson("/erp-events/"+id+"/ack",Map.of("documentNo","ERP-001"),200);
        postJson("/erp-events/"+id+"/ack",Map.of("documentNo","ERP-OTHER"),409);
    }
    @Test void failedMultiTableWriteRemainsInvisibleAfterRestart() throws Exception {
        feishu.failBatchTable="mes_audit_log";
        var component=Map.of("sn","retry-component","materialCode","JOINT","hardwareRevision","A");
        postJson("/components",component,502);
        assertThat(feishu.physicalRows("component")).isEqualTo(1);
        assertThat(getJson("/components")).isEmpty();
        var restarted=new BitableStore(client);
        assertThat(restarted.read(()->restarted.rows("component"))).isEmpty();
        postJson("/components",component,200);
        assertThat(getJson("/components").size()).isEqualTo(1);
        postJson("/components",component,409);
        assertThat(getJson("/components").size()).isEqualTo(1);
    }
    @Test void failedCommitKeepsPreviouslyCommittedVersionAndAudit() throws Exception {
        Fixture f=fixture(1);
        long audits=getJson("/audit").get("total").asLong();
        feishu.failCommit=true;
        postJson("/robots/"+f.robot+"/configurations",Map.of("kind","SOFTWARE","name","control","value","v1"),502);
        var detail=getJson("/robots/"+f.robot);
        assertThat(detail.get("configuration_version").asLong()).isZero();
        assertThat(detail.get("configurations")).isEmpty();
        assertThat(getJson("/audit").get("total").asLong()).isEqualTo(audits);
        postJson("/robots/"+f.robot+"/configurations",Map.of("kind","SOFTWARE","name","control","value","v1"),200);
        assertThat(getJson("/robots/"+f.robot).get("configuration_version").asLong()).isEqualTo(1);
    }
    @Test void provisioningIsRepeatableAndPaginationPreservesAllRecords() throws Exception {
        var another=new FeishuClient(json,feishu.url(),"test-app","test-secret","test-base","mes_",true,30);
        another.initialize();
        assertThat(feishu.tables).hasSize(16);
        for(int i=0;i<12;i++) postJson("/components",Map.of("sn","P"+i,"materialCode","J","hardwareRevision","A"),200);
        assertThat(getJson("/components").size()).isEqualTo(12);
        assertThat(new BitableStore(another).read(()->another.records("component")).size()).isEqualTo(12);
        int calls=feishu.authCalls;
        feishu.expireNextToken=true;
        getJson("/components");
        assertThat(feishu.authCalls).isEqualTo(calls+1);
    }
    @Test void decimalsRetainAllEighteenDigitsInFeishuTextFields() throws Exception {
        var limit=new java.math.BigDecimal("999999999999.123456");
        long bom=postJson("/boms",Map.of("code","PRECISE","productModel","Robot","revision","A",
            "slots",List.of(Map.of("position","knee","materialCode","J","required",true)),
            "tests",List.of(Map.of("code","T","name","Precise","unit","A","lowerLimit",limit,"upperLimit",limit,"required",true))),200).get("id").asLong();
        var spec=db.read(()->db.find("test_spec","bom_id",bom));
        assertThat((java.math.BigDecimal)spec.get("lower_limit")).isEqualByComparingTo(limit);
        assertThat((java.math.BigDecimal)spec.get("upper_limit")).isEqualByComparingTo(limit);
    }
    @Test void feishuFailureDuringAuthenticationReturnsGatewayError() throws Exception {
        feishu.failReadTable="mes_app_user";
        mvc.perform(get("/api/components").header("Authorization","Bearer "+token)).andExpect(status().isBadGateway());
        getJson("/components");
    }
    @Test void concurrentRobotCreationCannotExceedOrderCapacity() throws Exception {
        Fixture f=fixture(2);
        try(var executor=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            List<java.util.concurrent.Future<Integer>> statuses=new ArrayList<>();
            for(int i=0;i<2;i++) {
                String sn="CONCURRENT-"+i;
                statuses.add(executor.submit(()->mvc.perform(post("/api/robots").header("Authorization","Bearer "+token)
                    .contentType("application/json").content(json.writeValueAsString(Map.of("sn",sn,"orderId",f.order)))).andReturn().getResponse().getStatus()));
            }
            assertThat(List.of(statuses.get(0).get(),statuses.get(1).get())).containsExactlyInAnyOrder(200,409);
        }
        assertThat(getJson("/robots").size()).isEqualTo(2);
    }
    @Test void backupAndRestorePreserveFilesAndCommittedVersions() throws Exception {
        Fixture f=fixture(1); prepare(f);
        byte[] bytes="backup attachment".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        long attachment=json.readTree(mvc.perform(multipart("/api/robots/"+f.robot+"/attachments")
            .file(new MockMultipartFile("file","backup.txt","text/plain",bytes)).header("Authorization","Bearer "+token))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
        String backupOutput=script("mes_","backup.mjs");
        String backup=backupOutput.substring(backupOutput.lastIndexOf('：')+1).trim();
        try {
            script("restored_","restore.mjs",backup,"--confirm");
            var restoredClient=new FeishuClient(json,feishu.url(),"test-app","test-secret","test-base","restored_",false,30);
            var restored=new BitableStore(restoredClient);
            assertThat(restored.read(()->restored.rows("robot"))).hasSize(1);
            assertThat(restored.read(()->restored.one("robot",f.robot).get("configuration_version"))).isEqualTo(3L);
            String fileToken=restored.read(()->(String)restored.one("attachment",attachment).get("file_token"));
            assertThat(restoredClient.download(fileToken)).isEqualTo(bytes);
            assertThat(scriptFailure("restored_","restore.mjs",backup,"--confirm")).contains("MES");
        } finally { java.nio.file.Files.deleteIfExists(java.nio.file.Path.of(backup)); }
    }
    String script(String prefix,String name,String... args) throws Exception { return runScript(prefix,name,0,args); }
    String scriptFailure(String prefix,String name,String... args) throws Exception { return runScript(prefix,name,1,args); }
    String runScript(String prefix,String name,int expected,String... args) throws Exception {
        List<String> command=new ArrayList<>(List.of("node","scripts/"+name)); command.addAll(List.of(args));
        var builder=new ProcessBuilder(command).directory(new java.io.File("..")).redirectErrorStream(true);
        var env=builder.environment(); env.put("FEISHU_BASE_URL",feishu.url()); env.put("FEISHU_APP_ID","test-app"); env.put("FEISHU_APP_SECRET","test-secret");
        env.put("FEISHU_BITABLE_APP_TOKEN","test-base"); env.put("FEISHU_TABLE_PREFIX",prefix);
        var process=builder.start();
        boolean finished=process.waitFor(45,java.util.concurrent.TimeUnit.SECONDS);
        if(!finished) { process.destroyForcibly(); throw new AssertionError("script timed out"); }
        String output=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        assertThat(process.exitValue()).withFailMessage(output).isEqualTo(expected); return output;
    }
}
