# kube-gitops

manage kubernetes resource from git and kustomize

## Synchronization

Each watched ConfigMap holds a `git-ops.yaml` describing one source (`git` or `oci`).
Synchronization is triggered three ways, and all of them go through the same task:

- **a webhook** from Gitea or a container registry
- **`syncPeriod`** - a periodic run, measured from the end of the previous run
- **`cronExpression`** - a run at fixed times (git sources only)

A task never runs twice in parallel. When a webhook arrives while a run is in progress,
the event is not dropped: the next run starts as soon as the current one finishes, using the
most recent payload. The webhook therefore gets `200` even when its run is merged into the
pending one, so a delivery error in Gitea means a real failure.

### syncPeriod

```yaml
git:
  url: https://github.com/pm3/kube-gitops-infra.git
  branch: master
syncPeriod: 5m
```

The period is counted from the moment the previous run **finished**, not from when it started,
so runs never overlap or queue up: a task that takes a minute with `syncPeriod: 5m` runs about
every six minutes. A period that elapses while the task is still running is skipped - the task
is up to date by definition.

| value | meaning |
|---|---|
| `30s`, `5m`, `2h`, `1d` | period with an explicit unit |
| `90` | a bare number is read as seconds |
| `0`, omitted | periodic run disabled |

Periods are evaluated every 15 seconds, which is also how precisely they are honoured.
An invalid value is logged and ignored, leaving the periodic run off for that task.

Tasks created from a container registry webhook (`/repo/<host>`) have no ConfigMap of their
own. Their period comes from the `REPO_SYNC_PERIOD` environment variable, in the same format;
it is disabled when unset.

## Flux Configuration

The `flux.yaml` file defines a complete GitOps deployment for Kubernetes using the Flux operator.

### Components

#### Service Account and RBAC

- Creates `flux` ServiceAccount in the `flux` namespace with image pull secret `astonvse`
- Sets up a ClusterRole with full permissions (`*`) on all resources and non-resource URLs
- Establishes ClusterRoleBinding to connect ServiceAccount and ClusterRole

#### Secrets and Configuration

- Secret `my-infra` containing:
    - `git-auth`: Git authentication credentials (encoded)
    - `encrypt-key`: Encryption key for sensitive data (encoded)
- ConfigMap `my-infra` containing repository configuration:
    - URL: https://github.com/pm3/kube-gitops-infra.git
    - Branch: master
    - Authentication using referenced secrets

#### Networking and Deployment

- Service exposing port 8080
- Deployment running `molnar33/kube-gitops` image with:
    - ServiceAccount-based permissions
    - Always pull policy
- Ingress configuration with:
    - Host: ww.example.com
    - Paths for Git operations and container registry access

### Deployment

To deploy Flux to your Kubernetes cluster:

```bash
kubectl apply -f docs/flux.yaml
```

After deployment, Flux will continuously synchronize your cluster with the state defined in the Git repository.


