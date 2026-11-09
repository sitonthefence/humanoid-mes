package com.robot.mes;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true)
public class MesService {
    final BitableStore db;
    final ObjectMapper json;
    public MesService(BitableStore db,ObjectMapper json) { this.db=db; this.json=json; }
    long number(Map<String,Object> row,String key) { return ((Number)row.get(key)).longValue(); }
    static List<Map<String,Object>> newest(List<Map<String,Object>> rows) {
        rows.sort(Comparator.comparingLong((Map<String,Object> row)->((Number)row.get("id")).longValue()).reversed()); return rows;
    }
    void audit(String actor,String action,Object entity,Object detail) {
        db.insert("audit_log","actor",actor,"action",action,"entity",String.valueOf(entity),"details",encode(detail));
    }
    String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch(JsonProcessingException e) { throw new IllegalStateException(e); }
    }
    void outbox(String type,Object payload) {
        db.insert("erp_outbox","event_id",UUID.randomUUID().toString(),"event_type",type,"payload",encode(payload));
    }
    Map<String,Object> lockRobot(long id) { return db.one("robot",id); }
    void editable(Map<String,Object> robot) {
        if("RELEASED".equals(robot.get("status"))) throw ApiError.conflict("整机已放行；请先登记缺陷或申请重新作业");
    }
    long advance(long id) {
        long version=number(db.one("robot",id),"configuration_version")+1;
        db.update("robot",id,"configuration_version",version); return version;
    }
    long bomFor(Map<String,Object> robot) { return number(db.one("work_order",number(robot,"order_id")),"bom_id"); }
    record Slot(@NotBlank @Size(max=80) String position,@NotBlank @Size(max=80) String materialCode,boolean required) {}
    record Spec(@NotBlank @Size(max=60) String code,@NotBlank @Size(max=100) String name,
        @NotBlank @Size(max=30) String unit,@NotNull @Digits(integer=12,fraction=6) BigDecimal lowerLimit,
        @NotNull @Digits(integer=12,fraction=6) BigDecimal upperLimit,boolean required) {}
    record Bom(@NotBlank @Size(max=60) String code,@NotBlank @Size(max=80) String productModel,
        @NotBlank @Size(max=40) String revision,@NotEmpty @Size(max=200) List<@Valid Slot> slots,
        @NotEmpty @Size(max=100) List<@Valid Spec> tests) {}
    @Transactional public Map<String,Object> createBom(Bom b,String actor) {
        for(var s:b.tests()) if(s.lowerLimit().compareTo(s.upperLimit())>0) throw ApiError.bad("测试下限不能大于上限");
        if(b.slots().stream().noneMatch(Slot::required) || b.tests().stream().noneMatch(Spec::required))
            throw ApiError.bad("至少需要一个必装位置和一个必测项");
        long id=db.insert("bom_version","code",b.code(),"product_model",b.productModel(),"revision",b.revision());
        for(var s:b.slots()) db.insert("bom_slot","bom_id",id,"position",s.position(),"material_code",s.materialCode(),"required",s.required());
        for(var s:b.tests()) db.insert("test_spec","bom_id",id,"code",s.code(),"name",s.name(),"unit",s.unit(),"lower_limit",s.lowerLimit(),"upper_limit",s.upperLimit(),"required",s.required());
        // Full definitions live in the version tables; keep audit cells within Feishu's text limit.
        audit(actor,"BOM_CREATE",id,Map.of("code",b.code(),"revision",b.revision(),"slots",b.slots().size(),"tests",b.tests().size()));
        return Map.of("id",id);
    }
    @Transactional public Map<String,Object> publishBom(long id,String actor) {
        db.update("bom_version",id,"status","RELEASED"); audit(actor,"BOM_RELEASE",id,Map.of("status","RELEASED")); return Map.of("id",id);
    }
    public List<Map<String,Object>> boms() {
        var rows=newest(db.rows("bom_version"));
        for(var r:rows) { r.put("slots",db.rows("bom_slot","bom_id",r.get("id"))); r.put("tests",db.rows("test_spec","bom_id",r.get("id"))); }
        return rows;
    }
    record Order(@NotBlank @Size(max=60) String orderNo,@Positive long bomId,@Min(1) @Max(10000) int quantity) {}
    @Transactional public Map<String,Object> createOrder(Order o,String actor) {
        var bom=db.one("bom_version",o.bomId());
        if(!"RELEASED".equals(bom.get("status"))) throw ApiError.bad("工单只能使用已发布的 BOM");
        long id=db.insert("work_order","order_no",o.orderNo(),"bom_id",o.bomId(),"quantity",(long)o.quantity());
        audit(actor,"ORDER_CREATE",id,o); return Map.of("id",id);
    }
    public List<Map<String,Object>> orders() {
        var rows=newest(db.rows("work_order"));
        for(var row:rows) {
            var bom=db.one("bom_version",number(row,"bom_id")); row.put("product_model",bom.get("product_model")); row.put("revision",bom.get("revision"));
            row.put("built_quantity",db.count("robot","order_id",row.get("id"))); row.put("released_quantity",db.count("robot","order_id",row.get("id"),"status","RELEASED"));
        }
        return rows;
    }
    record Unit(@NotBlank @Size(max=80) String sn,@Positive long orderId) {}
    @Transactional public Map<String,Object> createRobot(Unit u,String actor) {
        var order=db.one("work_order",u.orderId());
        if(!"OPEN".equals(order.get("status"))) throw ApiError.conflict("工单已关闭");
        if(db.count("robot","order_id",u.orderId())>=number(order,"quantity")) throw ApiError.conflict("整机数量已达到工单计划数量");
        long id=db.insert("robot","sn",u.sn(),"order_id",u.orderId()); audit(actor,"ROBOT_CREATE",id,u); return Map.of("id",id);
    }
    public List<Map<String,Object>> robots() {
        var rows=newest(db.rows("robot"));
        for(var row:rows) {
            var order=db.one("work_order",number(row,"order_id")); var bom=db.one("bom_version",number(order,"bom_id"));
            row.put("order_no",order.get("order_no")); row.put("product_model",bom.get("product_model")); row.put("revision",bom.get("revision")); row.put("open_defects",db.count("defect","robot_id",row.get("id"),"status","OPEN"));
        }
        return rows;
    }
    public List<Map<String,Object>> components() { return newest(db.rows("component")); }
    record Component(@NotBlank @Size(max=80) String sn,@NotBlank @Size(max=80) String materialCode,@NotBlank @Size(max=40) String hardwareRevision) {}
    @Transactional public Map<String,Object> createComponent(Component c,String actor) {
        long id=db.insert("component","sn",c.sn(),"material_code",c.materialCode(),"hardware_revision",c.hardwareRevision()); audit(actor,"COMPONENT_CREATE",id,c); return Map.of("id",id);
    }
    record Bind(@NotBlank @Size(max=80) String position,@NotBlank @Size(max=80) String componentSn) {}
    @Transactional public Map<String,Object> bind(long robotId,Bind b,String actor) {
        var r=lockRobot(robotId); editable(r); var slot=db.find("bom_slot","bom_id",bomFor(r),"position",b.position()); var c=db.find("component","sn",b.componentSn());
        var active=db.rows("assembly","robot_id",robotId,"position",b.position(),"removed_at",null);
        if(!active.isEmpty() && number(active.getFirst(),"component_id")==number(c,"id")) return Map.of("id",active.getFirst().get("id"),"replayed",true);
        if(!active.isEmpty()) throw ApiError.conflict("该安装位置已有组件，请先拆除并记录原因");
        if(!"AVAILABLE".equals(c.get("state")) || db.count("assembly","component_id",c.get("id"),"removed_at",null)>0) throw ApiError.conflict("组件已安装或处于待检状态");
        if(!slot.get("material_code").equals(c.get("material_code"))) throw ApiError.bad("组件物料编码与 BOM 安装位置不匹配");
        long id=db.insert("assembly","robot_id",robotId,"component_id",c.get("id"),"position",b.position(),"installed_by",actor);
        db.update("component",number(c,"id"),"state","INSTALLED"); advance(robotId); audit(actor,"ASSEMBLY_BIND",robotId,b); return Map.of("id",id);
    }
    record Reason(@NotBlank @Size(max=500) String reason) {}
    @Transactional public Map<String,Object> unbind(long robotId,long assemblyId,Reason reason,String actor) {
        var r=lockRobot(robotId); editable(r); var a=db.find("assembly","id",assemblyId,"robot_id",robotId);
        if(a.get("removed_at")!=null) throw ApiError.conflict("组件已经拆除");
        db.update("assembly",assemblyId,"removed_at",Instant.now().toString(),"remove_reason",reason.reason()); db.update("component",number(a,"component_id"),"state","QUARANTINE");
        advance(robotId); audit(actor,"ASSEMBLY_UNBIND",robotId,Map.of("assemblyId",assemblyId,"reason",reason.reason())); return Map.of("ok",true);
    }
    @Transactional public Map<String,Object> clearComponent(long id,Reason reason,String actor) {
        var c=db.one("component",id); if(!"QUARANTINE".equals(c.get("state"))) throw ApiError.conflict("只有待检组件可以检验放行");
        db.update("component",id,"state","AVAILABLE"); audit(actor,"COMPONENT_CLEAR",id,reason); return Map.of("ok",true);
    }
    record Configuration(@NotNull @Pattern(regexp="SOFTWARE|CALIBRATION") String kind,@NotBlank @Size(max=100) String name,@NotBlank @Size(max=10000) String value) {}
    @Transactional public Map<String,Object> configuration(long robotId,Configuration c,String actor) {
        var r=lockRobot(robotId); editable(r); long version=advance(robotId);
        long id=db.insert("config_record","robot_id",robotId,"kind",c.kind(),"name",c.name(),"config_value",c.value(),"configuration_version",version,"actor",actor);
        audit(actor,"CONFIG_RECORD",robotId,Map.of("id",id,"kind",c.kind(),"name",c.name())); return Map.of("id",id,"configuration_version",version);
    }
    record Measurement(@NotBlank @Size(max=80) String eventId,@Positive long specId,@NotNull @Digits(integer=12,fraction=6) BigDecimal measuredValue) {}
    @Transactional public Map<String,Object> test(long robotId,Measurement m,String actor) {
        var r=lockRobot(robotId); var existing=db.rows("test_run","event_id",m.eventId());
        if(!existing.isEmpty()) {
            var e=existing.getFirst();
            if(number(e,"robot_id")!=robotId || number(e,"spec_id")!=m.specId() || ((BigDecimal)e.get("measured_value")).compareTo(m.measuredValue())!=0) throw ApiError.conflict("同一 eventId 不能对应不同的测试内容");
            return e;
        }
        editable(r); var s=db.find("test_spec","id",m.specId(),"bom_id",bomFor(r));
        boolean passed=m.measuredValue().compareTo((BigDecimal)s.get("lower_limit"))>=0 && m.measuredValue().compareTo((BigDecimal)s.get("upper_limit"))<=0;
        long id=db.insert("test_run","event_id",m.eventId(),"robot_id",robotId,"spec_id",m.specId(),"configuration_version",r.get("configuration_version"),"measured_value",m.measuredValue(),"passed",passed,"actor",actor);
        audit(actor,"TEST_RECORD",robotId,m); return db.one("test_run",id);
    }
    record DefectInput(@NotBlank @Size(max=1000) String description) {}
    @Transactional public Map<String,Object> defect(long robotId,DefectInput d,String actor) {
        var r=lockRobot(robotId);
        if("RELEASED".equals(r.get("status"))) {
            db.update("robot",robotId,"status","BUILDING"); db.update("work_order",number(r,"order_id"),"status","OPEN"); advance(robotId);
            outbox("ROBOT_HOLD",Map.of("robotSn",r.get("sn"),"reason",d.description()));
        }
        long id=db.insert("defect","robot_id",robotId,"description",d.description(),"opened_by",actor); audit(actor,"DEFECT_OPEN",robotId,d); return Map.of("id",id);
    }
    record Resolution(@NotBlank @Size(max=1000) String resolution) {}
    @Transactional public Map<String,Object> closeDefect(long robotId,long defectId,Resolution input,String actor) {
        var r=lockRobot(robotId); editable(r); var d=db.find("defect","id",defectId,"robot_id",robotId);
        if(!"OPEN".equals(d.get("status"))) throw ApiError.conflict("缺陷已关闭");
        db.update("defect",defectId,"status","CLOSED","resolution",input.resolution(),"closed_by",actor,"closed_at",Instant.now().toString());
        advance(robotId); audit(actor,"DEFECT_CLOSE",robotId,Map.of("defectId",defectId,"resolution",input.resolution())); return Map.of("ok",true);
    }
    public List<String> blockers(Map<String,Object> r) {
        long id=number(r,"id"), bom=bomFor(r), version=number(r,"configuration_version"); List<String> problems=new ArrayList<>();
        for(var s:db.rows("bom_slot","bom_id",bom,"required",true)) if(db.count("assembly","robot_id",id,"position",s.get("position"),"removed_at",null)==0) problems.add("缺少必装件："+s.get("position"));
        if(db.count("config_record","robot_id",id,"kind","SOFTWARE")==0) problems.add("尚未记录软件版本");
        if(db.count("config_record","robot_id",id,"kind","CALIBRATION","configuration_version",version)==0) problems.add("当前配置尚未标定（装配、软件变更或返修后需重新标定）");
        if(db.count("defect","robot_id",id,"status","OPEN")>0) problems.add("仍有未关闭缺陷");
        for(var s:db.rows("test_spec","bom_id",bom,"required",true)) {
            var runs=newest(db.rows("test_run","robot_id",id,"spec_id",s.get("id"),"configuration_version",version));
            if(runs.isEmpty() || !Boolean.TRUE.equals(runs.getFirst().get("passed"))) problems.add("必测项未通过："+s.get("name"));
        }
        return problems;
    }
    record ReleaseInput(@NotBlank @Size(max=1000) String note) {}
    @Transactional public Map<String,Object> release(long robotId,ReleaseInput input,String actor) {
        var r=lockRobot(robotId); var order=db.one("work_order",number(r,"order_id"));
        if("RELEASED".equals(r.get("status"))) return Map.of("ok",true,"replayed",true);
        var problems=blockers(r); if(!problems.isEmpty()) throw ApiError.conflict(String.join("；",problems));
        long id=db.insert("release_record","robot_id",robotId,"configuration_version",r.get("configuration_version"),"approved_by",actor,"note",input.note()); db.update("robot",robotId,"status","RELEASED");
        if(db.count("robot","order_id",r.get("order_id"),"status","RELEASED")==number(order,"quantity")) db.update("work_order",number(order,"id"),"status","CLOSED");
        outbox("ROBOT_RELEASED",Map.of("robotSn",r.get("sn"),"orderNo",order.get("order_no"),"configurationVersion",r.get("configuration_version"),"releaseId",id)); audit(actor,"ROBOT_RELEASE",robotId,input); return Map.of("id",id,"ok",true);
    }
    public Map<String,Object> detail(long id) {
        var r=db.one("robot",id); var order=db.one("work_order",number(r,"order_id")); var bom=db.one("bom_version",number(order,"bom_id"));
        r.put("order_no",order.get("order_no")); r.put("bom_id",bom.get("id")); r.put("product_model",bom.get("product_model")); r.put("revision",bom.get("revision"));
        r.put("slots",db.rows("bom_slot","bom_id",bom.get("id"))); r.put("specs",db.rows("test_spec","bom_id",bom.get("id")));
        var assemblies=newest(db.rows("assembly","robot_id",id));
        for(var a:assemblies) { var c=db.one("component",number(a,"component_id")); a.put("component_sn",c.get("sn")); a.put("material_code",c.get("material_code")); a.put("hardware_revision",c.get("hardware_revision")); }
        r.put("assemblies",assemblies); r.put("configurations",newest(db.rows("config_record","robot_id",id)));
        var tests=newest(db.rows("test_run","robot_id",id));
        for(var t:tests) { var s=db.one("test_spec",number(t,"spec_id")); for(String field:List.of("name","unit","lower_limit","upper_limit")) t.put(field,s.get(field)); }
        r.put("tests",tests); r.put("defects",newest(db.rows("defect","robot_id",id))); r.put("releases",newest(db.rows("release_record","robot_id",id)));
        var attachments=newest(db.rows("attachment","robot_id",id)); attachments.forEach(file->{ file.remove("file"); file.remove("file_token"); });
        r.put("attachments",attachments); r.put("blockers",blockers(r)); return r;
    }
    public Map<String,Object> dashboard() {
        return Map.of("robots",db.count("robot"),"released",db.count("robot","status","RELEASED"),"open_defects",db.count("defect","status","OPEN"),"orders",db.count("work_order","status","OPEN"),"pending_events",db.count("erp_outbox","state","PENDING"),"recent",newest(db.rows("audit_log")).stream().limit(8).toList());
    }
    public Map<String,Object> auditPage(int page) {
        if(page<1 || page>1000000) throw ApiError.bad("页码无效");
        var rows=newest(db.rows("audit_log")); return Map.of("total",rows.size(),"items",rows.stream().skip((long)(page-1)*50).limit(50).toList());
    }
    public List<Map<String,Object>> events() { return newest(db.rows("erp_outbox")); }
    @Transactional public Map<String,Object> acknowledge(long id,String documentNo,String actor) {
        var event=db.one("erp_outbox",id);
        if("ACKNOWLEDGED".equals(event.get("state"))) { if(!documentNo.equals(event.get("external_document_no"))) throw ApiError.conflict("已回执记录不能覆盖为其他单据"); return Map.of("ok",true); }
        db.update("erp_outbox",id,"state","ACKNOWLEDGED","external_document_no",documentNo,"acknowledged_at",Instant.now().toString()); audit(actor,"ERP_MANUAL_ACK",id,Map.of("documentNo",documentNo)); return Map.of("ok",true);
    }
}
