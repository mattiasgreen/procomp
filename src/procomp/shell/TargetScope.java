package procomp.shell;

import procomp.core.common.DomainError;
import procomp.core.common.Result;
import procomp.core.project.ProfileDefinition;
import procomp.core.project.Project;
import procomp.core.project.ServiceDefinition;
import procomp.core.routing.RoutingTable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Shared target-scope resolution and human-readable scope descriptions for batch operations
 * across {@code start}, {@code stop}, {@code restart}, {@code build}, and {@code git}.
 */
public final class TargetScope {

    private TargetScope() {}

    /**
     * Validates mutual exclusivity between explicit target names, {@code --profile}, and {@code --all}.
     */
    public static Result<procomp.core.common.Unit, DomainError> validateSelectors(
        String commandName,
        List<String> explicitTargets,
        boolean all,
        Optional<String> profile,
        boolean allowAllWithExplicit
    ) {
        if (profile.isPresent() && all) {
            return Result.err(DomainError.of(
                "INVALID_SCOPE_OPTIONS",
                "Profile scope and all-targets scope are mutually exclusive",
                Map.of("operation", commandName)
            ));
        }
        if (profile.isPresent() && !explicitTargets.isEmpty()) {
            return Result.err(DomainError.of(
                "INVALID_SCOPE_OPTIONS",
                "Profile scope cannot be combined with explicit targets",
                Map.of("operation", commandName, "profile", profile.get())
            ));
        }
        if (!allowAllWithExplicit && all && !explicitTargets.isEmpty()) {
            return Result.err(DomainError.of(
                "INVALID_SCOPE_OPTIONS",
                "All-targets scope cannot be combined with explicit targets",
                Map.of("operation", commandName)
            ));
        }
        return Result.ok(procomp.core.common.Unit.VALUE);
    }

    /**
     * Resolves a named {@code Profile}'s {@code LOCAL} {@code Service}s in deterministic {@code Project} order
     * without mutating the {@code Routing Table}.
     */
    public static Result<List<ServiceDefinition>, DomainError> resolveProfileServices(Project project, String profileName) {
        Objects.requireNonNull(project, "project must not be null");
        if (profileName == null || profileName.isBlank()) {
            return Result.err(DomainError.of("UNKNOWN_PROFILE", "Profile name must not be blank"));
        }
        Optional<ProfileDefinition> profileOpt = project.profile(profileName);
        if (profileOpt.isEmpty()) {
            return Result.err(DomainError.of(
                "UNKNOWN_PROFILE",
                "Unknown Profile '" + profileName + "' in project '" + project.name() + "'",
                Map.of("profile", profileName, "project", project.name())
            ));
        }
        Set<String> localSet = new LinkedHashSet<>(profileOpt.get().localServices());
        List<ServiceDefinition> services = new ArrayList<>(localSet.size());
        for (ServiceDefinition svc : project.services().values()) {
            if (localSet.contains(svc.name())) {
                services.add(svc);
            }
        }
        return Result.ok(List.copyOf(services));
    }

    /**
     * Returns the first {@code Profile} name whose {@code localServices} set exactly matches the current
     * {@code Routing Table}'s {@code LOCAL} services, or empty if none matches.
     */
    public static Optional<String> matchingProfileName(Project project, RoutingTable routing) {
        Objects.requireNonNull(project, "project must not be null");
        Objects.requireNonNull(routing, "routing must not be null");
        Set<String> currentLocals = new LinkedHashSet<>(routing.localServices());
        for (ProfileDefinition profile : project.profiles().values()) {
            Set<String> profileLocals = new LinkedHashSet<>(profile.localServices());
            if (profileLocals.equals(currentLocals)) {
                return Optional.of(profile.name());
            }
        }
        return Optional.empty();
    }

    /**
     * Formats a concise, human-readable scope description for CLI batch output.
     */
    public static String describeScope(
        Project project,
        RoutingTable routing,
        List<String> explicitTargets,
        boolean all,
        Optional<String> profile,
        int targetCount,
        String nounPlural
    ) {
        String countText = targetCount + " " + (targetCount == 1 ? singular(nounPlural) : nounPlural);
        if (profile.isPresent()) {
            return "Profile '" + profile.get() + "' (" + countText + ")";
        }
        if (!explicitTargets.isEmpty()) {
            return "Explicit selection (" + countText + ")";
        }
        if (all) {
            return "All " + nounPlural + " (" + countText + ")";
        }
        Optional<String> matched = matchingProfileName(project, routing);
        if (matched.isPresent()) {
            return "LOCAL slice (matches profile '" + matched.get() + "', " + countText + ")";
        }
        return "LOCAL slice (" + countText + ")";
    }

    private static String singular(String plural) {
        if ("repositories".equals(plural)) {
            return "repository";
        }
        if (plural.endsWith("s") && plural.length() > 1) {
            return plural.substring(0, plural.length() - 1);
        }
        return plural;
    }
}
