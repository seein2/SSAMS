package com.ssams.global.web;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.io.IOException;
import java.util.List;
import java.util.Set;

@Component
public final class SafeHtmlNotFoundForwarder {

    private static final Set<String> PROTECTED_NAMESPACES = Set.of(
            "/admin",
            "/attendance",
            "/coach",
            "/parent",
            "/common",
            "/api",
            "/actuator"
    );

    private final RequestMappingHandlerMapping handlerMapping;

    public SafeHtmlNotFoundForwarder(
            @Qualifier("requestMappingHandlerMapping")
            RequestMappingHandlerMapping handlerMapping
    ) {
        this.handlerMapping = handlerMapping;
    }

    public boolean forwardIfUnmappedNavigation(
            HttpServletRequest request,
            HttpServletResponse response
    ) throws IOException, ServletException {
        if (!isHtmlNavigation(request)
                || isProtectedNamespace(applicationPath(request))
                || hasMappedController(request)) {
            return false;
        }

        SensitiveResponseHeaders.preventCaching(response);
        response.setStatus(HttpServletResponse.SC_NOT_FOUND);
        request.getRequestDispatcher("/not-found").forward(request, response);
        return true;
    }

    private static boolean isHtmlNavigation(HttpServletRequest request) {
        String method = request.getMethod();
        if (!HttpMethod.GET.matches(method) && !HttpMethod.HEAD.matches(method)) {
            return false;
        }

        String accept = request.getHeader(HttpHeaders.ACCEPT);
        if (accept == null || accept.isBlank()) {
            return true;
        }
        try {
            List<MediaType> acceptedTypes = MediaType.parseMediaTypes(accept);
            return acceptedTypes.stream().anyMatch(type ->
                    type.isCompatibleWith(MediaType.TEXT_HTML)
                            || MediaType.ALL.equals(type)
            );
        } catch (InvalidMediaTypeException exception) {
            return false;
        }
    }

    private static boolean isProtectedNamespace(String path) {
        return PROTECTED_NAMESPACES.stream().anyMatch(namespace ->
                namespace.equals(path) || path.startsWith(namespace + "/")
        );
    }

    private static String applicationPath(HttpServletRequest request) {
        String requestUri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null
                && !contextPath.isEmpty()
                && requestUri.startsWith(contextPath)) {
            return requestUri.substring(contextPath.length());
        }
        return requestUri;
    }

    private boolean hasMappedController(HttpServletRequest request) {
        try {
            return handlerMapping.getHandler(request) != null;
        } catch (Exception exception) {
            return true;
        }
    }
}
