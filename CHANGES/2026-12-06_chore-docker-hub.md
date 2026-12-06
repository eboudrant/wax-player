# chore: publish the image on Docker Hub, add a release workflow

**Date:** 2026-12-06
**Type:** Chore

## Intent

The Docker workflow had failed on every run since it was added: GHCR refused the push with
`denied: permission_denied: read_package`. The owner also wants wax-player shareable, with a released Docker image.

### Prompts summary

1. Asked to make the app shareable (command line, setup wizard, eventually a Docker image) and why the Docker
   GitHub Action fails.
2. Chose Docker Hub over GHCR, like More'Wax.

## Design

- Same setup as More'Wax: `eboudrant/wax-player` on Docker Hub, pushed with the `DOCKERHUB_USERNAME` /
  `DOCKERHUB_TOKEN` repository secrets. The workflows stop with a clear error when the secrets are missing.
- Two workflows:
  - `docker.yml`: after each merge to `main`, pushes the `main` tag and the commit's short sha. On pull requests that
    touch the image, it only builds (amd64, nothing pushed, no secrets needed), so a broken Dockerfile shows before the merge.
  - `release.yml`: run by hand with a version `X.Y.Z` (from `main` only). It tags `vX.Y.Z`, creates the GitHub release
    with generated notes, and pushes `X.Y.Z` and `latest`. It has a dry-run option, as on More'Wax.
- Images are multi-arch (`linux/amd64`, `linux/arm64`), so the image also runs on ARM NAS models and a Raspberry Pi.
- The image carries OCI labels (source, license) and its version: the `BUILD_VERSION` build argument becomes `WAX_VERSION`.
  The server prints it at startup, and `/api/status` returns it as `version` ("dev" when run from a checkout).

## Changes

### `.github/workflows/docker.yml`
- Docker Hub instead of GHCR, multi-arch, metadata-action tags and labels, build-only job on pull requests.

### `.github/workflows/release.yml` (new)
- Versioned release: tag, GitHub release, `X.Y.Z` and `latest` images.

### `Dockerfile`
- OCI labels, `BUILD_VERSION` argument, `WAX_VERSION` environment variable.

### `server/config.py`, `server/handler.py`, `server.py`
- `config.VERSION`, returned by `/api/status` and printed at startup.

### `docker-compose.synology.yml`, `README.md`, `CLAUDE.md`
- Image name `eboudrant/wax-player`; no more GHCR login; the repo is public.

## Verification

- `docker build --build-arg BUILD_VERSION=0.0.0-test .` builds; in the image `config.VERSION` is `0.0.0-test` and the
  source label is set.
- `ruff format --check`, `ruff check`, unit tests.
- The push itself can only be checked after the merge, once the Docker Hub secrets are on the repo.

## Files modified

- `.github/workflows/docker.yml`
- `.github/workflows/release.yml`
- `Dockerfile`
- `server/config.py`
- `server/handler.py`
- `server.py`
- `docker-compose.synology.yml`
- `README.md`
- `CLAUDE.md`
- `CHANGES/2026-12-06_chore-docker-hub.md`
