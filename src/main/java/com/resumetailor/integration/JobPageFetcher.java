package com.resumetailor.integration;

import com.resumetailor.config.AppProperties;
import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.jsoup.safety.Safelist;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;

/**
 * Fetches a job page's text (TECHNICAL_PLAN.md §2.7). Firecrawl when its key is set, otherwise a
 * plain fetch + Jsoup. Guards against SSRF: https only, public addresses only, redirects re-checked.
 * Pages behind a login or built only with JavaScript fail; the job then asks for a paste.
 */
@Component
public class JobPageFetcher {

    private static final Logger log = LoggerFactory.getLogger(JobPageFetcher.class);
    private static final int MAX_REDIRECTS = 3;
    private static final int MIN_TEXT = 200;

    public static class FetchException extends RuntimeException {
        public FetchException(String message) {
            super(message);
        }
    }

    private final SecretProvider secrets;
    private final JsonMapper json;
    private final AppProperties.Links config;
    private final HttpClient http;

    public JobPageFetcher(SecretProvider secrets, JsonMapper json, AppProperties props) {
        this.secrets = secrets;
        this.json = json;
        this.config = props.links();
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(config.timeout()).build();
    }

    /** Syntax check at save time: https, a host name, no credentials, default port. */
    public static URI validate(String url) {
        try {
            URI uri = new URI(url == null ? "" : url.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443) || uri.toString().length() > 2000) {
                throw new ApiException(ErrorCode.LINK_NOT_ALLOWED);
            }
            if (!looksPublic(uri.getHost())) {
                throw new ApiException(ErrorCode.LINK_NOT_ALLOWED);
            }
            return uri;
        } catch (URISyntaxException e) {
            throw new ApiException(ErrorCode.LINK_NOT_ALLOWED);
        }
    }

    public String fetchText(String url) {
        URI uri = validate(url);
        Optional<String> firecrawl = secrets.find(SecretProvider.FIRECRAWL_API_KEY);
        String text = firecrawl.isPresent() ? firecrawl(uri, firecrawl.get()) : direct(uri);
        text = text.replaceAll("[ \\t\\x0B\\f\\r]+", " ").replaceAll(" *\\n *", "\n").replaceAll("\\n{3,}", "\n\n").strip();
        if (text.length() < MIN_TEXT) {
            throw new FetchException("The page had almost no text. It may need a login or JavaScript.");
        }
        return text.length() > 30_000 ? text.substring(0, 30_000) : text;
    }

    private String firecrawl(URI uri, String key) {
        String body = json.createObjectNode().put("url", uri.toString()).put("onlyMainContent", true)
                .set("formats", json.createArrayNode().add("markdown")).toString();
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.firecrawl.dev/v1/scrape"))
                .timeout(config.timeout().multipliedBy(4))
                .header("Authorization", "Bearer " + key).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new FetchException("The page could not be read (" + response.statusCode() + ").");
            }
            JsonNode node = json.readTree(response.body());
            return node.path("data").path("markdown").asString("");
        } catch (IOException e) {
            throw new FetchException("The page could not be reached.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new FetchException("Interrupted.");
        }
    }

    private String direct(URI start) {
        URI uri = start;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            requirePublic(uri.getHost());
            HttpRequest request = HttpRequest.newBuilder(uri).timeout(config.timeout())
                    .header("User-Agent", "Mozilla/5.0 (compatible; ResumeTailor/1.0)")
                    .header("Accept", "text/html,text/plain;q=0.9").GET().build();
            HttpResponse<InputStream> response;
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (IOException e) {
                throw new FetchException("The page could not be reached.");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new FetchException("Interrupted.");
            }
            int status = response.statusCode();
            try (InputStream in = response.body()) {
                if (status >= 300 && status < 400) {
                    String location = response.headers().firstValue("Location")
                            .orElseThrow(() -> new FetchException("The page redirected nowhere."));
                    uri = validate(uri.resolve(location).toString());
                    continue;
                }
                if (status != 200) {
                    throw new FetchException("The page answered " + status + ".");
                }
                String type = response.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
                if (!type.startsWith("text/html") && !type.startsWith("text/plain") && !type.contains("xhtml")) {
                    throw new FetchException("The link is not a web page.");
                }
                byte[] bytes = in.readNBytes((int) config.maxBytes() + 1);
                if (bytes.length > config.maxBytes()) {
                    throw new FetchException("The page is too large.");
                }
                String html = new String(bytes, StandardCharsets.UTF_8);
                return type.startsWith("text/plain") ? html : htmlToText(html, uri.toString());
            } catch (IOException e) {
                throw new FetchException("The page could not be read.");
            }
        }
        throw new FetchException("Too many redirects.");
    }

    static String htmlToText(String html, String baseUri) {
        Document doc = Jsoup.parse(html, baseUri);
        doc.select("script,style,noscript,svg,nav,footer,header,form,iframe,template").remove();
        Element body = doc.body();
        body.select("br").after("\\n");
        body.select("li").prepend("- ");
        body.select("p,h1,h2,h3,h4,h5,h6,li,div,tr,section,article,ul,ol").before("\\n");
        String cleaned = Jsoup.clean(body.html(), "", Safelist.none(), new Document.OutputSettings().prettyPrint(false));
        return Parser.unescapeEntities(cleaned.replace("\\n", "\n"), false);
    }

    /**
     * A first check without DNS, so a link to this machine or a private network is refused when the job is
     * saved. requirePublic still checks every resolved address before each fetch.
     */
    static boolean looksPublic(String rawHost) {
        String host = rawHost.toLowerCase(Locale.ROOT);
        if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local")
                || host.endsWith(".internal") || host.endsWith(".home.arpa")) {
            return false;
        }
        boolean literal = host.startsWith("[") || host.matches("\\d{1,3}(\\.\\d{1,3}){3}");
        if (!literal) {
            return true;
        }
        try {
            return isPublic(InetAddress.getByName(host.startsWith("[") ? host.substring(1, host.length() - 1) : host));
        } catch (UnknownHostException e) {
            return false;
        }
    }

    /** Every address the host resolves to must be public (no loopback, private, link-local or metadata). */
    static void requirePublic(String host) {
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new FetchException("The site could not be found.");
        }
        for (InetAddress a : addresses) {
            if (!isPublic(a)) {
                log.warn("Blocked link to a non-public address");
                // A fetch error, not a run failure: the job then asks for the text to be pasted.
                throw new FetchException("That link points to a private or local address.");
            }
        }
    }

    static boolean isPublic(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
                || a.isMulticastAddress()) {
            return false;
        }
        byte[] b = a.getAddress();
        if (a instanceof Inet4Address) {
            int first = b[0] & 0xff, second = b[1] & 0xff;
            return !(first == 0 || first == 10 || first == 127 || (first == 100 && second >= 64 && second <= 127)
                    || (first == 169 && second == 254) || (first == 172 && second >= 16 && second <= 31)
                    || (first == 192 && second == 168) || (first == 198 && (second == 18 || second == 19)) || first >= 224);
        }
        if (a instanceof Inet6Address) {
            if ((b[0] & 0xfe) == 0xfc) {
                return false; // unique local fc00::/7
            }
            boolean mapped = true;
            for (int i = 0; i < 10; i++) {
                mapped &= b[i] == 0;
            }
            if (mapped && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) {
                try {
                    return isPublic(InetAddress.getByAddress(new byte[]{b[12], b[13], b[14], b[15]}));
                } catch (UnknownHostException e) {
                    return false;
                }
            }
        }
        return true;
    }
}
