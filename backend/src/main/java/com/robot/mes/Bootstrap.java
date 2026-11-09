package com.robot.mes;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
        if(!demo || db.count("bom_version","code","DEMO-H01")>0) return;
        long bom=((Number)s.createBom(new MesService.Bom("DEMO-H01","H01 试制样机（演示）","A.1",List.of(
            new MesService.Slot("左膝关节","JOINT-KNEE",true),new MesService.Slot("右膝关节","JOINT-KNEE",true),
            new MesService.Slot("主控制器","CTRL-MAIN",true)),List.of(
            new MesService.Spec("BUS-V","母线电压","V",new BigDecimal("42"),new BigDecimal("58"),true),
            new MesService.Spec("IDLE-A","空载电流","A",BigDecimal.ZERO,new BigDecimal("2"),true))),"system").get("id")).longValue();
        s.publishBom(bom,"system");
        long order=((Number)s.createOrder(new MesService.Order("DEMO-WO-001",bom,5),"system").get("id")).longValue();
        s.createRobot(new MesService.Unit("DEMO-R001",order),"system");
        s.createRobot(new MesService.Unit("DEMO-R002",order),"system");
        for(int i=1;i<=4;i++) s.createComponent(new MesService.Component("DEMO-J00"+i,"JOINT-KNEE","A.1"),"system");
        for(int i=1;i<=2;i++) s.createComponent(new MesService.Component("DEMO-C00"+i,"CTRL-MAIN","B.1"),"system");
    }
}
