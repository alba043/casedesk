package io.github.casedesk;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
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
    private static final String REPORT_PREFIX = "&6&l⚑ REPORT&r &8• &f";
    private static final String ERROR_PREFIX = "&c&l⚠ ERROR&r &8• &f";
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final long COOLDOWN = TimeUnit.SECONDS.toNanos(15);

    private final Map<UUID, Long> lastSubmission = new HashMap<>();
    private final Map<UUID, Object> pending = new HashMap<>();
    private ReportStore store;
    private ReportMenus menus;

    @Override
    public void onEnable() {
        try {
            store = new ReportStore(getDataFolder().toPath().resolve("reports.yml"));
        } catch (IOException | InvalidConfigurationException exception) {
            getLogger().log(Level.SEVERE, "Could not load reports.yml. Disabling CaseDesk.", exception);
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        menus = new ReportMenus(this, store);
        Bukkit.getPluginManager().registerEvents(menus, this);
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
            sender.sendMessage("This command is only available to players.");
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
            sender.sendMessage("Usage: /" + label + " <" + String.join("|", adminActions(sender)) + ">");
            return;
        }
        if (!sender.hasPermission(permission)) {
            sender.sendMessage(text(ERROR_PREFIX + "You do not have permission to use this command."));
            return;
        }

        try {
            if (action.equals("reload")) {
                store.reload();
                menus.closeAll();
                sender.sendMessage(text("&aCaseDesk reports reloaded."));
            } else {
                int removed = store.reports().size();
                store.reset();
                pending.clear();
                menus.closeAll();
                getLogger().info(sender.getName() + " reset the report counter and cleared " + removed + " report(s).");
                sender.sendMessage(text("&aCleared " + removed + " report(s). The next ticket will be #1."));
            }
        } catch (IOException | InvalidConfigurationException exception) {
            getLogger().log(Level.SEVERE, "Could not " + action + " CaseDesk reports.", exception);
            sender.sendMessage(text(ERROR_PREFIX + "The operation failed. See the server log for details."));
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
        Long submittedAt = lastSubmission.get(reporterId);
        if (submittedAt != null && System.nanoTime() - submittedAt < COOLDOWN) {
            error(player, "Please wait 15 seconds before reporting again.");
            return;
        }
        if (args.length == 0) {
            error(player, "Usage: &c/report <player> <reason>");
            return;
        }
        String reason = String.join(" ", Arrays.copyOfRange(args, 1, args.length)).strip();
        if (reason.isEmpty()) {
            error(player, "Please give a clear reason for the report.");
            return;
        }

        String name = args[0];
        if (!USERNAME.matcher(name).matches()) {
            error(player, "Enter a valid Minecraft player name.");
            return;
        }
        if (player.getName().equalsIgnoreCase(name)) {
            error(player, "You cannot report yourself.");
            return;
        }
        if (pending.containsKey(reporterId)) {
            error(player, "Your previous report is still being processed.");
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
                    error(player, "Player lookup failed. Please try again.");
                } else if (profile.getId() == null) {
                    error(player, "Could not find player &b" + name + "&f.");
                } else {
                    fileReport(player, profile.getId(), profile.getName() == null ? name : profile.getName(), reason);
                }
            });
        });
    }

    private void fileReport(Player player, UUID accusedId, String accused, String reason) {
        UUID reporterId = player.getUniqueId();
        if (accusedId.equals(reporterId)) {
            error(player, "You cannot report yourself.");
            return;
        }

        Report report;
        try {
            report = store.create(accusedId, accused, reporterId, player.getName(), reason);
        } catch (IOException exception) {
            saveError(player, exception);
            return;
        }

        long submittedAt = System.nanoTime();
        lastSubmission.put(reporterId, submittedAt);
        Bukkit.getScheduler().runTaskLater(this, () -> lastSubmission.remove(reporterId, submittedAt), 300L);
        player.sendMessage(text("&a✔ &fYour report against &b" + accused + " &fhas been filed (&e#" + report.id() + "&f)."));
        sound(player, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.2f);
        notifyStaff(withReason(REPORT_PREFIX + "New ticket &b#" + report.id() + " &fagainst &c" + accused
                + " &fby &b" + player.getName() + "&f: &7", reason), true);
    }

    void notifyStaff(String message) {
        notifyStaff(text(REPORT_PREFIX + message), false);
    }

    private void notifyStaff(Component message, boolean ring) {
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
        error(player, "Could not save the report. Please try again.");
    }

    static void error(Player player, String message) {
        player.sendMessage(text(ERROR_PREFIX + message));
        sound(player, Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f);
    }

    static void sound(Player player, Sound sound, float pitch) {
        player.playSound(player.getLocation(), sound, 1.0f, pitch);
    }

    static Component text(String message) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(message);
    }

    static Component withReason(String prefix, String reason) {
        return text(prefix + "%reason%").replaceText(builder ->
                builder.matchLiteral("%reason%").replacement(Component.text(reason)));
    }
}
