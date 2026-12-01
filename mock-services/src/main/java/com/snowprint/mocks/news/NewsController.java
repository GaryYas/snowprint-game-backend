package com.snowprint.mocks.news;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.snowprint.mocks.faults.FaultInjector;

/** News Service mock: a fixed set of news items, newest first. */
@RestController
class NewsController {

    record NewsItem(Instant timestamp, String type, String message) {
    }

    private static final List<String> TYPES = List.of("EVENT", "UPDATE", "MAINTENANCE");
    private static final int AVAILABLE = 20;

    private final FaultInjector faults;
    private final List<NewsItem> news;

    NewsController(FaultInjector faults) {
        this.faults = faults;
        Instant now = Instant.now();
        this.news = IntStream.range(0, AVAILABLE)
                .mapToObj(i -> new NewsItem(now.minus(Duration.ofHours(i * 6L)), TYPES.get(i % TYPES.size()),
                        "News item #" + (AVAILABLE - i)))
                .toList();
    }

    @GetMapping("/getNews/{count}")
    List<NewsItem> latest(@PathVariable int count) {
        faults.applyFault("news");
        if (count < 1 || count > AVAILABLE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "count must be between 1 and " + AVAILABLE);
        }
        return news.subList(0, count);
    }
}
