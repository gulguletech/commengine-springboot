package com.commengine.service;

import com.commengine.entity.AgencyLevel;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;

/**
 * beans -> dollars: the highest level reached pays its salary; the beans above that level's threshold are paid at
 * the lowest level's per-bean rate x remainder percent. Below the first level, all beans are remainder.
 */
public final class PayoutMath {

    public record Result(int level, long remainderBeans, BigDecimal hostRemainderUsd, BigDecimal hostUsd, BigDecimal agencyUsd) {}

    private PayoutMath() {}

    public static Result of(long beans, List<AgencyLevel> ladder, int hostPercent, int agencyPercent) {
        AgencyLevel hit = ladder.stream().filter(l -> beans >= l.getDiamonds())
                .max(Comparator.comparingLong(AgencyLevel::getDiamonds)).orElse(null);
        AgencyLevel lowest = ladder.stream().filter(l -> l.getDiamonds() > 0)
                .min(Comparator.comparingLong(AgencyLevel::getDiamonds)).orElse(null);
        long rest = Math.max(0, beans - (hit == null ? 0 : hit.getDiamonds()));
        BigDecimal hostRest = part(rest, lowest, lowest == null ? null : lowest.getHostSalary(), hostPercent);
        BigDecimal agencyRest = part(rest, lowest, lowest == null ? null : lowest.getAgencySalary(), agencyPercent);
        return new Result(hit == null ? 0 : hit.getLevel(), rest, hostRest,
                (hit == null ? BigDecimal.ZERO : hit.getHostSalary()).add(hostRest),
                (hit == null ? BigDecimal.ZERO : hit.getAgencySalary()).add(agencyRest));
    }

    private static BigDecimal part(long beans, AgencyLevel lowest, BigDecimal salary, int percent) {
        if (lowest == null) return BigDecimal.ZERO.setScale(2);
        return salary.multiply(BigDecimal.valueOf(beans)).multiply(BigDecimal.valueOf(percent))
                .divide(BigDecimal.valueOf(lowest.getDiamonds()).multiply(BigDecimal.valueOf(100)), 2, RoundingMode.DOWN);
    }
}
