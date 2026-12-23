package com.tomato.live.dispatch;

import com.tomato.live.db.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class DispatchWorker {
    private static final Logger log=LoggerFactory.getLogger(DispatchWorker.class);
    private final DispatchService service;
    private final Db db;
    public DispatchWorker(DispatchService service,Db db) {this.service=service;this.db=db;}
    @Scheduled(fixedDelayString="${tomato.worker-interval-ms:200}")
    public void drain() {
        try {
            // Work happens asynchronously, never inside READY/status HTTP handling.
            for(int i=0;i<128&&service.processOne();i++) { }
        } catch(Exception ex) { log.error("Dispatch failed; durable job will be retried",ex); }
    }
    @Scheduled(fixedDelay=10000,initialDelay=10000)
    public void prune() {
        try {
            db.update("DELETE FROM order_events WHERE id IN (SELECT id FROM order_events WHERE created_at<? ORDER BY id LIMIT 5000)",Db.now()-3600);
        } catch(Exception ex) { log.warn("Event retention cleanup failed",ex); }
    }
}
