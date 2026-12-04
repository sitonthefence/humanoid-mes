package com.robot.mes;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import java.util.List;
import org.junit.jupiter.api.Test;

class MesBomOptionalStandardsTest {
    @Test
    void allowsBomWithoutTestOrInspectionStandards() {
        var bom = new MesService.Bom("BOM-1", "Robot-1", "A.1",
            List.of(new MesService.Slot("CTRL", "CTRL-MAIN", true)),
            List.of(), List.of(), List.of());

        try (var factory = Validation.buildDefaultValidatorFactory()) {
            assertTrue(factory.getValidator().validate(bom).isEmpty());
        }
    }

    @Test
    void allowsOmittingSoftwareDefinitions() {
        var db = mock(MySqlStore.class);
        var materials = mock(FeishuMaterialService.class);
        when(materials.lookup("CTRL-MAIN"))
            .thenReturn(new FeishuMaterialService.Material("CTRL-MAIN", "Controller", "Model-X"));
        var service = new MesService(db, new ObjectMapper(), materials);
        var bom = new MesService.Bom("BOM-1", "Robot-1", "A.1",
            List.of(new MesService.Slot("CTRL", "CTRL-MAIN", true)),
            List.of(), null, List.of());

        assertTrue(service.createBom(bom, "operator").containsKey("id"));
        verify(db, never()).insert(eq("software_spec"), any(Object[].class));
    }
}
