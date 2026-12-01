package com.snowprint.game.external;

import java.time.Instant;
import java.util.List;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.snowprint.game.common.GameProperties;

/** News Service, used as given. */
@Component
public class NewsClient {

    public record NewsItem(Instant timestamp, String type, String message) {
    }

    private static final ParameterizedTypeReference<List<NewsItem>> NEWS = new ParameterizedTypeReference<>() {
    };

    private final RestClient rest;
    private final ResilientCaller caller;

    NewsClient(RestClient.Builder builder, JdkClientHttpRequestFactory factory, GameProperties properties,
               ResilientCaller caller) {
        this.rest = builder.requestFactory(factory).baseUrl(properties.external().newsUrl()).build();
        this.caller = caller;
    }

    /**
     * Fetches the latest news from the News service.
     *
     * @param count how many news items to fetch
     * @return the news items, newest first; empty if the service returned none
     * @throws RuntimeException if the call failed, timed out or was rejected by the bulkhead or circuit breaker
     */
    public List<NewsItem> fetchLatest(int count) {
        List<NewsItem> news = caller.call("news", () -> rest.get()
                .uri("/getNews/{count}", count)
                .retrieve()
                .body(NEWS));
        return news == null ? List.of() : news;
    }
}
