package com.snowprint.game.external;

import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.snowprint.game.external.ExternalModels.NewsItem;

/** News Service, used as given. */
@Component
public class NewsClient {

    private static final ParameterizedTypeReference<List<NewsItem>> NEWS = new ParameterizedTypeReference<>() {
    };

    private final RestClient rest;
    private final ResilientCaller caller;

    NewsClient(@Qualifier("newsRestClient") RestClient rest, ResilientCaller caller) {
        this.rest = rest;
        this.caller = caller;
    }

    public List<NewsItem> latest(int count) {
        List<NewsItem> news = caller.call("news", true, () -> rest.get()
                .uri("/getNews/{count}", count)
                .retrieve()
                .body(NEWS));
        return news == null ? List.of() : news;
    }
}
