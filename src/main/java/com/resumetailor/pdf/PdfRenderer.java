package com.resumetailor.pdf;

import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import com.resumetailor.domain.model.Profile;
import com.resumetailor.domain.model.ResumeContent;
import com.resumetailor.domain.resume.OnePageFitter;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

/** HTML → PDF with OpenHTMLtoPDF (selectable text, no browser), plus page counting and text extraction. */
@Component
public class PdfRenderer {

    public byte[] render(String xhtml) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PdfRendererBuilder builder = new PdfRendererBuilder();
            builder.useFastMode();
            builder.withHtmlContent(xhtml, null);
            builder.toStream(out);
            builder.run();
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static int pages(byte[] pdf) {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            return doc.getNumberOfPages();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String text(byte[] pdf) {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            return stripper.getText(doc);
        } catch (IOException e) {
            throw new IllegalArgumentException("Not a readable PDF", e);
        }
    }

    /** Fits the content to one page and renders it. */
    public Rendered renderFitted(Profile profile, ResumeContent content) {
        OnePageFitter.Fit fit = OnePageFitter.fit(content, c -> pages(render(ResumeHtml.render(profile, c))));
        String html = ResumeHtml.render(profile, fit.content());
        return new Rendered(html, render(html), fit);
    }

    public record Rendered(String html, byte[] pdf, OnePageFitter.Fit fit) {
    }
}
