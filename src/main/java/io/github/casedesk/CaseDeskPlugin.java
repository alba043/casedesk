package io.github.casedesk;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.regex.Pattern;

public final class CaseDeskPlugin extends JavaPlugin {
    static final String STAFF_PERMISSION = "casedesk.reports";
    private static final String REPORT_PERMISSION = "casedesk.report";
    private static final Map<String, String> ADMIN_PERMISSIONS = Map.of(
            "reload", "casedesk.reload",
            "resetcounter", "casedesk.resetcounter"
    );
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_]{1,16}");

    private final Map<UUID, Long> lastSubmission = new HashMap<>();
    private final Map<UUID, Object> pending = new HashMap<>();
    private ReportStore store;
    private ReportMenus menus;
    private CaseDeskConfig config;

    @Override
    public void onEnable() {
        try {
            saveDefaultConfig();
            config = loadSettings();
            store = new ReportStore(getDataFolder().toPath().resolve("reports.yml"));
        } catch (IOException | InvalidConfigurationException exception) {
            getLogger().log(Level.SEVERE, "Could not load config.yml or reports.yml. Disabling CaseDesk.", exception);
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        menus = new ReportMenus(this, store);
        Bukkit.getPluginManager().registerEvents(menus, this);
        updatePermissionMessages();
        Bukkit.getScheduler().runTaskTimer(this, this::pruneCooldowns, 1200L, 1200L);
    }

    private CaseDeskConfig loadSettings() throws IOException, InvalidConfigurationException {
        return new CaseDeskConfig(getDataFolder().toPath().resolve("config.yml"), getResource("config.yml"));
    }

    private void updatePermissionMessages() {
        Component denied = message("no-permission", Map.of());
        for (String command : List.of("report", "reports", "casedesk")) {
            getCommand(command).permissionMessage(denied);
        }
    }

    @Override
    public void onDisable() {
        if (menus != null) {
            menus.closeAll();
        }
        pending.clear();
        lastSubmission.clear();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equals("casedesk")) {
            runAdminCommand(sender, label, args);
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage(message("players-only", Map.of()));
            return true;
        }
        if (command.getName().equals("reports")) {
            menus.openDashboard(player);
        } else {
            report(player, args);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        String prefix = args[0].toLowerCase(Locale.ROOT);
        if (command.getName().equals("casedesk")) {
            return adminActions(sender).stream().filter(action -> action.startsWith(prefix)).toList();
        }
        if (!(sender instanceof Player player) || !command.getName().equals("report")
                || !player.hasPermission(REPORT_PERMISSION)) {
            return List.of();
        }
        return Bukkit.getOnlinePlayers().stream()
                .filter(target -> !target.equals(player) && player.canSee(target))
                .map(Player::getName)
                .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
    }

    private void runAdminCommand(CommandSender sender, String label, String[] args) {
        String action = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
        String permission = ADMIN_PERMISSIONS.get(action);
        if (permission == null) {
            sender.sendMessage(message("admin-usage", Map.of("command", label, "actions", String.join("|", adminActions(sender)))));
            return;
        }
        if (!sender.hasPermission(permission)) {
            sender.sendMessage(message("no-permission", Map.of()));
            return;
        }

        try {
            if (action.equals("reload")) {
                saveDefaultConfig();
                CaseDeskConfig nextConfig = loadSettings();
                store.reload();
                pruneCooldowns();
                config = nextConfig;
                updatePermissionMessages();
                menus.closeAll();
                sender.sendMessage(message("reloaded", Map.of()));
            } else {
                int removed = store.reports().size();
                store.reset();
                pending.clear();
                menus.closeAll();
                getLogger().info(sender.getName() + " reset the report counter and cleared " + removed + " report(s).");
                sender.sendMessage(message("counter-reset", Map.of("count", removed)));
            }
        } catch (IOException | InvalidConfigurationException exception) {
            getLogger().log(Level.SEVERE, "Could not " + action + " CaseDesk reports.", exception);
            sender.sendMessage(message("admin-error", Map.of()));
        }
    }

    private static List<String> adminActions(CommandSender sender) {
        return ADMIN_PERMISSIONS.entrySet().stream()
                .filter(entry -> sender.hasPermission(entry.getValue()))
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
    }

    private void report(Player player, String[] args) {
        UUID reporterId = player.getUniqueId();
        long remaining = cooldownRemaining(reporterId);
        if (remaining > 0) {
            error(player, "cooldown", Map.of("seconds", Math.ceilDiv(remaining, TimeUnit.SECONDS.toNanos(1))));
            return;
        }
        if (args.length == 0) {
            error(player, "report-usage", Map.of());
            return;
        }
        String reason = String.join(" ", Arrays.copyOfRange(args, 1, args.length)).strip();
        if (reason.isEmpty()) {
            error(player, "missing-reason", Map.of());
            return;
        }

        String name = args[0];
        if (!USERNAME.matcher(name).matches()) {
            error(player, "invalid-player", Map.of());
            return;
        }
        if (player.getName().equalsIgnoreCase(name)) {
            error(player, "self-report", Map.of());
            return;
        }
        if (pending.containsKey(reporterId)) {
            error(player, "pending-report", Map.of());
            return;
        }

        OfflinePlayer accused = Bukkit.getPlayerExact(name);
        if (accused == null) {
            accused = Bukkit.getOfflinePlayerIfCached(name);
        }
        if (accused != null) {
            fileReport(player, accused.getUniqueId(), accused.getName() == null ? name : accused.getName(), reason);
            return;
        }

        Object submission = new Object();
        pending.put(reporterId, submission);
        Bukkit.createProfileExact(null, name).update().whenComplete((profile, failure) -> {
            if (!isEnabled()) {
                return;
            }
            Bukkit.getScheduler().runTask(this, () -> {
                if (!pending.remove(reporterId, submission) || !player.isOnline() || !player.hasPermission(REPORT_PERMISSION)) {
                    return;
                }
                if (failure != null) {
                    error(player, "lookup-error", Map.of());
                } else if (profile.getId() == null) {
                    error(player, "player-not-found", Map.of("player", name));
                } else {
                    fileReport(player, profile.getId(), profile.getName() == null ? name : profile.getName(), reason);
                }
            });
        });
    }

    private void fileReport(Player player, UUID accusedId, String accused, String reason) {
        UUID reporterId = player.getUniqueId();
        if (accusedId.equals(reporterId)) {
            error(player, "self-report", Map.of());
            return;
        }

        Report report;
        try {
            report = store.create(accusedId, accused, reporterId, player.getName(), reason);
        } catch (IOException exception) {
            saveError(player, exception);
            return;
        }

        if (config.cooldownSeconds() > 0) {
            lastSubmission.put(reporterId, System.nanoTime());
        }
        player.sendMessage(message("submitted", Map.of("accused", accused, "id", report.id())));
        sound(player, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.2f);
        notifyStaff(message("new-report", Map.of("id", report.id(), "accused", accused,
                "reporter", player.getName(), "reason", reason)), true);
    }

    private long cooldownRemaining(UUID reporter) {
        Long submittedAt = lastSubmission.get(reporter);
        return submittedAt == null ? 0 : TimeUnit.SECONDS.toNanos(config.cooldownSeconds()) - (System.nanoTime() - submittedAt);
    }

    private void pruneCooldowns() {
        long now = System.nanoTime();
        long cooldown = TimeUnit.SECONDS.toNanos(config.cooldownSeconds());
        lastSubmission.values().removeIf(submittedAt -> now - submittedAt >= cooldown);
    }

    void notifyStaff(Component message, boolean ring) {
        for (Player staff : Bukkit.getOnlinePlayers()) {
            if (staff.hasPermission(STAFF_PERMISSION)) {
                staff.sendMessage(message);
                if (ring) {
                    sound(staff, Sound.BLOCK_NOTE_BLOCK_BELL, 1.0f);
                }
            }
        }
    }

    void saveError(Player player, IOException exception) {
        getLogger().log(Level.SEVERE, "Could not save reports.yml", exception);
        error(player, "save-error", Map.of());
    }

    void error(Player player, String key, Map<String, ?> placeholders) {
        player.sendMessage(message(key, placeholders));
        sound(player, Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f);
    }

    static void sound(Player player, Sound sound, float pitch) {
        player.playSound(player.getLocation(), sound, 1.0f, pitch);
    }

    Component message(String key, Map<String, ?> placeholders) {
        return config.text("messages." + key, placeholders);
    }

    Component menuText(String key, Map<String, ?> placeholders) {
        return config.text("menus." + key, placeholders);
    }
}
