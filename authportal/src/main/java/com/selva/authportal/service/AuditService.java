package com.selva.authportal.service;

import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.RequestAttributes;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.web.RequestContextFilter;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Stores who did what and when. Details must stay free of passwords, tokens, email addresses,
 * file contents and feedback text.
 */
@Service
@RequiredArgsConstructor
public class AuditService {

    /** Marks a request whose change has been recorded. */
    public static final String RECORDED = AuditService.class.getName() + ".recorded";

    private final NamedParameterJdbcTemplate jdbc;

    /** Joins the caller's transaction, so an action that is rolled back leaves no "done" record. */
    @Transactional
    public void done(String action, String targetType, Object targetId, String details) {
        insert(action, targetType, targetId, "DONE", details);
    }

    /** Kept even when the caller's transaction is rolled back. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void failed(String action, String targetType, Object targetId, String details) {
        insert(action, targetType, targetId, "FAILED", details);
    }

    private void insert(String action, String targetType, Object targetId, String outcome, String details) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        var actor = authentication != null && authentication.getPrincipal() instanceof CustomUserDetails user
                ? user.getUser() : null;
        jdbc.update("""
                INSERT INTO audit_events(created_ms, actor_id, actor_role, action, target_type, target_id, outcome,
                    details, request_id)
                VALUES (:now, :actor, :role, :action, :type, :target, :outcome, :details, :request)
                """, new MapSqlParameterSource()
                .addValue("now", System.currentTimeMillis())
                .addValue("actor", actor == null ? null : actor.getId())
                .addValue("role", actor == null ? "SYSTEM" : actor.getRole().name())
                .addValue("action", limit(action, 60))
                .addValue("type", limit(targetType, 40))
                .addValue("target", targetId == null ? null : limit(targetId.toString(), 80))
                .addValue("outcome", outcome)
                .addValue("details", details == null ? null : limit(details, 500))
                .addValue("request", MDC.get(RequestContextFilter.REQUEST_ID)));
        var request = RequestContextHolder.getRequestAttributes();
        if (request != null) request.setAttribute(RECORDED, true, RequestAttributes.SCOPE_REQUEST);
    }

    public record Page(List<Map<String, Object>> items, long totalItems) {}

    /** What the administrators choose on the audit page. Empty values do not filter. Dates are whole days in Indian time, both included. */
    public record Filter(String action, String module, String role, Long actorId, String actor, String outcome,
                         LocalDate from, LocalDate to, String search, Boolean oldestFirst) {}

    /** Groups the records for people; derived, so that it also covers records written before the page existed. */
    private static final String MODULE = """
            CASE WHEN e.action LIKE 'AI%' OR e.action LIKE '%DRAFT%' OR e.target_type = 'LabEvaluation' THEN 'AI_EVALUATION'
                 WHEN e.action LIKE '%FEEDBACK%' THEN 'FEEDBACK'
                 WHEN e.action LIKE '%EMAIL%' OR e.target_type LIKE 'EMAIL%' THEN 'EMAIL'
                 WHEN e.action = 'LAB_REVIEW_SAVED' OR e.action = 'REVIEW' OR e.target_type IN ('EVALUATION', 'EVALUATIONS', 'TeacherEvaluation') THEN 'MARKS'
                 WHEN e.action LIKE '%SUBMISSION%' OR e.target_type IN ('HANDIN', 'SUBMISSION') THEN 'SUBMISSIONS'
                 WHEN e.action LIKE '%USER%' OR e.target_type IN ('USER', 'Admin', 'Profile') THEN 'ACCOUNTS'
                 ELSE 'LABS' END""";
    private static final List<String> MODULES = List.of("ACCOUNTS", "SUBMISSIONS", "MARKS", "FEEDBACK", "AI_EVALUATION", "EMAIL", "LABS");
    private static final List<String> ROLES = List.of("ADMIN", "TEACHER", "STUDENT", "SYSTEM");
    private static final List<String> OUTCOMES = List.of("DONE", "FAILED");
    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w.-]+");

    /** The choices of the page. */
    @Transactional(readOnly = true)
    public Map<String, Object> options() {
        return Map.of("actions", jdbc.queryForList("SELECT DISTINCT action FROM audit_events ORDER BY action", Map.of(), String.class),
                "modules", MODULES, "roles", ROLES, "outcomes", OUTCOMES);
    }

    /** The search covers action, record, person, request ID and details. */
    @Transactional(readOnly = true)
    public Page list(Filter filter, int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Invalid page or page size.");
        if (filter.from() != null && filter.to() != null && filter.to().isBefore(filter.from())) {
            throw new IllegalArgumentException("The end date is before the start date.");
        }
        var params = new MapSqlParameterSource("size", size).addValue("offset", (long) page * size);
        var where = new ArrayList<String>(List.of("1 = 1"));
        if (given(filter.action())) equal(where, params, "e.action", "action", filter.action().strip());
        if (given(filter.module())) equal(where, params, "(" + MODULE + ")", "module", known(filter.module(), MODULES));
        if (given(filter.role())) equal(where, params, "e.actor_role", "role", known(filter.role(), ROLES));
        if (given(filter.outcome())) equal(where, params, "e.outcome", "outcome", known(filter.outcome(), OUTCOMES));
        if (filter.actorId() != null) equal(where, params, "e.actor_id", "actorId", filter.actorId());
        if (filter.from() != null) {
            where.add("e.created_ms >= :from");
            params.addValue("from", startOf(filter.from()));
        }
        if (filter.to() != null) {
            where.add("e.created_ms < :to");
            params.addValue("to", startOf(filter.to().plusDays(1)));
        }
        if (given(filter.actor())) {
            where.add("e.actor_id IN (SELECT id FROM users WHERE name LIKE :actor ESCAPE '!')");
            params.addValue("actor", contains(filter.actor()));
        }
        if (given(filter.search())) {
            where.add("""
                    (e.action LIKE :search ESCAPE '!' OR e.target_type LIKE :search ESCAPE '!' OR e.target_id LIKE :search ESCAPE '!'
                     OR e.details LIKE :search ESCAPE '!' OR e.request_id LIKE :search ESCAPE '!'
                     OR e.actor_id IN (SELECT id FROM users WHERE name LIKE :search ESCAPE '!' OR email LIKE :search ESCAPE '!'))
                    """);
            params.addValue("search", contains(filter.search()));
        }
        String from = " FROM audit_events e WHERE " + String.join(" AND ", where);
        String order = Boolean.TRUE.equals(filter.oldestFirst()) ? "ASC" : "DESC";
        Long total = jdbc.queryForObject("SELECT COUNT(*)" + from, params, Long.class);
        // The page is found in the index first; only its own rows are then read in full.
        var items = jdbc.queryForList("""
                SELECT e.id, e.created_ms AS createdAt, e.actor_id AS actorId, u.name AS actorName, e.actor_role AS actorRole, e.action,
                       %s AS module, e.target_type AS targetType, e.target_id AS targetId, e.outcome, e.details, e.request_id AS requestId
                FROM (SELECT e.id %s ORDER BY e.created_ms %s, e.id %s LIMIT :size OFFSET :offset) p
                JOIN audit_events e ON e.id = p.id LEFT JOIN users u ON u.id = e.actor_id
                ORDER BY e.created_ms %s, e.id %s
                """.formatted(MODULE, from, order, order, order, order), params);
        items.forEach(row -> row.computeIfPresent("details", (key, text) -> EMAIL.matcher(text.toString()).replaceAll("(email address)")));
        return new Page(items, total == null ? 0 : total);
    }

    private static boolean given(String value) {
        return value != null && !value.isBlank();
    }

    private static void equal(List<String> where, MapSqlParameterSource params, String column, String name, Object value) {
        where.add(column + " = :" + name);
        params.addValue(name, value);
    }

    private static String known(String value, List<String> allowed) {
        if (!allowed.contains(value.strip())) throw new IllegalArgumentException("Unknown filter value.");
        return value.strip();
    }

    private static String contains(String text) {
        return "%" + limit(text.strip(), 100).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    private static long startOf(LocalDate day) {
        return day.atStartOfDay(AcademicScope.ZONE).toInstant().toEpochMilli();
    }

    private static String limit(String value, int max) {
        return value.length() > max ? value.substring(0, max) : value;
    }
}
