package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.entity.CoinSeller;
import com.commengine.entity.CoinSellerTx;
import com.commengine.entity.User;
import com.commengine.repository.CoinSellerRepository;
import com.commengine.repository.CoinSellerTxRepository;
import com.commengine.repository.UserRepository;
import com.commengine.security.AdminLoginRateLimiter;
import com.commengine.security.JwtService;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class CoinSellerService {

    private static final long MAX_AMOUNT = 1_000_000_000L;
    private static final long CONFIRM_TTL_MS = 120_000;
    private static final String PW_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    private static final SecureRandom RNG = new SecureRandom();

    private final CoinSellerRepository sellers;
    private final CoinSellerTxRepository txs;
    private final UserRepository users;
    private final WalletService wallet;
    private final PasswordEncoder encoder;
    private final JwtService jwt;
    private final AdminLoginRateLimiter limiter;
    private final String dummyHash;

    /** Step-1 results waiting for step-2 confirmation. Single use, short lived, bound to its owner. */
    private record Pending(String owner, String kind, Map<String, Object> data, long expires) {}
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    private VipService vipService;

    public CoinSellerService(CoinSellerRepository sellers, CoinSellerTxRepository txs, UserRepository users,
                             WalletService wallet, PasswordEncoder encoder, JwtService jwt, AdminLoginRateLimiter limiter) {
        this.sellers = sellers; this.txs = txs; this.users = users; this.wallet = wallet;
        this.encoder = encoder; this.jwt = jwt; this.limiter = limiter;
        this.dummyHash = encoder.encode("not-a-real-password");
    }

    // ------------------------------------------------------------------ admin side

    /** Returns the seller plus the generated password (this is the only time it is shown). */
    @Transactional
    public Map<String, Object> create(String name, String phone) {
        name = name == null ? "" : name.trim();
        phone = phone == null ? "" : phone.trim();
        if (name.isEmpty() || name.length() > 100) throw ApiException.badRequest("Name is required");
        if (!phone.matches("^\\+?[0-9]{7,15}$")) throw ApiException.badRequest("Enter a valid phone number");
        if (sellers.existsByPhone(phone)) throw ApiException.conflict("A coin seller with this phone already exists");

        String sellerId;
        do { sellerId = "CS" + (100000 + RNG.nextInt(900000)); } while (sellers.existsBySellerId(sellerId));
        String password = newPassword();

        CoinSeller s = new CoinSeller();
        s.setSellerId(sellerId);
        s.setName(name);
        s.setPhone(phone);
        s.setPasswordHash(encoder.encode(password));
        sellers.save(s);

        Map<String, Object> out = toMap(s);
        out.put("password", password);
        return out;
    }

    @Transactional
    public Map<String, Object> resetPassword(String id) {
        CoinSeller s = sellers.findById(id).orElseThrow(() -> ApiException.notFound("Coin seller not found"));
        String password = newPassword();
        s.setPasswordHash(encoder.encode(password));
        s.setPasswordChangedAt(Instant.now()); // signs the seller out everywhere
        sellers.save(s);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sellerId", s.getSellerId());
        out.put("password", password);
        return out;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> list() {
        return sellers.findAll().stream()
                .sorted(Comparator.comparing(CoinSeller::getCreatedAt).reversed())
                .map(CoinSellerService::toMap).toList();
    }

    @Transactional(readOnly = true)
    public Map<String, Object> details(String id) {
        CoinSeller s = sellers.findById(id).orElseThrow(() -> ApiException.notFound("Coin seller not found"));
        return withStats(s);
    }

    /** Admin step 1. mode ADD = give more coins, SET = change the balance to exactly this number. */
    @Transactional(readOnly = true)
    public Map<String, Object> prepareCoins(String adminId, String id, String mode, long amount) {
        CoinSeller s = sellers.findById(id).orElseThrow(() -> ApiException.notFound("Coin seller not found"));
        mode = mode == null ? "ADD" : mode.toUpperCase();
        if (!mode.equals("ADD") && !mode.equals("SET")) throw ApiException.badRequest("mode must be ADD or SET");
        if (amount < (mode.equals("SET") ? 0 : 1) || amount > MAX_AMOUNT) throw ApiException.badRequest("Invalid amount");
        long newBalance = mode.equals("ADD") ? s.getCoins() + amount : amount;

        Map<String, Object> data = new HashMap<>();
        data.put("sellerPk", id); data.put("mode", mode); data.put("amount", amount);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("confirmToken", store(adminId, "ADMIN_COINS", data));
        out.put("seller", s.getName() + " (" + s.getSellerId() + ")");
        out.put("currentBalance", s.getCoins());
        out.put("newBalance", newBalance);
        return out;
    }

    /** Admin step 2. */
    @Transactional
    public Map<String, Object> confirmCoins(String adminId, String id, String token, String adminName) {
        Pending p = take(adminId, "ADMIN_COINS", token);
        if (!id.equals(p.data().get("sellerPk"))) throw ApiException.badRequest("Confirmation does not match this seller");
        CoinSeller s = sellers.lockById(id).orElseThrow(() -> ApiException.notFound("Coin seller not found"));
        long amount = (Long) p.data().get("amount");
        boolean add = "ADD".equals(p.data().get("mode"));
        long newBalance = add ? s.getCoins() + amount : amount;
        long delta = newBalance - s.getCoins();
        if (delta == 0) throw ApiException.badRequest("Balance is already " + newBalance);
        s.setCoins(newBalance);
        sellers.save(s);
        addTx(s, delta > 0 ? "ADMIN_CREDIT" : "ADMIN_DEBIT", delta, null,
                (add ? "Coins allotted" : "Balance set") + " by " + adminName);
        return withStats(s);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> history(String sellerPk, int limit) {
        return txs.findBySellerPkOrderByCreatedAtDesc(sellerPk, PageRequest.of(0, Math.max(1, Math.min(limit, 200))))
                .stream().map(CoinSellerService::txMap).toList();
    }

    // ------------------------------------------------------------------ seller side

    @Transactional
    public Map<String, Object> login(String sellerId, String password, String ip) {
        if (sellerId == null || sellerId.isBlank() || password == null || password.isBlank())
            throw ApiException.badRequest("Seller ID and password are required");
        String key = "seller:" + ip;
        limiter.checkAllowed(key);
        CoinSeller s = sellers.findBySellerId(sellerId.trim().toUpperCase()).orElse(null);
        boolean ok = encoder.matches(password, s != null ? s.getPasswordHash() : dummyHash);
        if (s == null || !ok) {
            limiter.recordFailure(key);
            throw ApiException.unauthorized("Invalid seller ID or password");
        }
        limiter.recordSuccess(key);
        s.setLastLoginAt(Instant.now());
        sellers.save(s);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", jwt.signCoinSellerToken(s.getId(), s.getPasswordChangedAt().getEpochSecond()));
        data.put("expiresInMs", jwt.getAdminExpirationMs());
        data.put("seller", withStats(s));
        return data;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> me(CoinSeller seller) {
        return withStats(sellers.findById(seller.getId()).orElseThrow());
    }

    /** Seller step 1: find the user and show who would get the coins. */
    @Transactional(readOnly = true)
    public Map<String, Object> prepareSend(CoinSeller seller, String userRef, long amount) {
        if (amount < 1 || amount > MAX_AMOUNT) throw ApiException.badRequest("Invalid amount");
        User u = findUser(userRef);
        CoinSeller fresh = sellers.findById(seller.getId()).orElseThrow();
        if (fresh.getCoins() < amount) throw ApiException.unprocessable("Not enough coins. Your balance is " + fresh.getCoins());

        Map<String, Object> data = new HashMap<>();
        data.put("userId", u.getId()); data.put("amount", amount);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("confirmToken", store(seller.getId(), "SELL", data));
        out.put("userName", u.getName());
        out.put("userPublicId", u.getPublicId());
        out.put("amount", amount);
        out.put("balanceAfter", fresh.getCoins() - amount);
        return out;
    }

    /** Seller step 2: move the coins. Deducting from the seller and crediting the user succeed or fail together. */
    @Transactional
    public Map<String, Object> confirmSend(CoinSeller seller, String token) {
        Pending p = take(seller.getId(), "SELL", token);
        long amount = (Long) p.data().get("amount");
        User u = users.findById((String) p.data().get("userId")).orElseThrow(() -> ApiException.notFound("User not found"));
        if (u.isBanned()) throw ApiException.badRequest("This user is suspended");

        if (sellers.deduct(seller.getId(), amount) == 0) throw ApiException.unprocessable("Not enough coins");
        wallet.adjust(u.getId(), WalletService.COINS, amount, "COIN_SELLER_CREDIT", null, "Coins from seller " + seller.getSellerId());
        vipService.onRecharge(u.getId()); // coins bought from a seller count as a recharge (never throws)
        CoinSeller fresh = sellers.findById(seller.getId()).orElseThrow();
        addTx(fresh, "SELL", -amount, u, "Sent to " + u.getName());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sent", amount);
        out.put("userName", u.getName());
        out.put("userPublicId", u.getPublicId());
        out.put("balance", fresh.getCoins());
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private User findUser(String ref) {
        ref = ref == null ? "" : ref.trim();
        if (ref.isEmpty()) throw ApiException.badRequest("Enter the user ID or phone number");
        User u = users.findByPublicId(ref).orElse(null);
        if (u == null) u = users.findByPhone(ref).orElse(null);
        if (u == null && ref.matches("^[0-9]{7,15}$")) u = users.findByPhone("+" + ref).orElse(null);
        if (u == null) throw ApiException.notFound("User not found");
        if (u.isBanned()) throw ApiException.badRequest("This user is suspended");
        return u;
    }

    private void addTx(CoinSeller s, String type, long amount, User u, String note) {
        CoinSellerTx t = new CoinSellerTx();
        t.setSellerPk(s.getId());
        t.setType(type);
        t.setAmount(amount);
        t.setBalanceAfter(s.getCoins());
        if (u != null) { t.setUserId(u.getId()); t.setUserPublicId(u.getPublicId()); t.setUserName(u.getName()); }
        t.setNote(note);
        txs.save(t);
    }

    private String store(String owner, String kind, Map<String, Object> data) {
        long now = System.currentTimeMillis();
        pending.values().removeIf(p -> p.expires() < now);
        String token = UUID.randomUUID().toString();
        pending.put(token, new Pending(owner, kind, data, now + CONFIRM_TTL_MS));
        return token;
    }

    private Pending take(String owner, String kind, String token) {
        Pending p = token == null ? null : pending.remove(token);
        if (p == null || p.expires() < System.currentTimeMillis() || !p.owner().equals(owner) || !p.kind().equals(kind))
            throw ApiException.badRequest("Confirmation expired. Please start again.");
        return p;
    }

    private static String newPassword() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 10; i++) sb.append(PW_CHARS.charAt(RNG.nextInt(PW_CHARS.length())));
        return sb.toString();
    }

    private Map<String, Object> withStats(CoinSeller s) {
        Map<String, Object> m = toMap(s);
        m.put("totalReceived", txs.sumByType(s.getId(), "ADMIN_CREDIT"));
        m.put("totalSold", -txs.sumByType(s.getId(), "SELL"));
        m.put("salesCount", txs.countBySellerPkAndType(s.getId(), "SELL"));
        return m;
    }

    public static Map<String, Object> toMap(CoinSeller s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.getId());
        m.put("sellerId", s.getSellerId());
        m.put("name", s.getName());
        m.put("phone", s.getPhone());
        m.put("coins", s.getCoins());
        m.put("createdAt", s.getCreatedAt());
        m.put("lastLoginAt", s.getLastLoginAt());
        return m;
    }

    private static Map<String, Object> txMap(CoinSellerTx t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId());
        m.put("type", t.getType());
        m.put("amount", t.getAmount());
        m.put("balanceAfter", t.getBalanceAfter());
        m.put("userPublicId", t.getUserPublicId());
        m.put("userName", t.getUserName());
        m.put("note", t.getNote());
        m.put("createdAt", t.getCreatedAt());
        return m;
    }
}
