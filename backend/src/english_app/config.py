import os
from dataclasses import dataclass, field
from urllib.parse import urlsplit


@dataclass(frozen=True)
class Settings:
    database_url: str = field(repr=False)

    def __post_init__(self):
        try:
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
        return cls(os.getenv("DATABASE_URL", ""))
