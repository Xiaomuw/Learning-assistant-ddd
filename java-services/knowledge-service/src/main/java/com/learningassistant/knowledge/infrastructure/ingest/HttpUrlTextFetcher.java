package com.learningassistant.knowledge.infrastructure.ingest;

import com.learningassistant.knowledge.application.KnowledgeApplicationException;
import com.learningassistant.knowledge.application.UrlTextFetcher;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class HttpUrlTextFetcher implements UrlTextFetcher {
    private static final Pattern SCRIPT_STYLE = Pattern.compile("(?is)<(script|style|noscript)[^>]*>.*?</\\1>");
    private static final Pattern TITLE = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");
    private static final Pattern TAGS = Pattern.compile("(?is)<[^>]+>");

    private final HttpClient httpClient;
    private final long timeoutMs;

    public HttpUrlTextFetcher(@Value("${knowledge.url-fetch-timeout-ms:5000}") long timeoutMs) {
        this.timeoutMs = Math.max(500, timeoutMs);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(this.timeoutMs))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Override
    public FetchedUrlText fetch(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Accept", "text/html,text/plain;q=0.9,*/*;q=0.1")
                    .header("User-Agent", "LearningAssistantKnowledgeService/0.1")
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return new FetchedUrlText(url, "", "");
            }
            String body = response.body() == null ? "" : response.body();
            return new FetchedUrlText(url, extractTitle(body), htmlToText(body));
        } catch (IllegalArgumentException exc) {
            throw KnowledgeApplicationException.validation("URL 格式不合法");
        } catch (Exception exc) {
            return new FetchedUrlText(url, "", "");
        }
    }

    private String extractTitle(String html) {
        var matcher = TITLE.matcher(html);
        return matcher.find() ? decodeEntities(matcher.group(1)).trim() : "";
    }

    private String htmlToText(String html) {
        String withoutScripts = SCRIPT_STYLE.matcher(html).replaceAll(" ");
        String withBreaks = withoutScripts
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</(p|div|section|article|h[1-6]|li|tr)>", "\n");
        return decodeEntities(TAGS.matcher(withBreaks).replaceAll(" "));
    }

    private String decodeEntities(String text) {
        return text.replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'");
    }
}
