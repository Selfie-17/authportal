package com.selva.authportal.email;

import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import com.selva.authportal.exception.EmailDeliveryException;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.AddressException;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.web.client.RestClientResponseException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Service implementing email dispatch exclusively via Gmail SMTP (smtp.gmail.com:587)
 * using Spring Boot Mail and Jakarta Mail.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GmailEmailService implements EmailService {

    private final JavaMailSender mailSender;
    private final EmailProperties emailProperties;
    private final GmailRestApiService gmailRestApiService;

    @Override
    public boolean isConfigured() {
        return (gmailRestApiService != null && gmailRestApiService.isConfigured())
                || emailProperties.isConfigured();
    }

    @Override
    public String getTransport() {
        if (gmailRestApiService != null && gmailRestApiService.isConfigured()) {
            return "GMAIL_REST_API";
        }
        return "GMAIL_SMTP";
    }

    @Override
    public String getSenderEmail() {
        if (gmailRestApiService != null) {
            String connected = gmailRestApiService.getConnectedEmail();
            if (connected != null && !connected.isBlank()) {
                return connected;
            }
        }
        return emailProperties.getEffectiveSenderEmail();
    }

    @Override
    public String getSenderName() {
        return emailProperties.getSenderName();
    }

    @Override
    public String getHost() {
        if (gmailRestApiService != null && gmailRestApiService.isConfigured()) {
            return "gmail.googleapis.com";
        }
        return emailProperties.getHost();
    }

    @Override
    public int getPort() {
        if (gmailRestApiService != null && gmailRestApiService.isConfigured()) {
            return 443;
        }
        return emailProperties.getPort();
    }

    @Override
    public EmailSendResult sendEmail(String to, String subject, String body) {
        EmailSendRequest request = EmailSendRequest.builder()
                .to(to)
                .subject(subject)
                .body(body)
                .html(false)
                .build();
        return sendEmail(request);
    }

    @Override
    public EmailSendResult sendHtmlEmail(String to, String subject, String htmlBody) {
        EmailSendRequest request = EmailSendRequest.builder()
                .to(to)
                .subject(subject)
                .body(htmlBody)
                .html(true)
                .build();
        return sendEmail(request);
    }

    @Override
    public EmailSendResult sendEmailWithAttachments(
            String to,
            String subject,
            String htmlBody,
            List<EmailAttachment> attachments
    ) {
        EmailSendRequest request = EmailSendRequest.builder()
                .to(to)
                .subject(subject)
                .body(htmlBody)
                .html(true)
                .attachments(attachments != null ? attachments : new ArrayList<>())
                .build();
        return sendEmail(request);
    }

    @Override
    public EmailSendResult sendEmail(EmailSendRequest request) {
        if (!isConfigured()) {
            throw new IllegalStateException(
                    "Gmail SMTP credentials are not configured. Please supply MAIL_USERNAME and MAIL_PASSWORD in your .env file."
            );
        }

        if (request.getTo() == null || request.getTo().trim().isEmpty()) {
            throw new IllegalArgumentException("Recipient email address cannot be empty.");
        }

        String targetEmail = request.getTo().trim();
        String subject = (request.getSubject() != null && !request.getSubject().trim().isEmpty())
                ? request.getSubject().trim()
                : "(No Subject)";
        String body = request.getBody() != null ? request.getBody() : "";

        try {
            MimeMessage mimeMessage = mailSender.createMimeMessage();
            boolean hasAttachments = request.getAttachments() != null && !request.getAttachments().isEmpty();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, hasAttachments, StandardCharsets.UTF_8.name());

            String senderEmail = emailProperties.getEffectiveSenderEmail();
            String senderName = emailProperties.getSenderName();
            helper.setFrom(new InternetAddress(senderEmail, senderName, StandardCharsets.UTF_8.name()));
            helper.setTo(targetEmail);
            helper.setSubject(subject);

            // Set email body (HTML or plain text)
            helper.setText(body, request.isHtml());

            List<String> attachedFiles = new ArrayList<>();
            if (hasAttachments) {
                for (EmailAttachment attachment : request.getAttachments()) {
                    if (attachment == null || attachment.getName() == null || attachment.getName().isBlank()) {
                        continue;
                    }
                    byte[] bytes = attachment.getBytes();
                    if (bytes == null || bytes.length == 0) {
                        continue;
                    }

                    String contentType = attachment.getContentType();
                    if (contentType == null || contentType.isBlank()) {
                        String lowerName = attachment.getName().toLowerCase();
                        if (lowerName.endsWith(".html") || lowerName.endsWith(".htm")) {
                            contentType = "text/html; charset=UTF-8";
                        } else if (lowerName.endsWith(".json")) {
                            contentType = "application/json; charset=UTF-8";
                        } else if (lowerName.endsWith(".pdf")) {
                            contentType = "application/pdf";
                        } else if (lowerName.endsWith(".txt")) {
                            contentType = "text/plain; charset=UTF-8";
                        } else {
                            contentType = "application/octet-stream";
                        }
                    }

                    ByteArrayResource resource = new ByteArrayResource(bytes);
                    helper.addAttachment(attachment.getName(), resource, contentType);
                    attachedFiles.add(attachment.getName());
                }
            }

            boolean useRestApi = (gmailRestApiService != null && gmailRestApiService.isConfigured());
            String messageId;

            if (useRestApi) {
                String googleId = gmailRestApiService.sendMimeMessage(mimeMessage);
                messageId = "<" + googleId + "@gmail.googleapis.com>";
            } else {
                mailSender.send(mimeMessage);

                messageId = mimeMessage.getMessageID();
                if (messageId == null || messageId.isBlank()) {
                    messageId = "<gmail-" + UUID.randomUUID() + "@smtp.gmail.com>";
                }
            }

            log.info("email_sent transport={} attachments={}", useRestApi ? "GMAIL_API" : "SMTP", attachedFiles.size());
            return EmailSendResult.builder()
                    .success(true)
                    .messageId(messageId)
                    .message(useRestApi
                            ? "Email dispatched successfully via Gmail REST API (Port 443 HTTPS)."
                            : "Email dispatched successfully via Gmail SMTP.")
                    .recipientEmail(targetEmail)
                    .subject(subject)
                    .attachedFiles(attachedFiles)
                    .sentAt(Instant.now())
                    .build();

        } catch (EmailDeliveryException e) {
            throw e;
        } catch (Exception e) {
            log.error("email_not_sent type={} cause={}", e.getClass().getSimpleName(), rootType(e));
            throw new EmailDeliveryException(explain(e), e, neverSent(e));
        }
    }

    /** Whether Gmail certainly has not taken the message and may take it later. After a timeout or a server fault that is unknown. */
    private static boolean neverSent(Exception e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConnectException || cause instanceof UnknownHostException) return true;
            if (cause instanceof RestClientResponseException reply) return reply.getStatusCode().value() == 429;
        }
        return false;
    }

    /** Turns a mail failure into a sentence that holds no address or server reply. */
    private static String explain(Exception e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof MailAuthenticationException || cause instanceof AuthenticationFailedException) {
                return "Gmail refused the sign-in. An administrator must check the email settings.";
            }
            if (cause instanceof SocketTimeoutException || cause instanceof ConnectException || cause instanceof UnknownHostException) {
                return "Gmail did not answer in time. If the email does not arrive, try again later. "
                        + "Some hosts block SMTP; connecting Gmail in Email settings avoids that.";
            }
            if (cause instanceof SendFailedException || cause instanceof AddressException) {
                return "The email address was not accepted.";
            }
            if (cause instanceof RestClientResponseException reply) {
                int status = reply.getStatusCode().value();
                if (status == 401) return "Gmail refused the sign-in. An administrator must connect the account again.";
                if (status == 403 || status == 429) return "Gmail's sending limit is reached or sending is not allowed. Try again tomorrow.";
                if (status >= 500) return "Gmail reported a fault, so the email may or may not have arrived. Check with the student before sending it again.";
                if (status == 400) return "Gmail did not accept this message or address.";
            }
        }
        return "Gmail could not send the email. Try again later.";
    }

    private static String rootType(Throwable e) {
        while (e.getCause() != null && e.getCause() != e) e = e.getCause();
        return e.getClass().getSimpleName();
    }

    @Override
    public List<EmailSendResult> sendBatch(List<EmailSendRequest> requests) {
        List<EmailSendResult> results = new ArrayList<>();
        if (requests == null || requests.isEmpty()) {
            return results;
        }

        for (EmailSendRequest req : requests) {
            try {
                EmailSendResult res = sendEmail(req);
                results.add(res);
            } catch (Exception e) {
                results.add(EmailSendResult.builder()
                        .success(false)
                        .recipientEmail(req.getTo())
                        .subject(req.getSubject())
                        .errorMessage(e.getMessage())
                        .message("Failed: " + e.getMessage())
                        .sentAt(Instant.now())
                        .build());
            }
        }
        return results;
    }
}
