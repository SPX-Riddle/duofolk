# Deployment

`deploy/` contains the canonical self-hosted deployment for duofolk:

| Directory | Purpose |
|---|---|
| [selfhost/](selfhost/README.md) | The Docker Compose deployment defining the complete duofolk stack (middleware, four backend services, web client, and nginx ingress). |

## Quick install

Run from the repository root:

```sh
./deploy/selfhost/install.sh --base-url https://chat.example.org
```

See [deploy/selfhost/README.md](selfhost/README.md) for prerequisites, mirror configuration, HTTPS setup, multi-host splitting, backups, and operations.
