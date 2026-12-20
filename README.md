# vogel-frame

## Server

The server stores the active frame, media rotation metadata, the import speed queue, and
camera captures in PostgreSQL. Liquibase creates and validates the schema on startup.
Configure `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`,
`SPRING_DATASOURCE_PASSWORD`, `API_TOKEN`, and the `NEXTCLOUD_*` variables before
starting the server.

Only photos successfully moved by the Nextcloud `_Import` flow are placed in the FIFO
speed queue. Direct additions to watched folders remain part of regular rotation. Speed
queue frames are held for `vogel-frame.speed-queue.interval-minutes` and do not consume
regular rotation counts.

Camera uploads use `CAMERA_API_TOKEN` (separate from `API_TOKEN`) and
`POST /api/v1/camera/captures`. The endpoint accepts raw `image/jpeg` bodies or multipart
form data with the `image` part; the default maximum upload size is 5 MiB. Camera
diagnostics that list capture metadata or return a stored JPEG require the normal
`API_TOKEN`.
