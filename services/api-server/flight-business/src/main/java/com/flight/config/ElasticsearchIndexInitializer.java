package com.flight.config;

import com.flight.es.FlightDocument;
import com.flight.es.FlightSearchRepository;
import com.flight.service.FlightSearchSyncService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.IndexOperations;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class ElasticsearchIndexInitializer {

    @Autowired(required = false)
    private ElasticsearchOperations elasticsearchOperations;

    @Autowired(required = false)
    private FlightSearchRepository searchRepository;

    @Autowired
    private FlightSearchSyncService syncService;

    /**
     * 应用启动完成后异步初始化 ES 索引并全量同步已有航班。
     * 使用 {@code @Async} 在 eventExecutor 线程池执行，避免 94k 航班索引
     * （约 2 分钟）阻塞 Tomcat 请求处理。索引创建（毫秒级）和全量同步
     * 一并在后台完成。
     */
    @Async("eventExecutor")
    @EventListener(ApplicationReadyEvent.class)
    public void initializeIndex() {
        if (elasticsearchOperations == null || searchRepository == null) {
            log.warn("Elasticsearch not available, skipping index initialization");
            return;
        }
        try {
            IndexOperations indexOps = elasticsearchOperations.indexOps(FlightDocument.class);
            if (!indexOps.exists()) {
                log.info("Creating Elasticsearch index 'flights' with mappings...");
                indexOps.create();
                indexOps.putMapping(indexOps.createMapping(FlightDocument.class));
                log.info("Elasticsearch index 'flights' created successfully");
            } else {
                log.info("Elasticsearch index 'flights' already exists");
            }
        } catch (Exception e) {
            log.warn("Failed to initialize ES index: {}", e.getMessage());
            return;
        }
        log.info("Starting initial ES sync (async, eventExecutor)...");
        try {
            syncService.fullSync();
            log.info("Initial ES sync completed");
        } catch (Exception e) {
            log.warn("Failed to sync ES index: {}", e.getMessage());
        }
    }
}
