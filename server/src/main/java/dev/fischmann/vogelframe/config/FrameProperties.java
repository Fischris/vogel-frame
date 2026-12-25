package dev.fischmann.vogelframe.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.time.LocalTime;
import java.time.ZoneId;

@ConfigurationProperties(prefix = "vogel-frame")
public record FrameProperties(
        String apiToken,
        String cameraApiToken,
        Camera camera,
        long pollIntervalMs,
        int refreshIntervalMinutes,
        int minRefreshCooldownSeconds,
        int defaultWeight,
        String priorityFolderRegex,
        Inbox inbox,
        Selection selection,
        Nextcloud nextcloud,
        QuietHours quietHours,
        Processing processing,
        SpeedQueue speedQueue,
        RemoteConfig remoteConfig,
        ZoneId timezone
) {
    @ConstructorBinding
    public FrameProperties {
        if (camera == null) {
            camera = new Camera(5 * 1024 * 1024);
        }
        if (apiToken != null && !apiToken.isBlank() && cameraApiToken != null
                && !cameraApiToken.isBlank() && apiToken.equals(cameraApiToken)) {
            throw new IllegalArgumentException("API_TOKEN und CAMERA_API_TOKEN müssen verschieden sein.");
        }
        if (speedQueue == null) {
            speedQueue = new SpeedQueue(true, 5, 0.5);
        }
        if (remoteConfig == null) {
            remoteConfig = RemoteConfig.defaults();
        }
        if (timezone == null) {
            timezone = ZoneId.of("Europe/Berlin");
        }
    }

    public record Inbox(boolean enabled, String sourceFolder, String targetFolderEndsWith, int maxFilesPerCycle) {
    }

    public record Camera(int maxUploadBytes) {
        public Camera {
            if (maxUploadBytes < 1) {
                throw new IllegalArgumentException("vogel-frame.camera.max-upload-bytes muss mindestens 1 sein.");
            }
        }
    }

    public record Selection(boolean newImagesFirst, Recency recency) {
        public Selection(Recency recency) {
            this(true, recency);
        }

        public Selection {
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
        public boolean isActiveNow(ZoneId timezone) {
            if (!enabled) {
                return false;
            }
            LocalTime now = LocalTime.now(timezone);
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

    public record SpeedQueue(boolean enabled, int intervalMinutes, double victimRefundThresholdRatio) {
        public SpeedQueue {
            if (intervalMinutes < 1) {
                throw new IllegalArgumentException("vogel-frame.speed-queue.interval-minutes muss mindestens 1 sein.");
            }
            if (victimRefundThresholdRatio < 0 || victimRefundThresholdRatio > 1) {
                throw new IllegalArgumentException("vogel-frame.speed-queue.victim-refund-threshold-ratio muss zwischen 0 und 1 liegen.");
            }
        }
    }

    public record RemoteConfig(
            boolean enabled,
            String folder,
            String filename,
            boolean createDefaultIfMissing,
            String errorFilename
    ) {
        public RemoteConfig(boolean enabled, String folder, String filename, boolean createDefaultIfMissing) {
            this(enabled, folder, filename, createDefaultIfMissing, "config-fehler.txt");
        }

        public RemoteConfig {
            if (errorFilename == null || errorFilename.isBlank()) {
                errorFilename = "config-fehler.txt";
            }
            if (errorFilename.equals(filename)) {
                throw new IllegalArgumentException(
                        "vogel-frame.remote-config.error-filename muss sich von filename unterscheiden.");
            }
        }

        public static RemoteConfig defaults() {
            return new RemoteConfig(true, "_config", "config.txt", true, "config-fehler.txt");
        }
    }
}