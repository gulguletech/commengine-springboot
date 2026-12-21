package com.commengine.security;

import com.commengine.common.ApiException;
import com.commengine.entity.Manager;
import com.commengine.repository.ManagerRepository;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/** Guards /api/manager/** (except login): needs a MANAGER token whose password version is still current and an active account. */
@Component
public class ManagerAuthInterceptor implements HandlerInterceptor {

    public static final String ATTR = "commengine.manager";

    private final JwtService jwtService;
    private final ManagerRepository repo;

    public ManagerAuthInterceptor(JwtService jwtService, ManagerRepository repo) {
        this.jwtService = jwtService;
        this.repo = repo;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) return true;
        String header = request.getHeader("Authorization");
        String token = (header != null && header.startsWith("Bearer ")) ? header.substring(7) : null;
        if (token == null) throw ApiException.unauthorized("Manager authentication required");
        try {
            Claims claims = jwtService.verify(token);
            if (!"MANAGER".equals(claims.get("role", String.class))) throw ApiException.unauthorized("Manager authentication required");
            String pk = claims.get("managerPk", String.class);
            Manager m = pk == null ? null : repo.findById(pk).orElse(null);
            if (m == null) throw ApiException.unauthorized("Manager account no longer exists");
            if (!m.isActive()) throw ApiException.unauthorized("This manager account is turned off");
            Number pca = claims.get("pca", Number.class);
            if (pca == null || pca.longValue() != m.getPasswordChangedAt().getEpochSecond())
                throw ApiException.unauthorized("Session expired, please sign in again");
            request.setAttribute(ATTR, m);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            throw ApiException.unauthorized("Session expired, please sign in again");
        }
    }

    public static Manager current(HttpServletRequest request) {
        Object o = request.getAttribute(ATTR);
        if (o instanceof Manager m) return m;
        throw ApiException.unauthorized("Manager authentication required");
    }
}
