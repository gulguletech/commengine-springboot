package com.commengine.service;

import com.commengine.repository.StoreItemRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** On start: items made under the old VIP get level 5, so they keep working as VIP 5 items. */
@Component
public class VipStartup implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(VipStartup.class);

    private final StoreItemRepository items;
    private final TransactionTemplate tx;

    public VipStartup(StoreItemRepository items, PlatformTransactionManager txManager) {
        this.items = items;
        this.tx = new TransactionTemplate(txManager);
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            Integer n = tx.execute(s -> items.migrateLegacyVipItems());
            if (n != null && n > 0) log.info("{} old VIP items moved to VIP 5", n);
        } catch (Exception e) {
            log.warn("Could not move old VIP items to VIP 5", e);
        }
    }
}
