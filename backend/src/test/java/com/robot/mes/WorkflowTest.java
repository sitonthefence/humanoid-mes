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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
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
    @Autowired PlatformTransactionManager transactions;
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
    JsonNode putJson(String path,Object body,int expected) throws Exception {
        var response=mvc.perform(put("/api"+path).header("Authorization","Bearer "+token).contentType("application/json").content(json.writeValueAsString(body)))
            .andExpect(status().is(expected)).andReturn().getResponse();
        return response.getContentAsString().isBlank()?json.createObjectNode():json.readTree(response.getContentAsString());
    }
    JsonNode getJson(String path) throws Exception {
        return json.readTree(mvc.perform(get("/api"+path).header("Authorization","Bearer "+token)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }
    record Fixture(long bom,long spec,long software,long secondSoftware,long inspection,long secondInspection,long order,long robot) {}
    Map<String,Object> sequenceOrder(long bom,int quantity,String start) {
        return Map.of("bomId",bom,"quantity",quantity,"snMode","SEQUENCE","snStart",start,"serialNumbers",List.of());
    }
    Fixture fixture(int quantity) throws Exception { return fixture(quantity,"Test Robot"); }
    Fixture fixture(int quantity,String productModel) throws Exception {
        long bom=postJson("/boms",Map.of("code","B"+UUID.randomUUID(),"productModel",productModel,"revision","A1",
            "slots",List.of(Map.of("position","left-knee","materialName","Left knee joint","materialCode","JOINT","required",true)),
            "tests",List.of(Map.of("code","I","name","Current","unit","A","lowerLimit",0,"upperLimit",2,"required",true)),
            "softwares",List.of(Map.of("position","controller","name","Control software"),Map.of("position","sensor","name","Sensor firmware")),
            "inspections",List.of(Map.of("code","VISUAL","name","Visual inspection","standard","No visible damage"),
                Map.of("code","LABEL","name","Label check","standard","Label is readable"))),200).get("id").asLong();
        postJson("/boms/"+bom+"/publish",Map.of(),200);
        long order=postJson("/orders",sequenceOrder(bom,quantity,"T"+UUID.randomUUID().toString().replace("-","")+"001"),200).get("id").asLong();
        long robot=postJson("/robots",Map.of("orderId",order),200).get("id").asLong();
        JsonNode detail=getJson("/robots/"+robot);
        assertThat(detail.get("slots").get(0).get("material_name").asText()).isEqualTo("Left knee joint");
        return new Fixture(bom,detail.get("specs").get(0).get("id").asLong(),
            detail.get("software_specs").get(0).get("id").asLong(),detail.get("software_specs").get(1).get("id").asLong(),
            detail.get("inspection_specs").get(0).get("id").asLong(),detail.get("inspection_specs").get(1).get("id").asLong(),order,robot);
    }
    @Test void productionAndRepairOrdersUseSeparateNumberSeries() throws Exception {
        Fixture f=fixture(1);
        assertThat(getJson("/orders").get(0).get("order_no").asText()).isEqualTo("WO-00001");
        var manualOrder=new HashMap<>(sequenceOrder(f.bom,1,"CUSTOM001")); manualOrder.put("orderNo","CUSTOM-WO");
        postJson("/orders",manualOrder,400);
        postJson("/repair-orders",Map.of("orderNo","CUSTOM-RW","robotId",f.robot,"description","manual number rejected"),400);
        JsonNode repair=postJson("/repair-orders",Map.of("robotId",f.robot,"description","check knee"),200);
        assertThat(repair.get("orderNo").asText()).isEqualTo("RW-00001");
        JsonNode nextOrder=postJson("/orders",sequenceOrder(f.bom,1,"NEXT001"),200);
        assertThat(nextOrder.get("orderNo").asText()).isEqualTo("WO-00002");
        JsonNode nextRepair=postJson("/repair-orders",Map.of("robotId",f.robot,"description","follow-up knee repair"),200);
        assertThat(nextRepair.get("orderNo").asText()).isEqualTo("RW-00002");
        assertThat(getJson("/repair-orders").get(0).get("order_no").asText()).isEqualTo("RW-00002");
    }
    @Test void startupMigratesLegacyOrderNumbersAtomicallyAndOnlyOnce() throws Exception {
        Fixture f=fixture(1);
        long first=postJson("/repair-orders",Map.of("robotId",f.robot,"description","legacy repair one"),200).get("id").asLong();
        long second=postJson("/repair-orders",Map.of("robotId",f.robot,"description","legacy repair two"),200).get("id").asLong();
        new TransactionTemplate(transactions).executeWithoutResult(status->{
            db.update("work_order",f.order,"order_no","WO-003");
            db.update("repair_order",first,"order_no","WO-004");
            db.update("repair_order",second,"order_no","WO-005");
        });
        long audits=getJson("/audit").get("total").asLong();
        feishu.failCommit=true;
        assertThatThrownBy(()->bootstrap.run()).isInstanceOf(ApiError.class);
        assertThat(getJson("/orders").get(0).get("order_no").asText()).isEqualTo("WO-003");
        assertThat(getJson("/repair-orders").findValuesAsText("order_no")).containsExactly("WO-005","WO-004");
        assertThat(getJson("/audit").get("total").asLong()).isEqualTo(audits);

        bootstrap.run();
        assertThat(getJson("/orders").get(0).get("id").asLong()).isEqualTo(f.order);
        assertThat(getJson("/robots/"+f.robot).get("order_no").asText()).isEqualTo("WO-00003");
        JsonNode repairs=getJson("/repair-orders");
        assertThat(repairs.findValuesAsText("order_no")).containsExactly("RW-00005","RW-00004");
        assertThat(repairs.get(0).get("id").asLong()).isEqualTo(second);
        assertThat(repairs.get(1).get("id").asLong()).isEqualTo(first);
        assertThat(repairs.get(0).get("production_order_no").asText()).isEqualTo("WO-00003");
        assertThat(getJson("/robots/"+f.robot).get("repair_orders").findValuesAsText("order_no"))
            .containsExactly("RW-00005","RW-00004");
        assertThat(getJson("/audit").get("total").asLong()).isEqualTo(audits+3);
        bootstrap.run();
        assertThat(getJson("/audit").get("total").asLong()).isEqualTo(audits+3);
        assertThat(postJson("/orders",sequenceOrder(f.bom,1,"AFTER001"),200).get("orderNo").asText()).isEqualTo("WO-00004");
        assertThat(postJson("/repair-orders",Map.of("robotId",f.robot,"description","after migration"),200).get("orderNo").asText())
            .isEqualTo("RW-00006");
    }
    @Test void numberMigrationPreservesCanonicalNumbersAndResolvesLegacyCollisions() throws Exception {
        Fixture f=fixture(1);
        long canonical=postJson("/repair-orders",Map.of("robotId",f.robot,"description","canonical repair"),200).get("id").asLong();
        long shortNumber=postJson("/repair-orders",Map.of("robotId",f.robot,"description","short repair"),200).get("id").asLong();
        long wrongPrefix=postJson("/repair-orders",Map.of("robotId",f.robot,"description","wrong prefix"),200).get("id").asLong();
        new TransactionTemplate(transactions).executeWithoutResult(status->{
            db.insert("work_order","order_no","WO-001","bom_id",f.bom,"quantity",1L);
            db.insert("work_order","order_no","DEMO-WO-003","bom_id",f.bom,"quantity",1L);
            db.insert("work_order","order_no","tets01","bom_id",f.bom,"quantity",1L);
            db.update("repair_order",shortNumber,"order_no","RW-001");
            db.update("repair_order",wrongPrefix,"order_no","WO-001");
        });
        bootstrap.run();
        assertThat(getJson("/orders").findValuesAsText("order_no")).containsExactlyInAnyOrder("WO-00001","WO-00003","WO-00004","tets01");
        assertThat(db.read(()->db.one("repair_order",canonical).get("order_no"))).isEqualTo("RW-00001");
        assertThat(db.read(()->db.one("repair_order",shortNumber).get("order_no"))).isEqualTo("RW-00002");
        assertThat(db.read(()->db.one("repair_order",wrongPrefix).get("order_no"))).isEqualTo("RW-00003");
        assertThat(postJson("/orders",sequenceOrder(f.bom,1,"COLLISION001"),200).get("orderNo").asText()).isEqualTo("WO-00005");
        assertThat(postJson("/repair-orders",Map.of("robotId",f.robot,"description","next repair"),200).get("orderNo").asText())
            .isEqualTo("RW-00004");
    }
    @Test void workOrderPlansContinuousSerialsAndAllocatesEachOnlyOnce() throws Exception {
        Fixture f=fixture(1,"H03 Dual Robot");
        JsonNode order=postJson("/orders",sequenceOrder(f.bom,18,"s001"),200);
        assertThat(order.get("serialCount").asInt()).isEqualTo(18);
        assertThat(order.get("snStart").asText()).isEqualTo("s001");
        assertThat(order.get("snEnd").asText()).isEqualTo("s018");
        JsonNode planned=getJson("/orders/"+order.get("id").asLong()+"/serial-numbers");
        assertThat(planned).hasSize(18);
        assertThat(planned.get(0).get("sn").asText()).isEqualTo("s001");
        assertThat(planned.get(17).get("sn").asText()).isEqualTo("s018");
        assertThat(postJson("/robots",Map.of("orderId",order.get("id").asLong()),200).get("sn").asText()).isEqualTo("s001");
        assertThat(postJson("/robots",Map.of("orderId",order.get("id").asLong()),200).get("sn").asText()).isEqualTo("s002");
        postJson("/robots",Map.of("orderId",order.get("id").asLong(),"sn","s001"),409);
    }
    @Test void manualWorkOrderSerialsRequireExactQuantityAndRejectDatabaseDuplicates() throws Exception {
        Fixture f=fixture(1);
        var manual=Map.<String,Object>of("bomId",f.bom,"quantity",2,"snMode","MANUAL","serialNumbers",List.of("manual-001","manual-002"));
        JsonNode order=postJson("/orders",manual,200);
        assertThat(getJson("/orders/"+order.get("id").asLong()+"/serial-numbers").findValuesAsText("sn"))
            .containsExactly("manual-001","manual-002");
        assertThat(postJson("/robots",Map.of("orderId",order.get("id").asLong()),200).get("sn").asText()).isEqualTo("manual-001");
        assertThat(postJson("/robots",Map.of("orderId",order.get("id").asLong(),"sn","manual-002"),200).get("sn").asText()).isEqualTo("manual-002");
        postJson("/orders",Map.of("bomId",f.bom,"quantity",2,"snMode","MANUAL","serialNumbers",List.of("short-001")),400);
        postJson("/orders",Map.of("bomId",f.bom,"quantity",2,"snMode","MANUAL","serialNumbers",List.of("dup-001","dup-001")),400);
        postJson("/orders",Map.of("bomId",f.bom,"quantity",1,"snMode","MANUAL","serialNumbers",List.of("MANUAL-001")),409);
        postJson("/orders",Map.of("bomId",f.bom,"quantity",1,"snMode","SEQUENCE","snStart",getJson("/robots/"+f.robot).get("sn").asText().toUpperCase(Locale.ROOT),"serialNumbers",List.of()),409);
        postJson("/orders",Map.of("bomId",f.bom,"quantity",1,"snMode","SEQUENCE","snStart","no-digits","serialNumbers",List.of()),400);
    }
    String install(Fixture f) throws Exception {
        String sn="J"+UUID.randomUUID();
        postJson("/components",Map.of("sn",sn,"materialCode","JOINT","hardwareRevision","A","batchNo","LOT-"+sn),200);
        postJson("/robots/"+f.robot+"/assemblies",Map.of("position","left-knee","componentSn",sn),200);
        return sn;
    }
    void prepare(Fixture f) throws Exception {
        install(f);
        software(f,f.software,"v1.0 / sha256:example");
        software(f,f.secondSoftware,"v2.0 / sha256:example");
        calibrate(f);
        inspect(f,f.inspection,true);
        inspect(f,f.secondInspection,true);
    }
    void software(Fixture f,long softwareId,String value) throws Exception {
        postJson("/robots/"+f.robot+"/configurations",Map.of("kind","SOFTWARE","softwareSpecId",softwareId,"value",value),200);
    }
    void calibrate(Fixture f) throws Exception {
        calibrate(f,false);
    }
    void calibrate(Fixture f,boolean recalibrateOnChange) throws Exception {
        postJson("/robots/"+f.robot+"/configurations",Map.of("kind","CALIBRATION","name","joint-zero","value","{\"offset\":0.1}",
            "recalibrateOnChange",recalibrateOnChange),200);
    }
    void inspect(Fixture f,long inspectionId,boolean passed) throws Exception {
        postJson("/robots/"+f.robot+"/inspections",Map.of("specId",inspectionId,"passed",passed,"note","checked"),200);
    }
    Map<String,Object> measurement(Fixture f,String event,double value) { return Map.of("eventId",event,"specId",f.spec,"measuredValue",value); }

    @Test void releasedBomCopiesToEditableDraftWithoutChangingExistingWorkOrders() throws Exception {
        Fixture f=fixture(1);
        JsonNode source=null;
        for(JsonNode row:getJson("/boms")) if(row.get("id").asLong()==f.bom) source=row;
        assertThat(source).isNotNull();
        long draft=postJson("/boms/"+f.bom+"/revisions",Map.of("revision","A2"),200).get("id").asLong();
        postJson("/orders",sequenceOrder(draft,1,"DRAFT001"),400);
        var updated=putJson("/boms/"+draft,Map.of("code",source.get("code").asText(),"productModel","Changed Robot","revision","A2",
            "slots",List.of(Map.of("position","right-knee","materialCode","JOINT-2","required",true)),
            "tests",List.of(Map.of("code","V2","name","Voltage","unit","V","lowerLimit",40,"upperLimit",60,"required",true)),
            "softwares",List.of(Map.of("position","new-controller","name","New controller software")),
            "inspections",List.of(Map.of("code","FINAL","name","Final check","standard","Pass visual inspection"))),200);
        assertThat(updated.get("id").asLong()).isEqualTo(draft);
        JsonNode edited=null;
        for(JsonNode row:getJson("/boms")) if(row.get("id").asLong()==draft) edited=row;
        assertThat(edited.get("status").asText()).isEqualTo("DRAFT");
        assertThat(edited.get("slots").size()).isEqualTo(1);
        assertThat(edited.get("slots").get(0).get("position").asText()).isEqualTo("right-knee");
        assertThat(edited.get("tests").size()).isEqualTo(1);
        assertThat(edited.get("tests").get(0).get("code").asText()).isEqualTo("V2");
        assertThat(edited.get("softwares").get(0).get("position").asText()).isEqualTo("new-controller");
        assertThat(edited.get("inspections").get(0).get("standard").asText()).isEqualTo("Pass visual inspection");
        assertThat(db.read(()->db.rows("bom_slot","bom_id",draft))).hasSize(2);
        putJson("/boms/"+f.bom,Map.of("code",source.get("code").asText(),"productModel",source.get("product_model").asText(),"revision","A1",
            "slots",List.of(Map.of("position","left-knee","materialCode","JOINT","required",true)),
            "tests",List.of(Map.of("code","I","name","Current","unit","A","lowerLimit",0,"upperLimit",2,"required",true)),
            "softwares",List.of(), "inspections",List.of(Map.of("code","FINAL","name","Final","standard","Pass"))),409);
        postJson("/boms/"+draft+"/publish",Map.of(),200);
        postJson("/orders",sequenceOrder(draft,1,"DRAFT001"),200);
        assertThat(getJson("/robots/"+f.robot).get("revision").asText()).isEqualTo("A1");
    }

    @Test void pausedWorkOrderRejectsNewRobotsUntilResumed() throws Exception {
        Fixture f=fixture(2);
        postJson("/orders/"+f.order+"/pause",Map.of(),200);
        assertThat(getJson("/orders").get(0).get("status").asText()).isEqualTo("PAUSED");
        assertThat(getJson("/dashboard").get("orders").asLong()).isEqualTo(1);
        postJson("/robots",Map.of("sn","paused-order-robot","orderId",f.order),409);
        postJson("/orders/"+f.order+"/resume",Map.of(),200);
        postJson("/robots",Map.of("orderId",f.order),200);
        assertThat(getJson("/orders").get(0).get("status").asText()).isEqualTo("OPEN");
    }

    @Test void repairOrdersCanLinkDefectsAndAdvanceRepairVersionOnCompletion() throws Exception {
        Fixture f=fixture(1);
        String base="/robots/"+f.robot;
        long defect=postJson(base+"/defects",Map.of("description","left knee noise"),200).get("id").asLong();
        long repair=postJson("/repair-orders",Map.of("robotId",f.robot,
            "defectId",defect,"description","inspect and repair knee"),200).get("id").asLong();
        postJson("/repair-orders",Map.of("robotId",f.robot,
            "defectId",defect,"description","duplicate active repair"),409);
        assertThat(getJson("/repair-orders").get(0).get("defect_description").asText()).isEqualTo("left knee noise");
        assertThat(getJson(base).get("blockers").toString()).contains("未完成返修工单");
        postJson(base+"/defects/"+defect+"/close",Map.of("resolution","close through repair order"),409);
        postJson("/repair-orders/"+repair+"/pause",Map.of(),200);
        postJson("/repair-orders/"+repair+"/close",Map.of("resolution","replaced bearing"),409);
        postJson("/repair-orders/"+repair+"/resume",Map.of(),200);
        postJson("/repair-orders/"+repair+"/close",Map.of("resolution","replaced bearing"),200);
        assertThat(getJson(base).get("configuration_version").asLong()).isEqualTo(1);
        assertThat(getJson(base).get("defects").get(0).get("status").asText()).isEqualTo("CLOSED");
        assertThat(getJson("/repair-orders").get(0).get("resolution").asText()).isEqualTo("replaced bearing");
        assertThat(getJson(base).get("blockers").toString()).doesNotContain("未完成返修工单","未关闭缺陷");

        long standalone=postJson("/repair-orders",Map.of("robotId",f.robot,
            "description","follow-up adjustment"),200).get("id").asLong();
        assertThat(getJson(base).get("blockers").toString()).contains("未完成返修工单");
        postJson("/repair-orders/"+standalone+"/close",Map.of("resolution","adjusted and verified"),200);
        assertThat(getJson(base).get("configuration_version").asLong()).isEqualTo(2);
    }

    @Test void componentReceiptPinsCoreRuleAndRequiresEveryCoreSerial() throws Exception {
        Fixture f=fixture(1);
        postJson("/component-receipts",Map.of("materialCode","JOINT","batchNo","CORE-LOT-1","hardwareRevision","A",
            "quantity",2,"requiresSerial",true,"serialNumbers",List.of("CORE-001","CORE-002")),200);
        JsonNode core=null;
        for(JsonNode component:getJson("/components"))
            if(component.get("sn").asText().equals("CORE-001")) core=component;
        assertThat(core).isNotNull();
        assertThat(core.get("batch_no").asText()).isEqualTo("CORE-LOT-1");
        assertThat(core.get("requires_serial").asBoolean()).isTrue();
        postJson("/robots/"+f.robot+"/assemblies",Map.of("position","left-knee","componentId",core.get("id").asLong()),200);
        assertThat(getJson("/robots/"+f.robot).get("assemblies").get(0).get("batch_no").asText()).isEqualTo("CORE-LOT-1");
        postJson("/component-receipts",Map.of("materialCode","JOINT","batchNo","CORE-LOT-2","hardwareRevision","A",
            "quantity",1,"requiresSerial",true),400);
        postJson("/component-receipts",Map.of("materialCode","JOINT","batchNo","CORE-LOT-3","hardwareRevision","A",
            "quantity",1,"requiresSerial",true,"serialNumbers",List.of("CORE-001")),409);
        postJson("/component-receipts",Map.of("materialCode","JOINT","batchNo","CORE-LOT-4","hardwareRevision","A",
            "quantity",1,"requiresSerial",false),409);
    }

    @Test void componentHardwareRevisionCanBeOmittedOrBlank() throws Exception {
        postJson("/components",Map.of("sn","OPTIONAL-HW-SN","materialCode","OPTIONAL-HW","batchNo","OPTIONAL-HW-LOT"),200);
        postJson("/component-receipts",Map.of("materialCode","OPTIONAL-HW-BATCH","batchNo","OPTIONAL-HW-BATCH-LOT",
            "hardwareRevision","","quantity",1,"requiresSerial",false),200);
        JsonNode components=getJson("/components");
        assertThat(components).hasSize(2);
        for(JsonNode component:components) assertThat(component.get("hardware_revision").isNull()).isTrue();
    }

    @Test void nonCoreBatchOnlyPartsCanBeReservedAndTracedThroughRepair() throws Exception {
        Fixture f=fixture(1);
        postJson("/component-receipts",Map.of("materialCode","JOINT","batchNo","BULK-LOT-1","hardwareRevision","A",
            "quantity",2,"requiresSerial",false),200);
        long first=0, second=0;
        for(JsonNode component:getJson("/components")) {
            if(component.get("batch_no").asText().equals("BULK-LOT-1")) {
                if(first==0) first=component.get("id").asLong(); else second=component.get("id").asLong();
            }
        }
        postJson("/robots/"+f.robot+"/assemblies",Map.of("position","left-knee","componentId",first),200);
        long repair=postJson("/repair-orders",Map.of("robotId",f.robot,
            "description","replace knee module","parts",List.of(Map.of("position","left-knee","componentId",second))),200).get("id").asLong();
        postJson("/repair-orders",Map.of("robotId",f.robot,
            "description","duplicate reservation","parts",List.of(Map.of("position","left-knee","componentId",second))),409);
        assertThat(getJson("/components").findValuesAsText("state")).contains("RESERVED");
        assertThat(getJson("/robots/"+f.robot).get("blockers").toString()).contains("未完成返修工单");
        postJson("/repair-orders/"+repair+"/close",Map.of("resolution","replaced from batch stock"),200);
        JsonNode detail=getJson("/robots/"+f.robot);
        assertThat(detail.get("configuration_version").asLong()).isEqualTo(2);
        JsonNode installed=null;
        for(JsonNode assembly:detail.get("assemblies")) if(assembly.get("removed_at").isNull()) installed=assembly;
        assertThat(installed).isNotNull();
        assertThat(installed.get("component_sn").isNull()).isTrue();
        assertThat(installed.get("batch_no").asText()).isEqualTo("BULK-LOT-1");
        assertThat(getJson("/repair-orders").get(0).get("parts").get(0).get("batch_no").asText()).isEqualTo("BULK-LOT-1");
        assertThat(getJson("/components").findValuesAsText("state")).contains("QUARANTINE","INSTALLED");
    }

    @Test void repairReplacementPreservesCoreSerialAndBatchInHistory() throws Exception {
        Fixture f=fixture(1);
        postJson("/component-receipts",Map.of("materialCode","JOINT","batchNo","CORE-OLD-LOT","quantity",1,
            "requiresSerial",true,"serialNumbers",List.of("CORE-OLD-001")),200);
        long oldComponent=0;
        for(JsonNode component:getJson("/components"))
            if(component.get("sn").asText().equals("CORE-OLD-001")) oldComponent=component.get("id").asLong();
        postJson("/robots/"+f.robot+"/assemblies",Map.of("position","left-knee","componentId",oldComponent),200);

        postJson("/component-receipts",Map.of("materialCode","JOINT","batchNo","CORE-REPAIR-LOT","quantity",1,
            "requiresSerial",true,"serialNumbers",List.of("CORE-REPAIR-001")),200);
        long replacement=0;
        for(JsonNode component:getJson("/components"))
            if(component.get("sn").asText().equals("CORE-REPAIR-001")) replacement=component.get("id").asLong();
        long repair=postJson("/repair-orders",Map.of("robotId",f.robot,"description","replace core module",
            "parts",List.of(Map.of("position","left-knee","componentId",replacement))),200).get("id").asLong();

        JsonNode repairPart=getJson("/repair-orders").get(0).get("parts").get(0);
        assertThat(repairPart.get("replaced_sn").asText()).isEqualTo("CORE-OLD-001");
        assertThat(repairPart.get("replaced_batch_no").asText()).isEqualTo("CORE-OLD-LOT");
        assertThat(repairPart.get("sn").asText()).isEqualTo("CORE-REPAIR-001");
        assertThat(repairPart.get("batch_no").asText()).isEqualTo("CORE-REPAIR-LOT");
        postJson("/repair-orders/"+repair+"/close",Map.of("resolution","core module replaced"),200);
        JsonNode detail=getJson("/robots/"+f.robot);
        JsonNode history=detail.get("repair_orders");
        assertThat(history).hasSize(1);
        JsonNode historyOrder=history.get(0);
        assertThat(historyOrder.get("closed_by").asText()).isEqualTo("admin");
        assertThat(historyOrder.get("closed_at").asText()).isNotBlank();
        JsonNode historyPart=historyOrder.get("parts").get(0);
        assertThat(historyPart.get("replaced_batch_no").asText()).isEqualTo("CORE-OLD-LOT");
        assertThat(historyPart.get("batch_no").asText()).isEqualTo("CORE-REPAIR-LOT");
        assertThat(historyPart.get("replaced_at").asText()).isNotBlank();
        assertThat(historyPart.get("replaced_by").asText()).isEqualTo("admin");

        postJson("/component-receipts",Map.of("materialCode","JOINT","batchNo","CORE-REPAIR-LOT-2","quantity",1,
            "requiresSerial",true,"serialNumbers",List.of("CORE-REPAIR-002")),200);
        long secondReplacement=0;
        for(JsonNode component:getJson("/components"))
            if(component.get("sn").asText().equals("CORE-REPAIR-002")) secondReplacement=component.get("id").asLong();
        long secondRepair=postJson("/repair-orders",Map.of("robotId",f.robot,"description","replace core module again",
            "parts",List.of(Map.of("position","left-knee","componentId",secondReplacement))),200).get("id").asLong();
        postJson("/repair-orders/"+secondRepair+"/close",Map.of("resolution","second core module replaced"),200);
        history=getJson("/robots/"+f.robot).get("repair_orders");
        assertThat(history).hasSize(2);
        assertThat(history.get(0).get("parts").get(0).get("replaced_batch_no").asText()).isEqualTo("CORE-REPAIR-LOT");
        assertThat(history.get(0).get("parts").get(0).get("batch_no").asText()).isEqualTo("CORE-REPAIR-LOT-2");
        assertThat(history.get(1).get("parts").get(0).get("replaced_batch_no").asText()).isEqualTo("CORE-OLD-LOT");
        assertThat(history.get(1).get("parts").get(0).get("batch_no").asText()).isEqualTo("CORE-REPAIR-LOT");

        JsonNode assemblies=getJson("/robots/"+f.robot).get("assemblies");
        JsonNode installed=null;
        for(JsonNode assembly:assemblies) if(assembly.get("removed_at").isNull()) installed=assembly;
        assertThat(installed).isNotNull();
        assertThat(installed.get("component_sn").asText()).isEqualTo("CORE-REPAIR-002");
        assertThat(installed.get("batch_no").asText()).isEqualTo("CORE-REPAIR-LOT-2");
    }

    @Test void openingRepairOrderOnReleasedRobotCreatesHoldAndInvalidatesRelease() throws Exception {
        Fixture f=fixture(1);
        prepare(f);
        postJson("/robots/"+f.robot+"/tests",measurement(f,"repair-release-test",1),200);
        postJson("/robots/"+f.robot+"/release",Map.of("note","initial release"),200);
        long oldVersion=getJson("/robots/"+f.robot).get("configuration_version").asLong();

        long repair=postJson("/repair-orders",Map.of("robotId",f.robot,
            "description","post-release repair"),200).get("id").asLong();
        JsonNode reopened=getJson("/robots/"+f.robot);
        assertThat(reopened.get("status").asText()).isEqualTo("BUILDING");
        assertThat(reopened.get("configuration_version").asLong()).isEqualTo(oldVersion+1);
        assertThat(getJson("/orders").get(0).get("status").asText()).isEqualTo("OPEN");
        assertThat(getJson("/erp-events").get(0).get("event_type").asText()).isEqualTo("ROBOT_HOLD");
        postJson("/repair-orders/"+repair+"/close",Map.of("resolution","post-release issue fixed"),200);
        assertThat(getJson("/robots/"+f.robot).get("configuration_version").asLong()).isEqualTo(oldVersion+2);
    }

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
        postJson(base+"/configurations",Map.of("kind","SOFTWARE","softwareSpecId",f.software,"value","v2"),409);
        long defect=postJson(base+"/defects",Map.of("description","joint noise"),200).get("id").asLong();
        assertThat(getJson(base).get("status").asText()).isEqualTo("BUILDING");
        postJson(base+"/release",Map.of("note","blocked"),409);
        postJson(base+"/defects/"+defect+"/close",Map.of("resolution","checked and repaired"),200);
        postJson(base+"/release",Map.of("note","old tests invalid"),409);
        calibrate(f);
        inspect(f,f.inspection,true); inspect(f,f.secondInspection,true);
        postJson(base+"/tests",measurement(f,"event-2",1.1),200);
        postJson(base+"/release",Map.of("note","retested"),200);
        assertThat(getJson(base).get("tests").size()).isEqualTo(2);
        assertThat(getJson(base).get("releases").size()).isEqualTo(2);
        assertThat(getJson("/erp-events").size()).isEqualTo(3);
        mvc.perform(get("/api"+base+"/report").header("Authorization","Bearer "+token)).andExpect(status().isOk()).andExpect(header().string("Content-Type","application/json"));
    }
    @Test void adminForceReleaseRequiresReasonAndMarksRobotAndHistory() throws Exception {
        Fixture f=fixture(1);
        postJson("/robots/"+f.robot+"/release",Map.of("note","blocked"),409);
        postJson("/robots/"+f.robot+"/force-release",Map.of("reason","Temporary approval after admin review"),200);
        JsonNode detail=getJson("/robots/"+f.robot);
        assertThat(detail.get("status").asText()).isEqualTo("RELEASED");
        assertThat(detail.get("force_released").asBoolean()).isTrue();
        assertThat(detail.get("releases").get(0).get("forced").asBoolean()).isTrue();
        assertThat(detail.get("releases").get(0).get("note").asText()).contains("Temporary approval");
        assertThat(getJson("/erp-events").get(0).get("event_type").asText()).isEqualTo("ROBOT_FORCE_RELEASED");
        postJson("/robots/"+f.robot+"/force-release",Map.of("reason",""),400);
    }

    @Test void legacyQualityAccountsAreMigratedToOperator() {
        String username="quality-"+UUID.randomUUID();
        long id=new TransactionTemplate(transactions).execute(status -> db.insert("app_user","username",username,"password_hash","test-hash","display_name","Legacy Quality","role","QUALITY"));
        bootstrap.run();
        Object migratedRole=new TransactionTemplate(transactions).execute(status -> db.one("app_user",id).get("role"));
        long migrationCount=new TransactionTemplate(transactions).execute(status -> db.count("audit_log","action","QUALITY_ROLE_MIGRATION"));
        assertThat(migratedRole).isEqualTo("OPERATOR");
        assertThat(migrationCount).isEqualTo(1);
    }

    @Test void releaseRequiresEveryConfiguredSoftwareAndPassingInspection() throws Exception {
        Fixture f=fixture(1);
        install(f);
        software(f,f.software,"controller-v1");
        calibrate(f);
        inspect(f,f.inspection,true);
        inspect(f,f.secondInspection,false);
        postJson("/robots/"+f.robot+"/tests",measurement(f,"inspection-gate-test",1),200);
        var blockers=getJson("/robots/"+f.robot).get("blockers").toString();
        assertThat(blockers).contains("sensor","Label check");
        postJson("/robots/"+f.robot+"/release",Map.of("note","incomplete checks"),409);
        software(f,f.secondSoftware,"sensor-v1");
        inspect(f,f.secondInspection,true);
        assertThat(getJson("/robots/"+f.robot).get("blockers")).isEmpty();
        postJson("/robots/"+f.robot+"/release",Map.of("note","all checks passed"),200);
    }
    @Test void calibrationCanPrecedeAssemblyAndControlsWhetherChangesInvalidateIt() throws Exception {
        Fixture required=fixture(1);
        calibrate(required,true);
        install(required);
        assertThat(getJson("/robots/"+required.robot).get("blockers").toString()).contains("需要重新标定");

        Fixture optional=fixture(1);
        calibrate(optional,false);
        install(optional);
        assertThat(getJson("/robots/"+optional.robot).get("blockers").toString()).doesNotContain("标定");
    }
    @Test void softwareAndCalibrationRecordsDoNotChangeAssemblyRevision() throws Exception {
        Fixture f=fixture(1);
        software(f,f.software,"controller-v1");
        calibrate(f);
        assertThat(getJson("/robots/"+f.robot).get("configuration_version").asLong()).isZero();
        install(f);
        assertThat(getJson("/robots/"+f.robot).get("configuration_version").asLong()).isEqualTo(1);
    }
    @Test void materialAndSerialExclusivityAndCapacityAreEnforced() throws Exception {
        Fixture f=fixture(2);
        long second=postJson("/robots",Map.of("orderId",f.order),200).get("id").asLong();
        postJson("/robots",Map.of("orderId",f.order),409);
        postJson("/components",Map.of("sn","wrong","materialCode","OTHER","hardwareRevision","A","batchNo","LOT-OTHER"),200);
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
        Fixture f=fixture(1);
        postJson("/users",Map.of("username","legacy-quality","password","OperatorPass123!","displayName","Legacy","role","QUALITY"),400);
        postJson("/users",Map.of("username","operator","password","OperatorPass123!","displayName","Operator","role","OPERATOR"),200);
        token=loginAs("operator","OperatorPass123!");
        postJson("/users",Map.of("username","intruder","password","OperatorPass123!","displayName","X","role","ADMIN"),403);
        postJson("/robots/"+f.robot+"/release",Map.of("note","blocked by checks"),409);
        postJson("/robots/"+f.robot+"/force-release",Map.of("reason","operator must not force release"),403);
        getJson("/robots");
        postJson("/auth/password",Map.of("oldPassword","OperatorPass123!","newPassword","ChangedPass123!"),200);
        mvc.perform(get("/api/robots").header("Authorization","Bearer "+token)).andExpect(status().isUnauthorized());
        token=loginAs("operator","ChangedPass123!");getJson("/robots");
    }
    @Test void unpublishedBomCannotCreateAnOrderAndInvalidSpecsAreRejected() throws Exception {
        var invalid=Map.of("code","BAD","productModel","Bad","revision","A","slots",List.of(Map.of("position","knee","materialCode","J","required",true)),
            "tests",List.of(Map.of("code","T","name","Bad","unit","A","lowerLimit",5,"upperLimit",1,"required",true)),
            "softwares",List.of(),"inspections",List.of(Map.of("code","VISUAL","name","Visual","standard","No damage")));
        postJson("/boms",invalid,400);
        long bom=postJson("/boms",Map.of("code","DRAFT","productModel","Robot","revision","A","slots",List.of(Map.of("position","knee","materialCode","J","required",true)),
            "tests",List.of(Map.of("code","T","name","Test","unit","A","lowerLimit",0,"upperLimit",1,"required",true)),
            "softwares",List.of(),"inspections",List.of(Map.of("code","VISUAL","name","Visual","standard","No damage"))),200).get("id").asLong();
        postJson("/orders",sequenceOrder(bom,1,"DRAFT001"),400);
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
        var component=Map.of("sn","retry-component","materialCode","JOINT","hardwareRevision","A","batchNo","LOT-RETRY");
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
        postJson("/robots/"+f.robot+"/configurations",Map.of("kind","SOFTWARE","softwareSpecId",f.software,"value","v1"),502);
        var detail=getJson("/robots/"+f.robot);
        assertThat(detail.get("configuration_version").asLong()).isZero();
        assertThat(detail.get("configurations")).isEmpty();
        assertThat(getJson("/audit").get("total").asLong()).isEqualTo(audits);
        postJson("/robots/"+f.robot+"/configurations",Map.of("kind","SOFTWARE","softwareSpecId",f.software,"value","v1"),200);
        assertThat(getJson("/robots/"+f.robot).get("configuration_version").asLong()).isZero();
    }
    @Test void committedTableSnapshotsAreReusedAndInvalidatedAfterWrites() throws Exception {
        db.read(()->db.rows("component"));
        int firstReads=feishu.recordReads.getOrDefault("mes_component",0);
        db.read(()->db.rows("component"));
        assertThat(feishu.recordReads.getOrDefault("mes_component",0)).isEqualTo(firstReads);

        postJson("/components",Map.of("sn","cache-invalidation","materialCode","J","hardwareRevision","A","batchNo","LOT-CACHE"),200);
        db.read(()->db.rows("component"));
        assertThat(feishu.recordReads.getOrDefault("mes_component",0)).isEqualTo(firstReads+1);
    }
    @Test void provisioningIsRepeatableAndPaginationPreservesAllRecords() throws Exception {
        var another=new FeishuClient(json,feishu.url(),"test-app","test-secret","test-base","mes_",true,30);
        another.initialize();
        assertThat(feishu.tables).hasSize(23);
        for(int i=0;i<12;i++) postJson("/components",Map.of("sn","P"+i,"materialCode","J","hardwareRevision","A","batchNo","LOT-PAGINATION"),200);
        assertThat(getJson("/components").size()).isEqualTo(12);
        assertThat(new BitableStore(another).read(()->another.records("component")).size()).isEqualTo(12);
        int calls=feishu.authCalls;
        feishu.expireNextToken=true;
        getJson("/components");
        assertThat(feishu.authCalls).isEqualTo(calls+1);
    }
    @Test void demoDataSeedingAddsMultipleOrderableProductsAndIsIdempotent() throws Exception {
        bootstrap.seedDemoData();
        bootstrap.seedDemoData();
        assertThat(getJson("/boms")).hasSize(3);
        assertThat(getJson("/boms").findValuesAsText("status")).containsOnly("RELEASED");
        assertThat(getJson("/orders")).hasSize(3);
        assertThat(getJson("/orders").findValuesAsText("order_no")).containsExactlyInAnyOrder("WO-00001","WO-00002","WO-00003");
        assertThat(getJson("/robots")).hasSize(4);
        assertThat(getJson("/components")).hasSize(15);
        assertThat(getJson("/repair-orders")).hasSize(1);
        assertThat(getJson("/repair-orders").get(0).get("order_no").asText()).isEqualTo("RW-00001");
        JsonNode robot=null;
        for(JsonNode row:getJson("/robots")) if(row.get("sn").asText().equals("DEMO-R001")) robot=row;
        assertThat(robot).isNotNull();
        JsonNode repair=getJson("/robots/"+robot.get("id").asLong()).get("repair_orders").get(0);
        assertThat(repair.get("description").asText()).isEqualTo("DEMO演示：左膝关节批次换件");
        JsonNode part=repair.get("parts").get(0);
        assertThat(part.get("replaced_batch_no").asText()).isEqualTo("DEMO-JOINT-KNEE");
        assertThat(part.get("batch_no").asText()).isEqualTo("DEMO-REWORK-LOT-001");
        assertThat(part.get("replaced_at").asText()).isNotBlank();
        assertThat(part.get("replaced_by").asText()).isEqualTo("system");
    }
    @Test void decimalsRetainAllEighteenDigitsInFeishuTextFields() throws Exception {
        var limit=new java.math.BigDecimal("999999999999.123456");
        long bom=postJson("/boms",Map.of("code","PRECISE","productModel","Robot","revision","A",
            "slots",List.of(Map.of("position","knee","materialCode","J","required",true)),
            "tests",List.of(Map.of("code","T","name","Precise","unit","A","lowerLimit",limit,"upperLimit",limit,"required",true)),
            "softwares",List.of(),"inspections",List.of(Map.of("code","VISUAL","name","Visual","standard","No damage"))),200).get("id").asLong();
        var spec=db.read(()->db.find("test_spec","bom_id",bom));
        assertThat((java.math.BigDecimal)spec.get("lower_limit")).isEqualByComparingTo(limit);
        assertThat((java.math.BigDecimal)spec.get("upper_limit")).isEqualByComparingTo(limit);
    }
    @Test void feishuReadFailureReturnsGatewayErrorAndNextReadRecovers() throws Exception {
        feishu.failReadTable="mes_erp_outbox";
        mvc.perform(get("/api/dashboard").header("Authorization","Bearer "+token)).andExpect(status().isBadGateway());
        getJson("/dashboard");
    }
    @Test void concurrentRobotCreationCannotExceedOrderCapacity() throws Exception {
        Fixture f=fixture(2);
        try(var executor=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            List<java.util.concurrent.Future<Integer>> statuses=new ArrayList<>();
            for(int i=0;i<2;i++) {
                statuses.add(executor.submit(()->mvc.perform(post("/api/robots").header("Authorization","Bearer "+token)
                    .contentType("application/json").content(json.writeValueAsString(Map.of("orderId",f.order)))).andReturn().getResponse().getStatus()));
            }
            assertThat(List.of(statuses.get(0).get(),statuses.get(1).get())).containsExactlyInAnyOrder(200,409);
        }
        assertThat(getJson("/robots").size()).isEqualTo(2);
    }
    @Test void backupAndRestorePreserveFilesAndCommittedVersions() throws Exception {
        Fixture f=fixture(1); prepare(f);
        postJson("/repair-orders",Map.of("robotId",f.robot,
            "description","repair order backup"),200);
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
            assertThat(restored.read(()->restored.rows("repair_order"))).hasSize(1);
            assertThat(restored.read(()->restored.one("robot",f.robot).get("configuration_version"))).isEqualTo(1L);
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
