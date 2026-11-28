# Product

<!-- impeccable:product-schema 1 -->

## Platform

android

## Users

The owner of this project for now, possibly other people after a later release. They keep files (notes, documents,
code, any type) in GitHub repos and want them in ordinary folders on their phone. A new user must be walked through
linking a GitHub account without prior knowledge of tokens or permissions.

## Product Purpose

Two-way sync between GitHub repos (private and public) and phone folders: one tap commits, merges and pushes.
Success: the user links an account, adds a repo, and finds and opens its files without help.

## Operating Context

Sideloaded on a Samsung phone running Android 13. Files are edited by other apps; GitDroid only syncs them.
Syncing is manual.

## Capabilities and Constraints

- Sign in with GitHub through the device flow. Several accounts; each repo remembers its account.
- Open a repo's folder in a file app from inside GitDroid.
- Conflicts keep both versions; many deletions require confirmation.
- Default branch only; no Git LFS, submodules or background sync.
- Small, lightweight, fast. Native Kotlin and framework views, no UI libraries.

## Brand Commitments

Name: GitDroid. The user wants a modern look and a better logo; nothing in the current visuals must be kept.

## Product Principles

1. Never lose a file.
2. Walk the user through setup one step at a time and say plainly what went wrong and how to fix it.
3. Stay small and fast.

## Accessibility & Inclusion

Follow Android conventions: 48 dp touch targets, system font scaling, light and dark themes.
