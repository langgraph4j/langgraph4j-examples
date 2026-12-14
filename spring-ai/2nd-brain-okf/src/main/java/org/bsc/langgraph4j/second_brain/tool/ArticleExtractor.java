package org.bsc.langgraph4j.second_brain.tool;


import java.io.IOException;

import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.WriteLimitReachedException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.ReadabilityMetadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.html.JSoupParser;
import org.apache.tika.parser.html.JsoupFilter;
import org.apache.tika.parser.html.ReadabilityJsoupFilter;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.ToMarkdownContentHandler;
import org.apache.tika.sax.WriteOutContentHandler;
import org.xml.sax.SAXException;

/** HTML bytes to main-content Markdown (Tika 4.3+, Java 17+). */
public final class ArticleExtractor {

    public sealed interface Result {
        record Article(String title, String published, String markdown, boolean truncated)
                implements Result {}

        record NoArticle(String status) implements Result {}
    }

    private static final int MAX_CHARS = 20_000; // protects the model's context window

    private final JSoupParser parser = new JSoupParser();
    private final JsoupFilter readability = new ReadabilityJsoupFilter();

    public Result extract(PageFetcher.Page page)
            throws IOException, SAXException, TikaException {
        var metadata = new Metadata();
        metadata.set(HttpHeaders.CONTENT_TYPE, page.contentType());
        metadata.set(HttpHeaders.CONTENT_LOCATION, page.uri().toString()); // resolves relative links

        var context = new ParseContext();
        context.set(JsoupFilter.class, readability);

        var markdown = new ToMarkdownContentHandler();
        var handler = new WriteOutContentHandler(new BodyContentHandler(markdown), MAX_CHARS);

        boolean truncated = false;
        try (var stream = TikaInputStream.get(page.body())) {
            parser.parse(stream, handler, metadata, context);
        } catch (SAXException e) {
            if (!WriteLimitReachedException.isWriteLimitReached(e)) {
                throw e;
            }
            truncated = true;
            markdown.writePartialContentIfUnfinished();
        }

        // Anything but "extracted" means Tika emitted the whole page, menus included
        String status = metadata.get(ReadabilityMetadata.STATUS);
        if (!ReadabilityMetadata.STATUS_EXTRACTED.equals(status)) {
            return new Result.NoArticle(status);
        }
        return new Result.Article(
                metadata.get(ReadabilityMetadata.TITLE),
                metadata.get(ReadabilityMetadata.PUBLISHED_TIME),
                markdown.toString().strip(),
                truncated);
    }
}
