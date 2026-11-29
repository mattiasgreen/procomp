package procomp.shell.ports;

import procomp.core.diagnostics.DiagnosticEvent;

import java.util.Objects;

/**
 * Modality-supplied callback receiving progress updates, streamed log output, and structured diagnostics
 * from shell use cases.
 */
public interface ProgressObserver {

    void onEvent(ProgressEvent event);

    default boolean diagnosticsEnabled() {
        return false;
    }

    default String runId() {
        return "run";
    }

    default void emit(DiagnosticEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        onEvent(new ProgressEvent.StructuredDiagnostic(event));
    }

    default void diagnostic(DiagnosticCategory category, String message) {
        if (diagnosticsEnabled()) {
            onEvent(new ProgressEvent.Diagnostic(category, message));
        }
    }

    static ProgressObserver noop() {
        return event -> {};
    }

    enum DiagnosticCategory {
        CONFIG("config"),
        DISCOVERY("discovery"),
        PROCESS("process"),
        GATEWAY("gateway");

        private final String label;

        DiagnosticCategory(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        public procomp.core.diagnostics.DiagnosticCategory toCore() {
            return switch (this) {
                case CONFIG -> procomp.core.diagnostics.DiagnosticCategory.CONFIG;
                case DISCOVERY -> procomp.core.diagnostics.DiagnosticCategory.DISCOVERY;
                case PROCESS -> procomp.core.diagnostics.DiagnosticCategory.PROCESS;
                case GATEWAY -> procomp.core.diagnostics.DiagnosticCategory.GATEWAY;
            };
        }
    }

    sealed interface ProgressEvent permits
        ProgressEvent.StatusMessage,
        ProgressEvent.LogLine,
        ProgressEvent.Diagnostic,
        ProgressEvent.StructuredDiagnostic {

        record StatusMessage(String target, String message) implements ProgressEvent {
            public StatusMessage {
                Objects.requireNonNull(target);
                Objects.requireNonNull(message);
            }
        }

        record LogLine(String service, boolean stderr, String line) implements ProgressEvent {
            public LogLine {
                Objects.requireNonNull(service);
                Objects.requireNonNull(line);
            }
        }

        record Diagnostic(DiagnosticCategory category, String message) implements ProgressEvent {
            public Diagnostic {
                Objects.requireNonNull(category);
                Objects.requireNonNull(message);
            }
        }

        record StructuredDiagnostic(DiagnosticEvent event) implements ProgressEvent {
            public StructuredDiagnostic {
                Objects.requireNonNull(event);
            }
        }
    }
}
