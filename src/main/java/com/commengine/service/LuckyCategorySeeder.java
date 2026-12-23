package com.commengine.service;

import com.commengine.entity.GiftCategory;
import com.commengine.repository.GiftCategoryRepository;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Makes sure the built-in "Lucky Gift" category exists (adopts an admin-made one with that name). */
@Component
public class LuckyCategorySeeder implements ApplicationRunner {
    private final GiftCategoryRepository repo;

    public LuckyCategorySeeder(GiftCategoryRepository repo) { this.repo = repo; }

    @Override
    public void run(ApplicationArguments args) {
        var all = repo.findAllByOrderBySortOrderAscCreatedAtAsc();
        if (all.stream().anyMatch(GiftCategory::isLucky)) return;
        GiftCategory c = all.stream().filter(x -> x.getName().equalsIgnoreCase("Lucky Gift")).findFirst()
                .orElseGet(GiftCategory::new);
        c.setName("Lucky Gift");
        c.setLucky(true);
        repo.save(c);
    }
}
