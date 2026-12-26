package com.selva.authportal.service;

import com.selva.authportal.exception.TooManyRequestsException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;

/**
 * Limits how many questions reach the AI provider, per person and for the whole portal.
 * Counts are kept in memory and start again when the server restarts.
 */
@Component
public class TutorUsage {

    private static final class Count {
        long minute;
        int inMinute;
        int today;
    }

    private final int perMinute;
    private final int perDay;
    private final int allPerDay;
    private final Clock clock;
    private final Map<Long, Count> people = new HashMap<>();
    private LocalDate day;
    private int total;

    @org.springframework.beans.factory.annotation.Autowired
    public TutorUsage(@Value("${app.tutor.per-minute:5}") int perMinute, @Value("${app.tutor.per-day:50}") int perDay,
                      @Value("${app.tutor.all-per-day:2000}") int allPerDay) {
        this(perMinute, perDay, allPerDay, Clock.system(ZoneId.of("Asia/Kolkata")));
    }

    TutorUsage(int perMinute, int perDay, int allPerDay, Clock clock) {
        this.perMinute = perMinute;
        this.perDay = perDay;
        this.allPerDay = allPerDay;
        this.clock = clock;
    }

    /** Counts one question or refuses it. */
    public synchronized void take(Long userId) {
        LocalDate today = LocalDate.now(clock);
        if (!today.equals(day)) {
            day = today;
            total = 0;
            people.clear();
        }
        long seconds = clock.instant().getEpochSecond();
        Count mine = people.computeIfAbsent(userId, id -> new Count());
        if (mine.minute != seconds / 60) {
            mine.minute = seconds / 60;
            mine.inMinute = 0;
        }
        long untilTomorrow = today.plusDays(1).atStartOfDay(clock.getZone()).toEpochSecond() - seconds;
        if (mine.today >= perDay) {
            throw new TooManyRequestsException("You have used all your AI Tutor questions for today. Please continue tomorrow.", untilTomorrow);
        }
        if (total >= allPerDay) {
            throw new TooManyRequestsException("The AI Tutor has reached today's limit for the college. Please continue tomorrow.", untilTomorrow);
        }
        if (mine.inMinute >= perMinute) {
            throw new TooManyRequestsException("Please wait a moment before asking another question.", 60 - seconds % 60);
        }
        mine.inMinute++;
        mine.today++;
        total++;
    }
}
