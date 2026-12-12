# Housekeeper

Housekeeper pulls the configured Git repository, discovers Compose stacks below each cluster
directory, and deploys them to Docker Swarm. It has no UI; sync and status are available through a
small REST API.

## Stack layout

The default repository is
[`jonasandersen-no/portainer-docker-files`](https://github.com/jonasandersen-no/portainer-docker-files),
on the `main` branch. Each enabled cluster's configured `path` is scanned for one-level-deep stack
directories containing `compose.yaml`, `compose.yml`, `docker-compose.yaml`, or
`docker-compose.yml`. The initial cluster configuration maps `prod` and `shared` to their matching
repository directories. A stack directory such as `prod/example` deploys as `prod_example`.

Configure `housekeeper.clusters.prod.docker-host` and
`housekeeper.clusters.shared.docker-host` (or `PROD_DOCKER_HOST` and `SHARED_DOCKER_HOST`) to
connect to the respective Swarm managers. If omitted, Docker's default endpoint is used; therefore
set distinct endpoints before enabling automatic deployment of separate clusters. The Docker Engine
API endpoints must be reachable and secured by the operator.

## Secrets

Compose interpolation variables such as `${DB_PASSWORD}` and `$DB_USER` are resolved from Spring
Cloud Config and an optional local environment file. For stack `example` in cluster `prod`, Housekeeper
requests:

```text
GET {housekeeper.config-uri}/stack-example/prod
```

The Config Server response's `propertySources` are merged in listed order, with the first source
taking precedence. The local file
`{housekeeper.secrets-dir}/prod/example.env` is merged last and overrides Config Server values. The
default secrets directory is `/run/secrets/housekeeper`; mount it read-only and keep per-cluster
directories and `.env` files out of Git. A missing required interpolation variable prevents that
stack's deployment and appears in `/api/status`; optional Compose defaults such as `${PORT:-8080}` do
not require a secret value.

Housekeeper passes these values to `docker stack deploy` for Compose interpolation. This does not
automatically create Docker Swarm secrets: values interpolated into container environment fields are
visible in service configuration. For sensitive runtime credentials, define Docker Swarm secrets in
the Compose files and provision/reference them as Swarm secrets rather than placing the value in an
`environment` field. Protect the Housekeeper API and Docker Engine endpoints at the network layer;
the API intentionally has no built-in authentication.

## Configuration

The main settings are available under the `housekeeper` prefix:

| Setting | Default | Purpose |
| --- | --- | --- |
| `git.uri` | Portainer Compose repository | Git clone URL |
| `git.branch` | `main` | Branch to fetch and hard-reset to |
| `git.workdir` | `/var/lib/housekeeper/repository` | Local checkout |
| `git.username`, `git.token` | empty | Optional HTTP Git credentials |
| `sync-interval` | `PT5M` | Repository sync interval |
| `image-refresh-interval` | `PT6H` | Force stack redeploy with image resolution |
| `secrets-dir` | `/run/secrets/housekeeper` | Root for local `<cluster>/<stack>.env` files |
| `stack-app-prefix` | `stack-` | Config Server application-name prefix |
| `clusters.<name>.path` | cluster name | Repository directory for that cluster |
| `clusters.<name>.docker-host` | Docker default endpoint | Docker Engine endpoint for that cluster |
| `clusters.<name>.enabled` | `true` | Whether the cluster is managed |
| `clusters.<name>.remove-orphans` | `true` | Remove stacks no longer present in its repository path |

Private Git credentials can be supplied through `GIT_USERNAME` and `GIT_TOKEN`. Config Server URI is
shared with Spring Cloud Config through `CONFIG_SERVER_URI`; `HOUSEKEEPER_WORKDIR`,
`HOUSEKEEPER_SECRETS_DIR`, `PROD_DOCKER_HOST`, and `SHARED_DOCKER_HOST` override the corresponding
defaults.

## Logging

Housekeeper logs major sync, discovery, secret-resolution, deployment, cleanup, and Docker status
operations at `INFO`. To see more detailed activity, set
`LOGGING_LEVEL_NO_JONASANDERSEN_HOUSEKEEPER=DEBUG` (or configure
`logging.level.no.jonasandersen.housekeeper=DEBUG`). On Docker CLI failures, Housekeeper logs and
includes a bounded tail of the CLI output in the exception message; successful command output is
not logged. It redacts values supplied for Compose interpolation and URL user-info where present,
but output can still contain other sensitive details, so restrict access to Housekeeper logs.
Git credentials and Config Server response bodies are not logged. Configure the Spring Boot root
logging level separately if you also need framework or HTTP-client diagnostics.

## REST API

| Method | Endpoint | Purpose |
| --- | --- | --- |
| `GET` | `/api/status` | Last Git sync and per-stack deployment outcomes |
| `GET` | `/api/stacks` | Live stack/service/task status from enabled Swarms |
| `GET` | `/api/stacks/{cluster}/{stack}` | Live status for one stack |
| `POST` | `/api/sync` | Fetch the branch and deploy changed stacks |
| `POST` | `/api/stacks/{cluster}/{stack}/deploy` | Deploy one stack immediately |
| `POST` | `/api/refresh` | Fetch and redeploy all stacks to refresh images |

## Run with Docker Compose

`compose.example.yaml` builds and runs Housekeeper against the local Docker Engine socket. It enables
only the `prod` cluster, disables orphan removal, persists the Git checkout in a named volume, mounts
local secret files read-only, and publishes the unauthenticated API on loopback only. Access to the
Docker socket is effectively root-equivalent on the host; only run this example on a trusted machine.

Package the application first because the Dockerfile copies the generated JAR into the image:

```bash
./mvnw package
mkdir -p ./secrets/prod
```

Set the repository and Config Server URLs in the shell or in an uncommitted `.env` file beside the
Compose file. Add `GIT_USERNAME` and `GIT_TOKEN` there as well if the Git repository is private.
Never commit credentials or local secret files.

```bash
export GIT_URL=https://github.com/your-account/your-compose-repo.git
export CONFIG_SERVER_URI=https://config.example.com
docker compose -f compose.example.yaml up --build -d
curl http://127.0.0.1:8080/api/status
```

The local secret file for a stack named `example` under `prod` belongs at
`./secrets/prod/example.env`. To use another host directory, set
`HOUSEKEEPER_SECRETS_HOST_DIR` before running Compose. Set `HOUSEKEEPER_PORT` to change the host port.
Use `docker compose -f compose.example.yaml logs -f housekeeper` to follow activity and
`docker compose -f compose.example.yaml down` to stop the service; the named checkout volume remains.

To enable `shared`, set `SHARED_DOCKER_HOST` to a distinct, secured Engine endpoint and add this
mapping under the service's `environment` before changing
`HOUSEKEEPER_CLUSTERS_SHARED_ENABLED` to `"true"`:

```yaml
SHARED_DOCKER_HOST: ${SHARED_DOCKER_HOST:?Set SHARED_DOCKER_HOST to the shared Engine endpoint}
```

Do not point both clusters at the same default endpoint. For remote Swarms, ensure both the Docker
CLI and the status client can reach the endpoint securely; do not expose an unauthenticated Docker
TCP API.