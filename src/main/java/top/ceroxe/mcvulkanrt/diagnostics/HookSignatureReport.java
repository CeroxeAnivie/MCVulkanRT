package top.ceroxe.mcvulkanrt.diagnostics;

import java.util.List;
import java.util.Objects;

public record HookSignatureReport(List<HookSignatureReport.Entry> entries) {
    public HookSignatureReport {
        entries = List.copyOf(Objects.requireNonNull(entries, "entries"));
    }

    public boolean allPresent() {
        return entries.stream().allMatch(Entry::present);
    }

    public String summary() {
        long present = entries.stream().filter(Entry::present).count();
        String failures = entries.stream()
                .filter(entry -> !entry.present())
                .map(entry -> entry.label() + "=" + entry.detail())
                .reduce((left, right) -> left + "; " + right)
                .orElse("none");

        return "present=" + present + "/" + entries.size() + ", missing=" + failures;
    }

    public record Entry(String label, String owner, String method, boolean present, String detail) {
        public Entry {
            label = Objects.requireNonNull(label, "label");
            owner = Objects.requireNonNull(owner, "owner");
            method = Objects.requireNonNull(method, "method");
            detail = Objects.requireNonNull(detail, "detail");
        }
    }
}
