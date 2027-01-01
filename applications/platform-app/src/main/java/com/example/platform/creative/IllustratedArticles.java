package com.example.platform.creative;

import com.example.platform.artifact.app.*;
import com.example.platform.artifact.contract.CreativeAsset.Pin;
import com.example.platform.identity.api.project.ProjectReadQuery;
import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static com.example.platform.creative.ProjectCreativeVersions.Kind.*;

/** Independently versioned text and a pinned project image. Never initializes a timeline. */
@Service
@Transactional
public class IllustratedArticles {
    @io.swagger.v3.oas.annotations.media.Schema(name = "ArticleImage")
    public record Image(String artifactId, String digest, int labelVersion) {
        public Image {
            if (artifactId == null || digest == null || labelVersion < 0) throw new IllegalArgumentException("Image required");
            new ArtifactId(artifactId);
            ContentDigest.sha256(digest);
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name = "ArticleDocument")
    public record Document(String title, List<String> paragraphs, Image image) {
        public Document {
            if (image == null) throw new IllegalArgumentException("Provide a project image");
            validateText(title, paragraphs);
            paragraphs = List.copyOf(paragraphs);
        }

        static void validateText(String title, List<String> paragraphs) {
            if (title == null || title.isBlank() || title.length() > 120 || paragraphs == null
                    || paragraphs.isEmpty() || paragraphs.size() > 100
                    || paragraphs.stream().anyMatch(p -> !RevisionText.valid(p, RevisionText.TEXT_LIMIT)))
                throw new IllegalArgumentException("Provide a title, paragraphs and a project image");
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name = "ArticleEdit")
    public record Edit(UUID articleId, int prior, Document document) {}
    @io.swagger.v3.oas.annotations.media.Schema(name = "ArticleReceipt")
    public record Receipt(String intent, Pin revision, DocumentArtifacts.DocumentDelivery delivery) {}
    @io.swagger.v3.oas.annotations.media.Schema(name = "ArticleEdition")
    public record Edition(Pin revision, Document document, List<String> labels, int currentLabelVersion) {}
    @io.swagger.v3.oas.annotations.media.Schema(name = "ArticleUse")
    public record Use(Pin article, String title, int labelVersion, int latest, String reason) {}

    private final TimelineProjectAuthorizationService access;
    private final ProjectCreativeVersions versions;
    private final ProjectReadQuery projects;
    private final ProjectSources sources;
    private final ArtifactContentRead content;
    private final ArtifactSourceFactsQuery facts;
    private final DocumentArtifacts artifacts;

    public IllustratedArticles(TimelineProjectAuthorizationService access, ProjectCreativeVersions versions,
                               ProjectReadQuery projects, ProjectSources sources, ArtifactContentRead content,
                               ArtifactSourceFactsQuery facts, DocumentArtifacts artifacts) {
        this.access = access;
        this.versions = versions;
        this.projects = projects;
        this.sources = sources;
        this.content = content;
        this.facts = facts;
        this.artifacts = artifacts;
    }

    private String workspace(String tenant, String project) {
        var p = projects.getProject(tenant, project);
        if (!tenant.equals(p.tenantId()) || !project.equals(p.id()) || p.workspaceId() == null
                || !"ACTIVE".equals(p.status())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return p.workspaceId();
    }

    public List<ProjectCreativeVersions.Entry> history(String tenant, String project) {
        access.requireRead(tenant, project);
        return versions.allVersions(tenant, project, ARTICLE);
    }

    void requireImage(String tenant, String project, Image image) {
        var info = facts.find(tenant, project, new ArtifactId(image.artifactId()), ContentDigest.sha256(image.digest()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (info.streams().stream().noneMatch(s -> s.stillImage()))
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Use a project JPEG");
    }

    public Edition open(String tenant, String project, Pin pin) {
        var doc = versions.read(tenant, project, ARTICLE, pin, Document.class);
        var image = doc.image();
        requireImage(tenant, project, image);
        return new Edition(pin, doc, sources.labelsAt(tenant, project, image.artifactId(), image.digest(), image.labelVersion()),
                sources.currentVersion(tenant, project, image.artifactId(), image.digest()));
    }

    public List<Use> affected(String tenant, String project, String artifactId, String digest) {
        access.requireRead(tenant, project);
        int latest = sources.currentVersion(tenant, project, artifactId, digest);
        return versions.heads(tenant, project, ARTICLE).stream().map(entry -> {
            var doc = versions.read(tenant, project, ARTICLE, entry.pin(), Document.class);
            var pin = doc.image();
            if (!pin.artifactId().equals(artifactId) || !pin.digest().equals(digest)) return null;
            return new Use(entry.pin(), doc.title(), pin.labelVersion(), latest,
                    latest > pin.labelVersion() ? "IMAGE_LABELS_CHANGED" : "PINNED_IMAGE");
        }).filter(Objects::nonNull).toList();
    }

    private UUID operation(String tenant, String project, UUID key) {
        var actor = access.requireWrite(tenant, project);
        var tuple = List.of("article-command.v1", tenant, workspace(tenant, project), project, actor.actorId(), key.toString());
        return UUID.nameUUIDFromBytes(ReviewedContent.fingerprint(tuple).getBytes(StandardCharsets.UTF_8));
    }

    private Receipt replay(String tenant, String project, UUID operation, String intent) {
        versions.lockCreativeCommand(operation);
        var prior = versions.versions(tenant, project, ARTICLE_RECEIPT, operation);
        if (prior.isEmpty()) return null;
        var saved = versions.read(tenant, project, ARTICLE_RECEIPT, prior.getFirst().pin(), Receipt.class);
        if (!intent.equals(saved.intent())) throw new ResponseStatusException(HttpStatus.CONFLICT, "Operation ID already used");
        return saved;
    }

    private Receipt record(String tenant, String project, UUID operation, Receipt result) {
        versions.save(tenant, project, ARTICLE_RECEIPT, operation, 0, "Article receipt", result);
        return result;
    }

    public Receipt save(String tenant, String project, UUID key, Edit edit) {
        var operation = operation(tenant, project, key);
        if (edit.articleId() == null || edit.document() == null) throw new IllegalArgumentException("Article required");
        var intent = ReviewedContent.fingerprint(List.of("edit.v1", edit));
        var doc = edit.document();
        var image = doc.image();
        requireImage(tenant, project, image);
        sources.labelsAt(tenant, project, image.artifactId(), image.digest(), image.labelVersion());
        var previous = replay(tenant, project, operation, intent);
        if (previous != null) return previous;
        var pin = versions.save(tenant, project, ARTICLE, edit.articleId(), edit.prior(), doc.title(), doc);
        return record(tenant, project, operation, new Receipt(intent, pin, null));
    }

    public Receipt export(String tenant, String project, UUID key, Pin pin) {
        var operation = operation(tenant, project, key);
        String intent = ReviewedContent.fingerprint(List.of("article.html.v1", pin));
        var edition = open(tenant, project, pin);
        var previous = replay(tenant, project, operation, intent);
        if (previous != null) return previous;
        var source = edition.document().image();
        var scope = new ArtifactProjectScope(tenant, project);
        var id = new ArtifactId(source.artifactId());
        var jpeg = content.readProjectSourceArtifact(scope, id);
        if (!"image/jpeg".equals(jpeg.contentType()) || !source.digest().equals(jpeg.digest().canonicalValue()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Pinned image unavailable");
        var delivery = artifacts.publish(scope, workspace(tenant, project), id, pin.contentDigest(),
                "article-" + operation, html(edition, jpeg.bytes()));
        return record(tenant, project, operation, new Receipt(intent, pin, delivery));
    }

    Receipt exportReceipt(String tenant, String project, UUID key) {
        var operation = operation(tenant, project, key);
        var prior = versions.versions(tenant, project, ARTICLE_RECEIPT, operation);
        return prior.isEmpty() ? null : versions.read(tenant, project, ARTICLE_RECEIPT, prior.getFirst().pin(), Receipt.class);
    }

    public byte[] download(String tenant, String project, UUID key) {
        var receipt = exportReceipt(tenant,project,key);
        if (receipt == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (receipt.delivery() == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        open(tenant, project, receipt.revision());
        return artifacts.download(new ArtifactProjectScope(tenant, project), receipt.delivery());
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    static byte[] html(Edition edition, byte[] jpeg) {
        var doc = edition.document();
        var pin = edition.revision();
        String body = doc.paragraphs().stream().map(s -> "<p>" + escape(s) + "</p>").collect(Collectors.joining("\n"));
        return """
                <!doctype html><html lang="zh"><head><meta charset="utf-8">
                <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>%1$s</title><style>body{max-width:42rem;margin:3rem auto;padding:0 1rem;font:18px/1.7 serif;color:#1e2926}
                img{max-width:100%%}figure{margin:1em 0}p{white-space:pre-wrap}footer{font:12px/1.6 monospace;overflow-wrap:anywhere}</style></head>
                <body><article><h1>%1$s</h1><figure><img alt="%1$s" src="data:image/jpeg;base64,%2$s">
                <figcaption>%3$s</figcaption></figure>%4$s
                <footer>ARTICLE %5$s · v%6$d · SHA-256 %7$s<br>IMAGE %8$s · SHA-256 %9$s · labels v%10$d · article.html.v1</footer>
                </article></body></html>
                """.formatted(escape(doc.title()), Base64.getEncoder().encodeToString(jpeg),
                        escape(String.join(" · ", edition.labels())), body, pin.assetId(), pin.version(),
                        pin.contentDigest(), escape(doc.image().artifactId()), doc.image().digest(), doc.image().labelVersion())
                .getBytes(StandardCharsets.UTF_8);
    }
}
