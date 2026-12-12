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
        Selection selection,
        Nextcloud nextcloud,
        QuietHours quietHours,
        Processing processing
) {
    public record Inbox(boolean enabled, String sourceFolder, String targetFolderEndsWith, int maxFilesPerCycle) {
    }

    public record Selection(
            boolean newImagesFirst,
            int maxNewQueuePerFolder,
            Recency recency
    ) {
        public Selection {
            if (maxNewQueuePerFolder < 1) {
                throw new IllegalArgumentException("vogel-frame.selection.max-new-queue-per-folder muss mindestens 1 sein.");
            }
            if (recency == null) {
                throw new IllegalArgumentException("vogel-frame.selection.recency muss konfiguriert sein.");
            }
        }
    }

    public record Recency(boolean enabled, int recentPoolSize, int recentWeightPercent) {
        public Recency {
            if (recentPoolSize < 1) {
                throw new IllegalArgumentException("vogel-frame.selection.recency.recent-pool-size muss mindestens 1 sein.");
            }
            if (recentWeightPercent < 0 || recentWeightPercent > 100) {
                throw new IllegalArgumentException("vogel-frame.selection.recency.recent-weight-percent muss zwischen 0 und 100 liegen.");
            }
        }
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