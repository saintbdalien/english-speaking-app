import psycopg
from psycopg.rows import dict_row


def connect(settings):
    return psycopg.connect(
        settings.database_url,
        row_factory=dict_row,
        connect_timeout=3,
        options="-c statement_timeout=5000 -c lock_timeout=3000",
    )
