package procomp;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition;
import com.tngtech.archunit.library.freeze.FreezingArchRule;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import procomp.core.common.Pii;
import procomp.core.common.Secret;

/**
 * Bytecode-level ArchUnit guardrail suite enforcing DMMF + FCIS + Hexagonal + Confidentiality +
 * Glossary rules.
 *
 * <p>Pre-existing brownfield violations are frozen via {@link FreezingArchRule} under {@code
 * config/archunit-freeze/} so all new and modified code is 100% compliant from Day 1 while legacy
 * debt burns down incrementally.
 */
@Tag("ring1")
@Execution(ExecutionMode.SAME_THREAD)
@AnalyzeClasses(packages = "procomp", importOptions = ImportOption.DoNotIncludeTests.class)
public class ArchUnitRulesTest {

    private static final Pattern AVOID_LINE = Pattern.compile("(?m)^-\\s+\\*\\*Avoid:\\*\\*\\s*(.+)$");
    private static final List<String> SENSITIVE_FIELD_TOKENS =
            List.of("secret", "password", "passwd", "apikey", "token", "ssn", "email");

    // 1. FCIS Purity: core/ has zero I/O, zero clocks, zero logging, zero outward dependencies.
    @ArchTest
    static final ArchRule coreHasZeroForbiddenDependencies = FreezingArchRule.freeze(noClasses()
            .that()
            .resideInAPackage("..core..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                    "..shell..",
                    "..platform..",
                    "..cli..",
                    "..web..",
                    "..tui..",
                    "java.io..",
                    "java.net..",
                    "java.nio.channels..",
                    "java.nio.file..",
                    "java.util.logging..",
                    "org.slf4j.."));

    @ArchTest
    static final ArchRule coreNeverCallsAmbientClocksOrEnv = noClasses()
            .that()
            .resideInAPackage("..core..")
            .should()
            .callMethod(Instant.class, "now")
            .orShould()
            .callMethod(System.class, "currentTimeMillis")
            .orShould()
            .callMethod(System.class, "nanoTime")
            .orShould()
            .callMethod(System.class, "getenv")
            .orShould()
            .callMethod(System.class, "getenv", String.class)
            .orShould()
            .callMethod(Math.class, "random");

    @ArchTest
    static final ArchRule coreFieldsAreImmutable = FreezingArchRule.freeze(fields()
            .that()
            .areDeclaredInClassesThat()
            .resideInAPackage("..core..")
            .and()
            .doNotHaveModifier(JavaModifier.SYNTHETIC)
            .should()
            .beFinal());

    // 2. Hexagonal Layering
    @ArchTest
    static final ArchRule shellNeverDependsOnAdaptersOrConsole = noClasses()
            .that()
            .resideInAPackage("..shell..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("..platform..", "..cli..", "..web..", "..tui..");

    @ArchTest
    static final ArchRule platformOnlyDependsOnPortsAndCore = noClasses()
            .that()
            .resideInAPackage("..platform..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("..cli..", "..web..", "..tui..");

    // 3. Bounded Context Isolation (sibling subdomains under core/*)
    @ArchTest
    static final ArchRule coreSubdomainsAreFreeOfCycles = slices()
            .matching("..core.(*)..")
            .should()
            .beFreeOfCycles();

    // 4. Algebraic Modeling: no Optional parameters or checked exceptions in core/
    @ArchTest
    static final ArchRule coreMethodsAvoidOptionalParameters = noMethods()
            .that()
            .areDeclaredInClassesThat()
            .resideInAPackage("..core..")
            .should()
            .haveRawParameterTypes(Optional.class);

    @ArchTest
    static final ArchRule coreMethodsDoNotDeclareCheckedExceptions = noMethods()
            .that()
            .areDeclaredInClassesThat()
            .resideInAPackage("..core..")
            .should()
            .declareThrowableOfType(Exception.class);

    // 5. Narrow Ports: every method on top-level shell/ports/* interfaces must have an active caller in shell/
    @ArchTest
    static final ArchRule portMethodsHaveActiveShellCallers = FreezingArchRule.freeze(methods()
            .that()
            .areDeclaredInClassesThat()
            .resideInAPackage("..shell.ports..")
            .and()
            .areDeclaredInClassesThat()
            .areInterfaces()
            .and()
            .areDeclaredInClassesThat()
            .areTopLevelClasses()
            .and()
            .arePublic()
            .should(new ArchCondition<>("be called by at least one class in ..shell..") {
                @Override
                public void check(JavaMethod method, ConditionEvents events) {
                    boolean called = method.getCallsOfSelf().stream()
                            .anyMatch(call -> call.getOriginOwner().getPackageName().contains(".shell")
                                    && !call.getOriginOwner().getPackageName().contains(".shell.ports"));
                    if (!called) {
                        events.add(SimpleConditionEvent.violated(
                                method, method.getFullName() + " has no active caller in ..shell.."));
                    }
                }
            }));

    // 6. Type-Level Confidentiality: Secret<T> / Pii<T> guardrails
    @ArchTest
    static final ArchRule sensitiveCoreFieldsMustUseSecretOrPii = fields()
            .that()
            .areDeclaredInClassesThat()
            .resideInAPackage("..core..")
            .and()
            .doNotHaveModifier(JavaModifier.SYNTHETIC)
            .should(new ArchCondition<JavaField>("wrap sensitive raw string/char/byte fields in Secret<T> or Pii<T>") {
                @Override
                public void check(JavaField field, ConditionEvents events) {
                    if (field.getOwner().isEquivalentTo(Secret.class)
                            || field.getOwner().isEquivalentTo(Pii.class)) {
                        return;
                    }
                    JavaClass rawType = field.getRawType();
                    boolean isRawSensitiveType = rawType.isEquivalentTo(String.class)
                            || rawType.isEquivalentTo(CharSequence.class)
                            || rawType.isEquivalentTo(char[].class)
                            || rawType.isEquivalentTo(byte[].class);
                    if (!isRawSensitiveType) {
                        return;
                    }
                    String lower = field.getName().toLowerCase(Locale.ROOT);
                    boolean looksSensitive = SENSITIVE_FIELD_TOKENS.stream().anyMatch(lower::contains);
                    if (looksSensitive) {
                        events.add(SimpleConditionEvent.violated(
                                field,
                                field.getFullName()
                                        + " looks sensitive and must be wrapped in Secret<T> or Pii<T>"));
                    }
                }
            });

    @ArchTest
    static final ArchRule secretRevealNeverCalledFromDiagnostics = noClasses()
            .that()
            .resideInAPackage("..diagnostics..")
            .should()
            .callMethod(Secret.class, "reveal");

    // 7. Ubiquitous Language: public type names must not use terms listed under Avoid in GLOSSARY.md
    @ArchTest
    static void publicTypesAvoidBannedGlossarySynonyms(JavaClasses classes) throws IOException {
        Set<String> banned = loadBannedGlossaryTerms(Path.of("GLOSSARY.md"));
        if (banned.isEmpty()) {
            return;
        }
        ArchRule rule = ArchRuleDefinition.classes()
                .that()
                .arePublic()
                .should(new ArchCondition<>("not use banned GLOSSARY.md synonyms " + banned) {
                    @Override
                    public void check(JavaClass javaClass, ConditionEvents events) {
                        String simpleName = javaClass.getSimpleName();
                        for (String term : banned) {
                            if (simpleName.contains(term)) {
                                events.add(SimpleConditionEvent.violated(
                                        javaClass,
                                        simpleName + " uses banned GLOSSARY.md synonym '" + term + "'"));
                            }
                        }
                    }
                });
        rule.check(classes);
    }

    // 8. Outward Humble Shell Guard (Two-Way Ratchet):
    // Keep shells and Driving Adapters free of scattered mutable domain fields.
    @ArchTest
    static final ArchRule shellAndAdaptersAvoidMutableFields = FreezingArchRule.freeze(fields()
            .that()
            .areDeclaredInClassesThat()
            .resideInAnyPackage("..shell..", "..cli..", "..web..", "..tui..")
            .and()
            .doNotHaveModifier(JavaModifier.SYNTHETIC)
            .should()
            .beFinal());

    @ArchTest
    static final ArchRule shellAndAdaptersAvoidMutableCollectionState = FreezingArchRule.freeze(fields()
            .that()
            .areDeclaredInClassesThat()
            .resideInAnyPackage("..shell..", "..cli..", "..web..", "..tui..")
            .and()
            .doNotHaveModifier(JavaModifier.SYNTHETIC)
            .and()
            .doNotHaveModifier(JavaModifier.STATIC)
            .should()
            .notHaveRawType(java.util.Map.class)
            .andShould()
            .notHaveRawType(java.util.Set.class)
            .andShould()
            .notHaveRawType(java.util.List.class));

    private static Set<String> loadBannedGlossaryTerms(Path glossaryPath) throws IOException {
        if (!Files.isRegularFile(glossaryPath)) {
            return Set.of();
        }
        String content = Files.readString(glossaryPath, StandardCharsets.UTF_8);
        Set<String> banned = new HashSet<>();
        Matcher matcher = AVOID_LINE.matcher(content);
        while (matcher.find()) {
            for (String raw : matcher.group(1).split(",")) {
                String cleaned = raw.replace("`", "").trim();
                if (!cleaned.isEmpty() && !cleaned.startsWith("<")) {
                    banned.add(cleaned);
                }
            }
        }
        return banned;
    }
}
