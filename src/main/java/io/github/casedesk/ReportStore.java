package io.github.casedesk;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

final class ReportStore {
    private final Path file;
    private Map<Long, Report> reports = new LinkedHashMap<>();
    private long counter;

    ReportStore(Path file) throws IOException, InvalidConfigurationException {
        this.file = file;
        reload();
    }

    void reload() throws IOException, InvalidConfigurationException {
        if (Files.notExists(file)) {
            reports = new LinkedHashMap<>();
            counter = 0;
            return;
        }

        YamlConfiguration data = new YamlConfiguration();
        data.load(file.toFile());
        long loadedCounter = data.getLong("last-id");
        Map<Long, Report> loadedReports = new LinkedHashMap<>();
        ConfigurationSection section = data.getConfigurationSection("reports");
        if (section == null && data.contains("reports")) {
            throw new InvalidConfigurationException("reports must be a mapping");
        }

        for (String key : section == null ? Collections.<String>emptySet() : section.getKeys(false)) {
            try {
                long id = Long.parseLong(key);
                ConfigurationSection entry = Objects.requireNonNull(section.getConfigurationSection(key));
                Report report = new Report(id,
                        UUID.fromString(field(entry, "accused-id")), field(entry, "accused"),
                        UUID.fromString(field(entry, "reporter-id")), field(entry, "reporter"),
                        field(entry, "reason"), Report.Status.valueOf(field(entry, "status")),
                        entry.getString("assigned"), Instant.parse(field(entry, "filed-at")));
                loadedReports.put(id, report);
                loadedCounter = Math.max(loadedCounter, id);
            } catch (RuntimeException exception) {
                throw new InvalidConfigurationException("Invalid report entry " + key, exception);
            }
        }
        reports = loadedReports;
        counter = loadedCounter;
    }

    private static String field(ConfigurationSection entry, String key) {
        return Objects.requireNonNull(entry.getString(key), key);
    }

    Map<Long, Report> reports() {
        return Collections.unmodifiableMap(reports);
    }

    Report create(UUID accusedId, String accused, UUID reporterId, String reporter, String reason) throws IOException {
        Report report = new Report(counter + 1, accusedId, accused, reporterId, reporter,
                reason, Report.Status.OPEN, null, Instant.now());
        saveReport(report);
        return report;
    }

    void saveReport(Report report) throws IOException {
        Map<Long, Report> next = new LinkedHashMap<>(reports);
        next.put(report.id(), report);
        save(next, Math.max(counter, report.id()));
    }

    void delete(long id) throws IOException {
        Map<Long, Report> next = new LinkedHashMap<>(reports);
        next.remove(id);
        save(next, counter);
    }

    void reset() throws IOException {
        save(new LinkedHashMap<>(), 0);
    }

    private void save(Map<Long, Report> next, long lastId) throws IOException {
        YamlConfiguration data = new YamlConfiguration();
        data.set("last-id", lastId);
        ConfigurationSection entries = data.createSection("reports");
        for (Report report : next.values()) {
            ConfigurationSection entry = entries.createSection(Long.toString(report.id()));
            entry.set("accused-id", report.accusedId().toString());
            entry.set("accused", report.accused());
            entry.set("reporter-id", report.reporterId().toString());
            entry.set("reporter", report.reporter());
            entry.set("reason", report.reason());
            entry.set("status", report.status().name());
            entry.set("assigned", report.assigned());
            entry.set("filed-at", report.filedAt().toString());
        }

        Path directory = Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(directory, "reports-", ".yml.tmp");
        try {
            data.save(temporary.toFile());
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        reports = next;
        counter = lastId;
    }
}
