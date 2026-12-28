import os
from dataclasses import dataclass, field
from urllib.parse import urlsplit


@dataclass(frozen=True)
class Settings:
    database_url: str = field(repr=False)

    media_origin: str = "https://localhost"
    policy_version: str = "pilot-1"
    daily_limit: int = 100

    def __post_init__(self):
        try:
            media = urlsplit(self.media_origin)
            if (
                not media.hostname
                or media.scheme != "https"
                or media.username is not None
                or media.query
                or media.fragment
                or media.path
                or media.port == 0
                or self.daily_limit < 1
                or not self.policy_version.strip()
            ):
                raise ValueError
            url = urlsplit(self.database_url)
            if (
                url.scheme not in {"postgres", "postgresql"}
                or not url.hostname
                or not url.path.strip("/")
                or url.fragment
                or url.port == 0
            ):
                raise ValueError
        except ValueError:
            raise ValueError(
                "DATABASE_URL requires a PostgreSQL host and database"
            ) from None

    @classmethod
    def load(cls):
        return cls(
            os.getenv("DATABASE_URL", ""),
            os.getenv("MEDIA_ORIGIN", "https://localhost"),
            os.getenv("POLICY_VERSION", "pilot-1"),
            int(os.getenv("DAILY_LIMIT", "100")),
        )
