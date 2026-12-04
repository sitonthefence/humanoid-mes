package com.robot.mes;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true)
public class MesService {
    final MySqlStore db;
    final ObjectMapper json;
    final FeishuMaterialService materials;
    public MesService(MySqlStore db,ObjectMapper json,FeishuMaterialService materials) { this.db=db; this.json=json; this.materials=materials; }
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
    private void rejectManualOrderNo(String orderNo) {
        if(orderNo!=null && !orderNo.isBlank()) throw ApiError.bad("工单号由系统自动生成，请勿手动填写");
    }
    Map<String,Object> lockRobot(long id) {
        db.lock("robot",id);
        return db.one("robot",id);
    }
    void editable(Map<String,Object> robot) {
        if("RELEASED".equals(robot.get("status"))) throw ApiError.conflict("整机已放行；请先登记缺陷或申请重新作业");
    }
    long advance(long id) {
        long version=number(db.one("robot",id),"configuration_version")+1;
        db.update("robot",id,"configuration_version",version); return version;
    }
    long bomFor(Map<String,Object> robot) { return number(db.one("work_order",number(robot,"order_id")),"bom_id"); }
    record Slot(@NotBlank @Size(max=80) String position,@NotBlank @Size(max=80) String materialCode,boolean required,
        @Size(max=120) String materialName,@Size(max=1000) String materialSpec) {
        Slot(String position,String materialCode,boolean required) { this(position,materialCode,required,null,null); }
        Slot(String position,String materialCode,boolean required,String materialName) { this(position,materialCode,required,materialName,null); }
    }
    record Spec(@NotBlank @Size(max=60) String code,@NotBlank @Size(max=100) String name,
        @NotBlank @Size(max=30) String unit,@NotNull @Digits(integer=12,fraction=6) BigDecimal lowerLimit,
        @NotNull @Digits(integer=12,fraction=6) BigDecimal upperLimit,boolean required) {}
    record Software(@NotBlank @Size(max=80) String position,@NotBlank @Size(max=100) String name) {}
    record Inspection(@NotBlank @Size(max=60) String code,@NotBlank @Size(max=100) String name,
        @NotBlank @Size(max=1000) String standard) {}
    record Bom(@NotBlank @Size(max=60) String code,@NotBlank @Size(max=80) String productModel,
        @NotBlank @Size(max=40) String revision,@NotEmpty @Size(max=200) List<@Valid Slot> slots,
        @NotNull @Size(max=100) List<@Valid Spec> tests,
        @Size(max=200) List<@Valid Software> softwares,
        @NotNull @Size(max=100) List<@Valid Inspection> inspections,boolean calibrationRequired) {
        Bom(String code,String productModel,String revision,List<Slot> slots,List<Spec> tests,
            List<Software> softwares,List<Inspection> inspections) {
            this(code,productModel,revision,slots,tests,softwares,inspections,false);
        }
    }
    private Bom withCatalogMaterials(Bom bom) {
        var slots=bom.slots().stream().map(slot->{
            var material=materials.lookup(slot.materialCode());
            return new Slot(slot.position(),material.materialCode(),slot.required(),material.materialName(),material.specification());
        }).toList();
        var softwares=bom.softwares()==null?List.<Software>of():bom.softwares();
        return new Bom(bom.code(),bom.productModel(),bom.revision(),slots,bom.tests(),softwares,bom.inspections(),bom.calibrationRequired());
    }
    private void validateBom(Bom b) {
        if(b.slots().stream().map(Slot::position).distinct().count()!=b.slots().size() ||
            b.tests().stream().map(Spec::code).distinct().count()!=b.tests().size() ||
            b.softwares().stream().map(Software::position).distinct().count()!=b.softwares().size() ||
            b.inspections().stream().map(Inspection::code).distinct().count()!=b.inspections().size())
            throw ApiError.bad("装配位置、测试编码、软件部位和点检编码不能重复");
        for(var s:b.tests()) if(s.lowerLimit().compareTo(s.upperLimit())>0) throw ApiError.bad("测试下限不能大于上限");
        if(b.slots().stream().noneMatch(Slot::required))
            throw ApiError.bad("至少需要一个必装位置");
    }
    private List<Map<String,Object>> activeBomRows(String table,long bomId) {
        var rows=db.rows(table,"bom_id",bomId).stream().filter(row->!Boolean.FALSE.equals(row.get("active"))).toList();
        if("bom_slot".equals(table)) rows.forEach(row->{ if(optionalText((String)row.get("material_name"))==null) row.put("material_name",row.get("material_code")); });
        return rows;
    }
    @Transactional public Map<String,Object> createBom(Bom b,String actor) {
        b=withCatalogMaterials(b);
        validateBom(b);
        long id=db.insert("bom_version","code",b.code(),"product_model",b.productModel(),"revision",b.revision(),
            "calibration_required",b.calibrationRequired());
        for(var s:b.slots()) db.insert("bom_slot","bom_id",id,"position",s.position(),"material_name",s.materialName(),"material_spec",s.materialSpec(),"material_code",s.materialCode(),"required",s.required(),"active",true);
        for(var s:b.tests()) db.insert("test_spec","bom_id",id,"code",s.code(),"name",s.name(),"unit",s.unit(),"lower_limit",s.lowerLimit(),"upper_limit",s.upperLimit(),"required",s.required(),"active",true);
        for(var s:b.softwares()) db.insert("software_spec","bom_id",id,"position",s.position(),"name",s.name(),"active",true);
        for(var s:b.inspections()) db.insert("inspection_spec","bom_id",id,"code",s.code(),"name",s.name(),"standard",s.standard(),"active",true);
        // Full definitions live in the version tables; keep audit details compact.
        audit(actor,"BOM_CREATE",id,Map.of("code",b.code(),"revision",b.revision(),"slots",b.slots().size(),"tests",b.tests().size(),
            "softwares",b.softwares().size(),"inspections",b.inspections().size(),"calibrationRequired",b.calibrationRequired()));
        return Map.of("id",id);
    }
    @Transactional public Map<String,Object> updateDraftBom(long id,Bom b,String actor) {
        var current=db.one("bom_version",id);
        if(!"DRAFT".equals(current.get("status"))) throw ApiError.conflict("已发布工艺版本不可修改，请复制为新版本");
        if(!Objects.equals(current.get("code"),b.code()) || !Objects.equals(current.get("revision"),b.revision()))
            throw ApiError.bad("草稿编码和版本号不可修改");
        b=withCatalogMaterials(b);
        validateBom(b);
        db.update("bom_version",id,"product_model",b.productModel(),"calibration_required",b.calibrationRequired());
        var slots=db.rows("bom_slot","bom_id",id);
        Set<String> positions=new HashSet<>();
        for(var slot:b.slots()) positions.add(slot.position());
        for(var old:slots) if(!positions.contains(old.get("position")) && !Boolean.FALSE.equals(old.get("active")))
            db.update("bom_slot",number(old,"id"),"active",false);
        for(var slot:b.slots()) {
            var old=slots.stream().filter(row->Objects.equals(row.get("position"),slot.position())).findFirst();
            if(old.isPresent()) db.update("bom_slot",number(old.get(),"id"),"material_name",slot.materialName(),"material_spec",slot.materialSpec(),"material_code",slot.materialCode(),"required",slot.required(),"active",true);
            else db.insert("bom_slot","bom_id",id,"position",slot.position(),"material_name",slot.materialName(),"material_spec",slot.materialSpec(),"material_code",slot.materialCode(),"required",slot.required(),"active",true);
        }
        var specs=db.rows("test_spec","bom_id",id);
        Set<String> codes=new HashSet<>();
        for(var spec:b.tests()) codes.add(spec.code());
        for(var old:specs) if(!codes.contains(old.get("code")) && !Boolean.FALSE.equals(old.get("active")))
            db.update("test_spec",number(old,"id"),"active",false);
        for(var spec:b.tests()) {
            var old=specs.stream().filter(row->Objects.equals(row.get("code"),spec.code())).findFirst();
            if(old.isPresent()) db.update("test_spec",number(old.get(),"id"),"name",spec.name(),"unit",spec.unit(),"lower_limit",spec.lowerLimit(),"upper_limit",spec.upperLimit(),"required",spec.required(),"active",true);
            else db.insert("test_spec","bom_id",id,"code",spec.code(),"name",spec.name(),"unit",spec.unit(),"lower_limit",spec.lowerLimit(),"upper_limit",spec.upperLimit(),"required",spec.required(),"active",true);
        }
        syncBomChildren("software_spec",id,b.softwares().stream().map(s->Map.<String,Object>of("position",s.position(),"name",s.name())).toList(),"position");
        syncBomChildren("inspection_spec",id,b.inspections().stream().map(s->Map.<String,Object>of("code",s.code(),"name",s.name(),"standard",s.standard())).toList(),"code");
        audit(actor,"BOM_DRAFT_UPDATE",id,Map.of("revision",b.revision(),"slots",b.slots().size(),"tests",b.tests().size(),
            "softwares",b.softwares().size(),"inspections",b.inspections().size(),"calibrationRequired",b.calibrationRequired()));
        return Map.of("id",id);
    }
    private void syncBomChildren(String table,long bomId,List<Map<String,Object>> definitions,String key) {
        var existing=db.rows(table,"bom_id",bomId);
        Set<Object> keys=new HashSet<>();
        definitions.forEach(row->keys.add(row.get(key)));
        for(var old:existing) if(!keys.contains(old.get(key)) && !Boolean.FALSE.equals(old.get("active")))
            db.update(table,number(old,"id"),"active",false);
        for(var definition:definitions) {
            var old=existing.stream().filter(row->Objects.equals(row.get(key),definition.get(key))).findFirst();
            if(old.isPresent()) {
                var values=new ArrayList<Object>();
                definition.forEach((field,value)->{ values.add(field); values.add(value); });
                values.add("active"); values.add(true);
                db.update(table,number(old.get(),"id"),values.toArray());
            } else {
                var values=new ArrayList<Object>();
                values.add("bom_id"); values.add(bomId);
                definition.forEach((field,value)->{ values.add(field); values.add(value); });
                values.add("active"); values.add(true);
                db.insert(table,values.toArray());
            }
        }
    }
    @Transactional public Map<String,Object> copyBomToDraft(long id,String revision,String actor) {
        var source=db.one("bom_version",id);
        if(!"RELEASED".equals(source.get("status"))) throw ApiError.conflict("只能从已发布版本复制新草稿");
        var slots=activeBomRows("bom_slot",id).stream().map(row->new Slot((String)row.get("position"),(String)row.get("material_code"),Boolean.TRUE.equals(row.get("required")),(String)row.get("material_name"),(String)row.get("material_spec"))).toList();
        var specs=activeBomRows("test_spec",id).stream().map(row->new Spec((String)row.get("code"),(String)row.get("name"),(String)row.get("unit"),
            (BigDecimal)row.get("lower_limit"),(BigDecimal)row.get("upper_limit"),Boolean.TRUE.equals(row.get("required")))).toList();
        var softwares=activeBomRows("software_spec",id).stream().map(row->new Software((String)row.get("position"),(String)row.get("name"))).toList();
        var inspections=activeBomRows("inspection_spec",id).stream().map(row->new Inspection((String)row.get("code"),(String)row.get("name"),(String)row.get("standard"))).toList();
        var result=createBom(new Bom((String)source.get("code"),(String)source.get("product_model"),revision,slots,specs,softwares,inspections,
            Boolean.TRUE.equals(source.get("calibration_required"))),actor);
        audit(actor,"BOM_COPY",result.get("id"),Map.of("sourceBomId",id,"sourceRevision",source.get("revision"),"revision",revision));
        return result;
    }
    @Transactional public Map<String,Object> publishBom(long id,String actor) {
        var bom=db.one("bom_version",id);
        if("RELEASED".equals(bom.get("status"))) return Map.of("id",id,"replayed",true);
        db.update("bom_version",id,"status","RELEASED"); audit(actor,"BOM_RELEASE",id,Map.of("status","RELEASED")); return Map.of("id",id);
    }
    public List<Map<String,Object>> boms() {
        var rows=newest(db.rows("bom_version"));
        for(var r:rows) {
            long id=number(r,"id");
            r.put("slots",activeBomRows("bom_slot",id)); r.put("tests",activeBomRows("test_spec",id));
            r.put("softwares",activeBomRows("software_spec",id)); r.put("inspections",activeBomRows("inspection_spec",id));
        }
        return rows;
    }
    record Order(String orderNo,@Positive long bomId,@Min(1) @Max(10000) int quantity,
        @NotBlank String snMode,@Size(max=80) String snStart,@Size(max=10000) List<@NotBlank @Size(max=80) String> serialNumbers) {}
    record SerialPlan(List<String> serialNumbers,String start,String end) {}
    @Transactional public Map<String,Object> createOrder(Order o,String actor) {
        rejectManualOrderNo(o.orderNo());
        var bom=db.one("bom_version",o.bomId());
        if(!"RELEASED".equals(bom.get("status"))) throw ApiError.bad("工单只能使用已发布的 BOM");
        var plan=planSerialNumbers(o);
        String orderNo=nextWorkOrderNo();
        long id=db.insert("work_order","order_no",orderNo,"bom_id",o.bomId(),"quantity",(long)o.quantity(),
            "sn_mode",o.snMode(),"sn_start",plan.start(),"sn_end",plan.end());
        for(int i=0;i<plan.serialNumbers().size();i++)
            db.insert("work_order_sn","work_order_id",id,"ordinal",(long)i+1,"sn",plan.serialNumbers().get(i));
        var auditDetails=new LinkedHashMap<String,Object>();
        auditDetails.put("orderNo",orderNo); auditDetails.put("bomId",o.bomId()); auditDetails.put("quantity",o.quantity());
        auditDetails.put("snMode",o.snMode()); auditDetails.put("snStart",plan.start()); auditDetails.put("snEnd",plan.end());
        audit(actor,"ORDER_CREATE",id,auditDetails);
        var result=new LinkedHashMap<String,Object>();
        result.put("id",id); result.put("orderNo",orderNo); result.put("serialCount",plan.serialNumbers().size());
        result.put("snStart",plan.start()); result.put("snEnd",plan.end());
        return result;
    }
    private SerialPlan planSerialNumbers(Order order) {
        List<String> serialNumbers;
        String start=null, end=null;
        if("SEQUENCE".equals(order.snMode())) {
            if(order.snStart()==null || order.snStart().isBlank()) throw ApiError.bad("请输入连续 SN 的起始编号");
            if(order.serialNumbers()!=null && !order.serialNumbers().isEmpty()) throw ApiError.bad("连续生成模式不能同时提交手动 SN 清单");
            start=order.snStart().trim();
            var matcher=java.util.regex.Pattern.compile("^(.*?)([0-9]+)$").matcher(start);
            if(!matcher.matches()) throw ApiError.bad("起始 SN 必须以数字结尾，例如 s001");
            String prefix=matcher.group(1), digits=matcher.group(2);
            BigInteger first=new BigInteger(digits);
            serialNumbers=new ArrayList<>(order.quantity());
            for(int i=0;i<order.quantity();i++) {
                String suffix=first.add(BigInteger.valueOf(i)).toString();
                String serial=prefix+"0".repeat(Math.max(0,digits.length()-suffix.length()))+suffix;
                if(serial.length()>80) throw ApiError.bad("生成的 SN 超过80字符");
                serialNumbers.add(serial);
            }
            end=serialNumbers.getLast();
        } else if("MANUAL".equals(order.snMode())) {
            if(order.snStart()!=null && !order.snStart().isBlank()) throw ApiError.bad("手动填写模式请留空起始 SN");
            if(order.serialNumbers()==null || order.serialNumbers().size()!=order.quantity())
                throw ApiError.bad("手动填写的 SN 数量必须与工单计划数量一致");
            serialNumbers=order.serialNumbers().stream().map(String::trim).toList();
        } else throw ApiError.bad("SN 方式必须为连续生成或手动填写");

        Set<String> requested=new HashSet<>();
        for(String serial:serialNumbers)
            if(!requested.add(serial.toUpperCase(Locale.ROOT))) throw ApiError.bad("同一工单的 SN 不能重复");
        Set<String> existing=new HashSet<>();
        db.rows("robot").forEach(row->addSerialKey(existing,row.get("sn")));
        db.rows("work_order_sn").forEach(row->addSerialKey(existing,row.get("sn")));
        for(String serial:serialNumbers)
            if(existing.contains(serial.toUpperCase(Locale.ROOT))) throw ApiError.conflict("SN 已存在或已被其他工单预留："+serial);
        return new SerialPlan(List.copyOf(serialNumbers),start,end);
    }
    private void addSerialKey(Set<String> serials,Object value) {
        if(value instanceof String serial) serials.add(serial.toUpperCase(Locale.ROOT));
    }
    private String nextWorkOrderNo() { return nextOrderNo("work_order",OrderNumbers.PRODUCTION_PREFIX); }
    private String nextRepairOrderNo() { return nextOrderNo("repair_order",OrderNumbers.REPAIR_PREFIX); }
    private String nextOrderNo(String table,String prefix) {
        BigInteger maximum=BigInteger.ZERO;
        for(var row:db.rows(table)) {
            Object value=row.get("order_no");
            if(!(value instanceof String orderNo)) continue;
            BigInteger sequence=OrderNumbers.sequence(orderNo,prefix);
            if(sequence!=null) maximum=maximum.max(sequence);
        }
        return OrderNumbers.format(prefix,maximum.add(BigInteger.ONE));
    }
    public List<Map<String,Object>> orders() {
        var rows=newest(db.rows("work_order"));
        for(var row:rows) {
            var bom=db.one("bom_version",number(row,"bom_id")); row.put("product_model",bom.get("product_model")); row.put("revision",bom.get("revision"));
            row.put("built_quantity",db.count("robot","order_id",row.get("id"))); row.put("released_quantity",db.count("robot","order_id",row.get("id"),"status","RELEASED"));
            var serials=db.rows("work_order_sn","work_order_id",row.get("id"));
            row.put("serial_count",serials.size());
            row.put("serials_used",serials.stream().filter(serial->serial.get("robot_id")!=null).count());
        }
        return rows;
    }
    public List<Map<String,Object>> orderSerialNumbers(long id) {
        db.one("work_order",id);
        var rows=db.rows("work_order_sn","work_order_id",id);
        rows.forEach(row->row.put("assigned",row.get("robot_id")!=null));
        return rows;
    }
    record RepairPartInput(@NotBlank @Size(max=80) String position,@Positive long componentId) {}
    record RepairOrderInput(String orderNo,@Positive long robotId,@Positive Long defectId,
        @NotBlank @Size(max=1000) String description,@Size(max=50) List<@NotNull @Valid RepairPartInput> parts) {}
    @Transactional public Map<String,Object> createRepairOrder(RepairOrderInput input,String actor) {
        rejectManualOrderNo(input.orderNo());
        var robot=db.one("robot",input.robotId());
        var parts=input.parts()==null?List.<RepairPartInput>of():input.parts();
        if(parts.stream().map(RepairPartInput::position).distinct().count()!=parts.size() ||
            parts.stream().map(RepairPartInput::componentId).distinct().count()!=parts.size())
            throw ApiError.bad("返修换件的位置和组件不能重复");
        long bomId=bomFor(robot);
        for(var part:parts) {
            var slot=activeBomRows("bom_slot",bomId).stream()
                .filter(row->Objects.equals(row.get("position"),part.position())).findFirst().orElseThrow(ApiError::missing);
            for(var existingPart:db.rows("repair_part","robot_id",input.robotId(),"position",part.position())) {
                var existingOrder=db.one("repair_order",number(existingPart,"repair_order_id"));
                if("OPEN".equals(existingOrder.get("status"))||"PAUSED".equals(existingOrder.get("status")))
                    throw ApiError.conflict("该安装位置已有未完成返修换件");
            }
            var component=db.one("component",part.componentId());
            if(!"AVAILABLE".equals(component.get("state"))) throw ApiError.conflict("所选换件已被占用、安装或待检");
            if(!Objects.equals(slot.get("material_code"),component.get("material_code")))
                throw ApiError.bad("返修换件物料编码与整机安装位置不匹配");
            if(requiresSerial(component) && (component.get("sn")==null || String.valueOf(component.get("sn")).isBlank()))
                throw ApiError.conflict("核心零部件必须有 SN 才能用于返修换件");
            var oldAssemblies=db.rows("assembly","robot_id",input.robotId(),"position",part.position(),"removed_at",null);
            if(oldAssemblies.size()>1) throw ApiError.conflict("整机存在重复安装位置记录，请联系管理员核对");
        }
        if(input.defectId()!=null) {
            var defect=db.find("defect","id",input.defectId(),"robot_id",input.robotId());
            if(!"OPEN".equals(defect.get("status"))) throw ApiError.conflict("只能关联未关闭缺陷");
            if(db.count("repair_order","defect_id",input.defectId(),"status","OPEN")+
                db.count("repair_order","defect_id",input.defectId(),"status","PAUSED")>0)
                throw ApiError.conflict("该缺陷已有未完成的返修工单");
        }
        String orderNo=nextRepairOrderNo();
        long id=db.insert("repair_order","order_no",orderNo,"robot_id",input.robotId(),
            "defect_id",input.defectId(),"description",input.description(),"created_by",actor);
        for(var part:parts) {
            db.update("component",part.componentId(),"state","RESERVED");
            var oldAssemblies=db.rows("assembly","robot_id",input.robotId(),"position",part.position(),"removed_at",null);
            Object replacedId=oldAssemblies.isEmpty()?null:oldAssemblies.getFirst().get("component_id");
            db.insert("repair_part","repair_order_id",id,"robot_id",input.robotId(),"position",part.position(),
                "component_id",part.componentId(),"replaced_component_id",replacedId);
        }
        if("RELEASED".equals(robot.get("status"))) {
            db.update("robot",input.robotId(),"status","BUILDING");
            db.update("work_order",number(robot,"order_id"),"status","OPEN");
            advance(input.robotId());
            outbox("ROBOT_HOLD",Map.of("robotSn",robot.get("sn"),"reason",input.description()));
        }
        var auditDetails=new LinkedHashMap<String,Object>();
        auditDetails.put("orderNo",orderNo); auditDetails.put("robotId",input.robotId());
        auditDetails.put("defectId",input.defectId()); auditDetails.put("description",input.description()); auditDetails.put("parts",parts);
        audit(actor,"REPAIR_ORDER_CREATE",id,auditDetails);
        return Map.of("id",id,"orderNo",orderNo);
    }
    private void enrichRepairOrder(Map<String,Object> row) {
        var robot=db.one("robot",number(row,"robot_id"));
        var productionOrder=db.one("work_order",number(robot,"order_id"));
        row.put("robot_sn",robot.get("sn")); row.put("robot_status",robot.get("status"));
        row.put("production_order_no",productionOrder.get("order_no"));
        if(row.get("defect_id")!=null) row.put("defect_description",db.one("defect",number(row,"defect_id")).get("description"));
        var parts=db.rows("repair_part","repair_order_id",row.get("id"));
        var repairAssemblies=db.rows("assembly","repair_order_id",row.get("id"));
        for(var part:parts) {
            var component=db.one("component",number(part,"component_id"));
            part.put("sn",component.get("sn")); part.put("batch_no",component.get("batch_no"));
            part.put("material_code",component.get("material_code")); part.put("hardware_revision",component.get("hardware_revision"));
            part.put("state",component.get("state"));
            Object replacedId=part.get("replaced_component_id");
            if(replacedId==null) {
                part.put("replaced_sn",null); part.put("replaced_batch_no",null);
                part.put("replaced_material_code",null); part.put("replaced_hardware_revision",null);
            } else {
                var replaced=db.one("component",number(part,"replaced_component_id"));
                part.put("replaced_sn",replaced.get("sn")); part.put("replaced_batch_no",replaced.get("batch_no"));
                part.put("replaced_material_code",replaced.get("material_code"));
                part.put("replaced_hardware_revision",replaced.get("hardware_revision"));
            }
            var replacement=repairAssemblies.stream()
                .filter(assembly->number(assembly,"component_id")==number(part,"component_id"))
                .findFirst().orElse(null);
            part.put("replaced_at",replacement==null?null:replacement.get("installed_at"));
            part.put("replaced_by",replacement==null?null:replacement.get("installed_by"));
        }
        row.put("parts",parts);
    }
    public List<Map<String,Object>> repairOrders() {
        var rows=newest(db.rows("repair_order"));
        rows.forEach(this::enrichRepairOrder);
        return rows;
    }
    public List<Map<String,Object>> defects() {
        var rows=newest(db.rows("defect"));
        for(var row:rows) {
            var robot=db.one("robot",number(row,"robot_id"));
            row.put("robot_sn",robot.get("sn"));
        }
        return rows;
    }
    @Transactional public Map<String,Object> pauseRepairOrder(long id,String actor) {
        var order=db.one("repair_order",id);
        if(!"OPEN".equals(order.get("status"))) throw ApiError.conflict("只有进行中的返修工单可以暂停");
        db.update("repair_order",id,"status","PAUSED");
        audit(actor,"REPAIR_ORDER_PAUSE",id,Map.of("orderNo",order.get("order_no")));
        return Map.of("ok",true);
    }
    @Transactional public Map<String,Object> resumeRepairOrder(long id,String actor) {
        var order=db.one("repair_order",id);
        if(!"PAUSED".equals(order.get("status"))) throw ApiError.conflict("只有已暂停的返修工单可以恢复");
        db.update("repair_order",id,"status","OPEN");
        audit(actor,"REPAIR_ORDER_RESUME",id,Map.of("orderNo",order.get("order_no")));
        return Map.of("ok",true);
    }
    @Transactional public Map<String,Object> closeRepairOrder(long id,Resolution input,String actor) {
        var order=db.one("repair_order",id);
        if(!"OPEN".equals(order.get("status"))) throw ApiError.conflict("只有进行中的返修工单可以关闭");
        long robotId=number(order,"robot_id");
        var robot=lockRobot(robotId);
        editable(robot);
        for(var part:db.rows("repair_part","repair_order_id",id)) {
            var component=db.one("component",number(part,"component_id"));
            if(!"RESERVED".equals(component.get("state"))) throw ApiError.conflict("返修换件库存预留状态已变化，请联系管理员核对");
            var active=db.rows("assembly","robot_id",robotId,"position",part.get("position"),"removed_at",null);
            if(active.size()>1) throw ApiError.conflict("整机存在重复安装位置记录，请联系管理员核对");
            if(!active.isEmpty()) {
                var oldAssembly=active.getFirst();
                Object replacedId=part.get("replaced_component_id");
                if(replacedId!=null&&number(oldAssembly,"component_id")!=number(part,"replaced_component_id"))
                    throw ApiError.conflict("返修位置的原组件已变化，请重新核对换件履历");
                if(replacedId==null) db.update("repair_part",number(part,"id"),"replaced_component_id",oldAssembly.get("component_id"));
                db.update("assembly",number(oldAssembly,"id"),"removed_at",Instant.now().toString(),
                    "remove_reason","返修工单 "+order.get("order_no")+"：更换组件");
                db.update("component",number(oldAssembly,"component_id"),"state","QUARANTINE");
            } else if(part.get("replaced_component_id")!=null) throw ApiError.conflict("返修位置的原组件已拆除，请重新核对换件履历");
            db.update("component",number(component,"id"),"state","INSTALLED");
            db.insert("assembly","robot_id",robotId,"component_id",component.get("id"),"repair_order_id",id,
                "position",part.get("position"),"installed_by",actor);
        }
        db.update("repair_order",id,"status","CLOSED","resolution",input.resolution(),"closed_by",actor,"closed_at",Instant.now().toString());
        if(order.get("defect_id")!=null)
            closeDefect(robotId,number(order,"defect_id"),input,actor);
        else advance(robotId);
        audit(actor,"REPAIR_ORDER_CLOSE",id,Map.of("resolution",input.resolution()));
        return Map.of("ok",true);
    }
    @Transactional public Map<String,Object> pauseOrder(long id,String actor) {
        var order=db.one("work_order",id);
        if(!"OPEN".equals(order.get("status"))) throw ApiError.conflict("只有进行中的工单可以暂停");
        db.update("work_order",id,"status","PAUSED");
        audit(actor,"ORDER_PAUSE",id,Map.of("orderNo",order.get("order_no")));
        return Map.of("ok",true);
    }
    @Transactional public Map<String,Object> resumeOrder(long id,String actor) {
        var order=db.one("work_order",id);
        if(!"PAUSED".equals(order.get("status"))) throw ApiError.conflict("只有已暂停的工单可以恢复");
        db.update("work_order",id,"status","OPEN");
        audit(actor,"ORDER_RESUME",id,Map.of("orderNo",order.get("order_no")));
        return Map.of("ok",true);
    }
    record Unit(@Size(max=80) String sn,@Positive long orderId) {}
    record RobotBatch(@Positive long orderId,@Min(1) @Max(10000) int quantity,
        @Size(max=10000) List<@NotBlank @Size(max=80) String> serialNumbers) {}
    @Transactional public Map<String,Object> createRobotBatch(RobotBatch input,String actor) {
        List<String> requested=input.serialNumbers()==null?List.of():input.serialNumbers();
        if(!requested.isEmpty()&&requested.size()!=input.quantity())
            throw ApiError.bad("手动指定的 SN 数量必须与本次建档数量一致");

        db.lock("work_order",input.orderId());
        var order=db.one("work_order",input.orderId());
        int remaining=Math.toIntExact(number(order,"quantity")-db.count("robot","order_id",input.orderId()));
        if(input.quantity()>remaining)
            throw ApiError.conflict("本次数量超过工单剩余可建档数量："+Math.max(remaining,0));

        var planned=db.rows("work_order_sn","work_order_id",input.orderId());
        long availablePlanned=planned.stream().filter(row->row.get("robot_id")==null).count();
        if(requested.isEmpty()&&!planned.isEmpty()&&input.quantity()>availablePlanned)
            throw ApiError.conflict("工单剩余可分配 SN 数量不足");
        if(planned.isEmpty()&&requested.isEmpty())
            throw ApiError.bad("该历史工单没有预留 SN，请手动指定本次整机 SN");

        var created=new ArrayList<Map<String,Object>>(input.quantity());
        for(int i=0;i<input.quantity();i++) {
            String sn=requested.isEmpty()?null:requested.get(i);
            created.add(createRobot(new Unit(sn,input.orderId()),actor));
        }
        return Map.of("orderNo",order.get("order_no"),"created",created.size(),"robots",created);
    }
    @Transactional public Map<String,Object> createRobot(Unit u,String actor) {
        // Serialize allocations for one work order so concurrent requests cannot exceed quantity.
        db.lock("work_order",u.orderId());
        var order=db.one("work_order",u.orderId());
        if(!"OPEN".equals(order.get("status"))) throw ApiError.conflict("工单未处于进行中状态，无法新增整机");
        if(db.count("robot","order_id",u.orderId())>=number(order,"quantity")) throw ApiError.conflict("整机数量已达到工单计划数量");
        var planned=db.rows("work_order_sn","work_order_id",u.orderId());
        String requested=optionalText(u.sn()), sn;
        Map<String,Object> allocation=null;
        if(planned.isEmpty()) {
            if(requested==null) throw ApiError.conflict("该历史工单没有预先规划 SN，请手动填写整机 SN");
            sn=requested;
            if(serialIsReserved(sn)) throw ApiError.conflict("整机 SN 已存在或已被其他工单预留："+sn);
        } else {
            if(requested==null) allocation=planned.stream().filter(row->row.get("robot_id")==null).findFirst().orElse(null);
            else allocation=planned.stream().filter(row->requested.equalsIgnoreCase(String.valueOf(row.get("sn")))).findFirst().orElse(null);
            if(allocation==null) throw ApiError.conflict("该工单没有可分配的 SN");
            if(allocation.get("robot_id")!=null) throw ApiError.conflict("该 SN 已分配给其他整机");
            sn=String.valueOf(allocation.get("sn"));
            if(db.count("robot","sn",sn)>0) throw ApiError.conflict("整机 SN 已存在："+sn);
        }
        long id=db.insert("robot","sn",sn,"order_id",u.orderId());
        if(allocation!=null) db.update("work_order_sn",number(allocation,"id"),"robot_id",id);
        audit(actor,"ROBOT_CREATE",id,Map.of("sn",sn,"orderId",u.orderId()));
        return Map.of("id",id,"sn",sn);
    }
    private boolean serialIsReserved(String sn) {
        String key=sn.toUpperCase(Locale.ROOT);
        return db.rows("robot").stream().anyMatch(row->key.equals(String.valueOf(row.get("sn")).toUpperCase(Locale.ROOT))) ||
            db.rows("work_order_sn").stream().anyMatch(row->key.equals(String.valueOf(row.get("sn")).toUpperCase(Locale.ROOT)));
    }
    public List<Map<String,Object>> robots() {
        var rows=newest(db.rows("robot"));
        for(var row:rows) {
            var order=db.one("work_order",number(row,"order_id")); var bom=db.one("bom_version",number(order,"bom_id"));
            row.put("order_no",order.get("order_no")); row.put("product_model",bom.get("product_model")); row.put("revision",bom.get("revision"));
            row.put("slots",activeBomRows("bom_slot",number(bom,"id"))); row.put("open_defects",db.count("defect","robot_id",row.get("id"),"status","OPEN"));
        }
        return rows;
    }
    private boolean requiresSerial(Map<String,Object> component) {
        var materials=db.rows("component_material","material_code",component.get("material_code"));
        return materials.isEmpty()?component.get("sn")!=null:Boolean.TRUE.equals(materials.getFirst().get("requires_serial"));
    }
    public List<Map<String,Object>> components() {
        var rows=newest(db.rows("component"));
        rows.forEach(row->row.put("requires_serial",requiresSerial(row)));
        return rows;
    }
    private void ensureUniqueSerial(String sn) {
        if(sn!=null&&!sn.isBlank()&&db.count("component","sn",sn)>0) throw ApiError.conflict("组件 SN 已存在");
    }
    record Component(@NotBlank @Size(max=80) String sn,@NotBlank @Size(max=80) String materialCode,
        @Size(max=40) String hardwareRevision,@NotBlank @Size(max=80) String batchNo) {}
    @Transactional public Map<String,Object> createComponent(Component c,String actor) {
        ensureUniqueSerial(c.sn());
        String hardwareRevision=optionalText(c.hardwareRevision());
        long id=db.insert("component","sn",c.sn(),"batch_no",c.batchNo(),"material_code",c.materialCode(),"hardware_revision",hardwareRevision);
        audit(actor,"COMPONENT_CREATE",id,c); return Map.of("id",id);
    }
    record ComponentReceipt(@NotBlank @Size(max=80) String materialCode,@NotBlank @Size(max=80) String batchNo,
        @Size(max=40) String hardwareRevision,@Min(1) @Max(1000) int quantity,@NotNull Boolean requiresSerial,
        @Size(max=1000) List<@NotBlank @Size(max=80) String> serialNumbers) {}
    @Transactional public Map<String,Object> receiveComponents(ComponentReceipt receipt,String actor) {
        boolean serialized=receipt.requiresSerial();
        List<String> serials=receipt.serialNumbers()==null?List.of():receipt.serialNumbers();
        if(serialized&&serials.size()!=receipt.quantity())
            throw ApiError.bad("核心零部件必须为每件录入一个 SN");
        if(!serialized&&!serials.isEmpty()&&serials.size()!=receipt.quantity())
            throw ApiError.bad("非核心件如录入 SN，数量必须与入库数量一致");
        if(new HashSet<>(serials).size()!=serials.size()) throw ApiError.bad("同一入库批次的 SN 不能重复");
        var materials=db.rows("component_material","material_code",receipt.materialCode());
        if(materials.isEmpty()) db.insert("component_material","material_code",receipt.materialCode(),"requires_serial",serialized);
        else if(!Objects.equals(materials.getFirst().get("requires_serial"),serialized))
            throw ApiError.conflict("该物料编码的核心件属性已固定，不能在不同批次间变更");
        for(String sn:serials) ensureUniqueSerial(sn);
        String hardwareRevision=optionalText(receipt.hardwareRevision());
        for(int i=0;i<receipt.quantity();i++) {
            String sn=serials.isEmpty()?null:serials.get(i);
            db.insert("component","sn",sn,"batch_no",receipt.batchNo(),"material_code",receipt.materialCode(),
                "hardware_revision",hardwareRevision);
        }
        audit(actor,"COMPONENT_RECEIPT",receipt.materialCode(),Map.of("batchNo",receipt.batchNo(),"quantity",receipt.quantity(),
            "requiresSerial",serialized,"hardwareRevision",hardwareRevision==null?"":hardwareRevision));
        return Map.of("batchNo",receipt.batchNo(),"received",receipt.quantity());
    }
    private String optionalText(String value) {
        if(value==null) return null;
        String trimmed=value.trim();
        return trimmed.isEmpty()?null:trimmed;
    }
    record Bind(@NotBlank @Size(max=80) String position,Long componentId,@Size(max=80) String componentSn) {}
    @Transactional public Map<String,Object> bind(long robotId,Bind b,String actor) {
        if((b.componentId()==null)==(b.componentSn()==null)) throw ApiError.bad("必须且只能选择一个组件");
        if(b.componentId()!=null&&b.componentId()<=0) throw ApiError.bad("组件编号无效");
        var r=lockRobot(robotId); editable(r);
        var slot=activeBomRows("bom_slot",bomFor(r)).stream().filter(row->Objects.equals(row.get("position"),b.position())).findFirst().orElseThrow(ApiError::missing);
        var c=b.componentId()==null?db.find("component","sn",b.componentSn()):db.one("component",b.componentId());
        var active=db.rows("assembly","robot_id",robotId,"position",b.position(),"removed_at",null);
        if(!active.isEmpty() && number(active.getFirst(),"component_id")==number(c,"id")) return Map.of("id",active.getFirst().get("id"),"replayed",true);
        if(!active.isEmpty()) throw ApiError.conflict("该安装位置已有组件，请先拆除并记录原因");
        if(!"AVAILABLE".equals(c.get("state")) || db.count("assembly","component_id",c.get("id"),"removed_at",null)>0) throw ApiError.conflict("组件已安装、预留或处于待检状态");
        if(!slot.get("material_code").equals(c.get("material_code"))) throw ApiError.bad("组件物料编码与 BOM 安装位置不匹配");
        if(requiresSerial(c)&&(c.get("sn")==null||String.valueOf(c.get("sn")).isBlank())) throw ApiError.conflict("核心零部件缺少 SN，不能装配");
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
    record Configuration(@NotNull @Pattern(regexp="SOFTWARE|CALIBRATION") String kind,@Size(max=100) String name,
        @NotBlank @Size(max=10000) String value,Long softwareSpecId,boolean recalibrateOnChange) {}
    @Transactional public Map<String,Object> configuration(long robotId,Configuration c,String actor) {
        var r=lockRobot(robotId); editable(r);
        String name=c.name();
        Long softwareSpecId=null;
        if("SOFTWARE".equals(c.kind())) {
            if(c.softwareSpecId()==null) throw ApiError.bad("软件版本必须选择产品版本预设的软件部位");
            var spec=db.find("software_spec","id",c.softwareSpecId(),"bom_id",bomFor(r));
            if(Boolean.FALSE.equals(spec.get("active"))) throw ApiError.missing();
            softwareSpecId=c.softwareSpecId(); name=(String)spec.get("name");
        } else if(name==null || name.isBlank()) throw ApiError.bad("标定名称不能为空");
        long version=number(r,"configuration_version");
        long id=db.insert("config_record","robot_id",robotId,"kind",c.kind(),"name",name,"config_value",c.value(),
            "software_spec_id",softwareSpecId,"requires_recalibration","CALIBRATION".equals(c.kind())&&c.recalibrateOnChange(),
            "configuration_version",version,"actor",actor);
        audit(actor,"CONFIG_RECORD",robotId,Map.of("id",id,"kind",c.kind(),"name",name));
        return Map.of("id",id,"configuration_version",version);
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
        if(Boolean.FALSE.equals(s.get("active"))) throw ApiError.missing();
        boolean passed=m.measuredValue().compareTo((BigDecimal)s.get("lower_limit"))>=0 && m.measuredValue().compareTo((BigDecimal)s.get("upper_limit"))<=0;
        long id=db.insert("test_run","event_id",m.eventId(),"robot_id",robotId,"spec_id",m.specId(),"configuration_version",r.get("configuration_version"),"measured_value",m.measuredValue(),"passed",passed,"actor",actor);
        audit(actor,"TEST_RECORD",robotId,m); return db.one("test_run",id);
    }
    record InspectionResult(@Positive long specId,@NotNull Boolean passed,@Size(max=1000) String note) {}
    @Transactional public Map<String,Object> inspect(long robotId,InspectionResult result,String actor) {
        var r=lockRobot(robotId); editable(r);
        var spec=db.find("inspection_spec","id",result.specId(),"bom_id",bomFor(r));
        if(Boolean.FALSE.equals(spec.get("active"))) throw ApiError.missing();
        long id=db.insert("inspection_run","robot_id",robotId,"spec_id",result.specId(),
            "configuration_version",r.get("configuration_version"),"passed",result.passed(),
            "note",result.note()==null?"":result.note(),"actor",actor);
        audit(actor,"INSPECTION_RECORD",robotId,Map.of("id",id,"specId",result.specId(),"passed",result.passed()));
        return db.one("inspection_run",id);
    }
    record DefectInput(@NotBlank @Size(max=1000) String description) {}
    @Transactional public Map<String,Object> defect(long robotId,DefectInput d,String actor) {
        var r=lockRobot(robotId);
        if("RELEASED".equals(r.get("status"))) {
            db.update("robot",robotId,"status","BUILDING","force_released",false); db.update("work_order",number(r,"order_id"),"status","OPEN"); advance(robotId);
            outbox("ROBOT_HOLD",Map.of("robotSn",r.get("sn"),"reason",d.description()));
        }
        long id=db.insert("defect","robot_id",robotId,"description",d.description(),"opened_by",actor); audit(actor,"DEFECT_OPEN",robotId,d); return Map.of("id",id);
    }
    record Resolution(@NotBlank @Size(max=1000) String resolution) {}
    @Transactional public Map<String,Object> closeDefect(long robotId,long defectId,Resolution input,String actor) {
        var r=lockRobot(robotId); editable(r); var d=db.find("defect","id",defectId,"robot_id",robotId);
        if(!"OPEN".equals(d.get("status"))) throw ApiError.conflict("缺陷已关闭");
        if(db.count("repair_order","defect_id",defectId,"status","OPEN")+db.count("repair_order","defect_id",defectId,"status","PAUSED")>0)
            throw ApiError.conflict("缺陷关联了未完成返修工单，请通过返修工单完成并关闭");
        db.update("defect",defectId,"status","CLOSED","resolution",input.resolution(),"closed_by",actor,"closed_at",Instant.now().toString());
        advance(robotId); audit(actor,"DEFECT_CLOSE",robotId,Map.of("defectId",defectId,"resolution",input.resolution())); return Map.of("ok",true);
    }
    public List<String> blockers(Map<String,Object> r) {
        long id=number(r,"id"), bom=bomFor(r), version=number(r,"configuration_version"); List<String> problems=new ArrayList<>();
        for(var s:activeBomRows("bom_slot",bom)) if(Boolean.TRUE.equals(s.get("required")) && db.count("assembly","robot_id",id,"position",s.get("position"),"removed_at",null)==0) problems.add("缺少必装件："+s.get("position"));
        for(var s:activeBomRows("software_spec",bom))
            if(db.count("config_record","robot_id",id,"kind","SOFTWARE","software_spec_id",s.get("id"))==0)
                problems.add("尚未记录软件版本："+s.get("position")+" / "+s.get("name"));
        boolean calibrationRequired=Boolean.TRUE.equals(db.one("bom_version",bom).get("calibration_required"));
        var calibrations=newest(db.rows("config_record","robot_id",id,"kind","CALIBRATION"));
        if(calibrationRequired&&calibrations.isEmpty()) problems.add("尚未记录标定");
        if(!calibrations.isEmpty()) {
            var calibration=calibrations.getFirst();
            if(Boolean.TRUE.equals(calibration.get("requires_recalibration")) &&
                number(calibration,"configuration_version")!=version)
                problems.add("装配或返修后需要重新标定");
        }
        if(db.count("defect","robot_id",id,"status","OPEN")>0) problems.add("仍有未关闭缺陷");
        if(db.count("repair_order","robot_id",id,"status","OPEN")+db.count("repair_order","robot_id",id,"status","PAUSED")>0)
            problems.add("仍有未完成返修工单");
        for(var s:activeBomRows("test_spec",bom)) if(Boolean.TRUE.equals(s.get("required"))) {
            var runs=newest(db.rows("test_run","robot_id",id,"spec_id",s.get("id"),"configuration_version",version));
            if(runs.isEmpty() || !Boolean.TRUE.equals(runs.getFirst().get("passed"))) problems.add("必测项未通过："+s.get("name"));
        }
        var inspections=activeBomRows("inspection_spec",bom);
        for(var s:inspections) {
            var runs=newest(db.rows("inspection_run","robot_id",id,"spec_id",s.get("id"),"configuration_version",version));
            if(runs.isEmpty() || !Boolean.TRUE.equals(runs.getFirst().get("passed")))
                problems.add((runs.isEmpty()?"点检未完成：":"点检未通过：")+s.get("name"));
        }
        return problems;
    }
    record ReleaseInput(@NotBlank @Size(max=1000) String note) {}
    record ForceReleaseInput(@NotBlank @Size(max=1000) String reason) {}
    @Transactional public Map<String,Object> release(long robotId,ReleaseInput input,String actor) {
        var r=lockRobot(robotId); var order=db.one("work_order",number(r,"order_id"));
        if("RELEASED".equals(r.get("status"))) return Map.of("ok",true,"replayed",true);
        var problems=blockers(r); if(!problems.isEmpty()) throw ApiError.conflict(String.join("；",problems));
        long id=db.insert("release_record","robot_id",robotId,"configuration_version",r.get("configuration_version"),"approved_by",actor,"forced",false,"note",input.note()); db.update("robot",robotId,"status","RELEASED","force_released",false);
        if(db.count("robot","order_id",r.get("order_id"),"status","RELEASED")==number(order,"quantity")) db.update("work_order",number(order,"id"),"status","CLOSED");
        outbox("ROBOT_RELEASED",Map.of("robotSn",r.get("sn"),"orderNo",order.get("order_no"),"configurationVersion",r.get("configuration_version"),"releaseId",id)); audit(actor,"ROBOT_RELEASE",robotId,input); return Map.of("id",id,"ok",true);
    }
    @Transactional public Map<String,Object> forceRelease(long robotId,ForceReleaseInput input,String actor) {
        var r=lockRobot(robotId); var order=db.one("work_order",number(r,"order_id"));
        if("RELEASED".equals(r.get("status")))
            return Map.of("ok",true,"replayed",true,"forced",Boolean.TRUE.equals(r.get("force_released")));
        long id=db.insert("release_record","robot_id",robotId,"configuration_version",r.get("configuration_version"),"approved_by",actor,"forced",true,"note",input.reason());
        db.update("robot",robotId,"status","RELEASED","force_released",true);
        if(db.count("robot","order_id",r.get("order_id"),"status","RELEASED")==number(order,"quantity")) db.update("work_order",number(order,"id"),"status","CLOSED");
        outbox("ROBOT_FORCE_RELEASED",Map.of("robotSn",r.get("sn"),"orderNo",order.get("order_no"),"configurationVersion",r.get("configuration_version"),"releaseId",id));
        audit(actor,"ROBOT_FORCE_RELEASE",robotId,Map.of("reason",input.reason(),"releaseId",id));
        return Map.of("id",id,"ok",true,"forced",true);
    }
    public Map<String,Object> detail(long id) {
        var r=db.one("robot",id); var order=db.one("work_order",number(r,"order_id")); var bom=db.one("bom_version",number(order,"bom_id"));
        r.put("order_no",order.get("order_no")); r.put("bom_id",bom.get("id")); r.put("product_model",bom.get("product_model")); r.put("revision",bom.get("revision"));
        r.put("calibration_required",Boolean.TRUE.equals(bom.get("calibration_required")));
        r.put("slots",activeBomRows("bom_slot",number(bom,"id"))); r.put("specs",activeBomRows("test_spec",number(bom,"id")));
        r.put("software_specs",activeBomRows("software_spec",number(bom,"id")));
        r.put("inspection_specs",activeBomRows("inspection_spec",number(bom,"id")));
        var assemblies=newest(db.rows("assembly","robot_id",id));
        for(var a:assemblies) {
            var c=db.one("component",number(a,"component_id"));
            a.put("component_sn",c.get("sn")); a.put("batch_no",c.get("batch_no")); a.put("material_code",c.get("material_code"));
            a.put("hardware_revision",c.get("hardware_revision")); a.put("requires_serial",requiresSerial(c));
        }
        r.put("assemblies",assemblies); r.put("configurations",newest(db.rows("config_record","robot_id",id)));
        var tests=newest(db.rows("test_run","robot_id",id));
        for(var t:tests) { var s=db.one("test_spec",number(t,"spec_id")); for(String field:List.of("name","unit","lower_limit","upper_limit")) t.put(field,s.get(field)); }
        var inspections=newest(db.rows("inspection_run","robot_id",id));
        for(var check:inspections) {
            var spec=db.one("inspection_spec",number(check,"spec_id"));
            for(String field:List.of("code","name","standard")) check.put(field,spec.get(field));
        }
        r.put("tests",tests); r.put("inspections",inspections); r.put("defects",newest(db.rows("defect","robot_id",id))); r.put("releases",newest(db.rows("release_record","robot_id",id)));
        var repairOrders=newest(db.rows("repair_order","robot_id",id));
        repairOrders.forEach(this::enrichRepairOrder);
        r.put("repair_orders",repairOrders);
        var attachments=newest(db.rows("attachment","robot_id",id)); attachments.forEach(file->{ file.remove("file"); file.remove("file_token"); });
        r.put("attachments",attachments); r.put("blockers",blockers(r)); return r;
    }
    public Map<String,Object> dashboard() {
        long activeOrders=db.count("work_order","status","OPEN")+db.count("work_order","status","PAUSED");
        long activeRepairOrders=db.count("repair_order","status","OPEN")+db.count("repair_order","status","PAUSED");
        return Map.of("robots",db.count("robot"),"released",db.count("robot","status","RELEASED"),"open_defects",db.count("defect","status","OPEN"),"orders",activeOrders,"repair_orders",activeRepairOrders,"pending_events",db.count("erp_outbox","state","PENDING"),"recent",newest(db.rows("audit_log")).stream().limit(8).toList());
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
