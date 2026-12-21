package com.resumetailor.domain.resume;

import com.resumetailor.domain.model.Role;

import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Total experience from kind=job role dates, overlaps counted once, open end = this month. */
public final class ExperienceCalculator {

    private ExperienceCalculator() {
    }

    public static int months(List<Role> roles, YearMonth now) {
        List<YearMonth[]> intervals = new ArrayList<>();
        for (Role role : roles) {
            if (role.isProject() || role.start() == null) {
                continue;
            }
            YearMonth start = Dates.parse(role.start());
            YearMonth end = role.end() == null ? now : Dates.parse(role.end());
            if (end.isBefore(start)) {
                continue;
            }
            intervals.add(new YearMonth[]{start, end});
        }
        intervals.sort(Comparator.comparing(i -> i[0]));
        int total = 0;
        YearMonth curStart = null, curEnd = null;
        for (YearMonth[] interval : intervals) {
            if (curEnd == null || interval[0].isAfter(curEnd)) {
                if (curEnd != null) {
                    total += span(curStart, curEnd);
                }
                curStart = interval[0];
                curEnd = interval[1];
            } else if (interval[1].isAfter(curEnd)) {
                curEnd = interval[1];
            }
        }
        if (curEnd != null) {
            total += span(curStart, curEnd);
        }
        return total;
    }

    /** Inclusive months: Jan–Jan is one month. */
    private static int span(YearMonth start, YearMonth end) {
        return (end.getYear() - start.getYear()) * 12 + end.getMonthValue() - start.getMonthValue() + 1;
    }

    /** Whole years, rounded down, for the summary ("4+ years"). */
    public static int years(List<Role> roles, YearMonth now) {
        return months(roles, now) / 12;
    }
}
