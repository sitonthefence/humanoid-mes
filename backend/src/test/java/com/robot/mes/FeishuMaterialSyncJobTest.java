package com.robot.mes;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

class FeishuMaterialSyncJobTest {
    @Test
    void continuesStartupWhenInitialFeishuSyncFails() {
        FeishuMaterialService materials = mock(FeishuMaterialService.class);
        doThrow(new FeishuIntegrationException(org.springframework.http.HttpStatus.BAD_GATEWAY, "invalid row"))
            .when(materials).sync();

        var job = new FeishuMaterialSyncJob(materials);

        assertDoesNotThrow(() -> job.run(new DefaultApplicationArguments(new String[0])));
    }

    @Test
    void propagatesUnexpectedStartupFailures() {
        FeishuMaterialService materials = mock(FeishuMaterialService.class);
        doThrow(new IllegalStateException("database failure")).when(materials).sync();

        var job = new FeishuMaterialSyncJob(materials);

        assertThrows(IllegalStateException.class,
            () -> job.run(new DefaultApplicationArguments(new String[0])));
    }
}
