# Cloud Automation Setup Guide

PanamaMatrix uses **GitHub Actions** so scheduled daily builds, native Linux compilation, tests, Generational ZGC benchmarks, and optional autonomous LLM improvements run **entirely in the cloud even when your laptop is switched off**.

## Workflows Included

| Workflow | Trigger | What Runs (Cloud) |
| --- | --- | --- |
| [ci.yml](.github/workflows/ci.yml) | Every push / PR to `main` | Matrix build & test on `ubuntu-latest` (`libpanama_matrix.so`) and `windows-latest` (`panama_matrix.dll`), `mvn test`, Generational ZGC smoke check |
| [daily-cloud-dev.yml](.github/workflows/daily-cloud-dev.yml) | Daily **9:00 AM IST** (`30 3 * * *` UTC) + manual `workflow_dispatch` | Checkout `main`, JDK 25 + GCC build, `mvn clean test`, optional Gemini AI code improvement (`scripts/daily_cloud_agent.py`), Generational ZGC + Disruptor report published to Job Summary & uploaded as a 30-day artifact |

## Why GitHub Actions (and not a local agent timer)?

- A local desktop/IDE scheduled task stops whenever your laptop sleeps or powers off.
- GitHub Actions runs on GitHub's cloud runners independently of your laptop, with free minutes for public repositories (`yagnesh747/panama-matrix`).

## Current Status & What Still Needs One-Time Setup

- **Active immediately once pushed:**
  - Cross-platform Linux + Windows CI on every push to `main`.
  - Daily **9:00 AM IST (`03:30 UTC`)** cloud build, native C compilation, **41/41 JUnit 5 tests**, Generational ZGC workload benchmark, and Disruptor pipeline check with a dated report in **Actions → Summary & Artifacts**.
- **Required for daily autonomous AI code commits:**
  - Add a repository secret named **`GEMINI_API_KEY`** in GitHub:
    `Settings → Secrets and variables → Actions → New repository secret`
  - *(Optional)* Set a repository variable `GEMINI_MODEL` (defaults to `gemini-2.5-flash`).
  - Until `GEMINI_API_KEY` is added, the daily workflow **cleanly skips the AI edit step** and creates **no empty or artificial commits**.

## Safety Guardrails in `scripts/daily_cloud_agent.py`

- Edits are restricted to `src/main/java/`, `src/main/resources/`, `src/test/java/`, and selected markdown docs (never `.github/`, secrets, or git history).
- Every proposed edit must pass **`mvn -B test`** on Linux (with `libpanama_matrix.so` loaded) — failing edits are automatically reverted.
- Commits use `git pull --rebase origin main` and regular `git push` (never `--force`).
- If no net meaningful change is made, no commit is created.

## Useful Commands

```powershell
# Manually trigger the daily cloud workflow anytime
gh workflow run daily-cloud-dev.yml --repo yagnesh747/panama-matrix

# View recent workflow runs
gh run list --repo yagnesh747/panama-matrix --limit 5

# View logs of a run
gh run view <run-id> --repo yagnesh747/panama-matrix --log
```
