# Renovate names each action

## Intent

A pull request called "update actions" does not say what it updates.

Prompts summary: "yes remove the actions" (the group of that name in `renovate.json`).

## Design

- Each of GitHub's and Docker's actions gets a pull request with its own name, and a red check says which one it was.
- The three that publish the site stay together ("pages actions"): they read each other's files.
- The price: more pull requests, at most five open at a time (`prConcurrentLimit`).

## Changes

- `renovate.json`: one rule less

## Verification

- The rest of `renovate.json` is as it was, compared as JSON. The new names are seen at Renovate's next run.

## Files modified

- `renovate.json`
