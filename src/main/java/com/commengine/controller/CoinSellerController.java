package com.commengine.controller;

import com.commengine.common.ApiResponse;
import com.commengine.entity.CoinSeller;
import com.commengine.security.CoinSellerAuthInterceptor;
import com.commengine.service.CoinSellerService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Coin seller panel API. Login: sellerId + password. Everything else needs the seller token. */
@RestController
@RequestMapping("/api/coin-seller")
public class CoinSellerController {

    private final CoinSellerService service;

    public CoinSellerController(CoinSellerService service) { this.service = service; }

    @PostMapping("/auth/login")
    public Object login(@RequestBody Map<String, String> body, HttpServletRequest req) {
        return ApiResponse.ok(service.login(body.get("sellerId"), body.get("password"), clientIp(req)), "Signed in");
    }

    /** Account details + current balance + totals. */
    @GetMapping("/me")
    public Object me(HttpServletRequest req) {
        return ApiResponse.ok(service.me(CoinSellerAuthInterceptor.current(req)));
    }

    /** Full history: coins received from admin and coins sold. */
    @GetMapping("/transactions")
    public Object history(@RequestParam(defaultValue = "50") int limit, HttpServletRequest req) {
        return ApiResponse.ok(Map.of("items", service.history(CoinSellerAuthInterceptor.current(req).getId(), limit)));
    }

    /** Step 1. Body: { user: "<app user id or phone>", amount }. Returns who will get the coins + confirmToken. */
    @PostMapping("/send/prepare")
    public Object prepare(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        CoinSeller s = CoinSellerAuthInterceptor.current(req);
        return ApiResponse.ok(service.prepareSend(s, AdminCoinSellerController.str(body.get("user")), AdminCoinSellerController.num(body.get("amount"))));
    }

    /** Step 2. Body: { confirmToken }. Sends the coins. */
    @PostMapping("/send/confirm")
    public Object confirm(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        CoinSeller s = CoinSellerAuthInterceptor.current(req);
        return ApiResponse.ok(service.confirmSend(s, AdminCoinSellerController.str(body.get("confirmToken"))), "Coins sent");
    }

    private static String clientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) return xff.split(",")[0].trim();
        return request.getRemoteAddr();
    }
}
