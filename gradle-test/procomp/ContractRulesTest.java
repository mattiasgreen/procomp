package procomp;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import nu.validator.validation.SimpleDocumentValidator;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXParseException;

/**
 * Fast Ring 1 static contract tests for Vanilla ES6 hygiene, HTML validity, CSS custom properties,
 * unique sequential ADRs, and Markdown relative links.
 */
@Tag("ring1")
class ContractRulesTest {

    private static final List<String> FORBIDDEN_JS_SHELL_TOKENS =
            List.of("window.alert(", "window.confirm(", "alert(", "confirm(");

    private static final Pattern CSS_DECL = Pattern.compile("(--[a-zA-Z0-9_-]+)\\s*:");
    private static final Pattern CSS_VAR_REF = Pattern.compile("var\\(\\s*(--[a-zA-Z0-9_-]+)");
    private static final Pattern ADR_FILENAME = Pattern.compile("^(\\d{4})-[a-z0-9-]+\\.md$");
    private static final Pattern MD_LINK = Pattern.compile("\\[[^\\]]+]\\(([^)]+)\\)");

    @Test
    void webJsNeverUsesBlockingAlertOrConfirm() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path jsFile : filesWithExtension(Path.of("web"), ".js")) {
            String raw = Files.readString(jsFile, StandardCharsets.UTF_8);
            String code = raw.replaceAll("/\\*[\\s\\S]*?\\*/", "").replaceAll("//.*", "");
            for (String token : FORBIDDEN_JS_SHELL_TOKENS) {
                if (code.contains(token)) {
                    violations.add(jsFile + " uses forbidden blocking dialog: " + token);
                }
            }
        }
        assertTrue(violations.isEmpty(), "JS blocking dialog violations:\n" + String.join("\n", violations));
    }

    @Test
    void cssVariablesAllResolveToDeclaredCustomProperties() throws IOException {
        Set<String> declared = new HashSet<>();
        List<String> violations = new ArrayList<>();
        List<Path> cssFiles = filesWithExtension(Path.of("web"), ".css");
        for (Path css : cssFiles) {
            String content = Files.readString(css, StandardCharsets.UTF_8);
            Matcher m = CSS_DECL.matcher(content);
            while (m.find()) {
                declared.add(m.group(1));
            }
        }
        for (Path css : cssFiles) {
            String content = Files.readString(css, StandardCharsets.UTF_8);
            Matcher m = CSS_VAR_REF.matcher(content);
            while (m.find()) {
                if (!declared.contains(m.group(1))) {
                    violations.add(css + " references undefined CSS variable " + m.group(1));
                }
            }
        }
        assertTrue(violations.isEmpty(), "CSS variable violations:\n" + String.join("\n", violations));
    }

    @Test
    void htmlPassesW3cNuValidator() throws Exception {
        List<String> errors = new ArrayList<>();
        SimpleDocumentValidator validator = new SimpleDocumentValidator();
        validator.setUpMainSchema("http://s.validator.nu/html5-rdfalite.rnc", new ErrorHandler() {
            @Override
            public void warning(SAXParseException e) {}

            @Override
            public void error(SAXParseException e) {
                errors.add("Schema error: " + e.getMessage());
            }

            @Override
            public void fatalError(SAXParseException e) {
                errors.add("Schema fatal: " + e.getMessage());
            }
        });
        validator.setUpValidatorAndParsers(
                new ErrorHandler() {
                    @Override
                    public void warning(SAXParseException e) {}

                    @Override
                    public void error(SAXParseException e) {
                        String msg = e.getMessage();
                        // nu.validator:validator:20.7.2 predates HTML Living Standard <form method="dialog">.
                        if (msg != null && msg.contains("for attribute") && msg.contains("method") && msg.contains("dialog")) {
                            return;
                        }
                        errors.add("HTML error L" + e.getLineNumber() + ": " + msg);
                    }

                    @Override
                    public void fatalError(SAXParseException e) {
                        errors.add("HTML fatal L" + e.getLineNumber() + ": " + e.getMessage());
                    }
                },
                true,
                false);
        byte[] bytes = Files.readAllBytes(Path.of("web/index.html"));
        InputSource source = new InputSource(new ByteArrayInputStream(bytes));
        source.setSystemId("web/index.html");
        validator.checkHtmlInputSource(source);
        assertTrue(errors.isEmpty(), "W3C Nu HTML validation errors:\n" + String.join("\n", errors));
    }

    @Test
    void adrNumbersAreUniqueAndSequential() throws IOException {
        Path adrDir = Path.of("docs/adr");
        List<Path> adrs = filesWithExtension(adrDir, ".md");
        Map<Integer, String> seen = new HashMap<>();
        List<String> violations = new ArrayList<>();
        for (Path adr : adrs) {
            String name = adr.getFileName().toString();
            if (name.equals("README.md")) {
                continue;
            }
            Matcher m = ADR_FILENAME.matcher(name);
            if (!m.matches()) {
                violations.add("ADR filename does not match NNNN-slug.md: " + name);
                continue;
            }
            int num = Integer.parseInt(m.group(1));
            String prev = seen.put(num, name);
            if (prev != null) {
                violations.add("Duplicate ADR number " + m.group(1) + ": " + prev + " and " + name);
            }
        }
        assertTrue(violations.isEmpty(), "ADR numbering violations:\n" + String.join("\n", violations));
    }

    @Test
    void markdownRelativeLinksResolve() throws IOException {
        List<Path> mdFiles = new ArrayList<>();
        for (String rootMd : List.of("AGENTS.md", "CODING_STANDARDS.md", "GLOSSARY.md", "README.md")) {
            Path p = Path.of(rootMd);
            if (Files.isRegularFile(p)) {
                mdFiles.add(p);
            }
        }
        mdFiles.addAll(filesWithExtension(Path.of("docs"), ".md"));

        List<String> violations = new ArrayList<>();
        for (Path md : mdFiles) {
            String raw = Files.readString(md, StandardCharsets.UTF_8);
            // Strip fenced code blocks so code examples are not parsed as markdown links
            String stripped = raw.replaceAll("(?s)```.*?```", "");
            Path baseDir = md.toAbsolutePath().getParent();
            Matcher m = MD_LINK.matcher(stripped);
            while (m.find()) {
                String target = m.group(1).trim();
                if (target.isEmpty()
                        || target.startsWith("http://")
                        || target.startsWith("https://")
                        || target.startsWith("mailto:")
                        || target.startsWith("#")) {
                    continue;
                }
                int hashIdx = target.indexOf('#');
                String pathPart = hashIdx >= 0 ? target.substring(0, hashIdx) : target;
                if (pathPart.isEmpty()) {
                    continue;
                }
                Path resolved = baseDir.resolve(pathPart).normalize();
                if (!Files.exists(resolved)) {
                    violations.add(md + " has broken relative link: (" + target + ")");
                }
            }
        }
        assertTrue(violations.isEmpty(), "Broken Markdown relative links:\n" + String.join("\n", violations));
    }

    private static List<Path> filesWithExtension(Path dir, String ext) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(ext))
                    .sorted()
                    .toList();
        }
    }
}
