package com.commengine.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tells a user about a conversion or payout: an inbox message plus a phone notification. Nothing is sent until the money
 * change has been committed, and a failure here never undoes a payment.
 */
@Service
public class PayoutNotifier {

    private static final Logger log = LoggerFactory.getLogger(PayoutNotifier.class);

    private final OfficialMessageService messages;
    private final ExecutorService pool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "payout-notifier");
        t.setDaemon(true);
        return t;
    });

    public PayoutNotifier(OfficialMessageService messages) {
        this.messages = messages;
    }

    public static String usd(BigDecimal amount) {
        return "$" + amount.abs().setScale(2, RoundingMode.DOWN).toPlainString();
    }

    public void tell(String userId, String text) {
        // on its own thread, so the message is saved outside the payment's transaction
        Runnable send = () -> pool.execute(() -> {
            try {
                messages.send(userId, text, "System");
            } catch (Exception e) {
                log.warn("Payout notification failed for user {}: {}", userId, e.toString());
            }
        });
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            send.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                send.run();
            }
        });
    }
}
