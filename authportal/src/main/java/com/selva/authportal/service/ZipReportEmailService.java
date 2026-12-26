package com.selva.authportal.service;

import com.selva.authportal.dto.EmailBatchRecipientDTO;
import com.selva.authportal.dto.ZipReportItemDTO;
import com.selva.authportal.dto.ZipReportsParseResponse;
import com.selva.authportal.dto.ZipReportsSendRequest;
import com.selva.authportal.dto.ZipReportsSendResponse;
import com.selva.authportal.email.EmailAttachment;
import com.selva.authportal.email.EmailSendRequest;
import com.selva.authportal.exception.FileValidationException;
import com.selva.authportal.model.EmailBatch;
import com.selva.authportal.model.EmailBatchRecipient;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.EmailBatchRecipientRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

/** Reads an uploaded archive of HTML reports and emails each report to the student it names. */
@Slf4j
@Service
public class ZipReportEmailService {

    private static final Pattern STUDENT_ID = Pattern.compile("(?<![A-Za-z0-9])([A-Za-z]\\d{6})(?!\\d)");
    private static final int MAX_ENTRIES = 1000;
    private static final long MAX_ENTRY_BYTES = 10L * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 100L * 1024 * 1024;
    private static final Set<String> TYPES = Set.of("html", "htm", "json");

    private final EmailReportHtmlTransformer htmlTransformer;
    private final EmailRecipients recipients;
    private final EmailDeliveries deliveries;
    private final EmailBatchRecipientRepository recipientRepository;
    private final TeacherAccessService access;
    private final AuditService audit;
    private final Executor executor;

    public ZipReportEmailService(EmailReportHtmlTransformer htmlTransformer, EmailRecipients recipients,
                                 EmailDeliveries deliveries, EmailBatchRecipientRepository recipientRepository,
                                 TeacherAccessService access, AuditService audit,
                                 @Qualifier("emailBatchExecutor") Executor executor) {
        this.htmlTransformer = htmlTransformer;
        this.recipients = recipients;
        this.deliveries = deliveries;
        this.recipientRepository = recipientRepository;
        this.access = access;
        this.audit = audit;
        this.executor = executor;
    }

    private record Entry(String filename, byte[] bytes) {
    }

    private record Report(String studentId, Entry html, List<Entry> companions, EmailRecipients.Person person) {
    }

    private record Archive(List<Report> reports, int skipped) {
    }

    /** Only the uploaded file is read. Names and sizes are checked while unpacking, never trusted from the archive. */
    private List<Entry> unpack(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new FileValidationException("Choose a ZIP file to upload.");
        }
        List<Entry> entries = new ArrayList<>();
        int seen = 0;
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(file.getInputStream()))) {
            byte[] buffer = new byte[8192];
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (++seen > MAX_ENTRIES) throw new FileValidationException("The ZIP has more than " + MAX_ENTRIES + " files.");
                String path = entry.getName().replace('\\', '/');
                String name = path.substring(path.lastIndexOf('/') + 1);
                String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
                boolean wanted = !entry.isDirectory() && !path.startsWith("/") && !Arrays.asList(path.split("/")).contains("..")
                        && !name.startsWith(".") && name.length() <= 200 && name.chars().noneMatch(Character::isISOControl)
                        && TYPES.contains(extension);
                ByteArrayOutputStream content = new ByteArrayOutputStream();
                long size = 0;
                for (int read = zip.read(buffer); read > 0; read = zip.read(buffer)) {
                    size += read;
                    total += read;
                    if (size > MAX_ENTRY_BYTES || total > MAX_TOTAL_BYTES) {
                        throw new FileValidationException("The ZIP is too large when unpacked. Split it into smaller files.");
                    }
                    if (wanted) content.write(buffer, 0, read);
                }
                if (wanted && size > 0) entries.add(new Entry(name, content.toByteArray()));
            }
        } catch (ZipException | IllegalArgumentException e) {
            throw new FileValidationException("The ZIP file is damaged or not a ZIP file.");
        } catch (IOException e) {
            throw new FileValidationException("The ZIP file could not be read. Try uploading it again.");
        }
        if (seen == 0) throw new FileValidationException("The file is empty or not a ZIP file.");
        return entries;
    }

    /** Matches files to students. Reports without a clear student, or outside a teacher's classes, are left out. */
    private Archive read(MultipartFile file, User actor) {
        boolean limited = TeacherAccessService.isLimited(actor);
        Map<String, Entry> html = new TreeMap<>();
        Map<String, List<Entry>> companions = new HashMap<>();
        int skipped = 0;
        for (Entry entry : unpack(file)) {
            boolean page = !entry.filename().toLowerCase(Locale.ROOT).endsWith(".json");
            Matcher matcher = STUDENT_ID.matcher(entry.filename());
            boolean found = matcher.find();
            if (!found && page) {
                String text = new String(entry.bytes(), StandardCharsets.UTF_8);
                matcher = STUDENT_ID.matcher(text);
                found = matcher.find();
                // A page naming several students could go to the wrong one.
                String first = found ? matcher.group(1) : "";
                while (found && matcher.find()) found = matcher.group(1).equalsIgnoreCase(first);
                if (found) {
                    matcher = STUDENT_ID.matcher(text);
                    matcher.find();
                }
            }
            if (!found) {
                if (page) skipped++;
                continue;
            }
            String id = matcher.group(1).toUpperCase(Locale.ROOT);
            if (!page) {
                companions.computeIfAbsent(id, key -> new ArrayList<>()).add(entry);
            } else if (html.putIfAbsent(id, entry) != null) {
                throw new FileValidationException("The ZIP has two reports for " + id + ". Keep only one report per student.");
            }
        }
        if (limited) {
            Set<String> own = access.students(actor.getId(), null, null, null).keySet();
            int before = html.size();
            html.keySet().removeIf(id -> !own.contains(id));
            skipped += before - html.size();
        }
        var people = recipients.people(html.keySet(), AcademicScope.currentSessionYear(), AcademicScope.currentSemester());
        return new Archive(html.entrySet().stream().map(e -> new Report(e.getKey(), e.getValue(),
                companions.getOrDefault(e.getKey(), List.of()), people.get(e.getKey()))).toList(), skipped);
    }

    public ZipReportsParseResponse parseZipReports(MultipartFile file, User actor) {
        Archive archive = read(file, actor);
        String left = archive.skipped() == 0 ? "" : " " + archive.skipped()
                + " files were left out because they name no student or a student outside your classes.";
        if (archive.reports().isEmpty()) {
            return ZipReportsParseResponse.builder().success(false).totalReports(0)
                    .message("No student HTML reports were found in this ZIP." + left).build();
        }
        List<ZipReportItemDTO> items = archive.reports().stream().map(r -> ZipReportItemDTO.builder()
                .studentId(r.studentId())
                .email(r.person().email())
                .studentName(r.person().name())
                .htmlFileName(r.html().filename())
                .htmlSize(r.html().bytes().length)
                .htmlContent(new String(r.html().bytes(), StandardCharsets.UTF_8))
                .companionFiles(r.companions().stream().map(Entry::filename).toList())
                .build()).toList();
        return ZipReportsParseResponse.builder().success(true).totalReports(items.size()).reports(items)
                .sourceName(file.getOriginalFilename())
                .message("Found " + items.size() + " student reports." + left).build();
    }

    /** Records the batch first, then sends in the background. Long batches are answered before they finish. */
    public ZipReportsSendResponse sendZipReports(ZipReportsSendRequest request, MultipartFile file, User actor) {
        if (request.getSelectedStudentIds() == null || request.getSelectedStudentIds().isEmpty()) {
            throw new IllegalArgumentException("Select at least one student.");
        }
        String week = EvaluationService.normalizeWeek(request.getWeek()).displayName();
        String override = request.getTargetOverrideEmail() == null || request.getTargetOverrideEmail().isBlank()
                ? null : request.getTargetOverrideEmail().trim();
        if (override != null && TeacherAccessService.isLimited(actor) && !override.equalsIgnoreCase(actor.getEmail())) {
            throw new AccessDeniedException("Test emails can only be sent to your own address.");
        }
        Set<String> selected = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        request.getSelectedStudentIds().forEach(id -> selected.add(id.trim()));
        List<Report> reports = read(file, actor).reports().stream().filter(r -> selected.contains(r.studentId())).toList();
        if (reports.size() != selected.size()) {
            throw new IllegalArgumentException("Some selected students have no report in this ZIP. Nothing was sent.");
        }
        long noAddress = override != null ? 0 : reports.stream().filter(r -> r.person().email() == null).count();
        if (noAddress > 0) {
            throw new IllegalArgumentException(noAddress + " selected students have no official email address. Nothing was sent.");
        }

        EmailBatch batch = deliveries.open(EmailDeliveries.batch(override == null ? "ZIP" : "ZIPTEST", actor,
                                "ZIP HTML Reports - " + week + (override == null ? "" : " [TEST]"), week)
                        .academicYear(request.getYear()).section(request.getSection())
                        .customMessage(request.getFacultyMessage()).build(),
                new ArrayList<>(reports.stream().map(r -> EmailBatchRecipient.builder().studentId(r.studentId())
                        .email(override != null ? override : r.person().email()).build()).toList()), true);
        audit.done("EMAIL_ZIP_STARTED", "EMAIL_BATCH", batch.getId(), "recipients " + reports.size());

        List<Long> ids = batch.getRecipients().stream().map(EmailBatchRecipient::getId).toList();
        CompletableFuture<Void> work = CompletableFuture.runAsync(() -> {
            for (int i = 0; i < reports.size(); i++) {
                Report report = reports.get(i);
                String address = batch.getRecipients().get(i).getEmail();
                try {
                    deliveries.deliver(ids.get(i), () -> message(report, address, week, override != null, request.getFacultyMessage()));
                } catch (RuntimeException e) {
                    // Stored with its reason; the other students still get their reports.
                }
            }
        }, executor);
        boolean finished = true;
        try {
            work.get(45, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            finished = false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            finished = false;
        } catch (ExecutionException e) {
            log.error("zip_email_failed batchId={}", batch.getId(), e.getCause());
        }
        return result(batch.getId(), override, finished);
    }

    private ZipReportsSendResponse result(Long batchId, String override, boolean finished) {
        List<EmailBatchRecipient> rows = recipientRepository.findByBatchIdOrderByIdAsc(batchId);
        int sent = (int) rows.stream().filter(r -> EmailDeliveries.SENT.equals(r.getStatus())).count();
        int failed = (int) rows.stream().filter(r -> EmailDeliveries.FAILED.equals(r.getStatus())).count();
        return ZipReportsSendResponse.builder()
                .success(sent > 0 || !finished)
                .batchId(batchId)
                .totalProcessed(rows.size())
                .successfulCount(sent)
                .failedCount(failed)
                .targetOverrideEmail(override)
                .results(rows.stream().map(r -> EmailBatchRecipientDTO.builder().id(r.getId()).studentId(r.getStudentId())
                        .email(r.getEmail()).status(EmailDeliveries.SENDING.equals(r.getStatus()) ? EmailDeliveries.PENDING : r.getStatus())
                        .messageId(r.getMessageId()).errorMessage(r.getErrorMessage()).sentAt(r.getSentAt())
                        .retryCount(r.getRetryCount()).build()).toList())
                .message(finished ? sent + " of " + rows.size() + " emails were sent."
                        : "Sending continues in the background. Check the email history for the result.")
                .build();
    }

    private EmailSendRequest message(Report report, String address, String week, boolean test, String note) {
        List<EmailAttachment> attachments = new ArrayList<>();
        attachments.add(EmailAttachment.builder().name(report.html().filename()).content(report.html().bytes())
                .contentType("text/html; charset=UTF-8").build());
        for (Entry extra : report.companions()) {
            attachments.add(EmailAttachment.builder().name(extra.filename()).content(extra.bytes())
                    .contentType("application/json; charset=UTF-8").build());
        }
        return EmailSendRequest.builder().to(address)
                .subject(test ? "[TEST REPORT - " + report.studentId() + "] " + week + " Evaluation Report"
                        : "RGUKT Academic Portal - " + week + " Evaluation Report (" + report.studentId() + ")")
                .body(htmlTransformer.transformToEmailSafeHtml(new String(report.html().bytes(), StandardCharsets.UTF_8), note))
                .html(true).attachments(attachments).build();
    }
}
