package dev.blinkut.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

public class CorrelationFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(CorrelationFilter.class);

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var id = Correlation.parse(request.getHeader(Correlation.HEADER));
        response.setHeader(Correlation.HEADER, id.toString());
        try (var scope = Correlation.use(id)) {
            int outcome = 500;
            try {
                chain.doFilter(request, response);
                outcome = response.getStatus();
            } finally {
                if (!request.getRequestURI().startsWith("/actuator/")) {
                    var pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
                    log.atInfo().addKeyValue("operation", request.getMethod() + " " + (pattern == null ? "unmapped" : pattern))
                            .addKeyValue("outcome", outcome).log("HTTP request completed");
                }
            }
        }
    }
}
