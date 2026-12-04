package com.robot.mes;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

@Component
@ConditionalOnProperty(prefix = "feishu.sync", name = "enabled", havingValue = "true")
public class FeishuMaterialSyncJob implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(FeishuMaterialSyncJob.class);
    private final FeishuMaterialService materials;

    public FeishuMaterialSyncJob(FeishuMaterialService materials) {
        this.materials = materials;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            materials.sync();
        } catch (FeishuIntegrationException | RestClientException e) {
            log.error("飞书首次物料同步失败，应用继续启动；后续将按配置间隔重试", e);
        }
    }

    @Scheduled(fixedDelayString = "${feishu.sync.interval-ms:900000}",
        initialDelayString = "${feishu.sync.interval-ms:900000}")
    public void syncPeriodically() {
        materials.sync();
    }
}
