package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.entity.*;
import com.commengine.repository.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.*;

/** Host dollars -> coin seller payout. The dollars leave the host's balance as soon as they are sent. */
@Service
public class SellerPayoutService {

    private final SellerPayoutRepository payouts;
    private final CoinSellerRepository sellers;
    private final DollarTransactionRepository dollars;
    private final UserRepository users;
    private final PayoutNotifier notifier;

    public SellerPayoutService(SellerPayoutRepository payouts, CoinSellerRepository sellers,
                               DollarTransactionRepository dollars, UserRepository users,
                               PayoutNotifier notifier) {
        this.notifier = notifier;
        this.payouts = payouts;
        this.sellers = sellers;
        this.dollars = dollars;
        this.users = users;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> findSeller(String sellerId) {
        CoinSeller s = seller(sellerId);
        return Map.of("sellerId", s.getSellerId(), "name", s.getName());
    }

    @Transactional
    public Map<String, Object> send(User user, String sellerId, BigDecimal amount, String payTo, String requestId) {
        if (requestId == null || requestId.isBlank() || requestId.length() > 64) throw ApiException.badRequest("Please start again");
        payTo = payTo == null ? "" : payTo.trim();
        if (payTo.isEmpty() || payTo.length() > 120) throw ApiException.badRequest("Enter how you want to be paid (UPI ID or phone)");
        if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 2)
            throw ApiException.badRequest("Enter a valid amount");
        CoinSeller s = seller(sellerId);
        // one transfer at a time per user, so the same dollars can't be sent twice
        User u = users.lockById(user.getId()).orElseThrow(() -> ApiException.notFound("User not found"));
        Optional<SellerPayout> repeat = payouts.findByUserIdAndRequestId(u.getId(), requestId);
        if (repeat.isPresent()) return map(repeat.get());
        BigDecimal value = amount.setScale(2, RoundingMode.UNNECESSARY);
        if (dollars.balance(u.getId()).compareTo(value) < 0) throw ApiException.unprocessable("Insufficient dollar balance");

        SellerPayout p = new SellerPayout();
        p.setRequestId(requestId);
        p.setUserId(u.getId());
        p.setUserPublicId(u.getPublicId());
        p.setUserName(u.getName());
        p.setSellerPk(s.getId());
        p.setSellerId(s.getSellerId());
        p.setSellerName(s.getName());
        p.setAmount(value);
        p.setPayTo(payTo);
        payouts.save(p);

        DollarTransaction t = new DollarTransaction();
        t.setUserId(u.getId());
        t.setAmount(value.negate());
        t.setType("SELLER_PAYOUT");
        t.setRef(p.getId());
        t.setNote("Payout via " + s.getSellerId());
        dollars.save(t);
        notifier.tell(u.getId(), "Your payout of " + PayoutNotifier.usd(value) + " was sent to coin seller " + s.getName()
                + ". You will be told when it is marked paid.");
        return map(p);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> forUser(String userId) {
        return payouts.findByUserIdOrderByCreatedAtDesc(userId).stream().map(SellerPayoutService::map).toList();
    }

    /** All pending (oldest first) plus the latest 200 paid. */
    @Transactional(readOnly = true)
    public Map<String, Object> forSeller(String sellerPk) {
        return Map.of(
                "pending", payouts.findBySellerPkAndStatusOrderByCreatedAtAsc(sellerPk, SellerPayout.PENDING)
                        .stream().map(SellerPayoutService::map).toList(),
                "paid", payouts.findBySellerPkAndStatusOrderByPaidAtDesc(sellerPk, SellerPayout.PAID, PageRequest.of(0, 200))
                        .stream().map(SellerPayoutService::map).toList());
    }

    @Transactional
    public Map<String, Object> markPaid(CoinSeller seller, String id) {
        if (payouts.markPaid(id, seller.getId(), Instant.now()) == 0)
            throw ApiException.conflict("This payout is already marked paid or is not yours");
        SellerPayout p = payouts.findById(id).orElseThrow();
        notifier.tell(p.getUserId(), "Your payout of " + PayoutNotifier.usd(p.getAmount()) + " was marked paid by coin seller "
                + p.getSellerName() + ".");
        return map(p);
    }

    private CoinSeller seller(String sellerId) {
        String id = sellerId == null ? "" : sellerId.trim().toUpperCase();
        return sellers.findBySellerId(id).orElseThrow(() -> ApiException.notFound("Coin seller not found"));
    }

    private static Map<String, Object> map(SellerPayout p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.getId());
        m.put("sellerId", p.getSellerId());
        m.put("sellerName", p.getSellerName());
        m.put("userPublicId", p.getUserPublicId());
        m.put("userName", p.getUserName());
        m.put("amount", p.getAmount());
        m.put("payTo", p.getPayTo());
        m.put("status", p.getStatus());
        m.put("createdAt", p.getCreatedAt());
        m.put("paidAt", p.getPaidAt());
        return m;
    }
}
