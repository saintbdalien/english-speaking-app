"""Trusted pilot admin only. No public sign-up or identity exchange."""

import hashlib
from getpass import getpass
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from .config import Settings
from .database import connect


def provision(db, token: str, timezone: str):
    """Provision one verified identity. Only accept high-entropy opaque tokens."""
    if (
        len(token) < 32
        or not token.isascii()
        or not token.isprintable()
        or " " in token
    ):
        raise ValueError("Expected an opaque token of at least 32 characters")
    try:
        ZoneInfo(timezone)
    except (ValueError, ZoneInfoNotFoundError):
        raise ValueError("Unknown IANA timezone") from None
    if not db.execute(
        "SELECT 1 FROM pg_timezone_names WHERE name=%s", (timezone,)
    ).fetchone():
        raise ValueError("Timezone unavailable on database")
    return db.execute(
        """INSERT INTO learners(token_hash,timezone)
        VALUES (%s,%s) RETURNING id""",
        (hashlib.sha256(token.encode()).digest(), timezone),
    ).fetchone()


if __name__ == "__main__":
    from argparse import ArgumentParser

    cli = ArgumentParser(description="Provision one pre-verified staging principal")
    cli.add_argument("timezone")
    args = cli.parse_args()
    with connect(Settings.load()) as conn:
        provision(conn, getpass("Pre-issued temporary access token: "), args.timezone)
