package com.selva.authportal.repository;

import com.selva.authportal.model.EmailBatch;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
public interface EmailBatchRepository extends JpaRepository<EmailBatch, Long> {

    List<EmailBatch> findTop200ByOrderByCreatedAtDesc();

    List<EmailBatch> findTop200ByCreatedByOrderByCreatedAtDesc(String createdBy);

    interface Totals {
        long getSentToday();
        long getSent();
        long getFailed();
        long getPending();
    }

    /** Counts of single emails; a null sender means everyone. */
    @Query("""
            SELECT COALESCE(SUM(CASE WHEN r.status = 'SENT' AND r.sentAt >= :since THEN 1 ELSE 0 END), 0) AS sentToday,
                   COALESCE(SUM(CASE WHEN r.status = 'SENT' THEN 1 ELSE 0 END), 0) AS sent,
                   COALESCE(SUM(CASE WHEN r.status = 'FAILED' THEN 1 ELSE 0 END), 0) AS failed,
                   COALESCE(SUM(CASE WHEN r.status NOT IN ('SENT', 'FAILED') THEN 1 ELSE 0 END), 0) AS pending
            FROM EmailBatchRecipient r JOIN r.batch b WHERE (:sender IS NULL OR b.createdBy = :sender)
            """)
    Totals totals(@Param("sender") String sender, @Param("since") Instant since);
}
