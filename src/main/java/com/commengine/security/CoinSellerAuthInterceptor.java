package com.commengine.security;

import com.commengine.common.ApiException;
import com.commengine.entity.CoinSeller;
import com.commengine.repository.CoinSellerRepository;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/** Guards /api/coin-seller/** (except login): needs a COIN_SELLER token whose password version is still current. */
@Component
public class CoinSellerAuthInterceptor implements HandlerInterceptor {

    public static final String ATTR = "commengine.coinSeller";

    private final JwtService jwtService;
    private final CoinSellerRepository repo;

    public CoinSellerAuthInterceptor(JwtService jwtService, CoinSellerRepository repo) {
        this.jwtService = jwtService;
        this.repo = repo;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) return true;
        String header = request.getHeader("Authorization");
        String token = (header != null && header.startsWith("Bearer ")) ? header.substring(7) : null;
        if (token == null) throw ApiException.unauthorized("Coin seller authentication required");
        try {
            Claims claims = jwtService.verify(token);
            if (!"COIN_SELLER".equals(claims.get("role", String.class))) throw ApiException.unauthorized("Coin seller authentication required");
            String pk = claims.get("sellerPk", String.class);
            CoinSeller s = pk == null ? null : repo.findById(pk).orElse(null);
            if (s == null) throw ApiException.unauthorized("Coin seller account no longer exists");
            Number pca = claims.get("pca", Number.class);
            if (pca == null || pca.longValue() != s.getPasswordChangedAt().getEpochSecond())
                throw ApiException.unauthorized("Session expired, please sign in again");
            request.setAttribute(ATTR, s);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            throw ApiException.unauthorized("Session expired, please sign in again");
        }
    }

    public static CoinSeller current(HttpServletRequest request) {
        Object o = request.getAttribute(ATTR);
        if (o instanceof CoinSeller s) return s;
        throw ApiException.unauthorized("Coin seller authentication required");
    }
}
