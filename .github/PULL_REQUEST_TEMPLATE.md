## Summary

<!-- What changed in this PR? -->

## PR type

<!-- Check exactly one. PRs outside these types are not accepted. -->

- [ ] Reproducible bug fix
- [ ] UI glitch/bug fix
- [ ] Behavior bug/regression fix
- [ ] Small maintenance only, with no UI or behavior change
- [ ] Docs accuracy fix
- [ ] Translation/localization only
- [ ] Approved larger or directional change

<!-- For PRs that do not fix a bug, explain why reproduction steps do not apply. -->

## Why

<!-- Why this change is needed. Describe the problem or approved request. -->

## Issue or approval

<!-- Required for bug fixes and approved changes. Link the bug issue or approved feature request. For maintenance, docs, or localization PRs with no issue, explain why no issue is needed. -->
<!-- Examples: Fixes #123 / No linked issue: localization-only update. -->

## Reproduction steps

<!-- Required for bug fixes. For other PRs, explain why reproduction steps do not apply, for example: No reproduction steps - documentation-only update. -->

## UI / behavior impact

<!-- Check every box that applies. At least one must be checked. -->

- [ ] No UI change
- [ ] No behavior change
- [ ] UI changed only to fix a documented glitch/bug
- [ ] Behavior changed only to fix a documented bug/regression
- [ ] UI change has explicit maintainer approval
- [ ] Behavior change has explicit maintainer approval

## Policy check

<!-- ALL boxes must be checked or the PR will be closed without review. -->

- [ ] I have read and understood `CONTRIBUTING.md`.
- [ ] This PR fits an accepted contribution category.
- [ ] Any feature, larger change, dependency addition, or architecture change has explicit maintainer approval.
- [ ] This PR is focused on one problem or approved request.
- [ ] This PR does not bundle unrelated refactors, cleanups, formatting, or drive-by changes.
- [ ] This PR includes a linked issue, reproduction steps, and testing notes if it is a bug fix.
- [ ] I listed the testing performed below.
- [ ] If this PR changes playback, a device-specific fix is gated to the affected devices, or a change for all devices was tested on at least two devices with different SoCs.

> Feature work and larger changes require a linked, approved feature request. Cosmetic-only UI changes and unrelated work will be closed without review.

## Scope boundaries

<!-- List anything intentionally not changed. If this is a bug fix, confirm it does not include extra UI polish or behavior tweaks. -->

## Testing

<!-- What you tested and how. Include relevant devices/emulators, commands, and manual flows. For docs or localization-only changes, describe the content checks performed. -->

## Playback devices

<!-- Required if this PR changes playback: decoders, renderers, video surfaces, audio output, buffering, player threads, startup, frame rate matching, tunneling, or passthrough. Otherwise write: Not a playback change. -->
<!-- Device-specific fix: name the gate (decoder, SoC, or model). Change for all devices: list at least two devices with different SoCs. See CONTRIBUTING.md. -->
<!-- List each device in a table:
| Device | SoC | Android | Decoder | Result |
| --- | --- | --- | --- | --- |
-->

## Screenshots / Video

<!-- Required for any UI change. Write "Not a UI change" only if no UI changed. -->

## Breaking changes

<!-- Any breaking behavior/config/schema changes? If none, write: None. -->

## Linked issues

<!-- Required for bug fixes and approved changes. For maintenance, docs, or localization PRs with no issue, explain why no issue is needed. -->
