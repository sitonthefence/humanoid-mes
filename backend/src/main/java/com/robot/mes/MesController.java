package com.robot.mes;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api")
public class MesController {
    private final MesService s;
    private final MySqlStore db;
    private final FeishuMaterialService materials;
    public MesController(MesService s,MySqlStore db,FeishuMaterialService materials) { this.s=s; this.db=db; this.materials=materials; }
    @GetMapping("/dashboard") public Object dashboard() { return s.dashboard(); }
    @GetMapping("/boms") public Object boms() { return s.boms(); }
    @GetMapping("/materials/suggestions") public Object materialSuggestions(@RequestParam(defaultValue="") String q) { return materials.suggestions(q); }
    @GetMapping("/materials/{materialCode}") public Object material(@PathVariable String materialCode) { return materials.lookup(materialCode); }
    @PostMapping("/materials/sync") @PreAuthorize("hasRole('ADMIN')")
    public Object syncMaterials() { return Map.of("synced",materials.sync()); }
    @PostMapping("/boms") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER')")
    public Object bom(@Valid @RequestBody MesService.Bom b,Authentication a) { return s.createBom(b,a.getName()); }
    @PutMapping("/boms/{id}") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER')")
    public Object updateBom(@PathVariable long id,@Valid @RequestBody MesService.Bom b,Authentication a) { return s.updateDraftBom(id,b,a.getName()); }
    record CopyRevision(@NotBlank @Size(max=40) String revision) {}
    @PostMapping("/boms/{id}/revisions") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER')")
    public Object copyBom(@PathVariable long id,@Valid @RequestBody CopyRevision input,Authentication a) { return s.copyBomToDraft(id,input.revision(),a.getName()); }
    @PostMapping("/boms/{id}/publish") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER')")
    public Object publish(@PathVariable long id,Authentication a) { return s.publishBom(id,a.getName()); }
    @GetMapping("/orders") public Object orders() { return s.orders(); }
    @PostMapping("/orders") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER')")
    public Object order(@Valid @RequestBody MesService.Order input,Authentication a) { return s.createOrder(input,a.getName()); }
    @GetMapping("/orders/{id}/serial-numbers") public Object orderSerialNumbers(@PathVariable long id) { return s.orderSerialNumbers(id); }
    @PostMapping("/orders/{id}/pause") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER')")
    public Object pauseOrder(@PathVariable long id,Authentication a) { return s.pauseOrder(id,a.getName()); }
    @PostMapping("/orders/{id}/resume") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER')")
    public Object resumeOrder(@PathVariable long id,Authentication a) { return s.resumeOrder(id,a.getName()); }
    @GetMapping("/repair-orders") public Object repairOrders() { return s.repairOrders(); }
    @PostMapping("/repair-orders") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER','OPERATOR')")
    public Object repairOrder(@Valid @RequestBody MesService.RepairOrderInput input,Authentication a) { return s.createRepairOrder(input,a.getName()); }
    @PostMapping("/repair-orders/{id}/pause") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER','OPERATOR')")
    public Object pauseRepairOrder(@PathVariable long id,Authentication a) { return s.pauseRepairOrder(id,a.getName()); }
    @PostMapping("/repair-orders/{id}/resume") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER','OPERATOR')")
    public Object resumeRepairOrder(@PathVariable long id,Authentication a) { return s.resumeRepairOrder(id,a.getName()); }
    @PostMapping("/repair-orders/{id}/close") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER','OPERATOR')")
    public Object closeRepairOrder(@PathVariable long id,@Valid @RequestBody MesService.Resolution input,Authentication a) { return s.closeRepairOrder(id,input,a.getName()); }
    @GetMapping("/defects") public Object defects() { return s.defects(); }
    @GetMapping("/robots") public Object robots() { return s.robots(); }
    @PostMapping("/robots") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER','OPERATOR')")
    public Object robot(@Valid @RequestBody MesService.Unit input,Authentication a) { return s.createRobot(input,a.getName()); }
    @PostMapping("/robots/batch") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER','OPERATOR')")
    public Object robotBatch(@Valid @RequestBody MesService.RobotBatch input,Authentication a) { return s.createRobotBatch(input,a.getName()); }
    @GetMapping("/robots/{id}") public Object robotDetail(@PathVariable long id) { return s.detail(id); }
    @GetMapping("/robots/{id}/report") public ResponseEntity<byte[]> report(@PathVariable long id) {
        var robot=s.detail(id);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
            .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename("robot-"+id+"-report.json").build().toString())
            .body(s.encode(robot).getBytes(StandardCharsets.UTF_8));
    }
    @GetMapping("/components") public Object components() { return s.components(); }
    @PostMapping("/components") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER','OPERATOR')")
    public Object component(@Valid @RequestBody MesService.Component input,Authentication a) { return s.createComponent(input,a.getName()); }
    @PostMapping("/component-receipts") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER','OPERATOR')")
    public Object componentReceipt(@Valid @RequestBody MesService.ComponentReceipt input,Authentication a) { return s.receiveComponents(input,a.getName()); }
    @PostMapping("/components/{id}/clear") @PreAuthorize("hasAnyRole('ADMIN','OPERATOR')")
    public Object clear(@PathVariable long id,@Valid @RequestBody MesService.Reason input,Authentication a) { return s.clearComponent(id,input,a.getName()); }
    @PostMapping("/robots/{id}/assemblies") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER','OPERATOR')")
    public Object bind(@PathVariable long id,@Valid @RequestBody MesService.Bind input,Authentication a) { return s.bind(id,input,a.getName()); }
    @PostMapping("/robots/{id}/assemblies/{assemblyId}/remove") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER','OPERATOR')")
    public Object remove(@PathVariable long id,@PathVariable long assemblyId,@Valid @RequestBody MesService.Reason input,Authentication a) { return s.unbind(id,assemblyId,input,a.getName()); }
    @PostMapping("/robots/{id}/configurations") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER')")
    public Object config(@PathVariable long id,@Valid @RequestBody MesService.Configuration input,Authentication a) { return s.configuration(id,input,a.getName()); }
    @PostMapping("/robots/{id}/inspections") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER','OPERATOR')")
    public Object inspect(@PathVariable long id,@Valid @RequestBody MesService.InspectionResult input,Authentication a) { return s.inspect(id,input,a.getName()); }
    @PostMapping("/robots/{id}/tests") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER','OPERATOR')")
    public Object test(@PathVariable long id,@Valid @RequestBody MesService.Measurement input,Authentication a) { return s.test(id,input,a.getName()); }
    @PostMapping("/robots/{id}/defects") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER','OPERATOR')")
    public Object defect(@PathVariable long id,@Valid @RequestBody MesService.DefectInput input,Authentication a) { return s.defect(id,input,a.getName()); }
    @PostMapping("/robots/{id}/defects/{defectId}/close") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER','OPERATOR')")
    public Object close(@PathVariable long id,@PathVariable long defectId,@Valid @RequestBody MesService.Resolution input,Authentication a) { return s.closeDefect(id,defectId,input,a.getName()); }
    @PostMapping("/robots/{id}/release") @PreAuthorize("hasAnyRole('ADMIN','OPERATOR')")
    public Object release(@PathVariable long id,@Valid @RequestBody MesService.ReleaseInput input,Authentication a) { return s.release(id,input,a.getName()); }
    @PostMapping("/robots/{id}/force-release") @PreAuthorize("hasRole('ADMIN')")
    public Object forceRelease(@PathVariable long id,@Valid @RequestBody MesService.ForceReleaseInput input,Authentication a) { return s.forceRelease(id,input,a.getName()); }
    @PostMapping("/robots/{id}/attachments") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER','OPERATOR')") @Transactional
    public Object upload(@PathVariable long id,@RequestParam("file") MultipartFile file,Authentication a) throws Exception {
        var robot=s.lockRobot(id); s.editable(robot);
        if(file.isEmpty() || file.getSize()>10*1024*1024) throw ApiError.bad("文件不能为空，且不能超过 10MB");
        String filename=Optional.ofNullable(file.getOriginalFilename()).orElse("attachment.bin").replace('\\','/');
        filename=filename.substring(filename.lastIndexOf('/')+1).replaceAll("[\\p{Cntrl}]", "_");
        if(filename.isBlank() || filename.length()>200) throw ApiError.bad("文件名为空或超过200字符");
        byte[] data=file.getBytes();
        String sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        String type=Optional.ofNullable(file.getContentType()).orElse("application/octet-stream");
        if(type.length()>120) type="application/octet-stream";
        long attachment=db.insert("attachment","robot_id",id,"filename",filename,"content_type",type,"byte_size",(long)data.length,"sha256",sha,
            "file",data,"uploaded_by",a.getName());
        s.audit(a.getName(),"ATTACHMENT_UPLOAD",id,Map.of("id",attachment,"filename",filename,"sha256",sha));
        return Map.of("id",attachment,"sha256",sha);
    }
    @GetMapping("/attachments/{id}") @Transactional(readOnly=true)
    public ResponseEntity<byte[]> download(@PathVariable long id) {
        var file=db.one("attachment",id);
        byte[] payload=(byte[])file.get("file");
        if(payload==null) throw new ApiError(HttpStatus.NOT_FOUND,"附件内容不存在");
        try {
            String sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
            if(payload.length!=((Number)file.get("byte_size")).longValue() || !sha.equals(file.get("sha256")))
                throw new ApiError(HttpStatus.INTERNAL_SERVER_ERROR,"附件校验失败，请联系管理员");
        } catch(java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
            .header("X-Content-Type-Options","nosniff")
            .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename((String)file.get("filename"),StandardCharsets.UTF_8).build().toString())
            .body(payload);
    }
    @GetMapping("/audit") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER','OPERATOR')")
    public Object audit(@RequestParam(defaultValue="1") int page) {
        return s.auditPage(page);
    }
    @GetMapping("/erp-events") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER')")
    public Object events() { return s.events(); }
    record Acknowledgement(@NotBlank @Size(max=100) String documentNo) {}
    @PostMapping("/erp-events/{id}/ack") @PreAuthorize("hasAnyRole('ADMIN','ENGINEER')") @Transactional
    public Object acknowledge(@PathVariable long id,@Valid @RequestBody Acknowledgement input,Authentication a) {
        return s.acknowledge(id,input.documentNo(),a.getName());
    }
}
