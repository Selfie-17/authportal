package com.selva.authportal.web;

import com.selva.authportal.model.Role;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.AuditService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Records every change made by staff that the services have not already recorded in more detail,
 * including refused ones. Only the operation, the record numbers in the address and the result are kept.
 */
@Slf4j
@Configuration
@RequiredArgsConstructor
public class AuditInterceptor implements WebMvcConfigurer, HandlerInterceptor {

    /** Requests that only calculate or show something. */
    private static final Pattern READ_ONLY = Pattern.compile("(?i).*(preview|parse|search|validate|heartbeat).*");
    private static final Set<String> OTHER = Set.of("AuthController", "CompilerController", "SelfLearningController",
            "CareerCompassController", "AnalysisWorkerController", "CodingAnalyticsController");

    private final AuditService audit;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**");
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if (Set.of("GET", "HEAD", "OPTIONS").contains(request.getMethod()) || !(handler instanceof HandlerMethod method)) return;
        String controller = method.getBeanType().getSimpleName();
        String operation = method.getMethod().getName();
        boolean succeeded = ex == null && response.getStatus() < 400;
        if (OTHER.contains(controller) || READ_ONLY.matcher(operation).matches()
                || succeeded && request.getAttribute(AuditService.RECORDED) != null) return;
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof CustomUserDetails user)
                || user.getUser().getRole() == Role.STUDENT) return;
        try {
            String action = operation.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toUpperCase();
            Object ids = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
            String target = ids instanceof Map<?, ?> map && !map.isEmpty() ? new TreeMap<>(map).toString() : null;
            String type = controller.replace("Controller", "");
            if (succeeded) audit.done(action, type, target, null);
            else audit.failed(action, type, target, "status " + response.getStatus());
        } catch (RuntimeException e) {
            log.error("audit result=not_recorded operation={}", operation, e);
        }
    }
}
