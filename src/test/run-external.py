#!/usr/bin/env python3
"""Full architectural acceptance is unavailable until its DUT profile exists."""
import sys


def main():
    # The native target currently has only limited read and stable-Snoop profiles.
    # Do not run its default four-read case or publish global-acceptance: passed.
    print("global-test blocked: no full architectural DUT profile is implemented. "
          "Use deterministic-test, random-read-test or lower-snoop-test for their "
          "explicitly limited scopes. Enable this gate only with a full profile, "
          "independent checker and complete tester/checker fingerprints.", file=sys.stderr)
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
