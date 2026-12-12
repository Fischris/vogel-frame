package dev.fischmann.vogelframe.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.LocalTime;

@ConfigurationProperties(prefix = "vogel-frame")
public record FrameProperties(
        String apiToken,
        String dataDir,
        long pollIntervalMs,
        int refreshIntervalMinutes,
        int minRefreshCooldownSeconds,
        int defaultWeight,
        String priorityFolderRegex,
        Inbox inbox,
        Nextcloud nextcloud,
        QuietHours quietHours,
        Processing processing
) {
    public record Inbox(boolean enabled, String sourceFolder, String targetFolderEndsWith, int maxFilesPerCycle) {
    }

    public record Nextcloud(String url, String user, String password, String basePath) {
    }

    public record QuietHours(boolean enabled, String start, String end) {
        public boolean isActiveNow() {
            if (!enabled) {
                return false;
            }
            LocalTime now = LocalTime.now();
            LocalTime startTime = parseTime(start);
            LocalTime endTime = parseTime(end);
            if (!startTime.isAfter(endTime)) {
                return !now.isBefore(startTime) && now.isBefore(endTime);
            }
            return !now.isBefore(startTime) || now.isBefore(endTime);
        }

        private static LocalTime parseTime(String value) {
            String[] parts = value.trim().split(":");
            return LocalTime.of(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
        }
    }

    public record Processing(
            int width,
            int height,
            double sCurveStrength,
            double colorBoost,
            double autocontrastCutoff,
            double sharpness,
            double ditherStrength
    ) {
    }
}