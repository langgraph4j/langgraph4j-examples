package org.bsc.langgraph4j.second_brain.tool;


import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

/** Downloads one HTML page with the limits an LLM-chosen URL needs. */
public final class PageFetcher {

    public record Page(URI uri, String contentType, byte[] body) {}

    private static final int MAX_BYTES = 3 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 5;
    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER) // every hop must be checked
            .build();

    public Page fetch(URI uri) throws IOException, InterruptedException {
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            requirePublicHttp(uri);
            var request = HttpRequest.newBuilder(uri)
                    .timeout(TIMEOUT)
                    .header("User-Agent", "ArticleTool/1.0")
                    .header("Accept", "text/html,application/xhtml+xml")
                    .GET()
                    .build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            InputStream raw = response.body();
            // request.timeout() does not cover a slow body, so close the stream at a deadline
            var watchdog = CompletableFuture.runAsync(() -> close(raw),
                    CompletableFuture.delayedExecutor(TIMEOUT.toSeconds(), TimeUnit.SECONDS));
            try (raw) {
                int status = response.statusCode();
                if (status >= 300 && status < 400) {
                    String location = response.headers().firstValue("Location")
                            .orElseThrow(() -> new IOException("Redirect without Location"));
                    uri = uri.resolve(location);
                    continue;
                }
                if (status != 200) {
                    throw new IOException("HTTP " + status);
                }
                String type = response.headers().firstValue("Content-Type").orElse("");
                String lower = type.toLowerCase(Locale.ROOT);
                if (!lower.startsWith("text/html") && !lower.startsWith("application/xhtml+xml")) {
                    throw new IOException("Not an HTML page: " + type);
                }
                boolean gzip = response.headers().firstValue("Content-Encoding")
                        .map("gzip"::equalsIgnoreCase).orElse(false);
                byte[] body = (gzip ? new GZIPInputStream(raw) : raw).readNBytes(MAX_BYTES + 1);
                if (watchdog.isDone()) {
                    throw new IOException("Download timed out");
                }
                if (body.length > MAX_BYTES) {
                    throw new IOException("Page larger than " + MAX_BYTES + " bytes");
                }
                return new Page(uri, type, body);
            } finally {
                watchdog.cancel(false);
            }
        }
        throw new IOException("Too many redirects");
    }

    /** SSRF guard: http(s) only, and no loopback, private or link-local targets. */
    static void requirePublicHttp(URI uri) throws IOException {
        String scheme = uri.getScheme();
        if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                || uri.getHost() == null) {
            throw new IOException("Only absolute http(s) URLs are allowed");
        }
        for (InetAddress a : InetAddress.getAllByName(uri.getHost())) {
            byte[] b = a.getAddress();
            boolean uniqueLocalV6 = b.length == 16 && (b[0] & 0xfe) == 0xfc;
            boolean carrierNat = b.length == 4 && (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64;
            if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                    || a.isSiteLocalAddress() || a.isMulticastAddress()
                    || uniqueLocalV6 || carrierNat) {
                throw new IOException("Blocked non-public address: " + uri.getHost());
            }
        }
    }

    private static void close(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
            // nothing useful to do
        }
    }
}
