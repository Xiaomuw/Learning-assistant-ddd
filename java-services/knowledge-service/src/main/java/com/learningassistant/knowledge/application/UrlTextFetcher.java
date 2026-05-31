package com.learningassistant.knowledge.application;

public interface UrlTextFetcher {
    FetchedUrlText fetch(String url);

    record FetchedUrlText(String url, String title, String text) {
    }
}
