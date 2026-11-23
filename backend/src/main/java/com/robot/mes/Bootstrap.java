package com.robot.mes;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class Bootstrap implements CommandLineRunner {
    final MesService s;
    final BitableStore db;
    final PasswordEncoder passwords;
    final String password;
    final boolean demo;
    public Bootstrap(MesService s, BitableStore db,PasswordEncoder passwords,@Value("${mes.admin-password}") String password,@Value("${mes.demo-data}") boolean demo) {
        this.s=s; this.db=db; this.passwords=passwords; this.password=password; this.demo=demo;
    }
    @Override @Transactional public void run(String... args) {
        if(password.length()<12 || password.getBytes(StandardCharsets.UTF_8).length>72) throw new IllegalArgumentException("ADMIN_INITIAL_PASSWORD 需要 12 字符以上且不超过72字节");
        if(db.count("app_user")==0)
            db.insert("app_user","username","admin","password_hash",passwords.encode(password),"display_name","系统管理员","role","ADMIN");
        migrateQualityRole();
        migrateBomChildActiveFlags();
        migrateOrderNumbers("work_order",OrderNumbers.PRODUCTION_PREFIX,List.of("WO-","DEMO-WO-"));
        migrateOrderNumbers("repair_order",OrderNumbers.REPAIR_PREFIX,List.of("RW-","WO-","DEMO-RW-","DEMO-WO-"));
        if(demo) seedDemoData();
    }

    private void migrateQualityRole() {
        if(db.count("audit_log","action","QUALITY_ROLE_MIGRATION")>0) return;
        int migrated=0;
        for(var user:db.rows("app_user","role","QUALITY")) {
            long id=((Number)user.get("id")).longValue();
            db.update("app_user",id,"role","OPERATOR");
            migrated++;
        }
        if(migrated>0)
            s.audit("system","QUALITY_ROLE_MIGRATION","app_user",Map.of("migrated",migrated,"to","OPERATOR"));
    }

    private void migrateOrderNumbers(String table,String prefix,List<String> oldPrefixes) {
        var rows=db.rows(table);
        var used=new HashSet<String>();
        BigInteger maximum=BigInteger.ZERO;
        for(var row:rows) {
            String orderNo=(String)row.get("order_no");
            used.add(orderNo);
            BigInteger sequence=orderSequence(orderNo,oldPrefixes);
            if(sequence!=null) maximum=maximum.max(sequence);
        }
        for(var row:rows) {
            String old=(String)row.get("order_no");
            BigInteger sequence=orderSequence(old,oldPrefixes);
            if(sequence==null) continue;
            String updated=OrderNumbers.format(prefix,sequence);
            if(old.equals(updated)) continue;
            // Keep existing canonical numbers; allocate a new number if legacy series overlap.
            while(!used.add(updated)) {
                maximum=maximum.add(BigInteger.ONE);
                updated=OrderNumbers.format(prefix,maximum);
            }
            long id=((Number)row.get("id")).longValue();
            db.update(table,id,"order_no",updated);
            s.audit("system","ORDER_NUMBER_MIGRATION",id,Map.of("table",table,"from",old,"to",updated));
        }
    }

    private BigInteger orderSequence(String orderNo,List<String> prefixes) {
        if(orderNo==null) return null;
        for(String prefix:prefixes) {
            BigInteger sequence=OrderNumbers.sequence(orderNo,prefix);
            if(sequence!=null) return sequence;
        }
        return null;
    }

    private void migrateBomChildActiveFlags() {
        if(db.count("audit_log","action","BOM_CHILD_ACTIVE_MIGRATION")>0) return;
        int slots=activateLegacyRows("bom_slot"), tests=activateLegacyRows("test_spec");
        db.insert("audit_log","actor","system","action","BOM_CHILD_ACTIVE_MIGRATION","entity","bom",
            "details","{\"slots\":"+slots+",\"tests\":"+tests+"}");
    }

    private int activateLegacyRows(String table) {
        int count=0;
        for(var row:db.rows(table)) if(!Boolean.TRUE.equals(row.get("active"))) {
            db.update(table,((Number)row.get("id")).longValue(),"active",true);
            count++;
        }
        return count;
    }

    @Transactional void seedDemoData() {
        long h01=ensureBom(new MesService.Bom("DEMO-H01","H01 试制样机（演示）","A.1",List.of(
            new MesService.Slot("左膝关节","JOINT-KNEE",true),new MesService.Slot("右膝关节","JOINT-KNEE",true),
            new MesService.Slot("主控制器","CTRL-MAIN",true)),List.of(
            new MesService.Spec("BUS-V","母线电压","V",new BigDecimal("42"),new BigDecimal("58"),true),
            new MesService.Spec("IDLE-A","空载电流","A",BigDecimal.ZERO,new BigDecimal("2"),true)),
            List.of(new MesService.Software("主控制器","运动控制软件")),
            List.of(new MesService.Inspection("VISUAL","外观与标识","无损伤、标识清晰"))));
        long h02=ensureBom(new MesService.Bom("DEMO-H02","H02 轮式巡检机器人（演示）","A.1",List.of(
            new MesService.Slot("左驱动轮","DRIVE-MOTOR",true),new MesService.Slot("右驱动轮","DRIVE-MOTOR",true),
            new MesService.Slot("主控制器","CTRL-MAIN",true),new MesService.Slot("激光雷达","SENSOR-LIDAR",true)),List.of(
            new MesService.Spec("BUS-V","母线电压","V",new BigDecimal("36"),new BigDecimal("60"),true),
            new MesService.Spec("BRAKE-DIST","制动距离","m",BigDecimal.ZERO,new BigDecimal("0.8"),true)),
            List.of(new MesService.Software("主控制器","底盘控制软件"),new MesService.Software("激光雷达","雷达驱动软件")),
            List.of(new MesService.Inspection("VISUAL","外观检查","无损伤、标识清晰"))));
        long h03=ensureBom(new MesService.Bom("DEMO-H03","H03 双足服务机器人（演示）","A.1",List.of(
            new MesService.Slot("左髋关节","JOINT-HIP",true),new MesService.Slot("右髋关节","JOINT-HIP",true),
            new MesService.Slot("左臂组件","ARM-MODULE",true),new MesService.Slot("运动控制器","CTRL-MOTION",true)),List.of(
            new MesService.Spec("HIP-TORQUE","髋关节扭矩","Nm",BigDecimal.ZERO,new BigDecimal("180"),true),
            new MesService.Spec("BATTERY-V","电池电压","V",new BigDecimal("42"),new BigDecimal("58"),true)),
            List.of(new MesService.Software("运动控制器","运动控制软件")),
            List.of(new MesService.Inspection("VISUAL","外观检查","无损伤、标识清晰"))));

        long wo01=ensureOrder("WO-00001",h01,5);
        long wo02=ensureOrder("WO-00002",h02,3);
        long wo03=ensureOrder("WO-00003",h03,2);
        ensureRobot("DEMO-R001",wo01); ensureRobot("DEMO-R002",wo01);
        ensureRobot("DEMO-H02-R001",wo02); ensureRobot("DEMO-H03-R001",wo03);

        for(int i=1;i<=4;i++) ensureComponent("DEMO-J00"+i,"JOINT-KNEE","A.1");
        ensureComponent("DEMO-J005","JOINT-KNEE","A.2","DEMO-REWORK-LOT-001");
        for(int i=1;i<=2;i++) ensureComponent("DEMO-C00"+i,"CTRL-MAIN","B.1");
        ensureComponent("DEMO-H02-DM-001","DRIVE-MOTOR","A.1");
        ensureComponent("DEMO-H02-DM-002","DRIVE-MOTOR","A.1");
        ensureComponent("DEMO-H02-CTRL-001","CTRL-MAIN","B.1");
        ensureComponent("DEMO-H02-LIDAR-001","SENSOR-LIDAR","A.1");
        ensureComponent("DEMO-H03-HIP-001","JOINT-HIP","A.1");
        ensureComponent("DEMO-H03-HIP-002","JOINT-HIP","A.1");
        ensureComponent("DEMO-H03-ARM-001","ARM-MODULE","A.1");
        ensureComponent("DEMO-H03-CTRL-001","CTRL-MOTION","B.1");
        ensureDemoRepairHistory();
    }

    private long ensureBom(MesService.Bom definition) {
        var existing=db.rows("bom_version","code",definition.code(),"revision",definition.revision());
        long id;
        if(existing.isEmpty()) id=((Number)s.createBom(definition,"system").get("id")).longValue();
        else id=((Number)existing.getFirst().get("id")).longValue();
        var bom=db.one("bom_version",id);
        if(!"RELEASED".equals(bom.get("status"))) s.publishBom(id,"system");
        return id;
    }

    private long ensureOrder(String orderNo,long bomId,int quantity) {
        var existing=db.rows("work_order","order_no",orderNo);
        if(!existing.isEmpty()) return ((Number)existing.getFirst().get("id")).longValue();
        long id=db.insert("work_order","order_no",orderNo,"bom_id",bomId,"quantity",(long)quantity);
        s.audit("system","ORDER_CREATE",id,java.util.Map.of("orderNo",orderNo,"bomId",bomId,"quantity",quantity));
        return id;
    }

    private void ensureRobot(String sn,long orderId) {
        if(db.count("robot","sn",sn)==0) s.createRobot(new MesService.Unit(sn,orderId),"system");
    }

    private void ensureComponent(String sn,String materialCode,String hardwareRevision) {
        ensureComponent(sn,materialCode,hardwareRevision,"DEMO-"+materialCode);
    }

    private void ensureComponent(String sn,String materialCode,String hardwareRevision,String batchNo) {
        if(db.count("component","sn",sn)==0)
            s.createComponent(new MesService.Component(sn,materialCode,hardwareRevision,batchNo),"system");
    }

    private void ensureDemoRepairHistory() {
        long robotId=((Number)db.find("robot","sn","DEMO-R001").get("id")).longValue();
        String description="DEMO演示：左膝关节批次换件";
        if(db.count("repair_order","robot_id",robotId,"description",description)>0) return;
        long oldComponent=((Number)db.find("component","sn","DEMO-J001").get("id")).longValue();
        long replacement=((Number)db.find("component","sn","DEMO-J005").get("id")).longValue();
        s.bind(robotId,new MesService.Bind("左膝关节",oldComponent,null),"system");
        var created=s.createRepairOrder(new MesService.RepairOrderInput(null,robotId,null,description,
            List.of(new MesService.RepairPartInput("左膝关节",replacement))),"system");
        s.closeRepairOrder(((Number)created.get("id")).longValue(),
            new MesService.Resolution("演示：更换批次 DEMO-REWORK-LOT-001，完成复测前检查"),"system");
    }
}
