package com.ledgerflow.auth;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "ledgerflow.auth.cleanup-enabled", havingValue = "true")
class RefreshSessionCleanup {
    private final JdbcClient jdbc;
    private final MeterRegistry meters;

    RefreshSessionCleanup(JdbcClient jdbc, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.meters = meters;
    }

    @Scheduled(initialDelayString = "${ledgerflow.auth.cleanup-delay:PT5M}",
            fixedDelayString = "${ledgerflow.auth.cleanup-delay:PT5M}")
    void purgeExpired() {
        int deleted = jdbc.sql("""
                DELETE FROM public.refresh_session_families
                WHERE id IN (
                    SELECT id FROM public.refresh_session_families
                    WHERE expires_at <= statement_timestamp()
                    ORDER BY expires_at
                    LIMIT 1000 FOR UPDATE SKIP LOCKED
                )
                """).update();
        meters.counter("ledgerflow.auth.expired_families_removed").increment(deleted);
    }
}
